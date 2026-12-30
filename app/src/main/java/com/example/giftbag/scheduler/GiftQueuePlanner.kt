package com.example.giftbag.scheduler

import com.example.giftbag.data.AppSettings
import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.GiftEvent
import com.example.giftbag.data.Room
import com.example.giftbag.data.RoomWithEvent

data class ScheduledItem(
    val room: Room,
    val event: GiftEvent,
    val effectiveLeadSeconds: Int,
    val alarmAtElapsed: Long,
    val remainingToTriggerMillis: Long,
)

data class ActiveJumpProtection(
    val roomId: Long,
    val drawElapsedMs: Long,
    val protectedUntilElapsedMs: Long,
)

sealed class ForceJumpDecision {
    /** No active draw is being protected: safe to force-jump immediately. */
    data object JumpNow : ForceJumpDecision()

    /**
     * Previous force-jumped room is still waiting to draw/settle, but this room still has
     * enough time remaining after protection ends to perform a Strategy-B relay auto-jump.
     */
    data class DeferRelay(
        val relayAtElapsedMs: Long,
        val remainingAtRelayMs: Long,
    ) : ForceJumpDecision()

    /**
     * Previous force-jumped room is still drawing/settling and this room is too close to
     * make it after settlement (e.g., 5s gap): notify ONLY, never interrupt or auto-jump.
     */
    data class NotifyOnlyTooClose(
        val drawGapMillis: Long,
    ) : ForceJumpDecision()
}

sealed class BootRecoveryAction {
    data class Reschedule(
        val eventId: Long,
        val triggerAtWall: Long,
        val newObservedElapsed: Long,
        val newTriggerElapsed: Long,
    ) : BootRecoveryAction()

    data class MarkExpired(val eventId: Long) : BootRecoveryAction()
}

sealed class TimeReconcileAction {
    data class UpdateWallClock(
        val eventId: Long,
        val newTriggerAtWall: Long,
        val observedElapsed: Long,
        val triggerElapsed: Long,
    ) : TimeReconcileAction()
}

object GiftQueuePlanner {
    private const val OVERDUE_EXPIRE_MS = 30_000L

    /** If an alarm wakes up more than 15s AFTER 00:00 draw, skip yanking user to an ended bag. */
    const val MAX_AUTO_JUMP_OVERDUE_MS = 15_000L

    /** If the user manually jumps into a room within lead + 20s, consume its imminent alarm. */
    const val MANUAL_JUMP_DEDUP_EXTRA_MS = 20_000L

    /** Wait after Room A's 00:00 draw so Douyin finishes judging & popping win/loss result. */
    const val POST_DRAW_SETTLE_MS = 2_000L

    /**
     * Minimum remaining time Room B must still have when Room A's post-draw settlement finishes
     * in order to schedule a Strategy-B relay jump. With POST_DRAW_SETTLE_MS = 2s, a 5s draw gap
     * leaves 3s (< 3.5s) -> notify only; >= 6s gap (e.g. 25 -> 32 -> 39) relays sequentially.
     */
    const val MIN_RELAY_REMAINING_MS = 3_500L

    /**
     * Minimum remaining time required when an already-queued RELAY_PENDING room wakes up after
     * protection expires, absorbing minor OEM alarm jitter without dropping a scheduled relay.
     */
    const val MIN_RELAY_EXECUTE_REMAINING_MS = 1_500L

    fun isTooOverdueForAutoJump(remainingToTriggerMillis: Long): Boolean =
        remainingToTriggerMillis < -MAX_AUTO_JUMP_OVERDUE_MS

    fun shouldConsumeAlarmOnManualJump(
        event: GiftEvent,
        effectiveLeadSeconds: Int,
        nowElapsed: Long,
        nowWall: Long,
    ): Boolean {
        if (event.status == EventStatus.RELAY_PENDING) return true
        if (event.status != EventStatus.SCHEDULED) return false
        val remainingMs = event.remainingMillisAt(nowElapsed, nowWall)
        val imminentWindowMs = effectiveLeadSeconds * 1000L + MANUAL_JUMP_DEDUP_EXTRA_MS
        return remainingMs <= imminentWindowMs
    }

    fun planQueue(
        rooms: List<RoomWithEvent>,
        settings: AppSettings,
        nowElapsed: Long,
        nowWall: Long,
        activeProtectedUntilElapsed: Long = 0L,
    ): List<ScheduledItem> {
        if (settings.allPaused) return emptyList()
        return rooms.mapNotNull { entry ->
            val event = entry.event ?: return@mapNotNull null
            val isSchedulable = event.status == EventStatus.SCHEDULED || event.status == EventStatus.RELAY_PENDING
            if (!entry.room.enabled || entry.room.linkExpired || !isSchedulable) {
                return@mapNotNull null
            }
            val leadSec = entry.room.effectiveLeadSeconds(settings.defaultLeadSeconds)
            val remainingMs = event.remainingMillisAt(nowElapsed, nowWall)
            val alarmAtElapsed = if (event.status == EventStatus.RELAY_PENDING) {
                if (activeProtectedUntilElapsed > nowElapsed) activeProtectedUntilElapsed else nowElapsed
            } else {
                nowElapsed + remainingMs - (leadSec * 1000L)
            }
            ScheduledItem(
                room = entry.room,
                event = event,
                effectiveLeadSeconds = leadSec,
                alarmAtElapsed = alarmAtElapsed,
                remainingToTriggerMillis = remainingMs,
            )
        }.sortedWith(
            // All already-due items share the same immediate bucket (`nowElapsed`) and MUST execute
            // strictly in earliest-draw order (`remainingToTriggerMillis`), so a later-drawing
            // SCHEDULED room whose `draw - lead < nowElapsed` NEVER jumps ahead of an earlier-drawing
            // RELAY_PENDING (or shorter-lead) room.
            compareBy<ScheduledItem> { maxOf(it.alarmAtElapsed, nowElapsed) }
                .thenBy { it.remainingToTriggerMillis }
                .thenBy { it.room.priority }
                .thenBy { it.event.id },
        )
    }

    fun findDueItems(
        rooms: List<RoomWithEvent>,
        settings: AppSettings,
        nowElapsed: Long,
        nowWall: Long,
        toleranceMs: Long = 1500L,
        activeProtectedUntilElapsed: Long = 0L,
    ): List<ScheduledItem> {
        return planQueue(rooms, settings, nowElapsed, nowWall, activeProtectedUntilElapsed)
            .filter {
                val itemTolerance = if (it.event.status == EventStatus.RELAY_PENDING) 0L else toleranceMs
                it.alarmAtElapsed <= nowElapsed + itemTolerance
            }
            .sortedWith(
                compareBy<ScheduledItem> { it.remainingToTriggerMillis }
                    .thenBy { it.room.priority }
                    .thenBy { it.event.id },
            )
    }

    fun decideForceJump(
        item: ScheduledItem,
        activeProtection: ActiveJumpProtection?,
        nowElapsed: Long,
    ): ForceJumpDecision {
        val drawElapsed = nowElapsed + item.remainingToTriggerMillis
        if (activeProtection == null || nowElapsed >= activeProtection.protectedUntilElapsedMs) {
            return if (item.event.status == EventStatus.RELAY_PENDING &&
                item.remainingToTriggerMillis < MIN_RELAY_EXECUTE_REMAINING_MS
            ) {
                ForceJumpDecision.NotifyOnlyTooClose(drawGapMillis = 0L)
            } else {
                ForceJumpDecision.JumpNow
            }
        }
        if (activeProtection.roomId == item.room.id) {
            return ForceJumpDecision.JumpNow
        }

        val relayAt = activeProtection.protectedUntilElapsedMs
        val remainingAtRelay = drawElapsed - relayAt
        return if (remainingAtRelay >= MIN_RELAY_REMAINING_MS) {
            ForceJumpDecision.DeferRelay(
                relayAtElapsedMs = relayAt,
                remainingAtRelayMs = remainingAtRelay,
            )
        } else {
            val drawGap = (drawElapsed - activeProtection.drawElapsedMs).coerceAtLeast(0L)
            ForceJumpDecision.NotifyOnlyTooClose(drawGapMillis = drawGap)
        }
    }

    fun computeBootRecovery(
        events: List<GiftEvent>,
        nowWall: Long,
        nowElapsed: Long,
    ): List<BootRecoveryAction> {
        return events.filter {
            it.status == EventStatus.SCHEDULED || it.status == EventStatus.RELAY_PENDING
        }.map { event ->
            val remainingMs = event.triggerAt - nowWall
            if (remainingMs < -OVERDUE_EXPIRE_MS) {
                BootRecoveryAction.MarkExpired(event.id)
            } else {
                val safeRemaining = remainingMs.coerceAtLeast(0L)
                BootRecoveryAction.Reschedule(
                    eventId = event.id,
                    triggerAtWall = event.triggerAt,
                    newObservedElapsed = nowElapsed,
                    newTriggerElapsed = nowElapsed + safeRemaining,
                )
            }
        }
    }

    fun computeTimeChangeReconcile(
        events: List<GiftEvent>,
        nowWall: Long,
        nowElapsed: Long,
    ): List<TimeReconcileAction> {
        return events.filter {
            it.status == EventStatus.SCHEDULED || it.status == EventStatus.RELAY_PENDING
        }.mapNotNull { event ->
            if (event.triggerElapsedRealtime <= 0L || nowElapsed < event.observedElapsedRealtime) {
                return@mapNotNull null
            }
            val remainingMs = event.triggerElapsedRealtime - nowElapsed
            TimeReconcileAction.UpdateWallClock(
                eventId = event.id,
                newTriggerAtWall = nowWall + remainingMs,
                observedElapsed = event.observedElapsedRealtime,
                triggerElapsed = event.triggerElapsedRealtime,
            )
        }
    }
}
