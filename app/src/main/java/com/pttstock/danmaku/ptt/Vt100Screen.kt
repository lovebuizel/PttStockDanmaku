package com.pttstock.danmaku.ptt

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Lightweight 24x80 VT100/ANSI terminal screen emulator tailored for PttBBS.
 *
 * Handles:
 * - Cursor addressing (CSI H/f/A/B/C/D), save/restore (CSI s/u, ESC 7/8)
 * - Erase display / line (CSI J/K)
 * - Scroll regions (DECSTBM CSI r) and line insert/delete (CSI L/M, ESC M/D)
 * - East Asian double-width (2-column) characters including PTT DBCS symbols (→, ※, ◆, etc.)
 * - Streaming charset decoding (Big5 -> UTF-8 switchable mid-session) with carryover buffer
 */
class Vt100Screen(
    val rows: Int = 24,
    val cols: Int = 80
) {
    private data class Cell(
        var ch: Char = ' ',
        var isContinuation: Boolean = false
    )

    private val grid: Array<Array<Cell>> = Array(rows) { Array(cols) { Cell() } }

    private var cursorRow = 0
    private var cursorCol = 0
    private var savedRow = 0
    private var savedCol = 0
    private var scrollTop = 0
    private var scrollBottom = rows - 1

    private enum class ParseState { NORMAL, ESC, CSI, ESC_INTERMEDIATE }
    private var parseState = ParseState.NORMAL
    private val csiBuffer = StringBuilder()

    private var charset: Charset = Charset.forName("Big5")
    private var decoder = newDecoder(charset)
    private var pendingBytes = ByteArray(0)

    private fun newDecoder(cs: Charset) = cs.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)

    @Synchronized
    fun setUtf8Mode(enabled: Boolean) {
        val target = if (enabled) Charsets.UTF_8 else Charset.forName("Big5")
        if (charset != target) {
            charset = target
            decoder = newDecoder(target)
            pendingBytes = ByteArray(0)
        }
    }

    @Synchronized
    fun reset() {
        for (r in 0 until rows) clearRow(r)
        cursorRow = 0
        cursorCol = 0
        savedRow = 0
        savedCol = 0
        scrollTop = 0
        scrollBottom = rows - 1
        parseState = ParseState.NORMAL
        csiBuffer.clear()
        pendingBytes = ByteArray(0)
    }

    @Synchronized
    fun feedBytes(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val combined = if (pendingBytes.isEmpty()) {
            bytes
        } else {
            ByteArray(pendingBytes.size + bytes.size).also {
                System.arraycopy(pendingBytes, 0, it, 0, pendingBytes.size)
                System.arraycopy(bytes, 0, it, pendingBytes.size, bytes.size)
            }
        }

        val inBuf = ByteBuffer.wrap(combined)
        val outBuf = CharBuffer.allocate(combined.size * 2 + 16)
        decoder.decode(inBuf, outBuf, false)
        outBuf.flip()

        if (inBuf.hasRemaining()) {
            val rem = ByteArray(inBuf.remaining())
            inBuf.get(rem)
            pendingBytes = rem
        } else {
            pendingBytes = ByteArray(0)
        }

        while (outBuf.hasRemaining()) {
            processChar(outBuf.get())
        }
    }

    @Synchronized
    fun feedText(text: String) {
        for (ch in text) {
            processChar(ch)
        }
    }

    @Synchronized
    fun getLine(row: Int): String {
        if (row !in 0 until rows) return ""
        val sb = StringBuilder(cols)
        val line = grid[row]
        for (c in 0 until cols) {
            val cell = line[c]
            if (!cell.isContinuation) {
                sb.append(cell.ch)
            }
        }
        return sb.toString().trimEnd()
    }

    @Synchronized
    fun getLines(): List<String> = (0 until rows).map { getLine(it) }

    @Synchronized
    fun getScreenText(): String = getLines().joinToString("\n")

    private fun processChar(ch: Char) {
        when (parseState) {
            ParseState.NORMAL -> processNormalChar(ch)
            ParseState.ESC -> processEscChar(ch)
            ParseState.ESC_INTERMEDIATE -> {
                // Consume one trailing designation char such as ESC ( B
                parseState = ParseState.NORMAL
            }
            ParseState.CSI -> processCsiChar(ch)
        }
    }

    private fun processNormalChar(ch: Char) {
        when (ch) {
            '\u001B' -> parseState = ParseState.ESC
            '\r' -> cursorCol = 0
            '\n' -> lineFeed()
            '\b' -> if (cursorCol > 0) cursorCol--
            '\t' -> cursorCol = ((cursorCol / 8) + 1) * 8
            '\u0007', '\u0000' -> { /* bell / NUL ignored */ }
            else -> {
                if (ch.code >= 0x20) {
                    putPrintableChar(ch)
                }
            }
        }
        if (cursorCol >= cols) {
            cursorCol = cols - 1
        }
    }

    private fun processEscChar(ch: Char) {
        when (ch) {
            '[' -> {
                csiBuffer.clear()
                parseState = ParseState.CSI
            }
            '(', ')', '*', '+' -> {
                parseState = ParseState.ESC_INTERMEDIATE
            }
            '7' -> {
                savedRow = cursorRow
                savedCol = cursorCol
                parseState = ParseState.NORMAL
            }
            '8' -> {
                cursorRow = savedRow.coerceIn(0, rows - 1)
                cursorCol = savedCol.coerceIn(0, cols - 1)
                parseState = ParseState.NORMAL
            }
            'D' -> {
                lineFeed()
                parseState = ParseState.NORMAL
            }
            'M' -> {
                reverseIndex()
                parseState = ParseState.NORMAL
            }
            'c' -> {
                reset()
                parseState = ParseState.NORMAL
            }
            else -> {
                parseState = ParseState.NORMAL
            }
        }
    }

    private fun processCsiChar(ch: Char) {
        if (ch.code in 0x40..0x7E) {
            executeCsi(ch, csiBuffer.toString())
            csiBuffer.clear()
            parseState = ParseState.NORMAL
        } else {
            if (csiBuffer.length < 64) {
                csiBuffer.append(ch)
            }
        }
    }

    private fun executeCsi(command: Char, rawParams: String) {
        val isPrivate = rawParams.startsWith("?")
        val clean = if (isPrivate) rawParams.substring(1) else rawParams
        val params = if (clean.isEmpty()) {
            emptyList()
        } else {
            clean.split(';').map { it.toIntOrNull() ?: 0 }
        }

        fun p(index: Int, defaultVal: Int): Int {
            val v = params.getOrNull(index) ?: 0
            return if (v == 0) defaultVal else v
        }

        when (command) {
            'H', 'f' -> {
                val r = p(0, 1) - 1
                val c = p(1, 1) - 1
                cursorRow = r.coerceIn(0, rows - 1)
                cursorCol = c.coerceIn(0, cols - 1)
            }
            'A' -> cursorRow = (cursorRow - p(0, 1)).coerceAtLeast(scrollTop)
            'B' -> cursorRow = (cursorRow + p(0, 1)).coerceAtMost(scrollBottom)
            'C' -> cursorCol = (cursorCol + p(0, 1)).coerceAtMost(cols - 1)
            'D' -> cursorCol = (cursorCol - p(0, 1)).coerceAtLeast(0)
            'G' -> cursorCol = (p(0, 1) - 1).coerceIn(0, cols - 1)
            'd' -> cursorRow = (p(0, 1) - 1).coerceIn(0, rows - 1)
            'J' -> eraseDisplay(params.getOrNull(0) ?: 0)
            'K' -> eraseLine(params.getOrNull(0) ?: 0)
            'L' -> insertLines(p(0, 1))
            'M' -> deleteLines(p(0, 1))
            'r' -> {
                val top = (p(0, 1) - 1).coerceIn(0, rows - 1)
                val bottom = (p(1, rows) - 1).coerceIn(0, rows - 1)
                if (top < bottom) {
                    scrollTop = top
                    scrollBottom = bottom
                } else {
                    scrollTop = 0
                    scrollBottom = rows - 1
                }
                cursorRow = 0
                cursorCol = 0
            }
            's' -> {
                savedRow = cursorRow
                savedCol = cursorCol
            }
            'u' -> {
                cursorRow = savedRow.coerceIn(0, rows - 1)
                cursorCol = savedCol.coerceIn(0, cols - 1)
            }
            'm', 'h', 'l', 'n', 'c' -> {
                // SGR colors, modes, queries ignored for text extraction
            }
        }
    }

    private fun putPrintableChar(ch: Char) {
        val width = charDisplayWidth(ch)
        if (cursorCol + width > cols) {
            // Wrap to next line if a wide char doesn't fit on the last column
            cursorCol = 0
            lineFeed()
        }

        val row = grid[cursorRow]
        clearOverlappedWideChar(row, cursorCol)
        if (width == 2 && cursorCol + 1 < cols) {
            clearOverlappedWideChar(row, cursorCol + 1)
        }

        row[cursorCol].ch = ch
        row[cursorCol].isContinuation = false

        if (width == 2 && cursorCol + 1 < cols) {
            row[cursorCol + 1].ch = ' '
            row[cursorCol + 1].isContinuation = true
        }

        cursorCol += width
        if (cursorCol >= cols) {
            cursorCol = cols - 1
        }
    }

    private fun clearOverlappedWideChar(row: Array<Cell>, col: Int) {
        if (col !in 0 until cols) return
        if (row[col].isContinuation && col > 0) {
            row[col - 1].ch = ' '
            row[col - 1].isContinuation = false
        }
        if (col + 1 < cols && row[col + 1].isContinuation) {
            row[col + 1].ch = ' '
            row[col + 1].isContinuation = false
        }
    }

    private fun lineFeed() {
        if (cursorRow == scrollBottom) {
            scrollUp(scrollTop, scrollBottom, 1)
        } else if (cursorRow < rows - 1) {
            cursorRow++
        }
    }

    private fun reverseIndex() {
        if (cursorRow == scrollTop) {
            scrollDown(scrollTop, scrollBottom, 1)
        } else if (cursorRow > 0) {
            cursorRow--
        }
    }

    private fun scrollUp(top: Int, bottom: Int, count: Int) {
        val n = count.coerceIn(1, bottom - top + 1)
        for (r in top..(bottom - n)) {
            val src = grid[r + n]
            val dst = grid[r]
            for (c in 0 until cols) {
                dst[c].ch = src[c].ch
                dst[c].isContinuation = src[c].isContinuation
            }
        }
        for (r in (bottom - n + 1)..bottom) {
            clearRow(r)
        }
    }

    private fun scrollDown(top: Int, bottom: Int, count: Int) {
        val n = count.coerceIn(1, bottom - top + 1)
        for (r in bottom downTo (top + n)) {
            val src = grid[r - n]
            val dst = grid[r]
            for (c in 0 until cols) {
                dst[c].ch = src[c].ch
                dst[c].isContinuation = src[c].isContinuation
            }
        }
        for (r in top until (top + n)) {
            clearRow(r)
        }
    }

    private fun insertLines(count: Int) {
        if (cursorRow in scrollTop..scrollBottom) {
            scrollDown(cursorRow, scrollBottom, count)
        }
    }

    private fun deleteLines(count: Int) {
        if (cursorRow in scrollTop..scrollBottom) {
            scrollUp(cursorRow, scrollBottom, count)
        }
    }

    private fun eraseDisplay(mode: Int) {
        when (mode) {
            0 -> {
                eraseLine(0)
                for (r in (cursorRow + 1) until rows) clearRow(r)
            }
            1 -> {
                for (r in 0 until cursorRow) clearRow(r)
                eraseLine(1)
            }
            2, 3 -> {
                for (r in 0 until rows) clearRow(r)
            }
        }
    }

    private fun eraseLine(mode: Int) {
        val row = grid[cursorRow]
        when (mode) {
            0 -> {
                clearOverlappedWideChar(row, cursorCol)
                for (c in cursorCol until cols) {
                    row[c].ch = ' '
                    row[c].isContinuation = false
                }
            }
            1 -> {
                clearOverlappedWideChar(row, cursorCol)
                for (c in 0..cursorCol) {
                    row[c].ch = ' '
                    row[c].isContinuation = false
                }
            }
            2 -> clearRow(cursorRow)
        }
    }

    private fun clearRow(r: Int) {
        val row = grid[r]
        for (c in 0 until cols) {
            row[c].ch = ' '
            row[c].isContinuation = false
        }
    }

    companion object {
        /**
         * Determines terminal column width (1 or 2) matching PttBBS DBCS/UTF-8 conventions.
         * East Asian wide chars AND Big5 ambiguous symbols like →, ※, ◆, ★, ─ occupy 2 columns on PTT.
         */
        fun charDisplayWidth(ch: Char): Int {
            val code = ch.code
            if (code < 0x80) return 1
            return when {
                // CJK Unified, Extension A, Compatibility, Radicals, Symbols & Punctuation, Kana, Bopomofo, Hangul
                code in 0x2E80..0x9FFF -> 2
                code in 0xAC00..0xD7AF -> 2
                code in 0xF900..0xFAFF -> 2
                code in 0xFE10..0xFE6F -> 2
                code in 0xFF01..0xFF60 -> 2
                code in 0xFFE0..0xFFE6 -> 2
                // PTT Big5/DBCS symbols (arrows → ← ↑ ↓, box drawing, geometric shapes, dingbats, reference mark ※)
                code in 0x2010..0x203F -> 2
                code in 0x2190..0x2199 -> 2
                code in 0x2460..0x27BF -> 2
                else -> 1
            }
        }
    }
}
