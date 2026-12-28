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
    fun matchesTruncatedHeaderOnlyWhenDistinctiveAndUnique() {
        val rooms = listOf(
            entry(1, "ATK游戏键盘官方直播间"),
            entry(2, "机械键盘评测小店"),
            entry(3, "超能官方旗舰店"),
            entry(4, "光神话"),
            entry(5, "Walch清可新3X香水洗衣液"),
        )
        // >= 5 distinctive non-generic chars ("atk游戏键盘" = 7) -> uniquely matches
        assertEquals(1L, RoomNameMatcher.findUniqueMatchingRoom("ATK游戏键盘官方...", rooms)?.id)
        // Exact untruncated match (even 3 chars) -> always matches
        assertEquals(4L, RoomNameMatcher.findUniqueMatchingRoom("光神话", rooms)?.id)
        // Long distinctive header with 1-2 OCR char slips over busy video backdrop -> still uniquely matches
        assertEquals(5L, RoomNameMatcher.findUniqueMatchingRoom("Wa1ch清可新3X看...", rooms)?.id)
        // Short generic truncated prefix ("超能官方..." -> only "超能" = 2 chars) -> refuses to guess (protects matrix accounts!)
        assertNull(RoomNameMatcher.findUniqueMatchingRoom("超能官方...", rooms))
        // Short 3-char truncated prefix ("机械键..." = 3 chars < 5) -> refuses to guess
        assertNull(RoomNameMatcher.findUniqueMatchingRoom("机械键...", rooms))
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
    fun isSameNameUsesStrictFullNameEqualityToProtectMatrixAccounts() {
        // Same account with trailing 直播间 / 的直播 -> identical
        assertTrue(RoomNameMatcher.isSameName("ATK游戏键盘官方直播间", "ATK游戏键盘官方"))
        assertTrue(RoomNameMatcher.isSameName("酷玩数码的直播", "酷玩数码"))
        // Distinct matrix accounts sharing the same prefix MUST NOT be merged!
        assertFalse(RoomNameMatcher.isSameName("超能官方旗舰店", "超能官方旗舰店2号"))
        assertFalse(RoomNameMatcher.isSameName("超能官方旗舰店", "超能官方旗舰店日化馆"))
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

        // 2b) Ended 50m ago (within 60m session gap) -> still same broadcast, skip Share
        val within60mEntry = recentEndedEntry.copy(
            event = recentEndedEntry.event!!.copy(
                observedAt = nowWall - 55 * minMs,
                triggerAt = nowWall - 50 * minMs,
            ),
        )
        assertEquals(
            2L,
            RoomNameMatcher.findReusableLiveRoom("VGN外设官方直播间", listOf(within60mEntry), nowWall, nowElapsed)?.id,
        )

        // 3) Ended > 60m ago -> MUST re-fetch fresh share link
        val staleGapEntry = recentEndedEntry.copy(
            event = recentEndedEntry.event.copy(
                observedAt = nowWall - 75 * minMs,
                triggerAt = nowWall - 70 * minMs,
            ),
        )
        assertNull(
            RoomNameMatcher.findReusableLiveRoom("VGN外设官方直播间", listOf(staleGapEntry), nowWall, nowElapsed),
        )

        // 4) Link older than 6h (even if updatedAt was recently touched by ROI/settings) -> MUST re-fetch
        val staleLinkAgeEntry = recentEndedEntry.copy(
            room = recentEndedEntry.room.copy(
                updatedAt = nowWall - 1 * minMs,
                linkUpdatedAt = nowWall - 7 * hourMs,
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
