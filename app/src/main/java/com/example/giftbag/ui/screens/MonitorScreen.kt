package com.example.giftbag.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.giftbag.capture.MonitorSessionState
import com.example.giftbag.data.AppSettings
import com.example.giftbag.data.Room
import com.example.giftbag.data.RoomWithEvent
import com.example.giftbag.ui.components.AppCard
import com.example.giftbag.ui.components.AppCompactButton
import com.example.giftbag.ui.components.AppDangerButton
import com.example.giftbag.ui.components.AppDialog
import com.example.giftbag.ui.components.AppGroupedCard
import com.example.giftbag.ui.components.AppIcons
import com.example.giftbag.ui.components.AppInsetDivider
import com.example.giftbag.ui.components.AppPrimaryButton
import com.example.giftbag.ui.components.AppSecondaryButton
import com.example.giftbag.ui.components.AppSwitch
import com.example.giftbag.ui.components.BadgeTone
import com.example.giftbag.ui.components.CountdownText
import com.example.giftbag.ui.components.LiquidGlassSphereButton
import com.example.giftbag.ui.components.LiquidGlassSphereShader
import com.example.giftbag.ui.components.LocalStatusPalette
import com.example.giftbag.ui.components.StatusBadge
import com.example.giftbag.ui.components.formatSecondsMMSS
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

@Composable
fun MonitorScreen(
    rooms: List<RoomWithEvent>,
    settings: AppSettings,
    monitorState: MonitorSessionState,
    nowElapsed: Long,
    nowWall: Long,
    contentPadding: PaddingValues,
    onJumpRoom: (Room) -> Unit,
    onEditRoom: (Room) -> Unit,
    onDeleteRoom: (Room) -> Unit,
    onAddRoom: () -> Unit,
    onPauseAllChange: (Boolean) -> Unit,
    onReadClipboardQuickSave: () -> Unit,
    onStopCapture: () -> Unit,
    onDismissSession: () -> Unit,
) {
    var pendingDeleteRoom by remember { mutableStateOf<Room?>(null) }
    var openSwipeRoomId by remember { mutableStateOf<Long?>(null) }

    val sortedItems = remember(rooms, settings.defaultLeadSeconds, settings.allPaused, nowElapsed / 1000L) {
        QueueDisplayHelper.buildSortedItems(
            rooms = rooms,
            defaultLeadSeconds = settings.defaultLeadSeconds,
            allPaused = settings.allPaused,
            nowElapsed = nowElapsed,
            nowWall = nowWall,
        )
    }
    val tickingCount = remember(sortedItems) {
        sortedItems.count { it.rowState == QueueRowState.ACTIVE_SCHEDULED || it.rowState == QueueRowState.PAUSED }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Compact summary status bar + default-ON reminder toggle
        item(key = "top_strip") {
            MonitorStatusHeaderCard(
                tickingCount = tickingCount,
                leadSeconds = settings.defaultLeadSeconds,
                remindersEnabled = !settings.allPaused,
                onRemindersEnabledChange = { enabled -> onPauseAllChange(!enabled) },
            )
        }

        // Transient capture/auto-fetch banner only while active
        when (monitorState) {
            is MonitorSessionState.Scanning -> item(key = "session_scan") {
                CompactSessionBanner(
                    title = "正在识别 · ${monitorState.roomName}",
                    badgeText = "识别中",
                    tone = BadgeTone.AMBER,
                    primaryLabel = "停止",
                    onPrimary = onStopCapture,
                    secondaryLabel = null,
                    onSecondary = null,
                )
            }
            is MonitorSessionState.AutoFetchingLink -> item(key = "session_fetch") {
                CompactSessionBanner(
                    title = monitorState.statusMessage,
                    badgeText = "取链中",
                    tone = BadgeTone.AMBER,
                    primaryLabel = "停止",
                    onPrimary = onStopCapture,
                    secondaryLabel = null,
                    onSecondary = null,
                )
            }
            is MonitorSessionState.WaitingManualLink -> item(key = "session_wait") {
                val elapsedSince = (nowElapsed - monitorState.observedElapsedMs).coerceAtLeast(0L)
                val remSec = ((monitorState.confirmedSeconds * 1000L - elapsedSince + 999L) / 1000L).toInt().coerceAtLeast(0)
                CompactSessionBanner(
                    title = "待取链 · ${formatSecondsMMSS(remSec)}",
                    badgeText = "待入队",
                    tone = BadgeTone.GREEN,
                    primaryLabel = "读取剪贴板",
                    onPrimary = onReadClipboardQuickSave,
                    secondaryLabel = "取消",
                    onSecondary = onDismissSession,
                )
            }
            is MonitorSessionState.QuickSaved -> item(key = "session_saved") {
                CompactSessionBanner(
                    title = "已入队 · ${monitorState.roomName}",
                    badgeText = formatSecondsMMSS(monitorState.remainingSeconds),
                    tone = BadgeTone.GREEN,
                    primaryLabel = "关闭",
                    onPrimary = onDismissSession,
                    secondaryLabel = null,
                    onSecondary = null,
                )
            }
            is MonitorSessionState.Error -> item(key = "session_err") {
                CompactSessionBanner(
                    title = monitorState.message,
                    badgeText = "失败",
                    tone = BadgeTone.RED,
                    primaryLabel = "关闭",
                    onPrimary = onDismissSession,
                    secondaryLabel = null,
                    onSecondary = null,
                )
            }
            else -> Unit
        }

        // Unified HyperOS grouped queue list
        if (sortedItems.isEmpty()) {
            item(key = "empty_state") {
                AppCard(
                    modifier = Modifier.fillMaxWidth(),
                    insideMargin = PaddingValues(horizontal = 20.dp, vertical = 28.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "暂无监控中的直播间",
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        AppCompactButton(
                            text = "添加直播间",
                            onClick = onAddRoom,
                        )
                    }
                }
            }
        } else {
            item(key = "grouped_queue") {
                AppGroupedCard(modifier = Modifier.fillMaxWidth()) {
                    sortedItems.forEachIndexed { index, item ->
                        val roomId = item.entry.room.id
                        SwipeableGroupedRow(
                            item = item,
                            isOpen = openSwipeRoomId == roomId,
                            onOpenChange = { shouldOpen ->
                                openSwipeRoomId = if (shouldOpen) {
                                    roomId
                                } else if (openSwipeRoomId == roomId) {
                                    null
                                } else {
                                    openSwipeRoomId
                                }
                            },
                            onJump = {
                                openSwipeRoomId = null
                                onJumpRoom(item.entry.room)
                            },
                            onEdit = {
                                openSwipeRoomId = null
                                onEditRoom(item.entry.room)
                            },
                            onDelete = {
                                openSwipeRoomId = null
                                pendingDeleteRoom = item.entry.room
                            },
                        )
                        if (index < sortedItems.lastIndex) {
                            AppInsetDivider()
                        }
                    }
                }
            }
        }
    }

    pendingDeleteRoom?.let { target ->
        AppDialog(
            show = true,
            title = "删除直播间",
            summary = target.name,
            onDismissRequest = { pendingDeleteRoom = null },
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                AppSecondaryButton(
                    text = "取消",
                    onClick = { pendingDeleteRoom = null },
                    modifier = Modifier.weight(1f),
                )
                AppDangerButton(
                    text = "删除",
                    onClick = {
                        onDeleteRoom(target)
                        pendingDeleteRoom = null
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun MonitorStatusHeaderCard(
    tickingCount: Int,
    leadSeconds: Int,
    remindersEnabled: Boolean,
    onRemindersEnabledChange: (Boolean) -> Unit,
) {
    val palette = LocalStatusPalette.current
    val dotColor = when {
        !remindersEnabled -> palette.amber
        tickingCount > 0 -> palette.green
        else -> MiuixTheme.colorScheme.primary
    }
    val statusText = when {
        !remindersEnabled && tickingCount > 0 -> "已静默 · $tickingCount 个倒计时中"
        !remindersEnabled -> "已静默 · 仅显示倒计时"
        tickingCount > 0 -> "$tickingCount 个倒计时中 · 提前 ${leadSeconds}s"
        else -> "监控待命中 · 提前 ${leadSeconds}s"
    }
    val textColor = when {
        !remindersEnabled -> palette.amber
        tickingCount > 0 -> MiuixTheme.colorScheme.onSurface
        else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    }

    AppCard(
        modifier = Modifier.fillMaxWidth(),
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 11.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(dotColor.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                }
                Text(
                    text = statusText,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "提醒",
                    fontSize = 13.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                AppSwitch(
                    checked = remindersEnabled,
                    onCheckedChange = onRemindersEnabledChange,
                )
            }
        }
    }
}

@Composable
private fun CompactSessionBanner(
    title: String,
    badgeText: String,
    tone: BadgeTone,
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String?,
    onSecondary: (() -> Unit)?,
) {
    val palette = LocalStatusPalette.current
    val borderColor = when (tone) {
        BadgeTone.GREEN -> palette.green.copy(alpha = 0.4f)
        BadgeTone.AMBER -> palette.amber.copy(alpha = 0.4f)
        BadgeTone.RED -> palette.red.copy(alpha = 0.4f)
        BadgeTone.NEUTRAL -> MiuixTheme.colorScheme.outline
    }
    AppCard(
        modifier = Modifier.fillMaxWidth(),
        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        borderColor = borderColor,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatusBadge(text = badgeText, tone = tone)
            Text(
                text = title,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (secondaryLabel != null && onSecondary != null) {
                AppCompactButton(text = secondaryLabel, onClick = onSecondary, primary = false)
            }
            AppCompactButton(text = primaryLabel, onClick = onPrimary)
        }
    }
}

@Composable
private fun SwipeableGroupedRow(
    item: QueueDisplayItem,
    isOpen: Boolean,
    onOpenChange: (Boolean) -> Unit,
    onJump: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val actionWidthDp = 112.dp
    val actionWidthPx = remember(density) { with(density) { actionWidthDp.toPx() } }
    val offsetX = remember(item.entry.room.id) { Animatable(0f) }

    LaunchedEffect(isOpen) {
        val target = if (isOpen) -actionWidthPx else 0f
        if (offsetX.targetValue != target) {
            offsetX.animateTo(target, tween(180))
        }
    }

    val revealFraction = (-offsetX.value / actionWidthPx).coerceIn(0f, 1f)
    val palette = LocalStatusPalette.current
    val room = item.entry.room
    val barColor = when (item.rowState) {
        QueueRowState.ACTIVE_SCHEDULED -> when {
            item.remainingMillis <= 15_000L -> palette.red
            item.remainingMillis <= 60_000L -> palette.amber
            else -> palette.green
        }
        QueueRowState.PAUSED -> palette.amber
        QueueRowState.LINK_EXPIRED -> palette.amber.copy(alpha = 0.45f)
        QueueRowState.ENDED, QueueRowState.DISABLED, QueueRowState.IDLE ->
            MiuixTheme.colorScheme.outline.copy(alpha = 0.4f)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(MiuixTheme.colorScheme.surfaceContainer),
    ) {
        // Revealed circular liquid-glass icon spheres (pen & trash, no Chinese labels)
        Row(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(actionWidthDp)
                .padding(end = 12.dp)
                .graphicsLayer {
                    alpha = revealFraction
                    val s = 0.80f + 0.20f * revealFraction
                    scaleX = s
                    scaleY = s
                },
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LiquidGlassSphereButton(
                icon = AppIcons.Edit,
                contentDescription = "编辑",
                tintColor = if (palette.isDark) {
                    LiquidGlassSphereShader.EditSlateDark
                } else {
                    LiquidGlassSphereShader.EditSlateLight
                },
                onClick = onEdit,
                size = 42.dp,
                iconSize = 18.dp,
            )
            LiquidGlassSphereButton(
                icon = AppIcons.Delete,
                contentDescription = "删除",
                tintColor = LiquidGlassSphereShader.DeleteCrimson,
                onClick = onDelete,
                size = 42.dp,
                iconSize = 18.dp,
            )
        }

        // Opaque sliding foreground row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                .background(MiuixTheme.colorScheme.surfaceContainer)
                .pointerInput(room.id, actionWidthPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var initialDelta = 0f
                        val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                            val rowAlreadyOpen = offsetX.value < -1f
                            if (over < 0f || rowAlreadyOpen) {
                                initialDelta = over
                                change.consume()
                            }
                        }
                        if (drag != null) {
                            val rowAlreadyOpen = offsetX.value < -1f
                            if (initialDelta < 0f || rowAlreadyOpen) {
                                scope.launch {
                                    val start = (offsetX.value + initialDelta).coerceIn(-actionWidthPx, 0f)
                                    offsetX.snapTo(start)
                                }
                                horizontalDrag(drag.id) { change ->
                                    val dx = change.positionChange().x
                                    change.consume()
                                    val next = (offsetX.value + dx).coerceIn(-actionWidthPx, 0f)
                                    scope.launch { offsetX.snapTo(next) }
                                }
                                scope.launch {
                                    val shouldOpen = offsetX.value < -actionWidthPx * 0.4f
                                    onOpenChange(shouldOpen)
                                    offsetX.animateTo(if (shouldOpen) -actionWidthPx else 0f, tween(180))
                                }
                            }
                        }
                    }
                }
                .then(if (isOpen) Modifier.clickable { onOpenChange(false) } else Modifier)
                .padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = room.name,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    when (item.rowState) {
                        QueueRowState.ACTIVE_SCHEDULED,
                        QueueRowState.PAUSED,
                        -> CountdownText(
                            millis = item.remainingMillis,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = barColor,
                        )
                        QueueRowState.ENDED -> Text(
                            text = "已结束",
                            fontSize = 12.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        QueueRowState.LINK_EXPIRED -> Text(
                            text = "已失效",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.amber,
                        )
                        QueueRowState.DISABLED -> Text(
                            text = "已停用",
                            fontSize = 12.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        QueueRowState.IDLE -> Text(
                            text = "未计时",
                            fontSize = 12.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(palette.neutralContainer),
                ) {
                    if (item.progress > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(item.progress.coerceIn(0f, 1f))
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(3.dp))
                                .background(barColor),
                        )
                    }
                }
            }

            val isExpired = item.rowState == QueueRowState.LINK_EXPIRED
            LiquidGlassSphereButton(
                icon = if (isExpired) AppIcons.Refresh else AppIcons.ArrowRight,
                contentDescription = if (isExpired) "更新直播间" else "跳转直播间",
                tintColor = if (isExpired) {
                    LiquidGlassSphereShader.RefreshAmber
                } else {
                    LiquidGlassSphereShader.CobaltBlue
                },
                onClick = onJump,
                size = 40.dp,
                iconSize = 18.dp,
            )
        }
    }
}
