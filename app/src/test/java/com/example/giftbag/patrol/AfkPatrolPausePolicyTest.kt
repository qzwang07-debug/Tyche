package com.example.giftbag.patrol

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AfkPatrolPausePolicyTest {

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
}
