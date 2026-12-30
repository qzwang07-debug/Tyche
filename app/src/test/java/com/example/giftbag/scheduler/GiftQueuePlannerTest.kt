package com.example.giftbag.scheduler

import com.example.giftbag.data.AppSettings
import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.GiftEvent
import com.example.giftbag.data.LeadTimePolicy
import com.example.giftbag.data.Room
import com.example.giftbag.data.RoomWithEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GiftQueuePlannerTest {
    private fun entry(
        id: Long,
        name: String,
        priority: Int,
        remainingSec: Int,
        enabled: Boolean = true,
        leadOverride: Int? = null,
        observedWall: Long = 100_000L,
        observedElapsed: Long = 10_000L,
        status: EventStatus = EventStatus.SCHEDULED,
    ): RoomWithEvent {
        val room = Room(
            id = id,
            name = name,
            url = "https://v.douyin.com/$id/",
            enabled = enabled,
            priority = priority,
            leadSecondsOverride = leadOverride,
        )
        val event = GiftEvent(
            id = id * 10,
            roomId = id,
            observedAt = observedWall,
            observedElapsedRealtime = observedElapsed,
            remainingSeconds = remainingSec,
            triggerAt = observedWall + remainingSec * 1000L,
            triggerElapsedRealtime = observedElapsed + remainingSec * 1000L,
            confidence = 0.9f,
            status = status,
        )
        return RoomWithEvent(room, event)
    }

    @Test
    fun sortsByAlarmTimeThenPriority() {
        val rooms = listOf(
            entry(1, "Later", priority = 1, remainingSec = 60),
            entry(2, "SoonLowPri", priority = 8, remainingSec = 20),
            entry(3, "SoonHighPri", priority = 2, remainingSec = 20),
            entry(4, "Disabled", priority = 1, remainingSec = 5, enabled = false),
        )
        val queue = GiftQueuePlanner.planQueue(rooms, AppSettings(defaultLeadSeconds = 5), nowElapsed = 10_000L, nowWall = 100_000L)
        assertEquals(listOf("SoonHighPri", "SoonLowPri", "Later"), queue.map { it.room.name })
    }

    @Test
    fun pauseAllReturnsEmptyQueueAndResumeRestores() {
        val rooms = listOf(entry(1, "Room1", priority = 1, remainingSec = 30))
        val paused = GiftQueuePlanner.planQueue(rooms, AppSettings(allPaused = true), 10_000L, 100_000L)
        assertTrue(paused.isEmpty())
        val resumed = GiftQueuePlanner.planQueue(rooms, AppSettings(allPaused = false), 10_000L, 100_000L)
        assertEquals(1, resumed.size)
    }

    @Test
    fun honorsLeadOverrideAndOrdersSimultaneousDueItemsByEarliestDrawFirst() {
        val rooms = listOf(
            entry(1, "OverrideLongLead", priority = 2, remainingSec = 15, leadOverride = 15),
            entry(2, "DueNowA", priority = 5, remainingSec = 5, leadOverride = 5),
            entry(3, "DueNowB", priority = 1, remainingSec = 5, leadOverride = 5),
            entry(4, "Future", priority = 1, remainingSec = 60),
        )
        val due = GiftQueuePlanner.findDueItems(rooms, AppSettings(defaultLeadSeconds = 5), 10_000L, 100_000L)
        // Earliest-drawing rooms (5s) MUST execute before later-drawing (15s) even when 15s has higher priority
        assertEquals(listOf("DueNowB", "DueNowA", "OverrideLongLead"), due.map { it.room.name })
    }

    @Test
    fun normalizesLeadTimeToFiveSecondStepsWithinRange() {
        assertEquals(5, LeadTimePolicy.normalize(2))
        assertEquals(5, LeadTimePolicy.normalize(7))
        assertEquals(10, LeadTimePolicy.normalize(8))
        assertEquals(15, LeadTimePolicy.normalize(15))
        assertEquals(60, LeadTimePolicy.normalize(60))
        assertEquals(60, LeadTimePolicy.normalize(99))
    }

    @Test
    fun preservesMonotonicTimingAcrossWallClockJump() {
        val ev = entry(1, "R1", 1, remainingSec = 60, observedWall = 100_000L, observedElapsed = 10_000L).event!!
        val actions = GiftQueuePlanner.computeTimeChangeReconcile(
            events = listOf(ev),
            nowWall = 500_000L, // wall clock jumped +400s
            nowElapsed = 20_000L, // only 10s elapsed monotonically
        )
        assertEquals(1, actions.size)
        val update = actions[0] as TimeReconcileAction.UpdateWallClock
        assertEquals(550_000L, update.newTriggerAtWall)
        assertEquals(70_000L, update.triggerElapsed)
    }

    @Test
    fun bootRecoveryReschedulesFutureAndExpiresOldEvents() {
        val futureEvent = entry(1, "Future", 1, remainingSec = 120, observedWall = 100_000L).event!!
        val oldEvent = entry(2, "Expired", 1, remainingSec = 10, observedWall = 100_000L).event!!
        val actions = GiftQueuePlanner.computeBootRecovery(
            events = listOf(futureEvent, oldEvent),
            nowWall = 160_000L,
            nowElapsed = 5_000L,
        )
        val reschedule = actions.first { it is BootRecoveryAction.Reschedule } as BootRecoveryAction.Reschedule
        assertEquals(futureEvent.id, reschedule.eventId)
        assertEquals(65_000L, reschedule.newTriggerElapsed)

        val expire = actions.first { it is BootRecoveryAction.MarkExpired } as BootRecoveryAction.MarkExpired
        assertEquals(oldEvent.id, expire.eventId)
    }

    @Test
    fun fiveSecondGapOnlyNotifiesAndNeverStealsOrRelaysJump() {
        // User scenario: lead = 50s, Room A draws at 110s, Room B draws at 115s (5s after A).
        val settings = AppSettings(defaultLeadSeconds = 50, forceJumpEnabled = true)
        val roomA = entry(1, "RoomA", priority = 5, remainingSec = 100, observedElapsed = 10_000L, observedWall = 100_000L)
        val roomB = entry(2, "RoomB", priority = 5, remainingSec = 105, observedElapsed = 10_000L, observedWall = 100_000L)

        // At t = 60s (50s before Room A's 110s draw): A fires with no active protection -> JumpNow
        val dueAt60 = GiftQueuePlanner.findDueItems(listOf(roomA, roomB), settings, nowElapsed = 60_000L, nowWall = 150_000L)
        assertEquals(listOf("RoomA"), dueAt60.map { it.room.name })
        assertEquals(ForceJumpDecision.JumpNow, GiftQueuePlanner.decideForceJump(dueAt60[0], null, nowElapsed = 60_000L))

        // Room A is now protected until 110s + 2s settlement = 112s
        val protectionA = ActiveJumpProtection(
            roomId = 1L,
            drawElapsedMs = 110_000L,
            protectedUntilElapsedMs = 110_000L + GiftQueuePlanner.POST_DRAW_SETTLE_MS,
        )

        // 5 seconds later (t = 65s): Room B draws at 115s -> 115s - 112s = 3s (< 3.5s min) -> MUST NOT steal or relay!
        val dueAt65 = GiftQueuePlanner.findDueItems(
            rooms = listOf(roomB),
            settings = settings,
            nowElapsed = 65_000L,
            nowWall = 155_000L,
            activeProtectedUntilElapsed = protectionA.protectedUntilElapsedMs,
        )
        assertEquals(listOf("RoomB"), dueAt65.map { it.room.name })
        val decisionB = GiftQueuePlanner.decideForceJump(dueAt65[0], protectionA, nowElapsed = 65_000L)
        assertTrue(decisionB is ForceJumpDecision.NotifyOnlyTooClose)
        assertEquals(5_000L, (decisionB as ForceJumpDecision.NotifyOnlyTooClose).drawGapMillis)

        // 7s gap (117s - 112s = 5s >= 3.5s min) -> CAN relay cleanly after 2s settlement!
        val roomB7 = entry(3, "RoomB7", priority = 5, remainingSec = 107, observedElapsed = 10_000L, observedWall = 100_000L)
        val dueB7 = GiftQueuePlanner.findDueItems(
            rooms = listOf(roomB7),
            settings = settings,
            nowElapsed = 67_000L,
            nowWall = 157_000L,
            activeProtectedUntilElapsed = protectionA.protectedUntilElapsedMs,
        )
        val decisionB7 = GiftQueuePlanner.decideForceJump(dueB7[0], protectionA, nowElapsed = 67_000L)
        assertTrue(decisionB7 is ForceJumpDecision.DeferRelay)
        assertEquals(112_000L, (decisionB7 as ForceJumpDecision.DeferRelay).relayAtElapsedMs)
        assertEquals(5_000L, decisionB7.remainingAtRelayMs)
    }

    @Test
    fun sequentialRelay25To32To39JumpsEveryRoomWithoutSkippingMiddleRoom() {
        // User regression scenario: Room25 draws at t=25s, Room32 at t=32s, Room39 at t=39s (lead = 50s).
        // With 2s post-draw settlement + earliest-draw sorting, it MUST jump 25 -> 32 -> 39 in order!
        val settings = AppSettings(defaultLeadSeconds = 50, forceJumpEnabled = true)
        val r25 = entry(1, "Room25", priority = 5, remainingSec = 25, observedElapsed = 0L, observedWall = 100_000L)
        val r32 = entry(2, "Room32", priority = 5, remainingSec = 32, observedElapsed = 0L, observedWall = 100_000L)
        val r39 = entry(3, "Room39", priority = 1, remainingSec = 39, observedElapsed = 0L, observedWall = 100_000L)

        // At t = 0s: all 3 are inside 50s lead window -> due order MUST be [Room25, Room32, Room39]
        val dueAt0 = GiftQueuePlanner.findDueItems(listOf(r39, r32, r25), settings, nowElapsed = 0L, nowWall = 100_000L)
        assertEquals(listOf("Room25", "Room32", "Room39"), dueAt0.map { it.room.name })

        // Room25 jumps immediately -> protected until 25 + 2 = 27s
        assertEquals(ForceJumpDecision.JumpNow, GiftQueuePlanner.decideForceJump(dueAt0[0], null, nowElapsed = 0L))
        val prot25 = ActiveJumpProtection(roomId = 1L, drawElapsedMs = 25_000L, protectedUntilElapsedMs = 27_000L)

        // Room32 (5s left after 27s) -> DeferRelay(27s) (NOT skipped!)
        val dec32 = GiftQueuePlanner.decideForceJump(dueAt0[1], prot25, nowElapsed = 0L)
        assertTrue(dec32 is ForceJumpDecision.DeferRelay)
        assertEquals(27_000L, (dec32 as ForceJumpDecision.DeferRelay).relayAtElapsedMs)

        // Room39 (12s left after 27s) -> DeferRelay(27s)
        val dec39 = GiftQueuePlanner.decideForceJump(dueAt0[2], prot25, nowElapsed = 0L)
        assertTrue(dec39 is ForceJumpDecision.DeferRelay)

        // Even if Room32 is RELAY_PENDING while Room39 is still SCHEDULED (alarmAt = 39 - 50 = -11s < 27s!),
        // at t = 27s Room32 MUST STILL sort and jump BEFORE Room39!
        val r32Relay = entry(2, "Room32", priority = 5, remainingSec = 32, observedElapsed = 0L, observedWall = 100_000L, status = EventStatus.RELAY_PENDING)
        val r39Sched = entry(3, "Room39", priority = 1, remainingSec = 39, observedElapsed = 0L, observedWall = 100_000L, status = EventStatus.SCHEDULED)
        val dueAt27 = GiftQueuePlanner.findDueItems(
            rooms = listOf(r39Sched, r32Relay),
            settings = settings,
            nowElapsed = 27_000L,
            nowWall = 127_000L,
            activeProtectedUntilElapsed = prot25.protectedUntilElapsedMs,
        )
        assertEquals(listOf("Room32", "Room39"), dueAt27.map { it.room.name })
        assertEquals(ForceJumpDecision.JumpNow, GiftQueuePlanner.decideForceJump(dueAt27[0], prot25, nowElapsed = 27_000L))

        // Room32 jumps -> protected until 32 + 2 = 34s -> Room39 defers cleanly to 34s with 5s left!
        val prot32 = ActiveJumpProtection(roomId = 2L, drawElapsedMs = 32_000L, protectedUntilElapsedMs = 34_000L)
        val dec39After32 = GiftQueuePlanner.decideForceJump(dueAt27[1], prot32, nowElapsed = 27_000L)
        assertTrue(dec39After32 is ForceJumpDecision.DeferRelay)
        assertEquals(34_000L, (dec39After32 as ForceJumpDecision.DeferRelay).relayAtElapsedMs)
        assertEquals(5_000L, dec39After32.remainingAtRelayMs)

        // At t = 34s -> Room39 jumps!
        val r39Relay = entry(3, "Room39", priority = 1, remainingSec = 39, observedElapsed = 0L, observedWall = 100_000L, status = EventStatus.RELAY_PENDING)
        val dueAt34 = GiftQueuePlanner.findDueItems(
            rooms = listOf(r39Relay),
            settings = settings,
            nowElapsed = 34_000L,
            nowWall = 134_000L,
            activeProtectedUntilElapsed = prot32.protectedUntilElapsedMs,
        )
        assertEquals(listOf("Room39"), dueAt34.map { it.room.name })
        assertEquals(ForceJumpDecision.JumpNow, GiftQueuePlanner.decideForceJump(dueAt34[0], prot32, nowElapsed = 34_000L))
    }

    @Test
    fun strategyBRelaysAfterPreviousDrawSettlesAndChainsMultipleRooms() {
        // lead = 50s; Room A draws at 110s (protected until 112s), Room B at 130s, Room C at 148s.
        val settings = AppSettings(defaultLeadSeconds = 50, forceJumpEnabled = true)
        val protectionA = ActiveJumpProtection(
            roomId = 1L,
            drawElapsedMs = 110_000L,
            protectedUntilElapsedMs = 112_000L,
        )
        val roomB = entry(2, "RoomB", priority = 5, remainingSec = 120, observedElapsed = 10_000L, observedWall = 100_000L)
        val roomC = entry(3, "RoomC", priority = 1, remainingSec = 138, observedElapsed = 10_000L, observedWall = 100_000L)

        // At t = 80s (50s before Room B draws at 130s): A is protected -> B defers to 112s with 18s left
        val dueAt80 = GiftQueuePlanner.findDueItems(
            rooms = listOf(roomB, roomC),
            settings = settings,
            nowElapsed = 80_000L,
            nowWall = 170_000L,
            activeProtectedUntilElapsed = protectionA.protectedUntilElapsedMs,
        )
        assertEquals(listOf("RoomB"), dueAt80.map { it.room.name })
        val deferB = GiftQueuePlanner.decideForceJump(dueAt80[0], protectionA, nowElapsed = 80_000L)
        assertTrue(deferB is ForceJumpDecision.DeferRelay)
        assertEquals(112_000L, (deferB as ForceJumpDecision.DeferRelay).relayAtElapsedMs)
        assertEquals(18_000L, deferB.remainingAtRelayMs)

        // Mark both B and C as RELAY_PENDING
        val relayB = entry(2, "RoomB", priority = 5, remainingSec = 120, observedElapsed = 10_000L, observedWall = 100_000L, status = EventStatus.RELAY_PENDING)
        val relayC = entry(3, "RoomC", priority = 1, remainingSec = 138, observedElapsed = 10_000L, observedWall = 100_000L, status = EventStatus.RELAY_PENDING)

        // At t = 111.2s (before A settles at 112s): RELAY_PENDING must NOT trigger early despite 1500ms tolerance
        val notDueYet = GiftQueuePlanner.findDueItems(
            rooms = listOf(relayB, relayC),
            settings = settings,
            nowElapsed = 111_200L,
            nowWall = 201_200L,
            activeProtectedUntilElapsed = protectionA.protectedUntilElapsedMs,
        )
        assertTrue(notDueYet.isEmpty())

        // At t = 112s (A finished drawing + 2s settle): B jumps BEFORE C (sooner draw 130s < 148s even though C has higher priority)
        val dueAt112 = GiftQueuePlanner.findDueItems(
            rooms = listOf(relayB, relayC),
            settings = settings,
            nowElapsed = 112_000L,
            nowWall = 202_000L,
            activeProtectedUntilElapsed = protectionA.protectedUntilElapsedMs,
        )
        assertEquals(listOf("RoomB", "RoomC"), dueAt112.map { it.room.name })
        assertEquals(ForceJumpDecision.JumpNow, GiftQueuePlanner.decideForceJump(dueAt112[0], protectionA, nowElapsed = 112_000L))

        // Once B jumps, protection advances to B's 130s + 2s = 132s -> C defers to 132s with 16s left!
        val protectionB = ActiveJumpProtection(roomId = 2L, drawElapsedMs = 130_000L, protectedUntilElapsedMs = 132_000L)
        val deferC = GiftQueuePlanner.decideForceJump(dueAt112[1], protectionB, nowElapsed = 112_000L)
        assertTrue(deferC is ForceJumpDecision.DeferRelay)
        assertEquals(132_000L, (deferC as ForceJumpDecision.DeferRelay).relayAtElapsedMs)
        assertEquals(16_000L, deferC.remainingAtRelayMs)
    }

    @Test
    fun overdueGuardAndManualJumpDedupBehaveAccurately() {
        assertTrue(GiftQueuePlanner.isTooOverdueForAutoJump(-16_000L))
        assertTrue(GiftQueuePlanner.isTooOverdueForAutoJump(-197_000L))
        assertEquals(false, GiftQueuePlanner.isTooOverdueForAutoJump(-5_000L))
        assertEquals(false, GiftQueuePlanner.isTooOverdueForAutoJump(20_000L))

        val imminent = entry(1, "Imminent", priority = 5, remainingSec = 25, observedElapsed = 10_000L, observedWall = 100_000L).event!!
        assertTrue(GiftQueuePlanner.shouldConsumeAlarmOnManualJump(imminent, effectiveLeadSeconds = 20, nowElapsed = 10_000L, nowWall = 100_000L))

        val farAway = entry(2, "FarAway", priority = 5, remainingSec = 300, observedElapsed = 10_000L, observedWall = 100_000L).event!!
        assertEquals(false, GiftQueuePlanner.shouldConsumeAlarmOnManualJump(farAway, effectiveLeadSeconds = 20, nowElapsed = 10_000L, nowWall = 100_000L))

        val relay = entry(3, "Relay", priority = 5, remainingSec = 90, observedElapsed = 10_000L, observedWall = 100_000L, status = EventStatus.RELAY_PENDING).event!!
        assertTrue(GiftQueuePlanner.shouldConsumeAlarmOnManualJump(relay, effectiveLeadSeconds = 20, nowElapsed = 10_000L, nowWall = 100_000L))
    }
}
