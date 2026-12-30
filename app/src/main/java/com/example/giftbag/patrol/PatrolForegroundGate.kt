package com.example.giftbag.patrol

/**
 * Pure decision helper (zero Android imports) for verifying that the live room currently
 * visible on screen actually belongs to [activeRoomId] before observing or writing DB.
 *
 * Protects against cross-room misattribution after failed deep links (e.g. header is
 * another room, or an unmatchable short header like "EXX电脑..." after a cross-room jump),
 * while allowing legitimate in-place short-name rooms and transient header tree lags.
 */
object PatrolForegroundGate {
    const val UNCONFIRMED_HEADER_GRACE_MS = 8_000L
    const val NAV_RETRY_FIRST_DELAY_MS = 10_000L
    const val NAV_RETRY_INTERVAL_MS = 8_000L
    const val NAV_MAX_RETRIES = 2
    const val NAV_MISMATCH_GIVE_UP_MS = 26_000L
    const val IN_PLACE_LEAVE_RELEASE_MS = 10_000L

    enum class Action {
        /** Safe to observe screen, read badges, write countdowns and tap buttons. */
        PROCEED,

        /** Do NOT observe or write DB on this frame; just sleep briefly and re-check header. */
        WAIT_RECHECK,

        /** Re-open target room URL to recover from a failed/stalled deep-link jump. */
        RETRY_JUMP,

        /** Abort observing this unconfirmed room and release active without miss penalty. */
        RELEASE_WITHOUT_MISS,
    }

    /**
     * Returns true when current foreground evidence indicates we are NOT verifiably in
     * [activeRoomId] for the purpose of attributing badge/countdown observations.
     */
    fun isRoomMismatch(
        nowElapsed: Long,
        activeRoomId: Long,
        startedInPlace: Boolean,
        headerRead: Boolean,
        headerMatchedRoomId: Long?,
        pendingUnconfirmedJumpRoomId: Long?,
        confirmedHeaderInSession: Boolean,
        mismatchStartElapsedMs: Long,
    ): Boolean {
        if (headerMatchedRoomId == activeRoomId) return false

        // Header matched a DIFFERENT saved room -> definite wrong room on screen.
        if (headerMatchedRoomId != null) return true

        if (!headerRead) {
            // Header temporarily unreadable (animation / A11y tree refresh):
            // trust verified in-place or previously header-confirmed session. While a cross-room
            // jump has NOT yet been confirmed by header, wait & recheck rather than observing unknown room.
            if (startedInPlace || confirmedHeaderInSession) return false
            if (pendingUnconfirmedJumpRoomId == activeRoomId) return true
            val elapsed = nowElapsed - mismatchStartElapsedMs
            return elapsed >= UNCONFIRMED_HEADER_GRACE_MS
        }

        // Header text was read, but RoomNameMatcher could not uniquely map it (short prefix like
        // "超能官方..." or unsaved room): safe to proceed ONLY for a non-jumping in-place watch.
        if (startedInPlace && pendingUnconfirmedJumpRoomId != activeRoomId) return false
        return true
    }

    fun decide(
        mismatchDurationMs: Long,
        phase: PatrolPhase,
        mismatch: Boolean,
        startedInPlace: Boolean,
        navRetryCount: Int,
        sinceLastNavRetryMs: Long,
    ): Action {
        if (!mismatch || phase == PatrolPhase.WAITING_TASK_DONE) {
            return Action.PROCEED
        }
        // Never attribute a different room's open sheet to activeRoomId, nor abort a legitimate
        // sheet capture on a transient header hiccup: simply pause observation and re-check.
        if (phase == PatrolPhase.CAPTURING_SHEET) {
            return Action.WAIT_RECHECK
        }
        if (phase != PatrolPhase.WATCHING_BADGE && phase != PatrolPhase.BADGE_DETECTED) {
            return Action.WAIT_RECHECK
        }

        // User manually swiped away from an in-place room: never force-jump them back; release cleanly.
        if (startedInPlace) {
            return if (mismatchDurationMs >= IN_PLACE_LEAVE_RELEASE_MS) {
                Action.RELEASE_WITHOUT_MISS
            } else {
                Action.WAIT_RECHECK
            }
        }

        if (mismatchDurationMs >= NAV_MISMATCH_GIVE_UP_MS) {
            return Action.RELEASE_WITHOUT_MISS
        }

        val retryOffsetMs = if (navRetryCount == 0) {
            NAV_RETRY_FIRST_DELAY_MS
        } else {
            NAV_RETRY_FIRST_DELAY_MS + navRetryCount * NAV_RETRY_INTERVAL_MS
        }
        if (navRetryCount < NAV_MAX_RETRIES &&
            mismatchDurationMs >= retryOffsetMs &&
            sinceLastNavRetryMs >= NAV_RETRY_INTERVAL_MS
        ) {
            return Action.RETRY_JUMP
        }
        return Action.WAIT_RECHECK
    }
}
