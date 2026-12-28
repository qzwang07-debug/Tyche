package com.example.giftbag.ui.screens

import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.GiftEvent
import com.example.giftbag.data.Room
import com.example.giftbag.data.RoomWithEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class QueueDisplayHelperTest {

    private val tz = TimeZone.getTimeZone("Asia/Shanghai")

    private fun wallTime(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance(tz).apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month - 1)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun endedEntry(
        id: Long,
        name: String,
        capturedWall: Long,
        expired: Boolean = false,
    ): RoomWithEvent {
        val room = Room(
            id = id,
            name = name,
            url = "https://v.douyin.com/sample$id/",
            createdAt = capturedWall,
            updatedAt = capturedWall,
            linkUpdatedAt = capturedWall,
            linkExpired = expired,
        )
        val event = GiftEvent(
            id = id * 10,
            roomId = id,
            observedAt = capturedWall,
            observedElapsedRealtime = 1_000L,
            remainingSeconds = 60,
            triggerAt = capturedWall + 60_000L,
            triggerElapsedRealtime = 61_000L,
            confidence = 0.9f,
            status = EventStatus.TRIGGERED,
        )
        return RoomWithEvent(room, event)
    }

    private fun activeEntry(
        id: Long,
        name: String,
        remainingSec: Int,
        nowWall: Long,
        nowElapsed: Long,
    ): RoomWithEvent {
        val room = Room(
            id = id,
            name = name,
            url = "https://v.douyin.com/active$id/",
            createdAt = nowWall - 10_000L,
            updatedAt = nowWall - 10_000L,
            linkUpdatedAt = nowWall - 10_000L,
        )
        val event = GiftEvent(
            id = id * 10,
            roomId = id,
            observedAt = nowWall,
            observedElapsedRealtime = nowElapsed,
            remainingSeconds = remainingSec,
            triggerAt = nowWall + remainingSec * 1000L,
            triggerElapsedRealtime = nowElapsed + remainingSec * 1000L,
            confidence = 0.95f,
            status = EventStatus.SCHEDULED,
        )
        return RoomWithEvent(room, event)
    }

    @Test
    fun dateGroupLabelsMatchWeekMonthAndCrossYearRules() {
        // 2026-12-31 is Thursday (周四). Monday of that week is 2026-12-28.
        val now = wallTime(2026, 12, 31, 18, 0)

        assertEquals("今天", QueueDisplayHelper.formatDateGroup(wallTime(2026, 12, 31, 9, 0), now, tz).second)
        assertEquals("昨天", QueueDisplayHelper.formatDateGroup(wallTime(2026, 12, 30, 22, 0), now, tz).second)
        assertEquals("周二", QueueDisplayHelper.formatDateGroup(wallTime(2026, 12, 29, 14, 0), now, tz).second)
        assertEquals("周一", QueueDisplayHelper.formatDateGroup(wallTime(2026, 12, 28, 10, 0), now, tz).second)
        // Sunday 2026-12-27 belongs to previous calendar week -> MM-DD
        assertEquals("12-27", QueueDisplayHelper.formatDateGroup(wallTime(2026, 12, 27, 23, 0), now, tz).second)
        // Earlier in same year -> MM-DD
        assertEquals("11-05", QueueDisplayHelper.formatDateGroup(wallTime(2026, 11, 5, 12, 0), now, tz).second)
        // Previous year -> YYYY-MM-DD
        assertEquals("2025-12-31", QueueDisplayHelper.formatDateGroup(wallTime(2025, 12, 31, 20, 0), now, tz).second)
    }

    @Test
    fun activeGroupSortedFastestFirstAndDateGroupsSortedNewestFirstMixedExpired() {
        // 2026-12-30 is Wednesday (周三); Monday is 2026-12-28.
        val nowWall = wallTime(2026, 12, 30, 19, 0)
        val nowElapsed = 500_000L

        val rooms = listOf(
            endedEntry(1L, "旧年直播间", wallTime(2025, 12, 20, 10, 0), expired = true),
            endedEntry(2L, "上周直播间", wallTime(2026, 12, 26, 15, 0), expired = true),
            endedEntry(3L, "周一旧室", wallTime(2026, 12, 28, 11, 0), expired = false),
            endedEntry(4L, "今天早场", wallTime(2026, 12, 30, 10, 0), expired = false),
            endedEntry(5L, "今天最新失效", wallTime(2026, 12, 30, 18, 30), expired = true),
            endedEntry(6L, "今天中场", wallTime(2026, 12, 30, 15, 0), expired = false),
            activeEntry(7L, "慢倒计时", remainingSec = 240, nowWall = nowWall, nowElapsed = nowElapsed),
            activeEntry(8L, "最快倒计时", remainingSec = 45, nowWall = nowWall, nowElapsed = nowElapsed),
        )

        val sorted = QueueDisplayHelper.buildSortedItems(
            rooms = rooms,
            defaultLeadSeconds = 30,
            allPaused = false,
            nowElapsed = nowElapsed,
            nowWall = nowWall,
        )
        val sections = QueueDisplayHelper.buildGroupedSections(sorted, nowWall, tz)

        assertEquals(listOf("倒计时中", "今天", "周一", "12-26", "2025-12-20"), sections.map { it.title })
        assertTrue(sections[0].isActiveGroup)
        assertFalse(sections[1].isActiveGroup)

        // Active group: fastest countdown first
        assertEquals(listOf("最快倒计时", "慢倒计时"), sections[0].items.map { it.entry.room.name })
        // Today group: newest captured first regardless of ended vs expired
        assertEquals(listOf("今天最新失效", "今天中场", "今天早场"), sections[1].items.map { it.entry.room.name })

        // Verify per-row LazyColumn flattening preserves exact section headers and group cap flags
        val flat = QueueDisplayHelper.flattenSections(sections)
        assertEquals(sections.size + rooms.size, flat.size)
        val firstHdr = flat[0] as MonitorFlatItem.SectionHeader
        assertEquals("倒计时中", firstHdr.title)
        assertTrue(firstHdr.isFirstSection)
        val firstActiveRow = flat[1] as MonitorFlatItem.RoomRow
        assertTrue(firstActiveRow.isFirstInGroup)
        assertFalse(firstActiveRow.isLastInGroup)
        val secondActiveRow = flat[2] as MonitorFlatItem.RoomRow
        assertFalse(secondActiveRow.isFirstInGroup)
        assertTrue(secondActiveRow.isLastInGroup)
        val singleGroupRow = flat.last() as MonitorFlatItem.RoomRow
        assertTrue(singleGroupRow.isFirstInGroup)
        assertTrue(singleGroupRow.isLastInGroup)

        assertTrue(QueueDisplayHelper.hasAnyActiveCountdown(rooms, nowElapsed, nowWall))
        assertFalse(QueueDisplayHelper.hasAnyActiveCountdown(rooms.take(6), nowElapsed, nowWall))
    }
}
