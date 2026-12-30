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
}
