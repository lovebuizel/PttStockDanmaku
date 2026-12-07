package com.pttstock.danmaku.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import com.pttstock.danmaku.ptt.PttPush
import com.pttstock.danmaku.ptt.PushTag
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * High-performance transparent overlay view that renders smooth 60/120fps scrolling
 * text and inline image danmaku across multiple non-overlapping horizontal lanes.
 *
 * Uses zero CPU when idle (stops invalidating when no active or queued items exist).
 */
class DanmakuOverlayView(context: Context) : View(context) {

    private data class QueuedEntry(
        val push: PttPush,
        val displayText: String,
        val bitmap: Bitmap?
    )

    private data class ActiveItem(
        val tagText: String,
        val bodyText: String,
        val tagColor: Int,
        val bodyColor: Int,
        val tagWidth: Float,
        val bodyWidth: Float,
        val bitmap: Bitmap?,
        val imageWidth: Float,
        val imageHeight: Float,
        val imageGap: Float,
        val totalWidth: Float,
        val lane: Int,
        val laneSpan: Int,
        var x: Float,
        val speedPxPerSec: Float
    )

    private var config: DanmakuConfig = DanmakuConfig()

    private val activeItems = mutableListOf<ActiveItem>()
    private val pendingQueue = ArrayDeque<QueuedEntry>()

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

    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val imageBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpToPx(1.5f)
    }

    private val imageDestRect = RectF()
    private val imageClipPath = Path()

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

    fun enqueuePush(
        push: PttPush,
        displayText: String = push.content,
        bitmap: Bitmap? = null
    ) {
        post {
            if (pendingQueue.size >= MAX_PENDING_QUEUE) {
                pendingQueue.removeFirst()
            }
            pendingQueue.addLast(QueuedEntry(push, displayText, bitmap))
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
        dispatchQueuedItems(viewW, usableHeight, laneHeight, laneCount)

        // 3. Draw all active items with crisp dark outline + colored fill (+ rounded inline image if present)
        val alphaInt = (config.opacity.coerceIn(0.2f, 1.0f) * 255).toInt()
        strokePaint.color = Color.argb((alphaInt * 0.88f).toInt(), 8, 12, 20)
        imagePaint.alpha = alphaInt
        imageBorderPaint.color = Color.argb((alphaInt * 0.85f).toInt(), 15, 23, 42)
        val cornerRadius = dpToPx(8f)

        for (item in activeItems) {
            val clampedLane = item.lane.coerceAtMost(max(0, laneCount - item.laneSpan))
            val slotTopY = topOffsetPx + clampedLane * laneHeight

            val baselineY = if (item.bitmap != null) {
                val blockHeight = max(item.imageHeight, textHeight)
                slotTopY + (blockHeight - textHeight) / 2f - fontMetrics.ascent
            } else {
                slotTopY - fontMetrics.ascent
            }

            // Tag ("推 ", "噓 ", "→ ")
            canvas.drawText(item.tagText, item.x, baselineY, strokePaint)
            fillPaint.color = withAlpha(item.tagColor, alphaInt)
            canvas.drawText(item.tagText, item.x, baselineY, fillPaint)

            // Body ("author: content" or "content")
            val bodyX = item.x + item.tagWidth
            if (item.bodyText.isNotEmpty()) {
                canvas.drawText(item.bodyText, bodyX, baselineY, strokePaint)
                fillPaint.color = withAlpha(item.bodyColor, alphaInt)
                canvas.drawText(item.bodyText, bodyX, baselineY, fillPaint)
            }

            // Inline rounded-corner thumbnail image
            val bmp = item.bitmap
            if (bmp != null && !bmp.isRecycled && item.imageWidth > 0f && item.imageHeight > 0f) {
                val imgLeft = bodyX + item.bodyWidth + item.imageGap
                val imgTop = slotTopY + dpToPx(2f)
                imageDestRect.set(imgLeft, imgTop, imgLeft + item.imageWidth, imgTop + item.imageHeight)

                imageClipPath.reset()
                imageClipPath.addRoundRect(imageDestRect, cornerRadius, cornerRadius, Path.Direction.CW)

                canvas.save()
                canvas.clipPath(imageClipPath)
                canvas.drawBitmap(bmp, null, imageDestRect, imagePaint)
                canvas.restore()

                canvas.drawRoundRect(imageDestRect, cornerRadius, cornerRadius, imageBorderPaint)
            }
        }

        // 4. Keep animating only while items remain
        if (activeItems.isNotEmpty() || pendingQueue.isNotEmpty()) {
            postInvalidateOnAnimation()
        } else {
            animating = false
            lastFrameUptimeMs = 0L
        }
    }

    private fun dispatchQueuedItems(
        viewW: Float,
        usableHeight: Float,
        laneHeight: Float,
        laneCount: Int
    ) {
        if (pendingQueue.isEmpty()) return

        val minGapPx = dpToPx(24f)
        val durationSec = config.scrollDurationSec.coerceIn(3f, 16f)

        var dispatched = 0
        while (pendingQueue.isNotEmpty() && dispatched < laneCount) {
            val entry = pendingQueue.first()
            val nextPush = entry.push
            val tagText = "${nextPush.tag.symbol} "
            val bodyText = buildString {
                if (config.showAuthor && nextPush.author.isNotBlank()) {
                    append(nextPush.author)
                    append(":")
                    if (entry.displayText.isNotBlank()) {
                        append(" ")
                        append(entry.displayText)
                    }
                } else {
                    append(entry.displayText)
                }
            }

            val tagWidth = fillPaint.measureText(tagText)
            val bodyWidth = if (bodyText.isNotEmpty()) fillPaint.measureText(bodyText) else 0f

            var imgW = 0f
            var imgH = 0f
            var imgGap = 0f
            var laneSpan = 1

            val bmp = entry.bitmap
            if (bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
                val maxImgH = min(laneHeight * 3.0f, usableHeight * 0.85f)
                    .coerceAtLeast(min(laneHeight * 1.6f, usableHeight))
                val maxImgW = maxImgH * 1.85f
                val aspect = bmp.width.toFloat() / bmp.height.toFloat()

                var targetH = maxImgH
                var targetW = targetH * aspect
                if (targetW > maxImgW) {
                    targetW = maxImgW
                    targetH = targetW / aspect
                }

                imgW = targetW
                imgH = targetH
                imgGap = dpToPx(8f)
                laneSpan = ceil(((imgH + dpToPx(6f)) / laneHeight).toDouble())
                    .toInt()
                    .coerceIn(1, laneCount)
            }

            val totalWidth = tagWidth + bodyWidth + imgGap + imgW
            val speed = (viewW + totalWidth) / durationSec

            val chosenLane = findBestLane(viewW, laneCount, laneSpan, speed, minGapPx)
            if (chosenLane < 0) {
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
                    bodyWidth = bodyWidth,
                    bitmap = bmp,
                    imageWidth = imgW,
                    imageHeight = imgH,
                    imageGap = imgGap,
                    totalWidth = totalWidth,
                    lane = chosenLane,
                    laneSpan = laneSpan,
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
        laneSpan: Int,
        newSpeed: Float,
        minGapPx: Float
    ): Int {
        val maxStartLane = (laneCount - laneSpan).coerceAtLeast(0)
        for (startLane in 0..maxStartLane) {
            val endLaneExclusive = startLane + laneSpan
            var blocked = false

            for (item in activeItems) {
                val itemEndExclusive = item.lane + item.laneSpan
                val overlapsVertically = item.lane < endLaneExclusive && itemEndExclusive > startLane
                if (!overlapsVertically) continue

                val rightEdge = item.x + item.totalWidth
                if (rightEdge > viewW - minGapPx) {
                    blocked = true
                    break
                }

                val timeForPrevToExit = rightEdge / item.speedPxPerSec
                val timeForNewToReachLeft = viewW / newSpeed
                if (timeForNewToReachLeft < timeForPrevToExit) {
                    blocked = true
                    break
                }
            }

            if (!blocked) return startLane
        }
        return -1
    }

    private fun colorsForTag(tag: PushTag): Pair<Int, Int> = when (tag) {
        PushTag.PUSH -> Color.rgb(74, 222, 128) to Color.rgb(255, 255, 255)
        PushTag.BOO -> Color.rgb(255, 82, 82) to Color.rgb(255, 224, 228)
        PushTag.ARROW -> Color.rgb(250, 204, 21) to Color.rgb(241, 245, 249)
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
