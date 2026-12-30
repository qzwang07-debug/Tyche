package com.example.giftbag.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.giftbag.data.AppSettings
import com.example.giftbag.data.Room
import com.example.giftbag.data.RoomSearchMatcher
import com.example.giftbag.data.RoomWithEvent
import com.example.giftbag.ui.components.AppCard
import com.example.giftbag.ui.components.AppIcons
import com.example.giftbag.ui.components.AppInsetDivider
import com.example.giftbag.ui.components.CountdownText
import com.example.giftbag.ui.components.LiquidGlassSphereButton
import com.example.giftbag.ui.components.LiquidGlassSphereShader
import com.example.giftbag.ui.components.LocalPowerSavingMode
import com.example.giftbag.ui.components.LocalStatusPalette
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class SearchQuickFilter { NONE, ACTIVE, ENDED }

private val SearchTopShape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
private val SearchBottomShape = RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp)
private val SearchSingleShape = RoundedCornerShape(18.dp)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RoomSearchScreen(
    rooms: List<RoomWithEvent>,
    settings: AppSettings,
    clockTickProvider: () -> UiClockTick,
    onJumpRoom: (Room) -> Unit,
    onEditRoom: (Room) -> Unit,
    onClose: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var quickFilter by remember { mutableStateOf(SearchQuickFilter.NONE) }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val palette = LocalStatusPalette.current
    val powerSaving = LocalPowerSavingMode.current

    val tick = clockTickProvider()
    val nowElapsed = tick.elapsedMs
    val nowWall = tick.wallMs

    LaunchedEffect(Unit) {
        if (!powerSaving) {
            delay(235L)
        }
        runCatching { focusRequester.requestFocus() }
        keyboard?.show()
    }

    val sortedItems = remember(rooms, settings.defaultLeadSeconds, settings.allPaused, nowElapsed / 1000L) {
        QueueDisplayHelper.buildSortedItems(
            rooms = rooms,
            defaultLeadSeconds = settings.defaultLeadSeconds,
            allPaused = settings.allPaused,
            nowElapsed = nowElapsed,
            nowWall = nowWall,
        )
    }

    val displayedItems = remember(sortedItems, query, quickFilter) {
        if (query.isNotBlank()) {
            RoomSearchMatcher.filterAndRank(sortedItems, query)
        } else {
            when (quickFilter) {
                SearchQuickFilter.ACTIVE -> sortedItems.filter {
                    it.rowState == QueueRowState.ACTIVE_SCHEDULED || it.rowState == QueueRowState.PAUSED
                }
                SearchQuickFilter.ENDED -> sortedItems.filter {
                    it.rowState == QueueRowState.ENDED || it.rowState == QueueRowState.LINK_EXPIRED
                }
                SearchQuickFilter.NONE -> sortedItems
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.surface)
            .statusBarsPadding()
            .imePadding(),
    ) {
        // MIUI Gallery-style top pill search bar + detached circular × close button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(CircleShape)
                    .background(MiuixTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = AppIcons.Search,
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.size(20.dp),
                )
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (query.isEmpty()) {
                        Text(
                            text = "搜索直播间...",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            fontSize = 15.sp,
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester),
                        singleLine = true,
                        textStyle = TextStyle(
                            color = MiuixTheme.colorScheme.onSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                    )
                }
                if (query.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(if (palette.isDark) Color(0xFF474C59) else Color(0xFFD5DAE3))
                            .clickable { query = "" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = AppIcons.Close,
                            contentDescription = "清除",
                            tint = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(MiuixTheme.colorScheme.surfaceContainerHigh)
                    .clickable {
                        keyboard?.hide()
                        onClose()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = AppIcons.Close,
                    contentDescription = "关闭搜索",
                    tint = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            if (query.isBlank()) {
                item(key = "quick_chips", contentType = "chips") {
                    Column(
                        modifier = Modifier.padding(bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "您可以搜",
                            fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SearchChip(
                                text = "倒计时中",
                                selected = quickFilter == SearchQuickFilter.ACTIVE,
                                onClick = {
                                    quickFilter = if (quickFilter == SearchQuickFilter.ACTIVE) {
                                        SearchQuickFilter.NONE
                                    } else {
                                        SearchQuickFilter.ACTIVE
                                    }
                                },
                            )
                            SearchChip(
                                text = "已结束",
                                selected = quickFilter == SearchQuickFilter.ENDED,
                                onClick = {
                                    quickFilter = if (quickFilter == SearchQuickFilter.ENDED) {
                                        SearchQuickFilter.NONE
                                    } else {
                                        SearchQuickFilter.ENDED
                                    }
                                },
                            )
                        }
                    }
                }
            } else {
                item(key = "result_count", contentType = "count") {
                    Text(
                        text = "找到 ${displayedItems.size} 个直播间",
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(start = 4.dp, bottom = 12.dp),
                    )
                }
            }

            if (displayedItems.isEmpty()) {
                item(key = "empty_search", contentType = "empty") {
                    AppCard(
                        modifier = Modifier.fillMaxWidth(),
                        insideMargin = PaddingValues(horizontal = 20.dp, vertical = 28.dp),
                    ) {
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (query.isNotBlank()) "未找到匹配「$query」的直播间" else "暂无符合条件的直播间",
                                fontSize = 14.5.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            } else {
                val lastIdx = displayedItems.lastIndex
                itemsIndexed(
                    items = displayedItems,
                    key = { _, item -> item.entry.room.id },
                    contentType = { _, _ -> "search_row" },
                ) { index, item ->
                    val rowShape = when {
                        index == 0 && index == lastIdx -> SearchSingleShape
                        index == 0 -> SearchTopShape
                        index == lastIdx -> SearchBottomShape
                        else -> RectangleShape
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(rowShape)
                            .background(MiuixTheme.colorScheme.surfaceContainer),
                    ) {
                        SearchResultRow(
                            item = item,
                            onJump = {
                                keyboard?.hide()
                                onJumpRoom(item.entry.room)
                            },
                            onEdit = {
                                keyboard?.hide()
                                onEditRoom(item.entry.room)
                            },
                        )
                        if (index < lastIdx) {
                            AppInsetDivider()
                        }
                    }
                }
            }

            item(key = "bottom_pad", contentType = "spacer") {
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun SearchChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val bg = if (selected) {
        MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)
    } else {
        MiuixTheme.colorScheme.surfaceContainer
    }
    val fg = if (selected) {
        MiuixTheme.colorScheme.primary
    } else {
        MiuixTheme.colorScheme.onSurface
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = 13.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SearchResultRow(
    item: QueueDisplayItem,
    onJump: () -> Unit,
    onEdit: () -> Unit,
) {
    val palette = LocalStatusPalette.current
    val room = item.entry.room
    val barColor = when (item.rowState) {
        QueueRowState.ACTIVE_SCHEDULED -> when {
            item.remainingMillis <= 15_000L -> palette.red
            item.remainingMillis <= 60_000L -> palette.amber
            else -> palette.green
        }
        QueueRowState.PAUSED -> palette.amber
        else -> MiuixTheme.colorScheme.outline.copy(alpha = 0.4f)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onEdit)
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
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = room.name,
                        fontSize = 15.sp,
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
                        millis = item.remainingMillis,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = barColor,
                    )
                    QueueRowState.ENDED -> Text("已结束", fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    QueueRowState.LINK_EXPIRED -> Text("已失效", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = palette.amber)
                    QueueRowState.DISABLED -> Text("已停用", fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    QueueRowState.IDLE -> Text("未计时", fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            }
            val prizeName = room.lastPrizeName
            if (!prizeName.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = prizeName,
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(5.dp))
            } else {
                Spacer(Modifier.height(7.dp))
            }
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
        Spacer(Modifier.width(2.dp))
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
