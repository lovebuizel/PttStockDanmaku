package com.pttstock.danmaku.ptt

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Direct WebSocket client for PTT official server (`wss://ws.ptt.cc/bbs`).
 *
 * Implements:
 * - Automatic UTF-8 negotiation (`username,\r`)
 * - Full login prompt handling (duplicate login -> 'n', wrong password log -> 'n', any-key -> '\r')
 * - Board jump (`s` -> board) & article open (`#<AID>` or `/<keyword>$`)
 * - Fast live push refresh loop (`q` -> `r` -> `$`) with auto-recovery & exponential backoff reconnect
 */
class PttWebSocketClient(
    private val onPushReceived: (PttPush) -> Unit
) {
    companion object {
        private const val TAG = "PttWebSocketClient"
        private const val PTT_WS_URL = "wss://ws.ptt.cc/bbs"
        private const val PTT_ORIGIN = "https://term.ptt.cc"
        private val BIG5_CHARSET: Charset = Charset.forName("Big5")
    }

    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // Long-lived WebSocket
        .pingInterval(25, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val screen = Vt100Screen()
    private val big5LoginScreen = Vt100Screen().apply { setUtf8Mode(false) }
    private val pushParser = PttPushParser()

    private val _status = MutableStateFlow(StatusSnapshot())
    val status: StateFlow<StatusSnapshot> = _status.asStateFlow()

    private val _pushes = MutableSharedFlow<PttPush>(extraBufferCapacity = 128)
    val pushes: SharedFlow<PttPush> = _pushes.asSharedFlow()

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var username: String = ""

    @Volatile
    private var password: String = ""

    @Volatile
    private var target: ArticleTarget = ArticleTarget.ByKeyword("Stock", "盤中閒聊")

    @Volatile
    private var refreshIntervalMs: Long = 2000L

    @Volatile
    private var initialPreviewCount: Int = 3

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val fatalError = AtomicBoolean(false)

    // Session step flags
    @Volatile private var sentUsername = false
    @Volatile private var sentPassword = false
    @Volatile private var sentBoardJump = false
    @Volatile private var sentBoardName = false
    @Volatile private var sentArticleOpen = false
    @Volatile private var enteredArticle = false
    @Volatile private var articleTitle = ""
    @Volatile private var totalPushesSeen = 0
    @Volatile private var reconnectAttempt = 0

    private val lastActionAtMs = AtomicLong(0L)
    private val lastFrameAtMs = AtomicLong(0L)

    private var monitorJob: Job? = null
    private var reconnectJob: Job? = null

    fun start(
        username: String,
        password: String,
        target: ArticleTarget,
        refreshIntervalSec: Float = 2.0f,
        showLatestOnStart: Boolean = true
    ) {
        stopInternal(resetStatus = false)

        this.username = username.trim().trimEnd(',')
        this.password = password
        this.target = target
        this.refreshIntervalMs = (refreshIntervalSec * 1000L).toLong().coerceIn(1000L, 15000L)
        this.initialPreviewCount = if (showLatestOnStart) 3 else 0
        this.totalPushesSeen = 0
        this.articleTitle = ""
        this.reconnectAttempt = 0

        running.set(true)
        paused.set(false)
        fatalError.set(false)
        pushParser.reset()

        connectOnce()
    }

    fun updateRefreshInterval(refreshIntervalSec: Float) {
        refreshIntervalMs = (refreshIntervalSec * 1000L).toLong().coerceIn(1000L, 15000L)
    }

    fun setPaused(isPaused: Boolean) {
        paused.set(isPaused)
        if (running.get() && enteredArticle) {
            updateStatus(
                state = if (isPaused) ConnectionState.PAUSED else ConnectionState.MONITORING,
                message = if (isPaused) "已暫停抓取推文（連線保持中）" else "即時監控推文中…"
            )
        }
    }

    fun isPaused(): Boolean = paused.get()

    fun isRunning(): Boolean = running.get()

    fun stop() {
        stopInternal(resetStatus = true)
    }

    fun destroy() {
        stopInternal(resetStatus = false)
        scope.cancel()
        okHttpClient.dispatcher.executorService.shutdown()
    }

    private fun stopInternal(resetStatus: Boolean) {
        running.set(false)
        paused.set(false)
        monitorJob?.cancel()
        monitorJob = null
        reconnectJob?.cancel()
        reconnectJob = null

        val ws = webSocket
        webSocket = null
        if (ws != null) {
            try {
                ws.close(1000, "User stopped")
            } catch (_: Throwable) {
            }
        }

        if (resetStatus) {
            updateStatus(ConnectionState.IDLE, "已停止")
        }
    }

    private fun connectOnce() {
        if (!running.get()) return

        resetSessionFlags()
        screen.reset()
        screen.setUtf8Mode(false)
        big5LoginScreen.reset()
        big5LoginScreen.setUtf8Mode(false)

        updateStatus(
            state = if (reconnectAttempt == 0) ConnectionState.CONNECTING else ConnectionState.RECONNECTING,
            message = if (reconnectAttempt == 0) "連線至 wss://ws.ptt.cc/bbs…" else "斷線重連中（第 $reconnectAttempt 次）…"
        )

        val request = Request.Builder()
            .url(PTT_WS_URL)
            .header("Origin", PTT_ORIGIN)
            .header("User-Agent", "Mozilla/5.0 (Android) PttStockDanmaku/1.0")
            .build()

        webSocket = okHttpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                Log.d(TAG, "WebSocket opened")
                reconnectAttempt = 0
                lastFrameAtMs.set(System.currentTimeMillis())
                updateStatus(ConnectionState.LOGGING_IN, "已連線，等待 PTT 登入畫面…")
                startStateMachineLoop()
            }

            override fun onMessage(ws: WebSocket, bytes: ByteString) {
                val raw = bytes.toByteArray()
                lastFrameAtMs.set(System.currentTimeMillis())
                screen.feedBytes(raw)
                if (!sentPassword) {
                    big5LoginScreen.feedBytes(raw)
                }
            }

            override fun onMessage(ws: WebSocket, text: String) {
                lastFrameAtMs.set(System.currentTimeMillis())
                screen.feedText(text)
                if (!sentPassword) {
                    big5LoginScreen.feedText(text)
                }
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                ws.close(1000, null)
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                Log.d(TAG, "WebSocket closed: $code $reason")
                if (running.get() && !fatalError.get()) {
                    scheduleReconnect("PTT 連線中斷（$code）")
                }
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "WebSocket failure: ${t.message}")
                if (running.get() && !fatalError.get()) {
                    scheduleReconnect("連線失敗：${t.message ?: "網路錯誤"}")
                }
            }
        })
    }

    private fun resetSessionFlags() {
        sentUsername = false
        sentPassword = false
        sentBoardJump = false
        sentBoardName = false
        sentArticleOpen = false
        enteredArticle = false
        lastActionAtMs.set(0L)
    }

    private fun startStateMachineLoop() {
        monitorJob?.cancel()
        monitorJob = scope.launch {
            var lastKeepAliveMs = System.currentTimeMillis()
            var lastRefreshMs = 0L
            var waitingAfterRefresh = false

            while (isActive && running.get() && !fatalError.get()) {
                val now = System.currentTimeMillis()
                val text = combinedScreenText()

                if (!enteredArticle) {
                    stepNavigation(text, now)
                    delay(220L)
                    continue
                }

                // === MONITORING STATE ===
                // Periodically update preview
                if (paused.get()) {
                    if (now - lastKeepAliveMs > 45_000L) {
                        // Ctrl+L harmless screen redraw to prevent PTT idle kick
                        sendRawBytes(byteArrayOf(0x0C))
                        lastKeepAliveMs = now
                    }
                    delay(500L)
                    continue
                }

                // Verify we didn't accidentally exit back to board list
                if (isBoardListScreen(text) && !isArticleViewerScreen(text)) {
                    Log.w(TAG, "Detected board list while monitoring; re-opening article")
                    enteredArticle = false
                    sentArticleOpen = false
                    delay(250L)
                    continue
                }

                if (waitingAfterRefresh) {
                    val lines = screen.getLines()
                    val statusLine = lines.lastOrNull().orEmpty()
                    val frameSettled = (now - lastFrameAtMs.get()) >= 160L
                    val atBottom = statusLine.contains("100%") || statusLine.contains("目前顯示")
                    val waitedLongEnough = (now - lastRefreshMs) >= 1200L

                    if ((atBottom && frameSettled) || waitedLongEnough) {
                        if (articleTitle.isEmpty()) {
                            PttPushParser.extractArticleTitle(lines)?.let { articleTitle = it }
                        }
                        val newPushes = pushParser.extractNewPushes(lines, initialPreviewCount)
                        if (newPushes.isNotEmpty()) {
                            totalPushesSeen += newPushes.size
                            for (push in newPushes) {
                                _pushes.tryEmit(push)
                                onPushReceived(push)
                            }
                        }
                        updateStatus(
                            state = ConnectionState.MONITORING,
                            message = "即時監控中（每 ${"%.1f".format(refreshIntervalMs / 1000f)} 秒刷新）",
                            lastUpdateMs = now
                        )
                        waitingAfterRefresh = false
                        lastRefreshMs = now
                    }
                    delay(120L)
                    continue
                }

                // Trigger next `q` -> `r` -> `$` live refresh cycle
                if (now - lastRefreshMs >= refreshIntervalMs) {
                    sendKeys("q")
                    delay(130L)
                    sendKeys("r")
                    delay(150L)
                    sendKeys("$")
                    lastRefreshMs = System.currentTimeMillis()
                    lastKeepAliveMs = lastRefreshMs
                    waitingAfterRefresh = true
                }

                delay(120L)
            }
        }
    }

    private suspend fun stepNavigation(text: String, now: Long) {
        // 1. Fatal auth / system error checks
        when {
            text.contains("密碼不對") || text.contains("無此帳號") || text.contains("錯誤的代號") -> {
                fatalError.set(true)
                running.set(false)
                updateStatus(ConnectionState.ERROR, "PTT 帳號或密碼錯誤，請檢查後重試")
                webSocket?.close(1000, "Auth failed")
                return
            }
            text.contains("登入太頻繁") -> {
                fatalError.set(true)
                running.set(false)
                updateStatus(ConnectionState.ERROR, "PTT 提示登入太頻繁，請稍候再試")
                webSocket?.close(1000, "Rate limited")
                return
            }
            text.contains("重複登入過多") -> {
                fatalError.set(true)
                running.set(false)
                updateStatus(ConnectionState.ERROR, "此帳號同時連線數已達上限，請先關閉其他 PTT 連線")
                webSocket?.close(1000, "Too many sessions")
                return
            }
        }

        // Throttle automated actions slightly so PTT renders each transition cleanly
        if (now - lastActionAtMs.get() < 320L) return

        // 2. Username prompt -> send `username,\r` to negotiate UTF-8
        if (!sentUsername && (text.contains("請輸入代號") || text.contains("guest"))) {
            sentUsername = true
            lastActionAtMs.set(now)
            updateStatus(ConnectionState.LOGGING_IN, "送出帳號並啟用 UTF-8 模式…")
            sendKeys("${username},\r")
            screen.setUtf8Mode(true)
            return
        }

        // 3. Password prompt
        if (sentUsername && !sentPassword && (text.contains("請輸入您的密碼") || text.contains("密碼:"))) {
            sentPassword = true
            lastActionAtMs.set(now)
            updateStatus(ConnectionState.LOGGING_IN, "驗證密碼中…")
            sendKeys("${password}\r")
            return
        }

        // 4. Post-login interactive prompts
        if (sentPassword) {
            if (text.contains("您想刪除其他重複登入的連線嗎")) {
                lastActionAtMs.set(now)
                sendKeys("n\r")
                return
            }
            if (text.contains("您要刪除以上錯誤嘗試的記錄嗎")) {
                lastActionAtMs.set(now)
                sendKeys("n\r")
                return
            }
            if (text.contains("有一篇文章尚未完成") || text.contains("尚未完成")) {
                lastActionAtMs.set(now)
                sendKeys("q\r")
                return
            }
            if (text.contains("請按任意鍵繼續") || text.contains("按任意鍵繼續")) {
                lastActionAtMs.set(now)
                sendKeys("\r")
                return
            }
        }

        // 5. Article viewer already opened -> jump to end and start monitoring!
        if (sentArticleOpen && isArticleViewerScreen(text)) {
            lastActionAtMs.set(now)
            val lines = screen.getLines()
            PttPushParser.extractArticleTitle(lines)?.let { articleTitle = it }
            sendKeys("$")
            delay(350L)
            val bottomLines = screen.getLines()
            val initialPushes = pushParser.extractNewPushes(bottomLines, initialPreviewCount)
            if (initialPushes.isNotEmpty()) {
                totalPushesSeen += initialPushes.size
                for (push in initialPushes) {
                    _pushes.tryEmit(push)
                    onPushReceived(push)
                }
            }
            enteredArticle = true
            updateStatus(
                state = if (paused.get()) ConnectionState.PAUSED else ConnectionState.MONITORING,
                message = "已進入文章，開始即時監控推文！",
                lastUpdateMs = System.currentTimeMillis()
            )
            return
        }

        // 6. Inside target board -> open article by AID or keyword search
        if (sentBoardName && isBoardListScreen(text) && !sentArticleOpen) {
            sentArticleOpen = true
            lastActionAtMs.set(now)
            updateStatus(ConnectionState.OPENING_ARTICLE, "開啟目標文章中…")
            when (val t = target) {
                is ArticleTarget.ByAid -> {
                    sendKeys("#${t.aid}\r")
                    delay(450L)
                    val afterJump = screen.getScreenText()
                    if (afterJump.contains("找不到") || afterJump.contains("無此文章")) {
                        fatalError.set(true)
                        running.set(false)
                        updateStatus(ConnectionState.ERROR, "在 ${t.board} 板找不到代碼 #${t.aid} 的文章")
                        webSocket?.close(1000, "Article not found")
                        return
                    }
                    sendKeys("\r")
                }
                is ArticleTarget.ByKeyword -> {
                    // Use PTT title search `/` -> jump to newest match `$` -> open `\r`
                    sendUtf8Bytes("/${t.keyword}\r")
                    delay(600L)
                    val afterSearch = screen.getScreenText()
                    if (afterSearch.contains("找不到") || afterSearch.contains("沒有")) {
                        fatalError.set(true)
                        running.set(false)
                        updateStatus(ConnectionState.ERROR, "在 ${t.board} 板找不到包含「${t.keyword}」的文章")
                        webSocket?.close(1000, "Keyword not found")
                        return
                    }
                    sendKeys("$")
                    delay(250L)
                    sendKeys("\r")
                }
            }
            return
        }

        // 7. Board name prompt after pressing `s`
        if (sentBoardJump && !sentBoardName && text.contains("請輸入看板名稱")) {
            sentBoardName = true
            lastActionAtMs.set(now)
            updateStatus(ConnectionState.ENTERING_BOARD, "進入 ${target.board} 板…")
            sendKeys("${target.board}\r")
            return
        }

        // 8. Main menu reached -> press `s` to jump to board
        if (sentPassword && !sentBoardJump && isMainMenuScreen(text)) {
            sentBoardJump = true
            lastActionAtMs.set(now)
            updateStatus(ConnectionState.ENTERING_BOARD, "登入成功，切換至 ${target.board} 板…")
            sendKeys("s")
            return
        }
    }

    private fun combinedScreenText(): String {
        val primary = screen.getScreenText()
        return if (!sentPassword) {
            primary + "\n" + big5LoginScreen.getScreenText()
        } else {
            primary
        }
    }

    private fun isMainMenuScreen(text: String): Boolean =
        text.contains("主功能表") ||
            text.contains("(F)avorite") ||
            text.contains("(C)lass") ||
            text.contains("我的最愛")

    private fun isBoardListScreen(text: String): Boolean =
        (text.contains("看板《") || text.contains("文章選讀")) &&
            !text.contains("瀏覽 第")

    private fun isArticleViewerScreen(text: String): Boolean =
        text.contains("瀏覽 第") ||
            text.contains("目前顯示:") ||
            text.contains("目前顯示：") ||
            (text.contains("(y)回應") && text.contains("推文"))

    private fun sendKeys(asciiKeys: String) {
        sendRawBytes(asciiKeys.toByteArray(Charsets.US_ASCII))
    }

    private fun sendUtf8Bytes(text: String) {
        // PTT UTF-8 mode accepts UTF-8 input bytes directly
        sendRawBytes(text.toByteArray(Charsets.UTF_8))
    }

    private fun sendRawBytes(bytes: ByteArray) {
        val ws = webSocket ?: return
        try {
            ws.send(bytes.toByteString())
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to send bytes: ${t.message}")
        }
    }

    private fun scheduleReconnect(reason: String) {
        if (!running.get() || fatalError.get()) return
        monitorJob?.cancel()
        reconnectJob?.cancel()

        reconnectAttempt++
        val backoffMs = (2000L * (1L shl (reconnectAttempt - 1).coerceAtMost(4))).coerceAtMost(30_000L)
        updateStatus(
            state = ConnectionState.RECONNECTING,
            message = "$reason，${backoffMs / 1000} 秒後自動重連…"
        )

        reconnectJob = scope.launch {
            delay(backoffMs)
            if (isActive && running.get() && !fatalError.get()) {
                connectOnce()
            }
        }
    }

    private fun updateStatus(
        state: ConnectionState,
        message: String,
        lastUpdateMs: Long = _status.value.lastUpdateEpochMs
    ) {
        val label = when {
            articleTitle.isNotBlank() -> articleTitle
            target is ArticleTarget.ByAid -> "#${(target as ArticleTarget.ByAid).aid}"
            target is ArticleTarget.ByKeyword -> "搜尋：${(target as ArticleTarget.ByKeyword).keyword}"
            else -> ""
        }
        _status.value = StatusSnapshot(
            state = state,
            message = message,
            board = target.board,
            articleLabel = label,
            totalPushesSeen = totalPushesSeen,
            lastUpdateEpochMs = lastUpdateMs,
            screenPreview = screen.getScreenText()
        )
    }
}
