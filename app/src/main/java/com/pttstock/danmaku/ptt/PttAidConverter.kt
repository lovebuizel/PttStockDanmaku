package com.pttstock.danmaku.ptt

/**
 * Converts PTT web URLs (e.g. https://www.ptt.cc/bbs/Stock/M.1733568000.A.123.html)
 * or AID strings (e.g. #1dKabcDe (Stock)) into a normalized [ArticleTarget.ByAid].
 *
 * Uses PttBBS's official fn2aidu / aidu2aidc 48-bit base64 encoding:
 *   bits [47..44]: type ('M' = 0, 'G' = 1)
 *   bits [43..12]: 32-bit Unix timestamp
 *   bits [11..0] : 12-bit random hex suffix
 */
object PttAidConverter {

    private const val AID_TABLE =
        "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz-_"

    private val PTT_URL_REGEX = Regex(
        """https?://(?:www\.)?ptt\.cc/bbs/([A-Za-z0-9_.-]+)/([MG])\.(\d+)\.A\.([0-9A-Fa-f]{1,3})(?:\.html)?""",
        RegexOption.IGNORE_CASE
    )

    private val FILENAME_ONLY_REGEX = Regex(
        """([MG])\.(\d+)\.A\.([0-9A-Fa-f]{1,3})""",
        RegexOption.IGNORE_CASE
    )

    private val AID_WITH_BOARD_REGEX = Regex(
        """#?([0-9A-Za-z_-]{8})(?:\s*\(\s*([A-Za-z0-9_.-]+)\s*\))?"""
    )

    fun parseTarget(rawInput: String, defaultBoard: String = "Stock"): ArticleTarget.ByAid? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        // 1. Full PTT web URL
        PTT_URL_REGEX.find(trimmed)?.let { m ->
            val board = m.groupValues[1]
            val typeChar = m.groupValues[2][0]
            val timestamp = m.groupValues[3].toLongOrNull() ?: return null
            val hex3 = m.groupValues[4].toIntOrNull(16) ?: return null
            val aid = filenameToAid(typeChar, timestamp, hex3)
            return ArticleTarget.ByAid(board = board, aid = aid, originalInput = trimmed)
        }

        // 2. Bare PTT filename like M.1733568000.A.123
        FILENAME_ONLY_REGEX.find(trimmed)?.let { m ->
            val typeChar = m.groupValues[1][0]
            val timestamp = m.groupValues[2].toLongOrNull() ?: return null
            val hex3 = m.groupValues[3].toIntOrNull(16) ?: return null
            val aid = filenameToAid(typeChar, timestamp, hex3)
            return ArticleTarget.ByAid(board = defaultBoard, aid = aid, originalInput = trimmed)
        }

        // 3. Direct AID like #1dKabcDe or #1dKabcDe (Stock)
        AID_WITH_BOARD_REGEX.matchEntire(trimmed)?.let { m ->
            val aid = m.groupValues[1]
            val board = m.groupValues[2].ifBlank { defaultBoard }
            return ArticleTarget.ByAid(board = board, aid = aid, originalInput = trimmed)
        }

        return null
    }

    fun filenameToAid(typeChar: Char, timestamp: Long, hex3: Int): String {
        val typeBits = when (typeChar.uppercaseChar()) {
            'M' -> 0L
            'G' -> 1L
            else -> 0L
        }
        val aidu = (typeBits shl 44) or
            ((timestamp and 0xFFFFFFFFL) shl 12) or
            (hex3.toLong() and 0xFFFL)

        val chars = CharArray(8)
        for (i in 0 until 8) {
            val shift = (7 - i) * 6
            val index = ((aidu ushr shift) and 0x3FL).toInt()
            chars[i] = AID_TABLE[index]
        }
        return String(chars)
    }

    fun aidToFilename(aid: String): String? {
        val clean = aid.removePrefix("#").trim()
        if (clean.length != 8) return null
        var aidu = 0L
        for (ch in clean) {
            val idx = AID_TABLE.indexOf(ch)
            if (idx < 0) return null
            aidu = (aidu shl 6) or idx.toLong()
        }
        val typeBits = (aidu ushr 44) and 0xFL
        val typeChar = if (typeBits == 1L) 'G' else 'M'
        val timestamp = (aidu ushr 12) and 0xFFFFFFFFL
        val hex3 = (aidu and 0xFFFL).toInt()
        return "%c.%d.A.%03X".format(typeChar, timestamp, hex3)
    }
}
