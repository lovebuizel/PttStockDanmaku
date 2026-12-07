package com.pttstock.danmaku.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import com.pttstock.danmaku.ptt.PttPush
import com.pttstock.danmaku.ptt.PushTag
import kotlin.math.max

/**
 * High-performance transparent overlay view that renders smooth 60/120fps scrolling
 * danmaku across multiple non-overlapping horizontal lanes.
 *
 * Uses zero CPU when idle (stops invalidating when no active or queued items exist).
 */
class DanmakuOverlayView(context: Context) : View(context) {

    private data class ActiveItem(
        val tagText: String,
        val bodyText: String,
        val tagColor: Int,
        val bodyColor: Int,
        val tagWidth: Float,
        val totalWidth: Float,
        val lane: Int,
        var x: Float,
        val speedPxPerSec: Float
    )

    private var config: DanmakuConfig = DanmakuConfig()

    private val activeItems = mutableListOf<ActiveItem>()
    private val pendingQueue = ArrayDeque<PttPush>()

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private var lastFrameUptimeMs: Long = 0L
    private var animating: Boolean = false

    init {
        setBackgroundColor(Color.TRANSPARENT)
        applyPaintMetrics()
    }

    fun updateConfig(newConfig: DanmakuConfig) {
        config = newConfig
        applyPaintMetrics()
        invalidate()
    }

    fun enqueuePush(push: PttPush) {
        post {
            if (pendingQueue.size >= MAX_PENDING_QUEUE) {
                pendingQueue.removeFirst()
            }
            pendingQueue.addLast(push)
            ensureAnimating()
        }
    }

    fun clearAll() {
        post {
            activeItems.clear()
            pendingQueue.clear()
            animating = false
            invalidate()
        }
    }

    private fun applyPaintMetrics() {
        val textSizePx = spToPx(config.textSizeSp)
        fillPaint.textSize = textSizePx
        strokePaint.textSize = textSizePx
        strokePaint.strokeWidth = (textSizePx * 0.14f).coerceIn(2.5f, 7f)
    }

    private fun ensureAnimating() {
        if (!animating) {
            animating = true
            lastFrameUptimeMs = SystemClock.uptimeMillis()
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val viewW = width.toFloat()
        val viewH = height.toFloat()
        if (viewW <= 0f || viewH <= 0f) return

        val now = SystemClock.uptimeMillis()
        val dtSec = if (lastFrameUptimeMs == 0L) {
            0.016f
        } else {
            ((now - lastFrameUptimeMs) / 1000f).coerceIn(0f, 0.1f)
        }
        lastFrameUptimeMs = now

        val topOffsetPx = dpToPx(config.topOffsetDp)
        val usableHeight = (viewH - topOffsetPx).coerceAtLeast(100f) * config.areaFraction.coerceIn(0.15f, 1.0f)
        val fontMetrics = fillPaint.fontMetrics
        val textHeight = fontMetrics.descent - fontMetrics.ascent
        val laneHeight = textHeight * 1.42f
        val laneCount = max(1, (usableHeight / laneHeight).toInt())

        // 1. Advance existing items and remove off-screen ones
        val iter = activeItems.iterator()
        while (iter.hasNext()) {
            val item = iter.next()
            item.x -= item.speedPxPerSec * dtSec
            if (item.x + item.totalWidth < -24f) {
                iter.remove()
            }
        }

        // 2. Dispatch queued items into available non-overlapping lanes
        dispatchQueuedItems(viewW, laneCount)

        // 3. Draw all active items with crisp dark outline + colored fill
        val alphaInt = (config.opacity.coerceIn(0.2f, 1.0f) * 255).toInt()
        strokePaint.color = Color.argb((alphaInt * 0.88f).toInt(), 8, 12, 20)

        for (item in activeItems) {
            val clampedLane = item.lane.coerceAtMost(laneCount - 1)
            val baselineY = topOffsetPx + clampedLane * laneHeight - fontMetrics.ascent

            // Tag ("推 ", "噓 ", "→ ")
            canvas.drawText(item.tagText, item.x, baselineY, strokePaint)
            fillPaint.color = withAlpha(item.tagColor, alphaInt)
            canvas.drawText(item.tagText, item.x, baselineY, fillPaint)

            // Body ("author: content" or "content")
            val bodyX = item.x + item.tagWidth
            canvas.drawText(item.bodyText, bodyX, baselineY, strokePaint)
            fillPaint.color = withAlpha(item.bodyColor, alphaInt)
            canvas.drawText(item.bodyText, bodyX, baselineY, fillPaint)
        }

        // 4. Keep animating only while items remain
        if (activeItems.isNotEmpty() || pendingQueue.isNotEmpty()) {
            postInvalidateOnAnimation()
        } else {
            animating = false
            lastFrameUptimeMs = 0L
        }
    }

    private fun dispatchQueuedItems(viewW: Float, laneCount: Int) {
        if (pendingQueue.isEmpty()) return

        val minGapPx = dpToPx(24f)
        val durationSec = config.scrollDurationSec.coerceIn(3f, 16f)

        var dispatched = 0
        while (pendingQueue.isNotEmpty() && dispatched < laneCount) {
            val nextPush = pendingQueue.first()
            val tagText = "${nextPush.tag.symbol} "
            val bodyText = if (config.showAuthor && nextPush.author.isNotBlank()) {
                "${nextPush.author}: ${nextPush.content}"
            } else {
                nextPush.content
            }

            val tagWidth = fillPaint.measureText(tagText)
            val bodyWidth = fillPaint.measureText(bodyText)
            val totalWidth = tagWidth + bodyWidth
            val speed = (viewW + totalWidth) / durationSec

            val chosenLane = findBestLane(viewW, laneCount, speed, minGapPx)
            if (chosenLane < 0) {
                // All lanes currently busy; wait for next frame
                break
            }

            pendingQueue.removeFirst()
            val (tagColor, bodyColor) = colorsForTag(nextPush.tag)
            activeItems.add(
                ActiveItem(
                    tagText = tagText,
                    bodyText = bodyText,
                    tagColor = tagColor,
                    bodyColor = bodyColor,
                    tagWidth = tagWidth,
                    totalWidth = totalWidth,
                    lane = chosenLane,
                    x = viewW + 12f,
                    speedPxPerSec = speed
                )
            )
            dispatched++
        }
    }

    private fun findBestLane(
        viewW: Float,
        laneCount: Int,
        newSpeed: Float,
        minGapPx: Float
    ): Int {
        for (lane in 0 until laneCount) {
            var rightmost: ActiveItem? = null
            for (item in activeItems) {
                if (item.lane == lane) {
                    if (rightmost == null || item.x > rightmost.x) {
                        rightmost = item
                    }
                }
            }
            if (rightmost == null) return lane

            val rightEdge = rightmost.x + rightmost.totalWidth
            // Previous item must be fully inside screen with breathing room
            if (rightEdge > viewW - minGapPx) continue

            // Prevent faster new item from catching up to slower previous item before it exits
            val timeForPrevToExit = (rightEdge) / rightmost.speedPxPerSec
            val timeForNewToReachLeft = viewW / newSpeed
            if (timeForNewToReachLeft >= timeForPrevToExit) {
                return lane
            }
        }
        return -1
    }

    private fun colorsForTag(tag: PushTag): Pair<Int, Int> = when (tag) {
        PushTag.PUSH -> Color.rgb(74, 222, 128) to Color.rgb(255, 255, 255)   // Green + White
        PushTag.BOO -> Color.rgb(255, 82, 82) to Color.rgb(255, 224, 228)     // Red + Light Coral
        PushTag.ARROW -> Color.rgb(250, 204, 21) to Color.rgb(241, 245, 249)  // Amber + Soft White
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    private fun spToPx(sp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)

    private fun dpToPx(dp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, resources.displayMetrics)

    companion object {
        private const val MAX_PENDING_QUEUE = 60
    }
}
