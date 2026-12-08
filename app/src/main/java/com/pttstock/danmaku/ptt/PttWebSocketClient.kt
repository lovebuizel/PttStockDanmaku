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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Direct WebSocket client for PTT official server (`wss://ws.ptt.cc/bbs`).
 *
 * Implements:
 * - Automatic UTF-8 negotiation (`username,\r`)
 * - Debounced one-shot login prompt handling (duplicate login, wrong password log, welcome screens)
 * - Stale-socket isolation and automatic reconnect on disconnect / rate-limit / navigation stall
 * - Board jump (`s` -> board) & keyword search (`/<keyword>` -> `$` -> `\r`)
 * - PTT official native Live Mode (`實況模式` via `v` or `Y` prompt) for zero-polling real-time pushes,
 *   with automatic fallback to `q` -> `r` -> `$` refresh if native Live Mode is unavailable
 */
class PttWebSocketClient(
    private val onPushReceived: (PttPush) -> Unit
) {
    companion object {
        private const val TAG = "PttWebSocketClient"
        private const val PTT_WS_URL = "wss://ws.ptt.cc/bbs"
        private const val PTT_ORIGIN = "https://term.ptt.cc"

        private const val NAV_STALL_TIMEOUT_MS = 28_000L
        private const val SAME_SCREEN_RETRY_MS = 2_800L

        private val CONTROL_CHAR_REGEX = Regex("""[\u0000-\u001F\u007F]""")
        private val BOARD_ALLOWED_REGEX = Regex("""[^A-Za-z0-9_.-]""")

        private fun sanitizeTerminalInput(raw: String): String =
            raw.replace(CONTROL_CHAR_REGEX, "").trim()

        private fun sanitizeBoardName(raw: String): String =
            raw.replace(BOARD_ALLOWED_REGEX, "").ifBlank { "Stock" }

        internal fun isNavigableMenuScreen(text: String): Boolean =
            text.contains("主功能表") ||
                text.contains("(F)avorite") ||
                text.contains("(C)lass") ||
                text.contains("我的最愛") ||
                text.contains("分類看板")

        internal fun isLiveModePrompt(text: String): Boolean =
            text.contains("要直接進入實況模式") ||
                (text.contains("實況模式") && text.contains("[Y/n]"))

        internal fun isBoardListHeader(text: String): Boolean =
            text.contains("[→]閱讀") ||
                text.contains("文章列表") ||
                text.contains("文章選讀") ||
                text.contains("看板《")

        internal fun isBoardListScreen(text: String): Boolean =
            !isLiveModePrompt(text) && isBoardListHeader(text)

        internal fun isNativeLiveModeStatusBar(statusLine: String): Boolean =
            statusLine.contains("實況") && !statusLine.contains("要直接進入實況模式")

        internal fun isArticleViewerScreen(text: String): Boolean {
            if (isLiveModePrompt(text) || isBoardListHeader(text)) return false
            val lastLine = text.lines().lastOrNull().orEmpty()
            return text.contains("瀏覽 第") ||
                text.contains("實況 第") ||
                text.contains("目前顯示:") ||
                text.contains("目前顯示：") ||
                isNativeLiveModeStatusBar(lastLine) ||
                (lastLine.contains("(←)離開") && lastLine.contains("推文"))
        }
    }

    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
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

    @Volatile private var webSocket: WebSocket? = null
    @Volatile private var username: String = ""
    @Volatile private var password: String = ""
    @Volatile private var target: ArticleTarget = ArticleTarget("Stock", "盤中閒聊")
    @Volatile private var refreshIntervalMs: Long = 2000L
    @Volatile private var initialPreviewCount: Int = 3
    @Volatile private var kickDuplicateLogin: Boolean = false

    private val running = AtomicBoolean(false)
    private val fatalError = AtomicBoolean(false)

    // Session navigation state
    @Volatile private var sentUsername = false
    @Volatile private var sentPassword = false
    @Volatile private var sentBoardJump = false
    @Volatile private var sentBoardName = false
    @Volatile private var sentArticleOpen = false
    @Volatile private var enteredArticle = false
    @Volatile private var inNativeLiveMode = false
    @Volatile private var articleTitle = ""
    @Volatile private var totalPushesSeen = 0
    @Volatile private var reconnectAttempt = 0

    // Prompt deduplication & stall tracking
    @Volatile private var lastHandledPromptKey = ""
    @Volatile private var lastHandledScreenHash = 0
    @Volatile private var lastPreviewHash = 0
    private val lastActionAtMs = AtomicLong(0L)
    private val lastFrameAtMs = AtomicLong(0L)
    private val sessionStartedAtMs = AtomicLong(0L)

    private var monitorJob: Job? = null
    private var reconnectJob: Job? = null

    fun start(
        username: String,
        password: String,
        target: ArticleTarget,
        refreshIntervalSec: Float = 2.0f,
        showLatestOnStart: Boolean = true,
        kickDuplicateLogin: Boolean = false
    ) {
        stopInternal(resetStatus = false)

        this.username = sanitizeTerminalInput(username).trimEnd(',')
        this.password = password.replace(CONTROL_CHAR_REGEX, "")
        this.target = ArticleTarget(
            board = sanitizeBoardName(target.board),
            keyword = sanitizeTerminalInput(target.keyword).ifBlank { "盤中閒聊" }
        )
        this.refreshIntervalMs = (refreshIntervalSec * 1000L).toLong().coerceIn(1000L, 15000L)
        this.initialPreviewCount = if (showLatestOnStart) 3 else 0
        this.kickDuplicateLogin = kickDuplicateLogin
        this.totalPushesSeen = 0
        this.articleTitle = ""
        this.reconnectAttempt = 0

        running.set(true)
        fatalError.set(false)
        pushParser.reset()

        connectOnce()
    }

    fun updateRefreshInterval(refreshIntervalSec: Float) {
        refreshIntervalMs = (refreshIntervalSec * 1000L).toLong().coerceIn(1000L, 15000L)
    }

    fun updateKickDuplicateLogin(kick: Boolean) {
        kickDuplicateLogin = kick
    }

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
            username = ""
            password = ""
            updateStatus(ConnectionState.IDLE, "已停止")
        }
    }

    private fun connectOnce() {
        if (!running.get()) return

        // Close any leftover socket before opening a new one
        webSocket?.let { oldWs ->
            webSocket = null
            try {
                oldWs.close(1000, "Reconnecting")
            } catch (_: Throwable) {
            }
        }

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

        lateinit var currentWs: WebSocket
        currentWs = okHttpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                if (ws !== webSocket) {
                    ws.close(1000, "Stale socket")
                    return
                }
                Log.d(TAG, "WebSocket opened")
                reconnectAttempt = 0
                val now = System.currentTimeMillis()
                lastFrameAtMs.set(now)
                sessionStartedAtMs.set(now)
                updateStatus(ConnectionState.LOGGING_IN, "已連線，等待 PTT 登入畫面…")
                startStateMachineLoop()
            }

            override fun onMessage(ws: WebSocket, bytes: ByteString) {
                if (ws !== webSocket) return
                val raw = bytes.toByteArray()
                lastFrameAtMs.set(System.currentTimeMillis())
                screen.feedBytes(raw)
                if (!sentPassword) {
                    big5LoginScreen.feedBytes(raw)
                }
            }

            override fun onMessage(ws: WebSocket, text: String) {
                if (ws !== webSocket) return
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
                if (ws !== webSocket) return
                Log.d(TAG, "WebSocket closed: $code $reason")
                if (running.get() && !fatalError.get()) {
                    scheduleReconnect("PTT 連線中斷（$code）")
                }
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (ws !== webSocket) return
                Log.w(TAG, "WebSocket failure: ${t.message}")
                if (running.get() && !fatalError.get()) {
                    scheduleReconnect("連線失敗：${t.message ?: "網路錯誤"}")
                }
            }
        })
        webSocket = currentWs
    }

    private fun resetSessionFlags() {
        sentUsername = false
        sentPassword = false
        sentBoardJump = false
        sentBoardName = false
        sentArticleOpen = false
        enteredArticle = false
        inNativeLiveMode = false
        lastHandledPromptKey = ""
        lastHandledScreenHash = 0
        lastPreviewHash = 0
        lastActionAtMs.set(0L)
        sessionStartedAtMs.set(System.currentTimeMillis())
    }

    private fun startStateMachineLoop() {
        monitorJob?.cancel()
        monitorJob = scope.launch {
            var lastRefreshMs = 0L
            var lastParsedFrameMs = 0L
            var waitingAfterRefresh = false

            while (isActive && running.get() && !fatalError.get()) {
                val now = System.currentTimeMillis()
                val text = combinedScreenText()

                // Keep debug terminal preview continuously synced whenever screen updates
                val preview = screen.getScreenText()
                val previewHash = preview.hashCode()
                if (previewHash != lastPreviewHash) {
                    lastPreviewHash = previewHash
                    _status.value = _status.value.copy(screenPreview = preview)
                }

                if (!enteredArticle) {
                    // Watchdog: if stuck in login/navigation for too long, cleanly reconnect
                    if (now - sessionStartedAtMs.get() > NAV_STALL_TIMEOUT_MS &&
                        now - lastFrameAtMs.get() > 6_000L
                    ) {
                        Log.w(TAG, "Login/navigation stalled; reconnecting")
                        scheduleReconnect("登入或進板逾時")
                        return@launch
                    }
                    stepNavigation(text, now)
                    delay(220L)
                    continue
                }

                // === MONITORING STATE ===
                val lines = screen.getLines()
                val statusLine = lines.lastOrNull().orEmpty()

                // Handle PTT's live-mode confirmation prompt if it ever appears while monitoring
                if (isLiveModePrompt(text)) {
                    if (canActOnPrompt("live_prompt_mon", text.hashCode(), now)) {
                        sendKeys("y\r")
                        inNativeLiveMode = true
                        waitingAfterRefresh = false
                        updateStatus(ConnectionState.MONITORING, "進入 PTT 原生實況模式…", now)
                    }
                    delay(200L)
                    continue
                }

                // Recover cleanly if we accidentally dropped back to board list (avoid triggering mid-refresh)
                if (!waitingAfterRefresh &&
                    (now - lastFrameAtMs.get() >= 500L) &&
                    isBoardListScreen(text)
                ) {
                    Log.w(TAG, "Detected board list while monitoring; re-opening article")
                    enteredArticle = false
                    sentArticleOpen = false
                    inNativeLiveMode = false
                    waitingAfterRefresh = false
                    delay(250L)
                    continue
                }

                // Check whether PTT native Live Mode ("實況") is active on row 24
                if (isNativeLiveModeStatusBar(statusLine)) {
                    if (!inNativeLiveMode) {
                        inNativeLiveMode = true
                        waitingAfterRefresh = false
                        updateStatus(
                            state = ConnectionState.MONITORING,
                            message = "PTT 原生實況模式即時推播中",
                            lastUpdateMs = now
                        )
                    }

                    val frameTs = lastFrameAtMs.get()
                    if (frameTs > lastParsedFrameMs && (now - frameTs) >= 120L) {
                        lastParsedFrameMs = frameTs
                        emitPushesFromScreen(lines, now, "PTT 原生實況模式即時推播中")
                    }
                    delay(150L)
                    continue
                }

                // If we thought we were in native Live Mode, try pressing 'v' once to re-enter
                if (inNativeLiveMode && isArticleViewerScreen(text)) {
                    inNativeLiveMode = false
                    if (canActOnPrompt("reenter_live_v", text.hashCode(), now)) {
                        sendKeys("v")
                        delay(450L)
                        continue
                    }
                }

                // === FALLBACK REFRESH MODE (`q` -> `r` -> `$`) ===
                if (waitingAfterRefresh) {
                    val frameSettled = (now - lastFrameAtMs.get()) >= 160L
                    val atBottom = statusLine.contains("100%") || statusLine.contains("目前顯示")
                    val waitedLongEnough = (now - lastRefreshMs) >= 1200L

                    if ((atBottom && frameSettled) || waitedLongEnough) {
                        emitPushesFromScreen(
                            lines = lines,
                            now = now,
                            statusMessage = "即時監控中（每 ${"%.1f".format(refreshIntervalMs / 1000f)} 秒刷新）"
                        )
                        waitingAfterRefresh = false
                        lastRefreshMs = now
                    }
                    delay(120L)
                    continue
                }

                if (now - lastRefreshMs >= refreshIntervalMs) {
                    sendKeys("q")
                    delay(140L)
                    if (isLiveModePrompt(screen.getScreenText())) {
                        sendKeys("y\r")
                        delay(350L)
                        continue
                    }
                    sendKeys("r")
                    delay(180L)
                    if (isLiveModePrompt(screen.getScreenText())) {
                        sendKeys("y\r")
                        delay(350L)
                        continue
                    }
                    sendKeys("$")
                    lastRefreshMs = System.currentTimeMillis()
                    waitingAfterRefresh = true
                }

                delay(120L)
            }
        }
    }

    private fun emitPushesFromScreen(lines: List<String>, now: Long, statusMessage: String) {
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
            message = statusMessage,
            lastUpdateMs = now
        )
    }

    private suspend fun stepNavigation(text: String, now: Long) {
        val screenHash = text.hashCode()

        // 1. Auth & system error checks
        when {
            text.contains("密碼不對") || text.contains("無此帳號") || text.contains("錯誤的代號") -> {
                fatalError.set(true)
                running.set(false)
                updateStatus(ConnectionState.ERROR, "PTT 帳號或密碼錯誤，請檢查後重試")
                webSocket?.close(1000, "Auth failed")
                return
            }
            text.contains("登入太頻繁") || text.contains("請勿頻繁登入") -> {
                scheduleReconnect("PTT 提示登入太頻繁", minDelayMs = 12_000L)
                return
            }
            text.contains("重複登入過多") || text.contains("已達同時登入上限") -> {
                fatalError.set(true)
                running.set(false)
                updateStatus(
                    ConnectionState.ERROR,
                    "同時登入數已達上限，請關閉其他 PTT 連線，或在設定開啟「重複登入時踢掉其他連線」"
                )
                webSocket?.close(1000, "Too many sessions")
                return
            }
        }

        // Brief throttle between distinct automated steps
        if (now - lastActionAtMs.get() < 300L) return

        // 2. Username prompt -> send `username,\r` to negotiate UTF-8
        if (!sentUsername && (text.contains("請輸入代號") || text.contains("guest"))) {
            sentUsername = true
            markActed("username", screenHash, now)
            updateStatus(ConnectionState.LOGGING_IN, "送出帳號並啟用 UTF-8 模式…")
            sendKeys("${username},\r")
            screen.setUtf8Mode(true)
            return
        }

        // 3. Password prompt
        if (sentUsername && !sentPassword && (text.contains("請輸入您的密碼") || text.contains("密碼:"))) {
            sentPassword = true
            markActed("password", screenHash, now)
            updateStatus(ConnectionState.LOGGING_IN, "驗證密碼中…")
            sendUtf8Bytes("${password}\r")
            return
        }

        // 4. Post-login interactive prompts (each debounced by screen hash so we NEVER double-send!)
        if (sentPassword) {
            if (text.contains("刪除其他重複登入") || text.contains("重複登入的連線嗎")) {
                if (canActOnPrompt("dup_login", screenHash, now)) {
                    val reply = if (kickDuplicateLogin) "y\r" else "n\r"
                    val msg = if (kickDuplicateLogin) {
                        "偵測到重複登入，正在踢除其他連線…"
                    } else {
                        "偵測到重複登入，保留其他 PTT 連線中…"
                    }
                    updateStatus(ConnectionState.LOGGING_IN, msg)
                    sendKeys(reply)
                }
                return
            }

            if (text.contains("錯誤嘗試")) {
                if (canActOnPrompt("err_log", screenHash, now)) {
                    updateStatus(ConnectionState.LOGGING_IN, "跳過錯誤嘗試紀錄提示…")
                    sendKeys("n\r")
                }
                return
            }

            if (text.contains("尚未完成")) {
                if (canActOnPrompt("unfinished", screenHash, now)) {
                    sendKeys("q\r")
                }
                return
            }

            if (isLiveModePrompt(text)) {
                if (canActOnPrompt("live_prompt", screenHash, now)) {
                    updateStatus(ConnectionState.OPENING_ARTICLE, "進入 PTT 原生實況模式…")
                    sendKeys("y\r")
                }
                return
            }

            if (text.contains("單一小時上線人次") && text.contains("單日上線人次")) {
                if (canActOnPrompt("stats_screen", screenHash, now)) {
                    updateStatus(ConnectionState.LOGGING_IN, "跳過上線統計畫面…")
                    sendKeys("q")
                }
                return
            }

            if (text.contains("任意鍵")) {
                if (canActOnPrompt("any_key", screenHash, now)) {
                    updateStatus(ConnectionState.LOGGING_IN, "跳過進站歡迎畫面…")
                    sendKeys("\r")
                }
                return
            }
        }

        // 5. Article viewer opened -> jump to bottom, capture baseline, and enable native Live Mode (`v`)!
        if (sentArticleOpen && isArticleViewerScreen(text)) {
            markActed("enter_article", screenHash, now)
            val lines = screen.getLines()
            PttPushParser.extractArticleTitle(lines)?.let { articleTitle = it }

            val bottomStatus = lines.lastOrNull().orEmpty()
            val alreadyLive = isNativeLiveModeStatusBar(bottomStatus)

            if (!alreadyLive) {
                sendKeys("$")
                delay(350L)
            }

            val bottomLines = screen.getLines()
            val initialPushes = pushParser.extractNewPushes(bottomLines, initialPreviewCount)
            if (initialPushes.isNotEmpty()) {
                totalPushesSeen += initialPushes.size
                for (push in initialPushes) {
                    _pushes.tryEmit(push)
                    onPushReceived(push)
                }
            }

            // Activate PTT's official native Live Mode (`v`) to stream new pushes without `qr$` spam!
            if (!alreadyLive) {
                sendKeys("v")
                delay(450L)
            }

            val postLiveStatusLine = screen.getLines().lastOrNull().orEmpty()
            inNativeLiveMode = isNativeLiveModeStatusBar(postLiveStatusLine)
            enteredArticle = true
            updateStatus(
                state = ConnectionState.MONITORING,
                message = if (inNativeLiveMode) {
                    "已進入 PTT 原生實況模式，即時推播推文中！"
                } else {
                    "已進入文章，開始即時監控推文！"
                },
                lastUpdateMs = System.currentTimeMillis()
            )
            return
        }

        // 6. Inside target board -> search latest matching article by keyword
        if (sentBoardName && isBoardListScreen(text) && !sentArticleOpen) {
            sentArticleOpen = true
            markActed("open_article", screenHash, now)
            updateStatus(ConnectionState.OPENING_ARTICLE, "搜尋「${target.keyword}」最新文章…")
            sendUtf8Bytes("/${target.keyword}\r")
            delay(650L)
            val afterSearch = screen.getScreenText()
            if (afterSearch.contains("找不到") || afterSearch.contains("沒有")) {
                fatalError.set(true)
                running.set(false)
                updateStatus(ConnectionState.ERROR, "在 ${target.board} 板找不到包含「${target.keyword}」的文章")
                webSocket?.close(1000, "Keyword not found")
                return
            }
            sendKeys("$")
            delay(250L)
            sendKeys("\r")
            return
        }

        // 7. Board name prompt after pressing `s`
        if (sentBoardJump && !sentBoardName && text.contains("請輸入看板名稱")) {
            sentBoardName = true
            markActed("board_name", screenHash, now)
            updateStatus(ConnectionState.ENTERING_BOARD, "進入 ${target.board} 板…")
            sendKeys("${target.board}\r")
            return
        }

        // 8. Main menu (or Favorites / Class) reached -> press `s` to jump to board
        if (sentPassword && !sentBoardJump && isNavigableMenuScreen(text)) {
            sentBoardJump = true
            markActed("board_jump", screenHash, now)
            updateStatus(ConnectionState.ENTERING_BOARD, "登入成功，切換至 ${target.board} 板…")
            sendKeys("s")
            return
        }

        // 9. Recovery: if stuck on an unexpected sub-screen after password, step back with `q`
        if (sentPassword && !sentBoardJump &&
            (now - lastActionAtMs.get() > 4_000L) &&
            (now - lastFrameAtMs.get() > 1_500L) &&
            !text.contains("請輸入您的密碼")
        ) {
            if (canActOnPrompt("menu_recover", screenHash, now)) {
                sendKeys("q")
            }
        }
    }

    private fun canActOnPrompt(promptKey: String, screenHash: Int, now: Long): Boolean {
        val samePromptAndScreen = (promptKey == lastHandledPromptKey && screenHash == lastHandledScreenHash)
        if (samePromptAndScreen && (now - lastActionAtMs.get()) < SAME_SCREEN_RETRY_MS) {
            return false
        }
        markActed(promptKey, screenHash, now)
        return true
    }

    private fun markActed(promptKey: String, screenHash: Int, now: Long) {
        lastHandledPromptKey = promptKey
        lastHandledScreenHash = screenHash
        lastActionAtMs.set(now)
    }

    private fun combinedScreenText(): String {
        val primary = screen.getScreenText()
        return if (!sentPassword) {
            primary + "\n" + big5LoginScreen.getScreenText()
        } else {
            primary
        }
    }

    private fun sendKeys(asciiKeys: String) {
        sendRawBytes(asciiKeys.toByteArray(Charsets.US_ASCII))
    }

    private fun sendUtf8Bytes(text: String) {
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

    private fun scheduleReconnect(reason: String, minDelayMs: Long = 2_000L) {
        if (!running.get() || fatalError.get()) return
        monitorJob?.cancel()
        reconnectJob?.cancel()

        reconnectAttempt++
        val expBackoff = (2000L * (1L shl (reconnectAttempt - 1).coerceAtMost(4))).coerceAtMost(30_000L)
        val backoffMs = maxOf(minDelayMs, expBackoff)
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
        val label = if (articleTitle.isNotBlank()) {
            articleTitle
        } else {
            "搜尋：${target.keyword}"
        }
        val preview = screen.getScreenText()
        lastPreviewHash = preview.hashCode()
        _status.value = StatusSnapshot(
            state = state,
            message = message,
            board = target.board,
            articleLabel = label,
            totalPushesSeen = totalPushesSeen,
            lastUpdateEpochMs = lastUpdateMs,
            screenPreview = preview
        )
    }
}
