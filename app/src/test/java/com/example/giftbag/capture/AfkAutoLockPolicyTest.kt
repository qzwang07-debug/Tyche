package com.example.giftbag.capture

import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.GiftEvent
import com.example.giftbag.data.Room
import com.example.giftbag.data.RoomWithEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AfkAutoLockPolicyTest {

    private fun entry(
        id: Long,
        drawElapsed: Long,
        status: EventStatus,
        nowWall: Long = 1_000_000L,
        nowElapsed: Long = 100_000L,
    ): RoomWithEvent {
        val room = Room(id = id, name = "Room$id", url = "https://v.douyin.com/r$id/")
        val remSec = ((drawElapsed - nowElapsed) / 1000L).toInt().coerceAtLeast(1)
        val ev = GiftEvent(
            id = id,
            roomId = id,
            observedAt = nowWall,
            observedElapsedRealtime = nowElapsed,
            remainingSeconds = remSec,
            triggerAt = nowWall + (drawElapsed - nowElapsed),
            triggerElapsedRealtime = drawElapsed,
            confidence = 0.95f,
            status = status,
        )
        return RoomWithEvent(room, ev)
    }

    @Test
    fun enteringAfkWithNoCountdownsNeverAutoLocks() {
        val rooms = listOf(
            entry(1L, drawElapsed = 50_000L, status = EventStatus.TRIGGERED), // already ended long ago
        )
        val eval = AfkAutoLockPolicy.evaluate(
            wasArmed = false,
            previousLatestDrawElapsed = 0L,
            rooms = rooms,
            nowElapsed = 100_000L,
            nowWall = 1_000_000L,
        )
        assertFalse(eval.armed)
        assertFalse(eval.shouldLockNow)
    }

    @Test
    fun staysUnlockedThroughEarlyAutoJumpAndLocksSixSecondsAfterLastDraw() {
        val drawElapsed = 280_000L // draws at t=280s
        val triggeredRoom = entry(1L, drawElapsed = drawElapsed, status = EventStatus.TRIGGERED)

        // At t=235s (just auto-jumped 45s early): MUST NOT lock yet!
        val earlyJumpEval = AfkAutoLockPolicy.evaluate(
            wasArmed = true,
            previousLatestDrawElapsed = drawElapsed,
            rooms = listOf(triggeredRoom),
            nowElapsed = 235_000L,
            nowWall = 1_135_000L,
        )
        assertTrue(earlyJumpEval.armed)
        assertFalse(earlyJumpEval.shouldLockNow)
        assertEquals(drawElapsed + 6_000L, earlyJumpEval.latestFinishElapsedMs)

        // At t=285s (5s after draw, still inside 6s settlement buffer): MUST NOT lock yet!
        val settlingEval = AfkAutoLockPolicy.evaluate(
            wasArmed = true,
            previousLatestDrawElapsed = drawElapsed,
            rooms = listOf(triggeredRoom),
            nowElapsed = 285_000L,
            nowWall = 1_185_000L,
        )
        assertFalse(settlingEval.shouldLockNow)

        // At t=286s (6s after draw): NOW locks!
        val lockEval = AfkAutoLockPolicy.evaluate(
            wasArmed = true,
            previousLatestDrawElapsed = drawElapsed,
            rooms = listOf(triggeredRoom),
            nowElapsed = 286_000L,
            nowWall = 1_186_000L,
        )
        assertTrue(lockEval.armed)
        assertTrue(lockEval.shouldLockNow)
    }

    @Test
    fun waitsForLatestOfMultipleRoomsBeforeLocking() {
        val roomA = entry(1L, drawElapsed = 150_000L, status = EventStatus.TRIGGERED)
        val roomB = entry(2L, drawElapsed = 300_000L, status = EventStatus.RELAY_PENDING)

        // At t=160s: roomA is done + 10s, but roomB is still pending until 300s!
        val midEval = AfkAutoLockPolicy.evaluate(
            wasArmed = true,
            previousLatestDrawElapsed = 300_000L,
            rooms = listOf(roomA, roomB),
            nowElapsed = 160_000L,
            nowWall = 1_060_000L,
        )
        assertFalse(midEval.shouldLockNow)
        assertEquals(306_000L, midEval.latestFinishElapsedMs)
    }
}
