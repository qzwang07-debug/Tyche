package com.example.giftbag.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.giftbag.data.AppSettings
import com.example.giftbag.data.AppThemeMode
import com.example.giftbag.data.FloatingOrbAutoHideOption
import com.example.giftbag.data.LeadTimePolicy
import com.example.giftbag.ui.components.AppCard
import com.example.giftbag.ui.components.AppDropdownRow
import com.example.giftbag.ui.components.AppGroupedCard
import com.example.giftbag.ui.components.AppInsetDivider
import com.example.giftbag.ui.components.AppListRow
import com.example.giftbag.ui.components.AppSlider
import com.example.giftbag.ui.components.AppSmallTitle
import com.example.giftbag.ui.components.AppSwitch
import com.example.giftbag.ui.components.AppTabRow
import com.example.giftbag.ui.components.LocalStatusPalette
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

data class PermissionStatusSnapshot(
    val notificationsGranted: Boolean,
    val exactAlarmGranted: Boolean,
    val batteryIgnored: Boolean,
    val douyinInstalled: Boolean,
    val overlayGranted: Boolean,
    val accessibilityEnabled: Boolean,
)

@Composable
fun SettingsScreen(
    settings: AppSettings,
    permissions: PermissionStatusSnapshot,
    contentPadding: PaddingValues,
    onLeadSecondsChange: (Int) -> Unit,
    onNotificationChange: (Boolean) -> Unit,
    onForceJumpChange: (Boolean) -> Unit,
    onSendTestNotification: () -> Unit,
    onFloatingTriggerChange: (Boolean) -> Unit,
    onFloatingAutoHideChange: (FloatingOrbAutoHideOption) -> Unit,
    onAutoFetchLinkChange: (Boolean) -> Unit,
    onExpiredJumpToProfileChange: (Boolean) -> Unit,
    onOpenOcrRegionSettings: () -> Unit,
    onOpenFloatingOrbSettings: () -> Unit,
    onThemeModeChange: (AppThemeMode) -> Unit,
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
    val themeTabs = listOf("跟随系统", "浅色", "深色")
    val selectedThemeIndex = when (settings.themeMode) {
        AppThemeMode.SYSTEM -> 0
        AppThemeMode.LIGHT -> 1
        AppThemeMode.DARK -> 2
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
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
                title = "测试通知",
                valueText = "立即发送",
                showChevron = true,
                onClick = onSendTestNotification,
            )
        }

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
                title = "OCR 识别区域",
                valueText = if (settings.customOcrRoi != null) "自定义" else "默认",
                valueColor = if (settings.customOcrRoi != null) palette.green else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                showChevron = true,
                onClick = onOpenOcrRegionSettings,
            )
        }

        AppSmallTitle(text = "外观")
        AppCard(
            modifier = Modifier.fillMaxWidth(),
            insideMargin = PaddingValues(10.dp),
        ) {
            AppTabRow(
                tabs = themeTabs,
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

        AppSmallTitle(text = "帮助")
        AppGroupedCard(modifier = Modifier.fillMaxWidth()) {
            AppListRow(
                title = "使用帮助",
                valueText = "图文教程",
                showChevron = true,
                onClick = onOpenHelpGuide,
            )
        }

        Spacer(Modifier.height(104.dp))
    }
}
