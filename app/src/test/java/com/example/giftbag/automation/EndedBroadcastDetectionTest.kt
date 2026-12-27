package com.example.giftbag.automation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndedBroadcastDetectionTest {
    @Test
    fun matchesDouyinEndedBroadcastLabelsAndRejectsNoise() {
        assertTrue(GiftAccessibilityService.matchesEndedBroadcastLabel("直播已结束"))
        assertTrue(GiftAccessibilityService.matchesEndedBroadcastLabel("直播已结束\uFEFF"))
        assertTrue(GiftAccessibilityService.matchesEndedBroadcastLabel("主播已下播"))
        assertTrue(GiftAccessibilityService.matchesEndedBroadcastLabel("本场直播已结束"))
        assertTrue(GiftAccessibilityService.matchesEndedBroadcastLabel("该场直播已结束"))
        assertTrue(GiftAccessibilityService.matchesEndedBroadcastLabel("直播结束了"))

        assertFalse(GiftAccessibilityService.matchesEndedBroadcastLabel(null))
        assertFalse(GiftAccessibilityService.matchesEndedBroadcastLabel(""))
        assertFalse(GiftAccessibilityService.matchesEndedBroadcastLabel("直播"))
        assertFalse(GiftAccessibilityService.matchesEndedBroadcastLabel("ATK游戏键盘官方直播间"))
        assertFalse(GiftAccessibilityService.matchesEndedBroadcastLabel("开播通知我"))
        assertFalse(GiftAccessibilityService.matchesEndedBroadcastLabel("点击查看主播上一场直播已结束之后的精选回放合集推荐内容"))
    }
}
