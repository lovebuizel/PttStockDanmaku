package com.pttstock.danmaku.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.pttstock.danmaku.MainActivity
import com.pttstock.danmaku.R
import com.pttstock.danmaku.ptt.ArticleTarget
import com.pttstock.danmaku.ptt.ConnectionState
import com.pttstock.danmaku.ptt.ImageUrlExtractor
import com.pttstock.danmaku.ptt.PttPush
import com.pttstock.danmaku.ptt.PttWebSocketClient
import com.pttstock.danmaku.ptt.PushTag
import com.pttstock.danmaku.ptt.StatusSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Foreground Service managing:
 * 1. The full-screen touch-through transparent [DanmakuOverlayView] drawn above any app.
 * 2. The persistent [PttWebSocketClient] connection to `wss://ws.ptt.cc/bbs`.
 * 3. Notification controls:
 *    - Left button: toggles between "停止彈幕" (detaches overlay & stops PTT without closing service)
 *      and "啟動彈幕" (re-attaches overlay & restarts monitoring using last settings).
 *    - Right button: "關閉" (fully shuts down the service and removes the notification).
 */
class DanmakuOverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var windowManager: WindowManager? = null
    private var overlayView: DanmakuOverlayView? = null
    private var pttClient: PttWebSocketClient? = null
    private val imageLoader = DanmakuImageLoader()
    private var statusCollectorJob: Job? = null
    private var configCollectorJob: Job? = null

    private var isForegroundActive = false
    private var isTestModeOnly = false

    // Remember last session config so the notification's "啟動彈幕" button can re-start directly
    private var lastUsername: String = ""
    private var lastPassword: String = ""
    private var lastTarget: ArticleTarget? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        pttClient = PttWebSocketClient { push ->
            dispatchPushToOverlay(push)
        }

        statusCollectorJob = serviceScope.launch {
            pttClient?.status?.collect { snapshot ->
                DanmakuRepository.updateStatus(snapshot)
                updateNotification(snapshot)
            }
        }

        configCollectorJob = serviceScope.launch {
            DanmakuRepository.config.collect { cfg ->
                overlayView?.updateConfig(cfg)
                pttClient?.updateRefreshInterval(cfg.refreshIntervalSec)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_STOP_DANMAKU -> handleStopDanmaku()
            ACTION_RESUME_DANMAKU -> handleResumeDanmaku()
            ACTION_CLOSE_SERVICE -> handleCloseService()
            ACTION_TEST_DANMAKU -> handleTestDanmaku()
            else -> {
                if (!isForegroundActive) {
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun handleStart(intent: Intent) {
        if (!Settings.canDrawOverlays(this)) {
            DanmakuRepository.updateStatus(
                StatusSnapshot(
                    state = ConnectionState.ERROR,
                    message = "尚未授予「顯示在其他應用程式上層」權限"
                )
            )
            if (!isForegroundActive) stopSelf()
            return
        }

        val username = intent.getStringExtra(EXTRA_USERNAME).orEmpty()
        val password = intent.getStringExtra(EXTRA_PASSWORD).orEmpty()
        val board = intent.getStringExtra(EXTRA_BOARD).orEmpty().ifBlank { "Stock" }
        val mode = intent.getStringExtra(EXTRA_MODE).orEmpty()
        val value = intent.getStringExtra(EXTRA_TARGET_VALUE).orEmpty()

        val target = if (mode == MODE_AID) {
            ArticleTarget.ByAid(board = board, aid = value)
        } else {
            ArticleTarget.ByKeyword(board = board, keyword = value.ifBlank { "盤中閒聊" })
        }

        val sameRunningSession = pttClient?.isRunning() == true &&
            !isTestModeOnly &&
            username == lastUsername &&
            password == lastPassword &&
            target == lastTarget

        lastUsername = username
        lastPassword = password
        lastTarget = target
        isTestModeOnly = false

        if (sameRunningSession) {
            DanmakuRepository.setDanmakuActive(true)
            if (!isForegroundActive) {
                startForegroundCompat(buildNotification(DanmakuRepository.status.value))
                isForegroundActive = true
            }
            ensureOverlayAttached()
            updateNotification(DanmakuRepository.status.value)
        } else {
            startMonitoringSession(username, password, target, clearHistory = true)
        }
    }

    private fun startMonitoringSession(
        username: String,
        password: String,
        target: ArticleTarget,
        clearHistory: Boolean
    ) {
        DanmakuRepository.setDanmakuActive(true)
        if (!isForegroundActive) {
            startForegroundCompat(buildNotification(DanmakuRepository.status.value))
            isForegroundActive = true
        }
        ensureOverlayAttached()
        if (clearHistory) {
            DanmakuRepository.clearHistory()
        }

        val cfg = DanmakuRepository.config.value
        pttClient?.start(
            username = username,
            password = password,
            target = target,
            refreshIntervalSec = cfg.refreshIntervalSec,
            showLatestOnStart = cfg.showLatestOnStart
        )
        updateNotification(DanmakuRepository.status.value)
    }

    private fun handleStopDanmaku() {
        // Keep PTT WebSocket connection alive; only detach the overlay window
        DanmakuRepository.setDanmakuActive(false)
        detachOverlay()
        updateNotification(DanmakuRepository.status.value)
    }

    private fun handleResumeDanmaku() {
        if (!Settings.canDrawOverlays(this)) {
            val errSnapshot = StatusSnapshot(
                state = ConnectionState.ERROR,
                message = "尚未授予「顯示在其他應用程式上層」權限"
            )
            DanmakuRepository.updateStatus(errSnapshot)
            updateNotification(errSnapshot)
            return
        }

        if (pttClient?.isRunning() == true && !isTestModeOnly) {
            DanmakuRepository.setDanmakuActive(true)
            ensureOverlayAttached()
            updateNotification(DanmakuRepository.status.value)
            return
        }

        val target = lastTarget
        if (!isTestModeOnly && target != null && lastUsername.isNotBlank() && lastPassword.isNotBlank()) {
            startMonitoringSession(lastUsername, lastPassword, target, clearHistory = false)
        } else {
            handleTestDanmaku()
        }
    }

    private fun handleTestDanmaku() {
        if (!Settings.canDrawOverlays(this)) {
            DanmakuRepository.updateStatus(
                StatusSnapshot(
                    state = ConnectionState.ERROR,
                    message = "請先開啟懸浮視窗權限再測試彈幕"
                )
            )
            return
        }

        if (lastTarget == null) {
            isTestModeOnly = true
        }

        val testSnapshot = StatusSnapshot(
            state = ConnectionState.IDLE,
            message = "測試彈幕模式（透明覆蓋預覽中）"
        )
        DanmakuRepository.setDanmakuActive(true)
        if (!isForegroundActive) {
            startForegroundCompat(buildNotification(testSnapshot))
            isForegroundActive = true
        } else {
            updateNotification(testSnapshot)
        }
        ensureOverlayAttached()

        val samples = listOf(
            PttPush(PushTag.PUSH, "tsmc2330", "噴噴噴！台積電直接鎖漲停啦！！", "09:01"),
            PttPush(PushTag.BOO, "emptyhand", "丸子 又套在山頂吹風了 995", "09:01"),
            PttPush(PushTag.ARROW, "stockking", "今天量縮震盪，大家手腳綁好別亂追！", "09:02"),
            PttPush(PushTag.PUSH, "chartmaster", "對帳單來了 https://picsum.photos/id/1015/240/160.jpg", "09:03"),
            PttPush(PushTag.PUSH, "nvda999", "開高走高 各位抓穩了起飛囉～", "09:03")
        )
        samples.forEach { push ->
            dispatchPushToOverlay(push)
        }
    }

    private fun dispatchPushToOverlay(push: PttPush) {
        DanmakuRepository.recordPush(push)
        val view = overlayView ?: return

        val showImages = DanmakuRepository.config.value.showImages
        val extracted = if (showImages) ImageUrlExtractor.extract(push.content) else null
        if (extracted == null) {
            view.enqueuePush(push)
            return
        }

        serviceScope.launch {
            val bitmap = withTimeoutOrNull(4500L) {
                imageLoader.loadBitmap(extracted.imageUrl, extracted.fallbackUrl)
            }
            val currentView = overlayView ?: return@launch
            if (bitmap != null) {
                currentView.enqueuePush(
                    push = push,
                    displayText = extracted.displayText,
                    bitmap = bitmap
                )
            } else {
                currentView.enqueuePush(push)
            }
        }
    }

    private fun handleCloseService() {
        isForegroundActive = false
        pttClient?.stop()
        detachOverlay()
        DanmakuRepository.setDanmakuActive(false)
        DanmakuRepository.updateStatus(StatusSnapshot(ConnectionState.IDLE, "已停止"))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun ensureOverlayAttached() {
        if (overlayView != null) return

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val view = DanmakuOverlayView(this).apply {
            updateConfig(DanmakuRepository.config.value)
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        wm.addView(view, params)
        overlayView = view
    }

    private fun detachOverlay() {
        val view = overlayView ?: return
        try {
            windowManager?.removeView(view)
        } catch (_: Throwable) {
        }
        overlayView = null
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(snapshot: StatusSnapshot) {
        if (!isForegroundActive) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(snapshot))
    }

    private fun buildNotification(snapshot: StatusSnapshot): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val isDanmakuActive = DanmakuRepository.isDanmakuActive.value
        val leftActionIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DanmakuOverlayService::class.java).setAction(
                if (isDanmakuActive) ACTION_STOP_DANMAKU else ACTION_RESUME_DANMAKU
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val leftActionLabel = if (isDanmakuActive) "停止彈幕" else "啟動彈幕"

        val closeIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, DanmakuOverlayService::class.java).setAction(ACTION_CLOSE_SERVICE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = buildString {
            append("PTT 股板彈幕")
            if (snapshot.articleLabel.isNotBlank()) {
                append(" · ")
                append(snapshot.articleLabel)
            }
        }

        val contentText = if (isDanmakuActive) {
            "${snapshot.message}（已收 ${snapshot.totalPushesSeen} 推）"
        } else if (pttClient?.isRunning() == true) {
            "彈幕已停止（PTT 連線保持中 · 已收 ${snapshot.totalPushesSeen} 推）"
        } else {
            "彈幕已停止，點「啟動彈幕」可再次開啟"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(contentText)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, leftActionLabel, leftActionIntent)
            .addAction(0, "關閉", closeIntent)
            .build()
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        handleCloseService()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        isForegroundActive = false
        statusCollectorJob?.cancel()
        configCollectorJob?.cancel()
        pttClient?.destroy()
        imageLoader.shutdown()
        detachOverlay()
        DanmakuRepository.setDanmakuActive(false)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "ptt_danmaku_overlay_channel"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.pttstock.danmaku.action.START"
        const val ACTION_STOP_DANMAKU = "com.pttstock.danmaku.action.STOP_DANMAKU"
        const val ACTION_RESUME_DANMAKU = "com.pttstock.danmaku.action.RESUME_DANMAKU"
        const val ACTION_CLOSE_SERVICE = "com.pttstock.danmaku.action.CLOSE_SERVICE"
        const val ACTION_TEST_DANMAKU = "com.pttstock.danmaku.action.TEST_DANMAKU"

        const val EXTRA_USERNAME = "extra_username"
        const val EXTRA_PASSWORD = "extra_password"
        const val EXTRA_BOARD = "extra_board"
        const val EXTRA_MODE = "extra_mode"
        const val EXTRA_TARGET_VALUE = "extra_target_value"

        const val MODE_AID = "aid"
        const val MODE_KEYWORD = "keyword"

        fun startMonitoring(
            context: Context,
            username: String,
            password: String,
            target: ArticleTarget
        ) {
            val intent = Intent(context, DanmakuOverlayService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_USERNAME, username)
                putExtra(EXTRA_PASSWORD, password)
                putExtra(EXTRA_BOARD, target.board)
                when (target) {
                    is ArticleTarget.ByAid -> {
                        putExtra(EXTRA_MODE, MODE_AID)
                        putExtra(EXTRA_TARGET_VALUE, target.aid)
                    }
                    is ArticleTarget.ByKeyword -> {
                        putExtra(EXTRA_MODE, MODE_KEYWORD)
                        putExtra(EXTRA_TARGET_VALUE, target.keyword)
                    }
                }
            }
            context.startForegroundService(intent)
        }

        fun sendTestDanmaku(context: Context) {
            val intent = Intent(context, DanmakuOverlayService::class.java).setAction(ACTION_TEST_DANMAKU)
            context.startForegroundService(intent)
        }

        fun stopDanmaku(context: Context) {
            val intent = Intent(context, DanmakuOverlayService::class.java).setAction(ACTION_STOP_DANMAKU)
            context.startService(intent)
        }
    }
}
