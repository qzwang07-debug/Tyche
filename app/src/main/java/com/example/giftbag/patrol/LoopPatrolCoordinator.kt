package com.example.giftbag.patrol

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import com.example.giftbag.automation.AccessibilityShotResult
import com.example.giftbag.automation.GiftAccessibilityService
import com.example.giftbag.capture.AccessibilityQuickCaptureRunner
import com.example.giftbag.capture.FloatingTriggerService
import com.example.giftbag.capture.MonitorSessionBus
import com.example.giftbag.capture.MonitorSessionState
import com.example.giftbag.data.EventSource
import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.GiftBagRepository
import com.example.giftbag.data.NormalizedRect
import com.example.giftbag.data.RoomNameMatcher
import com.example.giftbag.launcher.DouyinLauncher
import com.example.giftbag.launcher.LaunchResult
import com.example.giftbag.ocr.CandidateScorer
import com.example.giftbag.ocr.CountdownCandidate
import com.example.giftbag.ocr.CountdownStabilizer
import com.example.giftbag.ocr.DouyinVisualLocator
import com.example.giftbag.ocr.FramePreprocessor
import com.example.giftbag.ocr.MlKitChineseOcrEngine
import com.example.giftbag.ocr.OcrEngine
import com.example.giftbag.ocr.OcrTextBox
import com.example.giftbag.ocr.StabilizationResult
import com.example.giftbag.scheduler.GiftScheduler
import com.example.giftbag.scheduler.JumpProtectionStore
import com.example.giftbag.ui.components.formatSecondsMMSS
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Runtime orchestrator for 「循环巡检队列 + 两级防冲突排班」.
 *
 * Bridges the pure [LoopPatrolEngine] with Douyin room navigation, read-only Accessibility
 * tree inspection, low-frequency ML Kit OCR capture (reusing existing room URL in-place),
 * and OLED AFK black-screen cooperation.
 *
 * Loop-patrol auto-participation: opens a detected outer gift-bag icon and taps
 * 「一键发表评论」; never clicks other purchase, follow, or share controls.
 */
object LoopPatrolCoordinator {
    private const val TAG = "TychePatrol"
    private const val WATCH_POLL_INTERVAL_MS = 1_500L
    private const val CAPTURE_POLL_INTERVAL_MS = 1_100L
    private const val FALSE_SHEET_BAIL_GRACE_MS = 8_000L
    private const val MAX_FALSE_SHEET_ABORTS_PER_SESSION = 2
    private const val A11Y_FAST_POLL_MS = 350L
    private const val AFK_TRANSPARENT_SETTLE_MS = 260L
    private const val OUTER_ICON_TAP_RETRY_MS = 4_000L
    private const val ONE_KEY_COMMENT_NODE_RETRY_MS = 2_500L
    private const val ONE_KEY_COMMENT_OCR_RETRY_MS = 4_000L
    private const val HEADER_CHECK_INTERVAL_MS = 500L

    private val lock = Any()
    private val engine = LoopPatrolEngine()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val observerRunning = AtomicBoolean(false)

    private val _state = MutableStateFlow(PatrolUiState())
    val state: StateFlow<PatrolUiState> = _state.asStateFlow()

    @Volatile
    private var lastEnteredRoomId: Long? = null

    @Volatile
    private var pendingUnconfirmedJumpRoomId: Long? = null

    @Volatile
    private var capsuleExcludedRect: NormalizedRect? = null

    @Volatile
    private var activeTrackingRoi: NormalizedRect? = null

    @Volatile
    private var lastSuperSheetOcrConfirmedElapsedMs: Long = 0L

    @Volatile
    private var useUnifiedCountdownRoi: Boolean = false

    @Volatile
    private var lockedCountdownBounds: NormalizedRect? = null

    @Volatile
    private var activePatrolSessionToken: Long = 0L

    @Volatile
    private var lastOuterIconTapElapsedMs: Long = 0L

    @Volatile
    private var lastOuterIconTapPoint: Pair<Float, Float>? = null

    @Volatile
    private var lastOuterBadgeOcrSeenElapsedMs: Long = 0L
    private var lastDrawResultDialogTapElapsedMs: Long = 0L
    private var lastIdleHeaderSyncElapsedMs: Long = 0L
    private var fastSheetSampleSeconds: Int? = null
    private var fastSheetSampleElapsedMs: Long = 0L
    private var lastSheetDiagLogElapsedMs: Long = 0L

    @Volatile
    private var lastOneKeyCommentNodeTapElapsedMs: Long = 0L

    @Volatile
    private var lastOneKeyCommentOcrTapElapsedMs: Long = 0L

    fun setCapsuleExcludedRect(rect: NormalizedRect?) {
        capsuleExcludedRect = rect?.takeIf { it.isValid() }?.clamped()
    }

    fun notifyForegroundRoom(roomId: Long) {
        if (roomId > 0L) {
            lastEnteredRoomId = roomId
            if (pendingUnconfirmedJumpRoomId == roomId) {
                pendingUnconfirmedJumpRoomId = null
            }
        }
    }

    fun notifyForegroundRoomByUrl(context: Context, url: String) {
        val clean = url.trim()
        if (clean.isBlank()) return
        val matched = runCatching {
            GiftBagRepository.getInstance(context).getRoomsSnapshot()
                .firstOrNull { it.room.url == clean }
                ?.room
                ?.id
        }.getOrNull()
        if (matched != null) {
            lastEnteredRoomId = matched
            if (pendingUnconfirmedJumpRoomId == matched) {
                pendingUnconfirmedJumpRoomId = null
            }
        }
    }

    fun notifyTier1JumpExecuted(context: Context, roomId: Long) {
        lastEnteredRoomId = roomId
        val appContext = context.applicationContext
        val nowElapsed = SystemClock.elapsedRealtime()
        val commands: List<PatrolCommand>
        val snapshot: PatrolUiState
        synchronized(lock) {
            commands = engine.onTier1JumpExecuted(roomId, nowElapsed)
            resetCaptureTrackingLocked()
            snapshot = engine.snapshot(nowElapsed, GiftBagRepository.getInstance(appContext).getSettings())
        }
        _state.value = snapshot
        executeCommands(appContext, commands)
    }

    fun notifyRoomManuallyCaptured(context: Context, roomId: Long) {
        val appContext = context.applicationContext
        val nowElapsed = SystemClock.elapsedRealtime()
        val snapshot: PatrolUiState
        synchronized(lock) {
            engine.onRoomManuallyCaptured(roomId)
            snapshot = engine.snapshot(nowElapsed, GiftBagRepository.getInstance(appContext).getSettings())
        }
        _state.value = snapshot
    }

    fun skipToNext(context: Context) {
        val appContext = context.applicationContext
        synchronized(lock) {
            if (engine.onManualNext()) {
                resetCaptureTrackingLocked()
            }
        }
        onTick(appContext)
    }

    fun togglePause(context: Context) {
        val appContext = context.applicationContext
        val nowElapsed = SystemClock.elapsedRealtime()
        val snapshot: PatrolUiState
        synchronized(lock) {
            engine.onTogglePause(nowElapsed)
            snapshot = engine.snapshot(nowElapsed, GiftBagRepository.getInstance(appContext).getSettings())
        }
        _state.value = snapshot
        if (snapshot.phase in OBSERVING_PHASES) {
            ensureObservationLoop(appContext)
        }
        FloatingTriggerService.notifyPatrolStateChanged(appContext)
    }

    fun resetHibernationAndRetry(context: Context) {
        val appContext = context.applicationContext
        val repo = GiftBagRepository.getInstance(appContext)
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        synchronized(lock) {
            engine.resetHibernation(
                requeueHibernated = true,
                rooms = repo.getRoomsSnapshot(),
                nowElapsed = nowElapsed,
                nowWall = nowWall,
            )
        }
        onTick(appContext)
        FloatingTriggerService.notifyPatrolStateChanged(appContext)
    }

    fun onTick(context: Context): PatrolUiState {
        val appContext = context.applicationContext
        val repo = GiftBagRepository.getInstance(appContext)
        val settings = repo.getSettings()
        val rooms = repo.getRoomsSnapshot()
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val activeProtection = JumpProtectionStore.getActiveProtection(appContext, nowElapsed, nowWall)
        val isScreenUnlocked = isScreenUnlocked(appContext)

        val commands: List<PatrolCommand>
        val snapshot: PatrolUiState
        // Keep foreground room id fresh while idle so in-place bootstrap knows which room user is in.
        if (synchronized(lock) { engine.activeRoomId() } == null) {
            val nowForHeader = SystemClock.elapsedRealtime()
            if (nowForHeader - lastIdleHeaderSyncElapsedMs >= 1_500L) {
                lastIdleHeaderSyncElapsedMs = nowForHeader
                val a11y = GiftAccessibilityService.instance
                if (a11y != null && runCatching { a11y.isDouyinInForeground() }.getOrDefault(false)) {
                    val header = runCatching { a11y.readLiveRoomHeaderName() }.getOrNull()
                    if (header != null) {
                        val matchedId = runCatching { RoomNameMatcher.findUniqueMatchingRoom(header, rooms)?.id }.getOrNull()
                        synchronized(lock) {
                            lastEnteredRoomId = matchedId
                        }
                    }
                }
            }
        }
        synchronized(lock) {
            commands = engine.onTick(
                rooms = rooms,
                settings = settings,
                nowElapsed = nowElapsed,
                nowWall = nowWall,
                activeProtection = activeProtection,
                currentForegroundRoomId = lastEnteredRoomId,
                isScreenUnlocked = isScreenUnlocked,
            )
            snapshot = engine.snapshot(nowElapsed, settings)
        }
        _state.value = snapshot
        if (commands.isNotEmpty()) {
            executeCommands(appContext, commands)
        }
        if (snapshot.phase in OBSERVING_PHASES) {
            ensureObservationLoop(appContext)
        }
        return snapshot
    }

    private fun executeCommands(appContext: Context, commands: List<PatrolCommand>) {
        for (cmd in commands) {
            when (cmd) {
                is PatrolCommand.JumpToRoom -> {
                    synchronized(lock) { resetCaptureTrackingLocked() }
                    Log.i(TAG, "JumpToRoom room=${cmd.room.name} round=${cmd.round}")
                    // Safely dismiss any leftover sheet from the previous room by node ONLY (never BACK)
                    // so a residual sheet cannot linger over or get misread in the next room.
                    runCatching {
                        GiftAccessibilityService.instance?.let { service ->
                            if (service.isSuperGiftSheetOpenByNode()) service.closeSuperGiftSheetByNode()
                        }
                    }
                    val result = DouyinLauncher.open(
                        context = appContext,
                        url = cmd.room.url,
                        checkBroadcastEnded = true,
                        fromAutoAlarm = true,
                    )
                    // Require actual room-header confirmation before observing; open() may clear this flag
                    // via optimistic URL callback, so stamp AFTER open() returns.
                    pendingUnconfirmedJumpRoomId = cmd.room.id
                    if (result is LaunchResult.Success) {
                        if (FloatingTriggerService.isAfkActive) {
                            FloatingTriggerService.reassertAfkBlackScreen(appContext)
                        }
                    } else {
                        // Keep pendingUnconfirmedJumpRoomId set so observation loop retries jump
                        // with bounded attempts and rotates away without immediate 60s blind timeout.
                        pendingUnconfirmedJumpRoomId = cmd.room.id
                        if (!FloatingTriggerService.isAfkActive && Settings.canDrawOverlays(appContext)) {
                            FloatingTriggerService.showAlertBanner(
                                context = appContext,
                                title = "循环巡检 · ${cmd.room.name}",
                                subtitle = "后台跳转受限，请点击进入直播间等待新福袋",
                                jumpUrl = cmd.room.url,
                            )
                        }
                    }
                    ensureObservationLoop(appContext)
                }
                is PatrolCommand.StartInPlaceWatch -> {
                    synchronized(lock) { resetCaptureTrackingLocked() }
                    Log.i(TAG, "StartInPlaceWatch room=${cmd.room.name} round=${cmd.round}")
                    ensureObservationLoop(appContext)
                }
                is PatrolCommand.NotifyNewGiftBag -> {
                    // Engine command contract preserved; vibration / HUD alert / manual-tap banner removed.
                    Log.i(TAG, "New gift bag badge handled silently room=${cmd.roomName}")
                }
                is PatrolCommand.MarkRoomExpired -> {
                    Log.i(TAG, "MarkRoomExpired room=${cmd.roomName}")
                    runCatching {
                        GiftBagRepository.getInstance(appContext).markRoomLinkExpiredByUrl(cmd.url)
                        JumpProtectionStore.clearIfRoom(appContext, cmd.roomId)
                        GiftScheduler.scheduleNext(appContext)
                    }
                    if (!FloatingTriggerService.isAfkActive) {
                        mainHandler.post {
                            Toast.makeText(
                                appContext,
                                "「${cmd.roomName}」直播已结束，已跳过巡检",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                    FloatingTriggerService.notifyPatrolStateChanged(appContext)
                }
                is PatrolCommand.NotifyRoomHibernated -> {
                    Log.i(TAG, "NotifyRoomHibernated room=${cmd.roomName}")
                    if (!FloatingTriggerService.isAfkActive) {
                        mainHandler.post {
                            Toast.makeText(
                                appContext,
                                "「${cmd.roomName}」连续 2 轮无新福袋，已本轮休眠",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }
                is PatrolCommand.YieldToTier1 -> {
                    Log.i(TAG, "YieldToTier1 preemptedRoomId=${cmd.preemptedRoomId}")
                    synchronized(lock) { resetCaptureTrackingLocked() }
                }
            }
        }
    }

    private fun resetCaptureTrackingLocked() {
        activeTrackingRoi = null
        lastSuperSheetOcrConfirmedElapsedMs = 0L
        useUnifiedCountdownRoi = false
        lockedCountdownBounds = null
        pendingUnconfirmedJumpRoomId = null
        activePatrolSessionToken += 1L
        lastOuterIconTapElapsedMs = 0L
        lastOuterIconTapPoint = null
        lastOuterBadgeOcrSeenElapsedMs = 0L
        lastOneKeyCommentNodeTapElapsedMs = 0L
        lastOneKeyCommentOcrTapElapsedMs = 0L
        fastSheetSampleSeconds = null
        fastSheetSampleElapsedMs = 0L
    }

    private fun ensureObservationLoop(appContext: Context) {
        if (!observerRunning.compareAndSet(false, true)) return
        val worker = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "TychePatrolOcrThread").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY - 1
            }
        }
        val shotExec = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "TychePatrolShotThread").apply { isDaemon = true }
        }
        worker.execute {
            try {
                runObservationLoop(appContext, MlKitChineseOcrEngine.shared(), shotExec)
            } catch (t: Throwable) {
                Log.w(TAG, "Patrol observation loop error", t)
            } finally {
                shotExec.shutdown()
                worker.shutdown()
                observerRunning.set(false)
                // Re-check once in case a new patrol room started while shutting down
                if (_state.value.phase in OBSERVING_PHASES) {
                    ensureObservationLoop(appContext)
                }
            }
        }
    }

    private fun runObservationLoop(
        appContext: Context,
        ocrEngine: OcrEngine,
        shotExecutor: ExecutorService,
    ) {
        val stabilizer = CountdownStabilizer(minTwoSampleElapsedSec = 0.95)
        var lastToken = -1L
        var lastShotElapsed = 0L
        var cachedHeaderCheck = HeaderRoomCheck(matchedRoomId = null, headerRead = false, rawHeader = null)
        var lastHeaderCheckElapsedMs = 0L
        var mismatchStartElapsedMs = 0L
        var lastNavRetryElapsedMs = 0L
        var navRetryCount = 0
        var confirmedHeaderInSession = false
        var outerA11yTapAttemptsInSession = 0
        var sheetCaptureFirstSeenElapsedMs = 0L
        var falseSheetAbortAttempts = 0

        while (true) {
            val nowElapsed = SystemClock.elapsedRealtime()
            val phase: PatrolPhase
            val activeRoomId: Long?
            val settling: Boolean
            val sessionToken: Long
            val startedInPlace: Boolean
            synchronized(lock) {
                phase = engine.currentPhase()
                activeRoomId = engine.activeRoomId()
                startedInPlace = engine.activeStartedInPlace()
                settling = engine.isSettling(nowElapsed)
                sessionToken = activePatrolSessionToken
            }

            if (phase !in OBSERVING_PHASES || activeRoomId == null) {
                return
            }

            if (sessionToken != lastToken) {
                stabilizer.reset()
                lastToken = sessionToken
                cachedHeaderCheck = HeaderRoomCheck(matchedRoomId = null, headerRead = false, rawHeader = null)
                lastHeaderCheckElapsedMs = 0L
                mismatchStartElapsedMs = 0L
                lastNavRetryElapsedMs = 0L
                navRetryCount = 0
                confirmedHeaderInSession = false
                outerA11yTapAttemptsInSession = 0
                falseSheetAbortAttempts = 0
                sheetCaptureFirstSeenElapsedMs = if (phase == PatrolPhase.CAPTURING_SHEET) nowElapsed else 0L
            }

            if (phase == PatrolPhase.CAPTURING_SHEET) {
                if (sheetCaptureFirstSeenElapsedMs == 0L) sheetCaptureFirstSeenElapsedMs = nowElapsed
            } else {
                sheetCaptureFirstSeenElapsedMs = 0L
                falseSheetAbortAttempts = 0
            }

            if (settling) {
                Thread.sleep(300L)
                continue
            }

            // Yield cleanly whenever manual quick-capture is running to avoid takeScreenshot rate-limit conflicts
            if (AccessibilityQuickCaptureRunner.isRunning() ||
                MonitorSessionBus.state.value !is MonitorSessionState.Idle
            ) {
                Thread.sleep(600L)
                continue
            }

            val accessibility = GiftAccessibilityService.instance
            if (accessibility == null) {
                Thread.sleep(WATCH_POLL_INTERVAL_MS)
                continue
            }

            if (!accessibility.isDouyinInForeground()) {
                Thread.sleep(WATCH_POLL_INTERVAL_MS)
                continue
            }

            // Refresh foreground room header (0ms A11y read, throttled to 2Hz) and enforce strict
            // cross-room attribution gate before reading badges, writing countdowns, or tapping.
            if (lastHeaderCheckElapsedMs == 0L || nowElapsed - lastHeaderCheckElapsedMs >= HEADER_CHECK_INTERVAL_MS) {
                lastHeaderCheckElapsedMs = nowElapsed
                cachedHeaderCheck = syncForegroundRoomFromHeader(appContext, accessibility)
            }
            val headerCheck = cachedHeaderCheck
            if (headerCheck.matchedRoomId == activeRoomId) {
                confirmedHeaderInSession = true
                mismatchStartElapsedMs = 0L
                if (pendingUnconfirmedJumpRoomId == activeRoomId) {
                    pendingUnconfirmedJumpRoomId = null
                }
            }

            val mismatch = PatrolForegroundGate.isRoomMismatch(
                nowElapsed = nowElapsed,
                activeRoomId = activeRoomId,
                startedInPlace = startedInPlace,
                headerRead = headerCheck.headerRead,
                headerMatchedRoomId = headerCheck.matchedRoomId,
                pendingUnconfirmedJumpRoomId = pendingUnconfirmedJumpRoomId,
                confirmedHeaderInSession = confirmedHeaderInSession,
                mismatchStartElapsedMs = if (mismatchStartElapsedMs == 0L) nowElapsed else mismatchStartElapsedMs,
            )
            if (mismatch && mismatchStartElapsedMs == 0L) {
                mismatchStartElapsedMs = nowElapsed
            } else if (!mismatch) {
                mismatchStartElapsedMs = 0L
            }
            val mismatchDurationMs = if (mismatch && mismatchStartElapsedMs > 0L) {
                (nowElapsed - mismatchStartElapsedMs).coerceAtLeast(0L)
            } else {
                0L
            }
            val gateAction = PatrolForegroundGate.decide(
                mismatchDurationMs = mismatchDurationMs,
                phase = phase,
                mismatch = mismatch,
                startedInPlace = startedInPlace,
                navRetryCount = navRetryCount,
                sinceLastNavRetryMs = if (lastNavRetryElapsedMs == 0L) Long.MAX_VALUE else nowElapsed - lastNavRetryElapsedMs,
            )
            if (gateAction != PatrolForegroundGate.Action.PROCEED) {
                when (gateAction) {
                    PatrolForegroundGate.Action.RETRY_JUMP -> {
                        navRetryCount += 1
                        lastNavRetryElapsedMs = nowElapsed
                        Log.i(
                            TAG,
                            "Foreground mismatch active=$activeRoomId header=${headerCheck.rawHeader} matched=${headerCheck.matchedRoomId}; retry jump #$navRetryCount",
                        )
                        retryJumpToActiveRoom(appContext, activeRoomId)
                        lastHeaderCheckElapsedMs = 0L
                        Thread.sleep(1_000L)
                    }
                    PatrolForegroundGate.Action.RELEASE_WITHOUT_MISS -> {
                        Log.i(
                            TAG,
                            "Release unconfirmed active=$activeRoomId after ${mismatchDurationMs}ms mismatch (header=${headerCheck.rawHeader} matched=${headerCheck.matchedRoomId})",
                        )
                        val releaseResult = synchronized(lock) {
                            val beforeId = engine.activeRoomId()
                            val cmds = engine.onActiveRoomNavigationFailed(activeRoomId)
                            val didRelease = engine.activeRoomId() != beforeId
                            if (didRelease) resetCaptureTrackingLocked()
                            val snap = engine.snapshot(
                                SystemClock.elapsedRealtime(),
                                GiftBagRepository.getInstance(appContext).getSettings(),
                            )
                            Triple(cmds, snap, didRelease)
                        }
                        _state.value = releaseResult.second
                        if (releaseResult.third) {
                            executeCommands(appContext, releaseResult.first)
                            onTick(appContext)
                        }
                        Thread.sleep(800L)
                    }
                    PatrolForegroundGate.Action.WAIT_RECHECK -> {
                        Thread.sleep(500L)
                    }
                    PatrolForegroundGate.Action.PROCEED -> Unit
                }
                continue
            }

            // Fast 0ms A11y check: live broadcast ended -> immediately skip without waiting 60s (Q5)
            if (accessibility.isLiveBroadcastEndedOnScreen()) {
                handleBroadcastEnded(appContext, activeRoomId)
                continue
            }

            // 0ms fast A11y check: draw-result modal (未中奖/好运在路上) must be closed BEFORE
            // any badge/sheet logic — it has full-screen scrim & "超级福袋助手" hint that masquerade as sheet.
            if (handleDrawResultDialogIfPresent(accessibility, phase)) {
                continue
            }

            // 0ms fast A11y transitions before sleeping for screenshot rate limits
            if (phase == PatrolPhase.BADGE_DETECTED &&
                accessibility.isSuperGiftSheetOpenByNode()
            ) {
                transitionToSheetCapture(appContext, activeRoomId)
                continue
            }
            if (phase == PatrolPhase.WAITING_TASK_DONE && accessibility.isSuperGiftTaskCompletedByNode()) {
                markTaskCompleted(appContext, activeRoomId)
                continue
            }

            val targetInterval = when (phase) {
                PatrolPhase.CAPTURING_SHEET,
                PatrolPhase.WAITING_TASK_DONE,
                -> CAPTURE_POLL_INTERVAL_MS
                else -> WATCH_POLL_INTERVAL_MS
            }
            if (lastShotElapsed > 0L) {
                val waitMs = targetInterval - (SystemClock.elapsedRealtime() - lastShotElapsed)
                if (waitMs > 0L) {
                    val sleepSlice = if (phase == PatrolPhase.BADGE_DETECTED || phase == PatrolPhase.WAITING_TASK_DONE) {
                        waitMs.coerceAtMost(A11Y_FAST_POLL_MS)
                    } else {
                        waitMs.coerceAtMost(targetInterval)
                    }
                    Thread.sleep(sleepSlice)
                    if (sleepSlice < waitMs) {
                        continue
                    }
                    // Re-verify still observing the same room after sleep
                    val stillSame = synchronized(lock) {
                        engine.activeRoomId() == activeRoomId && engine.currentPhase() in OBSERVING_PHASES
                    }
                    if (!stillSame) continue
                }
            }

            when (phase) {
                PatrolPhase.WATCHING_BADGE -> {
                    val handledByA11y = probeWatchingBadgeByA11y(appContext, accessibility, activeRoomId)
                    if (handledByA11y) {
                        continue
                    }

                    // If in AFK and A11y outer badge wasn't observed, notify FloatingTriggerService so it
                    // switches to transparent 0.001-brightness anti-touch guard before taking screenshot.
                    val justRequestedTransparent = markA11yProbeAndPublish(appContext, activeRoomId)
                    if (FloatingTriggerService.isAfkActive) {
                        if (!_state.value.needsAfkTransparentWatch) {
                            // 0-flash A11y mode confirmed; stay 100% pure black without taking screenshots
                            lastShotElapsed = SystemClock.elapsedRealtime()
                            continue
                        }
                        if (justRequestedTransparent || !FloatingTriggerService.isAfkTransparentForPatrol) {
                            FloatingTriggerService.notifyPatrolStateChanged(appContext)
                            Thread.sleep(AFK_TRANSPARENT_SETTLE_MS)
                        }
                        if (!FloatingTriggerService.isAfkTransparentForPatrol) {
                            // AFK HUD peek currently visible; wait until pure-black/transparent settles
                            lastShotElapsed = SystemClock.elapsedRealtime()
                            continue
                        }
                    }

                    lastShotElapsed = SystemClock.elapsedRealtime()
                    val shot = accessibility.captureScreenBlocking(shotExecutor)
                    if (shot is AccessibilityShotResult.Success) {
                        try {
                            inspectWatchingFrame(appContext, shot.bitmap, ocrEngine, activeRoomId)
                        } finally {
                            if (!shot.bitmap.isRecycled) shot.bitmap.recycle()
                        }
                    } else if (shot is AccessibilityShotResult.RateLimited) {
                        Thread.sleep(250L)
                    }
                }

                PatrolPhase.BADGE_DETECTED -> {
                    if (accessibility.isSuperGiftSheetOpenByNode()) {
                        transitionToSheetCapture(appContext, activeRoomId)
                        continue
                    }
                    val nowTapCheck = SystemClock.elapsedRealtime()
                    val dueForTapRetry = lastOuterIconTapElapsedMs == 0L ||
                        nowTapCheck - lastOuterIconTapElapsedMs >= OUTER_ICON_TAP_RETRY_MS
                    lastShotElapsed = nowTapCheck
                    val shot = captureFrameForPatrol(accessibility, shotExecutor)
                    if (shot is AccessibilityShotResult.Success) {
                        try {
                            val (sheetBmp, sheetRect) = FramePreprocessor.cropSuperGiftSheetStrip(shot.bitmap)
                            val sheetBoxes = try {
                                DouyinVisualLocator.filterOutExcludedRect(
                                    ocrEngine.recognize(sheetBmp, sheetRect),
                                    capsuleExcludedRect,
                                )
                            } finally {
                                sheetBmp.recycle()
                            }
                            if (DouyinVisualLocator.isSuperGiftSheetVisible(sheetBoxes)) {
                                transitionToSheetCapture(appContext, activeRoomId)
                                continue
                            }

                            // Compute fresh OCR pink-verified outer icon tap point so a horizontally moved
                            // icon (or wrong coupon timer chip chosen by A11y) still gets tapped accurately.
                            var freshOcrTapPoint: Pair<Float, Float>? = null
                            if (dueForTapRetry) {
                                val (badgeBmp, badgeRect) = FramePreprocessor.cropTopBadgeStrip(shot.bitmap)
                                val badgeBoxes = try {
                                    DouyinVisualLocator.filterOutExcludedRect(
                                        ocrEngine.recognize(badgeBmp, badgeRect),
                                        capsuleExcludedRect,
                                    )
                                } finally {
                                    badgeBmp.recycle()
                                }
                                freshOcrTapPoint = DouyinVisualLocator.findOuterBadgeIconTapPoint(
                                    boxes = badgeBoxes,
                                    badgeColorHintProvider = { rect ->
                                        FramePreprocessor.computeBadgeColorHint(shot.bitmap, rect)
                                    },
                                    pinkHintProvider = { rect ->
                                        FramePreprocessor.computeOuterBadgePinkPurpleHint(shot.bitmap, rect)
                                    },
                                )
                                if (freshOcrTapPoint != null) {
                                    lastOuterIconTapPoint = freshOcrTapPoint
                                    lastOuterBadgeOcrSeenElapsedMs = nowTapCheck
                                }
                            }

                            if (dueForTapRetry) {
                                // At most ONE tap per retry window: never tap node and coordinate together
                                // (second tap would immediately close the sheet the first tap just opened).
                                lastOuterIconTapElapsedMs = SystemClock.elapsedRealtime()
                                val preferNodeFirst = outerA11yTapAttemptsInSession == 0 || freshOcrTapPoint == null
                                val nodeTapped = preferNodeFirst &&
                                    runCatching { accessibility.tapOuterGiftBagBadge() }.getOrDefault(false)
                                outerA11yTapAttemptsInSession += 1
                                if (nodeTapped) {
                                    Log.i(TAG, "Outer badge tapped by node in BADGE_DETECTED")
                                } else if (freshOcrTapPoint != null) {
                                    val pt = freshOcrTapPoint
                                    Log.i(TAG, "Outer badge fallback tapped by OCR pink-icon point=$pt")
                                    FloatingTriggerService.withAfkTouchPassThrough {
                                        accessibility.tapNormalizedPoint(pt.first, pt.second)
                                    }
                                }
                            }
                        } finally {
                            if (!shot.bitmap.isRecycled) shot.bitmap.recycle()
                        }
                    }
                }

                PatrolPhase.CAPTURING_SHEET -> {
                    // First capture & write countdown to DB (updates Monitor page off 「已结束」);
                    // only after countdown is locked does engine enter WAITING_TASK_DONE to tap 「一键发表评论」.
                    lastShotElapsed = SystemClock.elapsedRealtime()
                    val shot = captureFrameForPatrol(accessibility, shotExecutor)
                    if (shot is AccessibilityShotResult.Success) {
                        try {
                            inspectSuperGiftCaptureFrame(
                                appContext = appContext,
                                accessibility = accessibility,
                                frame = shot.bitmap,
                                ocrEngine = ocrEngine,
                                stabilizer = stabilizer,
                                activeRoomId = activeRoomId,
                            )
                        } finally {
                            if (!shot.bitmap.isRecycled) shot.bitmap.recycle()
                        }
                    }

                    // False-sheet escape: non-gift bottom popups (product/scent/coupon cards) can fool weak
                    // panel signals. If after 8s neither strict node evidence nor OCR confirms a Super Gift
                    // sheet and no countdown ROI locked, bail back to WATCHING_BADGE with ZERO miss penalty.
                    val checkNow = SystemClock.elapsedRealtime()
                    val stillCapturingSheet: Boolean
                    synchronized(lock) { stillCapturingSheet = engine.currentPhase() == PatrolPhase.CAPTURING_SHEET }
                    if (stillCapturingSheet &&
                        activeTrackingRoi == null &&
                        sheetCaptureFirstSeenElapsedMs > 0L &&
                        checkNow - sheetCaptureFirstSeenElapsedMs >= FALSE_SHEET_BAIL_GRACE_MS &&
                        falseSheetAbortAttempts < MAX_FALSE_SHEET_ABORTS_PER_SESSION
                    ) {
                        val nodeConfirmed = runCatching { accessibility.isSuperGiftSheetOpenByNode() }.getOrDefault(false)
                        val ocrConfirmedRecently = lastSuperSheetOcrConfirmedElapsedMs > 0L &&
                            checkNow - lastSuperSheetOcrConfirmedElapsedMs <= 4_000L
                        if (!nodeConfirmed && !ocrConfirmedRecently) {
                            falseSheetAbortAttempts += 1
                            val elapsedInFakeSheetMs = checkNow - sheetCaptureFirstSeenElapsedMs
                            val closed = runCatching { accessibility.closeCompactPopupCloseButton() }.getOrDefault(false)
                            val abortedSnapshot: PatrolUiState?
                            synchronized(lock) {
                                val ok = engine.onFalseSheetCaptureAborted(activeRoomId, SystemClock.elapsedRealtime())
                                if (ok) {
                                    // Reset capture-only tracking without bumping activePatrolSessionToken
                                    // so session-level retry counters and header gate state stay intact.
                                    activeTrackingRoi = null
                                    useUnifiedCountdownRoi = false
                                    lastSuperSheetOcrConfirmedElapsedMs = 0L
                                    fastSheetSampleSeconds = null
                                    fastSheetSampleElapsedMs = 0L
                                    stabilizer.reset()
                                    abortedSnapshot = engine.snapshot(
                                        SystemClock.elapsedRealtime(),
                                        GiftBagRepository.getInstance(appContext).getSettings(),
                                    )
                                } else {
                                    abortedSnapshot = null
                                }
                            }
                            sheetCaptureFirstSeenElapsedMs = 0L
                            if (abortedSnapshot != null) {
                                Log.i(
                                    TAG,
                                    "Aborted non-gift sheet capture room=$activeRoomId " +
                                        "after=${elapsedInFakeSheetMs}ms closeCompact=$closed (no miss)",
                                )
                                _state.value = abortedSnapshot
                                FloatingTriggerService.notifyPatrolStateChanged(appContext)
                            }
                            continue
                        }
                    }
                }

                PatrolPhase.WAITING_TASK_DONE -> {
                    if (accessibility.isSuperGiftTaskCompletedByNode()) {
                        markTaskCompleted(appContext, activeRoomId)
                        continue
                    }
                    tryAutoTapOneKeyCommentByNode(accessibility)
                    lastShotElapsed = SystemClock.elapsedRealtime()
                    val shot = captureFrameForPatrol(accessibility, shotExecutor)
                    if (shot is AccessibilityShotResult.Success) {
                        try {
                            val completed = checkTaskCompletedOnFrame(
                                frame = shot.bitmap,
                                ocrEngine = ocrEngine,
                                countdownBounds = lockedCountdownBounds,
                            )
                            if (completed) {
                                markTaskCompleted(appContext, activeRoomId)
                            } else {
                                tryAutoTapOneKeyCommentByOcr(accessibility, shot.bitmap, ocrEngine)
                            }
                        } finally {
                            if (!shot.bitmap.isRecycled) shot.bitmap.recycle()
                        }
                    }
                }

                else -> return
            }
        }
    }

    private fun handleDrawResultDialogIfPresent(
        accessibility: GiftAccessibilityService,
        phase: PatrolPhase,
    ): Boolean {
        if (phase !in OBSERVING_PHASES) return false
        val presentByNode = runCatching { accessibility.isDrawResultDialogOpenByNode() }.getOrDefault(false)
        if (!presentByNode) return false
        val now = SystemClock.elapsedRealtime()
        if (now - lastDrawResultDialogTapElapsedMs >= 1_200L) {
            lastDrawResultDialogTapElapsedMs = now
            val closed = runCatching { accessibility.tapDrawResultDialogAckByNode() }.getOrDefault(false)
            Log.i(TAG, "Draw-result dialog open; tapped ack by node=$closed")
        }
        Thread.sleep(650L)
        return true
    }

    private fun probeWatchingBadgeByA11y(
        appContext: Context,
        accessibility: GiftAccessibilityService,
        activeRoomId: Long,
    ): Boolean {
        // Sheet opened (by our auto-tap or manually) -> capture countdown, including under AFK black overlay
        if (accessibility.isSuperGiftSheetOpenByNode()) {
            transitionToSheetCapture(appContext, activeRoomId)
            return true
        }
        if (accessibility.isOuterGiftBagAlreadyParticipatedByNode()) {
            val nowElapsed = SystemClock.elapsedRealtime()
            val snapshot: PatrolUiState
            synchronized(lock) {
                engine.onActiveRoomAlreadyParticipated(activeRoomId, nowElapsed)
                resetCaptureTrackingLocked()
                snapshot = engine.snapshot(nowElapsed, GiftBagRepository.getInstance(appContext).getSettings())
            }
            Log.i(TAG, "Outer badge already participated (node) room=$activeRoomId -> stop loop & detection")
            _state.value = snapshot
            FloatingTriggerService.notifyPatrolStateChanged(appContext)
            return true
        }
        if (accessibility.detectOuterGiftBagByNode()) {
            val nowElapsed = SystemClock.elapsedRealtime()
            val commands: List<PatrolCommand>
            val snapshot: PatrolUiState
            synchronized(lock) {
                commands = engine.onOuterBadgeDetected(activeRoomId, nowElapsed, viaAccessibility = true)
                snapshot = engine.snapshot(nowElapsed, GiftBagRepository.getInstance(appContext).getSettings())
            }
            _state.value = snapshot
            executeCommands(appContext, commands)
            FloatingTriggerService.notifyPatrolStateChanged(appContext)
            lastOuterIconTapElapsedMs = if (runCatching { accessibility.tapOuterGiftBagBadge() }.getOrDefault(false)) {
                SystemClock.elapsedRealtime()
            } else {
                0L
            }
            return true
        }
        return false
    }

    private fun markA11yProbeAndPublish(appContext: Context, activeRoomId: Long): Boolean {
        val nowElapsed = SystemClock.elapsedRealtime()
        val prevNeed = _state.value.needsAfkTransparentWatch
        val snapshot: PatrolUiState
        synchronized(lock) {
            engine.markA11yOuterBadgeProbeAttempted(activeRoomId)
            snapshot = engine.snapshot(nowElapsed, GiftBagRepository.getInstance(appContext).getSettings())
        }
        _state.value = snapshot
        return !prevNeed && snapshot.needsAfkTransparentWatch
    }

    private fun inspectWatchingFrame(
        appContext: Context,
        frame: Bitmap,
        ocrEngine: OcrEngine,
        activeRoomId: Long,
    ) {
        val excluded = capsuleExcludedRect
        val (badgeBmp, badgeRect) = FramePreprocessor.cropTopBadgeStrip(frame)
        val badgeBoxes = try {
            DouyinVisualLocator.filterOutExcludedRect(
                ocrEngine.recognize(badgeBmp, badgeRect),
                excluded,
            )
        } finally {
            badgeBmp.recycle()
        }

        if (badgeBoxes.any { GiftAccessibilityService.matchesEndedBroadcastLabel(it.text) }) {
            handleBroadcastEnded(appContext, activeRoomId)
            return
        }

        if (DouyinVisualLocator.isOuterBadgeAlreadyParticipatedOcr(badgeBoxes)) {
            val nowElapsed = SystemClock.elapsedRealtime()
            val snapshot: PatrolUiState
            synchronized(lock) {
                engine.onActiveRoomAlreadyParticipated(activeRoomId, nowElapsed)
                resetCaptureTrackingLocked()
                snapshot = engine.snapshot(nowElapsed, GiftBagRepository.getInstance(appContext).getSettings())
            }
            Log.i(TAG, "Outer badge already participated (OCR) room=$activeRoomId -> stop loop & detection")
            _state.value = snapshot
            FloatingTriggerService.notifyPatrolStateChanged(appContext)
            return
        }

        val outerDetected = DouyinVisualLocator.detectOuterGiftBadgeOcr(badgeBoxes) { rect ->
            FramePreprocessor.computeBadgeColorHint(frame, rect)
        }
        if (outerDetected) {
            val nowElapsed = SystemClock.elapsedRealtime()
            val commands: List<PatrolCommand>
            val snapshot: PatrolUiState
            synchronized(lock) {
                commands = engine.onOuterBadgeDetected(activeRoomId, nowElapsed, viaAccessibility = false)
                snapshot = engine.snapshot(nowElapsed, GiftBagRepository.getInstance(appContext).getSettings())
            }
            _state.value = snapshot
            executeCommands(appContext, commands)
            FloatingTriggerService.notifyPatrolStateChanged(appContext)
            val service = GiftAccessibilityService.instance
            lastOuterBadgeOcrSeenElapsedMs = nowElapsed
            val tapPoint = DouyinVisualLocator.findOuterBadgeIconTapPoint(
                boxes = badgeBoxes,
                badgeColorHintProvider = { rect -> FramePreprocessor.computeBadgeColorHint(frame, rect) },
                pinkHintProvider = { rect -> FramePreprocessor.computeOuterBadgePinkPurpleHint(frame, rect) },
            )
            if (service != null && tapPoint != null) {
                lastOuterIconTapPoint = tapPoint
                lastOuterIconTapElapsedMs = nowElapsed
                FloatingTriggerService.withAfkTouchPassThrough {
                    service.tapNormalizedPoint(tapPoint.first, tapPoint.second)
                }
            }
            return
        }

        val (sheetBmp, sheetRect) = FramePreprocessor.cropSuperGiftSheetStrip(frame)
        val sheetBoxes = try {
            DouyinVisualLocator.filterOutExcludedRect(
                ocrEngine.recognize(sheetBmp, sheetRect),
                excluded,
            )
        } finally {
            sheetBmp.recycle()
        }
        if (DouyinVisualLocator.isSuperGiftSheetVisible(sheetBoxes)) {
            transitionToSheetCapture(appContext, activeRoomId)
        }
    }

    private fun inspectSuperGiftCaptureFrame(
        appContext: Context,
        accessibility: GiftAccessibilityService,
        frame: Bitmap,
        ocrEngine: OcrEngine,
        stabilizer: CountdownStabilizer,
        activeRoomId: Long,
    ) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val excluded = capsuleExcludedRect
        val curRoi = activeTrackingRoi

        if (curRoi == null) {
            val (sheetBmp, sheetRect) = FramePreprocessor.cropSuperGiftSheetStrip(frame)
            val sheetBoxes = try {
                DouyinVisualLocator.filterOutExcludedRect(
                    ocrEngine.recognize(sheetBmp, sheetRect),
                    excluded,
                )
            } finally {
                sheetBmp.recycle()
            }
            if (DouyinVisualLocator.isDrawResultDialogBoxes(sheetBoxes)) {
                runCatching { accessibility.tapDrawResultDialogAckByNode() }
                return
            }
            if (DouyinVisualLocator.isSuperGiftSheetVisible(sheetBoxes)) {
                lastSuperSheetOcrConfirmedElapsedMs = nowElapsed
            }
            val allBoxes = mutableListOf<OcrTextBox>()
            allBoxes += sheetBoxes

            var best = CandidateScorer.analyze(boxes = allBoxes).candidates
                .firstOrNull { it.isSuperGiftSheet && !it.isStatusBar }
            var unifiedUsed = false
            if (best == null || best.score < CountdownStabilizer.MIN_CONFIDENCE_DEFAULT) {
                val (uBmp, uRect) = FramePreprocessor.cropSuperGiftCountdownUnified(frame)
                val uBoxes = try {
                    DouyinVisualLocator.filterOutExcludedRect(
                        ocrEngine.recognize(uBmp, uRect),
                        excluded,
                    )
                } finally {
                    uBmp.recycle()
                }
                allBoxes += uBoxes
                val uBest = CandidateScorer.analyze(boxes = allBoxes).candidates
                    .firstOrNull { it.isSuperGiftSheet && !it.isStatusBar }
                if (uBest != null && uBest.score >= CountdownStabilizer.MIN_CONFIDENCE_DEFAULT) {
                    best = uBest
                    unifiedUsed = true
                }
            }

            if (best != null && best.score >= CountdownStabilizer.MIN_CONFIDENCE_DEFAULT) {
                lastSuperSheetOcrConfirmedElapsedMs = nowElapsed
                activeTrackingRoi = if (unifiedUsed) expandSuperSheetTrackingRoi(best.bounds) else best.bounds
                useUnifiedCountdownRoi = unifiedUsed
                stabilizer.reset()
                stabilizer.record(best, nowElapsed)
                fastSheetSampleSeconds = best.seconds
                fastSheetSampleElapsedMs = nowElapsed
            } else if (nowElapsed - lastSheetDiagLogElapsedMs >= 6_000L) {
                lastSheetDiagLogElapsedMs = nowElapsed
                val brief = sheetBoxes.take(12).joinToString(" | ") { "${it.text}@${String.format("%.2f", it.bounds.centerY)}" }
                Log.i(TAG, "SheetOcr noCandidate boxes=${sheetBoxes.size}: $brief")
            }
            return
        }

        var analysis = if (useUnifiedCountdownRoi) {
            val (cropBmp, cropRect) = FramePreprocessor.cropSuperGiftCountdownUnified(
                frame = frame,
                roi = curRoi,
                expandForTracking = true,
            )
            val roiBoxes = try {
                DouyinVisualLocator.filterOutExcludedRect(
                    ocrEngine.recognize(cropBmp, cropRect),
                    excluded,
                )
            } finally {
                cropBmp.recycle()
            }
            CandidateScorer.analyze(boxes = roiBoxes, savedRoi = curRoi)
        } else {
            val (cropBmp, cropRect) = FramePreprocessor.cropRoiForOcr(frame, curRoi)
            val roiBoxes = try {
                DouyinVisualLocator.filterOutExcludedRect(
                    ocrEngine.recognize(cropBmp, cropRect),
                    excluded,
                )
            } finally {
                cropBmp.recycle()
            }
            CandidateScorer.analyze(boxes = roiBoxes, savedRoi = curRoi)
        }

        if (!useUnifiedCountdownRoi && analysis.best == null) {
            val (uBmp, uRect) = FramePreprocessor.cropSuperGiftCountdownUnified(
                frame = frame,
                roi = curRoi,
                expandForTracking = true,
            )
            val uBoxes = try {
                DouyinVisualLocator.filterOutExcludedRect(
                    ocrEngine.recognize(uBmp, uRect),
                    excluded,
                )
            } finally {
                uBmp.recycle()
            }
            val uAnalysis = CandidateScorer.analyze(boxes = uBoxes, savedRoi = curRoi)
            if (uAnalysis.best != null) {
                analysis = uAnalysis
                useUnifiedCountdownRoi = true
            }
        }

        val trackedCandidate = analysis.candidates
            .firstOrNull { it.isSuperGiftSheet && !it.isStatusBar }
            ?: analysis.best
        // Fast 2-frame consistent header-countdown confirmation (guards against fragile tiny-ROI drift)
        if (trackedCandidate != null && trackedCandidate.score >= CountdownStabilizer.MIN_CONFIDENCE_DEFAULT &&
            !trackedCandidate.isStatusBar
        ) {
            val prevSec = fastSheetSampleSeconds
            val prevAt = fastSheetSampleElapsedMs
            val dtMs = nowElapsed - prevAt
            if (prevSec != null && kotlin.math.abs(trackedCandidate.seconds - prevSec) <= 2 &&
                dtMs in 900L..5_000L
            ) {
                saveCapturedSheetCountdown(
                    appContext = appContext,
                    accessibility = accessibility,
                    frame = frame,
                    ocrEngine = ocrEngine,
                    seconds = trackedCandidate.seconds,
                    confidence = trackedCandidate.score,
                    bounds = trackedCandidate.bounds,
                    rawText = trackedCandidate.rawText,
                    observedElapsedMs = nowElapsed - dtMs / 2L,
                    activeRoomId = activeRoomId,
                )
                fastSheetSampleSeconds = null
                return
            }
            fastSheetSampleSeconds = trackedCandidate.seconds
            fastSheetSampleElapsedMs = nowElapsed
        }
        when (val result = stabilizer.record(trackedCandidate, nowElapsed)) {
            is StabilizationResult.Confirmed -> {
                saveCapturedSheetCountdown(
                    appContext = appContext,
                    accessibility = accessibility,
                    frame = frame,
                    ocrEngine = ocrEngine,
                    seconds = result.seconds,
                    confidence = result.confidence,
                    bounds = result.bounds,
                    rawText = result.rawText,
                    observedElapsedMs = result.observedElapsedMs,
                    activeRoomId = activeRoomId,
                )
            }
            is StabilizationResult.LostRoi -> {
                activeTrackingRoi = null
                useUnifiedCountdownRoi = false
                fastSheetSampleSeconds = null
            }
            else -> Unit
        }
    }

    private fun saveCapturedSheetCountdown(
        appContext: Context,
        accessibility: GiftAccessibilityService,
        frame: Bitmap,
        ocrEngine: OcrEngine,
        seconds: Int,
        confidence: Float,
        bounds: NormalizedRect,
        rawText: String,
        observedElapsedMs: Long,
        activeRoomId: Long,
    ) {
        // Verify this really is a Super Gift sheet before writing DB (guards against coupon / activity
        // countdown popups entering via OCR timing-chip false positives).
        val nodeSheetOpen = runCatching { accessibility.isSuperGiftSheetOpenByNode() }.getOrDefault(false)
        if (!nodeSheetOpen) {
            val (checkBmp, checkRect) = FramePreprocessor.cropSuperGiftSheetStrip(frame)
            val checkBoxes = try {
                DouyinVisualLocator.filterOutExcludedRect(
                    ocrEngine.recognize(checkBmp, checkRect),
                    capsuleExcludedRect,
                )
            } finally {
                checkBmp.recycle()
            }
            if (!DouyinVisualLocator.isSuperGiftSheetVisible(checkBoxes)) {
                Log.i(TAG, "Skip sheet countdown save: Super Gift sheet not confirmed by node or OCR")
                return
            }
        }

        val confirmedBounds = bounds
        lockedCountdownBounds = confirmedBounds
        val prizeName = runCatching {
            val (prizeBmp, prizeRect) = FramePreprocessor.cropSuperGiftPrizeStrip(frame, confirmedBounds)
            try {
                DouyinVisualLocator.extractGiftPrizeName(ocrEngine.recognize(prizeBmp, prizeRect))
            } finally {
                prizeBmp.recycle()
            }
        }.getOrNull()

        val taskAlreadyCompleted = accessibility.isSuperGiftTaskCompletedByNode() ||
            checkTaskCompletedOnFrame(frame, ocrEngine, confirmedBounds)

        // In-place update reusing existing room URL — NEVER invokes Share sheet! (Q2)
        val repo = GiftBagRepository.getInstance(appContext)
        val roomName = repo.getRoom(activeRoomId)?.room?.name ?: "直播间"
        var savedEventId: Long = 0L
        val snapshot: PatrolUiState
        // Write DB and stamp engine.capturedEventId atomically under the SAME lock used by onTick,
        // otherwise main-thread reconcileWithRooms can slip into the gap and wipe the active room.
        synchronized(lock) {
            val savedEvent = repo.recordEvent(
                roomId = activeRoomId,
                remainingSeconds = seconds,
                confidence = confidence,
                source = EventSource.OCR,
                rawText = rawText,
                roi = confirmedBounds,
                observedAt = System.currentTimeMillis(),
                observedElapsedRealtime = observedElapsedMs,
                status = EventStatus.SCHEDULED,
                prizeName = prizeName,
            ) ?: run {
                Log.w(TAG, "recordEvent returned null seconds=$seconds confidence=$confidence")
                return
            }
            savedEventId = savedEvent.id
            engine.onCountdownCaptured(
                roomId = activeRoomId,
                capturedEventId = savedEvent.id,
                taskAlreadyCompleted = taskAlreadyCompleted,
                nowElapsed = SystemClock.elapsedRealtime(),
            )
            snapshot = engine.snapshot(SystemClock.elapsedRealtime(), repo.getSettings())
        }
        Log.i(TAG, "Saved sheet countdown seconds=$seconds eventId=$savedEventId taskDone=$taskAlreadyCompleted")
        GiftScheduler.scheduleNext(appContext)
        _state.value = snapshot
        FloatingTriggerService.notifyPatrolStateChanged(appContext)

        if (taskAlreadyCompleted) {
            closeSheetIfOpen(accessibility)
        }
        if (!FloatingTriggerService.isAfkActive) {
            val toastMsg = if (taskAlreadyCompleted) {
                "巡检已入队：$roomName · ${formatSecondsMMSS(seconds)}，即将切下一间"
            } else {
                "巡检已锁倒计时：$roomName · ${formatSecondsMMSS(seconds)}"
            }
            mainHandler.post { Toast.makeText(appContext, toastMsg, Toast.LENGTH_SHORT).show() }
        }
    }

    private fun checkTaskCompletedOnFrame(
        frame: Bitmap,
        ocrEngine: OcrEngine,
        countdownBounds: NormalizedRect?,
    ): Boolean {
        val (fullSheetBmp, fullSheetRect) = FramePreprocessor.cropSuperGiftFullSheetStrip(frame)
        val sheetBoxes = try {
            DouyinVisualLocator.filterOutExcludedRect(
                ocrEngine.recognize(fullSheetBmp, fullSheetRect),
                capsuleExcludedRect,
            )
        } finally {
            fullSheetBmp.recycle()
        }
        // 1. Explicit uncompleted CTA button ("一键发表评论" / "去完成") still visible -> NOT completed yet.
        if (DouyinVisualLocator.isSuperGiftTaskIncomplete(sheetBoxes)) {
            return false
        }
        // 2. Positive completion text ("任务已完成" / "等待开奖" / "已成功参与") confirms completion.
        if (DouyinVisualLocator.isSuperGiftTaskCompleted(sheetBoxes)) {
            return true
        }
        // 3. Visual fallback: completed white-pill pink-digit countdown capsule (verified on live Douyin frames)
        val rowRoi = countdownBounds?.let { expandSuperSheetTrackingRoi(it) }
            ?: FramePreprocessor.SUPER_GIFT_COUNTDOWN_ROW_STRIP
        return FramePreprocessor.hasCompletedWhitePillPinkDigits(frame, rowRoi)
    }

    private fun tryAutoTapOneKeyCommentByNode(accessibility: GiftAccessibilityService) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastOneKeyCommentNodeTapElapsedMs < ONE_KEY_COMMENT_NODE_RETRY_MS) return
        lastOneKeyCommentNodeTapElapsedMs = now
        if (accessibility.tapOneKeyCommentButtonByNode()) {
            Log.i(TAG, "Auto tapped 「一键发表评论」 by node")
        }
    }

    private fun tryAutoTapOneKeyCommentByOcr(
        accessibility: GiftAccessibilityService,
        frame: Bitmap,
        ocrEngine: OcrEngine,
    ) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastOneKeyCommentOcrTapElapsedMs < ONE_KEY_COMMENT_OCR_RETRY_MS) return
        if (accessibility.isSuperGiftTaskCompletedByNode()) return
        lastOneKeyCommentOcrTapElapsedMs = now
        val (fullSheetBmp, fullSheetRect) = FramePreprocessor.cropSuperGiftFullSheetStrip(frame)
        val sheetBoxes = try {
            DouyinVisualLocator.filterOutExcludedRect(
                ocrEngine.recognize(fullSheetBmp, fullSheetRect),
                capsuleExcludedRect,
            )
        } finally {
            fullSheetBmp.recycle()
        }
        if (DouyinVisualLocator.isDrawResultDialogBoxes(sheetBoxes)) {
            runCatching { accessibility.tapDrawResultDialogAckByNode() }
            return
        }
        val buttonRect = DouyinVisualLocator.findOneKeyCommentButtonRect(sheetBoxes) ?: return
        if (accessibility.tapOneKeyCommentButtonAt(buttonRect)) {
            Log.i(TAG, "Auto tapped 「一键发表评论」 by OCR")
        }
    }

    private fun transitionToSheetCapture(appContext: Context, activeRoomId: Long) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val snapshot: PatrolUiState
        synchronized(lock) {
            engine.onSuperGiftSheetOpened(activeRoomId, nowElapsed)
            // Start each fresh sheet capture with clean ROI / stabilizer / fast-sample state so a prior
            // sheet's tight ROI or countdown sample never pollutes a new capture session.
            activeTrackingRoi = null
            useUnifiedCountdownRoi = false
            fastSheetSampleSeconds = null
            fastSheetSampleElapsedMs = 0L
            activePatrolSessionToken += 1L
            snapshot = engine.snapshot(nowElapsed, GiftBagRepository.getInstance(appContext).getSettings())
        }
        _state.value = snapshot
        FloatingTriggerService.notifyPatrolStateChanged(appContext)
    }

    private fun captureFrameForPatrol(
        accessibility: GiftAccessibilityService,
        shotExecutor: ExecutorService,
    ): AccessibilityShotResult {
        return FloatingTriggerService.withAfkTransparentCapture {
            accessibility.captureScreenBlocking(shotExecutor)
        }
    }

    private fun retryJumpToActiveRoom(appContext: Context, activeRoomId: Long) {
        val room = runCatching {
            GiftBagRepository.getInstance(appContext).getRoom(activeRoomId)?.room
        }.getOrNull() ?: return
        if (room.url.isBlank()) return
        val result = runCatching {
            DouyinLauncher.open(
                context = appContext,
                url = room.url,
                checkBroadcastEnded = true,
                fromAutoAlarm = true,
            )
        }.getOrElse { LaunchResult.Failed(it.message ?: "重跳异常") }
        pendingUnconfirmedJumpRoomId = activeRoomId
        Log.i(TAG, "Retry jump result=$result room=${room.name}")
    }

    private fun closeSheetIfOpen(accessibility: GiftAccessibilityService) {
        runCatching { accessibility.closeSuperGiftSheetByNode() }
    }

    private fun markTaskCompleted(appContext: Context, activeRoomId: Long) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val snapshot: PatrolUiState
        synchronized(lock) {
            engine.onTaskCompletedDetected(activeRoomId, nowElapsed)
            snapshot = engine.snapshot(nowElapsed, GiftBagRepository.getInstance(appContext).getSettings())
        }
        _state.value = snapshot
        FloatingTriggerService.notifyPatrolStateChanged(appContext)
        GiftAccessibilityService.instance?.let { closeSheetIfOpen(it) }
    }

    private fun handleBroadcastEnded(appContext: Context, activeRoomId: Long) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val commands: List<PatrolCommand>
        val snapshot: PatrolUiState
        synchronized(lock) {
            commands = engine.onBroadcastEndedDetected(activeRoomId)
            resetCaptureTrackingLocked()
            snapshot = engine.snapshot(nowElapsed, GiftBagRepository.getInstance(appContext).getSettings())
        }
        _state.value = snapshot
        executeCommands(appContext, commands)
    }

    private data class HeaderRoomCheck(
        val matchedRoomId: Long?,
        val headerRead: Boolean,
        val rawHeader: String?,
    )

    private fun syncForegroundRoomFromHeader(
        appContext: Context,
        accessibility: GiftAccessibilityService,
    ): HeaderRoomCheck {
        val header = runCatching { accessibility.readLiveRoomHeaderName() }.getOrNull()
        if (header.isNullOrBlank()) {
            return HeaderRoomCheck(matchedRoomId = null, headerRead = false, rawHeader = null)
        }
        val matched = runCatching {
            val rooms = GiftBagRepository.getInstance(appContext).getRoomsSnapshot()
            RoomNameMatcher.findUniqueMatchingRoom(header, rooms)?.id
        }.getOrNull()
        if (matched != null) {
            lastEnteredRoomId = matched
            if (pendingUnconfirmedJumpRoomId == matched) {
                pendingUnconfirmedJumpRoomId = null
            }
        } else {
            // User swiped into an unsaved/short-title room: clear stale foreground id so in-place watch never misattributes.
            lastEnteredRoomId = null
        }
        return HeaderRoomCheck(matchedRoomId = matched, headerRead = true, rawHeader = header)
    }

    private fun expandSuperSheetTrackingRoi(bounds: NormalizedRect): NormalizedRect {
        return NormalizedRect(
            left = (bounds.left - 0.03f).coerceAtLeast(0.38f),
            top = (bounds.top - 0.012f).coerceAtLeast(0.48f),
            right = maxOf(bounds.right + 0.06f, 0.94f).coerceAtMost(0.99f),
            bottom = (bounds.bottom + 0.012f).coerceAtMost(0.76f),
        ).clamped()
    }

    private fun isScreenUnlocked(context: Context): Boolean {
        val powerManager = context.getSystemService(PowerManager::class.java)
        val keyguardManager = context.getSystemService(KeyguardManager::class.java)
        return powerManager?.isInteractive == true && keyguardManager?.isKeyguardLocked == false
    }

    private val OBSERVING_PHASES = setOf(
        PatrolPhase.WATCHING_BADGE,
        PatrolPhase.BADGE_DETECTED,
        PatrolPhase.CAPTURING_SHEET,
        PatrolPhase.WAITING_TASK_DONE,
    )
}
