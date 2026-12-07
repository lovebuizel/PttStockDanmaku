package com.pttstock.danmaku.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.pttstock.danmaku.overlay.DanmakuConfig

/**
 * Persists user settings and securely stores PTT credentials on-device using
 * Android Keystore backed [EncryptedSharedPreferences].
 */
class AppPreferences(context: Context) {

    private val appContext = context.applicationContext

    private val settingsPrefs: SharedPreferences =
        appContext.getSharedPreferences("danmaku_settings", Context.MODE_PRIVATE)

    private val securePrefs: SharedPreferences by lazy {
        try {
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                appContext,
                "ptt_credentials_secure",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (_: Throwable) {
            // Fallback for broken/unsupported emulator keystores
            appContext.getSharedPreferences("ptt_credentials_fallback", Context.MODE_PRIVATE)
        }
    }

    var rememberCredentials: Boolean
        get() = settingsPrefs.getBoolean("remember_creds", true)
        set(value) = settingsPrefs.edit().putBoolean("remember_creds", value).apply()

    fun loadUsername(): String = securePrefs.getString("ptt_user", "").orEmpty()

    fun loadPassword(): String = securePrefs.getString("ptt_pass", "").orEmpty()

    fun saveCredentials(username: String, password: String) {
        if (rememberCredentials) {
            securePrefs.edit()
                .putString("ptt_user", username)
                .putString("ptt_pass", password)
                .apply()
        } else {
            clearCredentials()
        }
    }

    fun clearCredentials() {
        securePrefs.edit().clear().apply()
    }

    var lastArticleInput: String
        get() = settingsPrefs.getString("last_article_input", "").orEmpty()
        set(value) = settingsPrefs.edit().putString("last_article_input", value).apply()

    var lastBoard: String
        get() = settingsPrefs.getString("last_board", "Stock").orEmpty().ifBlank { "Stock" }
        set(value) = settingsPrefs.edit().putString("last_board", value).apply()

    var lastKeyword: String
        get() = settingsPrefs.getString("last_keyword", "盤中閒聊").orEmpty()
        set(value) = settingsPrefs.edit().putString("last_keyword", value).apply()

    var useKeywordMode: Boolean
        get() = settingsPrefs.getBoolean("use_keyword_mode", false)
        set(value) = settingsPrefs.edit().putBoolean("use_keyword_mode", value).apply()

    fun loadDanmakuConfig(): DanmakuConfig = DanmakuConfig(
        textSizeSp = settingsPrefs.getFloat("cfg_text_size", 18f),
        scrollDurationSec = settingsPrefs.getFloat("cfg_duration", 7.5f),
        opacity = settingsPrefs.getFloat("cfg_opacity", 0.92f),
        areaFraction = settingsPrefs.getFloat("cfg_area", 0.40f),
        topOffsetDp = settingsPrefs.getFloat("cfg_top_offset", 32f),
        showAuthor = settingsPrefs.getBoolean("cfg_show_author", true),
        refreshIntervalSec = settingsPrefs.getFloat("cfg_refresh_sec", 2.0f),
        showLatestOnStart = settingsPrefs.getBoolean("cfg_show_latest", true)
    )

    fun saveDanmakuConfig(cfg: DanmakuConfig) {
        settingsPrefs.edit()
            .putFloat("cfg_text_size", cfg.textSizeSp)
            .putFloat("cfg_duration", cfg.scrollDurationSec)
            .putFloat("cfg_opacity", cfg.opacity)
            .putFloat("cfg_area", cfg.areaFraction)
            .putFloat("cfg_top_offset", cfg.topOffsetDp)
            .putBoolean("cfg_show_author", cfg.showAuthor)
            .putFloat("cfg_refresh_sec", cfg.refreshIntervalSec)
            .putBoolean("cfg_show_latest", cfg.showLatestOnStart)
            .apply()
    }
}
