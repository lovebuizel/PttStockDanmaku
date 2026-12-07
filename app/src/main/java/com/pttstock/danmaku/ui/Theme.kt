package com.pttstock.danmaku.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val SlateBg = Color(0xFF0B1120)
val SlateSurface = Color(0xFF131C31)
val SlateSurfaceAlt = Color(0xFF1E293B)
val StockGreen = Color(0xFF4ADE80)
val StockRed = Color(0xFFFF5252)
val StockAmber = Color(0xFFFACC15)
val AccentCyan = Color(0xFF38BDF8)

private val DarkColors = darkColorScheme(
    primary = AccentCyan,
    onPrimary = Color(0xFF082F49),
    secondary = StockGreen,
    onSecondary = Color(0xFF052E16),
    error = StockRed,
    background = SlateBg,
    onBackground = Color(0xFFF8FAFC),
    surface = SlateSurface,
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = SlateSurfaceAlt,
    onSurfaceVariant = Color(0xFFCBD5E1),
    outline = Color(0xFF334155)
)

@Composable
fun PttDanmakuTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColors,
        content = content
    )
}
