package com.example.giftbag.patrol

import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.GiftEvent
import com.example.giftbag.data.Room
import com.example.giftbag.data.RoomWithEvent
import com.example.giftbag.scheduler.ActiveJumpProtection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AfkPatrolPausePolicyTest {

    private fun roomEntry(
        id: Long,
        drawElapsed: Long,
        status: EventStatus = EventStatus.SCHEDULED,
        enabled: Boolean = true,
        linkExpired: Boolean = false,
        nowElapsed: Long = 100_000L,
        nowWall: Long = 1_000_000L,
    ): RoomWithEvent {
        val room = Room(
            id = id,
            name = "Room$id",
            url = "https://v.douyin.com/r$id/",
            enabled = enabled,
            linkExpired = linkExpired,
        )
        val ev = GiftEvent(
            id = id,
            roomId = id,
            observedAt = nowWall,
            observedElapsedRealtime = nowElapsed,
            remainingSeconds = ((drawElapsed - nowElapsed) / 1000L).toInt().coerceAtLeast(1),
            triggerAt = nowWall + (drawElapsed - nowElapsed),
            triggerElapsedRealtime = drawElapsed,
            confidence = 0.95f,
            status = status,
        )
        return RoomWithEvent(room, ev)
    }

    @Test
    fun pausesAfkThroughoutAllActivePatrolAndParticipationPhases() {
        val activePhases = listOf(
            PatrolPhase.WATCHING_BADGE,
            PatrolPhase.BADGE_DETECTED,
            PatrolPhase.CAPTURING_SHEET,
            PatrolPhase.WAITING_TASK_DONE,
            PatrolPhase.ADVANCING_DELAY,
        )
        for (phase in activePhases) {
            assertTrue(
                "AFK must be paused during $phase",
                AfkPatrolPausePolicy.shouldPauseForActivePatrol(true, phase, activeRoomId = 7L),
            )
        }
    }

    @Test
    fun resumesAfkWhenLoopIdlePausedOrDisabledOrWithoutActiveRoom() {
        assertFalse(AfkPatrolPausePolicy.shouldPauseForActivePatrol(true, PatrolPhase.IDLE, null))
        assertFalse(AfkPatrolPausePolicy.shouldPauseForActivePatrol(true, PatrolPhase.IDLE, 7L))
        assertFalse(AfkPatrolPausePolicy.shouldPauseForActivePatrol(true, PatrolPhase.PAUSED, 7L))
        assertFalse(
            AfkPatrolPausePolicy.shouldPauseForActivePatrol(
                false,
                PatrolPhase.CAPTURING_SHEET,
                activeRoomId = 7L,
            ),
        )
        // Queue wait without an active room (activeRoomId == null) does not hold AFK open.
        assertFalse(AfkPatrolPausePolicy.shouldPauseForActivePatrol(true, PatrolPhase.IDLE, null))
    }

    @Test
    fun keepsBrightDuringActiveRecognitionParticipationOrQueuedRooms() {
        // Active recognition / participation with empty queue -> bright
        for (phase in listOf(
            PatrolPhase.WATCHING_BADGE,
            PatrolPhase.BADGE_DETECTED,
            PatrolPhase.CAPTURING_SHEET,
            PatrolPhase.WAITING_TASK_DONE,
        )) {
            assertTrue(
                "expected bright for $phase",
                AfkPatrolPausePolicy.shouldKeepBrightForLoopWork(true, phase, activeRoomId = 7L, pendingCount = 0),
            )
        }
        // Non-empty pending queue -> bright regardless of active phase (including IDLE / ADVANCING_DELAY)
        assertTrue(AfkPatrolPausePolicy.shouldKeepBrightForLoopWork(true, PatrolPhase.IDLE, null, pendingCount = 2))
        assertTrue(
            AfkPatrolPausePolicy.shouldKeepBrightForLoopWork(true, PatrolPhase.ADVANCING_DELAY, 7L, pendingCount = 1),
        )
    }

    @Test
    fun resumesManualBlackOnceQueueEmptyAndParticipationFinished() {
        // Active room finished advancing and queue is empty -> back to manual black
        assertFalse(
            AfkPatrolPausePolicy.shouldKeepBrightForLoopWork(true, PatrolPhase.ADVANCING_DELAY, 7L, pendingCount = 0),
        )
        assertFalse(AfkPatrolPausePolicy.shouldKeepBrightForLoopWork(true, PatrolPhase.IDLE, null, pendingCount = 0))
        // Loop disabled -> standalone manual black is not interrupted
        assertFalse(
            AfkPatrolPausePolicy.shouldKeepBrightForLoopWork(false, PatrolPhase.CAPTURING_SHEET, 7L, pendingCount = 3),
        )
    }

    @Test
    fun brightensTwoSecondsBeforeDrawAndStaysBrightThroughPostDrawSettlement() {
        val drawElapsed = 200_000L
        val rooms = listOf(roomEntry(1L, drawElapsed = drawElapsed, status = EventStatus.TRIGGERED))

        // 2.001s before draw: still black, schedules wake right at 2s before draw
        assertFalse(
            AfkPatrolPausePolicy.shouldKeepBrightForImminentDraw(
                rooms = rooms,
                allPaused = false,
                nowElapsed = 197_999L,
                nowWall = 1_097_999L,
            ),
        )
        val wakeBeforeDraw = AfkPatrolPausePolicy.nextImminentDrawTransitionDelayMs(
            rooms = rooms,
            allPaused = false,
            nowElapsed = 195_000L,
            nowWall = 1_095_000L,
        )
        assertEquals(3_040L, wakeBeforeDraw)

        // Exactly 2.000s before draw -> BRIGHT!
        assertTrue(
            AfkPatrolPausePolicy.shouldKeepBrightForImminentDraw(
                rooms = rooms,
                allPaused = false,
                nowElapsed = 198_000L,
                nowWall = 1_098_000L,
            ),
        )
        // Exact 00:00 draw moment -> BRIGHT!
        assertTrue(
            AfkPatrolPausePolicy.shouldKeepBrightForImminentDraw(
                rooms = rooms,
                allPaused = false,
                nowElapsed = 200_000L,
                nowWall = 1_100_000L,
            ),
        )
        // 1.999s after draw (still settling) -> BRIGHT!
        assertTrue(
            AfkPatrolPausePolicy.shouldKeepBrightForImminentDraw(
                rooms = rooms,
                allPaused = false,
                nowElapsed = 201_999L,
                nowWall = 1_101_999L,
            ),
        )
        // Exactly 2.000s after draw (settlement complete) -> returns false (patrol or black resumes)
        assertFalse(
            AfkPatrolPausePolicy.shouldKeepBrightForImminentDraw(
                rooms = rooms,
                allPaused = false,
                nowElapsed = 202_000L,
                nowWall = 1_102_000L,
            ),
        )
        assertNull(
            AfkPatrolPausePolicy.nextImminentDrawTransitionDelayMs(
                rooms = rooms,
                allPaused = false,
                nowElapsed = 202_000L,
                nowWall = 1_102_000L,
            ),
        )
    }

    @Test
    fun imminentDrawBrightRespectsAllPausedDisabledExpiredAndActiveProtection() {
        val drawElapsed = 200_000L
        val scheduled = listOf(roomEntry(1L, drawElapsed = drawElapsed, status = EventStatus.SCHEDULED))
        assertFalse(
            AfkPatrolPausePolicy.shouldKeepBrightForImminentDraw(
                rooms = scheduled,
                allPaused = true,
                nowElapsed = 199_000L,
                nowWall = 1_099_000L,
            ),
        )

        val disabledOrExpired = listOf(
            roomEntry(1L, drawElapsed = drawElapsed, enabled = false),
            roomEntry(2L, drawElapsed = drawElapsed, linkExpired = true),
            roomEntry(3L, drawElapsed = drawElapsed, status = EventStatus.CANCELLED),
        )
        assertFalse(
            AfkPatrolPausePolicy.shouldKeepBrightForImminentDraw(
                rooms = disabledOrExpired,
                allPaused = false,
                nowElapsed = 199_000L,
                nowWall = 1_099_000L,
            ),
        )

        // ActiveJumpProtection keeps screen bright in [draw - 2s, protectedUntil) even before roomsFlow emits
        val protection = ActiveJumpProtection(
            roomId = 9L,
            drawElapsedMs = drawElapsed,
            protectedUntilElapsedMs = drawElapsed + 2_000L,
        )
        assertFalse(
            AfkPatrolPausePolicy.shouldKeepBrightForImminentDraw(
                rooms = emptyList(),
                allPaused = false,
                nowElapsed = 197_500L,
                nowWall = 1_097_500L,
                activeProtection = protection,
            ),
        )
        assertTrue(
            AfkPatrolPausePolicy.shouldKeepBrightForImminentDraw(
                rooms = emptyList(),
                allPaused = false,
                nowElapsed = 198_500L,
                nowWall = 1_098_500L,
                activeProtection = protection,
            ),
        )
    }
}
