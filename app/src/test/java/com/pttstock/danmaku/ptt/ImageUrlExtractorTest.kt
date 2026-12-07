package com.pttstock.danmaku.ptt

import com.pttstock.danmaku.overlay.DanmakuImageLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class ImageUrlExtractorTest {

    @Test
    fun `extracts direct HTTPS image link with caption`() {
        val res = ImageUrlExtractor.extract("對帳單來了 https://i.imgur.com/AbCd123.png 衝啊")
        assertNotNull(res)
        assertEquals("https://i.imgur.com/AbCd123.png", res!!.imageUrl)
        assertEquals("對帳單來了 衝啊", res.displayText)
    }

    @Test
    fun `rejects cleartext http direct image links`() {
        assertNull(ImageUrlExtractor.extract("http://192.168.1.1/router.jpg"))
        assertNull(ImageUrlExtractor.extract("http://example.com/photo.png"))
    }

    @Test
    fun `normalizes bare imgur link to HTTPS direct image URL`() {
        val res = ImageUrlExtractor.extract("http://imgur.com/XyZ9876")
        assertNotNull(res)
        assertEquals("https://i.imgur.com/XyZ9876.jpg", res!!.imageUrl)
        assertEquals("https://i.imgur.com/XyZ9876.png", res.fallbackUrl)
        assertEquals("", res.displayText)
    }

    @Test
    fun `normalizes bare meee link to HTTPS`() {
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

    @Test
    fun `blocks private loopback and link-local IP addresses against SSRF`() {
        assertTrue(DanmakuImageLoader.isBlockedAddress(InetAddress.getByName("127.0.0.1")))
        assertTrue(DanmakuImageLoader.isBlockedAddress(InetAddress.getByName("10.0.0.1")))
        assertTrue(DanmakuImageLoader.isBlockedAddress(InetAddress.getByName("172.16.0.5")))
        assertTrue(DanmakuImageLoader.isBlockedAddress(InetAddress.getByName("192.168.1.1")))
        assertTrue(DanmakuImageLoader.isBlockedAddress(InetAddress.getByName("169.254.169.254")))
        assertTrue(DanmakuImageLoader.isBlockedAddress(InetAddress.getByName("100.64.0.1")))
        assertTrue(DanmakuImageLoader.isBlockedAddress(InetAddress.getByName("::1")))
        assertTrue(DanmakuImageLoader.isBlockedAddress(InetAddress.getByName("fc00::1")))

        assertFalse(DanmakuImageLoader.isBlockedAddress(InetAddress.getByName("8.8.8.8")))
        assertFalse(DanmakuImageLoader.isBlockedAddress(InetAddress.getByName("1.1.1.1")))
    }
}
