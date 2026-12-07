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

/**
 * Foreground Service managing:
 * 1. The full-screen touch-through transparent [DanmakuOverlayView] drawn above any app.
 * 2. The persistent [PttWebSocketClient] connection to `wss://ws.ptt.cc/bbs`.
 * 3. Notification controls for quick Pause / Resume / Stop from anywhere.
 */
class DanmakuOverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var windowManager: WindowManager? = null
    private var overlayView: DanmakuOverlayView? = null
    private var pttClient: PttWebSocketClient? = null
    private var statusCollectorJob: Job? = null
    private var configCollectorJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        pttClient = PttWebSocketClient { push ->
            DanmakuRepository.recordPush(push)
            overlayView?.enqueuePush(push)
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
            ACTION_STOP -> handleStop()
            ACTION_TOGGLE_PAUSE -> handleTogglePause()
            ACTION_TEST_DANMAKU -> handleTestDanmaku()
            else -> {
                if (!DanmakuRepository.isServiceRunning.value) {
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
            stopSelf()
            return
        }

        startForegroundCompat(buildNotification(DanmakuRepository.status.value))
        ensureOverlayAttached()
        DanmakuRepository.setServiceRunning(true)
        DanmakuRepository.clearHistory()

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

        val cfg = DanmakuRepository.config.value
        pttClient?.start(
            username = username,
            password = password,
            target = target,
            refreshIntervalSec = cfg.refreshIntervalSec,
            showLatestOnStart = cfg.showLatestOnStart
        )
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

        if (!DanmakuRepository.isServiceRunning.value) {
            startForegroundCompat(
                buildNotification(
                    StatusSnapshot(
                        state = ConnectionState.IDLE,
                        message = "測試彈幕模式（透明覆蓋預覽中）"
                    )
                )
            )
            ensureOverlayAttached()
            DanmakuRepository.setServiceRunning(true)
        }

        val samples = listOf(
            PttPush(PushTag.PUSH, "tsmc2330", "噴噴噴！台積電直接鎖漲停啦！！", "09:01"),
            PttPush(PushTag.BOO, "emptyhand", "丸子 又套在山頂吹風了 995", "09:01"),
            PttPush(PushTag.ARROW, "stockking", "這波透明彈幕蓋在看盤軟體上完全不擋觸控！", "09:02"),
            PttPush(PushTag.PUSH, "nvda999", "開高走高 各位抓穩了起飛囉～", "09:02")
        )
        samples.forEach { push ->
            DanmakuRepository.recordPush(push)
            overlayView?.enqueuePush(push)
        }
    }

    private fun handleTogglePause() {
        val client = pttClient ?: return
        if (!client.isRunning()) return
        val nextPaused = !client.isPaused()
        client.setPaused(nextPaused)
        if (nextPaused) {
            overlayView?.clearAll()
        }
    }

    private fun handleStop() {
        pttClient?.stop()
        detachOverlay()
        DanmakuRepository.setServiceRunning(false)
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
        if (!DanmakuRepository.isServiceRunning.value) return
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

        val pauseIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DanmakuOverlayService::class.java).setAction(ACTION_TOGGLE_PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, DanmakuOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val isPaused = snapshot.state == ConnectionState.PAUSED
        val title = buildString {
            append("PTT 股板彈幕")
            if (snapshot.articleLabel.isNotBlank()) {
                append(" · ")
                append(snapshot.articleLabel)
            }
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText("${snapshot.message}（已收 ${snapshot.totalPushesSeen} 推）")
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                0,
                if (isPaused) "繼續" else "暫停",
                pauseIntent
            )
            .addAction(0, "停止", stopIntent)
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
        handleStop()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        statusCollectorJob?.cancel()
        configCollectorJob?.cancel()
        pttClient?.destroy()
        detachOverlay()
        DanmakuRepository.setServiceRunning(false)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "ptt_danmaku_overlay_channel"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.pttstock.danmaku.action.START"
        const val ACTION_STOP = "com.pttstock.danmaku.action.STOP"
        const val ACTION_TOGGLE_PAUSE = "com.pttstock.danmaku.action.TOGGLE_PAUSE"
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

        fun togglePause(context: Context) {
            val intent = Intent(context, DanmakuOverlayService::class.java).setAction(ACTION_TOGGLE_PAUSE)
            context.startService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, DanmakuOverlayService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }
    }
}
