package com.example.giftbag.patrol

import com.example.giftbag.data.AppSettings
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

class LoopPatrolEngineTest {

    private fun makeRoom(
        id: Long,
        name: String = "Room$id",
        loop: Boolean = true,
        enabled: Boolean = true,
        expired: Boolean = false,
        drawElapsed: Long? = null,
        status: EventStatus = EventStatus.TRIGGERED,
        eventId: Long = id * 100L,
        nowElapsed: Long = 100_000L,
        nowWall: Long = 1_000_000L,
    ): RoomWithEvent {
        val room = Room(
            id = id,
            name = name,
            url = "https://v.douyin.com/r$id/",
            enabled = enabled,
            linkExpired = expired,
            loopPatrolEnabled = loop,
        )
        val event = drawElapsed?.let { draw ->
            val remSec = ((draw - nowElapsed) / 1000L).toInt().coerceAtLeast(1)
            GiftEvent(
                id = eventId,
                roomId = id,
                observedAt = nowWall - 10_000L,
                observedElapsedRealtime = nowElapsed - 10_000L,
                remainingSeconds = remSec,
                triggerAt = nowWall + (draw - nowElapsed),
                triggerElapsedRealtime = draw,
                confidence = 0.95f,
                status = status,
            )
        }
        return RoomWithEvent(room, event)
    }

    private fun settings(
        loopPatrol: Boolean = true,
        leadSec: Int = 5,
        allPaused: Boolean = false,
        forceJump: Boolean = true,
    ) = AppSettings(
        defaultLeadSeconds = leadSec,
        loopPatrolEnabled = loopPatrol,
        allPaused = allPaused,
        forceJumpEnabled = forceJump,
    )

    @Test
    fun nonLoopRoomsNeverEnterPatrolAndLoopRoomsWaitForTwoSecondSettlement() {
        val engine = LoopPatrolEngine()
        val cfg = settings()
        val drawAt = 100_000L

        val nonLoop = makeRoom(1L, "Normal", loop = false, drawElapsed = drawAt, status = EventStatus.TRIGGERED)
        val loopRoom = makeRoom(2L, "Loop", loop = true, drawElapsed = drawAt, status = EventStatus.TRIGGERED)

        // At draw + 1.5s: still settling -> neither room enters patrol
        val cmdsBeforeSettle = engine.onTick(
            rooms = listOf(nonLoop, loopRoom),
            settings = cfg,
            nowElapsed = 101_500L,
            nowWall = 1_001_500L,
            activeProtection = null,
            currentForegroundRoomId = null,
            isScreenUnlocked = true,
        )
        assertTrue(cmdsBeforeSettle.isEmpty())
        assertNull(engine.activeRoomId())

        // At draw + 2.0s: ONLY loopRoom enters patrol; nonLoop NEVER enters!
        val cmdsAtSettle = engine.onTick(
            rooms = listOf(nonLoop, loopRoom),
            settings = cfg,
            nowElapsed = 102_000L,
            nowWall = 1_002_000L,
            activeProtection = null,
            currentForegroundRoomId = null,
            isScreenUnlocked = true,
        )
        assertEquals(1, cmdsAtSettle.size)
        val jump = cmdsAtSettle[0] as PatrolCommand.JumpToRoom
        assertEquals(2L, jump.room.id)
        assertEquals(1, jump.round)
        assertTrue(engine.pendingQueueIds().isEmpty())
    }

    @Test
    fun crossRoomRequiresOver60sGapWhileInRoomAllowedOver8s() {
        val engine = LoopPatrolEngine()
        val cfg = settings(leadSec = 5)
        // Loop room A drew at 100s (settled at 102s).
        // Non-loop Tier 1 room B draws at 167s -> alarmAt = 167s - 5s = 162s (gap at t=102s is exactly 60.0s!)
        val roomA = makeRoom(1L, "LoopA", loop = true, drawElapsed = 100_000L, status = EventStatus.TRIGGERED)
        val roomBExact60 = makeRoom(2L, "UrgentB", loop = false, drawElapsed = 167_000L, status = EventStatus.SCHEDULED)

        // User is NOT in Room A -> gap is exactly 60s (NOT > 60s) -> cross-room MUST wait!
        val cmdsExact60 = engine.onTick(
            rooms = listOf(roomA, roomBExact60),
            settings = cfg,
            nowElapsed = 102_000L,
            nowWall = 1_002_000L,
            activeProtection = null,
            currentForegroundRoomId = 99L,
            isScreenUnlocked = true,
        )
        assertTrue(cmdsExact60.isEmpty())
        assertEquals(listOf(1L), engine.pendingQueueIds())
        assertTrue(engine.snapshot(102_000L, cfg).waitingForTier1Gap)

        // Now user IS already sitting in Room A, and gap is only 25s (> 8s, <= 60s) -> in-room opportunistic watch!
        val roomB25s = makeRoom(2L, "UrgentB", loop = false, drawElapsed = 132_000L, status = EventStatus.SCHEDULED)
        val cmdsInRoom = engine.onTick(
            rooms = listOf(roomA, roomB25s),
            settings = cfg,
            nowElapsed = 102_000L,
            nowWall = 1_002_000L,
            activeProtection = null,
            currentForegroundRoomId = 1L,
            isScreenUnlocked = true,
        )
        assertEquals(1, cmdsInRoom.size)
        val inPlace = cmdsInRoom[0] as PatrolCommand.StartInPlaceWatch
        assertEquals(1L, inPlace.room.id)
        assertEquals(PatrolPhase.WATCHING_BADGE, engine.currentPhase())

        // Test boundary: if gap is exactly 8s (alarmAt = 110s at t=102s), even in-room watch waits!
        val engine2 = LoopPatrolEngine()
        val roomB8s = makeRoom(2L, "UrgentB", loop = false, drawElapsed = 115_000L, status = EventStatus.SCHEDULED)
        val cmdsAt8s = engine2.onTick(
            rooms = listOf(roomA, roomB8s),
            settings = cfg,
            nowElapsed = 102_000L,
            nowWall = 1_002_000L,
            activeProtection = null,
            currentForegroundRoomId = 1L,
            isScreenUnlocked = true,
        )
        assertTrue(cmdsAt8s.isEmpty())
        assertNull(engine2.activeRoomId())
        assertEquals(listOf(1L), engine2.pendingQueueIds())

        // Gap is 60.5s (> 60s) -> cross-room jump IS allowed!
        val engine3 = LoopPatrolEngine()
        val roomB61s = makeRoom(2L, "FutureB", loop = false, drawElapsed = 167_500L, status = EventStatus.SCHEDULED)
        val cmdsOver60 = engine3.onTick(
            rooms = listOf(roomA, roomB61s),
            settings = cfg,
            nowElapsed = 102_000L,
            nowWall = 1_002_000L,
            activeProtection = null,
            currentForegroundRoomId = 99L,
            isScreenUnlocked = true,
        )
        assertTrue(cmdsOver60.single() is PatrolCommand.JumpToRoom)
    }

    @Test
    fun tier1PreemptionPreservesUnfinishedRoomWithoutMissPenalty() {
        val engine = LoopPatrolEngine()
        val cfg = settings(leadSec = 5)
        val roomA = makeRoom(1L, "LoopA", loop = true, drawElapsed = 100_000L, status = EventStatus.TRIGGERED)
        // Tier 1 non-loop room B draws at 130s -> alarmAt = 125s
        val roomB = makeRoom(2L, "UrgentB", loop = false, drawElapsed = 130_000L, status = EventStatus.SCHEDULED)

        // At t=102s (gap 23s > 8s), user is already in Room A -> starts in-place watch
        val startCmds = engine.onTick(
            rooms = listOf(roomA, roomB),
            settings = cfg,
            nowElapsed = 102_000L,
            nowWall = 1_002_000L,
            activeProtection = null,
            currentForegroundRoomId = 1L,
            isScreenUnlocked = true,
        )
        assertTrue(startCmds.single() is PatrolCommand.StartInPlaceWatch)
        assertEquals(1L, engine.activeRoomId())

        // At t=123s (2s before Tier 1 Room B alarmAt=125s): MUST yield immediately!
        val yieldCmds = engine.onTick(
            rooms = listOf(roomA, roomB),
            settings = cfg,
            nowElapsed = 123_000L,
            nowWall = 1_023_000L,
            activeProtection = null,
            currentForegroundRoomId = 1L,
            isScreenUnlocked = true,
        )
        assertEquals(listOf(PatrolCommand.YieldToTier1(1L)), yieldCmds)
        assertNull(engine.activeRoomId())
        assertEquals(listOf(1L), engine.pendingQueueIds())
        assertEquals(0, engine.missCountFor(1L)) // ZERO penalty for Tier 1 preemption!

        // Room B jumps and draws at 130s -> settles at 132s (non-loop, does not enqueue).
        // Now Tier 1 queue is empty -> gap = infinity > 60s -> cross-room jumps back to Room A!
        val roomBDone = makeRoom(2L, "UrgentB", loop = false, drawElapsed = 130_000L, status = EventStatus.TRIGGERED)
        val resumeCmds = engine.onTick(
            rooms = listOf(roomA, roomBDone),
            settings = cfg,
            nowElapsed = 132_000L,
            nowWall = 1_032_000L,
            activeProtection = null,
            currentForegroundRoomId = 2L,
            isScreenUnlocked = true,
        )
        val jump = resumeCmds.single() as PatrolCommand.JumpToRoom
        assertEquals(1L, jump.room.id)
        assertEquals(1, jump.round) // Still round 1!
    }

    @Test
    fun capturesCountdownWaitsForTaskDoneThenAdvancesAfterOneSecondDelay() {
        val engine = LoopPatrolEngine()
        val cfg = settings()
        val roomA = makeRoom(1L, "LoopA", loop = true, drawElapsed = 100_000L, status = EventStatus.TRIGGERED)
        val roomB = makeRoom(2L, "LoopB", loop = true, drawElapsed = 100_500L, status = EventStatus.TRIGGERED)

        // At t=103s, both A and B settled -> FIFO order: A starts first, B waits in queue
        val startCmds = engine.onTick(
            rooms = listOf(roomB, roomA),
            settings = cfg,
            nowElapsed = 103_000L,
            nowWall = 1_003_000L,
            activeProtection = null,
            currentForegroundRoomId = 1L,
            isScreenUnlocked = true,
        )
        assertEquals(1L, (startCmds.single() as PatrolCommand.StartInPlaceWatch).room.id)
        assertEquals(listOf(2L), engine.pendingQueueIds())

        // Outer badge detected -> emits NotifyNewGiftBag once (deduped on repeat)
        val badgeCmds = engine.onOuterBadgeDetected(1L, nowElapsed = 115_000L, viaAccessibility = false)
        assertEquals(listOf(PatrolCommand.NotifyNewGiftBag(1L, "LoopA")), badgeCmds)
        assertEquals(PatrolPhase.BADGE_DETECTED, engine.currentPhase())
        assertTrue(engine.onOuterBadgeDetected(1L, nowElapsed = 116_000L).isEmpty())

        // User opens super gift sheet -> CAPTURING_SHEET
        engine.onSuperGiftSheetOpened(1L, nowElapsed = 118_000L)
        assertEquals(PatrolPhase.CAPTURING_SHEET, engine.currentPhase())

        // OCR locks countdown (new event id = 9001, 5 min away), task NOT yet completed -> WAITING_TASK_DONE
        engine.onCountdownCaptured(
            roomId = 1L,
            capturedEventId = 9001L,
            taskAlreadyCompleted = false,
            nowElapsed = 120_000L,
        )
        assertEquals(PatrolPhase.WAITING_TASK_DONE, engine.currentPhase())

        // Simulate repository updating Room A with the newly captured SCHEDULED event 9001
        val roomACaptured = makeRoom(
            id = 1L,
            name = "LoopA",
            loop = true,
            drawElapsed = 420_000L,
            status = EventStatus.SCHEDULED,
            eventId = 9001L,
            nowElapsed = 120_000L,
        )
        // Must NOT prematurely switch away while user is still tapping participate!
        val holdCmds = engine.onTick(
            rooms = listOf(roomACaptured, roomB),
            settings = cfg,
            nowElapsed = 123_000L,
            nowWall = 1_023_000L,
            activeProtection = null,
            currentForegroundRoomId = 1L,
            isScreenUnlocked = true,
        )
        assertTrue(holdCmds.isEmpty())
        assertEquals(1L, engine.activeRoomId())
        assertEquals(PatrolPhase.WAITING_TASK_DONE, engine.currentPhase())

        // User taps participate -> OCR sees "任务已完成 等待开奖" -> ADVANCING_DELAY
        engine.onTaskCompletedDetected(1L, nowElapsed = 125_000L)
        assertEquals(PatrolPhase.ADVANCING_DELAY, engine.currentPhase())

        // At +700ms: still delaying smoothly
        val delayCmds = engine.onTick(
            rooms = listOf(roomACaptured, roomB),
            settings = cfg,
            nowElapsed = 125_700L,
            nowWall = 1_025_700L,
            activeProtection = null,
            currentForegroundRoomId = 1L,
            isScreenUnlocked = true,
        )
        assertTrue(delayCmds.isEmpty())
        assertEquals(1L, engine.activeRoomId())

        // At +1000ms: automatically switches to Room B!
        val advanceCmds = engine.onTick(
            rooms = listOf(roomACaptured, roomB),
            settings = cfg,
            nowElapsed = 126_000L,
            nowWall = 1_026_000L,
            activeProtection = null,
            currentForegroundRoomId = 1L,
            isScreenUnlocked = true,
        )
        val jumpB = advanceCmds.single() as PatrolCommand.JumpToRoom
        assertEquals(2L, jumpB.room.id)
        assertEquals(2L, engine.activeRoomId())
        assertTrue(engine.pendingQueueIds().isEmpty())
    }

    @Test
    fun broadcastEndedSkipsSixtySecondWaitAndAdvancesImmediately() {
        val engine = LoopPatrolEngine()
        val cfg = settings()
        val roomA = makeRoom(1L, "EndedA", loop = true, drawElapsed = 100_000L)
        val roomB = makeRoom(2L, "AliveB", loop = true, drawElapsed = 100_500L)

        engine.onTick(listOf(roomA, roomB), cfg, 103_000L, 1_003_000L, null, null, true)
        assertEquals(1L, engine.activeRoomId())

        // At t=106s (only 3s into 60s window), live broadcast ended detected!
        val endCmds = engine.onBroadcastEndedDetected(1L)
        assertEquals(listOf(PatrolCommand.MarkRoomExpired(1L, "EndedA", "https://v.douyin.com/r1/")), endCmds)
        assertNull(engine.activeRoomId())

        // Immediately next tick jumps to Room B without waiting 60s!
        val roomAExpired = makeRoom(1L, "EndedA", loop = true, expired = true, drawElapsed = 100_000L)
        val nextCmds = engine.onTick(listOf(roomAExpired, roomB), cfg, 106_500L, 1_006_500L, null, 1L, true)
        val jumpB = nextCmds.single() as PatrolCommand.JumpToRoom
        assertEquals(2L, jumpB.room.id)
    }

    @Test
    fun timeoutBackoffRequeuesOnFirstMissAndHibernatesOnSecondConsecutiveMiss() {
        val engine = LoopPatrolEngine()
        val cfg = settings()
        val roomA = makeRoom(1L, "SlowA", loop = true, drawElapsed = 100_000L)
        val roomB = makeRoom(2L, "FastB", loop = true, drawElapsed = 100_500L)

        // t=103s: Start Room A (round 1), deadline = 163s
        engine.onTick(listOf(roomA, roomB), cfg, 103_000L, 1_003_000L, null, 1L, true)
        assertEquals(1L, engine.activeRoomId())

        // t=163s (60s elapsed): Room A misses round 1 -> pushed to FIFO tail, Room B starts immediately!
        val cmdsRound1Timeout = engine.onTick(listOf(roomA, roomB), cfg, 163_000L, 1_063_000L, null, 1L, true)
        val jumpB = cmdsRound1Timeout.single() as PatrolCommand.JumpToRoom
        assertEquals(2L, jumpB.room.id)
        assertEquals(1, engine.missCountFor(1L))
        assertEquals(listOf(1L), engine.pendingQueueIds())
        assertTrue(engine.hibernatedIds().isEmpty())

        // Room B gets captured + already completed -> advances after 1s -> Room A starts round 2!
        engine.onSuperGiftSheetOpened(2L, 170_000L)
        engine.onCountdownCaptured(2L, capturedEventId = 8002L, taskAlreadyCompleted = true, nowElapsed = 172_000L)
        val roomBCaptured = makeRoom(2L, "FastB", loop = true, drawElapsed = 472_000L, status = EventStatus.SCHEDULED, eventId = 8002L, nowElapsed = 172_000L)
        val cmdsRound2Start = engine.onTick(listOf(roomA, roomBCaptured), cfg, 173_000L, 1_073_000L, null, 2L, true)
        val jumpARound2 = cmdsRound2Start.single() as PatrolCommand.JumpToRoom
        assertEquals(1L, jumpARound2.room.id)
        assertEquals(2, jumpARound2.round)

        // t=233s (another 60s without gift bag): Room A hits round 2 miss -> HIBERNATED!
        val cmdsHibernate = engine.onTick(listOf(roomA, roomBCaptured), cfg, 233_000L, 1_133_000L, null, 1L, true)
        assertEquals(listOf(PatrolCommand.NotifyRoomHibernated(1L, "SlowA")), cmdsHibernate)
        assertNull(engine.activeRoomId())
        assertTrue(engine.pendingQueueIds().isEmpty())
        assertEquals(setOf(1L), engine.hibernatedIds())
        assertFalse(engine.snapshot(233_000L, cfg).hasActivePatrolWork)

        // Hibernated room wakes up when user manually captures it OR resets hibernation!
        engine.resetHibernation(
            requeueHibernated = true,
            rooms = listOf(roomA, roomBCaptured),
            nowElapsed = 240_000L,
            nowWall = 1_140_000L,
        )
        assertTrue(engine.hibernatedIds().isEmpty())
        assertEquals(listOf(1L), engine.pendingQueueIds())
    }

    @Test
    fun afkTransparentWatchEnabledOnlyDuringOcrBadgeWaitAndClearedOnA11yOrExit() {
        val engine = LoopPatrolEngine()
        val cfg = settings()
        val roomA = makeRoom(1L, "LoopA", loop = true, drawElapsed = 100_000L)

        // Cross-room jump at t=103s -> settling until 105.5s -> MUST stay pure black while settling!
        engine.onTick(listOf(roomA), cfg, 103_000L, 1_003_000L, null, null, true)
        assertFalse(engine.snapshot(103_500L, cfg).needsAfkTransparentWatch)

        // After settle (106s) but before first A11y probe -> still false (try 0-flash A11y first!)
        assertFalse(engine.snapshot(106_000L, cfg).needsAfkTransparentWatch)

        // A11y probe ran & didn't find outer badge -> switches to transparent watch for OCR
        engine.markA11yOuterBadgeProbeAttempted(1L)
        assertTrue(engine.snapshot(106_000L, cfg).needsAfkTransparentWatch)

        // Once outer badge detected -> immediately restores pure black!
        engine.onOuterBadgeDetected(1L, 110_000L, viaAccessibility = false)
        assertFalse(engine.snapshot(110_000L, cfg).needsAfkTransparentWatch)

        // If A11y DID observe outer badge once, future rooms NEVER need transparent mode (0-flash!)
        engine.markA11yOuterBadgeObserved()
        val roomB = makeRoom(2L, "LoopB", loop = true, drawElapsed = 120_000L)
        engine.onManualNext()
        engine.onTick(listOf(roomB), cfg, 123_000L, 1_023_000L, null, 2L, true)
        engine.markA11yOuterBadgeProbeAttempted(2L)
        assertFalse(engine.snapshot(123_500L, cfg).needsAfkTransparentWatch)
    }

    @Test
    fun pauseResumeAndManualNextWorkWithoutDeadlock() {
        val engine = LoopPatrolEngine()
        val cfg = settings()
        val roomA = makeRoom(1L, "LoopA", loop = true, drawElapsed = 100_000L)
        val roomB = makeRoom(2L, "LoopB", loop = true, drawElapsed = 100_500L)

        engine.onTick(listOf(roomA, roomB), cfg, 103_000L, 1_003_000L, null, 1L, true)
        assertEquals(1L, engine.activeRoomId())

        // Pause at t=123s (40s remaining)
        assertTrue(engine.onTogglePause(123_000L))
        assertEquals(PatrolPhase.PAUSED, engine.currentPhase())
        assertFalse(engine.snapshot(150_000L, cfg).hasActivePatrolWork)

        // Resume at t=200s -> deadline shifted so full 40s remains (240s)!
        assertFalse(engine.onTogglePause(200_000L))
        assertEquals(PatrolPhase.WATCHING_BADGE, engine.currentPhase())
        assertEquals(40_000L, engine.snapshot(200_000L, cfg).waitRemainingMs)

        // Manual "下一间" skips A to tail and immediately opens B
        assertTrue(engine.onManualNext())
        val cmds = engine.onTick(listOf(roomA, roomB), cfg, 201_000L, 1_101_000L, null, 1L, true)
        assertEquals(2L, (cmds.single() as PatrolCommand.JumpToRoom).room.id)
        assertEquals(listOf(1L), engine.pendingQueueIds())

        // Single room remaining: manual "下一间" stops cleanly instead of re-opening same room!
        val singleEngine = LoopPatrolEngine()
        singleEngine.onTick(listOf(roomA), cfg, 103_000L, 1_003_000L, null, 1L, true)
        assertTrue(singleEngine.onManualNext())
        val afterSkip = singleEngine.onTick(listOf(roomA), cfg, 104_000L, 1_004_000L, null, 1L, true)
        assertTrue(afterSkip.isEmpty())
        assertNull(singleEngine.activeRoomId())
        assertTrue(singleEngine.pendingQueueIds().isEmpty())
    }

    @Test
    fun masterSwitchOffAndHistoricalRoomsDoNotAmbush() {
        val engine = LoopPatrolEngine()
        val oldRoom = makeRoom(1L, "OldRoom", loop = true, drawElapsed = 10_000L, status = EventStatus.TRIGGERED)
        val freshRoom = makeRoom(2L, "FreshRoom", loop = true, drawElapsed = 500_000L, status = EventStatus.TRIGGERED)

        // Enabling patrol at t=502s seeds oldRoom (drew 490s ago) as stale, ONLY enqueues freshRoom!
        val cmds = engine.onTick(
            rooms = listOf(oldRoom, freshRoom),
            settings = settings(loopPatrol = true),
            nowElapsed = 502_000L,
            nowWall = 1_502_000L,
            activeProtection = null,
            currentForegroundRoomId = null,
            isScreenUnlocked = true,
        )
        assertEquals(2L, (cmds.single() as PatrolCommand.JumpToRoom).room.id)
        assertTrue(engine.pendingQueueIds().isEmpty())

        // Turning master switch OFF clears everything cleanly
        engine.onTick(
            rooms = listOf(oldRoom, freshRoom),
            settings = settings(loopPatrol = false),
            nowElapsed = 505_000L,
            nowWall = 1_505_000L,
            activeProtection = null,
            currentForegroundRoomId = null,
            isScreenUnlocked = true,
        )
        assertNull(engine.activeRoomId())
        assertFalse(engine.snapshot(505_000L, settings(loopPatrol = false)).enabled)
    }

    @Test
    fun activeJumpProtectionBlocksPatrolOnOtherRoomUntilSettled() {
        val engine = LoopPatrolEngine()
        val cfg = settings()
        val roomA = makeRoom(1L, "LoopA", loop = true, drawElapsed = 100_000L)
        val protB = ActiveJumpProtection(roomId = 2L, drawElapsedMs = 110_000L, protectedUntilElapsedMs = 112_000L)

        // At t=103s, Room A settled, BUT Room B has active jump protection until 112s -> MUST NOT jump!
        val blocked = engine.onTick(listOf(roomA), cfg, 103_000L, 1_003_000L, protB, 2L, true)
        assertTrue(blocked.isEmpty())
        assertEquals(listOf(1L), engine.pendingQueueIds())

        // At t=112s, protection ended -> Room A jumps cleanly!
        val unblocked = engine.onTick(listOf(roomA), cfg, 112_000L, 1_012_000L, protB, 2L, true)
        assertEquals(1L, (unblocked.single() as PatrolCommand.JumpToRoom).room.id)
    }

    @Test
    fun manualNextDuringInPlaceGapDoesNotImmediatelyRestartSkippedRoom() {
        val engine = LoopPatrolEngine()
        val cfg = settings(leadSec = 5)
        val roomA = makeRoom(1L, "LoopA", loop = true, drawElapsed = 100_000L, status = EventStatus.TRIGGERED)
        val roomB = makeRoom(2L, "LoopB", loop = true, drawElapsed = 100_500L, status = EventStatus.TRIGGERED)
        // Tier 1 room C draws at 143s -> alarmAt = 138s (at t=103s after both A & B settled, gap = 35s in (8s, 60s])
        val roomC = makeRoom(3L, "UrgentC", loop = false, drawElapsed = 143_000L, status = EventStatus.SCHEDULED)

        // User is in Room A -> starts opportunistic in-place watch on A, while B stays queued
        val startCmds = engine.onTick(listOf(roomA, roomB, roomC), cfg, 103_000L, 1_003_000L, null, 1L, true)
        assertEquals(1L, (startCmds.single() as PatrolCommand.StartInPlaceWatch).room.id)
        assertEquals(listOf(2L), engine.pendingQueueIds())

        // User taps manual "下一间": A moves to tail [B, A], gap is still 34s (<= 60s), so MUST NOT immediately restart A!
        assertTrue(engine.onManualNext())
        val afterSkipCmds = engine.onTick(listOf(roomA, roomB, roomC), cfg, 104_000L, 1_004_000L, null, 1L, true)
        assertTrue(afterSkipCmds.isEmpty())
        assertNull(engine.activeRoomId())
        assertEquals(listOf(2L, 1L), engine.pendingQueueIds())
        assertTrue(engine.snapshot(104_000L, cfg).waitingForTier1Gap)

        // After Room C finishes and settles (t=145s), gap > 60s -> jumps to B (FIFO front)!
        val roomCDone = makeRoom(3L, "UrgentC", loop = false, drawElapsed = 143_000L, status = EventStatus.TRIGGERED)
        val resumeCmds = engine.onTick(listOf(roomA, roomB, roomCDone), cfg, 145_000L, 1_045_000L, null, 3L, true)
        assertEquals(2L, (resumeCmds.single() as PatrolCommand.JumpToRoom).room.id)
    }

    @Test
    fun triggeredRoomStillSettlingBlocksCrossRoomPatrolEvenWithoutActiveProtection() {
        val engine = LoopPatrolEngine()
        val cfg = settings(forceJump = false)
        // Loop room A already settled at 102s; non-loop room B is TRIGGERED drawing at 106s (settles at 108s)
        val roomA = makeRoom(1L, "LoopA", loop = true, drawElapsed = 100_000L, status = EventStatus.TRIGGERED)
        val roomB = makeRoom(2L, "DrawingB", loop = false, drawElapsed = 106_000L, status = EventStatus.TRIGGERED)

        // At t=103s with activeProtection=null: Room B is still drawing -> MUST NOT jump away to Room A!
        val blocked = engine.onTick(listOf(roomA, roomB), cfg, 103_000L, 1_003_000L, null, 2L, true)
        assertTrue(blocked.isEmpty())
        assertEquals(listOf(1L), engine.pendingQueueIds())

        // At t=108s: Room B finished settling -> Room A jumps cleanly!
        val unblocked = engine.onTick(listOf(roomA, roomB), cfg, 108_000L, 1_008_000L, null, 2L, true)
        assertEquals(1L, (unblocked.single() as PatrolCommand.JumpToRoom).room.id)
    }

    @Test
    fun afkRound2FallsBackToTransparentWatchEvenIfA11yWasPreviouslyObserved() {
        val engine = LoopPatrolEngine()
        val cfg = settings()
        val roomA = makeRoom(1L, "LoopA", loop = true, drawElapsed = 100_000L)

        // Suppose A11y previously observed a badge on some room
        engine.markA11yOuterBadgeObserved()

        // Round 1 for Room A: stays 0-flash pure black (needsAfkTransparentWatch == false)
        engine.onTick(listOf(roomA), cfg, 103_000L, 1_003_000L, null, 1L, true)
        engine.markA11yOuterBadgeProbeAttempted(1L)
        assertFalse(engine.snapshot(104_000L, cfg).needsAfkTransparentWatch)

        // Round 1 times out at t=163s -> enters Round 2 -> after first A11y probe, falls back to transparent OCR!
        engine.onTick(listOf(roomA), cfg, 163_000L, 1_063_000L, null, 1L, true)
        assertEquals(2, engine.snapshot(163_000L, cfg).activeRound)
        engine.markA11yOuterBadgeProbeAttempted(1L)
        assertTrue(engine.snapshot(163_500L, cfg).needsAfkTransparentWatch)
    }

    @Test
    fun overdueDeadScheduledEventDoesNotDeadlockPatrolAndScreenLockYieldsWithoutPenalty() {
        val engine = LoopPatrolEngine()
        val cfg = settings()
        // Dead overdue SCHEDULED event (draw was 30s ago -> overdue > 15s) must not block patrol
        val deadRoom = makeRoom(9L, "DeadScheduled", loop = false, drawElapsed = 70_000L, status = EventStatus.SCHEDULED)
        val roomA = makeRoom(1L, "LoopA", loop = true, drawElapsed = 100_000L, status = EventStatus.TRIGGERED)

        val startCmds = engine.onTick(listOf(deadRoom, roomA), cfg, 103_000L, 1_003_000L, null, 1L, true)
        assertEquals(1L, (startCmds.single() as PatrolCommand.StartInPlaceWatch).room.id)

        // Physical screen locks mid-watch -> yields to FIFO front with ZERO miss penalty!
        val lockCmds = engine.onTick(listOf(deadRoom, roomA), cfg, 120_000L, 1_020_000L, null, 1L, false)
        assertEquals(listOf(PatrolCommand.YieldToTier1(1L)), lockCmds)
        assertNull(engine.activeRoomId())
        assertEquals(listOf(1L), engine.pendingQueueIds())
        assertEquals(0, engine.missCountFor(1L))
    }

    @Test
    fun capturingSheetIsNotClearedAsExternalCaptureBeforeOnCountdownCapturedRuns() {
        val engine = LoopPatrolEngine()
        val cfg = settings()
        val r = makeRoom(1L, "Walch", drawElapsed = 100_000L, status = EventStatus.TRIGGERED)
        engine.onTick(listOf(r), cfg, 102_500L, 1_002_500L, null, 1L, true)
        assertEquals(PatrolPhase.WATCHING_BADGE, engine.currentPhase())
        engine.onOuterBadgeDetected(1L, 105_000L, viaAccessibility = true)
        engine.onSuperGiftSheetOpened(1L, 106_000L)
        assertEquals(PatrolPhase.CAPTURING_SHEET, engine.currentPhase())

        // DB already has a new future countdown event, but worker hasn't called onCountdownCaptured yet
        val updated = makeRoom(
            1L, "Walch",
            drawElapsed = 900_000L,
            status = EventStatus.SCHEDULED,
            eventId = 9999L,
            nowElapsed = 106_500L,
            nowWall = 1_006_500L,
        )
        val cmds = engine.onTick(listOf(updated), cfg, 106_500L, 1_006_500L, null, 1L, true)
        assertTrue(cmds.isEmpty())
        assertEquals(PatrolPhase.CAPTURING_SHEET, engine.currentPhase())
        assertEquals(1L, engine.activeRoomId())

        engine.onCountdownCaptured(1L, capturedEventId = 9999L, taskAlreadyCompleted = false, nowElapsed = 106_600L)
        assertEquals(PatrolPhase.WAITING_TASK_DONE, engine.currentPhase())
    }

    @Test
    fun idleLoopWatchesCurrentForegroundLoopRoomInPlaceWithoutCrossRoomAmbush() {
        val engine = LoopPatrolEngine()
        val cfg = settings()
        val oldEndedRoom = makeRoom(1L, "ATK", loop = true, drawElapsed = 10_000L, status = EventStatus.TRIGGERED)
        val otherEndedRoom = makeRoom(2L, "Other", loop = true, drawElapsed = 20_000L, status = EventStatus.TRIGGERED)

        // Sitting inside oldEndedRoom with empty queue -> starts IN PLACE, never jumps to Other room
        val cmds = engine.onTick(
            rooms = listOf(oldEndedRoom, otherEndedRoom),
            settings = cfg,
            nowElapsed = 500_000L,
            nowWall = 2_000_000L,
            activeProtection = null,
            currentForegroundRoomId = 1L,
            isScreenUnlocked = true,
        )
        assertEquals(1L, engine.activeRoomId())
        assertTrue(cmds.single() is PatrolCommand.StartInPlaceWatch)
        assertEquals(1L, (cmds.single() as PatrolCommand.StartInPlaceWatch).room.id)

        // When NOT inside the room (or foreground is another app), stale old rooms do not jump cross-room
        val crossEngine = LoopPatrolEngine()
        val crossCmds = crossEngine.onTick(
            rooms = listOf(oldEndedRoom, otherEndedRoom),
            settings = cfg,
            nowElapsed = 500_000L,
            nowWall = 2_000_000L,
            activeProtection = null,
            currentForegroundRoomId = null,
            isScreenUnlocked = true,
        )
        assertTrue(crossCmds.isEmpty())
        assertNull(crossEngine.activeRoomId())
    }

    @Test
    fun navigationFailureFirstRotatesQueueTailWithoutMissThenOtherRoomJumps() {
        val engine = LoopPatrolEngine()
        val cfg = settings()
        val roomA = makeRoom(1L, "SlowA", loop = true, drawElapsed = 100_000L)
        val roomB = makeRoom(2L, "FastB", loop = true, drawElapsed = 100_500L)

        engine.onTick(listOf(roomA, roomB), cfg, 103_000L, 1_003_000L, null, null, true)
        assertEquals(1L, engine.activeRoomId())
        assertEquals(listOf(2L), engine.pendingQueueIds())

        // Navigation never confirmed on screen: rotate A to FIFO tail with ZERO miss penalty
        val releaseCmds = engine.onActiveRoomNavigationFailed(1L)
        assertTrue(releaseCmds.isEmpty())
        assertNull(engine.activeRoomId())
        assertEquals(0, engine.missCountFor(1L))
        assertTrue(engine.hibernatedIds().isEmpty())
        assertEquals(listOf(2L, 1L), engine.pendingQueueIds())

        // Immediately advances to B instead of burning another 60s on unreachable A
        val nextCmds = engine.onTick(listOf(roomA, roomB), cfg, 104_000L, 1_004_000L, null, null, true)
        val jumpB = nextCmds.single() as PatrolCommand.JumpToRoom
        assertEquals(2L, jumpB.room.id)
        assertEquals(2L, engine.activeRoomId())
    }

    @Test
    fun consecutiveNavigationFailuresOnUnreachableSingleRoomAreBoundedAndHibernate() {
        val engine = LoopPatrolEngine()
        val cfg = settings()
        val roomA = makeRoom(1L, "SlowA", loop = true, drawElapsed = 100_000L)
        engine.onTick(listOf(roomA), cfg, 103_000L, 1_003_000L, null, null, true)
        assertEquals(1L, engine.activeRoomId())

        // 1st consecutive nav failure: requeue at tail, 0 miss
        assertTrue(engine.onActiveRoomNavigationFailed(1L).isEmpty())
        assertEquals(0, engine.missCountFor(1L))
        assertEquals(listOf(1L), engine.pendingQueueIds())
        val retryCmds = engine.onTick(listOf(roomA), cfg, 104_000L, 1_004_000L, null, null, true)
        assertTrue(retryCmds.single() is PatrolCommand.JumpToRoom)

        // 2nd consecutive nav failure: normal miss #1, still not hibernated
        assertTrue(engine.onActiveRoomNavigationFailed(1L).isEmpty())
        assertEquals(1, engine.missCountFor(1L))
        assertTrue(engine.hibernatedIds().isEmpty())
        engine.onTick(listOf(roomA), cfg, 105_000L, 1_005_000L, null, null, true)
        assertEquals(1L, engine.activeRoomId())

        // 3rd consecutive nav failure: normal miss #2 -> hibernates cleanly with command
        val hibernateCmds = engine.onActiveRoomNavigationFailed(1L)
        assertEquals(listOf(PatrolCommand.NotifyRoomHibernated(1L, "SlowA")), hibernateCmds)
        assertEquals(setOf(1L), engine.hibernatedIds())
        assertTrue(engine.pendingQueueIds().isEmpty())
        assertNull(engine.activeRoomId())
    }

    @Test
    fun navigationFailureNeverReleasesAfterCountdownAlreadyLocked() {
        val engine = LoopPatrolEngine()
        val cfg = settings()
        val roomA = makeRoom(1L, "RoomA", drawElapsed = 100_000L, status = EventStatus.TRIGGERED)
        engine.onTick(listOf(roomA), cfg, 103_000L, 1_003_000L, null, 1L, true)
        engine.onOuterBadgeDetected(1L, 105_000L, viaAccessibility = true)
        engine.onSuperGiftSheetOpened(1L, 106_000L)
        engine.onCountdownCaptured(1L, capturedEventId = 777L, taskAlreadyCompleted = false, nowElapsed = 108_000L)
        assertEquals(PatrolPhase.WAITING_TASK_DONE, engine.currentPhase())

        val cmds = engine.onActiveRoomNavigationFailed(1L)
        assertTrue(cmds.isEmpty())
        assertEquals(1L, engine.activeRoomId())
        assertEquals(PatrolPhase.WAITING_TASK_DONE, engine.currentPhase())
        assertEquals(0, engine.missCountFor(1L))
    }

    @Test
    fun falseSheetCaptureAbortsBackToWatchingBadgeWithoutMissPenalty() {
        val engine = LoopPatrolEngine()
        val cfg = settings()
        val roomA = makeRoom(1L, "RoomA", drawElapsed = 100_000L, status = EventStatus.TRIGGERED)
        engine.onTick(listOf(roomA), cfg, 103_000L, 1_003_000L, null, 1L, true)
        assertEquals(1L, engine.activeRoomId())
        assertEquals(PatrolPhase.WATCHING_BADGE, engine.currentPhase())

        engine.onOuterBadgeDetected(1L, 105_000L, viaAccessibility = true)
        engine.onSuperGiftSheetOpened(1L, 106_000L)
        assertEquals(PatrolPhase.CAPTURING_SHEET, engine.currentPhase())

        // Non-gift popup (product/scent card): abort cleanly without miss or queue rotation
        assertTrue(engine.onFalseSheetCaptureAborted(1L, 114_000L))
        assertEquals(1L, engine.activeRoomId())
        assertEquals(PatrolPhase.WATCHING_BADGE, engine.currentPhase())
        assertEquals(0, engine.missCountFor(1L))
        assertTrue(engine.hibernatedIds().isEmpty())
        assertEquals(0, engine.pendingQueueIds().count { it == 1L })

        // Must NOT abort once a real countdown is locked and phase moved on
        engine.onSuperGiftSheetOpened(1L, 116_000L)
        engine.onCountdownCaptured(1L, capturedEventId = 555L, taskAlreadyCompleted = false, nowElapsed = 118_000L)
        assertEquals(PatrolPhase.WAITING_TASK_DONE, engine.currentPhase())
        assertEquals(false, engine.onFalseSheetCaptureAborted(1L, 119_000L))
        assertEquals(1L, engine.activeRoomId())
        assertEquals(0, engine.missCountFor(1L))
    }

    @Test
    fun alreadyParticipatedRoomStopsWatchingWithZeroMissAndResumesAfterDrawWindow() {
        val engine = LoopPatrolEngine()
        val cfg = settings()
        val roomA = makeRoom(1L, "RoomA", loop = true, drawElapsed = null)
        engine.onTick(listOf(roomA), cfg, 100_000L, 1_000_000L, null, 1L, true)
        assertEquals(1L, engine.activeRoomId())
        assertEquals(PatrolPhase.WATCHING_BADGE, engine.currentPhase())

        // Outer badge shows 「已参与」 -> immediately stop loop/detection with NO miss penalty
        assertTrue(engine.onActiveRoomAlreadyParticipated(1L, nowElapsed = 102_000L, outerRemainingMs = 120_000L))
        assertNull(engine.activeRoomId())
        assertEquals(PatrolPhase.IDLE, engine.currentPhase())
        assertEquals(0, engine.missCountFor(1L))
        assertTrue(engine.hibernatedIds().isEmpty())
        assertTrue(engine.pendingQueueIds().isEmpty())

        // Still inside the participated bag's window: do NOT re-bootstrap in-place watch even if standing in room
        val skipUntil = 102_000L + 120_000L + com.example.giftbag.scheduler.GiftQueuePlanner.POST_DRAW_SETTLE_MS
        val duringCmds = engine.onTick(listOf(roomA), cfg, 150_000L, 1_050_000L, null, 1L, true)
        assertTrue(duringCmds.none { it is PatrolCommand.StartInPlaceWatch || it is PatrolCommand.JumpToRoom })
        assertNull(engine.activeRoomId())

        // After the participated bag's draw window expires, fresh-bag watching becomes eligible again
        engine.onTick(listOf(roomA), cfg, skipUntil + 1_000L, 1_225_000L, null, 1L, true)
        assertEquals(1L, engine.activeRoomId())
    }

    @Test
    fun alreadyParticipatedRoomSkipsSettledDrawReenqueueUntilSuppressionExpires() {
        val engine = LoopPatrolEngine()
        val cfg = settings()
        val settle = com.example.giftbag.scheduler.GiftQueuePlanner.POST_DRAW_SETTLE_MS
        val roomA = makeRoom(1L, "RoomA", loop = true, drawElapsed = 120_000L, status = EventStatus.TRIGGERED)

        // Before draw settles, room isn't queued yet
        engine.onTick(listOf(roomA), cfg, 100_000L, 1_000_000L, null, null, true)
        assertTrue(engine.pendingQueueIds().isEmpty())

        // Mark already participated before its draw settles (fallback-style remaining 60s window)
        engine.onActiveRoomAlreadyParticipated(1L, nowElapsed = 100_000L, outerRemainingMs = 60_000L)
        val skipUntil = 100_000L + 60_000L + settle

        // At its draw+settle moment (while still suppressed): must NOT be enqueued for another round
        engine.onTick(listOf(roomA), cfg, 121_000L + settle, 1_121_000L + settle, null, null, true)
        assertTrue(engine.pendingQueueIds().isEmpty())
        assertNull(engine.activeRoomId())

        // Once suppression expires (still within 60s settle-recency window): eligible again for next bag
        engine.onTick(listOf(roomA), cfg, skipUntil + 500L, 1_060_500L + settle, null, null, true)
        assertTrue(engine.pendingQueueIds().contains(1L) || engine.activeRoomId() == 1L)
    }
}
