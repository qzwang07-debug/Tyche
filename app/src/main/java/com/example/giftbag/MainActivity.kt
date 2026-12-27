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
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.giftbag.automation.GiftAccessibilityService
import com.example.giftbag.capture.AccessibilityQuickCaptureRunner
import com.example.giftbag.capture.ClipboardBridgeActivity
import com.example.giftbag.capture.FloatingTriggerService
import com.example.giftbag.capture.MonitorSessionBus
import com.example.giftbag.capture.ScreenCaptureService
import com.example.giftbag.data.AppThemeMode
import com.example.giftbag.data.GiftBagRepository
import com.example.giftbag.data.Room
import com.example.giftbag.launcher.DouyinHostResolver
import com.example.giftbag.launcher.DouyinLauncher
import com.example.giftbag.launcher.LaunchResult
import com.example.giftbag.launcher.SystemSettingsNavigator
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
import com.example.giftbag.ui.screens.RoomEditorScreen
import com.example.giftbag.ui.screens.RoomSearchScreen
import com.example.giftbag.ui.screens.SettingsScreen
import kotlinx.coroutines.delay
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

    var destination by remember { mutableStateOf<AppDestination>(AppDestination.RootTabs) }
    var searchOverlayOpen by remember { mutableStateOf(false) }
    var helpOverlayOpen by remember { mutableStateOf(!settings.hasSeenOnboardingGuide) }
    var isFirstLaunchGuide by remember { mutableStateOf(!settings.hasSeenOnboardingGuide) }
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })
    val coroutineScope = rememberCoroutineScope()
    var nowElapsed by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var nowWall by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var permissions by remember { mutableStateOf(queryPermissions(context)) }

    // Lightweight 1-second UI clock tick (checks daily auto-expire at most once per minute)
    LaunchedEffect(Unit) {
        var lastExpireCheckMinute = -1L
        while (true) {
            nowElapsed = SystemClock.elapsedRealtime()
            nowWall = System.currentTimeMillis()
            val minuteBucket = nowWall / 60_000L
            if (minuteBucket != lastExpireCheckMinute) {
                lastExpireCheckMinute = minuteBucket
                repo.applyDailyAutoExpireIfNeeded(nowWall = nowWall, nowElapsed = nowElapsed)
            }
            delay(1000L)
        }
    }

    // Refresh permission statuses & floating pill whenever returning from system settings
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissions = queryPermissions(context)
                repo.refresh()
                repo.applyDailyAutoExpireIfNeeded()
                FloatingTriggerService.sync(context, repo.getSettings().floatingTriggerEnabled)
                nowElapsed = SystemClock.elapsedRealtime()
                nowWall = System.currentTimeMillis()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(settings.floatingTriggerEnabled) {
        FloatingTriggerService.sync(context, settings.floatingTriggerEnabled)
    }

    val openHelpGuide: () -> Unit = {
        isFirstLaunchGuide = false
        helpOverlayOpen = true
    }

    val dismissHelpGuide: () -> Unit = {
        helpOverlayOpen = false
        isFirstLaunchGuide = false
        if (!settings.hasSeenOnboardingGuide) {
            repo.updateSettings { it.copy(hasSeenOnboardingGuide = true) }
        }
    }

    BackHandler(
        enabled = helpOverlayOpen || searchOverlayOpen || destination !is AppDestination.RootTabs || pagerState.currentPage != 0,
    ) {
        when {
            helpOverlayOpen -> dismissHelpGuide()
            searchOverlayOpen -> searchOverlayOpen = false
            destination is AppDestination.RootTabs -> {
                coroutineScope.launch {
                    pagerState.animateScrollToPage(
                        page = 0,
                        animationSpec = spring(dampingRatio = 0.86f, stiffness = 420f),
                    )
                }
            }
            else -> {
                destination = AppDestination.RootTabs
            }
        }
    }

    val openDouyinRoom: (Room) -> Unit = { room ->
        val latestRoom = if (repo.applyDailyAutoExpireIfNeeded() > 0) {
            repo.getRoom(room.id)?.room ?: room
        } else {
            room
        }
        DouyinLauncher.openRoom(
            context = context,
            room = latestRoom,
            expiredJumpToProfile = settings.expiredJumpToProfileEnabled,
        ) { result ->
            when (result) {
                LaunchResult.Success -> Unit
                LaunchResult.NotInstalled -> Toast.makeText(context, "未安装抖音客户端", Toast.LENGTH_SHORT).show()
                LaunchResult.InvalidUrl -> Toast.makeText(context, "直播间链接无效", Toast.LENGTH_SHORT).show()
                is LaunchResult.Failed -> Toast.makeText(context, "跳转失败：${result.reason}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val toggleFloatingTrigger: (Boolean) -> Unit = { enabled ->
        if (enabled && !Settings.canDrawOverlays(context)) {
            repo.updateSettings { it.copy(floatingTriggerEnabled = true) }
            Toast.makeText(context, "请先授予悬浮窗权限", Toast.LENGTH_SHORT).show()
            SystemSettingsNavigator.openOverlayPermissionSettings(context)
        } else {
            repo.updateSettings { it.copy(floatingTriggerEnabled = enabled) }
            FloatingTriggerService.sync(context, enabled)
        }
    }

    val toggleAutoFetchLink: (Boolean) -> Unit = { enabled ->
        repo.updateSettings { it.copy(autoFetchLinkEnabled = enabled) }
        if (enabled && !GiftAccessibilityService.isEnabled(context)) {
            Toast.makeText(context, "请先开启「Tyche」无障碍服务；未开启时会自动回退手动复制", Toast.LENGTH_LONG).show()
            SystemSettingsNavigator.openAccessibilitySettings(context)
        }
    }

    AppTheme(themeMode = settings.themeMode) {
        val showBottomBar = destination is AppDestination.RootTabs && !searchOverlayOpen && !helpOverlayOpen
        val pageFraction = (pagerState.currentPage + pagerState.currentPageOffsetFraction).coerceIn(0f, 1f)
        Box(modifier = Modifier.fillMaxSize()) {
            AppScaffold(
                topBar = {
                    when (val dest = destination) {
                        is AppDestination.RootTabs -> AppTopBar(
                            title = if (pagerState.currentPage == 0) "监控" else "设置",
                            actions = {
                                if (pagerState.currentPage == 0) {
                                    AppIconButton(
                                        icon = AppIcons.Add,
                                        contentDescription = "添加直播间",
                                        onClick = { destination = AppDestination.EditRoom(null) },
                                    )
                                } else {
                                    AppIconButton(
                                        icon = AppIcons.Help,
                                        contentDescription = "使用帮助",
                                        onClick = openHelpGuide,
                                    )
                                }
                            },
                        )

                        is AppDestination.EditRoom -> AppTopBar(
                            title = if (dest.roomId == null) "添加直播间" else "编辑直播间",
                            navigationIcon = {
                                AppIconButton(
                                    icon = AppIcons.Back,
                                    contentDescription = "返回",
                                    onClick = { destination = AppDestination.RootTabs },
                                )
                            },
                        )

                        is AppDestination.OcrRegion -> AppTopBar(
                            title = "OCR 识别区域",
                            navigationIcon = {
                                AppIconButton(
                                    icon = AppIcons.Back,
                                    contentDescription = "返回",
                                    onClick = { destination = AppDestination.RootTabs },
                                )
                            },
                        )

                        is AppDestination.FloatingOrbSettings -> AppTopBar(
                            title = "悬浮球手势",
                            navigationIcon = {
                                AppIconButton(
                                    icon = AppIcons.Back,
                                    contentDescription = "返回",
                                    onClick = { destination = AppDestination.RootTabs },
                                )
                            },
                        )
                    }
                },
                bottomBar = {},
            ) { padding ->
                val backdropLayer = rememberGraphicsLayer()
                val surfaceBg = MiuixTheme.colorScheme.surface
                Box(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawWithContent {
                                backdropLayer.record {
                                    this@drawWithContent.drawContent()
                                }
                                drawLayer(backdropLayer)
                            }
                            .background(surfaceBg),
                    ) {
                        AnimatedContent(
                            targetState = destination,
                            transitionSpec = {
                                if (targetState is AppDestination.RootTabs) {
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
                                ) { page ->
                                    if (page == 0) {
                                        MonitorScreen(
                                            rooms = rooms,
                                            settings = settings,
                                            monitorState = monitorState,
                                            nowElapsed = nowElapsed,
                                            nowWall = nowWall,
                                            contentPadding = padding,
                                            onJumpRoom = { room -> openDouyinRoom(room) },
                                            onEditRoom = { room -> destination = AppDestination.EditRoom(room.id) },
                                            onDeleteRoom = { room ->
                                                repo.deleteRoom(room.id)
                                                GiftScheduler.scheduleNext(context)
                                            },
                                            onAddRoom = { destination = AppDestination.EditRoom(null) },
                                            onPauseAllChange = { paused ->
                                                repo.updateSettings { it.copy(allPaused = paused) }
                                                GiftScheduler.scheduleNext(context)
                                            },
                                            onReadClipboardQuickSave = {
                                                context.startActivity(ClipboardBridgeActivity.startIntent(context, fromAutoFetch = false))
                                            },
                                            onStopCapture = onStopCapture,
                                            onDismissSession = { MonitorSessionBus.clearSession() },
                                        )
                                    } else {
                                        SettingsScreen(
                                            settings = settings,
                                            permissions = permissions,
                                            contentPadding = padding,
                                            onLeadSecondsChange = { sec ->
                                                repo.updateSettings { it.copy(defaultLeadSeconds = sec) }
                                                GiftScheduler.scheduleNext(context)
                                            },
                                            onNotificationChange = { enabled ->
                                                repo.updateSettings { it.copy(notificationEnabled = enabled) }
                                            },
                                            onForceJumpChange = { enabled ->
                                                repo.updateSettings { it.copy(forceJumpEnabled = enabled) }
                                            },
                                            onSendTestNotification = {
                                                val ok = GiftAlarmReceiver.sendTestNotification(context)
                                                if (!ok) {
                                                    Toast.makeText(context, "请先授予通知权限", Toast.LENGTH_SHORT).show()
                                                    SystemSettingsNavigator.openNotificationSettings(context)
                                                } else {
                                                    Toast.makeText(context, "已发送测试通知", Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                            onFloatingTriggerChange = toggleFloatingTrigger,
                                            onFloatingAutoHideChange = { option ->
                                                repo.updateSettings {
                                                    it.copy(
                                                        floatingOrbConfig = it.floatingOrbConfig.copy(
                                                            autoHideOption = option,
                                                        ),
                                                    )
                                                }
                                            },
                                            onAutoFetchLinkChange = toggleAutoFetchLink,
                                            onExpiredJumpToProfileChange = { enabled ->
                                                repo.updateSettings { it.copy(expiredJumpToProfileEnabled = enabled) }
                                                if (enabled) {
                                                    DouyinHostResolver.prefetchMissingHostsAsync(
                                                        context,
                                                        repo.getRoomsSnapshot().map { it.room },
                                                    )
                                                }
                                            },
                                            onDailyAutoExpireEnabledChange = { enabled ->
                                                repo.updateSettings { it.copy(dailyAutoExpireEnabled = enabled) }
                                                if (enabled) {
                                                    val count = repo.applyDailyAutoExpireIfNeeded()
                                                    if (count > 0) {
                                                        Toast.makeText(
                                                            context,
                                                            "已将 $count 个旧直播间标记为已失效",
                                                            Toast.LENGTH_SHORT,
                                                        ).show()
                                                    }
                                                }
                                            },
                                            onDailyAutoExpireMinutesChange = { minutes ->
                                                repo.updateSettings { it.copy(dailyAutoExpireMinutesOfDay = minutes) }
                                                val count = repo.applyDailyAutoExpireIfNeeded()
                                                if (count > 0) {
                                                    Toast.makeText(
                                                        context,
                                                        "已标记 $count 个旧直播间为已失效",
                                                        Toast.LENGTH_SHORT,
                                                    ).show()
                                                }
                                            },
                                            onOpenOcrRegionSettings = { destination = AppDestination.OcrRegion },
                                            onOpenFloatingOrbSettings = { destination = AppDestination.FloatingOrbSettings },
                                            onThemeModeChange = { mode: AppThemeMode ->
                                                repo.updateSettings { it.copy(themeMode = mode) }
                                            },
                                            onOpenNotifications = { SystemSettingsNavigator.openNotificationSettings(context) },
                                            onOpenExactAlarm = { SystemSettingsNavigator.openExactAlarmSettings(context) },
                                            onOpenBattery = { SystemSettingsNavigator.openBatteryOptimizationSettings(context) },
                                            onOpenOverlaySettings = { SystemSettingsNavigator.openOverlayPermissionSettings(context) },
                                            onOpenAccessibilitySettings = { SystemSettingsNavigator.openAccessibilitySettings(context) },
                                            onOpenAutostart = { SystemSettingsNavigator.openAutostart(context) },
                                            onOpenBackgroundPopup = { SystemSettingsNavigator.openBackgroundPopup(context) },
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
                                        onSave = { id, name, url, enabled, priority, leadOverride ->
                                            repo.saveRoom(
                                                id = id,
                                                name = name,
                                                url = url,
                                                enabled = enabled,
                                                priority = priority,
                                                leadSecondsOverride = leadOverride,
                                            )
                                            GiftScheduler.scheduleNext(context)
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
                        enter = fadeIn(tween(160)),
                        exit = fadeOut(tween(110)),
                        modifier = Modifier.align(Alignment.BottomCenter),
                    ) {
                        HyperOsGlassBottomBar(
                            pageFraction = pageFraction,
                            backdropLayer = backdropLayer,
                            onSelectMonitor = {
                                coroutineScope.launch {
                                    pagerState.animateScrollToPage(
                                        page = 0,
                                        animationSpec = spring(dampingRatio = 0.86f, stiffness = 420f),
                                    )
                                }
                            },
                            onSelectSettings = {
                                coroutineScope.launch {
                                    pagerState.animateScrollToPage(
                                        page = 1,
                                        animationSpec = spring(dampingRatio = 0.86f, stiffness = 420f),
                                    )
                                }
                            },
                            onOpenSearch = {
                                searchOverlayOpen = true
                            },
                        )
                    }
                }
            }

            // Full-screen overlay Search sheet: keeps HorizontalPager alive underneath (ZERO teardown stutter!)
            AnimatedVisibility(
                visible = searchOverlayOpen,
                enter = fadeIn(tween(180)) + slideInVertically(
                    animationSpec = tween(220, easing = FastOutSlowInEasing),
                    initialOffsetY = { it / 16 },
                ),
                exit = fadeOut(tween(140)) + slideOutVertically(
                    animationSpec = tween(170, easing = FastOutLinearInEasing),
                    targetOffsetY = { it / 18 },
                ),
            ) {
                RoomSearchScreen(
                    rooms = rooms,
                    settings = settings,
                    nowElapsed = nowElapsed,
                    nowWall = nowWall,
                    onJumpRoom = { room -> openDouyinRoom(room) },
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
                enter = fadeIn(tween(180)) + slideInVertically(
                    animationSpec = tween(220, easing = FastOutSlowInEasing),
                    initialOffsetY = { it / 18 },
                ),
                exit = fadeOut(tween(140)) + slideOutVertically(
                    animationSpec = tween(170, easing = FastOutLinearInEasing),
                    targetOffsetY = { it / 18 },
                ),
            ) {
                HelpGuideOverlay(
                    isFirstLaunch = isFirstLaunchGuide,
                    permissions = permissions,
                    onOpenOverlaySettings = { SystemSettingsNavigator.openOverlayPermissionSettings(context) },
                    onOpenAccessibilitySettings = { SystemSettingsNavigator.openAccessibilitySettings(context) },
                    onOpenNotifications = { SystemSettingsNavigator.openNotificationSettings(context) },
                    onOpenExactAlarm = { SystemSettingsNavigator.openExactAlarmSettings(context) },
                    onOpenAutostart = { SystemSettingsNavigator.openAutostart(context) },
                    onOpenBackgroundPopup = { SystemSettingsNavigator.openBackgroundPopup(context) },
                    onDismiss = dismissHelpGuide,
                )
            }
        }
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
