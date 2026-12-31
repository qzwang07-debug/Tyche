package com.example.giftbag.capture

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Dialog
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.example.giftbag.automation.GiftAccessibilityService
import com.example.giftbag.data.AppSettings
import com.example.giftbag.data.AppThemeMode
import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.FloatingShortcutAction
import com.example.giftbag.data.GiftBagRepository
import com.example.giftbag.data.NormalizedRect
import com.example.giftbag.data.OcrRoiDefaults
import com.example.giftbag.data.Room
import com.example.giftbag.data.RoomWithEvent
import com.example.giftbag.data.SettingsStore
import com.example.giftbag.launcher.DouyinLauncher
import com.example.giftbag.launcher.LaunchResult
import com.example.giftbag.patrol.AfkPatrolPausePolicy
import com.example.giftbag.patrol.LoopPatrolCoordinator
import com.example.giftbag.patrol.PatrolPhase
import com.example.giftbag.patrol.PatrolUiState
import com.example.giftbag.scheduler.GiftAlarmReceiver
import com.example.giftbag.scheduler.GiftQueuePlanner
import com.example.giftbag.scheduler.JumpProtectionStore
import com.example.giftbag.ui.components.LiquidGlassSphereShader
import com.example.giftbag.ui.components.formatSecondsMMSS
import com.example.giftbag.ui.screens.QueueDisplayHelper
import com.example.giftbag.ui.screens.QueueDisplayItem
import com.example.giftbag.ui.screens.QueueRowState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class FloatingTriggerService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null

    private var orbDialog: Dialog? = null
    private var orbView: OrbDialView? = null
    private var orbSizePx: Int = 0
    private var orbX: Int = 0
    private var orbY: Int = 0
    private var dockedOnRight: Boolean = true
    private var isEdgeTucked: Boolean = false
    private var edgeAnimator: ValueAnimator? = null
    private var spinAnimator: ValueAnimator? = null

    private var gesturePreviewDialog: Dialog? = null
    private var gesturePreviewView: TextView? = null
    private var lastPreviewDirection: OrbSwipeDirection = OrbSwipeDirection.NONE

    private var subOrbOverlayRoot: FrameLayout? = null
    private val subOrbMotionStates = mutableListOf<SubOrbMotionState>()
    private var wheelOrbMorphPos: Float = 0f
    private var wheelOrbMorphVel: Float = 0f
    private var wheelOpened: Boolean = false
    private var wheelClosingScheduleHide: Boolean = false
    private var wheelAnchorCx: Float = 0f
    private var wheelAnchorCy: Float = 0f
    private var wheelDirSign: Float = -1f
    private var wheelLastFrameNanos: Long = 0L
    private var wheelFrameCallback: Choreographer.FrameCallback? = null
    private var subOrbMiddleView: SubOrbView? = null
    private var subOrbCaptureView: SubOrbView? = null

    private var roomListDismissBackdrop: FrameLayout? = null
    private var roomListDialog: Dialog? = null
    private var roomListContainer: LinearLayout? = null
    private var roomListCountView: TextView? = null
    private var lastRenderedRoomIds: List<Long> = emptyList()
    private var lastRenderedListDark: Boolean? = null
    private var lastRoomListTickMs: Long = 0L
    private val roomRowHolders = mutableMapOf<Long, RoomRowHolder>()

    private data class AlertToastItem(
        val title: String,
        val subtitle: String,
        val jumpUrl: String?,
    )

    private var roiOverlayContainer: FrameLayout? = null
    private var afkOverlayRoot: FrameLayout? = null
    private var afkWindowManager: WindowManager? = null
    private var afkOverlayUsesAccessibility: Boolean = false
    // True ONLY after user manually tapped 「息屏」 (and until manual unlock / manual capture / stop service).
    // While true, loop work or pending queue lifts black to bright screen; once queue is empty and no active
    // recognition/participation remains, pure-black AFK re-engages. Never auto-enabled without manual tap.
    private var manualAfkStandbyArmed: Boolean = false
    private var afkOverlayParams: WindowManager.LayoutParams? = null
    private var afkHudContainer: LinearLayout? = null
    private var afkClockTv: TextView? = null
    private var afkStatusTv: TextView? = null
    private var afkSubStatusTv: TextView? = null
    private var afkUnlockHintTv: TextView? = null
    private var afkAutoLockArmed: Boolean = false
    private var afkLatestDrawElapsedMs: Long = 0L
    private var afkLockPending: Boolean = false
    private var afkOverlayAttachedAtElapsedMs: Long = 0L
    private var afkAutoSuppressedForLoopSession: Boolean = false
    private var afkAutoOpenLastCheckElapsedMs: Long = 0L

    @Volatile
    private var afkPatrolWindowOverrideActive: Boolean = false
    private var afkPeekVisible: Boolean = false
    private var afkPeekIndex: Int = 0
    private val afkClockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val afkFadeOutRunnable = Runnable { fadeAfkHudOut() }
    private val afkReassertRunnable = Runnable { applyAfkSystemBarHide() }
    private val afkDeferredLockRunnable = Runnable { executeAfkLockScreen() }
    private val afkPostLockDismissRunnable = Runnable { dismissAfkOverlay(restoreOrb = true) }

    private var alertBannerDialog: Dialog? = null
    private var alertBannerCard: View? = null
    private var alertBannerAnimator: ValueAnimator? = null
    private var currentAlertItem: AlertToastItem? = null
    private val pendingAlertQueue = ArrayDeque<AlertToastItem>()
    private val alertBannerAutoDismiss = Runnable { dismissAlertBanner(DismissMode.EVAPORATE, showNext = true) }
    private val smoothOutInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val toastSwipeOutInterpolator = PathInterpolator(0.32f, 0.72f, 0f, 1f)

    private data class PatrolScheduleKey(
        val enabled: Boolean,
        val phase: PatrolPhase,
        val activeRoomId: Long?,
        val pendingCount: Int,
        val hibernatedCount: Int,
        val waitingForTier1Gap: Boolean,
        val needsAfkTransparentWatch: Boolean,
        val hasActivePatrolWork: Boolean,
    )

    private fun PatrolUiState.toScheduleKey(): PatrolScheduleKey = PatrolScheduleKey(
        enabled = enabled,
        phase = phase,
        activeRoomId = activeRoomId,
        pendingCount = pendingCount,
        hibernatedCount = hibernatedCount,
        waitingForTier1Gap = waitingForTier1Gap,
        needsAfkTransparentWatch = needsAfkTransparentWatch,
        hasActivePatrolWork = hasActivePatrolWork,
    )

    private var currentState: MonitorSessionState = MonitorSessionState.Idle
    private var currentRooms: List<RoomWithEvent> = emptyList()
    private var currentSettings: AppSettings = AppSettings()
    private var currentPatrolState: PatrolUiState = PatrolUiState()
    private var lastScheduledPatrolKey: PatrolScheduleKey? = null
    private var inTickerRun: Boolean = false
    private var sortedQueue: List<QueueDisplayItem> = emptyList()
    private var lastAppliedDarkTheme: Boolean? = null
    private var lastAppliedPowerSaving: Boolean? = null

    private var patrolCapsuleDialog: Dialog? = null
    private var patrolDotDrawable: GradientDrawable? = null
    private var patrolRoomTv: TextView? = null
    private var patrolTimerTv: TextView? = null
    private var patrolStatusTv: TextView? = null
    private var patrolNextBtn: TextView? = null
    private var patrolPauseBtn: TextView? = null
    private var patrolCapsuleLastDark: Boolean? = null
    private var patrolCapsuleLastPowerSaving: Boolean? = null
    private var patrolCapsuleY: Int = -1
    private var patrolCapsuleHeightPx: Int = 0
    private var patrolCapsuleWidthPx: Int = 0

    private val autoHideRunnable = Runnable {
        if (canAutoTuck()) {
            tuckOrbToEdge(animate = true)
        }
    }

    private val tickerRunnable = object : Runnable {
        override fun run() {
            handler.removeCallbacks(this)
            val nowElapsed = SystemClock.elapsedRealtime()
            val nowWall = System.currentTimeMillis()
            val state = currentState

            if (state is MonitorSessionState.QuickSaved && nowElapsed - state.savedAtElapsedMs >= 3500L) {
                MonitorSessionBus.clearSession()
                return
            }

            inTickerRun = true
            val nextDelay: Long = try {
                val powerSaving = currentSettings.powerSavingModeEnabled
                val inAfk = afkOverlayRoot != null

                // Skip unnecessary orb/sub-orb redraws while pure-black AFK overlay hides the orb
                if (!inAfk || afkPeekVisible) {
                    recomputeQueueAndRender(nowElapsed, nowWall, forceRoomListRefresh = false)
                } else {
                    sortedQueue = QueueDisplayHelper.buildSortedItems(
                        rooms = currentRooms,
                        defaultLeadSeconds = currentSettings.defaultLeadSeconds,
                        allPaused = currentSettings.allPaused,
                        nowElapsed = nowElapsed,
                        nowWall = nowWall,
                    )
                }

                // In-process millisecond-accurate backup trigger + exact next due delay calculation
                var nextDueTriggerDelayMs: Long? = null
                val hasSchedulableRooms = currentRooms.any { entry ->
                    entry.room.enabled &&
                        !entry.room.linkExpired &&
                        (entry.event?.status == EventStatus.SCHEDULED || entry.event?.status == EventStatus.RELAY_PENDING)
                }
                if (!currentSettings.allPaused &&
                    (currentSettings.notificationEnabled || currentSettings.forceJumpEnabled) &&
                    hasSchedulableRooms
                ) {
                    val protectedUntil = JumpProtectionStore
                        .getActiveProtection(this@FloatingTriggerService, nowElapsed, nowWall)
                        ?.protectedUntilElapsedMs ?: 0L
                    val planned = GiftQueuePlanner.planQueue(
                        rooms = currentRooms,
                        settings = currentSettings,
                        nowElapsed = nowElapsed,
                        nowWall = nowWall,
                        activeProtectedUntilElapsed = protectedUntil,
                    )
                    val hasDue = planned.any { it.alarmAtElapsed <= nowElapsed }
                    if (hasDue) {
                        GiftAlarmReceiver.triggerDueAlarms(
                            context = this@FloatingTriggerService,
                            source = "floating_ticker",
                            toleranceMs = 0L,
                        )
                    }
                    val nextFuture = planned.firstOrNull { it.alarmAtElapsed > nowElapsed }
                    nextDueTriggerDelayMs = when {
                        hasDue -> FloatingTickerPolicy.MIN_EVENT_WAKE_MS
                        nextFuture != null -> (nextFuture.alarmAtElapsed - nowElapsed + 40L).coerceAtLeast(40L)
                        else -> null
                    }
                }

                // Run Loop Patrol coordinator BEFORE AFK auto-lock so newly settled loop rooms
                // seamlessly enter the patrol queue without a 1-tick auto-lock race!
                val patrolState = LoopPatrolCoordinator.onTick(this@FloatingTriggerService)
                currentPatrolState = patrolState
                lastScheduledPatrolKey = patrolState.toScheduleKey()
                syncPatrolCapsuleUi()
                syncLoopPatrolAfkOverlay(nowElapsed, nowWall)

                val nextPatrolWakeDelayMs = computeNextPatrolWakeDelayMs(
                    rooms = currentRooms,
                    settings = currentSettings,
                    patrolState = patrolState,
                    nowElapsed = nowElapsed,
                    nowWall = nowWall,
                )
                val nextPreDrawWakeDelayMs = if (manualAfkStandbyArmed) {
                    val activeProtection = JumpProtectionStore.getActiveProtection(
                        this@FloatingTriggerService,
                        nowElapsed,
                        nowWall,
                    )
                    AfkPatrolPausePolicy.nextImminentDrawTransitionDelayMs(
                        rooms = currentRooms,
                        allPaused = currentSettings.allPaused,
                        nowElapsed = nowElapsed,
                        nowWall = nowWall,
                        activeProtection = activeProtection,
                    )
                } else {
                    null
                }

                val fastest = sortedQueue.firstOrNull {
                    it.rowState == QueueRowState.ACTIVE_SCHEDULED || it.rowState == QueueRowState.PAUSED
                }
                val afkActiveNow = afkOverlayRoot != null
                var afkRemainingUntilLockMs: Long? = null
                if (afkActiveNow) {
                    afkRemainingUntilLockMs = evaluateAfkAutoLock(nowElapsed, nowWall, patrolState.hasActivePatrolWork)
                    if (afkPeekVisible) {
                        updateAfkHudContent(nowElapsed, nowWall)
                    }
                }

                val hasTransient = state is MonitorSessionState.WaitingManualLink ||
                    state is MonitorSessionState.Scanning ||
                    state is MonitorSessionState.AutoFetchingLink ||
                    state is MonitorSessionState.QuickSaved

                FloatingTickerPolicy.computeNextDelayMs(
                    powerSavingMode = powerSaving,
                    afkOverlayActive = afkActiveNow,
                    afkPeekVisible = afkPeekVisible,
                    afkAutoLockPending = afkLockPending,
                    afkRemainingUntilLockMs = afkRemainingUntilLockMs,
                    isEdgeTucked = isEdgeTucked,
                    hasActiveCountdown = fastest != null,
                    fastestRemainingMs = fastest?.remainingMillis,
                    nextDueTriggerDelayMs = nextDueTriggerDelayMs,
                    hasTransientSession = hasTransient,
                    isRoomListOrSubOrbOpen = roomListDialog != null || subOrbOverlayRoot != null,
                    hasActivePatrol = patrolState.hasActivePatrolWork || manualAfkStandbyArmed,
                    nextPatrolWakeDelayMs = nextPatrolWakeDelayMs,
                    nextPreDrawWakeDelayMs = nextPreDrawWakeDelayMs,
                )
            } finally {
                inTickerRun = false
            }
            if (nextDelay > 0L) {
                handler.postDelayed(this, nextDelay)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        activeInstance = this
        windowManager = getSystemService(WindowManager::class.java)
        val repo = GiftBagRepository.getInstance(this)
        repo.applyDailyAutoExpireIfNeeded()
        currentSettings = repo.getSettings()
        currentRooms = repo.getRoomsSnapshot()
        orbSizePx = dp(ORB_SIZE_DP)
        lastAppliedDarkTheme = isDarkOverlay()
        lastAppliedPowerSaving = currentSettings.powerSavingModeEnabled

        if (currentSettings.floatingTriggerEnabled) {
            buildAndAttachOrb()
            recomputeQueueAndRender(SystemClock.elapsedRealtime(), System.currentTimeMillis(), forceRoomListRefresh = true)
            restartTicker()
            scheduleAutoHide()
        } else if (currentSettings.loopPatrolEnabled) {
            restartTicker()
        }

        serviceScope.launch {
            LoopPatrolCoordinator.state.collectLatest { patrol ->
                val newKey = patrol.toScheduleKey()
                val structuralChange = newKey != lastScheduledPatrolKey
                currentPatrolState = patrol
                lastScheduledPatrolKey = newKey
                syncPatrolCapsuleUi()
                syncLoopPatrolAfkOverlay(SystemClock.elapsedRealtime())
                if (afkOverlayRoot != null && afkPeekVisible) {
                    updateAfkHudContent(SystemClock.elapsedRealtime(), System.currentTimeMillis())
                }
                // Only restart ticker on structural/phase transitions outside tickerRunnable so
                // waitRemainingMs updates from tickerRunnable NEVER cause a 0ms main-thread spin!
                if (structuralChange && !inTickerRun) {
                    restartTicker()
                }
            }
        }

        serviceScope.launch {
            MonitorSessionBus.state.collectLatest { state ->
                currentState = state
                syncLoopPatrolAfkOverlay(SystemClock.elapsedRealtime())
                updateSpinAnimation(state)
                if (state is MonitorSessionState.Scanning ||
                    state is MonitorSessionState.AutoFetchingLink ||
                    state is MonitorSessionState.WaitingManualLink ||
                    state is MonitorSessionState.QuickSaved ||
                    state is MonitorSessionState.Error
                ) {
                    wakeOrbFromEdge(animate = true)
                }
                recomputeQueueAndRender(SystemClock.elapsedRealtime(), System.currentTimeMillis(), forceRoomListRefresh = false)
                if (!inTickerRun) restartTicker()
            }
        }
        serviceScope.launch {
            repo.roomsFlow.collectLatest { rooms ->
                currentRooms = rooms
                recomputeQueueAndRender(SystemClock.elapsedRealtime(), System.currentTimeMillis(), forceRoomListRefresh = true)
                if (!inTickerRun) restartTicker()
            }
        }
        serviceScope.launch {
            repo.settingsFlow.collectLatest { settings ->
                val prevAutoHide = currentSettings.floatingOrbConfig.autoHideOption
                val prevLoopEnabled = currentSettings.loopPatrolEnabled
                currentSettings = settings
                if (!settings.loopPatrolEnabled || (settings.loopPatrolEnabled && !prevLoopEnabled)) {
                    afkAutoSuppressedForLoopSession = false
                }
                val darkNow = isDarkOverlay()
                val powerSavingNow = settings.powerSavingModeEnabled
                if (settings.floatingTriggerEnabled && orbDialog == null) {
                    buildAndAttachOrb()
                    scheduleAutoHide()
                } else if (!settings.floatingTriggerEnabled && orbDialog != null) {
                    detachOrbOnly()
                }
                if (darkNow != lastAppliedDarkTheme || powerSavingNow != lastAppliedPowerSaving) {
                    lastAppliedDarkTheme = darkNow
                    lastAppliedPowerSaving = powerSavingNow
                    applyOrbGlassTheme(darkNow)
                    updateSpinAnimation(currentState)
                    if (roomListDialog != null) {
                        dismissRoomListGlassOverlay(scheduleHide = false)
                        showRoomListGlassOverlay()
                    }
                    if (patrolCapsuleDialog != null) {
                        dismissPatrolCapsule()
                        syncPatrolCapsuleUi()
                    }
                }
                if (settings.floatingOrbConfig.autoHideOption != prevAutoHide) {
                    scheduleAutoHide()
                }
                recomputeQueueAndRender(SystemClock.elapsedRealtime(), System.currentTimeMillis(), forceRoomListRefresh = true)
                if (!inTickerRun) restartTicker()
                if (!settings.floatingTriggerEnabled &&
                    !settings.loopPatrolEnabled &&
                    alertBannerDialog == null &&
                    roiOverlayContainer == null &&
                    afkOverlayRoot == null
                ) {
                    stopSelf()
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val darkNow = isDarkOverlay()
        if (darkNow != lastAppliedDarkTheme) {
            lastAppliedDarkTheme = darkNow
            applyOrbGlassTheme(darkNow)
            if (roomListDialog != null) {
                dismissRoomListGlassOverlay(scheduleHide = false)
                showRoomListGlassOverlay()
            }
            if (patrolCapsuleDialog != null) {
                dismissPatrolCapsule()
                syncPatrolCapsuleUi()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_OPEN_ROI_EDITOR -> {
                handler.post { showRoiEditorOverlay() }
            }
            ACTION_REASSERT_AFK -> {
                handler.post { scheduleAfkReassertBurst() }
            }
            ACTION_PATROL_STATE_CHANGED -> {
                handler.post { applyPatrolStateFromExternal() }
            }
            ACTION_SHOW_ALERT_BANNER -> {
                val title = intent.getStringExtra(EXTRA_ALERT_TITLE).orEmpty()
                val subtitle = intent.getStringExtra(EXTRA_ALERT_SUBTITLE).orEmpty()
                val jumpUrl = intent.getStringExtra(EXTRA_ALERT_URL)
                if (title.isNotBlank()) {
                    handler.post { enqueueAlertBanner(AlertToastItem(title, subtitle, jumpUrl)) }
                }
            }
            else -> {
                if (currentSettings.floatingTriggerEnabled && orbDialog == null) {
                    buildAndAttachOrb()
                    recomputeQueueAndRender(
                        SystemClock.elapsedRealtime(),
                        System.currentTimeMillis(),
                        forceRoomListRefresh = true,
                    )
                    restartTicker()
                    scheduleAutoHide()
                } else if (currentSettings.loopPatrolEnabled) {
                    restartTicker()
                }
            }
        }
        return if (currentSettings.floatingTriggerEnabled || currentSettings.loopPatrolEnabled) {
            START_STICKY
        } else {
            START_NOT_STICKY
        }
    }

    private fun applyPatrolStateFromExternal() {
        val patrol = LoopPatrolCoordinator.state.value
        currentPatrolState = patrol
        lastScheduledPatrolKey = patrol.toScheduleKey()
        syncPatrolCapsuleUi()
        syncLoopPatrolAfkOverlay(SystemClock.elapsedRealtime())
        if (!inTickerRun) restartTicker()
    }

    /**
     * AFK pure-black is MANUAL ONLY (entered solely by tapping the orb's 「息屏」 sub-orb; never auto-entered).
     * It is temporarily lifted during active loop participation, during imminent lottery draws
     * (starting 2 seconds before draw through post-draw settlement), or permanently exited while a
     * manual capture session is running so screenshots and draw waiting happen on a bright screen.
     * Must be called on main thread.
     */
    private fun syncLoopPatrolAfkOverlay(
        nowElapsed: Long,
        nowWall: Long = System.currentTimeMillis(),
        skipInitialPeekOnReengage: Boolean = false,
    ) {
        // Manual capture session always wins: bright screen while collecting/scanning, and exits
        // manual 息屏 standby until the user taps 「息屏」 again.
        val manualSessionActive = currentState !is MonitorSessionState.Idle ||
            MonitorSessionBus.state.value !is MonitorSessionState.Idle ||
            AccessibilityQuickCaptureRunner.isRunning()
        if (manualSessionActive) {
            manualAfkStandbyArmed = false
            isAfkStandbyArmed = false
            if (afkOverlayRoot != null) {
                dismissAfkOverlay(restoreOrb = true)
                android.util.Log.i("TychePatrol", "Manual AFK dismissed for manual capture session")
            }
            ensureOrbVisibleWhenScreenOn()
            return
        }

        if (manualAfkStandbyArmed && !currentSettings.loopPatrolEnabled) {
            val lockEval = AfkAutoLockPolicy.evaluate(
                wasArmed = afkAutoLockArmed,
                previousLatestDrawElapsed = afkLatestDrawElapsedMs,
                rooms = currentRooms,
                nowElapsed = nowElapsed,
                nowWall = nowWall,
                hasActivePatrolWork = currentPatrolState.hasActivePatrolWork,
            )
            afkAutoLockArmed = lockEval.armed
            if (lockEval.latestFinishElapsedMs > AfkAutoLockPolicy.POST_DRAW_LOCK_BUFFER_MS) {
                afkLatestDrawElapsedMs = lockEval.latestFinishElapsedMs - AfkAutoLockPolicy.POST_DRAW_LOCK_BUFFER_MS
            }
        }

        val keepBrightForLoopWork = AfkPatrolPausePolicy.shouldKeepBrightForLoopWork(
            loopPatrolEnabled = currentSettings.loopPatrolEnabled,
            phase = currentPatrolState.phase,
            activeRoomId = currentPatrolState.activeRoomId,
            pendingCount = currentPatrolState.pendingCount,
        )
        val activeProtection = JumpProtectionStore.getActiveProtection(this, nowElapsed, nowWall)
        val keepBrightForImminentDraw = AfkPatrolPausePolicy.shouldKeepBrightForImminentDraw(
            rooms = currentRooms,
            allPaused = currentSettings.allPaused,
            nowElapsed = nowElapsed,
            nowWall = nowWall,
            activeProtection = activeProtection,
        )

        // Pure-black screen can ONLY exist under a manual 息屏 session with no loop work / pending queue
        // and no imminent lottery draw within the pre-draw brighten window.
        val wantBlack = manualAfkStandbyArmed && !keepBrightForLoopWork && !keepBrightForImminentDraw
        if (wantBlack) {
            if (afkOverlayRoot == null) {
                if (!Settings.canDrawOverlays(this)) return
                val lockDueNow = !currentSettings.loopPatrolEnabled && AfkAutoLockPolicy.evaluate(
                    wasArmed = afkAutoLockArmed,
                    previousLatestDrawElapsed = afkLatestDrawElapsedMs,
                    rooms = currentRooms,
                    nowElapsed = nowElapsed,
                    nowWall = nowWall,
                    hasActivePatrolWork = currentPatrolState.hasActivePatrolWork,
                ).shouldLockNow
                showAfkBlackScreenOverlay(skipInitialPeek = lockDueNow || skipInitialPeekOnReengage)
                android.util.Log.i(
                    "TychePatrol",
                    "Manual AFK pure-black engaged/resumed (standby armed, a11yOverlay=$afkOverlayUsesAccessibility, phase=${currentPatrolState.phase}, pending=${currentPatrolState.pendingCount})",
                )
            } else {
                syncAfkOverlayTransparency()
            }
            syncPatrolCapsuleUi()
            return
        }

        // Otherwise always stay bright: never auto-cover black when user hasn't manually armed 息屏.
        if (afkOverlayRoot != null) {
            dismissAfkOverlay(restoreOrb = true, preserveManualStandby = manualAfkStandbyArmed)
            android.util.Log.i(
                "TychePatrol",
                "Manual AFK lifted for bright state (armed=$manualAfkStandbyArmed, imminentDraw=$keepBrightForImminentDraw, phase=${currentPatrolState.phase}, pending=${currentPatrolState.pendingCount})",
            )
        }
        ensureOrbVisibleWhenScreenOn()
        syncPatrolCapsuleUi()
    }

    private fun ensureOrbVisibleWhenScreenOn() {
        if (afkOverlayRoot == null &&
            currentSettings.floatingTriggerEnabled &&
            orbDialog != null &&
            roiOverlayContainer == null &&
            subOrbOverlayRoot == null &&
            roomListDialog == null
        ) {
            // Restores VISIBLE if an AFK cycle previously hid the orb; also prevents 'orb disappeared after draw'.
            setOrbVisible(true)
        }
    }

    private fun isDarkOverlay(): Boolean = when (currentSettings.themeMode) {
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
        AppThemeMode.SYSTEM ->
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    private fun isCrossWindowBlurAvailable(): Boolean =
        !currentSettings.powerSavingModeEnabled &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { windowManager?.isCrossWindowBlurEnabled == true }.getOrDefault(false)

    private fun canAutoTuck(): Boolean =
        currentSettings.floatingOrbConfig.autoHideOption.delayMs != null &&
            subOrbOverlayRoot == null &&
            roomListDialog == null &&
            roiOverlayContainer == null &&
            afkOverlayRoot == null &&
            currentState !is MonitorSessionState.Scanning &&
            currentState !is MonitorSessionState.AutoFetchingLink &&
            currentState !is MonitorSessionState.WaitingManualLink

    private fun scheduleAutoHide() {
        handler.removeCallbacks(autoHideRunnable)
        val delayMs = currentSettings.floatingOrbConfig.autoHideOption.delayMs
        if (delayMs == null) {
            if (isEdgeTucked) wakeOrbFromEdge(animate = true)
            return
        }
        if (canAutoTuck()) {
            handler.postDelayed(autoHideRunnable, delayMs)
        }
    }

    private fun cancelAutoHide() {
        handler.removeCallbacks(autoHideRunnable)
    }

    private fun restartTicker() {
        handler.removeCallbacks(tickerRunnable)
        handler.post(tickerRunnable)
    }

    private fun recomputeQueueAndRender(
        nowElapsed: Long,
        nowWall: Long,
        forceRoomListRefresh: Boolean,
    ) {
        sortedQueue = QueueDisplayHelper.buildSortedItems(
            rooms = currentRooms,
            defaultLeadSeconds = currentSettings.defaultLeadSeconds,
            allPaused = currentSettings.allPaused,
            nowElapsed = nowElapsed,
            nowWall = nowWall,
        )
        val fastest = sortedQueue.firstOrNull {
            it.rowState == QueueRowState.ACTIVE_SCHEDULED || it.rowState == QueueRowState.PAUSED
        }
        val rawDisplay = FloatingOrbLogic.computeDialDisplay(
            sessionState = currentState,
            fastestRemainingMs = fastest?.remainingMillis,
            nowElapsed = nowElapsed,
            powerSavingMode = currentSettings.powerSavingModeEnabled,
        )
        val dialDisplay = if (fastest?.rowState == QueueRowState.PAUSED &&
            rawDisplay.hasActiveCountdown &&
            currentState is MonitorSessionState.Idle
        ) {
            rawDisplay.copy(tone = OrbTone.AMBER)
        } else {
            rawDisplay
        }
        orbView?.updateDisplay(dialDisplay)
        updateSubOrbContent(fastest)

        if (roomListDialog != null) {
            // Update room list rows in-place at 1Hz (or immediately on structural change) -> ZERO flicker!
            val currentIds = sortedQueue.map { it.entry.room.id }
            val structureChanged = currentIds != lastRenderedRoomIds || lastRenderedListDark != isDarkOverlay()
            if (forceRoomListRefresh || structureChanged || nowElapsed - lastRoomListTickMs >= 950L) {
                lastRoomListTickMs = nowElapsed
                updateRoomListInPlace()
            }
        }
    }

    private fun updateSpinAnimation(state: MonitorSessionState) {
        val shouldSpin = !currentSettings.powerSavingModeEnabled &&
            (state is MonitorSessionState.Scanning || state is MonitorSessionState.AutoFetchingLink)
        if (shouldSpin) {
            if (spinAnimator?.isRunning != true) {
                spinAnimator?.cancel()
                spinAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
                    duration = 1200L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener { anim ->
                        orbView?.setIndeterminateAngle(anim.animatedValue as Float)
                    }
                    start()
                }
            }
        } else {
            spinAnimator?.cancel()
            spinAnimator = null
            orbView?.setIndeterminateAngle(null)
        }
    }

    /**
     * Creates a floating TYPE_APPLICATION_OVERLAY Dialog with Android 12+ per-window
     * `Window.setBackgroundBlurRadius` clipped strictly to the rounded/oval glass drawable.
     * Zero full-screen blur!
     */
    private fun createGlassDialog(
        widthPx: Int,
        heightPx: Int,
        xPx: Int,
        yPx: Int,
        gravity: Int,
        cornerRadiusPx: Float,
        isOval: Boolean,
        blurRadiusDp: Int,
        extraFlags: Int,
        contentView: View,
    ): Dialog {
        val themed = ContextThemeWrapper(this, android.R.style.Theme_Translucent_NoTitleBar)
        val dialog = Dialog(themed)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(false)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setContentView(contentView)

        val win = dialog.window
        if (win != null) {
            win.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            win.setDimAmount(0f)
            win.setWindowAnimations(0)
            val blurActive = isCrossWindowBlurAvailable() && blurRadiusDp > 0
            win.setBackgroundDrawable(makeGlassWindowDrawable(isOval, cornerRadiusPx, isDarkOverlay(), blurActive))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                win.setBackgroundBlurRadius(if (blurActive) dp(blurRadiusDp) else 0)
            }
            val attrs = win.attributes
            attrs.width = widthPx
            attrs.height = heightPx
            attrs.gravity = gravity
            attrs.x = xPx
            attrs.y = yPx
            attrs.format = PixelFormat.TRANSLUCENT
            attrs.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                extraFlags
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                attrs.fitInsetsTypes = 0
                attrs.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            win.attributes = attrs
        }
        return dialog
    }

    private fun makeGlassWindowDrawable(
        isOval: Boolean,
        cornerRadiusPx: Float,
        isDark: Boolean,
        blurActive: Boolean,
    ): GradientDrawable {
        // Sheer luminous soft-light pearlescent tint (NOT thick cloudy frosted white)
        val colors = when {
            isDark && blurActive -> intArrayOf(
                Color.parseColor("#782A3142"),
                Color.parseColor("#5C171C27"),
                Color.parseColor("#6B222938"),
            )
            isDark -> intArrayOf(
                Color.parseColor("#E8202634"),
                Color.parseColor("#DF141822"),
                Color.parseColor("#E41B202C"),
            )
            blurActive -> intArrayOf(
                Color.parseColor("#84FFFFFF"),
                Color.parseColor("#64F5F8FF"),
                Color.parseColor("#76FFFFFF"),
            )
            else -> intArrayOf(
                Color.parseColor("#EEFFFFFF"),
                Color.parseColor("#E2F4F7FC"),
                Color.parseColor("#EAFFFFFF"),
            )
        }
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors).apply {
            shape = if (isOval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
            if (!isOval) cornerRadius = cornerRadiusPx
        }
    }

    private fun applyOrbGlassTheme(isDark: Boolean) {
        val powerSaving = currentSettings.powerSavingModeEnabled
        val blurActive = isCrossWindowBlurAvailable()
        orbView?.setDarkTheme(isDark)
        orbView?.setPowerSavingMode(powerSaving)
        orbDialog?.window?.let { win ->
            win.setBackgroundDrawable(
                makeGlassWindowDrawable(
                    isOval = true,
                    cornerRadiusPx = 0f,
                    isDark = isDark,
                    blurActive = blurActive,
                ),
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                win.setBackgroundBlurRadius(if (blurActive) dp(10) else 0)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildAndAttachOrb() {
        val dm = resources.displayMetrics
        val view = OrbDialView(this).apply {
            setDarkTheme(isDarkOverlay())
            setPowerSavingMode(currentSettings.powerSavingModeEnabled)
        }
        orbX = dm.widthPixels - orbSizePx - dp(EDGE_MARGIN_DP)
        orbY = (dm.heightPixels * 0.42f).toInt()

        val dialog = createGlassDialog(
            widthPx = orbSizePx,
            heightPx = orbSizePx,
            xPx = orbX,
            yPx = orbY,
            gravity = Gravity.TOP or Gravity.START,
            cornerRadiusPx = 0f,
            isOval = true,
            blurRadiusDp = 10,
            extraFlags = WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            contentView = view,
        )

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val swipeThreshold = dp(SWIPE_THRESHOLD_DP).toFloat()
        var downRawX = 0f
        var downRawY = 0f
        var initialX = 0
        var initialY = 0
        var moved = false
        var draggingPosition = false
        var swipingShortcut = false

        val longPressMoveRunnable = Runnable {
            if (!moved && !swipingShortcut && currentSettings.floatingOrbConfig.gesturesEnabled) {
                draggingPosition = true
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                wakeOrbFromEdge(animate = false)
                initialX = orbX
                initialY = orbY
                view.animate().scaleX(1.08f).scaleY(1.08f).setDuration(120L).start()
            }
        }

        view.setOnTouchListener { _, event ->
            val gesturesOn = currentSettings.floatingOrbConfig.gesturesEnabled
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelAutoHide()
                    edgeAnimator?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    initialX = orbX
                    initialY = orbY
                    moved = false
                    draggingPosition = false
                    swipingShortcut = false
                    lastPreviewDirection = OrbSwipeDirection.NONE
                    handler.removeCallbacks(longPressMoveRunnable)
                    if (gesturesOn) {
                        handler.postDelayed(longPressMoveRunnable, LONG_PRESS_MOVE_MS)
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!moved && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        moved = true
                        handler.removeCallbacks(longPressMoveRunnable)
                        if (gesturesOn && !draggingPosition) {
                            swipingShortcut = true
                        } else if (!gesturesOn) {
                            draggingPosition = true
                            wakeOrbFromEdge(animate = false)
                            initialX = orbX
                            initialY = orbY
                        }
                    }

                    if (draggingPosition) {
                        val maxX = dm.widthPixels - orbSizePx
                        orbX = (initialX + dx.toInt()).coerceIn(0, maxX)
                        orbY = (initialY + dy.toInt()).coerceIn(dp(48), dm.heightPixels - dp(120))
                        updateOrbWindow(x = orbX, y = orbY, alpha = 1f)
                    } else if (swipingShortcut) {
                        val maxNudge = dp(9)
                        val nudgeX = (dx * 0.2f).roundToInt().coerceIn(-maxNudge, maxNudge)
                        val nudgeY = (dy * 0.2f).roundToInt().coerceIn(-maxNudge, maxNudge)
                        updateOrbWindow(x = initialX + nudgeX, y = initialY + nudgeY, alpha = 1f)

                        val dir = FloatingOrbLogic.detectSwipeDirection(dx, dy, dockedOnRight, swipeThreshold)
                        val action = FloatingOrbLogic.resolveShortcutAction(dir, currentSettings.floatingOrbConfig)
                        if (dir != lastPreviewDirection) {
                            if (dir != OrbSwipeDirection.NONE && action != FloatingShortcutAction.NONE) {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            lastPreviewDirection = dir
                        }
                        if (dir != OrbSwipeDirection.NONE) {
                            showOrUpdateGesturePreview(dir, action)
                        } else {
                            hideGesturePreview()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPressMoveRunnable)
                    val isUp = event.actionMasked == MotionEvent.ACTION_UP
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    view.animate().scaleX(1f).scaleY(1f).setDuration(130L).start()
                    hideGesturePreview()

                    when {
                        draggingPosition -> {
                            val center = orbX + orbSizePx / 2
                            dockedOnRight = center >= dm.widthPixels / 2
                            animateOrbX(targetX = dockedAwakeX(dm.widthPixels), targetAlpha = 1f)
                            isEdgeTucked = false
                            scheduleAutoHide()
                        }
                        swipingShortcut && isUp -> {
                            updateOrbWindow(x = initialX, y = initialY, alpha = if (isEdgeTucked) 0.65f else 1f)
                            val dir = FloatingOrbLogic.detectSwipeDirection(dx, dy, dockedOnRight, swipeThreshold)
                            val action = FloatingOrbLogic.resolveShortcutAction(dir, currentSettings.floatingOrbConfig)
                            if (action != FloatingShortcutAction.NONE) {
                                executeShortcutAction(action)
                            } else {
                                scheduleAutoHide()
                            }
                        }
                        !moved && isUp -> {
                            onMainOrbTapped()
                        }
                        else -> {
                            updateOrbWindow(x = orbX, y = orbY, alpha = if (isEdgeTucked) 0.65f else 1f)
                            scheduleAutoHide()
                        }
                    }
                    draggingPosition = false
                    swipingShortcut = false
                    lastPreviewDirection = OrbSwipeDirection.NONE
                    true
                }
                else -> false
            }
        }

        orbView = view
        orbDialog = dialog
        runCatching { dialog.show() }
    }

    private fun updateOrbWindow(x: Int, y: Int, alpha: Float) {
        val win = orbDialog?.window ?: return
        val attrs = win.attributes
        attrs.x = x
        attrs.y = y
        attrs.alpha = alpha
        runCatching { win.attributes = attrs }
    }

    private fun setOrbVisible(visible: Boolean) {
        val dlg = orbDialog ?: return
        val win = dlg.window ?: return
        val decor = win.decorView
        val view = orbView
        if (visible) {
            val wasHidden = decor.visibility != View.VISIBLE
            decor.visibility = View.VISIBLE
            if (wasHidden && view != null) {
                view.animate().cancel()
                if (currentSettings.powerSavingModeEnabled) {
                    view.alpha = 1f
                    view.scaleX = 1f
                    view.scaleY = 1f
                } else {
                    view.alpha = 0f
                    view.scaleX = 0.84f
                    view.scaleY = 0.84f
                    view.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(190L)
                        .setInterpolator(smoothOutInterpolator)
                        .start()
                }
            }
        } else {
            view?.animate()?.cancel()
            decor.visibility = View.INVISIBLE
        }
    }

    private fun dockedAwakeX(screenWidth: Int): Int =
        if (dockedOnRight) screenWidth - orbSizePx - dp(EDGE_MARGIN_DP) else dp(EDGE_MARGIN_DP)

    private fun dockedTuckedX(screenWidth: Int): Int =
        if (dockedOnRight) screenWidth - (orbSizePx * 0.54f).toInt() else -(orbSizePx * 0.46f).toInt()

    private fun wakeOrbFromEdge(animate: Boolean) {
        val dm = resources.displayMetrics
        val targetX = dockedAwakeX(dm.widthPixels)
        val wasTucked = isEdgeTucked
        isEdgeTucked = false
        edgeAnimator?.cancel()
        if (animate && !currentSettings.powerSavingModeEnabled) {
            animateOrbX(targetX = targetX, targetAlpha = 1f, targetScale = 1f, durationMs = 230L)
        } else {
            orbX = targetX
            orbView?.scaleX = 1f
            orbView?.scaleY = 1f
            updateOrbWindow(x = orbX, y = orbY, alpha = 1f)
        }
        if (wasTucked) restartTicker()
    }

    private fun tuckOrbToEdge(animate: Boolean) {
        val dm = resources.displayMetrics
        val targetX = dockedTuckedX(dm.widthPixels)
        val wasTucked = isEdgeTucked
        isEdgeTucked = true
        edgeAnimator?.cancel()
        if (animate && !currentSettings.powerSavingModeEnabled) {
            animateOrbX(targetX = targetX, targetAlpha = 0.65f, targetScale = 0.93f, durationMs = 290L)
        } else {
            orbX = targetX
            orbView?.scaleX = 0.93f
            orbView?.scaleY = 0.93f
            updateOrbWindow(x = orbX, y = orbY, alpha = 0.65f)
        }
        if (!wasTucked) restartTicker()
    }

    private fun animateOrbX(
        targetX: Int,
        targetAlpha: Float,
        targetScale: Float = 1f,
        durationMs: Long = 250L,
    ) {
        val win = orbDialog?.window ?: return
        val view = orbView
        val startX = orbX
        val startAlpha = win.attributes.alpha
        val startScale = view?.scaleX ?: 1f
        edgeAnimator?.cancel()
        edgeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = smoothOutInterpolator
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                orbX = (startX + (targetX - startX) * f).roundToInt()
                val a = startAlpha + (targetAlpha - startAlpha) * f
                val s = startScale + (targetScale - startScale) * f
                view?.scaleX = s
                view?.scaleY = s
                updateOrbWindow(x = orbX, y = orbY, alpha = a)
            }
            start()
        }
    }

    private fun showOrUpdateGesturePreview(
        dir: OrbSwipeDirection,
        action: FloatingShortcutAction,
    ) {
        val dm = resources.displayMetrics
        val isDark = isDarkOverlay()
        val arrow = when (dir) {
            OrbSwipeDirection.UP -> "↑"
            OrbSwipeDirection.DOWN -> "↓"
            OrbSwipeDirection.INWARD -> if (dockedOnRight) "←" else "→"
            OrbSwipeDirection.NONE -> ""
        }
        val text = if (action == FloatingShortcutAction.NONE) {
            "$arrow 未绑定"
        } else {
            "$arrow 松手：${action.label}"
        }
        val fgColor = when {
            action == FloatingShortcutAction.NONE && isDark -> Color.parseColor("#A0AAB8")
            action == FloatingShortcutAction.NONE -> Color.parseColor("#6B7280")
            isDark -> Color.WHITE
            else -> Color.parseColor("#14171F")
        }

        val view = gesturePreviewView ?: TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            includeFontPadding = false
            gesturePreviewView = this
        }
        view.text = text
        view.setTextColor(fgColor)
        view.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(18).toFloat()
            setColor(Color.TRANSPARENT)
            setStroke(
                dp(1),
                if (isDark) Color.parseColor("#55FFFFFF") else Color.parseColor("#D8FFFFFF"),
            )
        }
        view.measure(
            View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST),
        )
        val pw = view.measuredWidth
        val ph = view.measuredHeight
        val px = if (dockedOnRight) {
            (dockedAwakeX(dm.widthPixels) - pw - dp(12)).coerceAtLeast(dp(12))
        } else {
            (dockedAwakeX(dm.widthPixels) + orbSizePx + dp(12)).coerceAtMost(dm.widthPixels - pw - dp(12))
        }
        val py = (orbY + orbSizePx / 2 - ph / 2).coerceIn(dp(48), dm.heightPixels - ph - dp(48))

        val existing = gesturePreviewDialog
        if (existing == null) {
            val dlg = createGlassDialog(
                widthPx = pw,
                heightPx = ph,
                xPx = px,
                yPx = py,
                gravity = Gravity.TOP or Gravity.START,
                cornerRadiusPx = dp(18).toFloat(),
                isOval = false,
                blurRadiusDp = 10,
                extraFlags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                contentView = view,
            )
            gesturePreviewDialog = dlg
            runCatching { dlg.show() }
        } else {
            val win = existing.window ?: return
            val attrs = win.attributes
            attrs.width = pw
            attrs.height = ph
            attrs.x = px
            attrs.y = py
            runCatching { win.attributes = attrs }
        }
    }

    private fun hideGesturePreview() {
        val dlg = gesturePreviewDialog ?: return
        runCatching { dlg.dismiss() }
        gesturePreviewDialog = null
        gesturePreviewView = null
    }

    private fun executeShortcutAction(action: FloatingShortcutAction) {
        when (action) {
            FloatingShortcutAction.NONE -> scheduleAutoHide()
            FloatingShortcutAction.CAPTURE -> {
                wakeOrbFromEdge(animate = true)
                triggerCaptureOrStopOrClipboard()
            }
            FloatingShortcutAction.JUMP_FASTEST -> {
                jumpToFastestRoom()
                scheduleAutoHide()
            }
            FloatingShortcutAction.SHOW_ROOM_LIST -> {
                wakeOrbFromEdge(animate = false)
                showRoomListGlassOverlay()
            }
            FloatingShortcutAction.EDIT_OCR_ROI -> {
                showRoiEditorOverlay()
            }
        }
    }

    private fun onMainOrbTapped() {
        when (currentState) {
            is MonitorSessionState.Scanning,
            is MonitorSessionState.AutoFetchingLink,
            -> {
                AccessibilityQuickCaptureRunner.stop()
                startService(ScreenCaptureService.stopIntent(this))
                scheduleAutoHide()
            }
            is MonitorSessionState.WaitingManualLink -> {
                startActivity(ClipboardBridgeActivity.startIntent(this, fromAutoFetch = false))
            }
            else -> {
                // Smoothly glide orb out from edge while morphing into × and opening sub-orbs
                wakeOrbFromEdge(animate = true)
                showSubOrbMenu()
            }
        }
    }

    private fun triggerCaptureOrStopOrClipboard() {
        // Manual capture must never run behind AFK black overlay: lift it synchronously BEFORE capture starts.
        if (afkOverlayRoot != null) {
            dismissAfkOverlay(restoreOrb = true)
        }
        when (currentState) {
            is MonitorSessionState.Scanning,
            is MonitorSessionState.AutoFetchingLink,
            -> {
                AccessibilityQuickCaptureRunner.stop()
                startService(ScreenCaptureService.stopIntent(this))
            }
            is MonitorSessionState.WaitingManualLink ->
                startActivity(ClipboardBridgeActivity.startIntent(this, fromAutoFetch = false))
            else -> {
                val accessibility = GiftAccessibilityService.instance
                if (accessibility != null) {
                    val appContext = applicationContext
                    AccessibilityQuickCaptureRunner.start(
                        context = appContext,
                        accessibility = accessibility,
                        initialDelayMs = 0L,
                        onFallbackToMediaProjection = {
                            runCatching {
                                appContext.startActivity(
                                    CaptureTrampolineActivity.startIntent(appContext, preferAccessibility = false),
                                )
                            }
                        },
                    )
                } else {
                    startActivity(CaptureTrampolineActivity.startIntent(this, preferAccessibility = false))
                }
            }
        }
    }

    private fun jumpToFastestRoom() {
        // Strict guard: NEVER auto-jump when muted or when no room is actively counting down!
        if (currentSettings.allPaused) {
            Toast.makeText(this, "提醒已静默，请在队列中手动跳转", Toast.LENGTH_SHORT).show()
            return
        }
        val fastest = sortedQueue.firstOrNull { it.rowState == QueueRowState.ACTIVE_SCHEDULED }
        if (fastest == null) {
            Toast.makeText(this, "暂无正在倒计时的直播间", Toast.LENGTH_SHORT).show()
            return
        }
        launchDouyin(fastest.entry.room.url)
    }

    private fun launchDouyin(url: String) {
        handleLaunchResult(DouyinLauncher.open(this, url))
    }

    private fun launchDouyinRoom(room: Room) {
        val repo = GiftBagRepository.getInstance(this)
        val latestRoom = if (repo.applyDailyAutoExpireIfNeeded() > 0) {
            repo.getRoom(room.id)?.room ?: room
        } else {
            room
        }
        DouyinLauncher.openRoom(
            context = this,
            room = latestRoom,
            expiredJumpToProfile = currentSettings.expiredJumpToProfileEnabled,
        ) { result ->
            handleLaunchResult(result)
        }
    }

    private fun handleLaunchResult(result: LaunchResult) {
        when (result) {
            LaunchResult.Success -> Unit
            LaunchResult.NotInstalled -> Toast.makeText(this, "未安装抖音客户端", Toast.LENGTH_SHORT).show()
            LaunchResult.InvalidUrl -> Toast.makeText(this, "直播间链接无效", Toast.LENGTH_SHORT).show()
            is LaunchResult.Failed -> Toast.makeText(this, "跳转失败：${result.reason}", Toast.LENGTH_SHORT).show()
        }
    }

    // -------------------------------------------------------------------------
    // 120 FPS Pure-GPU SoftActionWheel Radial Sub-Orbs + In-Place Orb Morph
    // - Reuses the existing blurred orbDialog/orbView (ZERO new hub window, ZERO + detour)
    // - Single lightweight transparent FrameLayout for the 3 sub-orbs (ZERO WindowManager IPC
    //   and ZERO RenderEffect churn per frame -> locked 120fps on RenderThread)
    // -------------------------------------------------------------------------
    private data class SubOrbMotionState(
        val view: SubOrbView,
        val targetX: Int,
        val targetY: Int,
        val sizePx: Int,
        val angleRad: Double,
        var position: Float = 0f,
        var velocity: Float = 0f,
        var opacity: Float = 0f,
        var fromOpacity: Float = 0f,
        var elapsedSec: Float = 0f,
        var delaySec: Float = 0f,
    )

    @SuppressLint("ClickableViewAccessibility")
    private fun showSubOrbMenu() {
        if (roiOverlayContainer != null || afkOverlayRoot != null) return
        if (subOrbOverlayRoot != null) {
            if (!wheelOpened) {
                finishDismissSubOrbMenuImmediately(scheduleHide = false)
            } else {
                return
            }
        }
        dismissRoomListGlassOverlay(scheduleHide = false)
        cancelAutoHide()

        val wm = windowManager ?: return
        val dm = resources.displayMetrics
        val isDark = isDarkOverlay()

        // Measure the existing orb's exact on-screen coordinates (orb stays visible in place!)
        val orbLoc = IntArray(2)
        val decor = orbDialog?.window?.decorView
        if (decor != null) decor.getLocationOnScreen(orbLoc)
        val awakeX = dockedAwakeX(dm.widthPixels)
        val exactOrbY = if (orbLoc[1] > 0) orbLoc[1] else orbY
        val anchorCx = awakeX + orbSizePx / 2f
        val anchorCy = exactOrbY + orbSizePx / 2f
        val clampedCenterY = anchorCy.coerceIn(dp(152).toFloat(), (dm.heightPixels - dp(162)).toFloat())

        wheelAnchorCx = anchorCx
        wheelAnchorCy = clampedCenterY
        wheelDirSign = if (dockedOnRight) -1f else 1f
        wheelOpened = true
        wheelClosingScheduleHide = false
        wheelOrbMorphPos = 0f
        wheelOrbMorphVel = 0f

        // 1) Single lightweight transparent overlay (ZERO full-screen blur, ZERO per-frame WM IPC!)
        // Tapping outside the 5 sub-orbs — including directly over the main orb's × — dismisses cleanly.
        val overlayRoot = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
            setOnClickListener { dismissSubOrbMenu(scheduleHide = true, animate = true) }
        }
        val overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }

        // 2) Add 5 uniform-size (56dp) sub-orbs along a smooth single semicircle arc
        val flatPowerSaving = currentSettings.powerSavingModeEnabled
        val afkOrb = SubOrbView(this, SubOrbKind.AFK, isDark, flatPowerSaving)
        val captureOrb = SubOrbView(this, SubOrbKind.CAPTURE, isDark, flatPowerSaving)
        val fastestOrb = SubOrbView(this, SubOrbKind.FASTEST, isDark, flatPowerSaving)
        val roiOrb = SubOrbView(this, SubOrbKind.ROI, isDark, flatPowerSaving)
        val closeOrb = SubOrbView(this, SubOrbKind.CLOSE, isDark, flatPowerSaving)
        subOrbCaptureView = captureOrb
        subOrbMiddleView = fastestOrb
        updateSubOrbContent(
            sortedQueue.firstOrNull {
                it.rowState == QueueRowState.ACTIVE_SCHEDULED || it.rowState == QueueRowState.PAUSED
            },
        )

        val targetRadiusPx = dp(WHEEL_TARGET_RADIUS_DP).toFloat()
        val uniformSizePx = dp(SUB_ORB_SIZE_DP)
        val entries = listOf(
            Triple(afkOrb, uniformSizePx, -78.0),
            Triple(captureOrb, uniformSizePx, -39.0),
            Triple(fastestOrb, uniformSizePx, 0.0),
            Triple(roiOrb, uniformSizePx, 39.0),
            Triple(closeOrb, uniformSizePx, 78.0),
        )
        subOrbMotionStates.clear()
        entries.forEachIndexed { index, (view, sizePx, angleDeg) ->
            val rad = Math.toRadians(angleDeg)
            val tx = computeSubOrbX(targetRadiusPx, rad, sizePx, dm.widthPixels)
            val ty = computeSubOrbY(targetRadiusPx, rad, sizePx, dm.heightPixels)

            view.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            val lp = FrameLayout.LayoutParams(sizePx, sizePx).apply {
                gravity = Gravity.TOP or Gravity.START
                leftMargin = tx
                topMargin = ty
            }
            overlayRoot.addView(view, lp)

            subOrbMotionStates += SubOrbMotionState(
                view = view,
                targetX = tx,
                targetY = ty,
                sizePx = sizePx,
                angleRad = rad,
                position = 0f,
                velocity = 0f,
                opacity = 0f,
                fromOpacity = 0f,
                elapsedSec = 0f,
                delaySec = index * WHEEL_OPEN_GAP_SEC,
            )
        }

        afkOrb.setOnClickListener {
            if (!wheelOpened) return@setOnClickListener
            dismissSubOrbMenu(scheduleHide = false, animate = false)
            // Enter manual 息屏 standby: covers pure black immediately if idle/no queue/no imminent draw,
            // or keeps bright during ongoing queue/participation/pre-draw window and covers black once clear.
            manualAfkStandbyArmed = true
            isAfkStandbyArmed = true
            syncLoopPatrolAfkOverlay(SystemClock.elapsedRealtime())
            restartTicker()
        }

        captureOrb.setOnClickListener {
            if (!wheelOpened) return@setOnClickListener
            dismissSubOrbMenu(scheduleHide = false, animate = false)
            triggerCaptureOrStopOrClipboard()
        }

        var fastestLongPressed = false
        fastestOrb.setOnTouchListener { _, event ->
            if (!wheelOpened) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    fastestLongPressed = false
                    fastestOrb.animate().scaleX(0.92f).scaleY(0.92f).setDuration(85L).start()
                    val fired = Runnable {
                        fastestLongPressed = true
                        fastestOrb.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        dismissSubOrbMenu(scheduleHide = false, animate = false)
                        showRoomListGlassOverlay()
                    }
                    fastestOrb.tag = fired
                    handler.postDelayed(fired, 380L)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    (fastestOrb.tag as? Runnable)?.let { handler.removeCallbacks(it) }
                    fastestOrb.animate().scaleX(1f).scaleY(1f).setDuration(85L).start()
                    if (!fastestLongPressed && subOrbOverlayRoot != null && wheelOpened) {
                        dismissSubOrbMenu(scheduleHide = false, animate = false)
                        jumpToFastestRoom()
                        scheduleAutoHide()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    (fastestOrb.tag as? Runnable)?.let { handler.removeCallbacks(it) }
                    fastestOrb.animate().scaleX(1f).scaleY(1f).setDuration(85L).start()
                    true
                }
                else -> false
            }
        }

        roiOrb.setOnClickListener {
            if (!wheelOpened) return@setOnClickListener
            dismissSubOrbMenu(scheduleHide = false, animate = false)
            showRoiEditorOverlay()
        }

        closeOrb.setOnClickListener {
            if (!wheelOpened) return@setOnClickListener
            dismissSubOrbMenu(scheduleHide = false, animate = false)
            closeFloatingOrbPermanently()
        }

        if (flatPowerSaving) {
            wheelOrbMorphPos = 1f
            for (st in subOrbMotionStates) {
                st.position = 1f
                st.opacity = 1f
                st.view.setLayerType(View.LAYER_TYPE_NONE, null)
            }
            applySubOrbWheelFrame()
            subOrbOverlayRoot = overlayRoot
            runCatching { wm.addView(overlayRoot, overlayParams) }
        } else {
            applySubOrbWheelFrame()
            subOrbOverlayRoot = overlayRoot
            runCatching { wm.addView(overlayRoot, overlayParams) }
            startSubOrbWheelLoop()
        }
        restartTicker()
    }

    private fun computeSubOrbX(radiusPx: Float, angleRad: Double, sizePx: Int, screenW: Int): Int =
        (wheelAnchorCx + wheelDirSign * (radiusPx * cos(angleRad)).toFloat() - sizePx / 2f)
            .roundToInt()
            .coerceIn(dp(6), screenW - sizePx - dp(6))

    private fun computeSubOrbY(radiusPx: Float, angleRad: Double, sizePx: Int, screenH: Int): Int =
        (wheelAnchorCy + (radiusPx * sin(angleRad)).toFloat() - sizePx / 2f)
            .roundToInt()
            .coerceIn(dp(40), screenH - sizePx - dp(40))

    private fun stepSoftWheelSpring(
        pos: Float,
        vel: Float,
        target: Float,
        dt: Float,
        stiffness: Float,
        damping: Float,
    ): Pair<Float, Float> {
        var p = pos
        var v = vel
        val subDt = dt / 3f
        repeat(3) {
            v += ((target - p) * stiffness - v * damping) * subDt
            p += v * subDt
        }
        if (abs(p - target) < 0.0005f && abs(v) < 0.004f) {
            p = target
            v = 0f
        }
        return p to v
    }

    private fun smoothStep(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return c * c * (3f - 2f * c)
    }

    private fun startSubOrbWheelLoop() {
        stopSubOrbWheelLoop()
        wheelLastFrameNanos = 0L
        val cb = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (subOrbMotionStates.isEmpty()) {
                    wheelFrameCallback = null
                    return
                }
                val dt = if (wheelLastFrameNanos == 0L) {
                    0.016f
                } else {
                    ((frameTimeNanos - wheelLastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.032f)
                }
                wheelLastFrameNanos = frameTimeNanos

                val target = if (wheelOpened) 1f else 0f
                val stiffness = if (wheelOpened) WHEEL_OPEN_STIFFNESS else WHEEL_CLOSE_STIFFNESS
                val damping = if (wheelOpened) WHEEL_OPEN_DAMPING else WHEEL_CLOSE_DAMPING
                val fadeDur = if (wheelOpened) WHEEL_FADE_IN_SEC else WHEEL_FADE_OUT_SEC

                var moving = false
                for (st in subOrbMotionStates) {
                    st.elapsedSec += dt
                    val activeElapsed = st.elapsedSec - st.delaySec
                    if (activeElapsed < 0f) {
                        moving = true
                        continue
                    }
                    val activeDt = min(dt, activeElapsed)
                    val (np, nv) = stepSoftWheelSpring(st.position, st.velocity, target, activeDt, stiffness, damping)
                    st.position = np
                    st.velocity = nv
                    if (np != target || nv != 0f) moving = true

                    st.opacity = st.fromOpacity + (target - st.fromOpacity) * smoothStep(activeElapsed / fadeDur)
                    if (activeElapsed < fadeDur) moving = true
                }

                // Critically damped snappy morph directly inside the main orb (clock/time <-> ×)
                val morphStiffness = if (wheelOpened) 460f else 640f
                val morphDamping = if (wheelOpened) 42f else 50f
                val (mp, mv) = stepSoftWheelSpring(
                    wheelOrbMorphPos,
                    wheelOrbMorphVel,
                    target,
                    dt,
                    morphStiffness,
                    morphDamping,
                )
                wheelOrbMorphPos = mp
                wheelOrbMorphVel = mv
                if (mp != target || mv != 0f) moving = true

                applySubOrbWheelFrame()

                if (moving) {
                    Choreographer.getInstance().postFrameCallback(this)
                } else {
                    wheelFrameCallback = null
                    if (wheelOpened) {
                        for (st in subOrbMotionStates) {
                            st.view.setLayerType(View.LAYER_TYPE_NONE, null)
                        }
                    } else {
                        finishDismissSubOrbMenuImmediately(scheduleHide = wheelClosingScheduleHide)
                    }
                }
            }
        }
        wheelFrameCallback = cb
        Choreographer.getInstance().postFrameCallback(cb)
    }

    private fun stopSubOrbWheelLoop() {
        wheelFrameCallback?.let { Choreographer.getInstance().removeFrameCallback(it) }
        wheelFrameCallback = null
        wheelLastFrameNanos = 0L
    }

    private fun applySubOrbWheelFrame() {
        val dm = resources.displayMetrics
        val fromRadiusPx = dp(WHEEL_FROM_RADIUS_DP).toFloat()
        val targetRadiusPx = dp(WHEEL_TARGET_RADIUS_DP).toFloat()

        orbView?.setCloseMorph(wheelOrbMorphPos)

        for (st in subOrbMotionStates) {
            val radiusPx = fromRadiusPx - (fromRadiusPx - targetRadiusPx) * st.position
            val curX = computeSubOrbX(radiusPx, st.angleRad, st.sizePx, dm.widthPixels)
            val curY = computeSubOrbY(radiusPx, st.angleRad, st.sizePx, dm.heightPixels)
            val alpha = st.opacity.coerceIn(0f, 1f)
            val scale = (0.82f + 0.18f * st.position).coerceIn(0.75f, 1.06f)

            st.view.translationX = (curX - st.targetX).toFloat()
            st.view.translationY = (curY - st.targetY).toFloat()
            st.view.alpha = alpha
            st.view.scaleX = scale
            st.view.scaleY = scale
        }
    }

    private fun updateSubOrbContent(fastest: QueueDisplayItem?) {
        val isDark = isDarkOverlay()
        val capOrb = subOrbCaptureView
        if (capOrb != null) {
            when (currentState) {
                is MonitorSessionState.Scanning,
                is MonitorSessionState.AutoFetchingLink,
                -> capOrb.updateLabel("停止", "", Color.parseColor("#D97706"), SubOrbIconMode.STOP)
                is MonitorSessionState.WaitingManualLink ->
                    capOrb.updateLabel("入队", "", Color.parseColor("#16A34A"), SubOrbIconMode.CLIPBOARD)
                else -> capOrb.updateLabel(
                    "采集",
                    "",
                    if (isDark) Color.parseColor("#38BDF8") else Color.parseColor("#2563EB"),
                    SubOrbIconMode.SCAN,
                )
            }
        }
        val midOrb = subOrbMiddleView
        if (midOrb != null) {
            if (fastest != null) {
                val sec = ((fastest.remainingMillis + 999L) / 1000L).toInt().coerceAtLeast(0)
                val accent = when {
                    fastest.rowState == QueueRowState.PAUSED -> if (isDark) Color.parseColor("#FBBF24") else Color.parseColor("#D97706")
                    sec <= 15 -> if (isDark) Color.parseColor("#F87171") else Color.parseColor("#DC2626")
                    sec <= 60 -> if (isDark) Color.parseColor("#FBBF24") else Color.parseColor("#D97706")
                    else -> if (isDark) Color.parseColor("#4ADE80") else Color.parseColor("#15803D")
                }
                midOrb.updateLabel(formatSecondsMMSS(sec), "长按列表", accent, SubOrbIconMode.TEXT_ONLY)
            } else {
                midOrb.updateLabel(
                    "暂无",
                    "长按列表",
                    if (isDark) Color.parseColor("#94A3B8") else Color.parseColor("#64748B"),
                    SubOrbIconMode.TEXT_ONLY,
                )
            }
        }
    }

    private fun dismissSubOrbMenu(scheduleHide: Boolean, animate: Boolean = false) {
        (subOrbMiddleView?.tag as? Runnable)?.let { handler.removeCallbacks(it) }
        if (animate && !currentSettings.powerSavingModeEnabled && subOrbMotionStates.isNotEmpty() && wheelOpened) {
            wheelOpened = false
            wheelClosingScheduleHide = scheduleHide
            for (st in subOrbMotionStates) {
                st.view.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                st.delaySec = 0f
                st.elapsedSec = 0f
                st.fromOpacity = st.opacity
            }
            startSubOrbWheelLoop()
            return
        }
        finishDismissSubOrbMenuImmediately(scheduleHide)
    }

    private fun finishDismissSubOrbMenuImmediately(scheduleHide: Boolean) {
        stopSubOrbWheelLoop()
        wheelOpened = false
        wheelOrbMorphPos = 0f
        wheelOrbMorphVel = 0f
        orbView?.setCloseMorph(0f)
        (subOrbMiddleView?.tag as? Runnable)?.let { handler.removeCallbacks(it) }
        subOrbMotionStates.clear()
        subOrbOverlayRoot?.let { view ->
            runCatching { windowManager?.removeView(view) }
        }
        subOrbOverlayRoot = null
        subOrbMiddleView = null
        subOrbCaptureView = null
        if (roiOverlayContainer == null && roomListDialog == null && afkOverlayRoot == null) {
            setOrbVisible(true)
        }
        if (scheduleHide) {
            scheduleAutoHide()
        }
    }

    // -------------------------------------------------------------------------
    // Per-Window Frosted-Glass Live Room List (ZERO Full-Screen Blur, ZERO Flicker!)
    // -------------------------------------------------------------------------
    private fun showRoomListGlassOverlay() {
        if (roomListDialog != null) return
        dismissSubOrbMenu(scheduleHide = false)
        cancelAutoHide()

        val repo = GiftBagRepository.getInstance(this)
        if (repo.applyDailyAutoExpireIfNeeded() > 0) {
            currentRooms = repo.getRoomsSnapshot()
            recomputeQueueAndRender(SystemClock.elapsedRealtime(), System.currentTimeMillis(), forceRoomListRefresh = false)
        }

        val wm = windowManager ?: return
        val dm = resources.displayMetrics
        val isDark = isDarkOverlay()

        // 1) Ultra-subtle clear dismiss layer behind the card (NO full-screen blur!)
        val dismissLayer = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#12000000"))
            setOnClickListener { dismissRoomListGlassOverlay(scheduleHide = true) }
        }
        val dismissParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        roomListDismissBackdrop = dismissLayer
        runCatching { wm.addView(dismissLayer, dismissParams) }

        val cardWidth = min(dm.widthPixels - dp(40), dp(330))
        val cardMaxHeight = (dm.heightPixels * 0.50f).toInt()

        val titleColor = if (isDark) Color.WHITE else Color.parseColor("#11141C")
        val mutedTextColor = if (isDark) Color.parseColor("#CBD5E1") else Color.parseColor("#556070")
        val badgeBgColor = if (isDark) Color.parseColor("#24FFFFFF") else Color.parseColor("#140F172A")

        val card = SoftGlassCardLayout(this, isDark, dp(24).toFloat(), currentSettings.powerSavingModeEnabled).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(16))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, 0, dp(12))
        }
        val title = TextView(this).apply {
            text = "直播间队列"
            setTextColor(titleColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val countBadge = TextView(this).apply {
            setTextColor(mutedTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(badgeBgColor)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(8) }
        }
        val spacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        val closeBtn = TextView(this).apply {
            text = "×"
            gravity = Gravity.CENTER
            setTextColor(titleColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            includeFontPadding = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(badgeBgColor)
            }
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
            setOnClickListener { dismissRoomListGlassOverlay(scheduleHide = true) }
        }
        header.addView(title)
        header.addView(countBadge)
        header.addView(spacer)
        header.addView(closeBtn)

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
        }
        val listHolder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(
            listHolder,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        card.addView(
            header,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        card.addView(
            scroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )

        card.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (scroll.height > cardMaxHeight - dp(72)) {
                val lp = scroll.layoutParams
                lp.height = (cardMaxHeight - dp(72)).coerceAtLeast(dp(120))
                scroll.layoutParams = lp
            }
        }

        roomListContainer = listHolder
        roomListCountView = countBadge
        lastRenderedRoomIds = emptyList()
        lastRenderedListDark = null
        roomRowHolders.clear()

        val dlg = createGlassDialog(
            widthPx = cardWidth,
            heightPx = WindowManager.LayoutParams.WRAP_CONTENT,
            xPx = 0,
            yPx = 0,
            gravity = Gravity.CENTER,
            cornerRadiusPx = dp(24).toFloat(),
            isOval = false,
            blurRadiusDp = 14,
            extraFlags = 0,
            contentView = card,
        )
        roomListDialog = dlg
        updateRoomListInPlace()
        lastRoomListTickMs = SystemClock.elapsedRealtime()

        if (currentSettings.powerSavingModeEnabled) {
            setOrbVisible(false)
            runCatching { dlg.show() }
        } else {
            card.alpha = 0f
            card.scaleX = 0.94f
            card.scaleY = 0.94f
            setOrbVisible(false)
            runCatching { dlg.show() }
            card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180L).setInterpolator(DecelerateInterpolator()).start()
        }
        restartTicker()
    }

    private data class RoomRowHolder(
        val nameTv: TextView,
        val timeTv: TextView,
        val barFill: View,
        val barFillDrawable: GradientDrawable,
        val jumpBtn: LiquidGlassSphereView,
        var currentRoom: Room,
    )

    private fun updateRoomListInPlace() {
        val list = roomListContainer ?: return
        val countView = roomListCountView
        val items = sortedQueue
        val isDark = isDarkOverlay()
        countView?.text = "${items.size}"

        val currentIds = items.map { it.entry.room.id }
        val needsRebuild = currentIds != lastRenderedRoomIds || lastRenderedListDark != isDark || (items.isEmpty() && list.childCount == 0)

        if (needsRebuild) {
            list.removeAllViews()
            roomRowHolders.clear()
            lastRenderedRoomIds = currentIds
            lastRenderedListDark = isDark

            if (items.isEmpty()) {
                val emptyCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(12), dp(24), dp(12), dp(16))
                }
                val emptyText = TextView(this).apply {
                    text = "暂无监控中的直播间"
                    setTextColor(if (isDark) Color.parseColor("#94A3B8") else Color.parseColor("#64748B"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                }
                val capBtn = TextView(this).apply {
                    text = "立即采集"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setPadding(dp(18), dp(9), dp(18), dp(9))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(18).toFloat()
                        setColor(Color.parseColor("#2563EB"))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(12) }
                    setOnClickListener {
                        dismissRoomListGlassOverlay(scheduleHide = false)
                        triggerCaptureOrStopOrClipboard()
                    }
                }
                emptyCol.addView(emptyText)
                emptyCol.addView(capBtn)
                list.addView(emptyCol)
                return
            }

            val rowBgColor = if (isDark) Color.parseColor("#1DFFFFFF") else Color.parseColor("#100F172A")
            val nameColor = if (isDark) Color.WHITE else Color.parseColor("#11141C")
            val trackColor = if (isDark) Color.parseColor("#2AFFFFFF") else Color.parseColor("#1C0F172A")

            items.forEachIndexed { index, item ->
                val room = item.entry.room
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(10), dp(10), dp(10))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(14).toFloat()
                        setColor(rowBgColor)
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (index < items.lastIndex) bottomMargin = dp(8)
                    }
                    setOnClickListener {
                        val latest = roomRowHolders[room.id]?.currentRoom ?: room
                        dismissRoomListGlassOverlay(scheduleHide = true)
                        launchDouyinRoom(latest)
                    }
                }

                val leftCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(10)
                    }
                }
                val topLine = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val nameTv = TextView(this).apply {
                    text = room.name
                    setTextColor(nameColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(8)
                    }
                }
                val timeTv = TextView(this).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                }
                topLine.addView(nameTv)
                topLine.addView(timeTv)

                val barTrack = FrameLayout(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(2).toFloat()
                        setColor(trackColor)
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(4),
                    ).apply { topMargin = dp(7) }
                }
                val fillDrawable = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(2).toFloat()
                    setColor(Color.parseColor("#22C55E"))
                }
                val barFill = View(this).apply {
                    background = fillDrawable
                    pivotX = 0f
                }
                barTrack.addView(
                    barFill,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ),
                )

                leftCol.addView(topLine)
                leftCol.addView(barTrack)

                val jumpBtn = LiquidGlassSphereView(this, isDark, currentSettings.powerSavingModeEnabled).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
                    setExpiredStyle(item.rowState == QueueRowState.LINK_EXPIRED)
                    setOnClickListener {
                        val latest = roomRowHolders[room.id]?.currentRoom ?: room
                        dismissRoomListGlassOverlay(scheduleHide = true)
                        launchDouyinRoom(latest)
                    }
                }

                row.addView(leftCol)
                row.addView(jumpBtn)
                list.addView(row)
                roomRowHolders[room.id] = RoomRowHolder(nameTv, timeTv, barFill, fillDrawable, jumpBtn, room)
            }
        }

        // Fast in-place update of text, color, and bar scaleX (zero view teardown -> ZERO flicker!)
        for (item in items) {
            val holder = roomRowHolders[item.entry.room.id] ?: continue
            holder.currentRoom = item.entry.room
            val sec = ((item.remainingMillis + 999L) / 1000L).toInt().coerceAtLeast(0)
            val accentColor = when (item.rowState) {
                QueueRowState.ACTIVE_SCHEDULED -> when {
                    sec <= 15 -> if (isDark) Color.parseColor("#F87171") else Color.parseColor("#DC2626")
                    sec <= 60 -> if (isDark) Color.parseColor("#FBBF24") else Color.parseColor("#D97706")
                    else -> if (isDark) Color.parseColor("#4ADE80") else Color.parseColor("#15803D")
                }
                QueueRowState.PAUSED,
                QueueRowState.LINK_EXPIRED,
                -> if (isDark) Color.parseColor("#FBBF24") else Color.parseColor("#D97706")
                else -> if (isDark) Color.parseColor("#8896AA") else Color.parseColor("#6B7280")
            }
            val statusLabel = when (item.rowState) {
                QueueRowState.ACTIVE_SCHEDULED,
                QueueRowState.PAUSED,
                -> formatSecondsMMSS(sec)
                QueueRowState.ENDED -> "已结束"
                QueueRowState.LINK_EXPIRED -> "已失效"
                QueueRowState.DISABLED -> "已停用"
                QueueRowState.IDLE -> "未计时"
            }

            if (holder.nameTv.text.toString() != item.entry.room.name) {
                holder.nameTv.text = item.entry.room.name
            }
            if (holder.timeTv.text.toString() != statusLabel) {
                holder.timeTv.text = statusLabel
            }
            holder.timeTv.setTextColor(accentColor)
            holder.jumpBtn.setExpiredStyle(item.rowState == QueueRowState.LINK_EXPIRED)
            holder.timeTv.typeface = if (item.rowState == QueueRowState.ACTIVE_SCHEDULED || item.rowState == QueueRowState.PAUSED) {
                Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            } else {
                Typeface.DEFAULT
            }

            val prog = item.progress.coerceIn(0f, 1f)
            if (prog <= 0f) {
                holder.barFill.visibility = View.INVISIBLE
            } else {
                holder.barFill.visibility = View.VISIBLE
                holder.barFillDrawable.setColor(accentColor)
                holder.barFill.pivotX = 0f
                holder.barFill.scaleX = prog
            }
        }
    }

    private fun dismissRoomListGlassOverlay(scheduleHide: Boolean) {
        roomListDialog?.let { dlg -> runCatching { dlg.dismiss() } }
        roomListDialog = null
        roomListDismissBackdrop?.let { view ->
            runCatching { windowManager?.removeView(view) }
        }
        roomListDismissBackdrop = null
        roomListContainer = null
        roomListCountView = null
        lastRenderedRoomIds = emptyList()
        roomRowHolders.clear()
        if (roiOverlayContainer == null && subOrbOverlayRoot == null && afkOverlayRoot == null) {
            setOrbVisible(true)
        }
        if (scheduleHide) {
            scheduleAutoHide()
        }
    }

    // -------------------------------------------------------------------------
    // Full-Screen OCR ROI Editor Overlay
    // -------------------------------------------------------------------------
    private fun showRoiEditorOverlay() {
        if (roiOverlayContainer != null || !Settings.canDrawOverlays(this)) return
        dismissSubOrbMenu(scheduleHide = false)
        dismissRoomListGlassOverlay(scheduleHide = false)
        dismissPatrolCapsule()
        cancelAutoHide()
        val wm = windowManager ?: return
        setOrbVisible(false)

        val initialCustom = SettingsStore.customOcrRoi(this)
        val initialRect = initialCustom ?: OcrRoiDefaults.SUPER_GIFT_DEFAULT_ROI
        var isDefault = initialCustom == null

        val wrapper = FrameLayout(this)

        val tipView = TextView(this).apply {
            text = formatRoiTip(initialRect, isDefault)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#DD1C1F26"))
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
        }

        val editorView = RoiEditorOverlayView(this, initialRect) { updated ->
            isDefault = false
            tipView.text = formatRoiTip(updated, isDefault = false)
        }

        val controlBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#EE16181D"))
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
        }

        fun makeBtn(text: String, bgHex: String, fgHex: String, onClick: () -> Unit): TextView =
            TextView(this).apply {
                this.text = text
                gravity = Gravity.CENTER
                minHeight = dp(48)
                setTextColor(Color.parseColor(fgHex))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(14).toFloat()
                    setColor(Color.parseColor(bgHex))
                }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(4)
                    marginEnd = dp(4)
                }
                setOnClickListener { onClick() }
            }

        controlBar.addView(
            makeBtn("恢复默认", "#334155", "#F8FAFC") {
                editorView.setNormalizedRect(OcrRoiDefaults.SUPER_GIFT_DEFAULT_ROI)
                SettingsStore.update(this) { it.copy(customOcrRoi = null) }
                isDefault = true
                tipView.text = formatRoiTip(OcrRoiDefaults.SUPER_GIFT_DEFAULT_ROI, isDefault = true)
                Toast.makeText(this, "已恢复默认 OCR 区域", Toast.LENGTH_SHORT).show()
            },
        )
        controlBar.addView(
            makeBtn("取消", "#272A32", "#E5E7EB") {
                dismissRoiEditorOverlay()
            },
        )
        controlBar.addView(
            makeBtn("保存设置", "#16A34A", "#FFFFFF") {
                val rect = editorView.getNormalizedRect()
                SettingsStore.update(this) { it.copy(customOcrRoi = rect) }
                Toast.makeText(this, "已保存自定义 OCR 区域", Toast.LENGTH_SHORT).show()
                dismissRoiEditorOverlay()
            },
        )

        wrapper.addView(
            editorView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        wrapper.addView(
            tipView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = dp(52)
            },
        )
        wrapper.addView(
            controlBar,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                marginStart = dp(16)
                marginEnd = dp(16)
                bottomMargin = dp(42)
            },
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        )

        roiOverlayContainer = wrapper
        runCatching { wm.addView(wrapper, params) }
    }

    private fun formatRoiTip(rect: NormalizedRect, isDefault: Boolean): String {
        val tag = if (isDefault) "默认" else "自定义"
        val x1 = (rect.left * 100).roundToInt()
        val x2 = (rect.right * 100).roundToInt()
        val y1 = (rect.top * 100).roundToInt()
        val y2 = (rect.bottom * 100).roundToInt()
        return "拖动选框/四角对准倒计时 · $tag (X:$x1-$x2% Y:$y1-$y2%)"
    }

    private fun dismissRoiEditorOverlay() {
        roiOverlayContainer?.let { view ->
            runCatching { windowManager?.removeView(view) }
        }
        roiOverlayContainer = null
        setOrbVisible(true)
        syncPatrolCapsuleUi()
        scheduleAutoHide()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    // -------------------------------------------------------------------------
    // Close Floating Orb & Anti-Burn-In OLED Pure Black AFK Overlay
    // -------------------------------------------------------------------------
    private fun closeFloatingOrbPermanently() {
        dismissAfkOverlay(restoreOrb = false)
        dismissRoomListGlassOverlay(scheduleHide = false)
        dismissAlertBanner(DismissMode.IMMEDIATE, showNext = false)
        GiftBagRepository.getInstance(this).updateSettings {
            it.copy(floatingTriggerEnabled = false)
        }
        Toast.makeText(this, "已关闭悬浮球", Toast.LENGTH_SHORT).show()
        if (!currentSettings.loopPatrolEnabled) {
            stopSelf()
        } else {
            detachOrbOnly()
        }
    }

    private fun detachOrbOnly() {
        cancelAutoHide()
        edgeAnimator?.cancel()
        spinAnimator?.cancel()
        hideGesturePreview()
        dismissSubOrbMenu(scheduleHide = false)
        dismissRoomListGlassOverlay(scheduleHide = false)
        orbDialog?.let { dlg -> runCatching { dlg.dismiss() } }
        orbDialog = null
        orbView = null
    }

    private fun buildAfkOverlayLayoutParams(useAccessibilityOverlay: Boolean): WindowManager.LayoutParams {
        val type = if (useAccessibilityOverlay) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
        // TYPE_ACCESSIBILITY_OVERLAY renders ABOVE StatusBar, DynamicIsland, NotificationShade,
        // and NavigationBar so the top notification/status bar becomes 100% pure black without
        // stealing focus from Douyin. On the TYPE_APPLICATION_OVERLAY fallback (when Accessibility
        // is disabled), keep the window focusable so WindowInsetsController.hide(statusBars/navBars)
        // actually owns insets control and hides the top status bar.
        val baseFlags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_FULLSCREEN or
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val flags = if (useAccessibilityOverlay) {
            baseFlags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        } else {
            baseFlags
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            screenBrightness = 0.001f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                fitInsetsSides = 0
                isFitInsetsIgnoringVisibility = true
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
    }

    private fun handleAccessibilityServiceChanged() {
        val currentRoot = afkOverlayRoot ?: return
        val a11yAvailable = GiftAccessibilityService.instance != null
        val shouldReattach = (afkOverlayUsesAccessibility && !a11yAvailable) ||
            (!afkOverlayUsesAccessibility && a11yAvailable)
        if (!shouldReattach) return
        val keepStandby = manualAfkStandbyArmed
        android.util.Log.i(
            "TychePatrol",
            "Re-attaching AFK overlay after a11y state change (wasA11y=$afkOverlayUsesAccessibility, nowA11y=$a11yAvailable, standby=$keepStandby)",
        )
        if (afkOverlayRoot === currentRoot) {
            dismissAfkOverlay(restoreOrb = !keepStandby, preserveManualStandby = keepStandby)
        }
        if (keepStandby) {
            syncLoopPatrolAfkOverlay(
                nowElapsed = SystemClock.elapsedRealtime(),
                skipInitialPeekOnReengage = true,
            )
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showAfkBlackScreenOverlay(skipInitialPeek: Boolean = false) {
        val a11yService = GiftAccessibilityService.instance
        if (afkOverlayRoot != null || (!Settings.canDrawOverlays(this) && a11yService == null)) return
        dismissSubOrbMenu(scheduleHide = false, animate = false)
        dismissRoomListGlassOverlay(scheduleHide = false)
        dismissPatrolCapsule()
        dismissAlertBanner(DismissMode.IMMEDIATE, showNext = false)
        cancelAutoHide()

        val fallbackWm = windowManager
        val a11yWm = a11yService?.getSystemService(WindowManager::class.java)
        if (a11yWm == null && fallbackWm == null) return
        setOrbVisible(false)

        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val initEval = AfkAutoLockPolicy.evaluate(
            wasArmed = afkAutoLockArmed,
            previousLatestDrawElapsed = afkLatestDrawElapsedMs,
            rooms = currentRooms,
            nowElapsed = nowElapsed,
            nowWall = nowWall,
            hasActivePatrolWork = currentPatrolState.hasActivePatrolWork,
        )
        afkAutoLockArmed = initEval.armed
        afkLatestDrawElapsedMs = if (initEval.latestFinishElapsedMs > AfkAutoLockPolicy.POST_DRAW_LOCK_BUFFER_MS) {
            initEval.latestFinishElapsedMs - AfkAutoLockPolicy.POST_DRAW_LOCK_BUFFER_MS
        } else {
            afkLatestDrawElapsedMs
        }
        afkPeekVisible = false
        afkPeekIndex = 0

        data class AfkViewBundle(
            val root: FrameLayout,
            val hudContainer: LinearLayout,
            val clockTv: TextView,
            val statusTv: TextView,
            val subStatusTv: TextView,
            val unlockHintTv: TextView,
        )

        fun buildAfkViews(viewContext: Context): AfkViewBundle {
            val clockTv = TextView(viewContext).apply {
                setTextColor(Color.parseColor("#88FFFFFF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 42f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
                gravity = Gravity.CENTER
            }
            val statusTv = TextView(viewContext).apply {
                setTextColor(Color.parseColor("#75CBD5E1"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(24), dp(8), dp(24), 0)
            }
            val subStatusTv = TextView(viewContext).apply {
                setTextColor(Color.parseColor("#5594A3B8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(4), dp(24), 0)
            }
            val hudContainer = LinearLayout(viewContext).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                alpha = 0f
                addView(clockTv)
                addView(statusTv)
                addView(subStatusTv)
            }

            val unlockHintTv = TextView(viewContext).apply {
                text = "▲  向上滑动解锁"
                setTextColor(Color.parseColor("#66E2E8F0"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.CENTER
                alpha = 0f
            }

            val root = object : FrameLayout(viewContext) {
                override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
                    // Swallow Back/Menu keys while in AFK mode so stray presses never hit Douyin underneath
                    return if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK) true else super.dispatchKeyEvent(event)
                }

                override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                    super.onWindowFocusChanged(hasWindowFocus)
                    if (hasWindowFocus && afkOverlayRoot === this) {
                        applyAfkSystemBarHide()
                    }
                }
            }.apply {
                setBackgroundColor(Color.BLACK)
                fitsSystemWindows = false
                keepScreenOn = true
                isFocusableInTouchMode = true
            }
            root.addView(
                hudContainer,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER,
                ),
            )
            root.addView(
                unlockHintTv,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
                ).apply {
                    bottomMargin = dp(64)
                },
            )

            val unlockThresholdPx = dp(96).toFloat()
            val tapSlopPx = dp(18).toFloat()
            var downX = 0f
            var downY = 0f
            var draggingUp = false

            root.setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        draggingUp = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dy = downY - event.rawY
                        val dx = abs(event.rawX - downX)
                        if (!draggingUp && dy > tapSlopPx && dy > dx * 1.15f) {
                            draggingUp = true
                            handler.removeCallbacks(afkFadeOutRunnable)
                            afkPeekVisible = true
                            syncAfkOverlayTransparency()
                            updateAfkHudContent(SystemClock.elapsedRealtime(), System.currentTimeMillis())
                            hudContainer.animate().cancel()
                            unlockHintTv.animate().cancel()
                            hudContainer.alpha = 0.52f
                            unlockHintTv.alpha = 0.72f
                        }
                        if (draggingUp) {
                            val lift = (dy * 0.28f).coerceIn(0f, dp(48).toFloat())
                            unlockHintTv.translationY = -lift
                            val ready = dy >= unlockThresholdPx
                            unlockHintTv.text = if (ready) "▲  松开解锁" else "▲  向上滑动解锁"
                            unlockHintTv.alpha = if (ready) 0.95f else 0.65f
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        val dy = downY - event.rawY
                        val dx = abs(event.rawX - downX)
                        if (draggingUp && dy >= unlockThresholdPx && dy > dx * 1.15f) {
                            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            // Manual unlock: exit manual 息屏 standby entirely so it never re-covers without another manual tap.
                            afkAutoSuppressedForLoopSession = true
                            manualAfkStandbyArmed = false
                            isAfkStandbyArmed = false
                            dismissAfkOverlay(restoreOrb = true)
                        } else if (!draggingUp && abs(dy) <= tapSlopPx && dx <= tapSlopPx) {
                            peekAfkHud(durationMs = AFK_PEEK_DURATION_MS)
                        } else {
                            unlockHintTv.animate().translationY(0f).setDuration(140L).start()
                            unlockHintTv.text = "▲  向上滑动解锁"
                            scheduleAfkHudFadeOut(AFK_PEEK_DURATION_MS)
                        }
                        draggingUp = false
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        draggingUp = false
                        unlockHintTv.translationY = 0f
                        unlockHintTv.text = "▲  向上滑动解锁"
                        scheduleAfkHudFadeOut(1200L)
                        true
                    }
                    else -> true
                }
            }
            return AfkViewBundle(root, hudContainer, clockTv, statusTv, subStatusTv, unlockHintTv)
        }

        var attachedBundle: AfkViewBundle? = null
        var attachedWm: WindowManager? = null
        var attachedParams: WindowManager.LayoutParams? = null
        var usedA11yOverlay = false
        if (a11yService != null && a11yWm != null) {
            val a11yBundle = buildAfkViews(a11yService)
            val a11yParams = buildAfkOverlayLayoutParams(useAccessibilityOverlay = true)
            val added = runCatching {
                a11yWm.addView(a11yBundle.root, a11yParams)
                true
            }.onFailure { err ->
                android.util.Log.w(
                    "TychePatrol",
                    "TYPE_ACCESSIBILITY_OVERLAY addView failed, falling back to APPLICATION_OVERLAY",
                    err,
                )
            }.getOrDefault(false)
            if (added) {
                attachedBundle = a11yBundle
                attachedWm = a11yWm
                attachedParams = a11yParams
                usedA11yOverlay = true
            }
        }
        if (attachedBundle == null && fallbackWm != null && Settings.canDrawOverlays(this)) {
            val fallbackBundle = buildAfkViews(this)
            val fallbackParams = buildAfkOverlayLayoutParams(useAccessibilityOverlay = false)
            val added = runCatching {
                fallbackWm.addView(fallbackBundle.root, fallbackParams)
                true
            }.onFailure { err ->
                android.util.Log.w("TychePatrol", "TYPE_APPLICATION_OVERLAY AFK addView failed", err)
            }.getOrDefault(false)
            if (added) {
                attachedBundle = fallbackBundle
                attachedWm = fallbackWm
                attachedParams = fallbackParams
                usedA11yOverlay = false
            }
        }
        val bundle = attachedBundle
        if (bundle == null || attachedWm == null || attachedParams == null) {
            if (currentSettings.floatingTriggerEnabled) setOrbVisible(true)
            return
        }

        bundle.root.keepScreenOn = true
        afkWindowManager = attachedWm
        afkOverlayUsesAccessibility = usedA11yOverlay
        afkOverlayRoot = bundle.root
        afkOverlayParams = attachedParams
        afkLockPending = false
        afkOverlayAttachedAtElapsedMs = nowElapsed
        afkHudContainer = bundle.hudContainer
        afkClockTv = bundle.clockTv
        afkStatusTv = bundle.statusTv
        afkSubStatusTv = bundle.subStatusTv
        afkUnlockHintTv = bundle.unlockHintTv
        isAfkActive = true

        bundle.root.post { applyAfkSystemBarHide() }
        if (!skipInitialPeek) {
            peekAfkHud(durationMs = AFK_INITIAL_HINT_DURATION_MS)
        }
        restartTicker()
    }

    private fun applyAfkSystemBarHide() {
        val root = afkOverlayRoot ?: return
        val params = afkOverlayParams
        if (params != null) {
            params.screenBrightness = 0.001f
            if (!afkLockPending) {
                root.keepScreenOn = true
                params.flags = params.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            }
            runCatching { (afkWindowManager ?: windowManager)?.updateViewLayout(root, params) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                root.windowInsetsController?.apply {
                    hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                    systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }
        }
    }

    private fun scheduleAfkReassertBurst() {
        if (afkOverlayRoot == null) return
        handler.removeCallbacks(afkReassertRunnable)
        applyAfkSystemBarHide()
        handler.postDelayed(afkReassertRunnable, 180L)
        handler.postDelayed(afkReassertRunnable, 550L)
    }

    private fun peekAfkHud(durationMs: Long) {
        val hud = afkHudContainer ?: return
        val hint = afkUnlockHintTv ?: return
        afkPeekVisible = true
        syncAfkOverlayTransparency()

        // Gently shift peek position each time so even repeated taps never illuminate the same pixels
        val offsets = arrayOf(
            0 to -48,
            -26 to 18,
            26 to -20,
            -20 to -72,
            22 to 36,
        )
        val (oxDp, oyDp) = offsets[afkPeekIndex % offsets.size]
        afkPeekIndex += 1
        hud.translationX = dp(oxDp).toFloat()
        hud.translationY = dp(oyDp).toFloat()
        hint.translationY = 0f
        hint.text = "▲  向上滑动解锁"

        updateAfkHudContent(SystemClock.elapsedRealtime(), System.currentTimeMillis())

        hud.animate().cancel()
        hint.animate().cancel()
        if (currentSettings.powerSavingModeEnabled) {
            hud.alpha = 0.62f
            hint.alpha = 0.60f
        } else {
            hud.animate().alpha(0.62f).setDuration(180L).start()
            hint.animate().alpha(0.60f).setDuration(180L).start()
        }
        scheduleAfkHudFadeOut(durationMs)
        restartTicker()
    }

    private fun scheduleAfkHudFadeOut(delayMs: Long) {
        handler.removeCallbacks(afkFadeOutRunnable)
        handler.postDelayed(afkFadeOutRunnable, delayMs)
    }

    private fun fadeAfkHudOut() {
        val wasPeeking = afkPeekVisible
        afkPeekVisible = false
        if (currentSettings.powerSavingModeEnabled) {
            afkHudContainer?.animate()?.cancel()
            afkUnlockHintTv?.animate()?.cancel()
            afkHudContainer?.alpha = 0f
            afkUnlockHintTv?.alpha = 0f
        } else {
            afkHudContainer?.animate()?.alpha(0f)?.setDuration(360L)?.start()
            afkUnlockHintTv?.animate()?.alpha(0f)?.setDuration(360L)?.start()
        }
        if (wasPeeking) {
            syncAfkOverlayTransparency()
            restartTicker()
        }
    }

    private fun updateAfkHudContent(nowElapsed: Long, nowWall: Long) {
        afkClockTv?.text = afkClockFormat.format(Date(nowWall))
        val patrol = currentPatrolState
        val fastest = sortedQueue.firstOrNull { QueueDisplayHelper.isActiveCountdown(it.rowState) }

        if (patrol.phase == PatrolPhase.BADGE_DETECTED && !patrol.activeRoomName.isNullOrBlank()) {
            afkStatusTv?.text = "自动参与中 · ${patrol.activeRoomName}"
            afkSubStatusTv?.text = "黑屏自动点开福袋并一键发表评论"
            return
        }

        if (fastest != null) {
            val sec = ((fastest.remainingMillis + 999L) / 1000L).toInt().coerceAtLeast(0)
            afkStatusTv?.text = "${formatSecondsMMSS(sec)} · ${fastest.entry.room.name}"
        } else if (patrol.hasActivePatrolWork) {
            val roomLabel = patrol.activeRoomName ?: "循环队列"
            val secLeft = ((patrol.waitRemainingMs + 999L) / 1000L).toInt().coerceAtLeast(0)
            afkStatusTv?.text = if (patrol.activeRoomId != null && secLeft > 0) {
                "循环巡检中 · $roomLabel (${secLeft}s)"
            } else {
                "循环巡检待命中 · 排队 ${patrol.pendingCount} 间"
            }
        } else if (afkAutoLockArmed) {
            val eval = AfkAutoLockPolicy.evaluate(
                wasArmed = afkAutoLockArmed,
                previousLatestDrawElapsed = afkLatestDrawElapsedMs,
                rooms = currentRooms,
                nowElapsed = nowElapsed,
                nowWall = nowWall,
                hasActivePatrolWork = patrol.hasActivePatrolWork,
            )
            val secLeft = ((eval.remainingUntilLockMs + 999L) / 1000L).toInt().coerceAtLeast(0)
            afkStatusTv?.text = if (secLeft > 0) "开奖结算中 · ${secLeft}s 后自动锁屏" else "全部福袋已结束，即将锁屏"
        } else {
            afkStatusTv?.text = "防烧屏纯黑挂机中 · 轻点预览"
        }
        afkSubStatusTv?.text = when {
            patrol.hasActivePatrolWork -> "开奖前 2 秒自动亮屏等待 · 循环开启期间按需切黑"
            afkAutoLockArmed -> "开奖前 2 秒自动亮屏等待 · 全部结束后 2 秒自动锁屏"
            else -> "支持黑屏静默运行 · 开奖前 2 秒自动亮屏"
        }
    }

    private fun executeAfkLockScreen() {
        if (afkOverlayRoot == null || !afkLockPending) return
        // Lock screen FIRST while pure-black overlay is still covering Douyin -> ZERO bright flash!
        val locked = GiftAccessibilityService.instance?.lockScreenNow() == true
        if (locked) {
            handler.removeCallbacks(afkPostLockDismissRunnable)
            handler.postDelayed(afkPostLockDismissRunnable, 450L)
        } else {
            // Fallback without Accessibility: release KEEP_SCREEN_ON while staying black until system sleep
            val root = afkOverlayRoot
            val params = afkOverlayParams
            if (root != null && params != null) {
                root.keepScreenOn = false
                params.flags = params.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
                runCatching { (afkWindowManager ?: windowManager)?.updateViewLayout(root, params) }
            }
        }
    }

    private fun evaluateAfkAutoLock(
        nowElapsed: Long,
        nowWall: Long,
        hasActivePatrolWork: Boolean,
    ): Long? {
        if (afkOverlayRoot == null || afkLockPending) return null
        // Loop auto-participation must stay unlocked underneath the AFK pure-black overlay
        // instead of locking the physical screen when a queue gap occurs.
        if (currentSettings.loopPatrolEnabled) return null
        val eval = AfkAutoLockPolicy.evaluate(
            wasArmed = afkAutoLockArmed,
            previousLatestDrawElapsed = afkLatestDrawElapsedMs,
            rooms = currentRooms,
            nowElapsed = nowElapsed,
            nowWall = nowWall,
            hasActivePatrolWork = hasActivePatrolWork,
        )
        afkAutoLockArmed = eval.armed
        if (eval.latestFinishElapsedMs > AfkAutoLockPolicy.POST_DRAW_LOCK_BUFFER_MS) {
            afkLatestDrawElapsedMs = eval.latestFinishElapsedMs - AfkAutoLockPolicy.POST_DRAW_LOCK_BUFFER_MS
        }
        if (eval.shouldLockNow) {
            afkLockPending = true
            isAfkTransparentForPatrol = false
            afkOverlayRoot?.setBackgroundColor(Color.BLACK)
            fadeAfkHudOut()
            handler.removeCallbacks(afkDeferredLockRunnable)
            val attachedAgeMs = (nowElapsed - afkOverlayAttachedAtElapsedMs).coerceAtLeast(0L)
            if (attachedAgeMs < 150L) {
                // Allow SurfaceFlinger to composite the freshly attached pure-black frame before locking
                handler.postDelayed(afkDeferredLockRunnable, 150L - attachedAgeMs)
            } else {
                executeAfkLockScreen()
            }
            return null
        }
        return if (eval.armed && !hasActivePatrolWork && eval.remainingUntilLockMs > 0L) eval.remainingUntilLockMs else null
    }

    /**
     * Cooperates with OLED AFK mode during 60s patrol windows (Q7):
     * - When Accessibility tree cannot read Douyin's outer gift-bag badge directly, temporarily
     *   switches the AFK overlay to transparent anti-touch mode while keeping screenBrightness = 0.001f
     *   so AccessibilityService.takeScreenshot() sees real Douyin frames instead of black pixels.
     * - Immediately restores 100% pure Color.BLACK as soon as no OCR patrol watch is active!
     */
    private fun syncAfkOverlayTransparency() {
        if (afkPatrolWindowOverrideActive) return
        val root = afkOverlayRoot
        if (root == null) {
            isAfkTransparentForPatrol = false
            return
        }
        val wantTransparent = !afkLockPending && !afkPeekVisible && currentPatrolState.needsAfkTransparentWatch
        if (wantTransparent == isAfkTransparentForPatrol) return
        isAfkTransparentForPatrol = wantTransparent
        root.setBackgroundColor(if (wantTransparent) Color.TRANSPARENT else Color.BLACK)
        afkOverlayParams?.let { params ->
            params.screenBrightness = 0.001f
            runCatching { (afkWindowManager ?: windowManager)?.updateViewLayout(root, params) }
        }
    }

    private val afkPatrolOverrideLock = Any()

    private class AfkOverlayOverrideSession(
        val root: FrameLayout,
        val params: WindowManager.LayoutParams,
        val touchPassThrough: Boolean,
    ) {
        val cancelled = AtomicBoolean(false)
        val applied = AtomicBoolean(false)
    }

    /** Main-thread only: applies desired AFK background from live state, keeping brightness at 0.001f. */
    private fun applyAfkOverlayDesiredPresentationOnMain(root: FrameLayout, params: WindowManager.LayoutParams) {
        val wm = afkWindowManager ?: windowManager ?: return
        val wantTransparent = !afkLockPending && !afkPeekVisible && currentPatrolState.needsAfkTransparentWatch
        root.setBackgroundColor(if (wantTransparent) Color.TRANSPARENT else Color.BLACK)
        isAfkTransparentForPatrol = wantTransparent
        params.screenBrightness = 0.001f
        runCatching { wm.updateViewLayout(root, params) }
    }

    private fun applyPatrolOverrideOnMain(
        session: AfkOverlayOverrideSession,
        transparentBackground: Boolean?,
    ): Boolean {
        val root = session.root
        val params = session.params
        val wm = afkWindowManager ?: windowManager
        if (session.cancelled.get() || !isAfkActive || afkLockPending || wm == null ||
            afkOverlayRoot !== root || afkOverlayParams !== params
        ) {
            return false
        }
        afkPatrolWindowOverrideActive = true
        if (transparentBackground != null) {
            root.setBackgroundColor(if (transparentBackground) Color.TRANSPARENT else Color.BLACK)
            isAfkTransparentForPatrol = transparentBackground
        }
        if (session.touchPassThrough) {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        params.screenBrightness = 0.001f
        val ok = runCatching {
            wm.updateViewLayout(root, params)
            true
        }.getOrDefault(false)
        if (!ok) {
            afkPatrolWindowOverrideActive = false
        }
        session.applied.set(ok)
        return ok
    }

    private fun restorePatrolOverrideOnMain(session: AfkOverlayOverrideSession) {
        afkPatrolWindowOverrideActive = false
        if (afkOverlayRoot === session.root && afkOverlayParams === session.params) {
            // Remove ONLY the bit we added; never restore a stale flags snapshot.
            session.params.flags = session.params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            applyAfkOverlayDesiredPresentationOnMain(session.root, session.params)
        } else {
            isAfkTransparentForPatrol = false
        }
    }

    private fun <T> runWithAfkOverlayOverride(
        transparentBackground: Boolean?,
        touchPassThrough: Boolean,
        settleMs: Long,
        fallback: () -> T,
        block: () -> T,
    ): T {
        // Fast path without touching main thread: no AFK overlay present to intercept touch or pixels.
        if (!isAfkActive || afkOverlayRoot == null) return block()

        // Serialize overrides so capture and touch-pass-through sessions never interleave.
        return synchronized(afkPatrolOverrideLock) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                val session = AfkOverlayOverrideSession(
                    afkOverlayRoot ?: return@synchronized fallback(),
                    afkOverlayParams ?: return@synchronized fallback(),
                    touchPassThrough,
                )
                if (!applyPatrolOverrideOnMain(session, transparentBackground)) return@synchronized fallback()
                try {
                    return@synchronized block()
                } finally {
                    restorePatrolOverrideOnMain(session)
                }
            }

            val session = AfkOverlayOverrideSession(
                afkOverlayRoot ?: return@synchronized fallback(),
                afkOverlayParams ?: return@synchronized fallback(),
                touchPassThrough,
            )
            val applyLatch = CountDownLatch(1)
            handler.post {
                try {
                    applyPatrolOverrideOnMain(session, transparentBackground)
                } finally {
                    applyLatch.countDown()
                }
            }
            val appliedInTime = runCatching {
                applyLatch.await(600L, TimeUnit.MILLISECONDS)
            }.getOrDefault(false) && session.applied.get()

            if (!appliedInTime) {
                // Prevent a delayed main-thread runnable from applying after we gave up.
                session.cancelled.set(true)
                return@synchronized fallback()
            }

            try {
                if (settleMs > 0L) Thread.sleep(settleMs)
                // Bail out before side effects if the overlay was dismissed/replaced while settling.
                val stillCurrent = runCatching {
                    val checkLatch = CountDownLatch(1)
                    var current = false
                    handler.post {
                        try {
                            current = isAfkActive && !afkLockPending &&
                                afkOverlayRoot === session.root && afkOverlayParams === session.params
                        } finally {
                            checkLatch.countDown()
                        }
                    }
                    checkLatch.await(300L, TimeUnit.MILLISECONDS) && current
                }.getOrDefault(false)
                if (!stillCurrent) return@synchronized fallback()
                return@synchronized block()
            } finally {
                val restoredLatch = CountDownLatch(1)
                handler.post {
                    try {
                        restorePatrolOverrideOnMain(session)
                    } finally {
                        restoredLatch.countDown()
                    }
                }
                // If Service is destroying, onDestroy removes callbacks; timeout keeps worker bounded.
                runCatching { restoredLatch.await(800L, TimeUnit.MILLISECONDS) }
            }
        }
    }

    private fun dismissAfkOverlay(restoreOrb: Boolean, preserveManualStandby: Boolean = false) {
        if (!preserveManualStandby) {
            manualAfkStandbyArmed = false
            isAfkStandbyArmed = false
            afkAutoLockArmed = false
            afkLatestDrawElapsedMs = 0L
        }
        handler.removeCallbacks(afkFadeOutRunnable)
        handler.removeCallbacks(afkReassertRunnable)
        handler.removeCallbacks(afkDeferredLockRunnable)
        handler.removeCallbacks(afkPostLockDismissRunnable)
        afkPeekVisible = false
        afkLockPending = false
        afkOverlayAttachedAtElapsedMs = 0L
        afkPatrolWindowOverrideActive = false
        isAfkActive = false
        isAfkTransparentForPatrol = false
        afkHudContainer?.animate()?.cancel()
        afkUnlockHintTv?.animate()?.cancel()
        afkOverlayRoot?.let { view ->
            runCatching { (afkWindowManager ?: windowManager)?.removeView(view) }
        }
        afkOverlayRoot = null
        afkWindowManager = null
        afkOverlayUsesAccessibility = false
        afkOverlayParams = null
        afkHudContainer = null
        afkClockTv = null
        afkStatusTv = null
        afkSubStatusTv = null
        afkUnlockHintTv = null
        syncPatrolCapsuleUi()
        if (restoreOrb && currentSettings.floatingTriggerEnabled && roiOverlayContainer == null) {
            setOrbVisible(true)
            wakeOrbFromEdge(animate = false)
            scheduleAutoHide()
        }
    }

    // -------------------------------------------------------------------------
    // Floating Liquid-Glass Patrol Capsule (Q6)
    // Displays active patrol room, countdown seconds, phase status, and manual
    // 「下一间 / 暂停」 controls. Excludes its own bounds from OCR to avoid self-triggers.
    // -------------------------------------------------------------------------
    private fun computeNextPatrolWakeDelayMs(
        rooms: List<RoomWithEvent>,
        settings: AppSettings,
        patrolState: PatrolUiState,
        nowElapsed: Long,
        nowWall: Long,
    ): Long? {
        if (!settings.loopPatrolEnabled || settings.allPaused) return null
        var earliest: Long? = null
        if (patrolState.phase == PatrolPhase.ADVANCING_DELAY) {
            earliest = FloatingTickerPolicy.MIN_EVENT_WAKE_MS
        }
        if (LoopPatrolCoordinator.hasPendingPostDrawDialogSweep(rooms, settings, nowElapsed, nowWall)) {
            earliest = if (earliest == null) 1_000L else minOf(earliest, 1_000L)
        }
        for (entry in rooms) {
            val room = entry.room
            if (!room.enabled || room.linkExpired || !room.loopPatrolEnabled) continue
            val ev = entry.event ?: continue
            if (ev.status == EventStatus.CANCELLED || ev.status == EventStatus.NEEDS_CONFIRMATION) continue
            val settleInMs = ev.remainingMillisAt(nowElapsed, nowWall) + GiftQueuePlanner.POST_DRAW_SETTLE_MS
            if (settleInMs > 0L) {
                val wakeIn = (settleInMs + 80L).coerceAtLeast(FloatingTickerPolicy.MIN_EVENT_WAKE_MS)
                earliest = if (earliest == null) wakeIn else minOf(earliest, wakeIn)
            }
        }
        return earliest
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun syncPatrolCapsuleUi() {
        val patrol = currentPatrolState
        val shouldShow = patrol.isCapsuleVisible &&
            afkOverlayRoot == null &&
            roiOverlayContainer == null &&
            Settings.canDrawOverlays(this)

        if (!shouldShow) {
            dismissPatrolCapsule()
            return
        }

        val isDark = isDarkOverlay()
        val powerSaving = currentSettings.powerSavingModeEnabled
        if (patrolCapsuleDialog != null &&
            (patrolCapsuleLastDark != isDark || patrolCapsuleLastPowerSaving != powerSaving)
        ) {
            dismissPatrolCapsule()
        }

        if (patrolCapsuleDialog == null) {
            createAndShowPatrolCapsule(isDark, powerSaving)
        }

        // Update live text & controls in-place (zero window churn!)
        val dotColor = when (patrol.phase) {
            PatrolPhase.BADGE_DETECTED,
            PatrolPhase.WAITING_TASK_DONE,
            PatrolPhase.ADVANCING_DELAY,
            -> Color.parseColor("#16A34A")
            PatrolPhase.PAUSED,
            PatrolPhase.IDLE,
            -> Color.parseColor("#F59E0B")
            else -> Color.parseColor("#0A6CFF")
        }
        patrolDotDrawable?.setColor(dotColor)

        val titleText = patrol.activeRoomName ?: if (patrol.pendingCount > 0) {
            "循环队列 (${patrol.pendingCount}间)"
        } else {
            "循环巡检"
        }
        if (patrolRoomTv?.text?.toString() != titleText) {
            patrolRoomTv?.text = titleText
        }

        val secLeft = ((patrol.waitRemainingMs + 999L) / 1000L).toInt().coerceAtLeast(0)
        val timerText = when {
            patrol.phase == PatrolPhase.ADVANCING_DELAY -> "切换中"
            patrol.activeRoomId != null && secLeft > 0 -> "${secLeft}s"
            patrol.pendingCount > 0 -> "排${patrol.pendingCount}"
            else -> ""
        }
        patrolTimerTv?.let { tv ->
            tv.visibility = if (timerText.isNotEmpty()) View.VISIBLE else View.GONE
            if (tv.text?.toString() != timerText) tv.text = timerText
            tv.setTextColor(dotColor)
        }

        val statusSuffix = if (patrol.activeRoomId != null && patrol.pendingCount > 0) {
            "${patrol.statusText} · 余${patrol.pendingCount}间"
        } else {
            patrol.statusText
        }
        if (patrolStatusTv?.text?.toString() != statusSuffix) {
            patrolStatusTv?.text = statusSuffix
        }

        patrolNextBtn?.visibility = if (patrol.activeRoomId != null) View.VISIBLE else View.GONE
        val pauseLabel = if (patrol.phase == PatrolPhase.PAUSED) "继续" else "暂停"
        if (patrolPauseBtn?.text?.toString() != pauseLabel) {
            patrolPauseBtn?.text = pauseLabel
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createAndShowPatrolCapsule(isDark: Boolean, powerSaving: Boolean) {
        val dm = resources.displayMetrics
        val capsuleWidth = min(dm.widthPixels - dp(28), dp(352))
        val defaultY = dp(38)
        if (patrolCapsuleY < 0) patrolCapsuleY = defaultY

        val titleColor = if (isDark) Color.WHITE else Color.parseColor("#10141C")
        val subColor = if (isDark) Color.parseColor("#B8C4D4") else Color.parseColor("#515B6C")
        val pillBg = if (isDark) Color.parseColor("#2AFFFFFF") else Color.parseColor("#140F172A")
        val primaryPillBg = if (isDark) Color.parseColor("#380A6CFF") else Color.parseColor("#1C0A6CFF")
        val primaryPillFg = if (isDark) Color.parseColor("#8CC8FF") else Color.parseColor("#0A58F0")

        val card = SoftGlassCardLayout(this, isDark, dp(20).toFloat(), powerSaving).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(10), dp(8))
        }

        val dotDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#0A6CFF"))
        }
        val dotView = View(this).apply {
            background = dotDrawable
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                marginEnd = dp(9)
            }
        }

        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val roomTv = TextView(this).apply {
            setTextColor(titleColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
        }
        val timerTv = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
        }
        topRow.addView(roomTv)
        topRow.addView(timerTv)

        val statusTv = TextView(this).apply {
            setTextColor(subColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(1) }
        }
        infoCol.addView(topRow)
        infoCol.addView(statusTv)

        val nextBtn = TextView(this).apply {
            text = "下一间"
            setTextColor(primaryPillFg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(9), dp(5), dp(9), dp(5))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(primaryPillBg)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(6) }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                LoopPatrolCoordinator.skipToNext(this@FloatingTriggerService)
            }
        }

        val pauseBtn = TextView(this).apply {
            text = "暂停"
            setTextColor(titleColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(9), dp(5), dp(9), dp(5))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(pillBg)
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                LoopPatrolCoordinator.togglePause(this@FloatingTriggerService)
            }
        }

        card.addView(dotView)
        card.addView(infoCol)
        card.addView(nextBtn)
        card.addView(pauseBtn)

        val dlg = createGlassDialog(
            widthPx = capsuleWidth,
            heightPx = WindowManager.LayoutParams.WRAP_CONTENT,
            xPx = 0,
            yPx = patrolCapsuleY,
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            cornerRadiusPx = dp(20).toFloat(),
            isOval = false,
            blurRadiusDp = 10,
            extraFlags = WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            contentView = card,
        )

        // Allow vertical dragging of capsule on info area so user can reposition freely
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var downRawY = 0f
        var startY = patrolCapsuleY
        var dragging = false
        infoCol.setOnTouchListener { _, event ->
            val win = dlg.window ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawY = event.rawY
                    startY = patrolCapsuleY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = event.rawY - downRawY
                    if (!dragging && abs(dy) > touchSlop) dragging = true
                    if (dragging) {
                        val maxY = (dm.heightPixels - dp(120)).coerceAtLeast(dp(38))
                        patrolCapsuleY = (startY + dy.roundToInt()).coerceIn(dp(24), maxY)
                        val attrs = win.attributes
                        attrs.y = patrolCapsuleY
                        runCatching { win.attributes = attrs }
                        publishPatrolCapsuleExcludedRect()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    true
                }
                else -> false
            }
        }

        card.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (card.height > 0 && card.width > 0) {
                patrolCapsuleHeightPx = card.height
                patrolCapsuleWidthPx = card.width
                publishPatrolCapsuleExcludedRect()
            }
        }

        patrolCapsuleDialog = dlg
        patrolDotDrawable = dotDrawable
        patrolRoomTv = roomTv
        patrolTimerTv = timerTv
        patrolStatusTv = statusTv
        patrolNextBtn = nextBtn
        patrolPauseBtn = pauseBtn
        patrolCapsuleLastDark = isDark
        patrolCapsuleLastPowerSaving = powerSaving
        patrolCapsuleWidthPx = capsuleWidth
        patrolCapsuleHeightPx = dp(52)

        runCatching { dlg.show() }
        publishPatrolCapsuleExcludedRect()
    }

    private fun publishPatrolCapsuleExcludedRect() {
        val (sw, sh) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager?.maximumWindowMetrics?.bounds
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                bounds.width().toFloat() to bounds.height().toFloat()
            } else {
                val dm = resources.displayMetrics
                dm.widthPixels.toFloat().coerceAtLeast(1f) to dm.heightPixels.toFloat().coerceAtLeast(1f)
            }
        } else {
            val dm = resources.displayMetrics
            dm.widthPixels.toFloat().coerceAtLeast(1f) to dm.heightPixels.toFloat().coerceAtLeast(1f)
        }
        val cw = patrolCapsuleWidthPx.toFloat().coerceAtLeast(dp(200).toFloat())
        val ch = patrolCapsuleHeightPx.toFloat().coerceAtLeast(dp(48).toFloat())
        val left = ((sw - cw) * 0.5f / sw).coerceIn(0f, 1f)
        val right = ((sw + cw) * 0.5f / sw).coerceIn(0f, 1f)
        val top = (patrolCapsuleY / sh).coerceIn(0f, 1f)
        val bottom = ((patrolCapsuleY + ch) / sh).coerceIn(0f, 1f)
        LoopPatrolCoordinator.setCapsuleExcludedRect(NormalizedRect(left, top, right, bottom).clamped())
    }

    private fun dismissPatrolCapsule() {
        patrolCapsuleDialog?.let { dlg -> runCatching { dlg.dismiss() } }
        patrolCapsuleDialog = null
        patrolDotDrawable = null
        patrolRoomTv = null
        patrolTimerTv = null
        patrolStatusTv = null
        patrolNextBtn = null
        patrolPauseBtn = null
        patrolCapsuleLastDark = null
        patrolCapsuleLastPowerSaving = null
        LoopPatrolCoordinator.setCapsuleExcludedRect(null)
    }

    // -------------------------------------------------------------------------
    // Leibox-Inspired Liquid-Glass Top Alert Toast Banner
    // - Elastic underdamped spring arrival (omega=16, zeta=0.6, from=0.82 -> 1.0)
    // - Signature "swell & evaporate" exit (scale 1.0 -> 1.035, alpha 1 -> 0)
    // - Interactive up/left/right swipe dismissal + touch-to-pause timer
    // - Multi-alert queue with +N pill badge so rapid concurrent drops never clash
    // -------------------------------------------------------------------------
    private enum class DismissMode { IMMEDIATE, EVAPORATE, SWIPE_UP, SWIPE_LEFT, SWIPE_RIGHT }

    private fun enqueueAlertBanner(item: AlertToastItem) {
        // Keep OLED AFK screen 100% pure black; Douyin switches rooms silently underneath
        if (afkOverlayRoot != null) return
        val active = currentAlertItem
        if (active != null && alertBannerDialog != null) {
            // Newest alert takes front; previous active waits right behind in stack
            pendingAlertQueue.addFirst(active)
            while (pendingAlertQueue.size > 4) pendingAlertQueue.removeLast()
            dismissAlertBanner(DismissMode.IMMEDIATE, showNext = false)
        }
        presentAlertBanner(item)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun presentAlertBanner(item: AlertToastItem) {
        alertBannerAnimator?.cancel()
        alertBannerAnimator = null
        currentAlertItem = item

        val dm = resources.displayMetrics
        val isDark = isDarkOverlay()
        val bannerWidth = min(dm.widthPixels - dp(28), dp(364))
        val baseY = if (patrolCapsuleDialog != null) dp(104) else dp(52)

        val titleColor = if (isDark) Color.WHITE else Color.parseColor("#10141C")
        val subColor = if (isDark) Color.parseColor("#B8C4D4") else Color.parseColor("#515B6C")
        val closeBg = if (isDark) Color.parseColor("#24FFFFFF") else Color.parseColor("#120F172A")
        val queueBadgeBg = if (isDark) Color.parseColor("#320A6CFF") else Color.parseColor("#180A6CFF")
        val queueBadgeFg = if (isDark) Color.parseColor("#7CC0FF") else Color.parseColor("#0A58F0")

        val card = SoftGlassCardLayout(this, isDark, dp(22).toFloat(), currentSettings.powerSavingModeEnabled).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        // Semantic bell icon badge (Leibox GlassToast TypeIcon aesthetic)
        val iconBadge = AlertBellBadgeView(this, isDark).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                marginEnd = dp(10)
            }
        }

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10)
            }
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(this).apply {
            text = item.title
            setTextColor(titleColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleRow.addView(titleTv)

        if (pendingAlertQueue.isNotEmpty()) {
            val stackBadge = TextView(this).apply {
                text = "+${pendingAlertQueue.size}"
                setTextColor(queueBadgeFg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setPadding(dp(7), dp(1), dp(7), dp(1))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(9).toFloat()
                    setColor(queueBadgeBg)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(6) }
            }
            titleRow.addView(stackBadge)
        }

        val subTv = TextView(this).apply {
            text = item.subtitle
            setTextColor(subColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2) }
        }
        textCol.addView(titleRow)
        if (item.subtitle.isNotBlank()) {
            textCol.addView(subTv)
        }

        card.addView(iconBadge)
        card.addView(textCol)

        if (!item.jumpUrl.isNullOrBlank()) {
            val jumpSphere = LiquidGlassSphereView(this, isDark, currentSettings.powerSavingModeEnabled).apply {
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                    marginEnd = dp(8)
                }
                setOnClickListener {
                    pendingAlertQueue.clear()
                    dismissAlertBanner(DismissMode.EVAPORATE, showNext = false)
                    launchDouyin(item.jumpUrl)
                }
            }
            card.addView(jumpSphere)
        }

        val closeBtn = TextView(this).apply {
            text = "×"
            gravity = Gravity.CENTER
            setTextColor(titleColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            includeFontPadding = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(closeBg)
            }
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
            setOnClickListener { dismissAlertBanner(DismissMode.EVAPORATE, showNext = true) }
        }
        card.addView(closeBtn)

        val dlg = createGlassDialog(
            widthPx = bannerWidth,
            heightPx = WindowManager.LayoutParams.WRAP_CONTENT,
            xPx = 0,
            yPx = baseY,
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            cornerRadiusPx = dp(22).toFloat(),
            isOval = false,
            blurRadiusDp = 10,
            extraFlags = WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            contentView = card,
        )

        // Interactive swipe-to-dismiss (up / left / right) + touch-to-pause timer
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var dragging = false
        var lockAxis = 0 // 0 = undecided, 1 = horizontal, 2 = vertical
        card.setOnTouchListener { _, event ->
            val win = dlg.window ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    handler.removeCallbacks(alertBannerAutoDismiss)
                    alertBannerAnimator?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    dragging = false
                    lockAxis = 0
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        lockAxis = if (abs(dx) > abs(dy)) 1 else 2
                    }
                    if (dragging) {
                        val attrs = win.attributes
                        if (lockAxis == 1) {
                            attrs.x = dx.roundToInt()
                            attrs.y = baseY
                            attrs.alpha = (1f - abs(dx) / (bannerWidth * 0.9f)).coerceIn(0.25f, 1f)
                        } else {
                            // Allow free upward drag, gentle rubber-band resistance downward
                            val clampedDy = if (dy < 0f) dy else dy * 0.22f
                            attrs.x = 0
                            attrs.y = (baseY + clampedDy).roundToInt()
                            attrs.alpha = if (dy < 0f) {
                                (1f - abs(dy) / dp(110).toFloat()).coerceIn(0.25f, 1f)
                            } else {
                                1f
                            }
                        }
                        runCatching { win.attributes = attrs }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val isUp = event.actionMasked == MotionEvent.ACTION_UP
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (dragging) {
                        val attrs = win.attributes
                        when {
                            isUp && lockAxis == 1 && dx < -dp(54) ->
                                dismissAlertBanner(DismissMode.SWIPE_LEFT, showNext = true)
                            isUp && lockAxis == 1 && dx > dp(54) ->
                                dismissAlertBanner(DismissMode.SWIPE_RIGHT, showNext = true)
                            isUp && lockAxis == 2 && dy < -dp(34) ->
                                dismissAlertBanner(DismissMode.SWIPE_UP, showNext = true)
                            else -> {
                                // Smooth spring snap-back + resume auto-dismiss timer
                                val sx = attrs.x
                                val sy = attrs.y
                                val sa = attrs.alpha
                                alertBannerAnimator?.cancel()
                                alertBannerAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                                    duration = 240L
                                    interpolator = smoothOutInterpolator
                                    addUpdateListener { anim ->
                                        val f = anim.animatedValue as Float
                                        val a = win.attributes
                                        a.x = (sx * (1f - f)).roundToInt()
                                        a.y = (sy + (baseY - sy) * f).roundToInt()
                                        a.alpha = sa + (1f - sa) * f
                                        runCatching { win.attributes = a }
                                    }
                                    start()
                                }
                                handler.removeCallbacks(alertBannerAutoDismiss)
                                handler.postDelayed(alertBannerAutoDismiss, ALERT_BANNER_DURATION_MS)
                            }
                        }
                    } else if (isUp && !item.jumpUrl.isNullOrBlank()) {
                        pendingAlertQueue.clear()
                        dismissAlertBanner(DismissMode.EVAPORATE, showNext = false)
                        launchDouyin(item.jumpUrl)
                    } else {
                        handler.removeCallbacks(alertBannerAutoDismiss)
                        handler.postDelayed(alertBannerAutoDismiss, ALERT_BANNER_DURATION_MS)
                    }
                    dragging = false
                    true
                }
                else -> false
            }
        }

        alertBannerDialog = dlg
        alertBannerCard = card
        if (currentSettings.powerSavingModeEnabled) {
            runCatching { dlg.show() }
            triggerAlertHapticPulse()
        } else {
            card.scaleX = 0.82f
            card.scaleY = 0.82f
            dlg.window?.let { win ->
                val attrs = win.attributes
                attrs.alpha = 0f
                attrs.y = baseY - dp(22)
                win.attributes = attrs
            }
            runCatching { dlg.show() }
            triggerAlertHapticPulse()

            // Leibox ARRIVE analytical underdamped spring: omega=16 rad/s, zeta=0.6
            val omega = 16.0
            val zeta = 0.60
            val wd = omega * sqrt(1.0 - zeta * zeta)
            val totalSec = 0.56
            alertBannerAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = (totalSec * 1000.0).toLong()
                interpolator = LinearInterpolator()
                addUpdateListener { anim ->
                    val frac = anim.animatedValue as Float
                    val t = frac * totalSec
                    val springVal = if (frac >= 0.999f) {
                        1f
                    } else {
                        (1.0 - exp(-zeta * omega * t) * (cos(wd * t) + (zeta * omega / wd) * sin(wd * t))).toFloat()
                    }
                    val s = (0.82f + 0.18f * springVal).coerceIn(0.8f, 1.07f)
                    card.scaleX = s
                    card.scaleY = s
                    val alphaVal = (t / 0.19).toFloat().coerceIn(0f, 1f)
                    val easedAlpha = alphaVal * alphaVal * (3f - 2f * alphaVal)
                    dlg.window?.let { win ->
                        val a = win.attributes
                        a.y = (baseY - dp(22) * (1f - springVal.coerceIn(0f, 1.06f))).roundToInt()
                        a.alpha = easedAlpha
                        runCatching { win.attributes = a }
                    }
                }
                start()
            }
        }

        handler.removeCallbacks(alertBannerAutoDismiss)
        handler.postDelayed(alertBannerAutoDismiss, ALERT_BANNER_DURATION_MS)
    }

    @Suppress("DEPRECATION")
    private fun triggerAlertHapticPulse() {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                getSystemService(Vibrator::class.java)
            } ?: return
            if (!vibrator.hasVibrator()) return
            val pattern = longArrayOf(0L, 160L, 100L, 180L)
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
        }
    }

    private fun dismissAlertBanner(mode: DismissMode, showNext: Boolean) {
        handler.removeCallbacks(alertBannerAutoDismiss)
        alertBannerAnimator?.cancel()
        alertBannerAnimator = null
        val dlg = alertBannerDialog ?: return
        val card = alertBannerCard
        alertBannerDialog = null
        alertBannerCard = null
        currentAlertItem = null

        val finish = {
            runCatching { dlg.dismiss() }
            val next = if (showNext) pendingAlertQueue.removeFirstOrNull() else null
            if (next != null) {
                presentAlertBanner(next)
            } else if (!currentSettings.floatingTriggerEnabled &&
                !currentSettings.loopPatrolEnabled &&
                orbDialog == null &&
                roiOverlayContainer == null &&
                patrolCapsuleDialog == null
            ) {
                stopSelf()
            }
        }

        val win = dlg.window
        if (mode == DismissMode.IMMEDIATE || currentSettings.powerSavingModeEnabled || card == null || win == null) {
            finish()
            return
        }

        val startX = win.attributes.x
        val startY = win.attributes.y
        val startAlpha = win.attributes.alpha
        val dm = resources.displayMetrics

        when (mode) {
            DismissMode.EVAPORATE -> {
                // Leibox LEAVE signature: gently swell 1.0 -> 1.035 as glass evaporates cleanly
                alertBannerAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 165L
                    interpolator = DecelerateInterpolator()
                    addUpdateListener { anim ->
                        val f = anim.animatedValue as Float
                        val s = 1f + 0.035f * f
                        card.scaleX = s
                        card.scaleY = s
                        val a = win.attributes
                        a.alpha = (startAlpha * (1f - f)).coerceIn(0f, 1f)
                        a.y = (startY - dp(6) * f).roundToInt()
                        runCatching { win.attributes = a }
                    }
                    addListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: android.animation.Animator) {
                            finish()
                        }
                    })
                    start()
                }
            }
            DismissMode.SWIPE_LEFT, DismissMode.SWIPE_RIGHT, DismissMode.SWIPE_UP -> {
                val targetX = when (mode) {
                    DismissMode.SWIPE_LEFT -> -dm.widthPixels
                    DismissMode.SWIPE_RIGHT -> dm.widthPixels
                    else -> startX
                }
                val targetY = if (mode == DismissMode.SWIPE_UP) -dp(130) else startY
                alertBannerAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 215L
                    interpolator = toastSwipeOutInterpolator
                    addUpdateListener { anim ->
                        val f = anim.animatedValue as Float
                        val a = win.attributes
                        a.x = (startX + (targetX - startX) * f).roundToInt()
                        a.y = (startY + (targetY - startY) * f).roundToInt()
                        a.alpha = (startAlpha * (1f - f)).coerceIn(0f, 1f)
                        runCatching { win.attributes = a }
                    }
                    addListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: android.animation.Animator) {
                            finish()
                        }
                    })
                    start()
                }
            }
            DismissMode.IMMEDIATE -> finish()
        }
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        handler.removeCallbacksAndMessages(null)
        edgeAnimator?.cancel()
        spinAnimator?.cancel()
        alertBannerAnimator?.cancel()
        pendingAlertQueue.clear()
        serviceScope.cancel()
        hideGesturePreview()
        dismissAfkOverlay(restoreOrb = false)
        dismissPatrolCapsule()
        dismissAlertBanner(DismissMode.IMMEDIATE, showNext = false)
        dismissSubOrbMenu(scheduleHide = false)
        dismissRoomListGlassOverlay(scheduleHide = false)
        roiOverlayContainer?.let { view ->
            runCatching { windowManager?.removeView(view) }
        }
        roiOverlayContainer = null
        orbDialog?.let { dlg -> runCatching { dlg.dismiss() } }
        orbDialog = null
        orbView = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private class AlertBellBadgeView(
        context: Context,
        private val isDark: Boolean,
    ) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) Color.parseColor("#2B38BDF8") else Color.parseColor("#180A6CFF")
            style = Paint.Style.FILL
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) Color.parseColor("#4438BDF8") else Color.parseColor("#280A6CFF")
            style = Paint.Style.STROKE
            strokeWidth = dpF(0.9f)
        }
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) Color.parseColor("#7CC0FF") else Color.parseColor("#0A6CFF")
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = dpF(1.75f)
        }
        private val bellPath = Path()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width * 0.5f
            val cy = height * 0.5f
            val r = min(cx, cy) - dpF(0.5f)
            if (r <= 0f) return

            canvas.drawCircle(cx, cy, r, bgPaint)
            canvas.drawCircle(cx, cy, r - dpF(0.45f), ringPaint)

            // Crisp vector notification bell centered inside badge
            val s = r / 11f
            bellPath.reset()
            bellPath.moveTo(cx - 4.4f * s, cy + 2.3f * s)
            bellPath.cubicTo(
                cx - 3.6f * s, cy + 1.2f * s,
                cx - 3.5f * s, cy - 1.0f * s,
                cx - 3.5f * s, cy - 1.7f * s,
            )
            bellPath.cubicTo(
                cx - 3.5f * s, cy - 3.8f * s,
                cx - 1.9f * s, cy - 5.2f * s,
                cx, cy - 5.2f * s,
            )
            bellPath.cubicTo(
                cx + 1.9f * s, cy - 5.2f * s,
                cx + 3.5f * s, cy - 3.8f * s,
                cx + 3.5f * s, cy - 1.7f * s,
            )
            bellPath.cubicTo(
                cx + 3.5f * s, cy - 1.0f * s,
                cx + 3.6f * s, cy + 1.2f * s,
                cx + 4.4f * s, cy + 2.3f * s,
            )
            bellPath.close()
            canvas.drawPath(bellPath, iconPaint)
            // Bell clapper
            canvas.drawArc(
                cx - 1.6f * s,
                cy + 2.4f * s,
                cx + 1.6f * s,
                cy + 5.0f * s,
                15f,
                150f,
                false,
                iconPaint,
            )
        }

        private fun dpF(value: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
    }

    private class SoftGlassCardLayout(
        context: Context,
        private val isDark: Boolean,
        private val cornerRadiusPx: Float,
        private val flatPowerSaving: Boolean = false,
    ) : LinearLayout(context) {
        private val density = resources.displayMetrics.density
        private val rect = RectF()
        private val domePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val specularRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.4f * density
        }
        private val hairlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.75f * density
            color = if (isDark) Color.parseColor("#2AFFFFFF") else Color.parseColor("#1C0F172A")
        }

        init {
            setWillNotDraw(false)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (flatPowerSaving || w <= 0 || h <= 0) return
            domePaint.shader = LinearGradient(
                0f,
                0f,
                0f,
                h * 0.28f,
                if (isDark) Color.parseColor("#24FFFFFF") else Color.parseColor("#6EFFFFFF"),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
            specularRimPaint.shader = LinearGradient(
                0f,
                0f,
                w.toFloat(),
                h.toFloat(),
                if (isDark) {
                    intArrayOf(
                        Color.parseColor("#88FFFFFF"),
                        Color.parseColor("#1EFFFFFF"),
                        Color.parseColor("#56FFFFFF"),
                    )
                } else {
                    intArrayOf(
                        Color.parseColor("#FFFFFFFF"),
                        Color.parseColor("#44FFFFFF"),
                        Color.parseColor("#D4FFFFFF"),
                    )
                },
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP,
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            if (!flatPowerSaving) {
                rect.set(0f, 0f, w, h)
                canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, domePaint)
                val inset = specularRimPaint.strokeWidth * 0.5f
                rect.set(inset, inset, w - inset, h - inset)
                canvas.drawRoundRect(rect, cornerRadiusPx - inset, cornerRadiusPx - inset, specularRimPaint)
            }
            val hInset = hairlinePaint.strokeWidth * 0.5f
            rect.set(hInset, hInset, w - hInset, h - hInset)
            canvas.drawRoundRect(rect, cornerRadiusPx - hInset, cornerRadiusPx - hInset, hairlinePaint)
        }
    }

    // -------------------------------------------------------------------------
    // Luminous Soft-Light Glass Circle Painter (SoftActionWheel conic specular rim
    // + convex optical inner bevel + subtle dome sheen)
    // -------------------------------------------------------------------------
    private class SoftGlassCircleOverlay(
        private val density: Float,
        private var isDark: Boolean,
    ) {
        private val bevelGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val domePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val conicRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.45f * density
        }
        private val hairlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.55f * density
        }
        private val sweepMatrix = Matrix()

        fun setDark(dark: Boolean, w: Int, h: Int) {
            isDark = dark
            updateSize(w, h)
        }

        fun updateSize(w: Int, h: Int) {
            if (w <= 0 || h <= 0) return
            val cx = w * 0.5f
            val cy = h * 0.5f
            val r = min(cx, cy).coerceAtLeast(1f)

            // Convex inner optical bevel glow (bright luminous perimeter ring -> 3D glass thickness)
            bevelGlowPaint.shader = RadialGradient(
                cx,
                cy,
                r,
                if (isDark) {
                    intArrayOf(
                        Color.TRANSPARENT,
                        Color.parseColor("#08FFFFFF"),
                        Color.parseColor("#2AFFFFFF"),
                        Color.parseColor("#44FFFFFF"),
                    )
                } else {
                    intArrayOf(
                        Color.TRANSPARENT,
                        Color.parseColor("#10FFFFFF"),
                        Color.parseColor("#54FFFFFF"),
                        Color.parseColor("#9EFFFFFF"),
                    )
                },
                floatArrayOf(0f, 0.68f, 0.88f, 1f),
                Shader.TileMode.CLAMP,
            )

            // Delicate top sunlit crescent reflection
            domePaint.shader = LinearGradient(
                0f,
                0f,
                0f,
                h * 0.52f,
                if (isDark) Color.parseColor("#32FFFFFF") else Color.parseColor("#8CFFFFFF"),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )

            // SoftActionWheel conic metallic-light specular rim (alternating bright pearl & cool silver)
            val sweepColors = if (isDark) {
                intArrayOf(
                    Color.parseColor("#A8FFFFFF"),
                    Color.parseColor("#24FFFFFF"),
                    Color.parseColor("#78FFFFFF"),
                    Color.parseColor("#22FFFFFF"),
                    Color.parseColor("#A8FFFFFF"),
                )
            } else {
                intArrayOf(
                    Color.parseColor("#FFFFFFFF"),
                    Color.parseColor("#78CBD5E1"),
                    Color.parseColor("#F5FFFFFF"),
                    Color.parseColor("#6EC4CFDF"),
                    Color.parseColor("#FFFFFFFF"),
                )
            }
            val sweep = SweepGradient(cx, cy, sweepColors, floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f))
            sweepMatrix.setRotate(-135f, cx, cy)
            sweep.setLocalMatrix(sweepMatrix)
            conicRimPaint.shader = sweep

            hairlinePaint.color = if (isDark) Color.parseColor("#2CFFFFFF") else Color.parseColor("#1D0F172A")
        }

        fun draw(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            if (r <= 0f) return
            canvas.drawCircle(cx, cy, r, bevelGlowPaint)
            canvas.drawCircle(cx, cy, r, domePaint)
            canvas.drawCircle(cx, cy, r - conicRimPaint.strokeWidth * 0.5f, conicRimPaint)
            canvas.drawCircle(cx, cy, r - hairlinePaint.strokeWidth * 0.5f, hairlinePaint)
        }
    }

    /**
     * Circular Cobalt-Blue Liquid-Glass Arrow Sphere for the floating room-list overlay.
     * Runs the exact AGSL `LiquidGlassSphereShader` on API 33+ (matching MonitorScreen),
     * with clean layered Canvas fallback on API 30-32. Icon-only (→), no Chinese text.
     */
    private class LiquidGlassSphereView(
        context: Context,
        private val isDark: Boolean,
        private val flatPowerSaving: Boolean = false,
    ) : View(context) {
        private val runtimeShader: RuntimeShader? = if (!flatPowerSaving && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            RuntimeShader(LiquidGlassSphereShader.SOURCE)
        } else {
            null
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val fallbackRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.3f)
        }
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = dpF(2.0f)
        }
        private val arrowPath = Path()
        private val refreshOval = RectF()
        private var pressAmount: Float = 0f
        private var expiredStyle: Boolean = false

        init {
            isClickable = true
            isFocusable = true
        }

        fun setExpiredStyle(expired: Boolean) {
            if (expiredStyle != expired) {
                expiredStyle = expired
                rebuildFallbackShaders(width, height)
                invalidate()
            }
        }

        override fun setPressed(pressed: Boolean) {
            super.setPressed(pressed)
            if (flatPowerSaving) return
            pressAmount = if (pressed) 1f else 0f
            animate()
                .scaleX(if (pressed) 0.90f else 1f)
                .scaleY(if (pressed) 0.90f else 1f)
                .setDuration(90L)
                .start()
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            rebuildFallbackShaders(w, h)
        }

        private fun rebuildFallbackShaders(w: Int, h: Int) {
            if (flatPowerSaving) {
                fillPaint.shader = null
                fillPaint.color = if (expiredStyle) Color.parseColor("#F0960A") else Color.parseColor("#0A6CFF")
                return
            }
            if (runtimeShader == null && w > 0 && h > 0) {
                val cx = w * 0.5f
                val cy = h * 0.5f
                val r = min(cx, cy)
                fillPaint.shader = RadialGradient(
                    cx,
                    cy,
                    r,
                    if (expiredStyle) {
                        intArrayOf(
                            Color.parseColor("#F0960A"),
                            Color.parseColor("#D97706"),
                            Color.parseColor("#FBBF24"),
                        )
                    } else {
                        intArrayOf(
                            Color.parseColor("#0A6CFF"),
                            Color.parseColor("#085CE2"),
                            Color.parseColor("#4C98FF"),
                        )
                    },
                    floatArrayOf(0f, 0.78f, 1f),
                    Shader.TileMode.CLAMP,
                )
                fallbackRimPaint.shader = LinearGradient(
                    0f,
                    0f,
                    w.toFloat(),
                    h.toFloat(),
                    intArrayOf(
                        Color.parseColor("#CCFFFFFF"),
                        Color.parseColor("#24FFFFFF"),
                        Color.parseColor("#88FFFFFF"),
                    ),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val cx = w * 0.5f
            val cy = h * 0.5f
            val r = min(cx, cy)
            if (r <= 0f) return

            if (flatPowerSaving) {
                fillPaint.shader = null
                fillPaint.color = if (expiredStyle) Color.parseColor("#F0960A") else Color.parseColor("#0A6CFF")
                canvas.drawCircle(cx, cy, r, fillPaint)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && runtimeShader != null) {
                runtimeShader.setFloatUniform("uSize", w, h)
                runtimeShader.setFloatUniform("uRadiusPx", r)
                if (expiredStyle) {
                    runtimeShader.setFloatUniform("uColor", 240f / 255f, 150f / 255f, 10f / 255f)
                } else {
                    runtimeShader.setFloatUniform("uColor", 10f / 255f, 108f / 255f, 1f)
                }
                if (isDark) {
                    runtimeShader.setFloatUniform("uSurface", 0.14f, 0.16f, 0.21f)
                } else {
                    runtimeShader.setFloatUniform("uSurface", 0.96f, 0.97f, 0.99f)
                }
                runtimeShader.setFloatUniform("uPress", pressAmount)
                fillPaint.shader = runtimeShader
                canvas.drawRect(0f, 0f, w, h, fillPaint)
            } else {
                canvas.drawCircle(cx, cy, r, fillPaint)
                canvas.drawCircle(cx, cy, r - dpF(0.8f), fallbackRimPaint)
            }

            val scale = r / 12f
            if (expiredStyle) {
                // Crisp clockwise circular refresh icon (matching AppIcons.Refresh)
                val arcR = 4.2f * scale
                refreshOval.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR)
                canvas.drawArc(refreshOval, 20f, 298f, false, arrowPaint)
                arrowPath.reset()
                arrowPath.moveTo(cx + 3.12f * scale, cy - 2.81f * scale)
                arrowPath.lineTo(cx + 3.90f * scale, cy - 2.00f * scale)
                arrowPath.moveTo(cx + 3.90f * scale, cy - 4.40f * scale)
                arrowPath.lineTo(cx + 3.90f * scale, cy - 2.00f * scale)
                arrowPath.lineTo(cx + 1.50f * scale, cy - 2.00f * scale)
                canvas.drawPath(arrowPath, arrowPaint)
            } else {
                // Optically centered crisp white right arrow (matching Leibox GlassActionButton)
                arrowPath.reset()
                arrowPath.moveTo(cx - 4.2f * scale, cy)
                arrowPath.lineTo(cx + 4.0f * scale, cy)
                arrowPath.moveTo(cx + 0.1f * scale, cy - 4.0f * scale)
                arrowPath.lineTo(cx + 4.1f * scale, cy)
                arrowPath.lineTo(cx + 0.1f * scale, cy + 4.0f * scale)
                canvas.drawPath(arrowPath, arrowPaint)
            }
        }

        private fun dpF(value: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
    }

    // -------------------------------------------------------------------------
    // Adaptive Luminous Soft-Glass Custom Views (In-Place Morph + 120 FPS GPU)
    // -------------------------------------------------------------------------
    private class OrbDialView(context: Context) : View(context) {
        private var display = OrbDialDisplay("", 0f, OrbTone.IDLE, false)
        private var indeterminateAngle: Float? = null
        private var isDark = false
        private var powerSaving = false
        private var closeMorph: Float = 0f

        private val softGlass = SoftGlassCircleOverlay(resources.displayMetrics.density, false)
        private val flatBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.0f)
        }
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(3.0f)
        }
        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = dpF(3.0f)
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = dpF(2.0f)
        }
        private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = dpF(2.2f)
        }
        private val arcRect = RectF()

        fun setDarkTheme(dark: Boolean) {
            isDark = dark
            updateShaders(width, height)
            invalidate()
        }

        fun setPowerSavingMode(enabled: Boolean) {
            if (powerSaving != enabled) {
                powerSaving = enabled
                updateShaders(width, height)
                invalidate()
            }
        }

        fun updateDisplay(newDisplay: OrbDialDisplay) {
            if (display != newDisplay) {
                display = newDisplay
                invalidate()
            }
        }

        fun setIndeterminateAngle(angle: Float?) {
            indeterminateAngle = angle
            invalidate()
        }

        /** Smoothly morphs interior directly between dial/clock (0f) and × (1f), zero + detour. */
        fun setCloseMorph(progress: Float) {
            val clamped = progress.coerceIn(0f, 1f)
            if (abs(closeMorph - clamped) > 0.002f) {
                closeMorph = clamped
                invalidate()
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            updateShaders(w, h)
        }

        private fun updateShaders(w: Int, h: Int) {
            if (w <= 0 || h <= 0) return
            if (!powerSaving) {
                softGlass.setDark(isDark, w, h)
            }
            flatBorderPaint.color = if (isDark) Color.parseColor("#38FFFFFF") else Color.parseColor("#240F172A")
            trackPaint.color = if (isDark) Color.parseColor("#2AFFFFFF") else Color.parseColor("#180F172A")
            iconPaint.color = if (isDark) Color.WHITE else Color.parseColor("#161922")
            crossPaint.color = if (isDark) Color.WHITE else Color.parseColor("#14171F")
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val outerR = min(cx, cy) - dpF(0.6f)
            if (outerR <= 0f) return

            if (powerSaving) {
                canvas.drawCircle(cx, cy, outerR - dpF(0.5f), flatBorderPaint)
            } else {
                // Luminous soft-light optical glass bevel + conic metallic-light specular rim
                softGlass.draw(canvas, cx, cy, outerR)
            }

            val m = closeMorph
            val dialVis = (1f - m * 1.45f).coerceIn(0f, 1f)
            val dialEase = dialVis * dialVis * (3f - 2f * dialVis)
            if (dialEase > 0.01f) {
                val dialScale = 0.62f + 0.38f * dialEase
                canvas.save()
                canvas.scale(dialScale, dialScale, cx, cy)

                // Outer progress track & sweep arc (skipped cleanly in Power-Saving Mode)
                if (!powerSaving) {
                    val ringR = outerR - dpF(5.0f)
                    arcRect.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR)
                    val baseTrackAlpha = if (isDark) 42 else 24
                    trackPaint.alpha = (baseTrackAlpha * dialEase).roundToInt()
                    canvas.drawCircle(cx, cy, ringR, trackPaint)

                    val accent = toneColor(display.tone, isDark)
                    val spin = indeterminateAngle
                    if (spin != null) {
                        arcPaint.color = accent
                        arcPaint.alpha = (255 * dialEase).roundToInt()
                        canvas.drawArc(arcRect, spin - 90f, 100f, false, arcPaint)
                    } else if (display.sweepDegrees > 0f) {
                        arcPaint.color = accent
                        arcPaint.alpha = (255 * dialEase).roundToInt()
                        canvas.drawArc(arcRect, -90f, display.sweepDegrees, false, arcPaint)
                    }
                }

                if (display.centerText.isNotEmpty()) {
                    val isShort = display.centerText.length <= 2
                    textPaint.textSize = dpF(if (isShort) 16.5f else 12.0f)
                    textPaint.color = when (display.tone) {
                        OrbTone.RED -> if (isDark) Color.parseColor("#FCA5A5") else Color.parseColor("#DC2626")
                        OrbTone.AMBER -> if (isDark) Color.parseColor("#FDE68A") else Color.parseColor("#B45309")
                        OrbTone.GREEN -> if (isDark) Color.WHITE else Color.parseColor("#11141C")
                        else -> if (isDark) Color.WHITE else Color.parseColor("#11141C")
                    }
                    textPaint.alpha = (255 * dialEase).roundToInt()
                    val fm = textPaint.fontMetrics
                    canvas.drawText(display.centerText, cx, cy - (fm.ascent + fm.descent) / 2f, textPaint)
                } else {
                    iconPaint.alpha = (255 * dialEase).roundToInt()
                    val ir = dpF(8.2f)
                    canvas.drawCircle(cx, cy, ir, iconPaint)
                    canvas.drawLine(cx, cy - dpF(4.0f), cx, cy, iconPaint)
                    canvas.drawLine(cx, cy, cx + dpF(3.2f), cy + dpF(2.1f), iconPaint)
                }
                canvas.restore()
            }

            // Direct smooth scale+fade morph into crisp × (never passes through +)
            val crossVis = ((m - 0.22f) / 0.78f).coerceIn(0f, 1f)
            val crossEase = 1f - (1f - crossVis) * (1f - crossVis)
            if (crossEase > 0.01f) {
                val crossScale = 0.56f + 0.44f * crossEase
                val gentleAngle = -18f * (1f - crossEase)
                crossPaint.alpha = (242 * crossEase).roundToInt()
                canvas.save()
                canvas.scale(crossScale, crossScale, cx, cy)
                canvas.rotate(gentleAngle, cx, cy)
                val d = dpF(6.0f)
                canvas.drawLine(cx - d, cy - d, cx + d, cy + d, crossPaint)
                canvas.drawLine(cx + d, cy - d, cx - d, cy + d, crossPaint)
                canvas.restore()
            }
        }

        private fun toneColor(tone: OrbTone, dark: Boolean): Int = when (tone) {
            OrbTone.IDLE -> Color.parseColor("#0A6CFF")
            OrbTone.GREEN -> if (dark) Color.parseColor("#4ADE80") else Color.parseColor("#16A34A")
            OrbTone.AMBER -> if (dark) Color.parseColor("#FBBF24") else Color.parseColor("#D97706")
            OrbTone.RED -> if (dark) Color.parseColor("#F87171") else Color.parseColor("#DC2626")
            OrbTone.SCANNING -> Color.parseColor("#F59E0B")
            OrbTone.FETCHING -> Color.parseColor("#14B8A6")
            OrbTone.WAITING_LINK -> Color.parseColor("#16A34A")
            OrbTone.QUICK_SAVED -> Color.parseColor("#16A34A")
            OrbTone.ERROR -> Color.parseColor("#EF4444")
        }

        private fun dpF(value: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
    }

    private enum class SubOrbKind { AFK, CAPTURE, FASTEST, ROI, CLOSE }
    private enum class SubOrbIconMode { AFK_MOON, SCAN, STOP, CLIPBOARD, ROI, CLOSE_POWER, TEXT_ONLY }

    private class SubOrbView(
        context: Context,
        kind: SubOrbKind,
        private val isDark: Boolean,
        private val flatPowerSaving: Boolean = false,
    ) : View(context) {
        private var mainLabel: String = when (kind) {
            SubOrbKind.AFK -> "息屏"
            SubOrbKind.CAPTURE -> "采集"
            SubOrbKind.FASTEST -> "暂无"
            SubOrbKind.ROI -> "区域"
            SubOrbKind.CLOSE -> "关闭"
        }
        private var subLabel: String = if (kind == SubOrbKind.FASTEST) "长按列表" else ""
        private var accentColor: Int = when (kind) {
            SubOrbKind.AFK -> if (isDark) Color.parseColor("#818CF8") else Color.parseColor("#4F46E5")
            SubOrbKind.CAPTURE -> if (isDark) Color.parseColor("#38BDF8") else Color.parseColor("#0A6CFF")
            SubOrbKind.FASTEST -> if (isDark) Color.parseColor("#4ADE80") else Color.parseColor("#15803D")
            SubOrbKind.ROI -> if (isDark) Color.parseColor("#A78BFA") else Color.parseColor("#7C3AED")
            SubOrbKind.CLOSE -> if (isDark) Color.parseColor("#F87171") else Color.parseColor("#DC2626")
        }
        private var iconMode: SubOrbIconMode = when (kind) {
            SubOrbKind.AFK -> SubOrbIconMode.AFK_MOON
            SubOrbKind.CAPTURE -> SubOrbIconMode.SCAN
            SubOrbKind.FASTEST -> SubOrbIconMode.TEXT_ONLY
            SubOrbKind.ROI -> SubOrbIconMode.ROI
            SubOrbKind.CLOSE -> SubOrbIconMode.CLOSE_POWER
        }

        private val softFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val flatBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.0f)
            color = if (isDark) Color.parseColor("#38FFFFFF") else Color.parseColor("#240F172A")
        }
        private val softGlass = SoftGlassCircleOverlay(resources.displayMetrics.density, isDark)
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = dpF(1.9f)
        }
        private val mainTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = if (isDark) Color.parseColor("#B8C4D4") else Color.parseColor("#5B6575")
        }
        private val path = Path()

        init {
            isClickable = true
            isFocusable = true
            if (!flatPowerSaving) {
                elevation = dpF(8f)
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setOval(0, 0, view.width, view.height)
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    outlineAmbientShadowColor = if (isDark) Color.parseColor("#66000000") else Color.parseColor("#2A0F172A")
                    outlineSpotShadowColor = if (isDark) Color.parseColor("#88000000") else Color.parseColor("#360F172A")
                }
            }
        }

        fun updateLabel(main: String, sub: String, accent: Int, mode: SubOrbIconMode) {
            if (mainLabel != main || subLabel != sub || accentColor != accent || iconMode != mode) {
                mainLabel = main
                subLabel = sub
                accentColor = accent
                iconMode = mode
                invalidate()
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (flatPowerSaving) {
                softFillPaint.shader = null
                softFillPaint.color = if (isDark) Color.parseColor("#FF202634") else Color.parseColor("#FFF7F9FC")
                return
            }
            if (w > 0 && h > 0) {
                // SoftActionWheel luminous pearlescent glass body
                softFillPaint.shader = LinearGradient(
                    0f,
                    0f,
                    0f,
                    h.toFloat(),
                    if (isDark) {
                        intArrayOf(
                            Color.parseColor("#E62A3142"),
                            Color.parseColor("#DB1A202D"),
                            Color.parseColor("#E2232A39"),
                        )
                    } else {
                        intArrayOf(
                            Color.parseColor("#F4FFFFFF"),
                            Color.parseColor("#E8F4F7FD"),
                            Color.parseColor("#F2FFFFFF"),
                        )
                    },
                    floatArrayOf(0f, 0.56f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            softGlass.updateSize(w, h)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val r = min(cx, cy) - dpF(0.6f)
            if (r <= 0f) return

            canvas.drawCircle(cx, cy, r, softFillPaint)
            if (flatPowerSaving) {
                canvas.drawCircle(cx, cy, r - dpF(0.5f), flatBorderPaint)
            } else {
                softGlass.draw(canvas, cx, cy, r)
            }

            if (iconMode == SubOrbIconMode.TEXT_ONLY) {
                mainTextPaint.textSize = dpF(if (mainLabel.length >= 5) 11.4f else 12.2f)
                mainTextPaint.color = accentColor
                mainTextPaint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                val fm = mainTextPaint.fontMetrics
                canvas.drawText(mainLabel, cx, cy - dpF(3.5f) - (fm.ascent + fm.descent) / 2f, mainTextPaint)

                if (subLabel.isNotEmpty()) {
                    subTextPaint.textSize = dpF(7.8f)
                    val sfm = subTextPaint.fontMetrics
                    canvas.drawText(subLabel, cx, cy + dpF(10.5f) - (sfm.ascent + sfm.descent) / 2f, subTextPaint)
                }
            } else {
                iconPaint.color = accentColor
                val iconCy = cy - dpF(7.5f)
                when (iconMode) {
                    SubOrbIconMode.AFK_MOON -> {
                        val s = dpF(6.4f)
                        path.reset()
                        path.moveTo(cx + s * 0.18f, iconCy - s * 0.92f)
                        path.cubicTo(
                            cx - s * 0.98f, iconCy - s * 0.80f,
                            cx - s * 1.05f, iconCy + s * 0.85f,
                            cx + s * 0.35f, iconCy + s * 0.90f,
                        )
                        path.cubicTo(
                            cx + s * 0.72f, iconCy + s * 0.90f,
                            cx + s * 0.92f, iconCy + s * 0.65f,
                            cx + s * 0.95f, iconCy + s * 0.42f,
                        )
                        path.cubicTo(
                            cx + s * 0.10f, iconCy + s * 0.56f,
                            cx - s * 0.25f, iconCy - s * 0.22f,
                            cx + s * 0.18f, iconCy - s * 0.92f,
                        )
                        path.close()
                        canvas.drawPath(path, iconPaint)
                    }
                    SubOrbIconMode.SCAN -> {
                        val s = dpF(6.5f)
                        val c = dpF(3.2f)
                        path.reset()
                        path.moveTo(cx - s, iconCy - s + c); path.lineTo(cx - s, iconCy - s); path.lineTo(cx - s + c, iconCy - s)
                        path.moveTo(cx + s - c, iconCy - s); path.lineTo(cx + s, iconCy - s); path.lineTo(cx + s, iconCy - s + c)
                        path.moveTo(cx - s, iconCy + s - c); path.lineTo(cx - s, iconCy + s); path.lineTo(cx - s + c, iconCy + s)
                        path.moveTo(cx + s - c, iconCy + s); path.lineTo(cx + s, iconCy + s); path.lineTo(cx + s, iconCy + s - c)
                        canvas.drawPath(path, iconPaint)
                        canvas.drawCircle(cx, iconCy, dpF(2.2f), iconPaint)
                    }
                    SubOrbIconMode.STOP -> {
                        val s = dpF(5f)
                        canvas.drawRoundRect(cx - s, iconCy - s, cx + s, iconCy + s, dpF(1.5f), dpF(1.5f), iconPaint)
                    }
                    SubOrbIconMode.CLIPBOARD -> {
                        val s = dpF(5.5f)
                        canvas.drawLine(cx - s, iconCy, cx - dpF(1.5f), iconCy + dpF(4f), iconPaint)
                        canvas.drawLine(cx - dpF(1.5f), iconCy + dpF(4f), cx + s, iconCy - dpF(4f), iconPaint)
                    }
                    SubOrbIconMode.ROI -> {
                        val s = dpF(6.2f)
                        canvas.drawRoundRect(cx - s, iconCy - dpF(4.8f), cx + s, iconCy + dpF(4.8f), dpF(1.8f), dpF(1.8f), iconPaint)
                        canvas.drawLine(cx - dpF(3.5f), iconCy, cx + dpF(3.5f), iconCy, iconPaint)
                    }
                    SubOrbIconMode.CLOSE_POWER -> {
                        val rIcon = dpF(6.0f)
                        val arcRect = RectF(cx - rIcon, iconCy - rIcon, cx + rIcon, iconCy + rIcon)
                        canvas.drawArc(arcRect, -50f, 280f, false, iconPaint)
                        canvas.drawLine(cx, iconCy - rIcon - dpF(1.2f), cx, iconCy - dpF(0.6f), iconPaint)
                    }
                    SubOrbIconMode.TEXT_ONLY -> Unit
                }
                mainTextPaint.textSize = dpF(10.5f)
                mainTextPaint.color = if (isDark) Color.WHITE else Color.parseColor("#161922")
                mainTextPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                val fm = mainTextPaint.fontMetrics
                canvas.drawText(mainLabel, cx, cy + dpF(10.5f) - (fm.ascent + fm.descent) / 2f, mainTextPaint)
            }
        }

        private fun dpF(value: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
    }

    private class RoiEditorOverlayView(
        context: Context,
        initialRect: NormalizedRect,
        private val onRectChanged: (NormalizedRect) -> Unit,
    ) : View(context) {
        private var rect = initialRect.clamped()
        private var dragMode = DragMode.NONE
        private var lastX = 0f
        private var lastY = 0f

        private val scrimPaint = Paint().apply {
            color = Color.parseColor("#88000000")
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#22C55E")
            style = Paint.Style.STROKE
            strokeWidth = dpF(2.5f)
        }
        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#55FFFFFF")
            style = Paint.Style.STROKE
            strokeWidth = dpF(1f)
        }
        private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#22C55E")
            style = Paint.Style.FILL
        }
        private val handleRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = dpF(2f)
        }
        private val boxPx = RectF()
        private val hitRadiusPx = dpF(28f)
        private val handleDrawRadiusPx = dpF(8f)

        fun getNormalizedRect(): NormalizedRect = rect.clamped()

        fun setNormalizedRect(newRect: NormalizedRect) {
            rect = newRect.clamped()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            boxPx.set(rect.left * w, rect.top * h, rect.right * w, rect.bottom * h)

            canvas.drawRect(0f, 0f, w, boxPx.top, scrimPaint)
            canvas.drawRect(0f, boxPx.bottom, w, h, scrimPaint)
            canvas.drawRect(0f, boxPx.top, boxPx.left, boxPx.bottom, scrimPaint)
            canvas.drawRect(boxPx.right, boxPx.top, w, boxPx.bottom, scrimPaint)

            val midY = boxPx.centerY()
            val midX = boxPx.centerX()
            canvas.drawLine(boxPx.left, midY, boxPx.right, midY, gridPaint)
            canvas.drawLine(midX, boxPx.top, midX, boxPx.bottom, gridPaint)

            canvas.drawRect(boxPx, borderPaint)

            drawHandle(canvas, boxPx.left, boxPx.top)
            drawHandle(canvas, boxPx.right, boxPx.top)
            drawHandle(canvas, boxPx.left, boxPx.bottom)
            drawHandle(canvas, boxPx.right, boxPx.bottom)
        }

        private fun drawHandle(canvas: Canvas, cx: Float, cy: Float) {
            canvas.drawCircle(cx, cy, handleDrawRadiusPx, handlePaint)
            canvas.drawCircle(cx, cy, handleDrawRadiusPx, handleRingPaint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val w = width.toFloat().coerceAtLeast(1f)
            val h = height.toFloat().coerceAtLeast(1f)
            val x = event.x
            val y = event.y

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val l = rect.left * w
                    val t = rect.top * h
                    val r = rect.right * w
                    val b = rect.bottom * h
                    dragMode = when {
                        dist(x, y, l, t) <= hitRadiusPx -> DragMode.TL
                        dist(x, y, r, t) <= hitRadiusPx -> DragMode.TR
                        dist(x, y, l, b) <= hitRadiusPx -> DragMode.BL
                        dist(x, y, r, b) <= hitRadiusPx -> DragMode.BR
                        x in (l - dpF(8f))..(r + dpF(8f)) && y in (t - dpF(8f))..(b + dpF(8f)) -> DragMode.MOVE
                        else -> DragMode.NONE
                    }
                    lastX = x
                    lastY = y
                    return dragMode != DragMode.NONE
                }
                MotionEvent.ACTION_MOVE -> {
                    if (dragMode == DragMode.NONE) return false
                    val dx = (x - lastX) / w
                    val dy = (y - lastY) / h
                    lastX = x
                    lastY = y

                    val updated = when (dragMode) {
                        DragMode.MOVE -> {
                            val rw = rect.width
                            val rh = rect.height
                            val nl = (rect.left + dx).coerceIn(0f, 1f - rw)
                            val nt = (rect.top + dy).coerceIn(0f, 1f - rh)
                            NormalizedRect(nl, nt, nl + rw, nt + rh)
                        }
                        DragMode.TL -> NormalizedRect(
                            left = (rect.left + dx).coerceIn(0f, rect.right - MIN_WIDTH),
                            top = (rect.top + dy).coerceIn(0f, rect.bottom - MIN_HEIGHT),
                            right = rect.right,
                            bottom = rect.bottom,
                        )
                        DragMode.TR -> NormalizedRect(
                            left = rect.left,
                            top = (rect.top + dy).coerceIn(0f, rect.bottom - MIN_HEIGHT),
                            right = (rect.right + dx).coerceIn(rect.left + MIN_WIDTH, 1f),
                            bottom = rect.bottom,
                        )
                        DragMode.BL -> NormalizedRect(
                            left = (rect.left + dx).coerceIn(0f, rect.right - MIN_WIDTH),
                            top = rect.top,
                            right = rect.right,
                            bottom = (rect.bottom + dy).coerceIn(rect.top + MIN_HEIGHT, 1f),
                        )
                        DragMode.BR -> NormalizedRect(
                            left = rect.left,
                            top = rect.top,
                            right = (rect.right + dx).coerceIn(rect.left + MIN_WIDTH, 1f),
                            bottom = (rect.bottom + dy).coerceIn(rect.top + MIN_HEIGHT, 1f),
                        )
                        DragMode.NONE -> rect
                    }
                    rect = updated.clamped()
                    onRectChanged(rect)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragMode = DragMode.NONE
                    return true
                }
                else -> return false
            }
        }

        private fun dist(x1: Float, y1: Float, x2: Float, y2: Float): Float =
            hypot((x1 - x2).toDouble(), (y1 - y2).toDouble()).toFloat()

        private fun dpF(value: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

        private enum class DragMode { NONE, MOVE, TL, TR, BL, BR }

        companion object {
            private const val MIN_WIDTH = 0.08f
            private const val MIN_HEIGHT = 0.03f
        }
    }

    companion object {
        const val ACTION_OPEN_ROI_EDITOR = "com.example.giftbag.OPEN_ROI_EDITOR"
        const val ACTION_SHOW_ALERT_BANNER = "com.example.giftbag.SHOW_ALERT_BANNER"
        const val ACTION_REASSERT_AFK = "com.example.giftbag.REASSERT_AFK"
        const val ACTION_PATROL_STATE_CHANGED = "com.example.giftbag.PATROL_STATE_CHANGED"

        @Volatile
        private var activeInstance: FloatingTriggerService? = null

        @Volatile
        var isAfkActive: Boolean = false
            private set

        @Volatile
        var isAfkStandbyArmed: Boolean = false
            private set

        @Volatile
        var isAfkTransparentForPatrol: Boolean = false
            private set

        private const val EXTRA_ALERT_TITLE = "alert_title"
        private const val EXTRA_ALERT_SUBTITLE = "alert_subtitle"
        private const val EXTRA_ALERT_URL = "alert_url"
        private const val ALERT_BANNER_DURATION_MS = 6500L
        private const val ORB_SIZE_DP = 54
        private const val SUB_ORB_SIZE_DP = 56
        private const val EDGE_MARGIN_DP = 8
        private const val SWIPE_THRESHOLD_DP = 34
        private const val LONG_PRESS_MOVE_MS = 320L
        private const val AUTO_HIDE_DELAY_MS = 5000L
        private const val AFK_PEEK_DURATION_MS = 3000L
        private const val AFK_INITIAL_HINT_DURATION_MS = 1800L

        // SoftActionWheel exact spring constants (Leibox soft variant, pure GPU 120 FPS)
        private const val WHEEL_TARGET_RADIUS_DP = 108
        private const val WHEEL_FROM_RADIUS_DP = 148
        private const val WHEEL_OPEN_STIFFNESS = 204.0625f
        private const val WHEEL_OPEN_DAMPING = 15.5f
        private const val WHEEL_CLOSE_STIFFNESS = 820f
        private const val WHEEL_CLOSE_DAMPING = 57f
        private const val WHEEL_OPEN_GAP_SEC = 0.015f
        private const val WHEEL_FADE_IN_SEC = 0.10f
        private const val WHEEL_FADE_OUT_SEC = 0.14f

        fun sync(context: Context, enabled: Boolean) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, FloatingTriggerService::class.java)
            if (enabled && Settings.canDrawOverlays(appContext)) {
                runCatching { appContext.startService(intent) }
            } else {
                runCatching { appContext.stopService(intent) }
            }
        }

        fun openRoiEditor(context: Context) {
            val appContext = context.applicationContext
            if (!Settings.canDrawOverlays(appContext)) return
            val intent = Intent(appContext, FloatingTriggerService::class.java).apply {
                action = ACTION_OPEN_ROI_EDITOR
            }
            runCatching { appContext.startService(intent) }
        }

        fun reassertAfkBlackScreen(context: Context) {
            if (!isAfkActive) return
            activeInstance?.let { svc ->
                svc.handler.post { svc.scheduleAfkReassertBurst() }
                return
            }
            val appContext = context.applicationContext
            val intent = Intent(appContext, FloatingTriggerService::class.java).apply {
                action = ACTION_REASSERT_AFK
            }
            runCatching { appContext.startService(intent) }
        }

        fun showAlertBanner(
            context: Context,
            title: String,
            subtitle: String,
            jumpUrl: String?,
        ) {
            val appContext = context.applicationContext
            if (!Settings.canDrawOverlays(appContext)) return
            activeInstance?.let { svc ->
                svc.handler.post { svc.enqueueAlertBanner(AlertToastItem(title, subtitle, jumpUrl)) }
                return
            }
            val intent = Intent(appContext, FloatingTriggerService::class.java).apply {
                action = ACTION_SHOW_ALERT_BANNER
                putExtra(EXTRA_ALERT_TITLE, title)
                putExtra(EXTRA_ALERT_SUBTITLE, subtitle)
                if (!jumpUrl.isNullOrBlank()) {
                    putExtra(EXTRA_ALERT_URL, jumpUrl)
                }
            }
            runCatching { appContext.startService(intent) }
        }

        fun notifyPatrolStateChanged(context: Context) {
            activeInstance?.let { svc ->
                svc.handler.post { svc.applyPatrolStateFromExternal() }
                return
            }
            val appContext = context.applicationContext
            if (!Settings.canDrawOverlays(appContext)) return
            val intent = Intent(appContext, FloatingTriggerService::class.java).apply {
                action = ACTION_PATROL_STATE_CHANGED
            }
            runCatching { appContext.startService(intent) }
        }

        fun notifyAccessibilityServiceChanged() {
            activeInstance?.let { svc ->
                svc.handler.post { svc.handleAccessibilityServiceChanged() }
            }
        }

        /** Briefly lets gesture taps pass through the AFK overlay to Douyin, then restores touch blocking. */
        fun withAfkTouchPassThrough(block: () -> Boolean): Boolean {
            val svc = activeInstance
            if (svc == null || !isAfkActive) return block()
            return svc.runWithAfkOverlayOverride(
                transparentBackground = null,
                touchPassThrough = true,
                settleMs = 90L,
                fallback = { false },
                block = block,
            )
        }

        /** Briefly makes the AFK overlay transparent (0.001 brightness) for OCR screenshots, then restores it. */
        fun <T> withAfkTransparentCapture(block: () -> T): T {
            val svc = activeInstance
            if (svc == null || !isAfkActive) return block()
            return svc.runWithAfkOverlayOverride(
                transparentBackground = true,
                touchPassThrough = false,
                settleMs = 140L,
                fallback = block,
                block = block,
            )
        }
    }
}
