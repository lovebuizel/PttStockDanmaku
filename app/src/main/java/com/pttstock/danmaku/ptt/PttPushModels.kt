package com.pttstock.danmaku.ptt

enum class PushTag(val symbol: String) {
    PUSH("推"),
    BOO("噓"),
    ARROW("→");

    companion object {
        fun fromSymbol(s: String): PushTag = when (s) {
            "推" -> PUSH
            "噓" -> BOO
            else -> ARROW
        }
    }
}

data class PttPush(
    val tag: PushTag,
    val author: String,
    val content: String,
    val timestamp: String,
    val lineNumber: Int? = null,
    val receivedAtMs: Long = System.currentTimeMillis()
)

sealed class ArticleTarget {
    abstract val board: String

    data class ByAid(
        override val board: String,
        val aid: String,
        val originalInput: String = ""
    ) : ArticleTarget()

    data class ByKeyword(
        override val board: String,
        val keyword: String
    ) : ArticleTarget()
}

enum class ConnectionState {
    IDLE,
    CONNECTING,
    LOGGING_IN,
    ENTERING_BOARD,
    OPENING_ARTICLE,
    MONITORING,
    PAUSED,
    RECONNECTING,
    ERROR
}

data class StatusSnapshot(
    val state: ConnectionState = ConnectionState.IDLE,
    val message: String = "尚未啟動",
    val board: String = "Stock",
    val articleLabel: String = "",
    val totalPushesSeen: Int = 0,
    val lastUpdateEpochMs: Long = 0L,
    val screenPreview: String = ""
)
