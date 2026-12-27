package com.example.giftbag.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.giftbag.data.NormalizedRect
import com.example.giftbag.data.OcrRoiDefaults
import com.example.giftbag.ui.components.AppCard
import com.example.giftbag.ui.components.AppPrimaryButton
import com.example.giftbag.ui.components.AppSecondaryButton
import com.example.giftbag.ui.components.BadgeTone
import com.example.giftbag.ui.components.LocalStatusPalette
import com.example.giftbag.ui.components.StatusBadge
import top.yukonga.miuix.kmp.basic.Text
import kotlin.math.hypot
import kotlin.math.roundToInt

private enum class RoiDragMode { NONE, MOVE, TL, TR, BL, BR }

@Composable
fun OcrRegionSettingsScreen(
    savedCustomRoi: NormalizedRect?,
    contentPadding: PaddingValues,
    onSaveRoi: (NormalizedRect) -> Unit,
    onResetDefault: () -> Unit,
    onOpenLiveOverlayEditor: () -> Unit,
) {
    val palette = LocalStatusPalette.current
    var draftRect by remember(savedCustomRoi) {
        mutableStateOf(savedCustomRoi ?: OcrRoiDefaults.SUPER_GIFT_DEFAULT_ROI)
    }
    var isDefault by remember(savedCustomRoi) { mutableStateOf(savedCustomRoi == null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Compact single-row readout
        AppCard(
            modifier = Modifier.fillMaxWidth(),
            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("识别区域", fontWeight = FontWeight.Medium, fontSize = 15.sp)
                Spacer(Modifier.weight(1f))
                val x1 = (draftRect.left * 100).roundToInt()
                val x2 = (draftRect.right * 100).roundToInt()
                val y1 = (draftRect.top * 100).roundToInt()
                val y2 = (draftRect.bottom * 100).roundToInt()
                Text(
                    text = "X:$x1–$x2%  Y:$y1–$y2%",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.5.sp,
                    color = palette.green,
                )
                StatusBadge(
                    text = if (isDefault) "默认" else "自定义",
                    tone = if (isDefault) BadgeTone.NEUTRAL else BadgeTone.GREEN,
                )
            }
        }

        // Single-screen fitting 9:20 schematic
        AppCard(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            insideMargin = PaddingValues(14.dp),
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                PhoneRoiDiagram(
                    rect = draftRect,
                    onRectChange = { updated ->
                        draftRect = updated
                        isDefault = false
                    },
                    modifier = Modifier.aspectRatio(9f / 20f),
                )
            }
        }

        AppSecondaryButton(
            text = "在抖音实景画面框选",
            onClick = onOpenLiveOverlayEditor,
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            AppSecondaryButton(
                text = "恢复默认",
                onClick = {
                    draftRect = OcrRoiDefaults.SUPER_GIFT_DEFAULT_ROI
                    isDefault = true
                    onResetDefault()
                },
                modifier = Modifier.weight(1f),
            )
            AppPrimaryButton(
                text = "保存设置",
                onClick = { onSaveRoi(draftRect) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun PhoneRoiDiagram(
    rect: NormalizedRect,
    onRectChange: (NormalizedRect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalStatusPalette.current
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var dragMode by remember { mutableStateOf(RoiDragMode.NONE) }
    var currentRect by remember(rect) { mutableStateOf(rect) }

    val frameBg = if (palette.isDark) Color(0xFF171A21) else Color(0xFF1F2430)
    val sheetBg = Color(0xFF282046)
    val placeholderFg = Color(0x33FFFFFF)

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .background(frameBg)
            .onSizeChanged { boxSize = it }
            .pointerInput(boxSize) {
                val hitRadius = 28.dp.toPx()
                val minW = 0.08f
                val minH = 0.03f

                detectDragGestures(
                    onDragStart = { start ->
                        val w = boxSize.width.toFloat().coerceAtLeast(1f)
                        val h = boxSize.height.toFloat().coerceAtLeast(1f)
                        val l = currentRect.left * w
                        val t = currentRect.top * h
                        val r = currentRect.right * w
                        val b = currentRect.bottom * h
                        dragMode = when {
                            hypot(start.x - l, start.y - t) <= hitRadius -> RoiDragMode.TL
                            hypot(start.x - r, start.y - t) <= hitRadius -> RoiDragMode.TR
                            hypot(start.x - l, start.y - b) <= hitRadius -> RoiDragMode.BL
                            hypot(start.x - r, start.y - b) <= hitRadius -> RoiDragMode.BR
                            start.x in (l - 12f)..(r + 12f) && start.y in (t - 12f)..(b + 12f) -> RoiDragMode.MOVE
                            else -> RoiDragMode.NONE
                        }
                    },
                    onDragEnd = { dragMode = RoiDragMode.NONE },
                    onDragCancel = { dragMode = RoiDragMode.NONE },
                    onDrag = { change, dragAmount ->
                        if (dragMode == RoiDragMode.NONE) return@detectDragGestures
                        change.consume()
                        val w = boxSize.width.toFloat().coerceAtLeast(1f)
                        val h = boxSize.height.toFloat().coerceAtLeast(1f)
                        val dx = dragAmount.x / w
                        val dy = dragAmount.y / h
                        val updated = when (dragMode) {
                            RoiDragMode.MOVE -> {
                                val rw = currentRect.width
                                val rh = currentRect.height
                                val nl = (currentRect.left + dx).coerceIn(0f, 1f - rw)
                                val nt = (currentRect.top + dy).coerceIn(0f, 1f - rh)
                                NormalizedRect(nl, nt, nl + rw, nt + rh)
                            }
                            RoiDragMode.TL -> NormalizedRect(
                                left = (currentRect.left + dx).coerceIn(0f, currentRect.right - minW),
                                top = (currentRect.top + dy).coerceIn(0f, currentRect.bottom - minH),
                                right = currentRect.right,
                                bottom = currentRect.bottom,
                            )
                            RoiDragMode.TR -> NormalizedRect(
                                left = currentRect.left,
                                top = (currentRect.top + dy).coerceIn(0f, currentRect.bottom - minH),
                                right = (currentRect.right + dx).coerceIn(currentRect.left + minW, 1f),
                                bottom = currentRect.bottom,
                            )
                            RoiDragMode.BL -> NormalizedRect(
                                left = (currentRect.left + dx).coerceIn(0f, currentRect.right - minW),
                                top = currentRect.top,
                                right = currentRect.right,
                                bottom = (currentRect.bottom + dy).coerceIn(currentRect.top + minH, 1f),
                            )
                            RoiDragMode.BR -> NormalizedRect(
                                left = currentRect.left,
                                top = currentRect.top,
                                right = (currentRect.right + dx).coerceIn(currentRect.left + minW, 1f),
                                bottom = (currentRect.bottom + dy).coerceIn(currentRect.top + minH, 1f),
                            )
                            RoiDragMode.NONE -> currentRect
                        }.clamped()
                        currentRect = updated
                        onRectChange(updated)
                    },
                )
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            drawRoundRect(
                color = placeholderFg,
                topLeft = Offset(w * 0.06f, h * 0.02f),
                size = Size(w * 0.14f, h * 0.016f),
                cornerRadius = CornerRadius(4f, 4f),
            )
            drawRoundRect(
                color = placeholderFg,
                topLeft = Offset(w * 0.05f, h * 0.065f),
                size = Size(w * 0.50f, h * 0.038f),
                cornerRadius = CornerRadius(10f, 10f),
            )
            drawRoundRect(
                color = Color(0x44A855F7),
                topLeft = Offset(w * 0.04f, h * 0.15f),
                size = Size(w * 0.11f, h * 0.05f),
                cornerRadius = CornerRadius(8f, 8f),
            )
            drawRoundRect(
                color = sheetBg,
                topLeft = Offset(0f, h * 0.49f),
                size = Size(w, h * 0.51f),
                cornerRadius = CornerRadius(24f, 24f),
            )
            drawRoundRect(
                color = Color(0x44FBBF24),
                topLeft = Offset(w * 0.36f, h * 0.515f),
                size = Size(w * 0.28f, h * 0.022f),
                cornerRadius = CornerRadius(6f, 6f),
            )
            drawRoundRect(
                color = Color(0x28FFFFFF),
                topLeft = Offset(w * 0.05f, h * 0.565f),
                size = Size(w * 0.90f, h * 0.065f),
                cornerRadius = CornerRadius(10f, 10f),
            )
            drawRoundRect(
                color = Color(0x20FFFFFF),
                topLeft = Offset(w * 0.05f, h * 0.65f),
                size = Size(w * 0.24f, h * 0.12f),
                cornerRadius = CornerRadius(10f, 10f),
            )
            drawRoundRect(
                color = Color(0x33F472B6),
                topLeft = Offset(w * 0.08f, h * 0.87f),
                size = Size(w * 0.84f, h * 0.055f),
                cornerRadius = CornerRadius(20f, 20f),
            )

            val l = currentRect.left * w
            val t = currentRect.top * h
            val rw = currentRect.width * w
            val rh = currentRect.height * h
            drawRect(
                color = palette.green.copy(alpha = 0.20f),
                topLeft = Offset(l, t),
                size = Size(rw, rh),
            )
            drawRect(
                color = palette.green,
                topLeft = Offset(l, t),
                size = Size(rw, rh),
                style = Stroke(width = 2.5.dp.toPx()),
            )
            val hr = 6.5.dp.toPx()
            listOf(
                Offset(l, t),
                Offset(l + rw, t),
                Offset(l, t + rh),
                Offset(l + rw, t + rh),
            ).forEach { pt ->
                drawCircle(color = palette.green, radius = hr, center = pt)
                drawCircle(color = Color.White, radius = hr, center = pt, style = Stroke(width = 1.8.dp.toPx()))
            }
        }
    }
}
