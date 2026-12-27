package com.example.giftbag.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardGuardTest {

    private val roomA = Room(
        id = 11L,
        name = "Alpha飞智官方旗舰店",
        url = "https://v.douyin.com/sampleAlpha01/",
    )

    @Test
    fun rejectsStaleClipboardFromPreviousRoomDuringAutoFetch() {
        val shareTapMs = 100_000L
        val oldClipMs = 62_000L // copied 38s earlier in another live room

        val res = ClipboardGuard.evaluate(
            fromAutoFetch = true,
            minClipTimestamp = shareTapMs,
            clipTimestamp = oldClipMs,
            extractedUrl = roomA.url,
            suggestedName = roomA.name,
            detectedRoomName = "北通官方旗舰店直播间",
            existingRoomForUrl = roomA,
        )

        assertEquals(ClipboardGuardDecision.REJECT_STALE_TIMESTAMP, res.decision)
        assertEquals(roomA.name, res.conflictingRoomName)
    }

    @Test
    fun acceptsFreshClipboardWrittenAfterShareTap() {
        val shareTapMs = 100_000L
        val freshClipMs = 100_850L

        val res = ClipboardGuard.evaluate(
            fromAutoFetch = true,
            minClipTimestamp = shareTapMs,
            clipTimestamp = freshClipMs,
            extractedUrl = "https://v.douyin.com/sampleBetop02/",
            suggestedName = "北通官方旗舰店直播间",
            detectedRoomName = "北通官方旗舰店...",
            existingRoomForUrl = null,
        )

        assertEquals(ClipboardGuardDecision.ACCEPT, res.decision)
    }

    @Test
    fun rejectsDifferentExistingRoomUrlEvenWhenTimestampUnavailable() {
        val res = ClipboardGuard.evaluate(
            fromAutoFetch = true,
            minClipTimestamp = 100_000L,
            clipTimestamp = 0L,
            extractedUrl = roomA.url,
            suggestedName = roomA.name,
            detectedRoomName = "北通官方旗舰店直播间",
            existingRoomForUrl = roomA,
        )

        assertEquals(ClipboardGuardDecision.REJECT_ROOM_MISMATCH, res.decision)
        assertEquals(roomA.name, res.conflictingRoomName)
    }

    @Test
    fun acceptsSameBrandOverlapWhenHeaderDropsEnglishPrefix() {
        val res = ClipboardGuard.evaluate(
            fromAutoFetch = true,
            minClipTimestamp = 100_000L,
            clipTimestamp = 0L,
            extractedUrl = roomA.url,
            suggestedName = roomA.name,
            detectedRoomName = "飞智官方旗舰店",
            existingRoomForUrl = roomA,
        )

        assertEquals(ClipboardGuardDecision.ACCEPT, res.decision)
    }

    @Test
    fun acceptsBrandNewUrlEvenIfDetectedHeaderFallback() {
        val res = ClipboardGuard.evaluate(
            fromAutoFetch = true,
            minClipTimestamp = 100_000L,
            clipTimestamp = 100_400L,
            extractedUrl = "https://v.douyin.com/sampleBrandNew03/",
            suggestedName = "示例外设旗舰店",
            detectedRoomName = "当前直播间",
            existingRoomForUrl = null,
        )

        assertEquals(ClipboardGuardDecision.ACCEPT, res.decision)
    }

    @Test
    fun manualClipboardReadAlwaysAcceptsValidUrl() {
        val res = ClipboardGuard.evaluate(
            fromAutoFetch = false,
            minClipTimestamp = 0L,
            clipTimestamp = 10_000L,
            extractedUrl = roomA.url,
            suggestedName = roomA.name,
            detectedRoomName = "当前直播间",
            existingRoomForUrl = roomA,
        )

        assertEquals(ClipboardGuardDecision.ACCEPT, res.decision)
    }

    @Test
    fun genericStoreSuffixHeaderDoesNotFalselyMatchOrBlock() {
        assertFalse(RoomNameMatcher.isSameName("官方旗舰店", "Alpha飞智官方旗舰店"))
        assertNull(
            RoomNameMatcher.findUniqueMatchingRoom(
                detectedHeaderName = "抖音旗舰",
                rooms = listOf(RoomWithEvent(roomA, null)),
            ),
        )
        assertTrue(ClipboardGuard.hasSignificantOverlap("飞智官方旗舰店", "Alpha飞智官方旗舰店"))
        assertFalse(ClipboardGuard.hasSignificantOverlap("北通官方旗舰店直播间", "Alpha飞智官方旗舰店"))
    }
}
