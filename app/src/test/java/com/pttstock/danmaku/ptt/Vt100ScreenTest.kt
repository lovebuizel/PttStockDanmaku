package com.pttstock.danmaku.ptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Vt100ScreenTest {

    @Test
    fun `handles cursor addressing and CJK double-width alignment`() {
        val screen = Vt100Screen()
        screen.setUtf8Mode(true)
        // Row 1 Col 1: "推 tsmc: 台積電" then jump to Row 1 Col 60: "12/07 09:05"
        val stream = "\u001B[2J\u001B[1;1H\u001B[1;37m推 \u001B[33mtsmc        \u001B[m: 台積電噴噴噴\u001B[1;60H12/07 09:05"
        screen.feedBytes(stream.toByteArray(Charsets.UTF_8))

        val line0 = screen.getLine(0)
        assertTrue("Expected push prefix in: $line0", line0.startsWith("推 tsmc"))
        assertTrue("Expected push content in: $line0", line0.contains("台積電噴噴噴"))
        assertTrue("Expected timestamp in: $line0", line0.endsWith("12/07 09:05"))
    }

    @Test
    fun `handles split multi-byte UTF-8 across frames`() {
        val screen = Vt100Screen()
        screen.setUtf8Mode(true)
        val bytes = "盤中閒聊".toByteArray(Charsets.UTF_8)
        // Feed 1 byte at a time to simulate fragmented WebSocket frames
        for (b in bytes) {
            screen.feedBytes(byteArrayOf(b))
        }
        assertEquals("盤中閒聊", screen.getLine(0))
    }

    @Test
    fun `handles DECSTBM scroll region without corrupting status bar`() {
        val screen = Vt100Screen(rows = 5, cols = 40)
        screen.setUtf8Mode(true)
        screen.feedText("\u001B[5;1HSTATUS_BAR")
        screen.feedText("\u001B[1;4r") // Scroll region rows 1..4
        screen.feedText("\u001B[1;1HLINE1\r\nLINE2\r\nLINE3\r\nLINE4\r\nLINE5")

        assertEquals("LINE2", screen.getLine(0))
        assertEquals("LINE3", screen.getLine(1))
        assertEquals("LINE4", screen.getLine(2))
        assertEquals("LINE5", screen.getLine(3))
        assertEquals("STATUS_BAR", screen.getLine(4))
    }
}
