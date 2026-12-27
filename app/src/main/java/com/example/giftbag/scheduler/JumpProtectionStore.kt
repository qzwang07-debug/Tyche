package com.example.giftbag.scheduler

import android.content.Context
import android.os.SystemClock

/**
 * Lightweight persisted state tracking the currently protected live room that recently
 * force-jumped, so overlapping alarms do not interrupt an in-progress gift-bag draw
 * (including a brief post-draw buffer for Douyin's result settlement).
 */
object JumpProtectionStore {
    private const val PREFS = "gift_jump_protection"
    private const val KEY_ROOM_ID = "room_id"
    private const val KEY_DRAW_ELAPSED = "draw_elapsed"
    private const val KEY_DRAW_WALL = "draw_wall"
    private const val KEY_UNTIL_ELAPSED = "until_elapsed"
    private const val KEY_UNTIL_WALL = "until_wall"
    private const val KEY_RECORDED_ELAPSED = "recorded_elapsed"

    @Volatile
    private var cached: ActiveJumpProtection? = null

    fun recordActiveJump(
        context: Context,
        roomId: Long,
        drawElapsedMs: Long,
        drawWallMs: Long,
        nowElapsed: Long = SystemClock.elapsedRealtime(),
        nowWall: Long = System.currentTimeMillis(),
        settleBufferMs: Long = GiftQueuePlanner.POST_DRAW_SETTLE_MS,
    ): ActiveJumpProtection {
        val untilElapsed = maxOf(nowElapsed, drawElapsedMs) + settleBufferMs
        val untilWall = maxOf(nowWall, drawWallMs) + settleBufferMs
        val state = ActiveJumpProtection(
            roomId = roomId,
            drawElapsedMs = drawElapsedMs,
            protectedUntilElapsedMs = untilElapsed,
        )
        cached = state
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_ROOM_ID, roomId)
            .putLong(KEY_DRAW_ELAPSED, drawElapsedMs)
            .putLong(KEY_DRAW_WALL, drawWallMs)
            .putLong(KEY_UNTIL_ELAPSED, untilElapsed)
            .putLong(KEY_UNTIL_WALL, untilWall)
            .putLong(KEY_RECORDED_ELAPSED, nowElapsed)
            .apply()
        return state
    }

    fun getActiveProtection(
        context: Context,
        nowElapsed: Long = SystemClock.elapsedRealtime(),
        nowWall: Long = System.currentTimeMillis(),
    ): ActiveJumpProtection? {
        val mem = cached
        if (mem != null) {
            return if (nowElapsed < mem.protectedUntilElapsedMs) {
                mem
            } else {
                clear(context)
                null
            }
        }
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val roomId = prefs.getLong(KEY_ROOM_ID, -1L)
        if (roomId <= 0L) return null

        val recordedElapsed = prefs.getLong(KEY_RECORDED_ELAPSED, 0L)
        val savedUntilElapsed = prefs.getLong(KEY_UNTIL_ELAPSED, 0L)
        val savedDrawElapsed = prefs.getLong(KEY_DRAW_ELAPSED, 0L)
        val savedUntilWall = prefs.getLong(KEY_UNTIL_WALL, 0L)
        val savedDrawWall = prefs.getLong(KEY_DRAW_WALL, 0L)

        val sameBoot = recordedElapsed > 0L && savedUntilElapsed > 0L && nowElapsed >= recordedElapsed
        val resolvedUntilElapsed = if (sameBoot) {
            savedUntilElapsed
        } else if (savedUntilWall > nowWall) {
            nowElapsed + (savedUntilWall - nowWall)
        } else {
            0L
        }
        val resolvedDrawElapsed = if (sameBoot) {
            savedDrawElapsed
        } else if (savedDrawWall > 0L) {
            nowElapsed + (savedDrawWall - nowWall)
        } else {
            resolvedUntilElapsed - GiftQueuePlanner.POST_DRAW_SETTLE_MS
        }

        if (resolvedUntilElapsed <= nowElapsed) {
            clear(context)
            return null
        }

        val restored = ActiveJumpProtection(
            roomId = roomId,
            drawElapsedMs = resolvedDrawElapsed,
            protectedUntilElapsedMs = resolvedUntilElapsed,
        )
        cached = restored
        return restored
    }

    fun clearIfRoom(context: Context, roomId: Long) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val storedId = cached?.roomId ?: prefs.getLong(KEY_ROOM_ID, -1L)
        if (storedId == roomId) {
            clear(context)
        }
    }

    fun clear(context: Context) {
        cached = null
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
