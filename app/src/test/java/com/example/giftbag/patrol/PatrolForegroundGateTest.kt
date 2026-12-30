package com.example.giftbag.patrol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PatrolForegroundGateTest {

    @Test
    fun crossRoomJumpBlocksObservationUntilTargetHeaderConfirmedThenProceeds() {
        // Deep link just issued, header unreadable or still old room -> MUST NOT observe unknown screen
        val pendingUnreadable = PatrolForegroundGate.isRoomMismatch(
            nowElapsed = 3_000L,
            activeRoomId = 1L,
            startedInPlace = false,
            headerRead = false,
            headerMatchedRoomId = null,
            pendingUnconfirmedJumpRoomId = 1L,
            confirmedHeaderInSession = false,
            mismatchStartElapsedMs = 3_000L,
        )
        assertTrue(pendingUnreadable)

        val stillOldRoom = PatrolForegroundGate.isRoomMismatch(
            nowElapsed = 4_000L,
            activeRoomId = 1L,
            startedInPlace = false,
            headerRead = true,
            headerMatchedRoomId = 99L,
            pendingUnconfirmedJumpRoomId = 1L,
            confirmedHeaderInSession = false,
            mismatchStartElapsedMs = 3_000L,
        )
        assertTrue(stillOldRoom)

        // Header matched another room: decide must never return PROCEED
        val action = PatrolForegroundGate.decide(
            mismatchDurationMs = 2_000L,
            phase = PatrolPhase.WATCHING_BADGE,
            mismatch = stillOldRoom,
            startedInPlace = false,
            navRetryCount = 0,
            sinceLastNavRetryMs = Long.MAX_VALUE,
        )
        assertEquals(PatrolForegroundGate.Action.WAIT_RECHECK, action)

        // Once header matches target room -> no mismatch -> PROCEED
        val arrivedMismatch = PatrolForegroundGate.isRoomMismatch(
            nowElapsed = 5_000L,
            activeRoomId = 1L,
            startedInPlace = false,
            headerRead = true,
            headerMatchedRoomId = 1L,
            pendingUnconfirmedJumpRoomId = null,
            confirmedHeaderInSession = true,
            mismatchStartElapsedMs = 0L,
        )
        assertFalse(arrivedMismatch)
    }

    @Test
    fun crossRoomJumpToShortUnmatchableHeaderNeverMisattributesCountdown() {
        // e.g. deep link landed on "EXX电脑..." or "超能官方..." (headerRead=true, matchedRoomId=null)
        // Cross-room target is NOT startedInPlace -> must block observation!
        val mismatch = PatrolForegroundGate.isRoomMismatch(
            nowElapsed = 4_000L,
            activeRoomId = 1L,
            startedInPlace = false,
            headerRead = true,
            headerMatchedRoomId = null,
            pendingUnconfirmedJumpRoomId = 1L,
            confirmedHeaderInSession = false,
            mismatchStartElapsedMs = 3_000L,
        )
        assertTrue(mismatch)

        // In-place user sitting inside short-name room (engine already verified in-place) -> allowed
        val inPlaceMismatch = PatrolForegroundGate.isRoomMismatch(
            nowElapsed = 4_000L,
            activeRoomId = 1L,
            startedInPlace = true,
            headerRead = true,
            headerMatchedRoomId = null,
            pendingUnconfirmedJumpRoomId = null,
            confirmedHeaderInSession = false,
            mismatchStartElapsedMs = 0L,
        )
        assertFalse(inPlaceMismatch)
    }

    @Test
    fun confirmedSessionToleratesTransientHeaderUnreadableWithoutBlocking() {
        val mismatch = PatrolForegroundGate.isRoomMismatch(
            nowElapsed = 50_000L,
            activeRoomId = 1L,
            startedInPlace = false,
            headerRead = false,
            headerMatchedRoomId = null,
            pendingUnconfirmedJumpRoomId = null,
            confirmedHeaderInSession = true,
            mismatchStartElapsedMs = 0L,
        )
        assertFalse(mismatch)
    }

    @Test
    fun retryScheduleRetriesTwiceThenReleasesWithoutMissWithinBoundedWindow() {
        // t_offset = 5s -> WAIT_RECHECK
        assertEquals(
            PatrolForegroundGate.Action.WAIT_RECHECK,
            PatrolForegroundGate.decide(5_000L, PatrolPhase.WATCHING_BADGE, true, false, 0, Long.MAX_VALUE),
        )
        // t_offset = 10s (first retry window) -> RETRY_JUMP
        assertEquals(
            PatrolForegroundGate.Action.RETRY_JUMP,
            PatrolForegroundGate.decide(10_000L, PatrolPhase.WATCHING_BADGE, true, false, 0, Long.MAX_VALUE),
        )
        // right after retry (2s since last retry), elapsed 12s -> no tight re-retry, just wait
        assertEquals(
            PatrolForegroundGate.Action.WAIT_RECHECK,
            PatrolForegroundGate.decide(12_000L, PatrolPhase.WATCHING_BADGE, true, false, 1, 2_000L),
        )
        // t_offset = 18s with retry #1 done -> second RETRY_JUMP
        assertEquals(
            PatrolForegroundGate.Action.RETRY_JUMP,
            PatrolForegroundGate.decide(18_000L, PatrolPhase.WATCHING_BADGE, true, false, 1, 8_000L),
        )
        // max retries reached at t_offset 24s -> still wait until 26s give-up threshold
        assertEquals(
            PatrolForegroundGate.Action.WAIT_RECHECK,
            PatrolForegroundGate.decide(24_000L, PatrolPhase.WATCHING_BADGE, true, false, 2, 6_000L),
        )
        // t_offset = 26s -> release without miss
        assertEquals(
            PatrolForegroundGate.Action.RELEASE_WITHOUT_MISS,
            PatrolForegroundGate.decide(26_000L, PatrolPhase.WATCHING_BADGE, true, false, 2, 8_000L),
        )
    }

    @Test
    fun inPlaceLeaveNeverForceJumpsUserBackAndReleasesAfterGrace() {
        assertEquals(
            PatrolForegroundGate.Action.WAIT_RECHECK,
            PatrolForegroundGate.decide(5_000L, PatrolPhase.WATCHING_BADGE, true, true, 0, Long.MAX_VALUE),
        )
        assertEquals(
            PatrolForegroundGate.Action.RELEASE_WITHOUT_MISS,
            PatrolForegroundGate.decide(
                PatrolForegroundGate.IN_PLACE_LEAVE_RELEASE_MS,
                PatrolPhase.WATCHING_BADGE,
                true,
                true,
                0,
                Long.MAX_VALUE,
            ),
        )
    }

    @Test
    fun capturingSheetBlocksObservationOnMismatchButWaitingTaskDoneContinues() {
        assertEquals(
            PatrolForegroundGate.Action.WAIT_RECHECK,
            PatrolForegroundGate.decide(5_000L, PatrolPhase.CAPTURING_SHEET, true, false, 0, Long.MAX_VALUE),
        )
        assertEquals(
            PatrolForegroundGate.Action.PROCEED,
            PatrolForegroundGate.decide(5_000L, PatrolPhase.WAITING_TASK_DONE, true, false, 0, Long.MAX_VALUE),
        )
    }
}
