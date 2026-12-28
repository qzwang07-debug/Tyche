package com.example.giftbag.ui.screens

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.giftbag.R
import com.example.giftbag.ui.components.AppCard
import com.example.giftbag.ui.components.AppCompactButton
import com.example.giftbag.ui.components.AppGroupedCard
import com.example.giftbag.ui.components.AppIconButton
import com.example.giftbag.ui.components.AppIcons
import com.example.giftbag.ui.components.AppInsetDivider
import com.example.giftbag.ui.components.AppPrimaryButton
import com.example.giftbag.ui.components.AppSecondaryButton
import com.example.giftbag.ui.components.BadgeTone
import com.example.giftbag.ui.components.LiquidGlassSphereButton
import com.example.giftbag.ui.components.LiquidGlassSphereShader
import com.example.giftbag.ui.components.LocalStatusPalette
import com.example.giftbag.ui.components.StatusBadge
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val GUIDE_PAGE_COUNT = 5

private data class GuideBullet(
    val lead: String,
    val detail: String,
)

@Composable
fun HelpGuideOverlay(
    isFirstLaunch: Boolean,
    permissions: PermissionStatusSnapshot,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenExactAlarm: () -> Unit,
    onOpenAutostart: () -> Unit,
    onOpenBackgroundPopup: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalStatusPalette.current
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { GUIDE_PAGE_COUNT })
    val coroutineScope = rememberCoroutineScope()
    val currentPage = pagerState.currentPage
    val isLastPage = currentPage == GUIDE_PAGE_COUNT - 1

    val stepTitles = listOf(
        "开启核心权限",
        "悬浮球与手势",
        "一键识图入队",
        "队列与下播标黄",
        "提醒与防抢跳",
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.surface)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Top header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        MiuixTheme.colorScheme.primary.copy(alpha = if (palette.isDark) 0.18f else 0.10f),
                    )
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    text = "${if (isFirstLaunch) "新手引导" else "使用帮助"} · ${currentPage + 1}/$GUIDE_PAGE_COUNT",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    color = MiuixTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = stepTitles[currentPage],
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            if (isFirstLaunch && !isLastPage) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "跳过",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            } else {
                AppIconButton(
                    icon = AppIcons.Close,
                    contentDescription = "关闭帮助",
                    onClick = onDismiss,
                )
            }
        }

        // Swipeable interactive steps
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            beyondViewportPageCount = 1,
        ) { page ->
            when (page) {
                0 -> GuidePermissionsStep(
                    permissions = permissions,
                    onOpenOverlaySettings = onOpenOverlaySettings,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                    onOpenNotifications = onOpenNotifications,
                    onOpenExactAlarm = onOpenExactAlarm,
                )

                1 -> GuideVisualStep(
                    imageRes = R.drawable.guide_orb_radial,
                    imageRatio = 780f / 676f,
                    imageMaxHeightDp = 308,
                    headline = "悬浮球：展开功能球 & 快捷手势",
                    chips = listOf("息屏挂机", "采集 / 倒计时", "区域 / 关闭"),
                    bullets = listOf(
                        GuideBullet(
                            lead = "点击展开 5 颗等大功能球：",
                            detail = "支持「息屏挂机（OLED 防烧屏、黑屏自动跳转、全部开奖后 6 秒锁屏）」「采集」「最快倒计时（长按队列）」「修改区域」与「关闭悬浮窗」。",
                        ),
                        GuideBullet(
                            lead = "贴边隐藏与滑动手势：",
                            detail = "空闲自动贴边收起（1–10 秒可选）；隐藏时直接下滑采集、上滑跳转最快直播间，可在「设置 → 悬浮球手势」自定义。",
                        ),
                    ),
                )

                2 -> GuideOcrStep()

                3 -> GuideQueueStep()

                else -> GuideJumpRelayStep(
                    onOpenAutostart = onOpenAutostart,
                    onOpenBackgroundPopup = onOpenBackgroundPopup,
                )
            }
        }

        // Bottom indicator + navigation controls
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(GUIDE_PAGE_COUNT) { idx ->
                    val active = idx == currentPage
                    val dotWidth by animateDpAsState(
                        targetValue = if (active) 22.dp else 7.dp,
                        animationSpec = spring(dampingRatio = 0.78f, stiffness = 460f),
                        label = "guide_dot_$idx",
                    )
                    Box(
                        modifier = Modifier
                            .height(7.dp)
                            .width(dotWidth)
                            .clip(CircleShape)
                            .background(
                                if (active) {
                                    MiuixTheme.colorScheme.primary
                                } else {
                                    MiuixTheme.colorScheme.onSurface.copy(alpha = if (palette.isDark) 0.22f else 0.16f)
                                },
                            )
                            .clickable {
                                coroutineScope.launch {
                                    pagerState.animateScrollToPage(
                                        page = idx,
                                        animationSpec = spring(dampingRatio = 0.86f, stiffness = 420f),
                                    )
                                }
                            },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (currentPage > 0) {
                    AppSecondaryButton(
                        text = "上一步",
                        onClick = {
                            coroutineScope.launch {
                                pagerState.animateScrollToPage(
                                    page = currentPage - 1,
                                    animationSpec = spring(dampingRatio = 0.86f, stiffness = 420f),
                                )
                            }
                        },
                        modifier = Modifier.weight(0.38f),
                    )
                }
                AppPrimaryButton(
                    text = when {
                        !isLastPage -> "下一步"
                        isFirstLaunch -> "开始使用"
                        else -> "我知道了"
                    },
                    onClick = {
                        if (!isLastPage) {
                            coroutineScope.launch {
                                pagerState.animateScrollToPage(
                                    page = currentPage + 1,
                                    animationSpec = spring(dampingRatio = 0.86f, stiffness = 420f),
                                )
                            }
                        } else {
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(if (currentPage > 0) 0.62f else 1f),
                )
            }
        }
    }
}

@Composable
private fun GuidePermissionsStep(
    permissions: PermissionStatusSnapshot,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenExactAlarm: () -> Unit,
) {
    val palette = LocalStatusPalette.current
    val readyCount = listOf(
        permissions.overlayGranted,
        permissions.accessibilityEnabled,
        permissions.notificationsGranted,
        permissions.exactAlarmGranted,
    ).count { it }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "欢迎使用 Tyche",
            fontSize = 23.sp,
            fontWeight = FontWeight.Bold,
            color = MiuixTheme.colorScheme.onSurface,
        )
        Text(
            text = "本地 OCR 识别抖音超级福袋倒计时，到点提醒并快速切回直播间。先按需开启下方 4 项核心权限（已就绪 $readyCount/4）：",
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )

        AppGroupedCard(modifier = Modifier.fillMaxWidth()) {
            GuidePermissionRow(
                title = "悬浮窗权限",
                desc = "在抖音上方显示悬浮球、悬浮队列与顶部提醒横幅",
                granted = permissions.overlayGranted,
                onAction = onOpenOverlaySettings,
            )
            AppInsetDivider()
            GuidePermissionRow(
                title = "无障碍服务",
                desc = "免录屏弹窗快速识图、自动取链与检测直播已结束",
                granted = permissions.accessibilityEnabled,
                onAction = onOpenAccessibilitySettings,
            )
            AppInsetDivider()
            GuidePermissionRow(
                title = "通知权限",
                desc = "开奖前高优先级横幅、声音与振动提醒",
                granted = permissions.notificationsGranted,
                onAction = onOpenNotifications,
            )
            AppInsetDivider()
            GuidePermissionRow(
                title = "精确闹钟",
                desc = "到点准时唤醒，减少系统后台批处理延迟",
                granted = permissions.exactAlarmGranted,
                onAction = onOpenExactAlarm,
            )
        }

        // Practical tip + compliance boundary card
        AppCard(
            modifier = Modifier.fillMaxWidth(),
            insideMargin = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            borderColor = if (palette.isDark) Color(0x1FFFFFFF) else Color(0x120F172A),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                GuideBulletRow(
                    bullet = GuideBullet(
                        lead = "无障碍被系统灰显拦截：",
                        detail = "Android 13+ 请打开系统「应用信息 → 右上角更多 → 允许受限制的设置」，再返回开启无障碍。",
                    ),
                    accent = palette.amber,
                )
                GuideBulletRow(
                    bullet = GuideBullet(
                        lead = "安全边界承诺：",
                        detail = "本工具仅做本地倒计时记录与直播间快捷入口，绝不自动点击任何抽奖、评论或关注按钮。",
                    ),
                    accent = palette.green,
                )
            }
        }
    }
}

@Composable
private fun GuidePermissionRow(
    title: String,
    desc: String,
    granted: Boolean,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onAction)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = desc,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        if (granted) {
            StatusBadge(text = "已开启", tone = BadgeTone.GREEN)
        } else {
            AppCompactButton(text = "去开启", onClick = onAction, primary = true)
        }
    }
}

@Composable
private fun GuideVisualStep(
    @DrawableRes imageRes: Int,
    imageRatio: Float,
    imageMaxHeightDp: Int,
    headline: String,
    chips: List<String>,
    bullets: List<GuideBullet>,
) {
    val palette = LocalStatusPalette.current
    val frameBorder = if (palette.isDark) Color(0x24FFFFFF) else Color(0x140F172A)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(id = imageRes),
                contentDescription = headline,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .heightIn(max = imageMaxHeightDp.dp)
                    .aspectRatio(imageRatio)
                    .clip(RoundedCornerShape(22.dp))
                    .border(1.dp, frameBorder, RoundedCornerShape(22.dp)),
            )
        }

        if (chips.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                chips.forEach { label ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                MiuixTheme.colorScheme.surfaceContainer,
                            )
                            .border(0.75.dp, frameBorder, RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = MiuixTheme.colorScheme.onSurface,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        Text(
            text = headline,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = MiuixTheme.colorScheme.onSurface,
        )

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            bullets.forEach { bullet ->
                GuideBulletRow(bullet = bullet, accent = MiuixTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun GuideOcrStep() {
    val palette = LocalStatusPalette.current
    val frameBorder = if (palette.isDark) Color(0x24FFFFFF) else Color(0x140F172A)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Real Douyin 超级福袋 popup with pixel-aligned green OCR highlight box
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(780f / 503f)
                .clip(RoundedCornerShape(22.dp))
                .border(1.dp, frameBorder, RoundedCornerShape(22.dp)),
        ) {
            Image(
                painter = painterResource(id = R.drawable.guide_ocr_capture),
                contentDescription = "超级福袋 OCR 识图区域示意",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
            )
            // Pixel-accurate highlight over "8人 成功参与 / 04 : 37 后开奖"
            Canvas(modifier = Modifier.fillMaxSize()) {
                val left = size.width * 0.51f
                val top = size.height * 0.422f
                val boxW = size.width * 0.438f
                val boxH = size.height * 0.102f
                drawRoundRect(
                    color = Color(0x334ADE80),
                    topLeft = Offset(left, top),
                    size = Size(boxW, boxH),
                    cornerRadius = CornerRadius(10.dp.toPx(), 10.dp.toPx()),
                )
                drawRoundRect(
                    color = Color(0xFF4ADE80),
                    topLeft = Offset(left, top),
                    size = Size(boxW, boxH),
                    cornerRadius = CornerRadius(10.dp.toPx(), 10.dp.toPx()),
                    style = Stroke(
                        width = 2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f),
                    ),
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xCC14291E))
                    .border(0.75.dp, Color(0x884ADE80), RoundedCornerShape(10.dp))
                    .padding(horizontal = 9.dp, vertical = 4.dp),
            ) {
                Text(
                    text = "绿框对准倒计时 · 识别成功变 ✓",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF86EFAC),
                )
            }
        }

        Text(
            text = "点开「超级福袋」弹窗再采集",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = MiuixTheme.colorScheme.onSurface,
        )

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            GuideBulletRow(
                bullet = GuideBullet(
                    lead = "弹窗内倒计时最准确：",
                    detail = "进入直播间后先点开「超级福袋」详情卡，再点击悬浮球「采集」（或下滑手势），悬浮球显示「识」并多帧递减校验。",
                ),
                accent = MiuixTheme.colorScheme.primary,
            )
            GuideBulletRow(
                bullet = GuideBullet(
                    lead = "自动取链与同名去重：",
                    detail = "在设置中开启「自动获取分享链接」后，新直播间会自动复制分享链接并按直播间原地去重，同一场次连采不会重复。",
                ),
                accent = MiuixTheme.colorScheme.primary,
            )
            GuideBulletRow(
                bullet = GuideBullet(
                    lead = "机型分辨率差异微调：",
                    detail = "若遇到识别不到，点击悬浮球「区域」或在设置进入「OCR 识别区域」，直接拖动绿框盖住倒计时并保存即可。",
                ),
                accent = palette.green,
            )
        }
    }
}

@Composable
private fun GuideQueueStep() {
    val palette = LocalStatusPalette.current
    val frameBorder = if (palette.isDark) Color(0x24FFFFFF) else Color(0x140F172A)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(id = R.drawable.guide_monitor_queue),
                contentDescription = "监控队列页面示意",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .heightIn(max = 286.dp)
                    .aspectRatio(780f / 820f)
                    .clip(RoundedCornerShape(22.dp))
                    .border(1.dp, frameBorder, RoundedCornerShape(22.dp)),
            )
        }

        // Live legend comparing the two liquid-glass spheres (Jump vs Expired Refresh)
        AppCard(
            modifier = Modifier.fillMaxWidth(),
            insideMargin = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            borderColor = frameBorder,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LiquidGlassSphereButton(
                        icon = AppIcons.ArrowRight,
                        contentDescription = "正常跳转",
                        tintColor = LiquidGlassSphereShader.CobaltBlue,
                        onClick = {},
                        size = 32.dp,
                        iconSize = 15.dp,
                    )
                    Column {
                        Text("蓝色箭头球", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "一键切回直播间",
                            fontSize = 11.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LiquidGlassSphereButton(
                        icon = AppIcons.Refresh,
                        contentDescription = "已失效刷新",
                        tintColor = LiquidGlassSphereShader.RefreshAmber,
                        onClick = {},
                        size = 32.dp,
                        iconSize = 15.dp,
                    )
                    Column {
                        Text("琥珀刷新球", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.amber)
                        Text(
                            "下播标黄 / 主页",
                            fontSize = 11.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }

        Text(
            text = "队列管理、搜索与下播失效刷新",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = MiuixTheme.colorScheme.onSurface,
        )

        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            GuideBulletRow(
                bullet = GuideBullet(
                    lead = "左滑编辑 / 删除，底栏快速搜索：",
                    detail = "列表按开奖先后自动排序；左滑条目可修改或删除，点击右下角放大镜可按名称模糊搜索或按状态筛选。",
                ),
                accent = MiuixTheme.colorScheme.primary,
            )
            GuideBulletRow(
                bullet = GuideBullet(
                    lead = "下播自动标黄 & 主页直达：",
                    detail = "进房检测到直播已结束会自动标黄；在设置开启「失效直达主播主页」与「每日定时失效」后，次日点黄球可直接打开主播主页看新开播。",
                ),
                accent = palette.amber,
            )
        }
    }
}

@Composable
private fun GuideJumpRelayStep(
    onOpenAutostart: () -> Unit,
    onOpenBackgroundPopup: () -> Unit,
) {
    val palette = LocalStatusPalette.current
    val frameBorder = if (palette.isDark) Color(0x24FFFFFF) else Color(0x140F172A)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(id = R.drawable.guide_jump_relay),
                contentDescription = "顶部柔光提醒横幅与防抢跳示意",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .heightIn(max = 296.dp)
                    .aspectRatio(780f / 891f)
                    .clip(RoundedCornerShape(22.dp))
                    .border(1.dp, frameBorder, RoundedCornerShape(22.dp)),
            )
        }

        Text(
            text = "准时提醒、自动跳转与防抢跳排班",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = MiuixTheme.colorScheme.onSurface,
        )

        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            GuideBulletRow(
                bullet = GuideBullet(
                    lead = "自由设置提前量与强跳：",
                    detail = "在设置按 5–60 秒调节提前时间，可只弹通知或开启「到点强制跳转」自动切回抖音。",
                ),
                accent = MiuixTheme.colorScheme.primary,
            )
            GuideBulletRow(
                bullet = GuideBullet(
                    lead = "防抢跳智能排班（策略 B）：",
                    detail = "自动切入直播间 A 后保护至开奖后 +6 秒；间隔过近的 B 仅弹顶部柔光横幅绝不抢跳，时间充足则等 A 结算后自动接力。",
                ),
                accent = MiuixTheme.colorScheme.primary,
            )
            GuideBulletRow(
                bullet = GuideBullet(
                    lead = "后台拉起抖音必开项：",
                    detail = "使用「到点强制跳转」建议在系统权限中放行自启动与后台弹出 / 链式启动。",
                ),
                accent = palette.amber,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AppSecondaryButton(
                text = "自启动设置",
                onClick = onOpenAutostart,
                modifier = Modifier.weight(1f),
            )
            AppSecondaryButton(
                text = "后台弹出设置",
                onClick = onOpenBackgroundPopup,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun GuideBulletRow(
    bullet: GuideBullet,
    accent: Color,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 7.dp)
                .size(6.dp)
                .clip(CircleShape)
                .background(accent),
        )
        Text(
            text = buildAnnotatedString {
                withStyle(
                    SpanStyle(
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface,
                    ),
                ) {
                    append(bullet.lead)
                }
                withStyle(
                    SpanStyle(
                        fontWeight = FontWeight.Normal,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    ),
                ) {
                    append(bullet.detail)
                }
            },
            fontSize = 13.5.sp,
            lineHeight = 19.5.sp,
            modifier = Modifier.weight(1f),
        )
    }
}
