package com.example.giftbag.ui.screens

import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.GiftEvent
import com.example.giftbag.data.OcrRoiDefaults
import com.example.giftbag.data.Room
import com.example.giftbag.data.RoomWithEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueDisplayHelperTest {
    private fun makeEntry(
        id: Long,
        name: String,
        remainingInitialSec: Int,
        elapsedSinceSec: Int,
        enabled: Boolean = true,
        status: EventStatus = EventStatus.SCHEDULED,
        hasEvent: Boolean = true,
        linkExpired: Boolean = false,
    ): RoomWithEvent {
        val room = Room(
            id = id,
            name = name,
            url = "https://v.douyin.com/$id/",
            enabled = enabled,
            priority = 5,
            linkExpired = linkExpired,
        )
        val event = if (!hasEvent) null else GiftEvent(
            id = id * 10,
            roomId = id,
            observedAt = 100_000L,
            observedElapsedRealtime = 10_000L,
            remainingSeconds = remainingInitialSec,
            triggerAt = 100_000L + remainingInitialSec * 1000L,
            triggerElapsedRealtime = 10_000L + remainingInitialSec * 1000L,
            confidence = 0.9f,
            status = status,
        )
        return RoomWithEvent(room, event)
    }

    @Test
    fun sortsActiveSoonestFirstAndSinksEndedExpiredAndDisabled() {
        val nowElapsed = 10_000L + 30_000L // 30s after observation
        val nowWall = 100_000L + 30_000L
        val rooms = listOf(
            makeEntry(1, "Disabled", 100, 30, enabled = false),
            makeEntry(2, "Ended", 20, 30, status = EventStatus.TRIGGERED),
            makeEntry(3, "Later", 120, 30),
            makeEntry(4, "Sooner", 60, 30),
            makeEntry(5, "Idle", 0, 30, hasEvent = false),
            makeEntry(6, "ExpiredLink", 100, 30, status = EventStatus.SCHEDULED, linkExpired = true),
        )
        val sorted = QueueDisplayHelper.buildSortedItems(
            rooms = rooms,
            defaultLeadSeconds = 5,
            allPaused = false,
            nowElapsed = nowElapsed,
            nowWall = nowWall,
        )
        assertEquals(
            listOf("Sooner", "Later", "Idle", "Ended", "ExpiredLink", "Disabled"),
            sorted.map { it.entry.room.name },
        )
        // Sooner: 60s total, 30s remaining -> progress = 0.5f
        assertEquals(0.5f, sorted[0].progress, 0.01f)
        // Later: 120s total, 90s remaining -> progress = 0.75f
        assertEquals(0.75f, sorted[1].progress, 0.01f)
        assertEquals(QueueRowState.ENDED, sorted[3].rowState)
        assertEquals(0f, sorted[3].progress, 0.001f)
        assertEquals(QueueRowState.LINK_EXPIRED, sorted[4].rowState)
        assertEquals(0f, sorted[4].progress, 0.001f)
    }

    @Test
    fun pausedModeKeepsLiveCountdownAndTransitionsExpiredToEnded() {
        val nowElapsed = 10_000L + 30_000L
        val nowWall = 100_000L + 30_000L
        val rooms = listOf(
            makeEntry(1, "StillTicking", 90, 30),
            makeEntry(2, "AlreadyExpired", 20, 30),
        )
        val sorted = QueueDisplayHelper.buildSortedItems(
            rooms = rooms,
            defaultLeadSeconds = 15,
            allPaused = true,
            nowElapsed = nowElapsed,
            nowWall = nowWall,
        )
        assertEquals(listOf("StillTicking", "AlreadyExpired"), sorted.map { it.entry.room.name })
        assertEquals(QueueRowState.PAUSED, sorted[0].rowState)
        assertEquals(60_000L, sorted[0].remainingMillis)
        assertEquals(60f / 90f, sorted[0].progress, 0.01f)
        assertEquals(QueueRowState.ENDED, sorted[1].rowState)
        assertEquals(0L, sorted[1].remainingMillis)
    }

    @Test
    fun relayPendingKeepsLiveCountdownInQueue() {
        val nowElapsed = 10_000L + 30_000L
        val nowWall = 100_000L + 30_000L
        val rooms = listOf(
            makeEntry(1, "WaitingRelay", 90, 30, status = EventStatus.RELAY_PENDING),
        )
        val sorted = QueueDisplayHelper.buildSortedItems(
            rooms = rooms,
            defaultLeadSeconds = 50,
            allPaused = false,
            nowElapsed = nowElapsed,
            nowWall = nowWall,
        )
        assertEquals(QueueRowState.ACTIVE_SCHEDULED, sorted[0].rowState)
        assertEquals(60_000L, sorted[0].remainingMillis)
    }

    @Test
    fun defaultSuperGiftRoiIsValidAndClamped() {
        val roi = OcrRoiDefaults.SUPER_GIFT_DEFAULT_ROI
        assertTrue(roi.isValid())
        assertTrue(roi.top >= 0.48f && roi.bottom <= 0.74f)
    }
}
