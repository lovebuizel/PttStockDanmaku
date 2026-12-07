package com.pttstock.danmaku.ptt

/**
 * Parses PttBBS `pmore` article screens to extract push lines and deduplicate
 * newly arrived pushes using both line numbers (from the status bar) and a rolling
 * content-signature cache.
 */
class PttPushParser {

    data class PageRange(
        val startLine: Int,
        val endLine: Int,
        val percent: Int?
    )

    private var highestSeenLine: Int = 0
    private var baselineInitialized: Boolean = false
    private val seenSignatures = LinkedHashSet<String>()

    fun reset() {
        highestSeenLine = 0
        baselineInitialized = false
        seenSignatures.clear()
    }

    /**
     * Parses the current 24-line screen and returns ONLY newly arrived pushes in chronological order.
     *
     * On the very first call for an article (`!baselineInitialized`):
     * - Records all visible pushes as seen so old pushes are not spammed.
     * - If [initialPreviewCount] > 0, returns up to the last [initialPreviewCount] pushes
     *   so the user gets immediate visual confirmation on the overlay.
     */
    fun extractNewPushes(
        screenLines: List<String>,
        initialPreviewCount: Int = 3
    ): List<PttPush> {
        if (screenLines.isEmpty()) return emptyList()

        val statusRowIndex = (screenLines.size - 1).coerceAtLeast(0)
        val statusLine = screenLines[statusRowIndex]
        val pageRange = parsePageRange(statusLine)

        val visiblePushes = mutableListOf<PttPush>()
        val contentRowLimit = if (pageRange != null) statusRowIndex else screenLines.size

        for (rowIdx in 0 until contentRowLimit) {
            val line = screenLines[rowIdx]
            val lineNum = pageRange?.let { it.startLine + rowIdx }
            val parsed = parsePushLine(line, lineNum) ?: continue
            visiblePushes.add(parsed)
        }

        if (visiblePushes.isEmpty()) {
            if (pageRange != null && !baselineInitialized) {
                highestSeenLine = maxOf(highestSeenLine, pageRange.endLine)
                baselineInitialized = true
            }
            return emptyList()
        }

        if (!baselineInitialized) {
            baselineInitialized = true
            visiblePushes.forEach { push ->
                rememberSignature(signatureOf(push))
                push.lineNumber?.let { if (it > highestSeenLine) highestSeenLine = it }
            }
            pageRange?.let { if (it.endLine > highestSeenLine) highestSeenLine = it.endLine }
            return if (initialPreviewCount > 0) {
                visiblePushes.takeLast(initialPreviewCount)
            } else {
                emptyList()
            }
        }

        val newPushes = mutableListOf<PttPush>()
        for (push in visiblePushes) {
            val sig = signatureOf(push)
            val isNewByLine = push.lineNumber != null &&
                highestSeenLine > 0 &&
                push.lineNumber > highestSeenLine

            val isNewBySignature = !seenSignatures.contains(sig)

            if (isNewByLine || (push.lineNumber == null && isNewBySignature)) {
                newPushes.add(push)
            }

            rememberSignature(sig)
            push.lineNumber?.let { if (it > highestSeenLine) highestSeenLine = it }
        }
        pageRange?.let { if (it.endLine > highestSeenLine) highestSeenLine = it.endLine }

        return newPushes
    }

    private fun signatureOf(push: PttPush): String =
        "${push.tag.symbol}|${push.author}|${push.content}|${push.timestamp}"

    private fun rememberSignature(sig: String) {
        seenSignatures.add(sig)
        if (seenSignatures.size > MAX_SIGNATURE_CACHE) {
            val iter = seenSignatures.iterator()
            if (iter.hasNext()) {
                iter.next()
                iter.remove()
            }
        }
    }

    companion object {
        private const val MAX_SIGNATURE_CACHE = 500

        // Matches: 瀏覽 第 42/42 頁 (100%)  目前顯示: 第 920~942 行  ...
        private val PAGE_RANGE_REGEX = Regex(
            """(?:目前顯示[:：]?\s*)?第\s*(\d+)\s*~\s*(\d+)\s*行"""
        )

        private val PERCENT_REGEX = Regex("""\((\d{1,3})%\)""")

        // Matches standard PTT push line with optional IPv4 and MM/DD HH:mm timestamp
        private val PUSH_WITH_TIME_REGEX = Regex(
            """^\s*(推|噓|→)\s+([A-Za-z0-9_]{2,15})\s*[:：]\s*(.*?)(?:\s+(\d{1,3}(?:\.\d{1,3}){3}))?\s+(\d{2}/\d{2}\s+\d{2}:\d{2})\s*$"""
        )

        // Fallback when timestamp is truncated or absent
        private val PUSH_FALLBACK_REGEX = Regex(
            """^\s*(推|噓|→)\s+([A-Za-z0-9_]{2,15})\s*[:：]\s*(.+?)\s*$"""
        )

        private val TITLE_LINE_REGEX = Regex("""^\s*標題\s+(.+?)\s*$""")

        fun parsePageRange(statusLine: String): PageRange? {
            val m = PAGE_RANGE_REGEX.find(statusLine) ?: return null
            val start = m.groupValues[1].toIntOrNull() ?: return null
            val end = m.groupValues[2].toIntOrNull() ?: return null
            val pct = PERCENT_REGEX.find(statusLine)?.groupValues?.get(1)?.toIntOrNull()
            return PageRange(startLine = start, endLine = end, percent = pct)
        }

        fun parsePushLine(line: String, lineNumber: Int? = null): PttPush? {
            if (line.isBlank()) return null

            PUSH_WITH_TIME_REGEX.matchEntire(line)?.let { m ->
                val content = m.groupValues[3].trim()
                if (content.isEmpty()) return null
                return PttPush(
                    tag = PushTag.fromSymbol(m.groupValues[1]),
                    author = m.groupValues[2],
                    content = content,
                    timestamp = m.groupValues[5],
                    lineNumber = lineNumber
                )
            }

            PUSH_FALLBACK_REGEX.matchEntire(line)?.let { m ->
                val content = m.groupValues[3].trim()
                if (content.isEmpty()) return null
                return PttPush(
                    tag = PushTag.fromSymbol(m.groupValues[1]),
                    author = m.groupValues[2],
                    content = content,
                    timestamp = "",
                    lineNumber = lineNumber
                )
            }

            return null
        }

        fun extractArticleTitle(screenLines: List<String>): String? {
            for (line in screenLines.take(5)) {
                TITLE_LINE_REGEX.matchEntire(line)?.let { return it.groupValues[1].trim() }
            }
            return null
        }
    }
}
