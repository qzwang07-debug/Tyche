package com.example.giftbag.patrol

import androidx.compose.runtime.Immutable
import com.example.giftbag.data.Room

enum class PatrolPhase {
    IDLE,
    WATCHING_BADGE,
    BADGE_DETECTED,
    CAPTURING_SHEET,
    WAITING_TASK_DONE,
    ADVANCING_DELAY,
    PAUSED,
}

@Immutable
data class PatrolUiState(
    val enabled: Boolean = false,
    val phase: PatrolPhase = PatrolPhase.IDLE,
    val activeRoomId: Long? = null,
    val activeRoomName: String? = null,
    val activeRoomUrl: String? = null,
    val activeRound: Int = 1,
    val waitRemainingMs: Long = 0L,
    val pendingCount: Int = 0,
    val hibernatedCount: Int = 0,
    val statusText: String = "",
    val waitingForTier1Gap: Boolean = false,
    val startedInPlace: Boolean = false,
    val needsAfkTransparentWatch: Boolean = false,
    val hasActivePatrolWork: Boolean = false,
) {
    val isCapsuleVisible: Boolean
        get() = enabled && (
            activeRoomId != null ||
                phase == PatrolPhase.PAUSED ||
                (waitingForTier1Gap && pendingCount > 0)
            )

    val isBannerVisibleInApp: Boolean
        get() = enabled && (
            isCapsuleVisible || hibernatedCount > 0 || pendingCount > 0
            )
}

sealed class PatrolCommand {
    data class JumpToRoom(val room: Room, val round: Int) : PatrolCommand()
    data class StartInPlaceWatch(val room: Room, val round: Int) : PatrolCommand()
    data class NotifyNewGiftBag(val roomId: Long, val roomName: String) : PatrolCommand()
    data class MarkRoomExpired(val roomId: Long, val roomName: String, val url: String) : PatrolCommand()
    data class NotifyRoomHibernated(val roomId: Long, val roomName: String) : PatrolCommand()
    data class YieldToTier1(val preemptedRoomId: Long) : PatrolCommand()
}
