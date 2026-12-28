package com.example.giftbag.capture

import com.example.giftbag.data.FloatingOrbConfig
import com.example.giftbag.data.FloatingShortcutAction
import kotlin.math.abs
import kotlin.math.hypot

enum class OrbTone {
    IDLE,
    GREEN,
    AMBER,
    RED,
    SCANNING,
    FETCHING,
    WAITING_LINK,
    QUICK_SAVED,
    ERROR,
}

data class OrbDialDisplay(
    val centerText: String,
    val sweepDegrees: Float,
    val tone: OrbTone,
    val hasActiveCountdown: Boolean,
)

enum class OrbSwipeDirection {
    UP,
    DOWN,
    INWARD,
    NONE,
}

object FloatingOrbLogic {
    fun computeDialDisplay(
        sessionState: MonitorSessionState,
        fastestRemainingMs: Long?,
        nowElapsed: Long,
        powerSavingMode: Boolean = false,
    ): OrbDialDisplay {
        return when (sessionState) {
            is MonitorSessionState.Scanning -> OrbDialDisplay(
                centerText = "识",
                sweepDegrees = 90f,
                tone = OrbTone.SCANNING,
                hasActiveCountdown = false,
            )
            is MonitorSessionState.AutoFetchingLink -> OrbDialDisplay(
                centerText = "链",
                sweepDegrees = 120f,
                tone = OrbTone.FETCHING,
                hasActiveCountdown = false,
            )
            is MonitorSessionState.WaitingManualLink -> {
                val elapsedSince = (nowElapsed - sessionState.observedElapsedMs).coerceAtLeast(0L)
                val remSec = ((sessionState.confirmedSeconds * 1000L - elapsedSince + 999L) / 1000L)
                    .toInt()
                    .coerceAtLeast(0)
                val arcSec = if (remSec > 0 && remSec % 60 == 0) 60 else remSec % 60
                val text = if (remSec >= 60) "${remSec / 60}" else "${remSec}s"
                OrbDialDisplay(
                    centerText = text,
                    sweepDegrees = if (powerSavingMode) 0f else (arcSec / 60f) * 360f,
                    tone = OrbTone.WAITING_LINK,
                    hasActiveCountdown = true,
                )
            }
            is MonitorSessionState.QuickSaved -> OrbDialDisplay(
                centerText = "✓",
                sweepDegrees = 360f,
                tone = OrbTone.QUICK_SAVED,
                hasActiveCountdown = false,
            )
            is MonitorSessionState.Error -> OrbDialDisplay(
                centerText = "!",
                sweepDegrees = 360f,
                tone = OrbTone.ERROR,
                hasActiveCountdown = false,
            )
            is MonitorSessionState.Idle,
            is MonitorSessionState.PendingConfirmation,
            -> {
                if (fastestRemainingMs != null && fastestRemainingMs > 0L) {
                    val totalSeconds = ((fastestRemainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
                    val sweep = if (powerSavingMode) {
                        0f
                    } else {
                        val modMs = fastestRemainingMs % 60_000L
                        val secondsFrac = if (modMs == 0L) 60f else (modMs / 1000f)
                        (secondsFrac / 60f).coerceIn(0f, 1f) * 360f
                    }
                    val centerText = if (totalSeconds >= 60) "${totalSeconds / 60}" else "${totalSeconds}s"
                    val tone = when {
                        totalSeconds <= 15 -> OrbTone.RED
                        totalSeconds <= 60 -> OrbTone.AMBER
                        else -> OrbTone.GREEN
                    }
                    OrbDialDisplay(
                        centerText = centerText,
                        sweepDegrees = sweep,
                        tone = tone,
                        hasActiveCountdown = true,
                    )
                } else {
                    OrbDialDisplay(
                        centerText = "",
                        sweepDegrees = 0f,
                        tone = OrbTone.IDLE,
                        hasActiveCountdown = false,
                    )
                }
            }
        }
    }

    fun detectSwipeDirection(
        dx: Float,
        dy: Float,
        dockedOnRight: Boolean,
        thresholdPx: Float,
    ): OrbSwipeDirection {
        if (hypot(dx.toDouble(), dy.toDouble()) < thresholdPx) {
            return OrbSwipeDirection.NONE
        }
        if (abs(dy) >= abs(dx) * 1.15f) {
            return if (dy < 0f) OrbSwipeDirection.UP else OrbSwipeDirection.DOWN
        }
        return if ((dockedOnRight && dx <= -thresholdPx) || (!dockedOnRight && dx >= thresholdPx)) {
            OrbSwipeDirection.INWARD
        } else {
            OrbSwipeDirection.NONE
        }
    }

    fun resolveShortcutAction(
        direction: OrbSwipeDirection,
        config: FloatingOrbConfig,
    ): FloatingShortcutAction {
        if (!config.gesturesEnabled) return FloatingShortcutAction.NONE
        return when (direction) {
            OrbSwipeDirection.UP -> config.swipeUpAction
            OrbSwipeDirection.DOWN -> config.swipeDownAction
            OrbSwipeDirection.INWARD -> config.swipeInwardAction
            OrbSwipeDirection.NONE -> FloatingShortcutAction.NONE
        }
    }
}
