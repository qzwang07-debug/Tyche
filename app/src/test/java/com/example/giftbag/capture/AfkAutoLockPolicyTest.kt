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
    fun staysUnlockedThroughEarlyAutoJumpAndLocksTwoSecondsAfterLastDraw() {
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
        assertEquals(drawElapsed + 2_000L, earlyJumpEval.latestFinishElapsedMs)

        // At t=281s (1s after draw, still inside 2s settlement buffer): MUST NOT lock yet!
        val settlingEval = AfkAutoLockPolicy.evaluate(
            wasArmed = true,
            previousLatestDrawElapsed = drawElapsed,
            rooms = listOf(triggeredRoom),
            nowElapsed = 281_000L,
            nowWall = 1_181_000L,
        )
        assertFalse(settlingEval.shouldLockNow)

        // At t=282s (2s after draw): NOW locks!
        val lockEval = AfkAutoLockPolicy.evaluate(
            wasArmed = true,
            previousLatestDrawElapsed = drawElapsed,
            rooms = listOf(triggeredRoom),
            nowElapsed = 282_000L,
            nowWall = 1_182_000L,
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
        assertEquals(302_000L, midEval.latestFinishElapsedMs)
    }

    @Test
    fun holdsAutoLockWhileActivePatrolWorkRemainsAndLocksOncePatrolFinishes() {
        val drawElapsed = 200_000L
        val triggeredRoom = entry(1L, drawElapsed = drawElapsed, status = EventStatus.TRIGGERED)

        // At t=203s (past draw+2s), Tier 1 is finished, BUT Loop Patrol is actively waiting in room!
        // MUST stay armed and MUST NOT lock!
        val patrollingEval = AfkAutoLockPolicy.evaluate(
            wasArmed = true,
            previousLatestDrawElapsed = drawElapsed,
            rooms = listOf(triggeredRoom),
            nowElapsed = 203_000L,
            nowWall = 1_103_000L,
            hasActivePatrolWork = true,
        )
        assertTrue(patrollingEval.armed)
        assertFalse(patrollingEval.shouldLockNow)

        // Once all patrol rooms finish or hibernate (hasActivePatrolWork = false) with 0 Tier 1 left: NOW locks!
        val finishedEval = AfkAutoLockPolicy.evaluate(
            wasArmed = true,
            previousLatestDrawElapsed = drawElapsed,
            rooms = listOf(triggeredRoom),
            nowElapsed = 325_000L,
            nowWall = 1_225_000L,
            hasActivePatrolWork = false,
        )
        assertTrue(finishedEval.armed)
        assertTrue(finishedEval.shouldLockNow)
    }
}
