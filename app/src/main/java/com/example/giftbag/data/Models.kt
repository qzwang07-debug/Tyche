package com.example.giftbag.data

import android.graphics.RectF
import androidx.compose.runtime.Immutable
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

enum class EventStatus {
    SCHEDULED,
    RELAY_PENDING,
    TRIGGERED,
    CONFIRMED,
    EXPIRED,
    CANCELLED,
    NEEDS_CONFIRMATION,
}

enum class EventSource {
    OCR,
    MANUAL,
}

enum class AppThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

@Immutable
data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    fun isValid(): Boolean =
        left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() &&
            right > left && bottom > top && width >= 0.01f && height >= 0.005f

    fun clamped(): NormalizedRect {
        val l = left.coerceIn(0f, 1f)
        val t = top.coerceIn(0f, 1f)
        val r = right.coerceIn(0f, 1f)
        val b = bottom.coerceIn(0f, 1f)
        return NormalizedRect(
            left = min(l, r),
            top = min(t, b),
            right = max(l, r),
            bottom = max(t, b),
        )
    }

    fun expanded(horizontalRatio: Float, verticalRatio: Float): NormalizedRect {
        val dx = width * horizontalRatio
        val dy = height * verticalRatio
        return NormalizedRect(left - dx, top - dy, right + dx, bottom + dy).clamped()
    }

    fun overlaps(other: NormalizedRect): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top

    fun distanceTo(other: NormalizedRect): Float =
        hypot((centerX - other.centerX).toDouble(), (centerY - other.centerY).toDouble()).toFloat()

    fun edgeDistanceTo(other: NormalizedRect): Float {
        val dx = max(0f, max(left - other.right, other.left - right))
        val dy = max(0f, max(top - other.bottom, other.top - bottom))
        return hypot(dx.toDouble(), dy.toDouble()).toFloat()
    }

    fun contains(x: Float, y: Float, padding: Float = 0f): Boolean =
        x >= left - padding && x <= right + padding && y >= top - padding && y <= bottom + padding

    fun toRectF(): RectF = RectF(left, top, right, bottom)

    companion object {
        fun fromRectF(rect: RectF): NormalizedRect =
            NormalizedRect(rect.left, rect.top, rect.right, rect.bottom).clamped()
    }
}

object OcrRoiDefaults {
    val SUPER_GIFT_DEFAULT_ROI = NormalizedRect(0.46f, 0.56f, 0.96f, 0.65f)
}

object LeadTimePolicy {
    const val MIN_SECONDS = 5
    const val MAX_SECONDS = 60
    const val STEP_SECONDS = 5
    const val DEFAULT_SECONDS = 5

    fun normalize(seconds: Int): Int {
        val clamped = seconds.coerceIn(MIN_SECONDS, MAX_SECONDS)
        val snapped = ((clamped + STEP_SECONDS / 2) / STEP_SECONDS) * STEP_SECONDS
        return snapped.coerceIn(MIN_SECONDS, MAX_SECONDS)
    }
}

@Immutable
data class Room(
    val id: Long,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    val priority: Int = 5,
    val leadSecondsOverride: Int? = null,
    val savedRoi: NormalizedRect? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val linkUpdatedAt: Long = updatedAt,
    val linkExpired: Boolean = false,
    val hostSecUserId: String? = null,
    val lastPrizeName: String? = null,
    val loopPatrolEnabled: Boolean = false,
) {
    fun effectiveLeadSeconds(defaultLeadSeconds: Int): Int =
        LeadTimePolicy.normalize(leadSecondsOverride ?: defaultLeadSeconds)
}

@Immutable
data class GiftEvent(
    val id: Long,
    val roomId: Long,
    val observedAt: Long,
    val observedElapsedRealtime: Long,
    val remainingSeconds: Int,
    val triggerAt: Long,
    val triggerElapsedRealtime: Long,
    val confidence: Float,
    val status: EventStatus = EventStatus.SCHEDULED,
    val roi: NormalizedRect? = null,
    val rawText: String = "",
    val source: EventSource = EventSource.OCR,
) {
    fun remainingMillisAt(nowElapsed: Long, nowWall: Long): Long {
        return if (triggerElapsedRealtime > 0L && nowElapsed >= observedElapsedRealtime) {
            triggerElapsedRealtime - nowElapsed
        } else {
            triggerAt - nowWall
        }
    }
}

@Immutable
data class RoomWithEvent(
    val room: Room,
    val event: GiftEvent?,
)

enum class FloatingShortcutAction(val label: String) {
    NONE("无"),
    CAPTURE("捕获福袋"),
    JUMP_FASTEST("跳转最快直播间"),
    SHOW_ROOM_LIST("展开直播间列表"),
    EDIT_OCR_ROI("修改 OCR 区域"),
}

enum class FloatingOrbAutoHideOption(
    val delayMs: Long?,
    val label: String,
) {
    SEC_1(1_000L, "1 秒"),
    SEC_3(3_000L, "3 秒"),
    SEC_5(5_000L, "5 秒"),
    SEC_10(10_000L, "10 秒"),
    NEVER(null, "不隐藏"),
}

@Immutable
data class FloatingOrbConfig(
    val gesturesEnabled: Boolean = true,
    val swipeDownAction: FloatingShortcutAction = FloatingShortcutAction.CAPTURE,
    val swipeUpAction: FloatingShortcutAction = FloatingShortcutAction.JUMP_FASTEST,
    val swipeInwardAction: FloatingShortcutAction = FloatingShortcutAction.NONE,
    val autoHideOption: FloatingOrbAutoHideOption = FloatingOrbAutoHideOption.SEC_5,
)

object DailyAutoExpireDefaults {
    const val DEFAULT_MINUTES_OF_DAY = 2 * 60 // 02:00
    const val MAX_MINUTES_OF_DAY = 24 * 60 - 1

    fun normalizeMinutes(minutesOfDay: Int): Int =
        minutesOfDay.coerceIn(0, MAX_MINUTES_OF_DAY)

    fun format(minutesOfDay: Int): String {
        val safe = normalizeMinutes(minutesOfDay)
        return "%02d:%02d".format(safe / 60, safe % 60)
    }
}

@Immutable
data class AppSettings(
    val defaultLeadSeconds: Int = LeadTimePolicy.DEFAULT_SECONDS,
    val notificationEnabled: Boolean = true,
    val forceJumpEnabled: Boolean = false,
    val loopPatrolEnabled: Boolean = false,
    val allPaused: Boolean = false,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val powerSavingModeEnabled: Boolean = false,
    val floatingTriggerEnabled: Boolean = false,
    val autoFetchLinkEnabled: Boolean = false,
    val expiredJumpToProfileEnabled: Boolean = false,
    val dailyAutoExpireEnabled: Boolean = false,
    val dailyAutoExpireMinutesOfDay: Int = DailyAutoExpireDefaults.DEFAULT_MINUTES_OF_DAY,
    val hasSeenOnboardingGuide: Boolean = false,
    val customOcrRoi: NormalizedRect? = null,
    val floatingOrbConfig: FloatingOrbConfig = FloatingOrbConfig(),
)
