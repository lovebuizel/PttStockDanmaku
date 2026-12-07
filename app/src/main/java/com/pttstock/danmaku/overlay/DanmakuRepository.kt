package com.pttstock.danmaku.overlay

import com.pttstock.danmaku.ptt.ConnectionState
import com.pttstock.danmaku.ptt.PttPush
import com.pttstock.danmaku.ptt.StatusSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process state holder shared between [DanmakuOverlayService] and the Compose UI.
 */
object DanmakuRepository {

    private const val MAX_HISTORY = 50

    private val _status = MutableStateFlow(StatusSnapshot())
    val status: StateFlow<StatusSnapshot> = _status.asStateFlow()

    private val _recentPushes = MutableStateFlow<List<PttPush>>(emptyList())
    val recentPushes: StateFlow<List<PttPush>> = _recentPushes.asStateFlow()

    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    private val _config = MutableStateFlow(DanmakuConfig())
    val config: StateFlow<DanmakuConfig> = _config.asStateFlow()

    fun updateStatus(snapshot: StatusSnapshot) {
        _status.value = snapshot
    }

    fun setServiceRunning(running: Boolean) {
        _isServiceRunning.value = running
        if (!running) {
            _status.value = _status.value.copy(
                state = if (_status.value.state == ConnectionState.ERROR) {
                    ConnectionState.ERROR
                } else {
                    ConnectionState.IDLE
                }
            )
        }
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
