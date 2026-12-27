package com.example.giftbag.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.giftbag.data.FloatingOrbConfig
import com.example.giftbag.data.FloatingShortcutAction
import com.example.giftbag.ui.components.AppDialog
import com.example.giftbag.ui.components.AppGroupedCard
import com.example.giftbag.ui.components.AppIcons
import com.example.giftbag.ui.components.AppInsetDivider
import com.example.giftbag.ui.components.AppListRow
import com.example.giftbag.ui.components.AppSecondaryButton
import com.example.giftbag.ui.components.AppSmallTitle
import com.example.giftbag.ui.components.AppSwitch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class EditingGestureDirection(val dialogTitle: String) {
    DOWN("下滑动作"),
    UP("上滑动作"),
    INWARD("向内滑动作"),
}

@Composable
fun FloatingOrbSettingsScreen(
    config: FloatingOrbConfig,
    contentPadding: PaddingValues,
    onConfigChange: (FloatingOrbConfig) -> Unit,
) {
    var editingDirection by remember { mutableStateOf<EditingGestureDirection?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AppSmallTitle(text = "快捷操作")
        AppGroupedCard(modifier = Modifier.fillMaxWidth()) {
            AppListRow(
                title = "贴边快捷滑动",
                trailing = {
                    AppSwitch(
                        checked = config.gesturesEnabled,
                        onCheckedChange = { enabled ->
                            onConfigChange(config.copy(gesturesEnabled = enabled))
                        },
                    )
                },
            )
        }

        AppSmallTitle(text = "手势方向")
        AppGroupedCard(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (config.gesturesEnabled) 1f else 0.45f),
        ) {
            AppListRow(
                title = "下滑动作",
                valueText = config.swipeDownAction.label,
                showChevron = true,
                onClick = if (config.gesturesEnabled) {
                    { editingDirection = EditingGestureDirection.DOWN }
                } else {
                    null
                },
            )
            AppInsetDivider()
            AppListRow(
                title = "上滑动作",
                valueText = config.swipeUpAction.label,
                showChevron = true,
                onClick = if (config.gesturesEnabled) {
                    { editingDirection = EditingGestureDirection.UP }
                } else {
                    null
                },
            )
            AppInsetDivider()
            AppListRow(
                title = "向内滑动作",
                valueText = config.swipeInwardAction.label,
                showChevron = true,
                onClick = if (config.gesturesEnabled) {
                    { editingDirection = EditingGestureDirection.INWARD }
                } else {
                    null
                },
            )
        }

        Spacer(Modifier.height(6.dp))
        AppSecondaryButton(
            text = "恢复默认手势",
            onClick = { onConfigChange(FloatingOrbConfig()) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(14.dp))
    }

    editingDirection?.let { direction ->
        val currentAction = when (direction) {
            EditingGestureDirection.DOWN -> config.swipeDownAction
            EditingGestureDirection.UP -> config.swipeUpAction
            EditingGestureDirection.INWARD -> config.swipeInwardAction
        }
        AppDialog(
            show = true,
            title = direction.dialogTitle,
            onDismissRequest = { editingDirection = null },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                FloatingShortcutAction.entries.forEachIndexed { index, action ->
                    val selected = action == currentAction
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val updated = when (direction) {
                                    EditingGestureDirection.DOWN -> config.copy(swipeDownAction = action)
                                    EditingGestureDirection.UP -> config.copy(swipeUpAction = action)
                                    EditingGestureDirection.INWARD -> config.copy(swipeInwardAction = action)
                                }
                                onConfigChange(updated)
                                editingDirection = null
                            }
                            .padding(horizontal = 4.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = action.label,
                            fontSize = 15.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (selected) {
                            Icon(
                                imageVector = AppIcons.Check,
                                contentDescription = "已选择",
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    if (index < FloatingShortcutAction.entries.lastIndex) {
                        AppInsetDivider()
                    }
                }
            }
        }
    }
}
