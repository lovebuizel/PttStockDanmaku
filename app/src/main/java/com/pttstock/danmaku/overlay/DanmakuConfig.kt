package com.pttstock.danmaku.overlay

data class DanmakuConfig(
    val textSizeSp: Float = 18f,
    val scrollDurationSec: Float = 7.5f,
    val opacity: Float = 0.92f,
    val areaFraction: Float = 0.40f,
    val topOffsetDp: Float = 32f,
    val showAuthor: Boolean = true,
    val showImages: Boolean = true,
    val kickDuplicateLogin: Boolean = false,
    val refreshIntervalSec: Float = 2.0f,
    val showLatestOnStart: Boolean = true
)
