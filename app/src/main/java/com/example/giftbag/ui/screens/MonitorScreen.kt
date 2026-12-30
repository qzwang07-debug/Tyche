package com.example.giftbag.ui.screens

import androidx.compose.animation.core.animate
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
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
import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.Room
import com.example.giftbag.data.RoomWithEvent
import com.example.giftbag.patrol.PatrolPhase
import com.example.giftbag.patrol.PatrolUiState
import com.example.giftbag.ui.components.AppCard
import com.example.giftbag.ui.components.AppCompactButton
import com.example.giftbag.ui.components.AppDangerButton
import com.example.giftbag.ui.components.AppDialog
import com.example.giftbag.ui.components.AppIcons
import com.example.giftbag.ui.components.AppInsetDivider
import com.example.giftbag.ui.components.AppSecondaryButton
import com.example.giftbag.ui.components.AppSmallTitle
import com.example.giftbag.ui.components.AppSwitch
import com.example.giftbag.ui.components.BadgeTone
import com.example.giftbag.ui.components.CountdownText
import com.example.giftbag.ui.components.LiquidGlassSphereButton
import com.example.giftbag.ui.components.LiquidGlassSphereShader
import com.example.giftbag.ui.components.LocalPowerSavingMode
import com.example.giftbag.ui.components.LocalStatusPalette
import com.example.giftbag.ui.components.StatusBadge
import com.example.giftbag.ui.components.formatSecondsMMSS
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs
import kotlin.math.roundToInt

@Immutable
data class UiClockTick(
    val elapsedMs: Long,
    val wallMs: Long,
)

private val GroupTopShape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
private val GroupBottomShape = RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp)
private val GroupSingleShape = RoundedCornerShape(18.dp)
private val ProgressTrackShape = RoundedCornerShape(3.dp)

@Composable
fun MonitorScreen(
    rooms: List<RoomWithEvent>,
    settings: AppSettings,
    monitorState: MonitorSessionState,
    patrolState: PatrolUiState,
    clockTickProvider: () -> UiClockTick,
    contentPadding: PaddingValues,
    onJumpRoom: (Room) -> Unit,
    onToggleLoopRoom: (Room) -> Unit,
    onEditRoom: (Room) -> Unit,
    onDeleteRoom: (Room) -> Unit,
    onAddRoom: () -> Unit,
    onPauseAllChange: (Boolean) -> Unit,
    onReadClipboardQuickSave: () -> Unit,
    onStopCapture: () -> Unit,
    onDismissSession: () -> Unit,
    onPatrolNext: () -> Unit,
    onPatrolTogglePause: () -> Unit,
    onPatrolResetHibernation: () -> Unit,
) {
    var pendingDeleteRoom by remember { mutableStateOf<Room?>(null) }
    var openSwipeRoomId by remember { mutableStateOf<Long?>(null) }

    // Structural-only epoch derived from clock: ONLY flips when an active room actually finishes
    // (00:00) OR when the calendar minute changes!
    // Result: 1-second ticks NEVER re-sort 60 rooms and NEVER recompose LazyColumn or history rows!
    val structuralEpoch by remember(rooms, settings.allPaused, clockTickProvider) {
        derivedStateOf {
            val tick = clockTickProvider()
            var stillActiveMask = 0L
            var bit = 1L
            for (entry in rooms) {
                val room = entry.room
                val ev = entry.event
                if (room.enabled && !room.linkExpired && ev != null &&
                    (ev.status == EventStatus.SCHEDULED || ev.status == EventStatus.RELAY_PENDING)
                ) {
                    if (ev.remainingMillisAt(tick.elapsedMs, tick.wallMs) > 0L) {
                        stillActiveMask = stillActiveMask xor bit
                    }
                    bit = bit shl 1
                }
            }
            (tick.wallMs / 60_000L) to stillActiveMask
        }
    }

    val flatModel = remember(rooms, settings.defaultLeadSeconds, settings.allPaused, structuralEpoch) {
        val tick = clockTickProvider()
        val sorted = QueueDisplayHelper.buildSortedItems(
            rooms = rooms,
            defaultLeadSeconds = settings.defaultLeadSeconds,
            allPaused = settings.allPaused,
            nowElapsed = tick.elapsedMs,
            nowWall = tick.wallMs,
        )
        val sections = QueueDisplayHelper.buildGroupedSections(
            sortedItems = sorted,
            nowWall = tick.wallMs,
        )
        val activeCount = sorted.count { QueueDisplayHelper.isActiveCountdown(it.rowState) }
        activeCount to QueueDisplayHelper.flattenSections(sections)
    }
    val tickingCount = flatModel.first
    val flatItems = flatModel.second

    val handleOpenSwipe = remember {
        { roomId: Long, shouldOpen: Boolean ->
            openSwipeRoomId = if (shouldOpen) {
                roomId
            } else if (openSwipeRoomId == roomId) {
                null
            } else {
                openSwipeRoomId
            }
        }
    }
    val handleJump = remember(onJumpRoom) {
        { room: Room ->
            openSwipeRoomId = null
            onJumpRoom(room)
        }
    }
    val handleToggleLoop = remember(onToggleLoopRoom) {
        { room: Room ->
            openSwipeRoomId = null
            onToggleLoopRoom(room)
        }
    }
    val handleEdit = remember(onEditRoom) {
        { room: Room ->
            openSwipeRoomId = null
            onEditRoom(room)
        }
    }
    val handleRequestDelete = remember {
        { room: Room ->
            openSwipeRoomId = null
            pendingDeleteRoom = room
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        // Compact summary status bar + default-ON reminder toggle
        item(key = "top_strip", contentType = "top_strip") {
            Box(modifier = Modifier.padding(bottom = 12.dp)) {
                MonitorStatusHeaderCard(
                    tickingCount = tickingCount,
                    leadSeconds = settings.defaultLeadSeconds,
                    remindersEnabled = !settings.allPaused,
                    onRemindersEnabledChange = { enabled -> onPauseAllChange(!enabled) },
                )
            }
        }

        // Active / paused / hibernated Loop Patrol banner
        if (patrolState.isBannerVisibleInApp) {
            item(key = "patrol_banner", contentType = "banner") {
                Box(modifier = Modifier.padding(bottom = 12.dp)) {
                    PatrolStatusBanner(
                        patrolState = patrolState,
                        onNext = onPatrolNext,
                        onTogglePause = onPatrolTogglePause,
                        onResetHibernation = onPatrolResetHibernation,
                    )
                }
            }
        }

        // Transient capture/auto-fetch banner only while active
        when (monitorState) {
            is MonitorSessionState.Scanning -> item(key = "session_scan", contentType = "banner") {
                Box(modifier = Modifier.padding(bottom = 12.dp)) {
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
            }
            is MonitorSessionState.AutoFetchingLink -> item(key = "session_fetch", contentType = "banner") {
                Box(modifier = Modifier.padding(bottom = 12.dp)) {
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
            }
            is MonitorSessionState.WaitingManualLink -> item(key = "session_wait", contentType = "banner") {
                val tick = clockTickProvider()
                val elapsedSince = (tick.elapsedMs - monitorState.observedElapsedMs).coerceAtLeast(0L)
                val remSec = ((monitorState.confirmedSeconds * 1000L - elapsedSince + 999L) / 1000L)
                    .toInt()
                    .coerceAtLeast(0)
                Box(modifier = Modifier.padding(bottom = 12.dp)) {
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
            }
            is MonitorSessionState.QuickSaved -> item(key = "session_saved", contentType = "banner") {
                Box(modifier = Modifier.padding(bottom = 12.dp)) {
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
            }
            is MonitorSessionState.Error -> item(key = "session_err", contentType = "banner") {
                Box(modifier = Modifier.padding(bottom = 12.dp)) {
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
            }
            else -> Unit
        }

        // True per-row virtualized grouped cards
        if (flatItems.isEmpty()) {
            item(key = "empty_state", contentType = "empty") {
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
            items(
                items = flatItems,
                key = { it.key },
                contentType = { it.contentType },
            ) { flatItem ->
                MonitorFlatRowSlot(
                    flatItem = flatItem,
                    isSwipeOpen = flatItem is MonitorFlatItem.RoomRow && openSwipeRoomId == flatItem.item.entry.room.id,
                    clockTickProvider = clockTickProvider,
                    onOpenSwipeChange = handleOpenSwipe,
                    onJumpRoom = handleJump,
                    onToggleLoopRoom = handleToggleLoop,
                    onEditRoom = handleEdit,
                    onRequestDelete = handleRequestDelete,
                )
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
private fun MonitorFlatRowSlot(
    flatItem: MonitorFlatItem,
    isSwipeOpen: Boolean,
    clockTickProvider: () -> UiClockTick,
    onOpenSwipeChange: (Long, Boolean) -> Unit,
    onJumpRoom: (Room) -> Unit,
    onToggleLoopRoom: (Room) -> Unit,
    onEditRoom: (Room) -> Unit,
    onRequestDelete: (Room) -> Unit,
) {
    when (flatItem) {
        is MonitorFlatItem.SectionHeader -> {
            AppSmallTitle(
                text = flatItem.title,
                modifier = Modifier.padding(
                    top = if (flatItem.isFirstSection) 0.dp else 12.dp,
                    bottom = 4.dp,
                ),
            )
        }
        is MonitorFlatItem.RoomRow -> {
            val rowShape = when {
                flatItem.isFirstInGroup && flatItem.isLastInGroup -> GroupSingleShape
                flatItem.isFirstInGroup -> GroupTopShape
                flatItem.isLastInGroup -> GroupBottomShape
                else -> RectangleShape
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(rowShape)
                    .background(MiuixTheme.colorScheme.surfaceContainer),
            ) {
                SwipeableGroupedRow(
                    item = flatItem.item,
                    isOpen = isSwipeOpen,
                    clockTickProvider = clockTickProvider,
                    onOpenChange = onOpenSwipeChange,
                    onJump = onJumpRoom,
                    onToggleLoop = onToggleLoopRoom,
                    onEdit = onEditRoom,
                    onDelete = onRequestDelete,
                )
                if (!flatItem.isLastInGroup) {
                    AppInsetDivider()
                }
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
private fun PatrolStatusBanner(
    patrolState: PatrolUiState,
    onNext: () -> Unit,
    onTogglePause: () -> Unit,
    onResetHibernation: () -> Unit,
) {
    val secLeft = ((patrolState.waitRemainingMs + 999L) / 1000L).toInt().coerceAtLeast(0)
    val (badgeText, tone) = when {
        patrolState.phase == PatrolPhase.PAUSED -> "已暂停" to BadgeTone.AMBER
        patrolState.phase == PatrolPhase.BADGE_DETECTED ||
            patrolState.phase == PatrolPhase.WAITING_TASK_DONE ||
            patrolState.phase == PatrolPhase.ADVANCING_DELAY -> "巡检中" to BadgeTone.GREEN
        patrolState.activeRoomId != null -> "${secLeft}s" to BadgeTone.GREEN
        patrolState.pendingCount > 0 -> "排${patrolState.pendingCount}" to BadgeTone.AMBER
        else -> "已休眠" to BadgeTone.NEUTRAL
    }
    val headline = when {
        !patrolState.activeRoomName.isNullOrBlank() ->
            "${patrolState.activeRoomName} · ${patrolState.statusText}"
        else -> patrolState.statusText
    }
    val showResetOnly = patrolState.activeRoomId == null &&
        patrolState.pendingCount == 0 &&
        patrolState.hibernatedCount > 0 &&
        patrolState.phase != PatrolPhase.PAUSED

    CompactSessionBanner(
        title = headline,
        badgeText = badgeText,
        tone = tone,
        primaryLabel = when {
            showResetOnly -> "重新巡检"
            patrolState.phase == PatrolPhase.PAUSED -> "继续"
            else -> "暂停"
        },
        onPrimary = if (showResetOnly) onResetHibernation else onTogglePause,
        secondaryLabel = if (patrolState.activeRoomId != null) "下一间" else null,
        onSecondary = if (patrolState.activeRoomId != null) onNext else null,
    )
}

@Composable
private fun SwipeableGroupedRow(
    item: QueueDisplayItem,
    isOpen: Boolean,
    clockTickProvider: () -> UiClockTick,
    onOpenChange: (Long, Boolean) -> Unit,
    onJump: (Room) -> Unit,
    onToggleLoop: (Room) -> Unit,
    onEdit: (Room) -> Unit,
    onDelete: (Room) -> Unit,
) {
    val density = LocalDensity.current
    val powerSaving = LocalPowerSavingMode.current
    val scope = rememberCoroutineScope()
    val room = item.entry.room
    val actionWidthDp = 162.dp
    val actionWidthPx = remember(density) { with(density) { actionWidthDp.toPx() } }

    // Plain Float state instead of Animatable: zero coroutine/Animatable allocation when scrolling!
    var offsetX by remember(room.id) { mutableFloatStateOf(if (isOpen) -actionWidthPx else 0f) }
    var animJob by remember(room.id) { mutableStateOf<Job?>(null) }
    var isDragging by remember(room.id) { mutableStateOf(false) }

    // Sync external close/open (e.g. when another row opens or user taps foreground to close)
    // WITHOUT fighting the user's active finger drag!
    LaunchedEffect(isOpen, powerSaving) {
        if (isDragging) return@LaunchedEffect
        val target = if (isOpen) -actionWidthPx else 0f
        if (abs(offsetX - target) > 0.5f) {
            animJob?.cancel()
            if (powerSaving) {
                offsetX = target
            } else {
                animate(
                    initialValue = offsetX,
                    targetValue = target,
                    animationSpec = tween(180),
                ) { value, _ -> offsetX = value }
            }
        }
    }

    // Derived state so reading offsetX during drag does NOT recompose SwipeableGroupedRow per frame
    val showSwipeActions by remember(room.id, isOpen) {
        derivedStateOf { isOpen || offsetX < -0.5f }
    }
    val palette = LocalStatusPalette.current
    val surfaceContainerColor = MiuixTheme.colorScheme.surfaceContainer

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(surfaceContainerColor),
    ) {
        if (showSwipeActions) {
            Row(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(actionWidthDp)
                    .padding(end = 12.dp)
                    .graphicsLayer {
                        val revealFraction = (-offsetX / actionWidthPx).coerceIn(0f, 1f)
                        alpha = revealFraction
                        if (!powerSaving) {
                            val s = 0.80f + 0.20f * revealFraction
                            scaleX = s
                            scaleY = s
                        }
                    },
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LiquidGlassSphereButton(
                    icon = AppIcons.Loop,
                    contentDescription = if (room.loopPatrolEnabled) "移出循环巡检" else "加入循环巡检",
                    tintColor = when {
                        room.loopPatrolEnabled -> LiquidGlassSphereShader.CobaltBlue
                        palette.isDark -> LiquidGlassSphereShader.LoopInactiveDark
                        else -> LiquidGlassSphereShader.LoopInactiveLight
                    },
                    onClick = { onToggleLoop(room) },
                    size = 42.dp,
                    iconSize = 18.dp,
                    surfaceColor = surfaceContainerColor,
                )
                LiquidGlassSphereButton(
                    icon = AppIcons.Edit,
                    contentDescription = "编辑",
                    tintColor = if (palette.isDark) {
                        LiquidGlassSphereShader.EditSlateDark
                    } else {
                        LiquidGlassSphereShader.EditSlateLight
                    },
                    onClick = { onEdit(room) },
                    size = 42.dp,
                    iconSize = 18.dp,
                    surfaceColor = surfaceContainerColor,
                )
                LiquidGlassSphereButton(
                    icon = AppIcons.Delete,
                    contentDescription = "删除",
                    tintColor = LiquidGlassSphereShader.DeleteCrimson,
                    onClick = { onDelete(room) },
                    size = 42.dp,
                    iconSize = 18.dp,
                    surfaceColor = surfaceContainerColor,
                )
            }
        }

        // Opaque sliding foreground row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.roundToInt(), 0) }
                .background(surfaceContainerColor)
                .pointerInput(room.id, actionWidthPx, powerSaving) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var initialDelta = 0f
                        val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                            val rowAlreadyOpen = offsetX < -1f
                            if (over < 0f || rowAlreadyOpen) {
                                initialDelta = over
                                change.consume()
                            }
                        }
                        if (drag != null) {
                            val rowAlreadyOpen = offsetX < -1f
                            if (initialDelta < 0f || rowAlreadyOpen) {
                                animJob?.cancel()
                                isDragging = true
                                try {
                                    offsetX = (offsetX + initialDelta).coerceIn(-actionWidthPx, 0f)
                                    horizontalDrag(drag.id) { change ->
                                        val dx = change.positionChange().x
                                        change.consume()
                                        offsetX = (offsetX + dx).coerceIn(-actionWidthPx, 0f)
                                    }
                                } finally {
                                    isDragging = false
                                }
                                val shouldOpen = offsetX < -actionWidthPx * 0.4f
                                onOpenChange(room.id, shouldOpen)
                                val settleTarget = if (shouldOpen) -actionWidthPx else 0f
                                animJob?.cancel()
                                if (powerSaving) {
                                    offsetX = settleTarget
                                } else {
                                    animJob = scope.launch {
                                        animate(
                                            initialValue = offsetX,
                                            targetValue = settleTarget,
                                            animationSpec = tween(180),
                                        ) { value, _ -> offsetX = value }
                                    }
                                }
                            }
                        }
                    }
                }
                .then(if (isOpen) Modifier.clickable { onOpenChange(room.id, false) } else Modifier)
                .padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RoomRowMainContent(
                item = item,
                clockTickProvider = clockTickProvider,
                modifier = Modifier.weight(1f),
            )

            val isExpired = item.rowState == QueueRowState.LINK_EXPIRED
            LiquidGlassSphereButton(
                icon = if (isExpired) AppIcons.Refresh else AppIcons.ArrowRight,
                contentDescription = if (isExpired) "更新直播间" else "跳转直播间",
                tintColor = if (isExpired) {
                    LiquidGlassSphereShader.RefreshAmber
                } else {
                    LiquidGlassSphereShader.CobaltBlue
                },
                onClick = { onJump(room) },
                size = 40.dp,
                iconSize = 18.dp,
                surfaceColor = surfaceContainerColor,
            )
        }
    }
}

/**
 * Isolated leaf composable: ONLY active countdown rows read [clockTickProvider]!
 * All ended / expired / idle history rows NEVER subscribe to 1-second clock ticks at all.
 */
@Composable
private fun RoomRowMainContent(
    item: QueueDisplayItem,
    clockTickProvider: () -> UiClockTick,
    modifier: Modifier = Modifier,
) {
    val palette = LocalStatusPalette.current
    val room = item.entry.room
    val isActive = QueueDisplayHelper.isActiveCountdown(item.rowState)

    val liveRemainingMs: Long
    val liveProgress: Float
    if (isActive) {
        val tick = clockTickProvider()
        val ev = item.entry.event
        liveRemainingMs = ev?.remainingMillisAt(tick.elapsedMs, tick.wallMs)?.coerceAtLeast(0L) ?: 0L
        val total = ((ev?.remainingSeconds ?: 1).coerceAtLeast(1) * 1000L).toFloat()
        liveProgress = (liveRemainingMs / total).coerceIn(0f, 1f)
    } else {
        liveRemainingMs = 0L
        liveProgress = 0f
    }

    val barColor = when (item.rowState) {
        QueueRowState.ACTIVE_SCHEDULED -> when {
            liveRemainingMs <= 15_000L -> palette.red
            liveRemainingMs <= 60_000L -> palette.amber
            else -> palette.green
        }
        QueueRowState.PAUSED -> palette.amber
        QueueRowState.LINK_EXPIRED -> palette.amber.copy(alpha = 0.45f)
        QueueRowState.ENDED, QueueRowState.DISABLED, QueueRowState.IDLE ->
            MiuixTheme.colorScheme.outline.copy(alpha = 0.4f)
    }

    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = room.name,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (room.loopPatrolEnabled) {
                    LoopMiniBadge()
                }
            }
            when (item.rowState) {
                QueueRowState.ACTIVE_SCHEDULED,
                QueueRowState.PAUSED,
                -> CountdownText(
                    millis = liveRemainingMs,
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
        val prizeName = room.lastPrizeName
        if (!prizeName.isNullOrBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(
                text = prizeName,
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
        } else {
            Spacer(Modifier.height(8.dp))
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(ProgressTrackShape)
                .background(palette.neutralContainer),
        ) {
            if (liveProgress > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(liveProgress)
                        .fillMaxHeight()
                        .clip(ProgressTrackShape)
                        .background(barColor),
                )
            }
        }
    }
}

@Composable
internal fun LoopMiniBadge() {
    val palette = LocalStatusPalette.current
    val primary = MiuixTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(primary.copy(alpha = if (palette.isDark) 0.22f else 0.12f))
            .padding(horizontal = 5.dp, vertical = 1.5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "循环",
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = primary,
            maxLines = 1,
        )
    }
}
