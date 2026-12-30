package com.example.giftbag

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.example.giftbag.automation.GiftAccessibilityService
import com.example.giftbag.capture.AccessibilityQuickCaptureRunner
import com.example.giftbag.capture.ClipboardBridgeActivity
import com.example.giftbag.capture.FloatingTriggerService
import com.example.giftbag.capture.MonitorSessionBus
import com.example.giftbag.capture.MonitorSessionState
import com.example.giftbag.capture.ScreenCaptureService
import com.example.giftbag.data.AppThemeMode
import com.example.giftbag.data.FloatingOrbAutoHideOption
import com.example.giftbag.data.GiftBagRepository
import com.example.giftbag.data.Room
import com.example.giftbag.launcher.DouyinHostResolver
import com.example.giftbag.launcher.DouyinLauncher
import com.example.giftbag.launcher.LaunchResult
import com.example.giftbag.launcher.SystemSettingsNavigator
import com.example.giftbag.patrol.LoopPatrolCoordinator
import com.example.giftbag.scheduler.GiftAlarmReceiver
import com.example.giftbag.scheduler.GiftScheduler
import com.example.giftbag.ui.components.AppIconButton
import com.example.giftbag.ui.components.AppIcons
import com.example.giftbag.ui.components.AppScaffold
import com.example.giftbag.ui.components.AppTheme
import com.example.giftbag.ui.components.AppTopBar
import com.example.giftbag.ui.components.HyperOsGlassBottomBar
import com.example.giftbag.ui.screens.FloatingOrbSettingsScreen
import com.example.giftbag.ui.screens.HelpGuideOverlay
import com.example.giftbag.ui.screens.MonitorScreen
import com.example.giftbag.ui.screens.OcrRegionSettingsScreen
import com.example.giftbag.ui.screens.PermissionStatusSnapshot
import com.example.giftbag.ui.screens.QueueDisplayHelper
import com.example.giftbag.ui.screens.RoomEditorScreen
import com.example.giftbag.ui.screens.RoomSearchScreen
import com.example.giftbag.ui.screens.SettingsScreen
import com.example.giftbag.ui.screens.UiClockTick
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.theme.MiuixTheme

private sealed class AppDestination {
    data object RootTabs : AppDestination()
    data class EditRoom(val roomId: Long? = null) : AppDestination()
    data object OcrRegion : AppDestination()
    data object FloatingOrbSettings : AppDestination()
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        GiftAlarmReceiver.ensureChannel(this)
        requestNotificationPermissionIfNeeded()

        setContent {
            GiftReminderRoot(
                onStopCapture = {
                    AccessibilityQuickCaptureRunner.stop()
                    startService(ScreenCaptureService.stopIntent(this))
                },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2001)
        }
    }
}

@Composable
private fun GiftReminderRoot(
    onStopCapture: () -> Unit,
) {
    val context = LocalContext.current
    val repo = remember(context) { GiftBagRepository.getInstance(context) }
    val rooms by repo.roomsFlow.collectAsState()
    val settings by repo.settingsFlow.collectAsState()
    val monitorState by MonitorSessionBus.state.collectAsState()
    val patrolState by LoopPatrolCoordinator.state.collectAsState()

    var destination by remember { mutableStateOf<AppDestination>(AppDestination.RootTabs) }
    var searchOverlayOpen by remember { mutableStateOf(false) }
    var helpOverlayOpen by remember { mutableStateOf(!settings.hasSeenOnboardingGuide) }
    var isFirstLaunchGuide by remember { mutableStateOf(!settings.hasSeenOnboardingGuide) }
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })
    val coroutineScope = rememberCoroutineScope()

    // Isolated clock state: NEVER read at GiftReminderRoot! Only MonitorScreen & RoomSearchScreen read it.
    val clockState = remember {
        mutableStateOf(UiClockTick(SystemClock.elapsedRealtime(), System.currentTimeMillis()))
    }
    val clockTickProvider = remember { { clockState.value } }

    var permissions by remember { mutableStateOf(queryPermissions(context)) }
    val latestRooms by rememberUpdatedState(rooms)
    val latestSettings by rememberUpdatedState(settings)
    val latestMonitorState by rememberUpdatedState(monitorState)
    val latestSearchOpen by rememberUpdatedState(searchOverlayOpen)
    val latestDestination by rememberUpdatedState(destination)

    // Lifecycle-gated & demand-driven UI clock:
    // - Completely STOPPED when Activity is backgrounded (zero CPU wakeups!)
    // - Uses snapshotFlow so pagerState.currentPage NEVER triggers GiftReminderRoot recompositions
    // - Ticks at 1Hz ONLY when Monitor or Search is visible AND an active countdown exists
    // - Sleeps 60s (or suspends completely) when idle or on Settings tab
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, pagerState) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            snapshotFlow {
                val visibleList = latestSearchOpen || (latestDestination is AppDestination.RootTabs && pagerState.currentPage == 0)
                val activeMonitor = latestMonitorState is MonitorSessionState.WaitingManualLink
                Triple(visibleList, activeMonitor, latestRooms to latestSettings.dailyAutoExpireEnabled)
            }
                .distinctUntilChanged()
                .collectLatest { (visibleList, activeMonitor, _) ->
                    var lastExpireCheckMinute = -1L
                    while (true) {
                        val nowE = SystemClock.elapsedRealtime()
                        val nowW = System.currentTimeMillis()
                        clockState.value = UiClockTick(nowE, nowW)

                        val minuteBucket = nowW / 60_000L
                        if (latestSettings.dailyAutoExpireEnabled && minuteBucket != lastExpireCheckMinute) {
                            lastExpireCheckMinute = minuteBucket
                            repo.applyDailyAutoExpireIfNeeded(nowWall = nowW, nowElapsed = nowE)
                        }

                        val hasActive = activeMonitor ||
                            QueueDisplayHelper.hasAnyActiveCountdown(latestRooms, nowE, nowW)

                        if (hasActive && visibleList) {
                            val msIntoSecond = nowE % 1000L
                            delay((1000L - msIntoSecond).coerceIn(200L, 1000L))
                        } else if (latestSettings.dailyAutoExpireEnabled) {
                            delay(60_000L)
                        } else {
                            // Nothing ticking and no daily auto-expire: suspend completely until state changes!
                            break
                        }
                    }
                }
        }
    }

    // Refresh permission statuses & floating pill whenever returning from system settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissions = queryPermissions(context)
                repo.refresh()
                repo.applyDailyAutoExpireIfNeeded()
                val curSettings = repo.getSettings()
                FloatingTriggerService.sync(
                    context,
                    curSettings.floatingTriggerEnabled || curSettings.loopPatrolEnabled,
                )
                clockState.value = UiClockTick(SystemClock.elapsedRealtime(), System.currentTimeMillis())
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(settings.floatingTriggerEnabled, settings.loopPatrolEnabled) {
        FloatingTriggerService.sync(
            context,
            settings.floatingTriggerEnabled || settings.loopPatrolEnabled,
        )
    }

    // Stable remembered callbacks so MonitorScreen, SettingsScreen & BottomBar skip unnecessary recompositions
    val openHelpGuide = remember {
        {
            isFirstLaunchGuide = false
            helpOverlayOpen = true
        }
    }

    val dismissHelpGuide = remember(repo) {
        {
            helpOverlayOpen = false
            isFirstLaunchGuide = false
            if (!latestSettings.hasSeenOnboardingGuide) {
                repo.updateSettings { it.copy(hasSeenOnboardingGuide = true) }
            }
        }
    }

    val openDouyinRoom = remember(context, repo) {
        { room: Room ->
            val latestRoom = if (repo.applyDailyAutoExpireIfNeeded() > 0) {
                repo.getRoom(room.id)?.room ?: room
            } else {
                room
            }
            DouyinLauncher.openRoom(
                context = context,
                room = latestRoom,
                expiredJumpToProfile = latestSettings.expiredJumpToProfileEnabled,
            ) { result ->
                when (result) {
                    LaunchResult.Success -> Unit
                    LaunchResult.NotInstalled -> Toast.makeText(context, "未安装抖音客户端", Toast.LENGTH_SHORT).show()
                    LaunchResult.InvalidUrl -> Toast.makeText(context, "直播间链接无效", Toast.LENGTH_SHORT).show()
                    is LaunchResult.Failed -> Toast.makeText(context, "跳转失败：${result.reason}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val toggleFloatingTrigger = remember(context, repo) {
        { enabled: Boolean ->
            if (enabled && !Settings.canDrawOverlays(context)) {
                repo.updateSettings { it.copy(floatingTriggerEnabled = true) }
                Toast.makeText(context, "请先授予悬浮窗权限", Toast.LENGTH_SHORT).show()
                SystemSettingsNavigator.openOverlayPermissionSettings(context)
            } else {
                repo.updateSettings { it.copy(floatingTriggerEnabled = enabled) }
                FloatingTriggerService.sync(context, enabled || latestSettings.loopPatrolEnabled)
            }
        }
    }

    val toggleAutoFetchLink = remember(context, repo) {
        { enabled: Boolean ->
            repo.updateSettings { it.copy(autoFetchLinkEnabled = enabled) }
            if (enabled && !GiftAccessibilityService.isEnabled(context)) {
                Toast.makeText(context, "请先开启「Tyche」无障碍服务；未开启时会自动回退手动复制", Toast.LENGTH_LONG).show()
                SystemSettingsNavigator.openAccessibilitySettings(context)
            }
        }
    }

    val onToggleLoopRoomCb = remember(context, repo) {
        { room: Room ->
            val next = !room.loopPatrolEnabled
            repo.setRoomLoopPatrolEnabled(room.id, next)
            LoopPatrolCoordinator.onTick(context)
            Toast.makeText(
                context,
                if (next) "已加入循环巡检：${room.name}" else "已移出循环巡检：${room.name}",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }
    val onPatrolNextCb = remember(context) { { LoopPatrolCoordinator.skipToNext(context) } }
    val onPatrolTogglePauseCb = remember(context) { { LoopPatrolCoordinator.togglePause(context) } }
    val onPatrolResetHibernationCb = remember(context) {
        { LoopPatrolCoordinator.resetHibernationAndRetry(context) }
    }
    val onEditRoomCb = remember { { room: Room -> destination = AppDestination.EditRoom(room.id) } }
    val onDeleteRoomCb: (Room) -> Unit = remember(context, repo) {
        { room: Room ->
            repo.deleteRoom(room.id)
            GiftScheduler.scheduleNext(context)
            LoopPatrolCoordinator.onTick(context)
        }
    }
    val onAddRoomCb = remember { { destination = AppDestination.EditRoom(null) } }
    val onPauseAllChangeCb: (Boolean) -> Unit = remember(context, repo) {
        { paused: Boolean ->
            repo.updateSettings { it.copy(allPaused = paused) }
            GiftScheduler.scheduleNext(context)
            LoopPatrolCoordinator.onTick(context)
        }
    }
    val onReadClipboardQuickSaveCb = remember(context) {
        {
            context.startActivity(ClipboardBridgeActivity.startIntent(context, fromAutoFetch = false))
        }
    }
    val onDismissSessionCb = remember { { MonitorSessionBus.clearSession() } }

    // Remembered SettingsScreen callbacks (zero lambda churn across ticks & swipes!)
    val onLeadSecondsChangeCb = remember(context, repo) {
        { sec: Int ->
            repo.updateSettings { it.copy(defaultLeadSeconds = sec) }
            GiftScheduler.scheduleNext(context)
        }
    }
    val onNotificationChangeCb: (Boolean) -> Unit = remember(repo) {
        { enabled: Boolean ->
            repo.updateSettings { it.copy(notificationEnabled = enabled) }
        }
    }
    val onForceJumpChangeCb: (Boolean) -> Unit = remember(repo) {
        { enabled: Boolean ->
            repo.updateSettings { it.copy(forceJumpEnabled = enabled) }
        }
    }
    val onLoopPatrolChangeCb: (Boolean) -> Unit = remember(context, repo) {
        { enabled: Boolean ->
            val updated = repo.updateSettings { it.copy(loopPatrolEnabled = enabled) }
            LoopPatrolCoordinator.onTick(context)
            if (enabled) {
                if (!Settings.canDrawOverlays(context)) {
                    Toast.makeText(context, "请先授予悬浮窗权限以展示循环巡检状态", Toast.LENGTH_LONG).show()
                    SystemSettingsNavigator.openOverlayPermissionSettings(context)
                } else {
                    FloatingTriggerService.sync(context, true)
                    if (!GiftAccessibilityService.isEnabled(context)) {
                        Toast.makeText(context, "建议开启无障碍服务以自动识别新福袋与开奖状态", Toast.LENGTH_LONG).show()
                    }
                }
            } else {
                FloatingTriggerService.sync(context, updated.floatingTriggerEnabled)
            }
        }
    }
    val onSendTestNotificationCb = remember(context) {
        {
            val ok = GiftAlarmReceiver.sendTestNotification(context)
            if (!ok) {
                Toast.makeText(context, "请先授予通知权限", Toast.LENGTH_SHORT).show()
                SystemSettingsNavigator.openNotificationSettings(context)
            } else {
                Toast.makeText(context, "已发送测试通知", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val onFloatingAutoHideChangeCb: (FloatingOrbAutoHideOption) -> Unit = remember(repo) {
        { option: FloatingOrbAutoHideOption ->
            repo.updateSettings {
                it.copy(floatingOrbConfig = it.floatingOrbConfig.copy(autoHideOption = option))
            }
        }
    }
    val onExpiredJumpToProfileChangeCb = remember(context, repo) {
        { enabled: Boolean ->
            repo.updateSettings { it.copy(expiredJumpToProfileEnabled = enabled) }
            if (enabled && !latestSettings.powerSavingModeEnabled) {
                DouyinHostResolver.prefetchMissingHostsAsync(
                    context,
                    repo.getRoomsSnapshot().map { it.room },
                )
            }
        }
    }
    val onDailyAutoExpireEnabledChangeCb = remember(context, repo) {
        { enabled: Boolean ->
            repo.updateSettings { it.copy(dailyAutoExpireEnabled = enabled) }
            if (enabled) {
                val count = repo.applyDailyAutoExpireIfNeeded()
                if (count > 0) {
                    Toast.makeText(context, "已将 $count 个旧直播间标记为已失效", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    val onDailyAutoExpireMinutesChangeCb = remember(context, repo) {
        { minutes: Int ->
            repo.updateSettings { it.copy(dailyAutoExpireMinutesOfDay = minutes) }
            val count = repo.applyDailyAutoExpireIfNeeded()
            if (count > 0) {
                Toast.makeText(context, "已标记 $count 个旧直播间为已失效", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val onOpenOcrRegionSettingsCb = remember { { destination = AppDestination.OcrRegion } }
    val onOpenFloatingOrbSettingsCb = remember { { destination = AppDestination.FloatingOrbSettings } }
    val onThemeModeChangeCb: (AppThemeMode) -> Unit = remember(repo) {
        { mode: AppThemeMode ->
            repo.updateSettings { it.copy(themeMode = mode) }
        }
    }
    val onPowerSavingModeChangeCb: (Boolean) -> Unit = remember(repo) {
        { enabled: Boolean ->
            repo.updateSettings { it.copy(powerSavingModeEnabled = enabled) }
        }
    }
    val onOpenNotificationsCb = remember(context) { { SystemSettingsNavigator.openNotificationSettings(context) } }
    val onOpenExactAlarmCb = remember(context) { { SystemSettingsNavigator.openExactAlarmSettings(context) } }
    val onOpenBatteryCb = remember(context) { { SystemSettingsNavigator.openBatteryOptimizationSettings(context) } }
    val onOpenOverlaySettingsCb = remember(context) { { SystemSettingsNavigator.openOverlayPermissionSettings(context) } }
    val onOpenAccessibilitySettingsCb = remember(context) { { SystemSettingsNavigator.openAccessibilitySettings(context) } }
    val onOpenAutostartCb = remember(context) { { SystemSettingsNavigator.openAutostart(context) } }
    val onOpenBackgroundPopupCb = remember(context) { { SystemSettingsNavigator.openBackgroundPopup(context) } }

    val selectMonitorTab = remember(pagerState, coroutineScope) {
        {
            coroutineScope.launch {
                if (latestSettings.powerSavingModeEnabled) {
                    pagerState.scrollToPage(0)
                } else {
                    pagerState.animateScrollToPage(
                        page = 0,
                        animationSpec = spring(dampingRatio = 0.86f, stiffness = 420f),
                    )
                }
            }
            Unit
        }
    }
    val selectSettingsTab = remember(pagerState, coroutineScope) {
        {
            coroutineScope.launch {
                if (latestSettings.powerSavingModeEnabled) {
                    pagerState.scrollToPage(1)
                } else {
                    pagerState.animateScrollToPage(
                        page = 1,
                        animationSpec = spring(dampingRatio = 0.86f, stiffness = 420f),
                    )
                }
            }
            Unit
        }
    }
    val openSearchCb = remember { { searchOverlayOpen = true } }
    val pageFractionProvider = remember(pagerState) {
        { (pagerState.currentPage + pagerState.currentPageOffsetFraction).coerceIn(0f, 1f) }
    }

    val backEnabled by remember(pagerState) {
        derivedStateOf {
            helpOverlayOpen || searchOverlayOpen || destination !is AppDestination.RootTabs || pagerState.currentPage != 0
        }
    }
    BackHandler(enabled = backEnabled) {
        when {
            helpOverlayOpen -> dismissHelpGuide()
            searchOverlayOpen -> searchOverlayOpen = false
            destination is AppDestination.RootTabs -> selectMonitorTab()
            else -> destination = AppDestination.RootTabs
        }
    }

    val powerSaving = settings.powerSavingModeEnabled
    AppTheme(themeMode = settings.themeMode, powerSavingMode = powerSaving) {
        val showBottomBar = destination is AppDestination.RootTabs && !searchOverlayOpen && !helpOverlayOpen
        Box(modifier = Modifier.fillMaxSize()) {
            AppScaffold(
                topBar = {
                    RootTopBar(
                        destination = destination,
                        pagerState = pagerState,
                        onAddRoom = onAddRoomCb,
                        onOpenHelp = openHelpGuide,
                        onBack = { destination = AppDestination.RootTabs },
                    )
                },
                bottomBar = {},
            ) { padding ->
                // In Power-Saving Mode skip backdropLayer recording completely (zero offscreen layer work!)
                val backdropLayer = if (powerSaving) null else rememberGraphicsLayer()
                val surfaceBg = MiuixTheme.colorScheme.surface
                Box(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(
                                if (backdropLayer != null) {
                                    Modifier.drawWithContent {
                                        // Must use ContentDrawScope.record extension so drawContent() redirects into backdropLayer!
                                        backdropLayer.record {
                                            this@drawWithContent.drawContent()
                                        }
                                        drawLayer(backdropLayer)
                                    }
                                } else {
                                    Modifier
                                },
                            )
                            .background(surfaceBg),
                    ) {
                        AnimatedContent(
                            targetState = destination,
                            transitionSpec = {
                                if (powerSaving) {
                                    EnterTransition.None togetherWith ExitTransition.None
                                } else if (targetState is AppDestination.RootTabs) {
                                    (fadeIn(tween(180)) + slideInHorizontally(tween(220)) { -it / 6 }) togetherWith
                                        (fadeOut(tween(160)) + slideOutHorizontally(tween(200)) { it / 6 })
                                } else {
                                    (fadeIn(tween(180)) + slideInHorizontally(tween(220)) { it / 6 }) togetherWith
                                        (fadeOut(tween(160)) + slideOutHorizontally(tween(200)) { -it / 6 })
                                }
                            },
                            label = "page_transition",
                        ) { current ->
                            when (current) {
                                is AppDestination.RootTabs -> HorizontalPager(
                                    state = pagerState,
                                    modifier = Modifier.fillMaxSize(),
                                    beyondViewportPageCount = 1,
                                    key = { it },
                                ) { page ->
                                    if (page == 0) {
                                        MonitorScreen(
                                            rooms = rooms,
                                            settings = settings,
                                            monitorState = monitorState,
                                            patrolState = patrolState,
                                            clockTickProvider = clockTickProvider,
                                            contentPadding = padding,
                                            onJumpRoom = openDouyinRoom,
                                            onToggleLoopRoom = onToggleLoopRoomCb,
                                            onEditRoom = onEditRoomCb,
                                            onDeleteRoom = onDeleteRoomCb,
                                            onAddRoom = onAddRoomCb,
                                            onPauseAllChange = onPauseAllChangeCb,
                                            onReadClipboardQuickSave = onReadClipboardQuickSaveCb,
                                            onStopCapture = onStopCapture,
                                            onDismissSession = onDismissSessionCb,
                                            onPatrolNext = onPatrolNextCb,
                                            onPatrolTogglePause = onPatrolTogglePauseCb,
                                            onPatrolResetHibernation = onPatrolResetHibernationCb,
                                        )
                                    } else {
                                        SettingsScreen(
                                            settings = settings,
                                            permissions = permissions,
                                            contentPadding = padding,
                                            onLeadSecondsChange = onLeadSecondsChangeCb,
                                            onNotificationChange = onNotificationChangeCb,
                                            onForceJumpChange = onForceJumpChangeCb,
                                            onLoopPatrolChange = onLoopPatrolChangeCb,
                                            onSendTestNotification = onSendTestNotificationCb,
                                            onFloatingTriggerChange = toggleFloatingTrigger,
                                            onFloatingAutoHideChange = onFloatingAutoHideChangeCb,
                                            onAutoFetchLinkChange = toggleAutoFetchLink,
                                            onExpiredJumpToProfileChange = onExpiredJumpToProfileChangeCb,
                                            onDailyAutoExpireEnabledChange = onDailyAutoExpireEnabledChangeCb,
                                            onDailyAutoExpireMinutesChange = onDailyAutoExpireMinutesChangeCb,
                                            onOpenOcrRegionSettings = onOpenOcrRegionSettingsCb,
                                            onOpenFloatingOrbSettings = onOpenFloatingOrbSettingsCb,
                                            onThemeModeChange = onThemeModeChangeCb,
                                            onPowerSavingModeChange = onPowerSavingModeChangeCb,
                                            onOpenNotifications = onOpenNotificationsCb,
                                            onOpenExactAlarm = onOpenExactAlarmCb,
                                            onOpenBattery = onOpenBatteryCb,
                                            onOpenOverlaySettings = onOpenOverlaySettingsCb,
                                            onOpenAccessibilitySettings = onOpenAccessibilitySettingsCb,
                                            onOpenAutostart = onOpenAutostartCb,
                                            onOpenBackgroundPopup = onOpenBackgroundPopupCb,
                                            onOpenHelpGuide = openHelpGuide,
                                        )
                                    }
                                }

                                is AppDestination.FloatingOrbSettings -> FloatingOrbSettingsScreen(
                                    config = settings.floatingOrbConfig,
                                    contentPadding = padding,
                                    onConfigChange = { updated ->
                                        repo.updateSettings { it.copy(floatingOrbConfig = updated) }
                                    },
                                )

                                is AppDestination.OcrRegion -> OcrRegionSettingsScreen(
                                    savedCustomRoi = settings.customOcrRoi,
                                    contentPadding = padding,
                                    onSaveRoi = { rect ->
                                        repo.updateSettings { it.copy(customOcrRoi = rect) }
                                        Toast.makeText(context, "已保存 OCR 区域设置", Toast.LENGTH_SHORT).show()
                                    },
                                    onResetDefault = {
                                        repo.updateSettings { it.copy(customOcrRoi = null) }
                                        Toast.makeText(context, "已恢复默认 OCR 区域", Toast.LENGTH_SHORT).show()
                                    },
                                    onOpenLiveOverlayEditor = {
                                        if (!Settings.canDrawOverlays(context)) {
                                            Toast.makeText(context, "请先授予悬浮窗权限", Toast.LENGTH_SHORT).show()
                                            SystemSettingsNavigator.openOverlayPermissionSettings(context)
                                        } else {
                                            repo.updateSettings { it.copy(floatingTriggerEnabled = true) }
                                            FloatingTriggerService.openRoiEditor(context)
                                            (context as? Activity)?.moveTaskToBack(true)
                                        }
                                    },
                                )

                                is AppDestination.EditRoom -> {
                                    val existing = remember(current.roomId, rooms) {
                                        current.roomId?.let { id -> rooms.firstOrNull { it.room.id == id }?.room }
                                    }
                                    RoomEditorScreen(
                                        existingRoom = existing,
                                        defaultLeadSeconds = settings.defaultLeadSeconds,
                                        contentPadding = padding,
                                        onSave = { id, name, url, enabled, priority, leadOverride, loopPatrolEnabled ->
                                            repo.saveRoom(
                                                id = id,
                                                name = name,
                                                url = url,
                                                enabled = enabled,
                                                priority = priority,
                                                leadSecondsOverride = leadOverride,
                                                loopPatrolEnabled = loopPatrolEnabled,
                                            )
                                            GiftScheduler.scheduleNext(context)
                                            LoopPatrolCoordinator.onTick(context)
                                            destination = AppDestination.RootTabs
                                        },
                                        onClearSavedRoi = { roomId -> repo.saveSavedRoi(roomId, null) },
                                        onCancel = { destination = AppDestination.RootTabs },
                                    )
                                }
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = showBottomBar,
                        enter = if (powerSaving) EnterTransition.None else fadeIn(tween(160)),
                        exit = if (powerSaving) ExitTransition.None else fadeOut(tween(110)),
                        modifier = Modifier.align(Alignment.BottomCenter),
                    ) {
                        HyperOsGlassBottomBar(
                            pageFractionProvider = pageFractionProvider,
                            backdropLayer = backdropLayer,
                            onSelectMonitor = selectMonitorTab,
                            onSelectSettings = selectSettingsTab,
                            onOpenSearch = openSearchCb,
                        )
                    }
                }
            }

            // Full-screen overlay Search sheet: keeps HorizontalPager alive underneath (ZERO teardown stutter!)
            AnimatedVisibility(
                visible = searchOverlayOpen,
                enter = if (powerSaving) {
                    EnterTransition.None
                } else {
                    fadeIn(tween(180)) + slideInVertically(
                        animationSpec = tween(220, easing = FastOutSlowInEasing),
                        initialOffsetY = { it / 16 },
                    )
                },
                exit = if (powerSaving) {
                    ExitTransition.None
                } else {
                    fadeOut(tween(140)) + slideOutVertically(
                        animationSpec = tween(170, easing = FastOutLinearInEasing),
                        targetOffsetY = { it / 18 },
                    )
                },
            ) {
                RoomSearchScreen(
                    rooms = rooms,
                    settings = settings,
                    clockTickProvider = clockTickProvider,
                    onJumpRoom = openDouyinRoom,
                    onEditRoom = { room ->
                        searchOverlayOpen = false
                        destination = AppDestination.EditRoom(room.id)
                    },
                    onClose = { searchOverlayOpen = false },
                )
            }

            // Full-screen interactive Help & First-Launch Onboarding Guide
            AnimatedVisibility(
                visible = helpOverlayOpen,
                enter = if (powerSaving) {
                    EnterTransition.None
                } else {
                    fadeIn(tween(180)) + slideInVertically(
                        animationSpec = tween(220, easing = FastOutSlowInEasing),
                        initialOffsetY = { it / 18 },
                    )
                },
                exit = if (powerSaving) {
                    ExitTransition.None
                } else {
                    fadeOut(tween(140)) + slideOutVertically(
                        animationSpec = tween(170, easing = FastOutLinearInEasing),
                        targetOffsetY = { it / 18 },
                    )
                },
            ) {
                HelpGuideOverlay(
                    isFirstLaunch = isFirstLaunchGuide,
                    permissions = permissions,
                    onOpenOverlaySettings = onOpenOverlaySettingsCb,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettingsCb,
                    onOpenNotifications = onOpenNotificationsCb,
                    onOpenExactAlarm = onOpenExactAlarmCb,
                    onOpenAutostart = onOpenAutostartCb,
                    onOpenBackgroundPopup = onOpenBackgroundPopupCb,
                    onDismiss = dismissHelpGuide,
                )
            }
        }
    }
}

@Composable
private fun RootTopBar(
    destination: AppDestination,
    pagerState: PagerState,
    onAddRoom: () -> Unit,
    onOpenHelp: () -> Unit,
    onBack: () -> Unit,
) {
    when (destination) {
        is AppDestination.RootTabs -> {
            val isMonitor by remember(pagerState) { derivedStateOf { pagerState.currentPage == 0 } }
            AppTopBar(
                title = if (isMonitor) "监控" else "设置",
                actions = {
                    if (isMonitor) {
                        AppIconButton(
                            icon = AppIcons.Add,
                            contentDescription = "添加直播间",
                            onClick = onAddRoom,
                        )
                    } else {
                        AppIconButton(
                            icon = AppIcons.Help,
                            contentDescription = "使用帮助",
                            onClick = onOpenHelp,
                        )
                    }
                },
            )
        }

        is AppDestination.EditRoom -> AppTopBar(
            title = if (destination.roomId == null) "添加直播间" else "编辑直播间",
            navigationIcon = {
                AppIconButton(
                    icon = AppIcons.Back,
                    contentDescription = "返回",
                    onClick = onBack,
                )
            },
        )

        is AppDestination.OcrRegion -> AppTopBar(
            title = "OCR 识别区域",
            navigationIcon = {
                AppIconButton(
                    icon = AppIcons.Back,
                    contentDescription = "返回",
                    onClick = onBack,
                )
            },
        )

        is AppDestination.FloatingOrbSettings -> AppTopBar(
            title = "悬浮球手势",
            navigationIcon = {
                AppIconButton(
                    icon = AppIcons.Back,
                    contentDescription = "返回",
                    onClick = onBack,
                )
            },
        )
    }
}

private fun queryPermissions(context: android.content.Context): PermissionStatusSnapshot {
    val notificationManager = context.getSystemService(NotificationManager::class.java)
    val notificationsGranted = notificationManager?.areNotificationsEnabled() == true
    val alarmManager = context.getSystemService(AlarmManager::class.java)
    val exactAlarmGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        alarmManager?.canScheduleExactAlarms() == true
    val powerManager = context.getSystemService(PowerManager::class.java)
    val batteryIgnored = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
    val douyinInstalled = DouyinLauncher.isInstalled(context)
    val overlayGranted = Settings.canDrawOverlays(context)
    val accessibilityEnabled = GiftAccessibilityService.isEnabled(context)
    return PermissionStatusSnapshot(
        notificationsGranted = notificationsGranted,
        exactAlarmGranted = exactAlarmGranted,
        batteryIgnored = batteryIgnored,
        douyinInstalled = douyinInstalled,
        overlayGranted = overlayGranted,
        accessibilityEnabled = accessibilityEnabled,
    )
}
