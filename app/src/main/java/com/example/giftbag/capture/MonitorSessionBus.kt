package com.example.giftbag.capture

import android.graphics.Bitmap
import androidx.compose.runtime.Immutable
import com.example.giftbag.data.NormalizedRect
import com.example.giftbag.ocr.CountdownCandidate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@Immutable
data class PendingQuickCapture(
    val roomName: String,
    val confirmedSeconds: Int,
    val observedElapsedMs: Long,
    val observedWallMs: Long,
    val confidence: Float,
    val roi: NormalizedRect?,
    val rawText: String,
    val prizeName: String? = null,
)

@Immutable
sealed class MonitorSessionState {
    data object Idle : MonitorSessionState()

    data class Scanning(
        val roomId: Long,
        val roomName: String,
        val statusMessage: String,
        val previewBitmap: Bitmap? = null,
        val candidates: List<CountdownCandidate> = emptyList(),
        val activeRoi: NormalizedRect? = null,
        val historySeconds: List<Int> = emptyList(),
        val usingRoiMode: Boolean = false,
        val quickMode: Boolean = false,
    ) : MonitorSessionState()

    data class PendingConfirmation(
        val roomId: Long,
        val roomName: String,
        val previewBitmap: Bitmap? = null,
        val candidates: List<CountdownCandidate> = emptyList(),
        val selectedCandidate: CountdownCandidate? = null,
        val observedElapsedMs: Long = 0L,
        val observedWallMs: Long = 0L,
        val hasConflict: Boolean = false,
        val lowConfidenceWarning: Boolean = false,
        val historySeconds: List<Int> = emptyList(),
        val statusMessage: String = "",
    ) : MonitorSessionState()

    data class AutoFetchingLink(
        val roomId: Long,
        val roomName: String,
        val confirmedSeconds: Int,
        val observedElapsedMs: Long,
        val observedWallMs: Long,
        val confidence: Float,
        val roi: NormalizedRect?,
        val rawText: String,
        val statusMessage: String,
        val prizeName: String? = null,
    ) : MonitorSessionState()

    data class WaitingManualLink(
        val roomName: String,
        val confirmedSeconds: Int,
        val observedElapsedMs: Long,
        val observedWallMs: Long,
        val confidence: Float,
        val roi: NormalizedRect?,
        val rawText: String,
        val statusMessage: String,
        val autoFetchError: String? = null,
        val prizeName: String? = null,
    ) : MonitorSessionState()

    data class QuickSaved(
        val roomName: String,
        val remainingSeconds: Int,
        val savedAtElapsedMs: Long,
    ) : MonitorSessionState()

    data class Error(
        val roomId: Long,
        val roomName: String,
        val message: String,
        val previewBitmap: Bitmap? = null,
        val candidates: List<CountdownCandidate> = emptyList(),
    ) : MonitorSessionState()
}

object MonitorSessionBus {
    const val EXTRA_OPEN_MONITOR = "com.example.giftbag.OPEN_MONITOR"
    const val EXTRA_MONITOR_ROOM_ID = "com.example.giftbag.MONITOR_ROOM_ID"

    private val lock = Any()
    private val _state = MutableStateFlow<MonitorSessionState>(MonitorSessionState.Idle)
    val state: StateFlow<MonitorSessionState> = _state.asStateFlow()

    fun update(newState: MonitorSessionState) {
        synchronized(lock) {
            val oldBitmap = extractBitmap(_state.value)
            val newBitmap = extractBitmap(newState)
            _state.value = newState
            if (oldBitmap != null && oldBitmap !== newBitmap && !oldBitmap.isRecycled) {
                oldBitmap.recycle()
            }
        }
    }

    fun selectCandidate(candidate: CountdownCandidate) {
        synchronized(lock) {
            val current = _state.value
            if (current is MonitorSessionState.PendingConfirmation) {
                _state.value = current.copy(
                    selectedCandidate = candidate,
                    hasConflict = false,
                    lowConfidenceWarning = candidate.score < 0.65f,
                    statusMessage = "已选择倒计时 ${candidate.rawText}",
                )
            }
        }
    }

    fun getPendingQuickCapture(): PendingQuickCapture? = when (val current = _state.value) {
        is MonitorSessionState.WaitingManualLink -> PendingQuickCapture(
            roomName = current.roomName,
            confirmedSeconds = current.confirmedSeconds,
            observedElapsedMs = current.observedElapsedMs,
            observedWallMs = current.observedWallMs,
            confidence = current.confidence,
            roi = current.roi,
            rawText = current.rawText,
            prizeName = current.prizeName,
        )
        is MonitorSessionState.AutoFetchingLink -> PendingQuickCapture(
            roomName = current.roomName,
            confirmedSeconds = current.confirmedSeconds,
            observedElapsedMs = current.observedElapsedMs,
            observedWallMs = current.observedWallMs,
            confidence = current.confidence,
            roi = current.roi,
            rawText = current.rawText,
            prizeName = current.prizeName,
        )
        else -> null
    }

    fun clearSession() {
        update(MonitorSessionState.Idle)
    }

    private fun extractBitmap(state: MonitorSessionState): Bitmap? = when (state) {
        is MonitorSessionState.Scanning -> state.previewBitmap
        is MonitorSessionState.PendingConfirmation -> state.previewBitmap
        is MonitorSessionState.Error -> state.previewBitmap
        else -> null
    }
}
