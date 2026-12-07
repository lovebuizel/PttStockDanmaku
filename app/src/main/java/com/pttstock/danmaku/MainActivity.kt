package com.pttstock.danmaku

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.pttstock.danmaku.data.AppPreferences
import com.pttstock.danmaku.overlay.DanmakuOverlayService
import com.pttstock.danmaku.overlay.DanmakuRepository
import com.pttstock.danmaku.ui.MainScreen
import com.pttstock.danmaku.ui.PttDanmakuTheme

class MainActivity : ComponentActivity() {

    private lateinit var prefs: AppPreferences

    private var hasOverlayPermission by mutableStateOf(false)
    private var hasNotificationPermission by mutableStateOf(true)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotificationPermission = granted
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        prefs = AppPreferences(this)
        DanmakuRepository.updateConfig(prefs.loadDanmakuConfig())
        refreshPermissions()

        setContent {
            PttDanmakuTheme {
                MainScreen(
                    prefs = prefs,
                    hasOverlayPermission = hasOverlayPermission,
                    hasNotificationPermission = hasNotificationPermission,
                    onRequestOverlayPermission = { openOverlaySettings() },
                    onOpenAppInfoSettings = { openAppInfoSettings() },
                    onRequestNotificationPermission = { requestNotificationPermission() },
                    onStartService = { user, pass, target ->
                        DanmakuOverlayService.startMonitoring(this, user, pass, target)
                    },
                    onStopService = { DanmakuOverlayService.stop(this) },
                    onTogglePause = { DanmakuOverlayService.togglePause(this) },
                    onSendTestDanmaku = { DanmakuOverlayService.sendTestDanmaku(this) }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
    }

    private fun refreshPermissions() {
        hasOverlayPermission = Settings.canDrawOverlays(this)
        hasNotificationPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    private fun openAppInfoSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
