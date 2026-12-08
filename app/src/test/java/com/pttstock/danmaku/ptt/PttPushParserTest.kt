package com.pttstock.danmaku.ptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class PttPushParserTest {

    @Test
    fun `parses push lines with and without IPv4`() {
        val withIp = PttPushParser.parsePushLine(
            "推 tsmc2330    : 台積電直接鎖漲停                 111.240.12.34 12/07 09:05",
            lineNumber = 100
        )
        assertNotNull(withIp)
        assertEquals(PushTag.PUSH, withIp!!.tag)
        assertEquals("tsmc2330", withIp.author)
        assertEquals("台積電直接鎖漲停", withIp.content)
        assertEquals("12/07 09:05", withIp.timestamp)
        assertEquals(100, withIp.lineNumber)

        val booNoIp = PttPushParser.parsePushLine(
            "噓 emptyhand   : 丸子 套在山頂了                                12/07 09:06",
            lineNumber = 101
        )
        assertNotNull(booNoIp)
        assertEquals(PushTag.BOO, booNoIp!!.tag)
        assertEquals("emptyhand", booNoIp.author)
        assertEquals("丸子 套在山頂了", booNoIp.content)

        val arrow = PttPushParser.parsePushLine(
            "→ stockking   : 補充一下剛才的看法                             12/07 09:07",
            lineNumber = 102
        )
        assertNotNull(arrow)
        assertEquals(PushTag.ARROW, arrow!!.tag)
    }

    @Test
    fun `extracts only newly added pushes using status bar line numbers`() {
        val parser = PttPushParser()

        val frame1 = listOf(
            "推 user1       : 第一則推文                                     12/07 09:01",
            "推 user2       : 第二則推文                                     12/07 09:02",
            "噓 user3       : 第三則推文                                     12/07 09:03",
            "瀏覽 第 10/10 頁 (100%)  目前顯示: 第 201~203 行  (y)回應(X%)推文(←)離開"
        )

        // Initial frame returns last 2 preview items
        val initial = parser.extractNewPushes(frame1, initialPreviewCount = 2)
        assertEquals(2, initial.size)
        assertEquals("user2", initial[0].author)
        assertEquals("user3", initial[1].author)

        // Same frame repeated -> 0 new pushes
        assertEquals(0, parser.extractNewPushes(frame1).size)

        // Frame 2 scrolls down by 2 new lines (including identical text by same user on a new line!)
        val frame2 = listOf(
            "噓 user3       : 第三則推文                                     12/07 09:03",
            "推 user4       : 噴噴噴                                         12/07 09:04",
            "推 user4       : 噴噴噴                                         12/07 09:04",
            "瀏覽 第 10/10 頁 (100%)  目前顯示: 第 203~205 行  (y)回應(X%)推文(←)離開"
        )

        val newlyAdded = parser.extractNewPushes(frame2)
        assertEquals(2, newlyAdded.size)
        assertEquals(204, newlyAdded[0].lineNumber)
        assertEquals(205, newlyAdded[1].lineNumber)
    }

    @Test
    fun `extracts pushes cleanly in PTT native live mode status bar`() {
        val parser = PttPushParser()
        val liveFrame1 = listOf(
            "推 user1       : 盤中即時推文1                                  12/08 09:05",
            "實況 第 50/50 頁 (100%)  目前顯示: 第 1001~1001 行  (v)離開實況(←)離開"
        )
        assertEquals(1, parser.extractNewPushes(liveFrame1, initialPreviewCount = 3).size)

        val liveFrame2 = listOf(
            "推 user1       : 盤中即時推文1                                  12/08 09:05",
            "噓 user2       : 盤中即時推文2                                  12/08 09:06",
            "實況 第 50/50 頁 (100%)  目前顯示: 第 1001~1002 行  (v)離開實況(←)離開"
        )
        val delta = parser.extractNewPushes(liveFrame2, initialPreviewCount = 3)
        assertEquals(1, delta.size)
        assertEquals("user2", delta[0].author)
        assertEquals(1002, delta[0].lineNumber)
    }
}
