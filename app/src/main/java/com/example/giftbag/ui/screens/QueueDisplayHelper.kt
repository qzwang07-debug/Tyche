package com.example.giftbag.ui.screens

import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.RoomWithEvent

enum class QueueRowState {
    ACTIVE_SCHEDULED,
    PAUSED,
    ENDED,
    LINK_EXPIRED,
    DISABLED,
    IDLE,
}

data class QueueDisplayItem(
    val entry: RoomWithEvent,
    val rowState: QueueRowState,
    val remainingMillis: Long,
    val progress: Float,
    val effectiveLeadSeconds: Int,
)

object QueueDisplayHelper {
    fun buildSortedItems(
        rooms: List<RoomWithEvent>,
        defaultLeadSeconds: Int,
        allPaused: Boolean,
        nowElapsed: Long,
        nowWall: Long,
    ): List<QueueDisplayItem> {
        val items = rooms.map { entry ->
            val room = entry.room
            val event = entry.event
            val lead = room.effectiveLeadSeconds(defaultLeadSeconds)
            if (!room.enabled) {
                return@map QueueDisplayItem(entry, QueueRowState.DISABLED, 0L, 0f, lead)
            }
            if (room.linkExpired) {
                return@map QueueDisplayItem(entry, QueueRowState.LINK_EXPIRED, 0L, 0f, lead)
            }
            if (event == null) {
                return@map QueueDisplayItem(entry, QueueRowState.IDLE, 0L, 0f, lead)
            }
            when (event.status) {
                EventStatus.SCHEDULED,
                EventStatus.RELAY_PENDING,
                -> {
                    val remaining = event.remainingMillisAt(nowElapsed, nowWall).coerceAtLeast(0L)
                    if (remaining <= 0L) {
                        QueueDisplayItem(entry, QueueRowState.ENDED, 0L, 0f, lead)
                    } else if (allPaused) {
                        val total = (event.remainingSeconds.coerceAtLeast(1) * 1000L).toFloat()
                        QueueDisplayItem(entry, QueueRowState.PAUSED, remaining, (remaining / total).coerceIn(0f, 1f), lead)
                    } else {
                        val total = (event.remainingSeconds.coerceAtLeast(1) * 1000L).toFloat()
                        QueueDisplayItem(entry, QueueRowState.ACTIVE_SCHEDULED, remaining, (remaining / total).coerceIn(0f, 1f), lead)
                    }
                }
                EventStatus.TRIGGERED,
                EventStatus.CONFIRMED,
                EventStatus.EXPIRED,
                -> QueueDisplayItem(entry, QueueRowState.ENDED, 0L, 0f, lead)
                EventStatus.CANCELLED,
                EventStatus.NEEDS_CONFIRMATION,
                -> QueueDisplayItem(entry, QueueRowState.IDLE, 0L, 0f, lead)
            }
        }

        return items.sortedWith(
            compareBy<QueueDisplayItem> { stateRank(it.rowState) }
                .thenBy { if (it.rowState == QueueRowState.ACTIVE_SCHEDULED || it.rowState == QueueRowState.PAUSED) it.remainingMillis else Long.MAX_VALUE }
                .thenBy { it.entry.room.priority }
                .thenBy { it.entry.room.id },
        )
    }

    private fun stateRank(state: QueueRowState): Int = when (state) {
        QueueRowState.ACTIVE_SCHEDULED -> 0
        QueueRowState.PAUSED -> 1
        QueueRowState.IDLE -> 2
        QueueRowState.ENDED -> 3
        QueueRowState.LINK_EXPIRED -> 4
        QueueRowState.DISABLED -> 5
    }
}
