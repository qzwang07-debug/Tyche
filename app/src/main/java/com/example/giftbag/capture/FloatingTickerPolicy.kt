package com.example.giftbag.capture

/**
 * Pure, deterministic scheduler for [FloatingTriggerService]'s in-process ticker cadence.
 *
 * Eliminates unnecessary 5 Hz (200 ms) CPU wakeups:
 *  - OLED AFK mode (both Normal and Power-Saving): switches to pure event-driven wakeups
 *    aligned to the exact next due alarm/jump or post-draw auto-lock timestamp (~2 wakeups per
 *    gift bag instead of 18,000 wakeups/hour!).
 *  - Power-Saving Mode while tucked at screen edge: event-driven wakeups aligned to the next
 *    displayed minute flip or exact due alarm trigger (<= 1 wakeup/min while still firing
 *    millisecond-accurate backup triggers).
 *  - Power-Saving Mode while visible & untucked: drops from 5 Hz (200 ms) to 1 Hz (1000 ms),
 *    with seconds sweep ring disabled.
 *  - Normal Mode while tucked at screen edge: drops from 5 Hz (200 ms) to 1 Hz (1000 ms).
 *  - Idle (no active countdowns and no transient session): returns -1L (complete sleep, 0 Hz).
 */
object FloatingTickerPolicy {
    const val NORMAL_ACTIVE_MS = 200L
    const val NORMAL_TUCKED_ACTIVE_MS = 1000L
    const val POWER_SAVING_TRANSIENT_MS = 500L
    const val POWER_SAVING_VISIBLE_ACTIVE_MS = 1000L
    const val OVERLAY_IDLE_MS = 1000L
    const val PATROL_ACTIVE_TICK_MS = 1000L
    const val MIN_EVENT_WAKE_MS = 250L
    const val TUCKED_FINAL_MINUTE_STEP_MS = 1000L

    /**
     * Computes the exact delay in milliseconds until the next ticker run,
     * or `-1L` when the ticker should sleep completely until an external event
     * (room update, settings change, capture start, tap-to-peek, etc.) wakes it.
     */
    fun computeNextDelayMs(
        powerSavingMode: Boolean,
        afkOverlayActive: Boolean,
        afkPeekVisible: Boolean,
        afkAutoLockPending: Boolean,
        afkRemainingUntilLockMs: Long?,
        isEdgeTucked: Boolean,
        hasActiveCountdown: Boolean,
        fastestRemainingMs: Long?,
        nextDueTriggerDelayMs: Long?,
        hasTransientSession: Boolean,
        isRoomListOrSubOrbOpen: Boolean,
        hasActivePatrol: Boolean = false,
        nextPatrolWakeDelayMs: Long? = null,
        nextPreDrawWakeDelayMs: Long? = null,
    ): Long {
        val earliestEventWake = minPositive(
            nextDueTriggerDelayMs?.coerceAtLeast(MIN_EVENT_WAKE_MS),
            nextPatrolWakeDelayMs?.coerceAtLeast(MIN_EVENT_WAKE_MS),
            nextPreDrawWakeDelayMs?.coerceAtLeast(MIN_EVENT_WAKE_MS),
        )

        // 1. Active OCR scanning / auto-fetching / manual link wait / quick-saved toast
        if (hasTransientSession) {
            return if (powerSavingMode) POWER_SAVING_TRANSIENT_MS else NORMAL_ACTIVE_MS
        }

        // 2. Pure-black OLED AFK mode: event-driven in BOTH Normal and Power-Saving modes!
        if (afkOverlayActive) {
            if (afkAutoLockPending) return -1L
            if (hasActivePatrol) {
                return clampWithDue(PATROL_ACTIVE_TICK_MS, earliestEventWake)
            }
            if (afkPeekVisible) {
                return clampWithDue(OVERLAY_IDLE_MS, earliestEventWake)
            }
            val candidate = minPositive(
                earliestEventWake,
                afkRemainingUntilLockMs?.coerceAtLeast(MIN_EVENT_WAKE_MS),
                if (afkRemainingUntilLockMs == null && fastestRemainingMs != null && fastestRemainingMs > 0L) {
                    (fastestRemainingMs + AfkAutoLockPolicy.POST_DRAW_LOCK_BUFFER_MS).coerceAtLeast(MIN_EVENT_WAKE_MS)
                } else {
                    null
                },
            )
            return candidate ?: -1L
        }

        // 3. Open interactive floating menu or live room list overlay
        if (isRoomListOrSubOrbOpen) {
            return clampWithDue(OVERLAY_IDLE_MS, earliestEventWake)
        }

        // 4. Active loop patrol (even when no Tier 1 countdowns remain): tick 1Hz for capsule & transitions
        if (hasActivePatrol && !hasActiveCountdown) {
            return clampWithDue(PATROL_ACTIVE_TICK_MS, earliestEventWake)
        }

        // 5. Completely idle (no counting-down gift bags and no active patrol): sleep until next patrol settle or 0 Hz!
        if (!hasActiveCountdown) {
            return earliestEventWake ?: -1L
        }

        // 6. Power-Saving Mode active countdowns
        if (powerSavingMode) {
            if (hasActivePatrol) {
                return clampWithDue(PATROL_ACTIVE_TICK_MS, earliestEventWake)
            }
            if (isEdgeTucked) {
                // Event-driven: wake ONLY when displayed minute text flips or when backup trigger is due!
                val displayStepMs = computeNextDisplayFlipDelayMs(fastestRemainingMs)
                return clampWithDue(displayStepMs, earliestEventWake)
            }
            return clampWithDue(POWER_SAVING_VISIBLE_ACTIVE_MS, earliestEventWake)
        }

        // 7. Normal Mode active countdowns
        val baseDelay = if (isEdgeTucked) NORMAL_TUCKED_ACTIVE_MS else NORMAL_ACTIVE_MS
        return clampWithDue(baseDelay, earliestEventWake)
    }

    /**
     * Exact delay until [FloatingOrbLogic.computeDialDisplay] will change its center text
     * (e.g., "3" -> "2" at 179,000 ms, or "1" -> "59s" at 59,000 ms).
     */
    internal fun computeNextDisplayFlipDelayMs(fastestRemainingMs: Long?): Long {
        val rem = fastestRemainingMs ?: return -1L
        if (rem <= 0L) return MIN_EVENT_WAKE_MS
        val totalSeconds = ((rem + 999L) / 1000L).toInt().coerceAtLeast(1)
        if (totalSeconds < 60) {
            // Under 1 minute ("59s".."1s"): align to next whole second flip
            val nextBoundaryMs = (totalSeconds - 1) * 1000L
            return (rem - nextBoundaryMs + 25L).coerceIn(MIN_EVENT_WAKE_MS, TUCKED_FINAL_MINUTE_STEP_MS)
        }
        val currentMinute = totalSeconds / 60
        // Display flips from currentMinute to (currentMinute - 1) or "59s" once totalSeconds drops to currentMinute * 60 - 1
        val flipThresholdMs = (currentMinute * 60L - 1L) * 1000L
        return (rem - flipThresholdMs + 30L).coerceAtLeast(MIN_EVENT_WAKE_MS)
    }

    private fun clampWithDue(baseDelayMs: Long, nextDueTriggerDelayMs: Long?): Long {
        if (baseDelayMs <= 0L) {
            return nextDueTriggerDelayMs?.coerceAtLeast(MIN_EVENT_WAKE_MS) ?: -1L
        }
        if (nextDueTriggerDelayMs == null) return baseDelayMs
        val safeDue = nextDueTriggerDelayMs.coerceAtLeast(MIN_EVENT_WAKE_MS)
        return minOf(baseDelayMs, safeDue)
    }

    private fun minPositive(vararg values: Long?): Long? {
        var best: Long? = null
        for (v in values) {
            if (v != null && v > 0L) {
                best = if (best == null) v else minOf(best, v)
            }
        }
        return best
    }
}
