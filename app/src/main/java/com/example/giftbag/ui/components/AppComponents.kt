package com.example.giftbag.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.example.giftbag.data.AppThemeMode
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardColors
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

@Immutable
data class StatusPalette(
    val green: Color,
    val greenContainer: Color,
    val amber: Color,
    val amberContainer: Color,
    val red: Color,
    val redContainer: Color,
    val neutralContainer: Color,
    val isDark: Boolean,
)

private val LightStatusPalette = StatusPalette(
    green = Color(0xFF15803D),
    greenContainer = Color(0xFFDCFCE7),
    amber = Color(0xFFB45309),
    amberContainer = Color(0xFFFEF3C7),
    red = Color(0xFFB91C1C),
    redContainer = Color(0xFFFEE2E2),
    neutralContainer = Color(0xFFE5E7EB),
    isDark = false,
)

private val DarkStatusPalette = StatusPalette(
    green = Color(0xFF4ADE80),
    greenContainer = Color(0xFF143524),
    amber = Color(0xFFFBBF24),
    amberContainer = Color(0xFF3B2808),
    red = Color(0xFFF87171),
    redContainer = Color(0xFF3D1719),
    neutralContainer = Color(0xFF2B2F36),
    isDark = true,
)

val LocalStatusPalette = staticCompositionLocalOf { LightStatusPalette }
val LocalPowerSavingMode = staticCompositionLocalOf { false }

enum class BadgeTone { GREEN, AMBER, RED, NEUTRAL }

@Composable
fun AppTheme(
    themeMode: AppThemeMode,
    powerSavingMode: Boolean = false,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val isDark = when (themeMode) {
        AppThemeMode.SYSTEM -> systemDark
        AppThemeMode.LIGHT -> false
        AppThemeMode.DARK -> true
    }
    val mode = when (themeMode) {
        AppThemeMode.SYSTEM -> ColorSchemeMode.System
        AppThemeMode.LIGHT -> ColorSchemeMode.Light
        AppThemeMode.DARK -> ColorSchemeMode.Dark
    }
    val controller = remember(mode) { ThemeController(colorSchemeMode = mode) }
    val statusPalette = if (isDark) DarkStatusPalette else LightStatusPalette
    val sphereLayerCache = rememberSphereLayerCache()

    CompositionLocalProvider(
        LocalStatusPalette provides statusPalette,
        LocalPowerSavingMode provides powerSavingMode,
        LocalSphereLayerCache provides sphereLayerCache,
    ) {
        MiuixTheme(controller = controller) {
            content()
        }
    }
}

@Composable
fun AppSurface(
    modifier: Modifier = Modifier,
    color: Color = MiuixTheme.colorScheme.background,
    content: @Composable () -> Unit,
) {
    Surface(modifier = modifier, color = color, content = content)
}

@Composable
fun AppScaffold(
    modifier: Modifier = Modifier,
    topBar: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        modifier = modifier,
        topBar = topBar,
        bottomBar = bottomBar,
        containerColor = MiuixTheme.colorScheme.surface,
        content = content,
    )
}

@Composable
fun AppTopBar(
    title: String,
    subtitle: String = "",
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    expandable: Boolean = false,
) {
    if (expandable) {
        TopAppBar(
            title = title,
            subtitle = subtitle,
            navigationIcon = navigationIcon,
            actions = actions,
            expandable = true,
        )
    } else {
        SmallTopAppBar(
            title = title,
            subtitle = subtitle,
            navigationIcon = navigationIcon,
            actions = actions,
        )
    }
}

@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 18.dp,
    insideMargin: PaddingValues = PaddingValues(16.dp),
    colors: CardColors = CardDefaults.defaultColors(
        color = MiuixTheme.colorScheme.surfaceContainer,
        contentColor = MiuixTheme.colorScheme.onSurfaceContainer,
    ),
    borderColor: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val borderedModifier = if (borderColor != null) {
        modifier.border(1.dp, borderColor, RoundedCornerShape(cornerRadius))
    } else {
        modifier
    }
    if (onClick != null) {
        Card(
            modifier = borderedModifier,
            cornerRadius = cornerRadius,
            insideMargin = insideMargin,
            colors = colors,
            showIndication = true,
            onClick = onClick,
            content = content,
        )
    } else {
        Card(
            modifier = borderedModifier,
            cornerRadius = cornerRadius,
            insideMargin = insideMargin,
            colors = colors,
            content = content,
        )
    }
}

@Composable
fun AppGroupedCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 18.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    AppCard(
        modifier = modifier,
        cornerRadius = cornerRadius,
        insideMargin = PaddingValues(0.dp),
        content = content,
    )
}

@Composable
fun AppInsetDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(modifier = modifier.padding(horizontal = 16.dp))
}

@Composable
fun AppListRow(
    title: String,
    modifier: Modifier = Modifier,
    valueText: String? = null,
    valueColor: Color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    showChevron: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    BasicComponent(
        title = title,
        modifier = modifier,
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        onClick = onClick,
        endActions = if (trailing != null || valueText != null || showChevron) {
            {
                if (valueText != null) {
                    Text(
                        text = valueText,
                        color = valueColor,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
                if (trailing != null) {
                    if (valueText != null) Spacer(Modifier.width(8.dp))
                    trailing()
                }
                if (showChevron) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = AppIcons.ChevronRight,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        } else {
            null
        },
    )
}

@Composable
fun <T> AppDropdownRow(
    title: String,
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val palette = LocalStatusPalette.current
    val density = LocalDensity.current
    val popupOffset = remember(density) {
        IntOffset(
            x = 0,
            y = with(density) { 32.dp.toPx() }.roundToInt(),
        )
    }

    Box(modifier = modifier.fillMaxWidth()) {
        BasicComponent(
            title = title,
            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            onClick = { expanded = true },
            endActions = {
                Text(
                    text = labelOf(selected),
                    color = MiuixTheme.colorScheme.primary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = AppIcons.UnfoldMore,
                    contentDescription = "选择$title",
                    tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                    modifier = Modifier.size(16.dp),
                )
            },
        )

        if (expanded) {
            val powerSaving = LocalPowerSavingMode.current
            Popup(
                alignment = Alignment.TopEnd,
                offset = popupOffset,
                onDismissRequest = { expanded = false },
                properties = PopupProperties(focusable = true),
            ) {
                val reveal = remember { Animatable(if (powerSaving) 1f else 0f) }
                LaunchedEffect(powerSaving) {
                    if (powerSaving) {
                        reveal.snapTo(1f)
                    } else {
                        reveal.animateTo(1f, tween(160, easing = FastOutSlowInEasing))
                    }
                }
                val shape = RoundedCornerShape(18.dp)
                val menuBg = if (palette.isDark) Color(0xFF252A36) else Color(0xFFFCFDFF)
                val menuBorder = if (palette.isDark) Color(0x28FFFFFF) else Color(0x140F172A)
                val ambientShadow = remember(palette.isDark) {
                    Shadow(
                        radius = 16.dp,
                        color = Color(0xFF0F172A),
                        alpha = if (palette.isDark) 0.44f else 0.12f,
                        offset = DpOffset(0.dp, 6.dp),
                    )
                }
                val contactShadow = remember(palette.isDark) {
                    Shadow(
                        radius = 4.dp,
                        color = Color(0xFF0F172A),
                        alpha = if (palette.isDark) 0.28f else 0.05f,
                        offset = DpOffset(0.dp, 2.dp),
                    )
                }

                // Transparent shadow-bleed container inside Popup so dropShadow is never clipped by window edges
                Box(
                    modifier = Modifier.padding(
                        start = 22.dp,
                        end = 16.dp,
                        top = 14.dp,
                        bottom = 26.dp,
                    ),
                ) {
                    val cardModifier = Modifier
                        .width(148.dp)
                        .then(
                            if (powerSaving) {
                                Modifier
                            } else {
                                Modifier
                                    .graphicsLayer {
                                        alpha = reveal.value
                                        val s = 0.90f + 0.10f * reveal.value
                                        scaleX = s
                                        scaleY = s
                                        transformOrigin = TransformOrigin(0.92f, 0.05f)
                                    }
                                    .dropShadow(shape = shape, shadow = ambientShadow)
                                    .dropShadow(shape = shape, shadow = contactShadow)
                            },
                        )
                        .clip(shape)
                        .background(menuBg)
                        .border(0.75.dp, menuBorder, shape)
                        .padding(vertical = 6.dp)
                    Column(
                        modifier = cardModifier,
                    ) {
                        options.forEach { option ->
                            val isSelected = option == selected
                            val rowBg = if (isSelected) {
                                MiuixTheme.colorScheme.primary.copy(alpha = if (palette.isDark) 0.18f else 0.10f)
                            } else {
                                Color.Transparent
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 1.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(rowBg)
                                    .clickable {
                                        onSelect(option)
                                        expanded = false
                                    }
                                    .padding(horizontal = 12.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = labelOf(option),
                                    fontSize = 14.5.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isSelected) {
                                        MiuixTheme.colorScheme.primary
                                    } else {
                                        MiuixTheme.colorScheme.onSurface
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                                if (isSelected) {
                                    Icon(
                                        imageVector = AppIcons.Check,
                                        contentDescription = "已选",
                                        tint = MiuixTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AppCompactButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = true,
) {
    Button(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = 34.dp),
        enabled = enabled,
        cornerRadius = 17.dp,
        minWidth = 56.dp,
        minHeight = 34.dp,
        colors = if (primary) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors(),
        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
fun AppPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = 44.dp),
        enabled = enabled,
        cornerRadius = 14.dp,
        minHeight = 44.dp,
        colors = ButtonDefaults.buttonColorsPrimary(),
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(text = text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
fun AppSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    TextButton(
        text = text,
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = 44.dp),
        enabled = enabled,
        cornerRadius = 14.dp,
        minHeight = 44.dp,
        colors = ButtonDefaults.textButtonColors(),
        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    )
}

@Composable
fun AppDangerButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val status = LocalStatusPalette.current
    TextButton(
        text = text,
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = 44.dp),
        enabled = enabled,
        cornerRadius = 14.dp,
        minHeight = 44.dp,
        colors = ButtonDefaults.textButtonColors(
            color = status.redContainer,
            textColor = status.red,
        ),
        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    )
}

@Composable
fun AppIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MiuixTheme.colorScheme.onSurface,
) {
    IconButton(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
        minWidth = 48.dp,
        minHeight = 48.dp,
    ) {
        Icon(imageVector = icon, contentDescription = contentDescription, tint = tint)
    }
}

@Suppress("DEPRECATION")
@Composable
fun AppTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 4,
    trailingIcon: @Composable (() -> Unit)? = null,
) {
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        label = label,
        useLabelAsPlaceholder = true,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        trailingIcon = trailingIcon,
    )
}

@Composable
fun AppSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
    )
}

@Composable
fun AppSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    modifier: Modifier = Modifier,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    Slider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        valueRange = valueRange,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        showKeyPoints = true,
    )
}

@Composable
fun AppTabRow(
    tabs: List<String>,
    selectedTabIndex: Int,
    onTabSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    TabRowWithContour(
        tabs = tabs,
        selectedTabIndex = selectedTabIndex,
        onTabSelected = onTabSelected,
        modifier = modifier,
    )
}

@Composable
fun AppNavigationBar(content: @Composable RowScope.() -> Unit) {
    NavigationBar(content = content)
}

@Composable
fun RowScope.AppNavigationBarItem(
    selected: Boolean,
    onClick: () -> Unit,
    icon: ImageVector,
    label: String,
) {
    NavigationBarItem(
        selected = selected,
        onClick = onClick,
        icon = icon,
        label = label,
    )
}

@Composable
fun AppSmallTitle(text: String, modifier: Modifier = Modifier) {
    SmallTitle(
        text = text,
        modifier = modifier,
        insideMargin = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
    )
}

@Composable
fun AppDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(modifier = modifier)
}

@Composable
fun AppDialog(
    show: Boolean,
    title: String,
    summary: String? = null,
    onDismissRequest: () -> Unit,
    content: @Composable () -> Unit,
) {
    OverlayDialog(
        show = show,
        title = title,
        summary = summary,
        onDismissRequest = onDismissRequest,
        content = content,
    )
}

@Composable
fun StatusBadge(
    text: String,
    tone: BadgeTone,
    modifier: Modifier = Modifier,
) {
    val palette = LocalStatusPalette.current
    val (bg, fg) = when (tone) {
        BadgeTone.GREEN -> palette.greenContainer to palette.green
        BadgeTone.AMBER -> palette.amberContainer to palette.amber
        BadgeTone.RED -> palette.redContainer to palette.red
        BadgeTone.NEUTRAL -> palette.neutralContainer to MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                color = fg,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun CountdownText(
    millis: Long,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 36.sp,
    color: Color = LocalStatusPalette.current.amber,
    fontWeight: FontWeight = FontWeight.Bold,
) {
    Text(
        text = formatCountdown(millis),
        modifier = modifier,
        color = color,
        fontSize = fontSize,
        fontWeight = fontWeight,
        fontFamily = FontFamily.Monospace,
        style = TextStyle(
            fontFamily = FontFamily.Monospace,
            fontFeatureSettings = "tnum",
        ),
        maxLines = 1,
    )
}

fun formatCountdown(millis: Long): String {
    val totalSeconds = ((millis + 999L) / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return buildString(8) {
        if (hours > 0L) {
            append(hours)
            append(':')
        }
        if (minutes < 10L) append('0')
        append(minutes)
        append(':')
        if (seconds < 10L) append('0')
        append(seconds)
    }
}

fun formatSecondsMMSS(totalSeconds: Int): String {
    val safe = totalSeconds.coerceAtLeast(0)
    val m = safe / 60
    val s = safe % 60
    return buildString(6) {
        if (m < 10) append('0')
        append(m)
        append(':')
        if (s < 10) append('0')
        append(s)
    }
}
