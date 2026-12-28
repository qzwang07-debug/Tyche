package com.example.giftbag.ocr

import com.example.giftbag.data.NormalizedRect
import com.example.giftbag.data.Room
import com.example.giftbag.data.RoomSearchMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DouyinVisualLocatorPrizeTest {

    private fun box(text: String, left: Float, top: Float, right: Float, bottom: Float): OcrTextBox =
        OcrTextBox(
            text = text,
            bounds = NormalizedRect(left, top, right, bottom),
            confidence = 0.95f,
        )

    @Test
    fun extractsSingleLineSuperGiftPrizeAndStopsBeforeZeroYuanTag() {
        val boxes = listOf(
            box("【福袋专属】", 0.32f, 0.631f, 0.52f, 0.646f),
            box("80g超能植愈香氛洗衣", 0.53f, 0.631f, 0.94f, 0.646f),
            box("0元带走", 0.33f, 0.690f, 0.47f, 0.701f),
            box("¥9.9 参考价值", 0.33f, 0.717f, 0.53f, 0.728f),
        )
        assertEquals("【福袋专属】80g超能植愈香氛洗衣", DouyinVisualLocator.extractGiftPrizeName(boxes))
    }

    @Test
    fun extractsTwoLineWrappedPrizeTitleCleanly() {
        val boxes = listOf(
            box("ATK 晶刃轴机械键盘", 0.32f, 0.631f, 0.94f, 0.646f),
            box("限定礼盒装/一袋两颗", 0.32f, 0.652f, 0.76f, 0.667f),
            box("0元带走", 0.33f, 0.695f, 0.47f, 0.708f),
            box("¥39.9 参考价值", 0.33f, 0.720f, 0.53f, 0.731f),
        )
        assertEquals("ATK 晶刃轴机械键盘限定礼盒装/一袋两颗", DouyinVisualLocator.extractGiftPrizeName(boxes))
    }

    @Test
    fun ignoresHeaderNoiseAndReturnsNullWhenOnlyTagsPresent() {
        val noisyOnly = listOf(
            box("8人成功参与 / 04:37后开奖", 0.50f, 0.600f, 0.94f, 0.612f),
            box("共1份", 0.10f, 0.710f, 0.25f, 0.725f),
            box("0元带走", 0.33f, 0.690f, 0.47f, 0.701f),
            box("¥39 参考价值", 0.33f, 0.717f, 0.53f, 0.728f),
        )
        assertNull(DouyinVisualLocator.extractGiftPrizeName(noisyOnly))
    }

    @Test
    fun searchMatcherFindsRoomsByLastPrizeName() {
        val room = Room(
            id = 1L,
            name = "超能官方旗舰店",
            url = "https://v.douyin.com/sample1/",
            lastPrizeName = "【福袋专属】80g超能植愈香氛洗衣",
        )
        assertNotNull(RoomSearchMatcher.matchRank(room, "植愈香氛"))
        assertEquals(0, RoomSearchMatcher.matchRank(room, "超能"))
        assertEquals(1, RoomSearchMatcher.matchRank(room, "洗衣"))
    }
}
