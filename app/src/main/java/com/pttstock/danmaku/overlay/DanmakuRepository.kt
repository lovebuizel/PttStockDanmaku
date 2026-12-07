package com.pttstock.danmaku.overlay

import com.pttstock.danmaku.ptt.PttPush
import com.pttstock.danmaku.ptt.StatusSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process state holder shared between [DanmakuOverlayService] and the Compose UI.
 * Also provides an in-memory single-use credential handoff so passwords are never placed
 * inside Android Intent extras.
 */
object DanmakuRepository {

    private const val MAX_HISTORY = 50

    private val _status = MutableStateFlow(StatusSnapshot())
    val status: StateFlow<StatusSnapshot> = _status.asStateFlow()

    private val _recentPushes = MutableStateFlow<List<PttPush>>(emptyList())
    val recentPushes: StateFlow<List<PttPush>> = _recentPushes.asStateFlow()

    private val _isDanmakuActive = MutableStateFlow(false)
    val isDanmakuActive: StateFlow<Boolean> = _isDanmakuActive.asStateFlow()

    private val _config = MutableStateFlow(DanmakuConfig())
    val config: StateFlow<DanmakuConfig> = _config.asStateFlow()

    @Volatile
    private var stagedCredentials: Pair<String, String>? = null

    fun stageCredentials(username: String, password: String) {
        stagedCredentials = username to password
    }

    fun consumeCredentials(): Pair<String, String>? {
        val creds = stagedCredentials
        stagedCredentials = null
        return creds
    }

    fun clearStagedCredentials() {
        stagedCredentials = null
    }

    fun updateStatus(snapshot: StatusSnapshot) {
        _status.value = snapshot
    }

    fun setDanmakuActive(active: Boolean) {
        _isDanmakuActive.value = active
    }

    fun recordPush(push: PttPush) {
        val updated = (listOf(push) + _recentPushes.value).take(MAX_HISTORY)
        _recentPushes.value = updated
    }

    fun clearHistory() {
        _recentPushes.value = emptyList()
    }

    fun updateConfig(config: DanmakuConfig) {
        _config.value = config
    }
}
