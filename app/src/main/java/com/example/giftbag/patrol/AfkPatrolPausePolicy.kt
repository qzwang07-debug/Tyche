package com.example.giftbag.patrol

/**
 * Decides when OLED AFK pure-black overlay should temporarily step aside for loop patrol.
 *
 * Why: during active patrol/participation the observation loop takes screenshots and sends
 * touch gestures every ~1.1-1.5s. Keeping the pure-black overlay attached forces repeated
 * BLACK -> TRANSPARENT -> BLACK background flips plus window layout updates at 0.001f brightness
 * (visible strobing) and lock contention on capture vs gesture overrides.
 *
 * Policy: suspend AFK for the entire active participation phase (including ADVANCING_DELAY so
 * back-to-back rooms don't flash pure-black in between), and let AFK auto re-engage once the
 * loop returns to idle standby / paused (no active room being observed).
 */
object AfkPatrolPausePolicy {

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
