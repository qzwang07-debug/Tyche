package com.example.giftbag.data

import java.util.Calendar
import java.util.TimeZone

/**
 * Pure deterministic evaluator for optional scheduled daily room-link invalidation
 * (e.g. 02:00 every day).
 *
 * Uses zero background alarms or overnight wake-ups: whenever evaluated on resume,
 * overlay open, or minute tick, it computes the most recent local-time cutoff <= nowWall
 * and marks only links captured strictly before that cutoff as expired — while NEVER
 * interrupting an active in-flight countdown.
 */
object DailyExpirePolicy {

    fun lastCutoffWallMillis(
        nowWall: Long,
        minutesOfDay: Int,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Long {
        val safe = DailyAutoExpireDefaults.normalizeMinutes(minutesOfDay)
        val hour = safe / 60
        val minute = safe % 60
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowWall
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis > nowWall) {
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        return cal.timeInMillis
    }

    fun findRoomIdsToExpire(
        rooms: List<RoomWithEvent>,
        enabled: Boolean,
        minutesOfDay: Int,
        nowWall: Long,
        nowElapsed: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): List<Long> {
        if (!enabled || rooms.isEmpty()) return emptyList()
        val cutoff = lastCutoffWallMillis(nowWall, minutesOfDay, timeZone)
        return buildList {
            for (entry in rooms) {
                val room = entry.room
                if (room.linkExpired) continue
                val linkTime = room.linkUpdatedAt.takeIf { it > 0L } ?: room.updatedAt
                if (linkTime <= 0L || linkTime >= cutoff) continue

                // Never expire a room that currently has a live active countdown in progress
                val event = entry.event
                val hasActiveCountdown = event != null &&
                    (event.status == EventStatus.SCHEDULED || event.status == EventStatus.RELAY_PENDING) &&
                    event.remainingMillisAt(nowElapsed, nowWall) > 0L
                if (hasActiveCountdown) continue

                add(room.id)
            }
        }
    }
}
