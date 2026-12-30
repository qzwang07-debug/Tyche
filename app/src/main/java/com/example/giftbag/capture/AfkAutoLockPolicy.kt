package com.example.giftbag.capture

import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.RoomWithEvent

/**
 * Pure policy for anti-burn-in AFK screen-off mode auto-lock.
 *
 * - If the user entered AFK with at least one active countdown (or an imminent
 *   just-triggered draw whose draw moment hasn't finished settling yet), auto-lock
 *   is armed.
 * - While any room is still scheduled, relay-pending, or triggered with draw+2s
 *   not yet reached, AFK stays dark and lets Douyin switch rooms silently underneath.
 * - Once ALL monitored gift bags have finished drawing AND the 2-second settlement
 *   buffer has elapsed, returns `shouldLockNow = true`.
 * - If the user entered AFK with zero active countdowns (pure manual hang), auto-lock
 *   stays disarmed so the screen never unexpectedly locks.
 */
data class AfkLockEvaluation(
    val armed: Boolean,
    val shouldLockNow: Boolean,
    val latestFinishElapsedMs: Long,
    val remainingUntilLockMs: Long,
)

object AfkAutoLockPolicy {
    const val POST_DRAW_LOCK_BUFFER_MS = 2_000L

    /**
     * Computes the latest draw-completion wall/elapsed deadline across all rooms that are
     * currently scheduled, relay-pending, or already triggered but not yet past draw+2s.
     * Returns 0L if no active/settling gift bag exists.
     */
    fun latestPendingDrawElapsed(
        rooms: List<RoomWithEvent>,
        nowElapsed: Long,
        nowWall: Long,
    ): Long {
        var latestDrawElapsed = 0L
        for (entry in rooms) {
            if (!entry.room.enabled || entry.room.linkExpired) continue
            val event = entry.event ?: continue
            val isTrackedStatus = event.status == EventStatus.SCHEDULED ||
                event.status == EventStatus.RELAY_PENDING ||
                event.status == EventStatus.TRIGGERED
            if (!isTrackedStatus) continue

            val remainingMs = event.remainingMillisAt(nowElapsed, nowWall)
            // Track any gift bag whose draw+2s hasn't completed yet
            if (remainingMs + POST_DRAW_LOCK_BUFFER_MS > 0L) {
                val drawElapsed = nowElapsed + remainingMs
                if (drawElapsed > latestDrawElapsed) {
                    latestDrawElapsed = drawElapsed
                }
            }
        }
        return latestDrawElapsed
    }

    fun evaluate(
        wasArmed: Boolean,
        previousLatestDrawElapsed: Long,
        rooms: List<RoomWithEvent>,
        nowElapsed: Long,
        nowWall: Long,
        hasActivePatrolWork: Boolean = false,
    ): AfkLockEvaluation {
        val currentLatestDraw = latestPendingDrawElapsed(rooms, nowElapsed, nowWall)
        val armed = wasArmed || currentLatestDraw > 0L || hasActivePatrolWork
        if (!armed) {
            return AfkLockEvaluation(
                armed = false,
                shouldLockNow = false,
                latestFinishElapsedMs = 0L,
                remainingUntilLockMs = 0L,
            )
        }

        // If a room's countdown is still active or settling, push deadline forward;
        // if rooms were cancelled/expired early, fall back to the earlier tracked finish (or now + 2s if all just cleared).
        val effectiveDrawElapsed = when {
            currentLatestDraw > 0L -> maxOf(currentLatestDraw, previousLatestDrawElapsed)
            previousLatestDrawElapsed > 0L -> previousLatestDrawElapsed
            else -> nowElapsed
        }
        val lockAtElapsed = effectiveDrawElapsed + POST_DRAW_LOCK_BUFFER_MS
        val remainingUntilLock = (lockAtElapsed - nowElapsed).coerceAtLeast(0L)
        return AfkLockEvaluation(
            armed = true,
            shouldLockNow = !hasActivePatrolWork && currentLatestDraw == 0L && nowElapsed >= lockAtElapsed,
            latestFinishElapsedMs = lockAtElapsed,
            remainingUntilLockMs = remainingUntilLock,
        )
    }
}
