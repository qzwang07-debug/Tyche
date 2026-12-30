package com.example.giftbag.capture

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.example.giftbag.data.ClipboardGuard
import com.example.giftbag.data.ClipboardGuardDecision
import com.example.giftbag.data.EventSource
import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.GiftBagRepository
import com.example.giftbag.data.ShareLinkParser
import com.example.giftbag.patrol.LoopPatrolCoordinator
import com.example.giftbag.scheduler.GiftScheduler
import com.example.giftbag.ui.components.formatSecondsMMSS

/**
 * Translucent Activity that acquires brief window focus so Android 10–17 allows reading
 * ClipboardManager safely. Uses a settle delay + short polling + clip-change listener so
 * Douyin's async `UrlShorter` write completes before we read and queue.
 */
class ClipboardBridgeActivity : ComponentActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var clipboard: ClipboardManager? = null
    private var started = false
    private var finished = false
    private var fromAutoFetch = false
    private var minClipTimestamp = 0L
    private var attempts = 0
    private var lastRejectDecision: ClipboardGuardDecision = ClipboardGuardDecision.WAIT_FOR_VALID_URL
    private var lastConflictRoomName: String? = null

    private val clipChangedListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (!finished && started) {
            mainHandler.post { tryReadClipboard() }
        }
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (finished) return
            attempts += 1
            val done = tryReadClipboard()
            if (done) return
            if (attempts >= MAX_POLL_ATTEMPTS) {
                failAndFinish()
            } else {
                mainHandler.postDelayed(this, POLL_INTERVAL_MS)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fromAutoFetch = intent?.getBooleanExtra(EXTRA_FROM_AUTO_FETCH, false) == true
        minClipTimestamp = intent?.getLongExtra(EXTRA_MIN_CLIP_TIMESTAMP, 0L) ?: 0L
        clipboard = getSystemService(ClipboardManager::class.java)
        clipboard?.addPrimaryClipChangedListener(clipChangedListener)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !started && !finished) {
            started = true
            // Give HyperOS focus-gated clipboard service a short settle delay before reading
            mainHandler.postDelayed(pollRunnable, INITIAL_SETTLE_MS)
        }
    }

    private fun tryReadClipboard(): Boolean {
        if (finished) return true
        val pending = MonitorSessionBus.getPendingQuickCapture()
        if (pending == null) {
            Toast.makeText(this, "当前没有待入队的倒计时，请先点捕获", Toast.LENGTH_SHORT).show()
            cleanupAndFinish()
            return true
        }

        val clip = runCatching { clipboard?.primaryClip }.getOrNull()
        val rawText = clip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.coerceToText(this)
            ?.toString()
            .orEmpty()

        val extractedUrl = ShareLinkParser.extractUrl(rawText)
        val suggestedName = ShareLinkParser.extractSuggestedName(rawText)
        val clipTimestamp = runCatching { clip?.description?.timestamp ?: 0L }.getOrDefault(0L)
        val existingRoomForUrl = if (fromAutoFetch && extractedUrl != null) {
            GiftBagRepository.getInstance(this)
                .getRoomsSnapshot()
                .firstOrNull { it.room.url == extractedUrl }
                ?.room
        } else {
            null
        }

        val guard = ClipboardGuard.evaluate(
            fromAutoFetch = fromAutoFetch,
            minClipTimestamp = minClipTimestamp,
            clipTimestamp = clipTimestamp,
            extractedUrl = extractedUrl,
            suggestedName = suggestedName,
            detectedRoomName = pending.roomName,
            existingRoomForUrl = existingRoomForUrl,
        )
        if (guard.decision != ClipboardGuardDecision.ACCEPT) {
            lastRejectDecision = guard.decision
            if (!guard.conflictingRoomName.isNullOrBlank()) {
                lastConflictRoomName = guard.conflictingRoomName
            }
            return false
        }

        saveAndQueue(pending, extractedUrl!!, suggestedName)
        cleanupAndFinish()
        return true
    }

    private fun saveAndQueue(
        pending: PendingQuickCapture,
        extractedUrl: String,
        suggestedName: String?,
    ) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val elapsedSince = (nowElapsed - pending.observedElapsedMs).coerceAtLeast(0L)
        val remainingNowSec = ((pending.confirmedSeconds * 1000L - elapsedSince + 999L) / 1000L)
            .toInt()
            .coerceAtLeast(1)

        val repo = GiftBagRepository.getInstance(this)
        val finalName = suggestedName ?: pending.roomName
        val room = repo.saveRoom(
            id = null,
            name = finalName,
            url = extractedUrl,
            enabled = true,
            priority = 5,
            leadSecondsOverride = null,
            lastPrizeName = pending.prizeName,
        )
        repo.recordEvent(
            roomId = room.id,
            remainingSeconds = remainingNowSec,
            confidence = pending.confidence,
            source = EventSource.OCR,
            rawText = pending.rawText,
            roi = pending.roi,
            observedAt = nowWall,
            observedElapsedRealtime = nowElapsed,
            status = EventStatus.SCHEDULED,
            prizeName = pending.prizeName,
        )
        LoopPatrolCoordinator.notifyRoomManuallyCaptured(this, room.id)
        GiftScheduler.scheduleNext(this)

        MonitorSessionBus.update(
            MonitorSessionState.QuickSaved(
                roomName = room.name,
                remainingSeconds = remainingNowSec,
                savedAtElapsedMs = nowElapsed,
            ),
        )
        Toast.makeText(
            this,
            "已入队：${room.name} · ${formatSecondsMMSS(remainingNowSec)}",
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun failAndFinish() {
        val pending = MonitorSessionBus.getPendingQuickCapture()
        val msg = if (fromAutoFetch) {
            when (lastRejectDecision) {
                ClipboardGuardDecision.REJECT_STALE_TIMESTAMP -> {
                    val oldRoom = lastConflictRoomName?.let { "（仍是「$it」）" }.orEmpty()
                    "未获取到新链接$oldRoom，请手动点分享→分享链接后点悬浮条入队"
                }
                ClipboardGuardDecision.REJECT_ROOM_MISMATCH -> {
                    val conflict = lastConflictRoomName?.let { "「$it」" } ?: "其他直播间"
                    "剪贴板链接属于$conflict，已拦截防错绑，请手动复制当前直播间链接"
                }
                else -> "未读到剪贴板链接，请手动点分享→分享链接后点悬浮条入队"
            }
        } else {
            "剪贴板暂无抖音链接，请先点分享→分享链接"
        }
        if (fromAutoFetch && pending != null) {
            MonitorSessionBus.update(
                MonitorSessionState.WaitingManualLink(
                    roomName = pending.roomName,
                    confirmedSeconds = pending.confirmedSeconds,
                    observedElapsedMs = pending.observedElapsedMs,
                    observedWallMs = pending.observedWallMs,
                    confidence = pending.confidence,
                    roi = pending.roi,
                    rawText = pending.rawText,
                    statusMessage = msg,
                    autoFetchError = msg,
                    prizeName = pending.prizeName,
                ),
            )
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        cleanupAndFinish()
    }

    private fun cleanupAndFinish() {
        if (finished) return
        finished = true
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { clipboard?.removePrimaryClipChangedListener(clipChangedListener) }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onDestroy() {
        finished = true
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { clipboard?.removePrimaryClipChangedListener(clipChangedListener) }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_FROM_AUTO_FETCH = "from_auto_fetch"
        const val EXTRA_MIN_CLIP_TIMESTAMP = "min_clip_timestamp"

        private const val INITIAL_SETTLE_MS = 160L
        private const val POLL_INTERVAL_MS = 200L
        private const val MAX_POLL_ATTEMPTS = 15

        fun startIntent(
            context: Context,
            fromAutoFetch: Boolean,
            minClipTimestamp: Long = 0L,
        ): Intent = Intent(context, ClipboardBridgeActivity::class.java).apply {
            putExtra(EXTRA_FROM_AUTO_FETCH, fromAutoFetch)
            putExtra(EXTRA_MIN_CLIP_TIMESTAMP, minClipTimestamp)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
    }
}
