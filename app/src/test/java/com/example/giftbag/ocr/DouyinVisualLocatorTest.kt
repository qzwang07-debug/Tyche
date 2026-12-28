package com.example.giftbag.ocr

import com.example.giftbag.data.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DouyinVisualLocatorTest {
    @Test
    fun extractsRoomNameFromLiveHeaderAndIgnoresBadges() {
        val boxes = listOf(
            OcrTextBox("10:43", NormalizedRect(0.06f, 0.015f, 0.16f, 0.042f)),
            OcrTextBox("ATK游戏键盘官方...", NormalizedRect(0.14f, 0.062f, 0.48f, 0.088f)),
            OcrTextBox("抖音旗舰", NormalizedRect(0.14f, 0.092f, 0.25f, 0.110f)),
            OcrTextBox("90天31万人已买", NormalizedRect(0.28f, 0.092f, 0.48f, 0.110f)),
            OcrTextBox("关注", NormalizedRect(0.53f, 0.065f, 0.61f, 0.095f)),
        )
        assertEquals("ATK游戏键盘官方", DouyinVisualLocator.extractRoomName(boxes))
    }

    @Test
    fun prefersTopLeftRoomNameOverHigherRightSidePromoBanner() {
        // Reproduces real 超能官方旗舰店 screen where "年终狂欢季" backdrop sits 5px higher at x=0.38
        val boxes = listOf(
            OcrTextBox("年终狂欢季", NormalizedRect(0.38f, 0.061f, 0.56f, 0.083f)),
            OcrTextBox("超能官方...", NormalizedRect(0.13f, 0.067f, 0.29f, 0.088f)),
            OcrTextBox("抖音旗舰", NormalizedRect(0.13f, 0.092f, 0.24f, 0.106f)),
            OcrTextBox("家清纸品榜第79名", NormalizedRect(0.11f, 0.104f, 0.30f, 0.114f)),
        )
        assertEquals("超能官方", DouyinVisualLocator.extractRoomName(boxes))
    }

    @Test
    fun chainsAdjacentEnglishAndChineseHeaderFragmentsWithoutMergingDistantBanner() {
        val boxes = listOf(
            OcrTextBox("Walch", NormalizedRect(0.13f, 0.066f, 0.22f, 0.086f)),
            OcrTextBox("清可新3X香...", NormalizedRect(0.23f, 0.066f, 0.455f, 0.086f)),
            // Real backdrop text "威露" sitting only 0.015 right of the ellipsis must NOT be appended
            OcrTextBox("威露", NormalizedRect(0.470f, 0.064f, 0.535f, 0.086f)),
        )
        assertEquals("Walch清可新3X香", DouyinVisualLocator.extractRoomName(boxes))
    }

    @Test
    fun findsCopyLinkBoxInLowerShareSheet() {
        val boxes = listOf(
            OcrTextBox("复制", NormalizedRect(0.12f, 0.88f, 0.18f, 0.91f)),
            OcrTextBox("链接", NormalizedRect(0.185f, 0.88f, 0.24f, 0.91f)),
            OcrTextBox("私信好友", NormalizedRect(0.32f, 0.88f, 0.44f, 0.91f)),
        )
        val found = DouyinVisualLocator.findCopyLinkBox(boxes)
        assertNotNull(found)
        assertTrue(found!!.centerX in 0.12f..0.24f)
        assertTrue(found.centerY in 0.87f..0.92f)
    }

    @Test
    fun findsShareLinkInLiveDouyinShareSheetAndIgnoresHeaders() {
        // Modeled from real Xiaomi Android 17 dump share_page_now.xml
        val boxes = listOf(
            OcrTextBox("分享给", NormalizedRect(0.04f, 0.433f, 0.175f, 0.460f)),
            OcrTextBox("最近分享", NormalizedRect(0.025f, 0.564f, 0.189f, 0.582f)),
            OcrTextBox("连线", NormalizedRect(0.016f, 0.784f, 0.214f, 0.803f)),
            OcrTextBox("保存图片", NormalizedRect(0.214f, 0.784f, 0.412f, 0.803f)),
            OcrTextBox("分享链接", NormalizedRect(0.412f, 0.784f, 0.610f, 0.803f)),
            OcrTextBox("聊天频道", NormalizedRect(0.610f, 0.784f, 0.808f, 0.803f)),
        )
        val found = DouyinVisualLocator.findCopyLinkBox(boxes)
        assertNotNull(found)
        assertTrue(found!!.centerX in 0.41f..0.61f)
        assertTrue(found.centerY in 0.78f..0.81f)
    }

    @Test
    fun detectsSuperGiftSheetVisibility() {
        val boxes = listOf(
            OcrTextBox("超级福袋", NormalizedRect(0.38f, 0.50f, 0.62f, 0.54f)),
        )
        assertTrue(DouyinVisualLocator.isSuperGiftSheetVisible(boxes))
    }
}
