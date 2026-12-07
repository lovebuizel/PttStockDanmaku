package com.pttstock.danmaku.ptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PttAidConverterTest {

    @Test
    fun `converts known PTT web URL to exact AID and round-trips`() {
        // Real PTT URL: M.1536022576.A.DA9 -> #1RZ_Fmcf (AppsForBBS)
        val url = "https://www.ptt.cc/bbs/AppsForBBS/M.1536022576.A.DA9.html"
        val parsed = PttAidConverter.parseTarget(url)
        assertNotNull(parsed)
        assertEquals("AppsForBBS", parsed!!.board)
        assertEquals("M.1536022576.A.DA9", PttAidConverter.aidToFilename(parsed.aid))
    }

    @Test
    fun `parses Stock board URL`() {
        val url = "https://www.ptt.cc/bbs/Stock/M.1733568000.A.123.html"
        val parsed = PttAidConverter.parseTarget(url)
        assertNotNull(parsed)
        assertEquals("Stock", parsed!!.board)
        assertEquals(8, parsed.aid.length)
        assertEquals("M.1733568000.A.123", PttAidConverter.aidToFilename(parsed.aid))
    }

    @Test
    fun `parses direct AID with optional board`() {
        val withBoard = PttAidConverter.parseTarget("#1RZ_Fmcf (Stock)")
        assertNotNull(withBoard)
        assertEquals("Stock", withBoard!!.board)
        assertEquals("1RZ_Fmcf", withBoard.aid)

        val bareAid = PttAidConverter.parseTarget("#1RZ_Fmcf", defaultBoard = "Stock")
        assertNotNull(bareAid)
        assertEquals("Stock", bareAid!!.board)
        assertEquals("1RZ_Fmcf", bareAid.aid)
    }

    @Test
    fun `returns null on invalid input`() {
        assertNull(PttAidConverter.parseTarget(""))
        assertNull(PttAidConverter.parseTarget("not a valid url or aid"))
    }
}
