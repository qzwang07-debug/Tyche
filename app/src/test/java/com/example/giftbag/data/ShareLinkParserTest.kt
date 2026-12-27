package com.example.giftbag.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareLinkParserTest {
    @Test
    fun extractsDouyinUrlAndSuggestedName() {
        val raw = "【示例官方旗舰店】正在直播，点击打开 https://v.douyin.com/sampleShare1/ 复制此链接打开抖音"
        assertEquals("https://v.douyin.com/sampleShare1/", ShareLinkParser.extractUrl(raw))
        assertEquals("示例官方旗舰店", ShareLinkParser.extractSuggestedName(raw))
        assertTrue(ShareLinkParser.isValidUrl("https://v.douyin.com/sampleShare1/"))
    }

    @Test
    fun stripsTrailingPunctuationAndRejectsInvalid() {
        assertEquals(
            "https://v.douyin.com/abc123/",
            ShareLinkParser.extractUrl("快来看 https://v.douyin.com/abc123/。"),
        )
        assertNull(ShareLinkParser.extractUrl("没有任何链接的文本"))
        assertFalse(ShareLinkParser.isValidUrl("ftp://example.com"))
        assertFalse(ShareLinkParser.isValidUrl("https://localhost"))
    }
}
