package com.example.giftbag.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingTickerPolicyTest {

    @Test
    fun idleStateSleepsCompletelyAtZeroHz() {
        val delayNormal = FloatingTickerPolicy.computeNextDelayMs(
            powerSavingMode = false,
            afkOverlayActive = false,
            afkPeekVisible = false,
            afkAutoLockPending = false,
            afkRemainingUntilLockMs = null,
            isEdgeTucked = false,
            hasActiveCountdown = false,
            fastestRemainingMs = null,
            nextDueTriggerDelayMs = null,
            hasTransientSession = false,
            isRoomListOrSubOrbOpen = false,
        )
        val delayPowerSave = FloatingTickerPolicy.computeNextDelayMs(
            powerSavingMode = true,
            afkOverlayActive = false,
            afkPeekVisible = false,
            afkAutoLockPending = false,
            afkRemainingUntilLockMs = null,
            isEdgeTucked = true,
            hasActiveCountdown = false,
            fastestRemainingMs = null,
            nextDueTriggerDelayMs = null,
            hasTransientSession = false,
            isRoomListOrSubOrbOpen = false,
        )
        assertEquals(-1L, delayNormal)
        assertEquals(-1L, delayPowerSave)
    }

    @Test
    fun afkBlackScreenIsEventDrivenAndWakesOnlyAtExactTriggerOrAutoLock() {
        // 4 minutes left until alarm trigger, 4m11s until post-draw lock -> sleeps entire 240,000ms!
        val delayNormalAfk = FloatingTickerPolicy.computeNextDelayMs(
            powerSavingMode = false,
            afkOverlayActive = true,
            afkPeekVisible = false,
            afkAutoLockPending = false,
            afkRemainingUntilLockMs = 251_000L,
            isEdgeTucked = true,
            hasActiveCountdown = true,
            fastestRemainingMs = 245_000L,
            nextDueTriggerDelayMs = 240_000L,
            hasTransientSession = false,
            isRoomListOrSubOrbOpen = false,
        )
        assertEquals(240_000L, delayNormalAfk)

        // After draw finishes, waits exact 6000ms auto-lock countdown
        val delayLockWait = FloatingTickerPolicy.computeNextDelayMs(
            powerSavingMode = true,
            afkOverlayActive = true,
            afkPeekVisible = false,
            afkAutoLockPending = false,
            afkRemainingUntilLockMs = 5_800L,
            isEdgeTucked = true,
            hasActiveCountdown = false,
            fastestRemainingMs = null,
            nextDueTriggerDelayMs = null,
            hasTransientSession = false,
            isRoomListOrSubOrbOpen = false,
        )
        assertEquals(5_800L, delayLockWait)

        // Entered AFK with 0 active countdowns -> 0 wakeups!
        val delayEmptyAfk = FloatingTickerPolicy.computeNextDelayMs(
            powerSavingMode = false,
            afkOverlayActive = true,
            afkPeekVisible = false,
            afkAutoLockPending = false,
            afkRemainingUntilLockMs = null,
            isEdgeTucked = true,
            hasActiveCountdown = false,
            fastestRemainingMs = null,
            nextDueTriggerDelayMs = null,
            hasTransientSession = false,
            isRoomListOrSubOrbOpen = false,
        )
        assertEquals(-1L, delayEmptyAfk)

        // While peeking HUD in AFK, ticks cleanly at 1Hz
        val delayPeek = FloatingTickerPolicy.computeNextDelayMs(
            powerSavingMode = true,
            afkOverlayActive = true,
            afkPeekVisible = true,
            afkAutoLockPending = false,
            afkRemainingUntilLockMs = 120_000L,
            isEdgeTucked = true,
            hasActiveCountdown = true,
            fastestRemainingMs = 114_000L,
            nextDueTriggerDelayMs = 109_000L,
            hasTransientSession = false,
            isRoomListOrSubOrbOpen = false,
        )
        assertEquals(FloatingTickerPolicy.OVERLAY_IDLE_MS, delayPeek)
    }

    @Test
    fun powerSavingVisibleOrbRunsAt1HzAndDisablesSecondsSweep() {
        val delay = FloatingTickerPolicy.computeNextDelayMs(
            powerSavingMode = true,
            afkOverlayActive = false,
            afkPeekVisible = false,
            afkAutoLockPending = false,
            afkRemainingUntilLockMs = null,
            isEdgeTucked = false,
            hasActiveCountdown = true,
            fastestRemainingMs = 125_000L,
            nextDueTriggerDelayMs = 120_000L,
            hasTransientSession = false,
            isRoomListOrSubOrbOpen = false,
        )
        assertEquals(FloatingTickerPolicy.POWER_SAVING_VISIBLE_ACTIVE_MS, delay)

        val dial = FloatingOrbLogic.computeDialDisplay(
            sessionState = MonitorSessionState.Idle,
            fastestRemainingMs = 125_000L,
            nowElapsed = 1000L,
            powerSavingMode = true,
        )
        assertEquals(0f, dial.sweepDegrees, 0.001f)
        assertEquals("2", dial.centerText)
    }

    @Test
    fun powerSavingTuckedOrbSleepsBetweenMinuteFlipsWhileRespectingExactTrigger() {
        // 3m05s left (displays "3", next flip to "2" at 2m59s = 6s away, trigger 3m00s away)
        val delayToFlip = FloatingTickerPolicy.computeNextDelayMs(
            powerSavingMode = true,
            afkOverlayActive = false,
            afkPeekVisible = false,
            afkAutoLockPending = false,
            afkRemainingUntilLockMs = null,
            isEdgeTucked = true,
            hasActiveCountdown = true,
            fastestRemainingMs = 185_000L,
            nextDueTriggerDelayMs = 180_000L,
            hasTransientSession = false,
            isRoomListOrSubOrbOpen = false,
        )
        assertTrue("Expected ~6s sleep until minute flip, got $delayToFlip", delayToFlip in 5_900L..6_200L)

        // 2m58.5s left (displays "2", next flip to "1" at 1m59s = 59.5s away) -> sleeps ~59.5s!
        val delayFullMinute = FloatingTickerPolicy.computeNextDelayMs(
            powerSavingMode = true,
            afkOverlayActive = false,
            afkPeekVisible = false,
            afkAutoLockPending = false,
            afkRemainingUntilLockMs = null,
            isEdgeTucked = true,
            hasActiveCountdown = true,
            fastestRemainingMs = 178_500L,
            nextDueTriggerDelayMs = 173_500L,
            hasTransientSession = false,
            isRoomListOrSubOrbOpen = false,
        )
        assertTrue("Expected ~59.5s sleep across minute, got $delayFullMinute", delayFullMinute in 59_400L..59_700L)

        // If backup alarm trigger is sooner than minute flip (e.g. lead=50s, 52s left -> trigger in 2s), wakes on time!
        val delayClampedToTrigger = FloatingTickerPolicy.computeNextDelayMs(
            powerSavingMode = true,
            afkOverlayActive = false,
            afkPeekVisible = false,
            afkAutoLockPending = false,
            afkRemainingUntilLockMs = null,
            isEdgeTucked = true,
            hasActiveCountdown = true,
            fastestRemainingMs = 110_000L,
            nextDueTriggerDelayMs = 2_000L,
            hasTransientSession = false,
            isRoomListOrSubOrbOpen = false,
        )
        assertEquals(2_000L, delayClampedToTrigger)
    }

    @Test
    fun tenMinuteHangoutWakeupReductionIsDramatic() {
        // Simulate a 10-minute gift-bag countdown (600,000 ms, lead = 10s -> trigger at 590,000 ms)
        val totalMs = 600_000L
        val leadMs = 10_000L

        // Legacy 5 Hz baseline: 600,000 / 200 = 3,000 wakeups!
        val legacyWakeups = (totalMs / 200L).toInt()

        // 1) OLED AFK event-driven simulation:
        var t = 0L
        var afkWakeups = 0
        while (t < totalMs) {
            val rem = totalMs - t
            val due = (rem - leadMs).takeIf { it > 0L }
            val delay = FloatingTickerPolicy.computeNextDelayMs(
                powerSavingMode = true,
                afkOverlayActive = true,
                afkPeekVisible = false,
                afkAutoLockPending = false,
                afkRemainingUntilLockMs = rem + 2_000L,
                isEdgeTucked = true,
                hasActiveCountdown = true,
                fastestRemainingMs = rem,
                nextDueTriggerDelayMs = due,
                hasTransientSession = false,
                isRoomListOrSubOrbOpen = false,
            )
            assertTrue(delay > 0L)
            t += delay
            afkWakeups++
        }
        assertTrue("Expected <= 3 AFK wakeups over 10 min (vs $legacyWakeups legacy), got $afkWakeups", afkWakeups <= 3)

        // 2) Power-Saving tucked orb simulation (first 9 min > 60s):
        var tTucked = 0L
        var tuckedWakeups = 0
        while (tTucked < 540_000L) {
            val rem = totalMs - tTucked
            val due = (rem - leadMs).coerceAtLeast(0L)
            val delay = FloatingTickerPolicy.computeNextDelayMs(
                powerSavingMode = true,
                afkOverlayActive = false,
                afkPeekVisible = false,
                afkAutoLockPending = false,
                afkRemainingUntilLockMs = null,
                isEdgeTucked = true,
                hasActiveCountdown = true,
                fastestRemainingMs = rem,
                nextDueTriggerDelayMs = due,
                hasTransientSession = false,
                isRoomListOrSubOrbOpen = false,
            )
            assertTrue(delay > 0L)
            tTucked += delay
            tuckedWakeups++
        }
        assertTrue(
            "Expected <= 12 tucked wakeups across 9 min (vs 2700 legacy), got $tuckedWakeups",
            tuckedWakeups <= 12,
        )
    }

    @Test
    fun wakesForActivePatrolAndUpcomingLoopSettleWhileReturningToZeroHzWhenIdle() {
        // Active patrol in OLED AFK mode ticks at 1Hz for capsule/timer & timeout transitions
        val delayAfkPatrol = FloatingTickerPolicy.computeNextDelayMs(
            powerSavingMode = true,
            afkOverlayActive = true,
            afkPeekVisible = false,
            afkAutoLockPending = false,
            afkRemainingUntilLockMs = null,
            isEdgeTucked = true,
            hasActiveCountdown = false,
            fastestRemainingMs = null,
            nextDueTriggerDelayMs = null,
            hasTransientSession = false,
            isRoomListOrSubOrbOpen = false,
            hasActivePatrol = true,
            nextPatrolWakeDelayMs = null,
        )
        assertEquals(FloatingTickerPolicy.PATROL_ACTIVE_TICK_MS, delayAfkPatrol)

        // No active countdown yet, but a triggered loop room settles in 7,500ms -> event-driven wake!
        val delaySettleWake = FloatingTickerPolicy.computeNextDelayMs(
            powerSavingMode = true,
            afkOverlayActive = false,
            afkPeekVisible = false,
            afkAutoLockPending = false,
            afkRemainingUntilLockMs = null,
            isEdgeTucked = true,
            hasActiveCountdown = false,
            fastestRemainingMs = null,
            nextDueTriggerDelayMs = null,
            hasTransientSession = false,
            isRoomListOrSubOrbOpen = false,
            hasActivePatrol = false,
            nextPatrolWakeDelayMs = 7_500L,
        )
        assertEquals(7_500L, delaySettleWake)
    }

    @Test
    fun afkWakesPreciselyAtPreDrawBrightenBoundary() {
        // Already jumped 5s before draw (no scheduled alarm left), 7s until post-draw lock,
        // but pre-draw brighten boundary is 3,040ms away -> MUST wake in 3,040ms, not 7,000ms!
        val delayPreDrawWake = FloatingTickerPolicy.computeNextDelayMs(
            powerSavingMode = true,
            afkOverlayActive = true,
            afkPeekVisible = false,
            afkAutoLockPending = false,
            afkRemainingUntilLockMs = 7_000L,
            isEdgeTucked = true,
            hasActiveCountdown = false,
            fastestRemainingMs = null,
            nextDueTriggerDelayMs = null,
            hasTransientSession = false,
            isRoomListOrSubOrbOpen = false,
            hasActivePatrol = false,
            nextPatrolWakeDelayMs = null,
            nextPreDrawWakeDelayMs = 3_040L,
        )
        assertEquals(3_040L, delayPreDrawWake)

        // Even when patrolling at 1Hz, clamps down to sub-second pre-draw wake when < 1s away
        val delayClampedPatrol = FloatingTickerPolicy.computeNextDelayMs(
            powerSavingMode = false,
            afkOverlayActive = true,
            afkPeekVisible = false,
            afkAutoLockPending = false,
            afkRemainingUntilLockMs = 4_400L,
            isEdgeTucked = true,
            hasActiveCountdown = true,
            fastestRemainingMs = 2_400L,
            nextDueTriggerDelayMs = null,
            hasTransientSession = false,
            isRoomListOrSubOrbOpen = false,
            hasActivePatrol = true,
            nextPatrolWakeDelayMs = null,
            nextPreDrawWakeDelayMs = 440L,
        )
        assertEquals(440L, delayClampedPatrol)
    }
}
