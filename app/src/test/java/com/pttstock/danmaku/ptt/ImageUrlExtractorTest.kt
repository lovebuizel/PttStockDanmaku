package com.pttstock.danmaku.ptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ImageUrlExtractorTest {

    @Test
    fun `extracts direct image link with caption`() {
        val res = ImageUrlExtractor.extract("對帳單來了 https://i.imgur.com/AbCd123.png 衝啊")
        assertNotNull(res)
        assertEquals("https://i.imgur.com/AbCd123.png", res!!.imageUrl)
        assertEquals("對帳單來了 衝啊", res.displayText)
    }

    @Test
    fun `normalizes bare imgur link to direct image URL`() {
        val res = ImageUrlExtractor.extract("https://imgur.com/XyZ9876")
        assertNotNull(res)
        assertEquals("https://i.imgur.com/XyZ9876.jpg", res!!.imageUrl)
        assertEquals("https://i.imgur.com/XyZ9876.png", res.fallbackUrl)
        assertEquals("", res.displayText)
    }

    @Test
    fun `normalizes bare meee link`() {
        val res = ImageUrlExtractor.extract("看圖 https://meee.com.tw/Ab12Cd34")
        assertNotNull(res)
        assertEquals("https://i.meee.com.tw/Ab12Cd34.jpg", res!!.imageUrl)
        assertEquals("https://i.meee.com.tw/Ab12Cd34.png", res.fallbackUrl)
        assertEquals("看圖", res.displayText)
    }

    @Test
    fun `handles twitter media format query parameter`() {
        val res = ImageUrlExtractor.extract("https://pbs.twimg.com/media/AbCdEfG?format=jpg&name=small")
        assertNotNull(res)
        assertEquals("https://pbs.twimg.com/media/AbCdEfG?format=jpg&name=small", res!!.imageUrl)
    }

    @Test
    fun `ignores non-image news and album links`() {
        assertNull(ImageUrlExtractor.extract("新聞 https://news.cnyes.com/news/id/5551234"))
        assertNull(ImageUrlExtractor.extract("相簿 https://imgur.com/a/abc1234"))
        assertNull(ImageUrlExtractor.extract("純文字推文沒有圖片"))
    }
}
