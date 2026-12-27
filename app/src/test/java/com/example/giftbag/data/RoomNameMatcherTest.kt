package com.example.giftbag.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomNameMatcherTest {
    private fun entry(id: Long, name: String) = RoomWithEvent(
        room = Room(id = id, name = name, url = "https://v.douyin.com/$id/"),
        event = null,
    )

    @Test
    fun matchesTruncatedHeaderToExistingRoomUniquely() {
        val rooms = listOf(
            entry(1, "ATK游戏键盘官方直播间"),
            entry(2, "机械键盘评测小店"),
        )
        val matched = RoomNameMatcher.findUniqueMatchingRoom("ATK游戏键盘官方...", rooms)
        assertEquals(1L, matched?.id)
    }

    @Test
    fun returnsNullOnAmbiguousOrTooShortHeader() {
        val rooms = listOf(
            entry(1, "ATK游戏键盘官方直播间"),
            entry(2, "ATK鼠标官方直播间"),
        )
        assertNull(RoomNameMatcher.findUniqueMatchingRoom("ATK", rooms))
        assertNull(RoomNameMatcher.findUniqueMatchingRoom("当前直播间", rooms))
    }

    @Test
    fun isSameNameNormalizesSuffixesAndEllipsis() {
        assertTrue(RoomNameMatcher.isSameName("ATK游戏键盘官方直播间", "ATK游戏键盘官方..."))
        assertTrue(RoomNameMatcher.isSameName("酷玩数码的直播", "酷玩数码"))
        assertFalse(RoomNameMatcher.isSameName("未命名直播间", "未命名直播间"))
        assertFalse(RoomNameMatcher.isSameName("ATK官方", "罗技官方"))
    }

    @Test
    fun reusableLiveRoomHonorsActiveSessionRecentGapMaxAgeAndInvalidation() {
        val nowWall = 10_000_000_000L
        val nowElapsed = 5_000_000L
        val minMs = 60_000L
        val hourMs = 60L * minMs

        // 1) Active countdown + fresh link -> skip Share
        val activeEntry = RoomWithEvent(
            room = Room(
                id = 1,
                name = "ATK游戏键盘官方直播间",
                url = "https://v.douyin.com/fresh1/",
                updatedAt = nowWall - 15 * minMs,
            ),
            event = GiftEvent(
                id = 10,
                roomId = 1,
                observedAt = nowWall - 2 * minMs,
                observedElapsedRealtime = nowElapsed - 2 * minMs,
                remainingSeconds = 300,
                triggerAt = nowWall + 3 * minMs,
                triggerElapsedRealtime = nowElapsed + 3 * minMs,
                confidence = 0.9f,
                status = EventStatus.SCHEDULED,
            ),
        )
        assertEquals(
            1L,
            RoomNameMatcher.findReusableLiveRoom("ATK游戏键盘官方...", listOf(activeEntry), nowWall, nowElapsed)?.id,
        )

        // 2) Recently ended bag (10m ago) + fresh link (30m old) -> same broadcast, skip Share
        val recentEndedEntry = RoomWithEvent(
            room = Room(
                id = 2,
                name = "VGN外设官方直播间",
                url = "https://v.douyin.com/fresh2/",
                updatedAt = nowWall - 30 * minMs,
            ),
            event = GiftEvent(
                id = 20,
                roomId = 2,
                observedAt = nowWall - 15 * minMs,
                observedElapsedRealtime = nowElapsed - 15 * minMs,
                remainingSeconds = 300,
                triggerAt = nowWall - 10 * minMs,
                triggerElapsedRealtime = nowElapsed - 10 * minMs,
                confidence = 0.9f,
                status = EventStatus.TRIGGERED,
            ),
        )
        assertEquals(
            2L,
            RoomNameMatcher.findReusableLiveRoom("VGN外设官方直播间", listOf(recentEndedEntry), nowWall, nowElapsed)?.id,
        )

        // 3) Ended > 25m ago -> MUST re-fetch fresh share link
        val staleGapEntry = recentEndedEntry.copy(
            event = recentEndedEntry.event!!.copy(
                observedAt = nowWall - 40 * minMs,
                triggerAt = nowWall - 35 * minMs,
            ),
        )
        assertNull(
            RoomNameMatcher.findReusableLiveRoom("VGN外设官方直播间", listOf(staleGapEntry), nowWall, nowElapsed),
        )

        // 4) Link older than 2h (even if updatedAt was recently touched by ROI/settings) -> MUST re-fetch
        val staleLinkAgeEntry = recentEndedEntry.copy(
            room = recentEndedEntry.room.copy(
                updatedAt = nowWall - 1 * minMs,
                linkUpdatedAt = nowWall - 3 * hourMs,
            ),
        )
        assertNull(
            RoomNameMatcher.findReusableLiveRoom("VGN外设官方直播间", listOf(staleLinkAgeEntry), nowWall, nowElapsed),
        )

        // 5) Explicitly invalidated after detecting 「直播已结束」 (linkExpired == true) -> MUST re-fetch immediately
        val invalidatedEntry = activeEntry.copy(
            room = activeEntry.room.copy(linkExpired = true),
        )
        assertNull(
            RoomNameMatcher.findReusableLiveRoom("ATK游戏键盘官方直播间", listOf(invalidatedEntry), nowWall, nowElapsed),
        )
    }
}
