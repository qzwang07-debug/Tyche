package com.example.giftbag.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.giftbag.data.AppSettings
import com.example.giftbag.data.AppThemeMode
import com.example.giftbag.data.DailyAutoExpireDefaults
import com.example.giftbag.data.FloatingOrbAutoHideOption
import com.example.giftbag.data.LeadTimePolicy
import com.example.giftbag.ui.components.AppCard
import com.example.giftbag.ui.components.AppDialog
import com.example.giftbag.ui.components.AppDropdownRow
import com.example.giftbag.ui.components.AppGroupedCard
import com.example.giftbag.ui.components.AppInsetDivider
import com.example.giftbag.ui.components.AppListRow
import com.example.giftbag.ui.components.AppPrimaryButton
import com.example.giftbag.ui.components.AppSecondaryButton
import com.example.giftbag.ui.components.AppSlider
import com.example.giftbag.ui.components.AppSmallTitle
import com.example.giftbag.ui.components.AppSwitch
import com.example.giftbag.ui.components.AppTabRow
import com.example.giftbag.ui.components.LocalPowerSavingMode
import com.example.giftbag.ui.components.LocalStatusPalette
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs
import kotlin.math.roundToInt

@Immutable
data class PermissionStatusSnapshot(
    val notificationsGranted: Boolean,
    val exactAlarmGranted: Boolean,
    val batteryIgnored: Boolean,
    val douyinInstalled: Boolean,
    val overlayGranted: Boolean,
    val accessibilityEnabled: Boolean,
)

private val ThemeTabs = listOf("跟随系统", "浅色", "深色")

@Composable
fun SettingsScreen(
    settings: AppSettings,
    permissions: PermissionStatusSnapshot,
    contentPadding: PaddingValues,
    onLeadSecondsChange: (Int) -> Unit,
    onNotificationChange: (Boolean) -> Unit,
    onForceJumpChange: (Boolean) -> Unit,
    onLoopPatrolChange: (Boolean) -> Unit,
    onSendTestNotification: () -> Unit,
    onFloatingTriggerChange: (Boolean) -> Unit,
    onFloatingAutoHideChange: (FloatingOrbAutoHideOption) -> Unit,
    onAutoFetchLinkChange: (Boolean) -> Unit,
    onExpiredJumpToProfileChange: (Boolean) -> Unit,
    onDailyAutoExpireEnabledChange: (Boolean) -> Unit,
    onDailyAutoExpireMinutesChange: (Int) -> Unit,
    onOpenOcrRegionSettings: () -> Unit,
    onOpenFloatingOrbSettings: () -> Unit,
    onThemeModeChange: (AppThemeMode) -> Unit,
    onPowerSavingModeChange: (Boolean) -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenExactAlarm: () -> Unit,
    onOpenBattery: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenAutostart: () -> Unit,
    onOpenBackgroundPopup: () -> Unit,
    onOpenHelpGuide: () -> Unit,
) {
    val palette = LocalStatusPalette.current
    val powerSaving = LocalPowerSavingMode.current
    var showExpireTimeDialog by remember { mutableStateOf(false) }
    val selectedThemeIndex = when (settings.themeMode) {
        AppThemeMode.SYSTEM -> 0
        AppThemeMode.LIGHT -> 1
        AppThemeMode.DARK -> 2
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "sec_reminder", contentType = "settings_group") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AppSmallTitle(text = "提醒")
                AppGroupedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "提前提醒",
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${settings.defaultLeadSeconds} 秒",
                                fontSize = 14.5.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.primary,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        AppSlider(
                            value = settings.defaultLeadSeconds.toFloat(),
                            onValueChange = { onLeadSecondsChange(LeadTimePolicy.normalize(it.roundToInt())) },
                            valueRange = LeadTimePolicy.MIN_SECONDS.toFloat()..LeadTimePolicy.MAX_SECONDS.toFloat(),
                            steps = 10,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    AppInsetDivider()
                    AppListRow(
                        title = "通知提醒",
                        trailing = {
                            AppSwitch(checked = settings.notificationEnabled, onCheckedChange = onNotificationChange)
                        },
                    )
                    AppInsetDivider()
                    AppListRow(
                        title = "到点强制跳转",
                        trailing = {
                            AppSwitch(checked = settings.forceJumpEnabled, onCheckedChange = onForceJumpChange)
                        },
                    )
                    AppInsetDivider()
                    AppListRow(
                        title = "循环巡检模式",
                        trailing = {
                            AppSwitch(checked = settings.loopPatrolEnabled, onCheckedChange = onLoopPatrolChange)
                        },
                    )
                    AppInsetDivider()
                    AppListRow(
                        title = "测试通知",
                        valueText = "立即发送",
                        showChevron = true,
                        onClick = onSendTestNotification,
                    )
                }
            }
        }

        item(key = "sec_capture", contentType = "settings_group") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AppSmallTitle(text = "捕获与识别")
                AppGroupedCard(modifier = Modifier.fillMaxWidth()) {
                    AppListRow(
                        title = "悬浮球",
                        trailing = {
                            AppSwitch(checked = settings.floatingTriggerEnabled, onCheckedChange = onFloatingTriggerChange)
                        },
                    )
                    AppInsetDivider()
                    AppDropdownRow(
                        title = "贴边隐藏时间",
                        options = FloatingOrbAutoHideOption.entries,
                        selected = settings.floatingOrbConfig.autoHideOption,
                        labelOf = { it.label },
                        onSelect = onFloatingAutoHideChange,
                    )
                    AppInsetDivider()
                    AppListRow(
                        title = "悬浮球手势",
                        valueText = if (settings.floatingOrbConfig.gesturesEnabled) "已开启" else "已关闭",
                        valueColor = if (settings.floatingOrbConfig.gesturesEnabled) palette.green else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        showChevron = true,
                        onClick = onOpenFloatingOrbSettings,
                    )
                    AppInsetDivider()
                    AppListRow(
                        title = "自动获取分享链接",
                        trailing = {
                            AppSwitch(checked = settings.autoFetchLinkEnabled, onCheckedChange = onAutoFetchLinkChange)
                        },
                    )
                    AppInsetDivider()
                    AppListRow(
                        title = "失效直达主播主页",
                        trailing = {
                            AppSwitch(
                                checked = settings.expiredJumpToProfileEnabled,
                                onCheckedChange = onExpiredJumpToProfileChange,
                            )
                        },
                    )
                    AppInsetDivider()
                    AppListRow(
                        title = "每日定时失效",
                        trailing = {
                            AppSwitch(
                                checked = settings.dailyAutoExpireEnabled,
                                onCheckedChange = onDailyAutoExpireEnabledChange,
                            )
                        },
                    )
                    AnimatedVisibility(
                        visible = settings.dailyAutoExpireEnabled,
                        enter = if (powerSaving) EnterTransition.None else fadeIn() + expandVertically(),
                        exit = if (powerSaving) ExitTransition.None else fadeOut() + shrinkVertically(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            AppInsetDivider()
                            AppListRow(
                                title = "失效时间",
                                valueText = DailyAutoExpireDefaults.format(settings.dailyAutoExpireMinutesOfDay),
                                valueColor = MiuixTheme.colorScheme.primary,
                                showChevron = true,
                                onClick = { showExpireTimeDialog = true },
                            )
                        }
                    }
                    AppInsetDivider()
                    AppListRow(
                        title = "OCR 识别区域",
                        valueText = if (settings.customOcrRoi != null) "自定义" else "默认",
                        valueColor = if (settings.customOcrRoi != null) palette.green else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        showChevron = true,
                        onClick = onOpenOcrRegionSettings,
                    )
                }
            }
        }

        item(key = "sec_appearance", contentType = "settings_group") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AppSmallTitle(text = "外观")
                AppCard(
                    modifier = Modifier.fillMaxWidth(),
                    insideMargin = PaddingValues(10.dp),
                ) {
                    AppTabRow(
                        tabs = ThemeTabs,
                        selectedTabIndex = selectedThemeIndex,
                        onTabSelected = { index ->
                            val mode = when (index) {
                                1 -> AppThemeMode.LIGHT
                                2 -> AppThemeMode.DARK
                                else -> AppThemeMode.SYSTEM
                            }
                            onThemeModeChange(mode)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        item(key = "sec_power", contentType = "settings_group") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AppSmallTitle(text = "省电与性能")
                AppGroupedCard(modifier = Modifier.fillMaxWidth()) {
                    AppListRow(
                        title = "省电模式",
                        trailing = {
                            AppSwitch(
                                checked = settings.powerSavingModeEnabled,
                                onCheckedChange = onPowerSavingModeChange,
                            )
                        },
                    )
                }
            }
        }

        item(key = "sec_permissions", contentType = "settings_group") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AppSmallTitle(text = "系统权限")
                AppGroupedCard(modifier = Modifier.fillMaxWidth()) {
                    AppListRow(
                        title = "通知权限",
                        valueText = if (permissions.notificationsGranted) "已授权" else "未授权",
                        valueColor = if (permissions.notificationsGranted) palette.green else palette.red,
                        showChevron = true,
                        onClick = onOpenNotifications,
                    )
                    AppInsetDivider()
                    AppListRow(
                        title = "精确闹钟",
                        valueText = if (permissions.exactAlarmGranted) "已授权" else "待开启",
                        valueColor = if (permissions.exactAlarmGranted) palette.green else palette.amber,
                        showChevron = true,
                        onClick = onOpenExactAlarm,
                    )
                    AppInsetDivider()
                    AppListRow(
                        title = "悬浮窗权限",
                        valueText = if (permissions.overlayGranted) "已授权" else "未授权",
                        valueColor = if (permissions.overlayGranted) palette.green else palette.amber,
                        showChevron = true,
                        onClick = onOpenOverlaySettings,
                    )
                    AppInsetDivider()
                    AppListRow(
                        title = "无障碍服务",
                        valueText = if (permissions.accessibilityEnabled) "已开启" else "未开启",
                        valueColor = if (permissions.accessibilityEnabled) palette.green else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        showChevron = true,
                        onClick = onOpenAccessibilitySettings,
                    )
                    AppInsetDivider()
                    AppListRow(
                        title = "后台无限制",
                        valueText = if (permissions.batteryIgnored) "已豁免" else "待设置",
                        valueColor = if (permissions.batteryIgnored) palette.green else palette.amber,
                        showChevron = true,
                        onClick = onOpenBattery,
                    )
                    AppInsetDivider()
                    AppListRow(
                        title = "自启动",
                        valueText = "去设置",
                        showChevron = true,
                        onClick = onOpenAutostart,
                    )
                    AppInsetDivider()
                    AppListRow(
                        title = "后台弹出与链式启动",
                        valueText = "去设置",
                        showChevron = true,
                        onClick = onOpenBackgroundPopup,
                    )
                }
            }
        }

        item(key = "sec_help", contentType = "settings_group") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AppSmallTitle(text = "帮助")
                AppGroupedCard(modifier = Modifier.fillMaxWidth()) {
                    AppListRow(
                        title = "使用帮助",
                        valueText = "图文教程",
                        showChevron = true,
                        onClick = onOpenHelpGuide,
                    )
                }
            }
        }
    }

    if (showExpireTimeDialog) {
        DailyExpireTimePickerDialog(
            initialMinutesOfDay = settings.dailyAutoExpireMinutesOfDay,
            onDismiss = { showExpireTimeDialog = false },
            onConfirm = { minutesOfDay ->
                onDailyAutoExpireMinutesChange(minutesOfDay)
                showExpireTimeDialog = false
            },
        )
    }
}

@Composable
private fun DailyExpireTimePickerDialog(
    initialMinutesOfDay: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    val palette = LocalStatusPalette.current
    val safeInitial = DailyAutoExpireDefaults.normalizeMinutes(initialMinutesOfDay)
    val initialHour = safeInitial / 60
    val initialMinute = safeInitial % 60
    val itemHeight = 40.dp
    val itemHeightPx = with(LocalDensity.current) { itemHeight.toPx() }
    val coroutineScope = rememberCoroutineScope()

    val hourState = rememberLazyListState(initialFirstVisibleItemIndex = initialHour)
    val minuteState = rememberLazyListState(initialFirstVisibleItemIndex = initialMinute)

    val selectedHour by remember {
        derivedStateOf {
            val offsetIndex = if (hourState.firstVisibleItemScrollOffset >= itemHeightPx / 2f) 1 else 0
            (hourState.firstVisibleItemIndex + offsetIndex).coerceIn(0, 23)
        }
    }
    val selectedMinute by remember {
        derivedStateOf {
            val offsetIndex = if (minuteState.firstVisibleItemScrollOffset >= itemHeightPx / 2f) 1 else 0
            (minuteState.firstVisibleItemIndex + offsetIndex).coerceIn(0, 59)
        }
    }

    val presets = listOf(0 * 60, 2 * 60, 3 * 60, 4 * 60, 6 * 60)
    val currentMinutes = selectedHour * 60 + selectedMinute

    AppDialog(
        show = true,
        title = "每日定时失效时间",
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Quick preset pills
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                presets.forEach { preset ->
                    val isSelected = preset == currentMinutes
                    val bg = if (isSelected) {
                        MiuixTheme.colorScheme.primary.copy(alpha = if (palette.isDark) 0.24f else 0.13f)
                    } else {
                        MiuixTheme.colorScheme.surfaceContainerHigh
                    }
                    val border = if (isSelected) {
                        MiuixTheme.colorScheme.primary.copy(alpha = 0.55f)
                    } else {
                        Color.Transparent
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(bg)
                            .border(1.dp, border, RoundedCornerShape(10.dp))
                            .clickable {
                                coroutineScope.launch {
                                    hourState.animateScrollToItem(preset / 60)
                                }
                                coroutineScope.launch {
                                    minuteState.animateScrollToItem(preset % 60)
                                }
                            }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = DailyAutoExpireDefaults.format(preset),
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isSelected) {
                                MiuixTheme.colorScheme.primary
                            } else {
                                MiuixTheme.colorScheme.onSurfaceVariantSummary
                            },
                            maxLines = 1,
                        )
                    }
                }
            }

            // Dual snapping wheel picker (Hour : Minute)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(itemHeight * 5),
                contentAlignment = Alignment.Center,
            ) {
                // Center highlight pill
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(itemHeight)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            MiuixTheme.colorScheme.primary.copy(alpha = if (palette.isDark) 0.16f else 0.09f),
                        )
                        .border(
                            width = 0.75.dp,
                            color = MiuixTheme.colorScheme.primary.copy(alpha = if (palette.isDark) 0.34f else 0.20f),
                            shape = RoundedCornerShape(12.dp),
                        ),
                )

                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    WheelNumberColumn(
                        count = 24,
                        listState = hourState,
                        selectedValue = selectedHour,
                        itemHeight = itemHeight,
                        suffix = "时",
                        onTapValue = { value ->
                            coroutineScope.launch { hourState.animateScrollToItem(value) }
                        },
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = ":",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    WheelNumberColumn(
                        count = 60,
                        listState = minuteState,
                        selectedValue = selectedMinute,
                        itemHeight = itemHeight,
                        suffix = "分",
                        onTapValue = { value ->
                            coroutineScope.launch { minuteState.animateScrollToItem(value) }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AppSecondaryButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
                AppPrimaryButton(
                    text = "确定",
                    onClick = { onConfirm(selectedHour * 60 + selectedMinute) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun WheelNumberColumn(
    count: Int,
    listState: androidx.compose.foundation.lazy.LazyListState,
    selectedValue: Int,
    itemHeight: androidx.compose.ui.unit.Dp,
    suffix: String,
    onTapValue: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val snapBehavior = rememberSnapFlingBehavior(lazyListState = listState)
    LazyColumn(
        state = listState,
        flingBehavior = snapBehavior,
        contentPadding = PaddingValues(vertical = itemHeight * 2),
        modifier = modifier.height(itemHeight * 5),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        items(count) { value ->
            val distance = abs(value - selectedValue)
            val isSelected = distance == 0
            val itemAlpha = when (distance) {
                0 -> 1f
                1 -> 0.56f
                else -> 0.26f
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(itemHeight)
                    .clickable { onTapValue(value) }
                    .alpha(itemAlpha),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = "%02d".format(value),
                        fontSize = if (isSelected) 21.sp else 16.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        fontFamily = FontFamily.Monospace,
                        color = if (isSelected) {
                            MiuixTheme.colorScheme.primary
                        } else {
                            MiuixTheme.colorScheme.onSurface
                        },
                    )
                    if (isSelected) {
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = suffix,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = MiuixTheme.colorScheme.primary.copy(alpha = 0.85f),
                        )
                    }
                }
            }
        }
    }
}
