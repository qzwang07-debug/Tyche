package com.example.giftbag.patrol

import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.RoomWithEvent
import com.example.giftbag.scheduler.ActiveJumpProtection
import com.example.giftbag.scheduler.GiftQueuePlanner

/**
 * Decides when OLED AFK pure-black overlay should temporarily step aside for loop patrol
 * or imminent lottery draws.
 *
 * Why:
 * 1) During active patrol/participation the observation loop takes screenshots and sends
 *    touch gestures every ~1.1-1.5s. Keeping the pure-black overlay attached forces repeated
 *    BLACK -> TRANSPARENT -> BLACK background flips plus window layout updates at 0.001f brightness
 *    (visible strobing) and lock contention on capture vs gesture overrides.
 * 2) When any tracked gift bag is within [PRE_DRAW_BRIGHT_LEAD_MS] (2s) of drawing, lift the
 *    pure-black overlay so the screen stays bright waiting for the draw and its settlement
 *    ([GiftQueuePlanner.POST_DRAW_SETTLE_MS]), handing off seamlessly to loop patrol or returning
 *    to pure-black AFK once settlement completes.
 */
object AfkPatrolPausePolicy {
    const val PRE_DRAW_BRIGHT_LEAD_MS = 2_000L
    private const val WAKE_BOUNDARY_BUFFER_MS = 40L

    fun shouldPauseForActivePatrol(
        loopPatrolEnabled: Boolean,
        phase: PatrolPhase,
        activeRoomId: Long?,
    ): Boolean {
        if (!loopPatrolEnabled || activeRoomId == null) return false
        return phase in PAUSE_AFK_PHASES
    }

    /**
     * Within a user-started manual 「息屏」 standby session, keep screen BRIGHT while loop patrol has
     * work to do on screen: identifying/watching badge, participating, or having pending queued loop rooms.
     * Once queue is empty and participation/advance finished (or loop disabled), returns false so manual
     * 息屏 black can be engaged/resumed.
     */
    fun shouldKeepBrightForLoopWork(
        loopPatrolEnabled: Boolean,
        phase: PatrolPhase,
        activeRoomId: Long?,
        pendingCount: Int,
    ): Boolean {
        if (!loopPatrolEnabled) return false
        if (pendingCount > 0) return true
        if (activeRoomId == null) return false
        return phase in KEEP_BRIGHT_PHASES
    }

    /**
     * Within a user-started manual 「息屏」 standby session, brighten the screen starting
     * [preDrawLeadMs] (default 2 seconds) before any enabled, non-expired room's draw moment,
     * and keep it bright until [postDrawSettleMs] after 00:00 so the lottery draw and result
     * modal settle cleanly without flashing black.
     */
    fun shouldKeepBrightForImminentDraw(
        rooms: List<RoomWithEvent>,
        allPaused: Boolean,
        nowElapsed: Long,
        nowWall: Long,
        activeProtection: ActiveJumpProtection? = null,
        preDrawLeadMs: Long = PRE_DRAW_BRIGHT_LEAD_MS,
        postDrawSettleMs: Long = GiftQueuePlanner.POST_DRAW_SETTLE_MS,
    ): Boolean {
        if (allPaused) return false
        if (activeProtection != null &&
            nowElapsed < activeProtection.protectedUntilElapsedMs &&
            activeProtection.drawElapsedMs - nowElapsed <= preDrawLeadMs
        ) {
            return true
        }
        for (entry in rooms) {
            if (!entry.room.enabled || entry.room.linkExpired) continue
            val event = entry.event ?: continue
            if (!isTrackedDrawStatus(event.status)) continue
            val remainingMs = event.remainingMillisAt(nowElapsed, nowWall)
            if (remainingMs <= preDrawLeadMs && remainingMs + postDrawSettleMs > 0L) {
                return true
            }
        }
        return false
    }

    /**
     * Computes the exact delay in milliseconds until the next pre-draw brighten or post-draw
     * settle boundary so event-driven AFK wakes precisely 2s before draw (to brighten) and
     * right after draw settlement (to resume pure-black or hand off to patrol).
     */
    fun nextImminentDrawTransitionDelayMs(
        rooms: List<RoomWithEvent>,
        allPaused: Boolean,
        nowElapsed: Long,
        nowWall: Long,
        activeProtection: ActiveJumpProtection? = null,
        preDrawLeadMs: Long = PRE_DRAW_BRIGHT_LEAD_MS,
        postDrawSettleMs: Long = GiftQueuePlanner.POST_DRAW_SETTLE_MS,
    ): Long? {
        if (allPaused) return null
        var earliest: Long? = null

        fun consider(delayMs: Long) {
            if (delayMs <= 0L) return
            earliest = if (earliest == null) delayMs else minOf(earliest!!, delayMs)
        }

        if (activeProtection != null && nowElapsed < activeProtection.protectedUntilElapsedMs) {
            val untilPreDraw = (activeProtection.drawElapsedMs - preDrawLeadMs) - nowElapsed
            if (untilPreDraw > 0L) {
                consider(untilPreDraw + WAKE_BOUNDARY_BUFFER_MS)
            } else {
                consider((activeProtection.protectedUntilElapsedMs - nowElapsed) + WAKE_BOUNDARY_BUFFER_MS)
            }
        }

        for (entry in rooms) {
            if (!entry.room.enabled || entry.room.linkExpired) continue
            val event = entry.event ?: continue
            if (!isTrackedDrawStatus(event.status)) continue
            val remainingMs = event.remainingMillisAt(nowElapsed, nowWall)
            if (remainingMs > preDrawLeadMs) {
                consider((remainingMs - preDrawLeadMs) + WAKE_BOUNDARY_BUFFER_MS)
            } else if (remainingMs + postDrawSettleMs > 0L) {
                consider((remainingMs + postDrawSettleMs) + WAKE_BOUNDARY_BUFFER_MS)
            }
        }
        return earliest
    }

    private fun isTrackedDrawStatus(status: EventStatus): Boolean =
        status == EventStatus.SCHEDULED ||
            status == EventStatus.RELAY_PENDING ||
            status == EventStatus.TRIGGERED

    private val KEEP_BRIGHT_PHASES = setOf(
        PatrolPhase.WATCHING_BADGE,
        PatrolPhase.BADGE_DETECTED,
        PatrolPhase.CAPTURING_SHEET,
        PatrolPhase.WAITING_TASK_DONE,
    )

    private val PAUSE_AFK_PHASES = setOf(
        PatrolPhase.WATCHING_BADGE,
        PatrolPhase.BADGE_DETECTED,
        PatrolPhase.CAPTURING_SHEET,
        PatrolPhase.WAITING_TASK_DONE,
        PatrolPhase.ADVANCING_DELAY,
    )
}
