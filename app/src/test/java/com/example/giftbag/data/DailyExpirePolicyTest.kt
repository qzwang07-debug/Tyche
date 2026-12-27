package com.example.giftbag.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class DailyExpirePolicyTest {

    private val tz = TimeZone.getTimeZone("Asia/Shanghai")

    private fun wallTime(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0): Long {
        return Calendar.getInstance(tz).apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month - 1)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, second)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun roomEntry(
        id: Long,
        linkUpdatedAt: Long,
        linkExpired: Boolean = false,
        event: GiftEvent? = null,
    ): RoomWithEvent = RoomWithEvent(
        room = Room(
            id = id,
            name = "示例直播间$id",
            url = "https://v.douyin.com/sample$id/",
            updatedAt = linkUpdatedAt,
            linkUpdatedAt = linkUpdatedAt,
            linkExpired = linkExpired,
        ),
        event = event,
    )

    @Test
    fun formatsAndClampsMinutesOfDay() {
        assertEquals("02:00", DailyAutoExpireDefaults.format(120))
        assertEquals("00:00", DailyAutoExpireDefaults.format(-5))
        assertEquals("23:59", DailyAutoExpireDefaults.format(9999))
        assertEquals("14:35", DailyAutoExpireDefaults.format(14 * 60 + 35))
    }

    @Test
    fun expiresYesterdayAndPreCutoffRoomsAfterMorningCutoff() {
        val now = wallTime(2026, 12, 28, 8, 30)
        val rooms = listOf(
            roomEntry(1L, wallTime(2026, 12, 27, 23, 27)), // yesterday night -> expire
            roomEntry(2L, wallTime(2026, 12, 28, 1, 59)),  // just before 02:00 -> expire
            roomEntry(3L, wallTime(2026, 12, 28, 2, 0)),   // exactly 02:00 -> keep
            roomEntry(4L, wallTime(2026, 12, 28, 2, 15)),  // after 02:00 -> keep
            roomEntry(5L, wallTime(2026, 12, 27, 20, 0), linkExpired = true), // already expired -> skip
        )

        val ids = DailyExpirePolicy.findRoomIdsToExpire(
            rooms = rooms,
            enabled = true,
            minutesOfDay = 2 * 60,
            nowWall = now,
            nowElapsed = 100_000L,
            timeZone = tz,
        )

        assertEquals(listOf(1L, 2L), ids)
    }

    @Test
    fun beforeTodaysCutoffUsesYesterdaysCutoff() {
        // Current time is 01:15 on Dec 28, cutoff is 02:00 -> latest cutoff is Dec 27 02:00
        val now = wallTime(2026, 12, 28, 1, 15)
        val rooms = listOf(
            roomEntry(1L, wallTime(2026, 12, 26, 23, 0)), // before Dec 27 02:00 -> expire
            roomEntry(2L, wallTime(2026, 12, 27, 19, 0)), // after Dec 27 02:00 -> keep
            roomEntry(3L, wallTime(2026, 12, 28, 0, 40)), // after Dec 27 02:00 -> keep
        )

        val ids = DailyExpirePolicy.findRoomIdsToExpire(
            rooms = rooms,
            enabled = true,
            minutesOfDay = 2 * 60,
            nowWall = now,
            nowElapsed = 100_000L,
            timeZone = tz,
        )

        assertEquals(listOf(1L), ids)
    }

    @Test
    fun protectsActiveCountdownCrossingCutoffUntilFinished() {
        val observedWall = wallTime(2026, 12, 28, 1, 58)
        val triggerWall = wallTime(2026, 12, 28, 2, 3)
        val activeEvent = GiftEvent(
            id = 10L,
            roomId = 1L,
            observedAt = observedWall,
            observedElapsedRealtime = 10_000L,
            remainingSeconds = 300,
            triggerAt = triggerWall,
            triggerElapsedRealtime = 310_000L,
            confidence = 0.95f,
            status = EventStatus.SCHEDULED,
        )
        val rooms = listOf(roomEntry(1L, observedWall, event = activeEvent))

        // At 02:01 (3 minutes elapsed since 01:58 -> still 120s left): MUST NOT expire!
        val duringDraw = DailyExpirePolicy.findRoomIdsToExpire(
            rooms = rooms,
            enabled = true,
            minutesOfDay = 2 * 60,
            nowWall = wallTime(2026, 12, 28, 2, 1),
            nowElapsed = 190_000L,
            timeZone = tz,
        )
        assertTrue(duringDraw.isEmpty())

        // At 02:05 (after draw finished -> remaining <= 0): now safe to expire!
        val afterDraw = DailyExpirePolicy.findRoomIdsToExpire(
            rooms = rooms,
            enabled = true,
            minutesOfDay = 2 * 60,
            nowWall = wallTime(2026, 12, 28, 2, 5),
            nowElapsed = 430_000L,
            timeZone = tz,
        )
        assertEquals(listOf(1L), afterDraw)
    }

    @Test
    fun disabledSettingExpiresNothing() {
        val now = wallTime(2026, 12, 28, 9, 0)
        val rooms = listOf(roomEntry(1L, wallTime(2026, 12, 25, 12, 0)))

        val ids = DailyExpirePolicy.findRoomIdsToExpire(
            rooms = rooms,
            enabled = false,
            minutesOfDay = 2 * 60,
            nowWall = now,
            nowElapsed = 100_000L,
            timeZone = tz,
        )

        assertTrue(ids.isEmpty())
    }
}
