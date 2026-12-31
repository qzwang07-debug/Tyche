package com.example.giftbag.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.media.Image
import com.example.giftbag.data.NormalizedRect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object FramePreprocessor {
    val TOP_BADGE_STRIP = NormalizedRect(0f, 0.07f, 0.62f, 0.34f)
    val TOP_HEADER_STRIP = NormalizedRect(0.105f, 0.056f, 0.475f, 0.110f)
    val SUPER_GIFT_SHEET_STRIP = NormalizedRect(0f, 0.48f, 1f, 0.74f)
    val SUPER_GIFT_FULL_SHEET_STRIP = NormalizedRect(0f, 0.48f, 1f, 0.96f)
    val DRAW_RESULT_DIALOG_STRIP = NormalizedRect(0.08f, 0.20f, 0.92f, 0.76f)
    val SUPER_GIFT_COUNTDOWN_ROW_STRIP = NormalizedRect(0.40f, 0.54f, 0.98f, 0.655f)
    val SHARE_SHEET_STRIP = NormalizedRect(0f, 0.52f, 1f, 0.98f)
    private const val MAX_OCR_WIDTH = 720
    private const val MAX_UNIFIED_OCR_WIDTH = 960

    fun imageToBitmap(image: Image, width: Int, height: Int): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * width
        val paddedWidth = width + (rowPadding / pixelStride)
        val full = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        buffer.rewind()
        full.copyPixelsFromBuffer(buffer)
        if (paddedWidth == width) return full
        val cropped = Bitmap.createBitmap(full, 0, 0, width, height)
        full.recycle()
        return cropped
    }

    fun cropTopBadgeStrip(frame: Bitmap): Pair<Bitmap, NormalizedRect> {
        return cropAndEnhance(frame, TOP_BADGE_STRIP, marginRatio = 0f, targetMinHeight = 220, upscaleFactor = 1.2f)
    }

    fun cropTopHeaderStrip(frame: Bitmap): Pair<Bitmap, NormalizedRect> {
        // Keep contrast neutral (1.0f) so white header text over bright backdrops never washes out
        return cropAndEnhance(frame, TOP_HEADER_STRIP, marginRatio = 0f, targetMinHeight = 180, upscaleFactor = 2.0f, contrast = 1.0f)
    }

    fun cropSuperGiftSheetStrip(frame: Bitmap): Pair<Bitmap, NormalizedRect> {
        return cropAndEnhance(frame, SUPER_GIFT_SHEET_STRIP, marginRatio = 0f, targetMinHeight = 320, upscaleFactor = 1.15f)
    }

    fun cropSuperGiftFullSheetStrip(frame: Bitmap): Pair<Bitmap, NormalizedRect> {
        return cropAndEnhance(frame, SUPER_GIFT_FULL_SHEET_STRIP, marginRatio = 0f, targetMinHeight = 420, upscaleFactor = 1.0f)
    }

    fun cropDrawResultDialogStrip(frame: Bitmap): Pair<Bitmap, NormalizedRect> {
        return cropAndEnhance(frame, DRAW_RESULT_DIALOG_STRIP, marginRatio = 0f, targetMinHeight = 420, upscaleFactor = 1.0f, contrast = 1.12f)
    }

    /**
     * Crops the prize-title area inside Douyin's 「超级福袋」 sheet anchored right below
     * the confirmed countdown row (`X: 0.295..0.965`, avoiding the left thumbnail box).
     */
    fun cropSuperGiftPrizeStrip(frame: Bitmap, countdownBounds: NormalizedRect): Pair<Bitmap, NormalizedRect> {
        val top = (countdownBounds.bottom + 0.006f).coerceIn(0.55f, 0.74f)
        val bottom = (countdownBounds.bottom + 0.105f).coerceIn(top + 0.06f, 0.84f)
        val rect = NormalizedRect(
            left = 0.295f,
            top = top,
            right = 0.965f,
            bottom = bottom,
        ).clamped()
        return cropAndEnhance(frame, rect, marginRatio = 0f, targetMinHeight = 200, upscaleFactor = 1.8f)
    }

    fun cropShareSheetStrip(frame: Bitmap): Pair<Bitmap, NormalizedRect> {
        return cropAndEnhance(frame, SHARE_SHEET_STRIP, marginRatio = 0f, targetMinHeight = 360, upscaleFactor = 1.1f)
    }

    fun cropRoiForOcr(frame: Bitmap, roi: NormalizedRect): Pair<Bitmap, NormalizedRect> {
        val padX = max(roi.width * 0.16f, 0.025f)
        val padY = max(roi.height * 0.24f, 0.015f)
        val expanded = NormalizedRect(
            left = roi.left - padX,
            top = roi.top - padY,
            right = roi.right + padX,
            bottom = roi.bottom + padY,
        ).clamped()
        return cropAndEnhance(frame, expanded, marginRatio = 0f, targetMinHeight = 96, upscaleFactor = 1.6f)
    }

    /**
     * Crops the super gift-bag countdown row and normalizes inverted-polarity white-pill pink digits
     * (shown by Douyin after completing gift-bag tasks: "任务已完成 等待开奖" -> white rounded pills
     * with hot-pink digits inline with white-on-purple text) into a uniform high-contrast
     * black-on-white 2x-upscaled bitmap so ML Kit Chinese OCR reads every digit cleanly.
     */
    fun cropSuperGiftCountdownUnified(
        frame: Bitmap,
        roi: NormalizedRect = SUPER_GIFT_COUNTDOWN_ROW_STRIP,
        expandForTracking: Boolean = false,
    ): Pair<Bitmap, NormalizedRect> {
        val targetRect = if (expandForTracking) {
            val padX = max(roi.width * 0.22f, 0.045f)
            val padY = max(roi.height * 0.55f, 0.020f)
            NormalizedRect(
                left = roi.left - padX,
                top = roi.top - padY,
                right = roi.right + padX,
                bottom = roi.bottom + padY,
            ).clamped()
        } else {
            roi.clamped()
        }

        val left = (targetRect.left * frame.width).roundToInt().coerceIn(0, frame.width - 1)
        val top = (targetRect.top * frame.height).roundToInt().coerceIn(0, frame.height - 1)
        val right = (targetRect.right * frame.width).roundToInt().coerceIn(left + 1, frame.width)
        val bottom = (targetRect.bottom * frame.height).roundToInt().coerceIn(top + 1, frame.height)
        val cw = right - left
        val ch = bottom - top

        val actualRect = NormalizedRect(
            left = left.toFloat() / frame.width,
            top = top.toFloat() / frame.height,
            right = right.toFloat() / frame.width,
            bottom = bottom.toFloat() / frame.height,
        )

        val pixels = IntArray(cw * ch)
        frame.getPixels(pixels, 0, cw, left, top, cw, ch)
        val unifiedPixels = unifyCountdownPixels(pixels, cw, ch)

        val baseBmp = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
        baseBmp.setPixels(unifiedPixels, 0, cw, 0, 0, cw, ch)

        val rawScale = if (ch < 160) max(2.0f, 160f / ch.toFloat()).coerceAtMost(2.5f) else 1.8f
        val maxWScale = if (cw > 0) MAX_UNIFIED_OCR_WIDTH.toFloat() / cw.toFloat() else 1f
        val scale = min(rawScale, maxWScale.coerceAtLeast(1f)).coerceAtMost(2.5f)
        val outW = (cw * scale).roundToInt().coerceAtLeast(cw)
        val outH = (ch * scale).roundToInt().coerceAtLeast(ch)

        val finalBmp = if (outW != cw || outH != ch) {
            val scaled = Bitmap.createScaledBitmap(baseBmp, outW, outH, true)
            if (scaled !== baseBmp) baseBmp.recycle()
            scaled
        } else {
            baseBmp
        }
        return finalBmp to actualRect
    }

    /**
     * Pure pixel transform (JVM-testable without Android Graphics dependencies) that unifies
     * bright-white-pill pink digits AND white-on-purple text into crisp black-on-white strokes.
     */
    internal fun unifyCountdownPixels(src: IntArray, width: Int, height: Int): IntArray {
        val total = width * height
        if (total <= 0) return IntArray(0)

        var pillMask = BooleanArray(total)
        val queue = IntArray(total)
        var qHead = 0
        var qTail = 0

        // Step 1: Seed BFS from pink / coral-red digits inside white countdown pills
        for (i in 0 until total) {
            val px = src[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            if (r >= 145 && (r - g) >= 35 && r > b + 15) {
                pillMask[i] = true
                queue[qTail++] = i
            }
        }

        // Step 2: Flood-fill contiguous bright neutral-white pill interiors around pink digits
        if (qTail >= 10) {
            while (qHead < qTail) {
                val idx = queue[qHead++]
                val cx = idx % width
                val cy = idx / width
                if (cx > 0 && shouldFloodPillPixel(idx - 1, src, pillMask)) {
                    pillMask[idx - 1] = true
                    queue[qTail++] = idx - 1
                }
                if (cx + 1 < width && shouldFloodPillPixel(idx + 1, src, pillMask)) {
                    pillMask[idx + 1] = true
                    queue[qTail++] = idx + 1
                }
                if (cy > 0 && shouldFloodPillPixel(idx - width, src, pillMask)) {
                    pillMask[idx - width] = true
                    queue[qTail++] = idx - width
                }
                if (cy + 1 < height && shouldFloodPillPixel(idx + width, src, pillMask)) {
                    pillMask[idx + width] = true
                    queue[qTail++] = idx + width
                }
            }

            // 2-pass dilation to absorb white-to-purple anti-aliased pill borders completely
            repeat(2) {
                val dilated = pillMask.copyOf()
                for (y in 1 until height - 1) {
                    val rowOff = y * width
                    for (x in 1 until width - 1) {
                        val idx = rowOff + x
                        if (pillMask[idx]) {
                            dilated[idx - 1] = true
                            dilated[idx + 1] = true
                            dilated[idx - width] = true
                            dilated[idx + width] = true
                        }
                    }
                }
                pillMask = dilated
            }
        } else {
            pillMask.fill(false)
        }

        // Step 3: Render uniform black-on-white strokes for both pill digits and surrounding text
        val dst = IntArray(total)
        for (i in 0 until total) {
            val px = src[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val ink = if (pillMask[i]) {
                if (r >= 140 && (r - g) >= 22 && r > b + 10) {
                    ((r - g) * 21 / 10).coerceIn(0, 255)
                } else {
                    0
                }
            } else {
                val luma = (299 * r + 587 * g + 114 * b) / 1000
                ((luma - 75) * 18 / 10).coerceIn(0, 255)
            }
            val v = 255 - ink
            dst[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        return dst
    }

    private fun shouldFloodPillPixel(
        nIdx: Int,
        src: IntArray,
        pillMask: BooleanArray,
    ): Boolean {
        if (pillMask[nIdx]) return false
        val px = src[nIdx]
        val r = (px ushr 16) and 0xFF
        val g = (px ushr 8) and 0xFF
        val b = px and 0xFF
        val isWhiteInterior = r >= 145 && g >= 145 && b >= 145 && kotlin.math.abs(r - b) <= 45
        val isPinkStroke = r >= 135 && (r - g) >= 24 && r > b + 10
        return isWhiteInterior || isPinkStroke
    }

    /**
     * Detects Douyin's completed-task countdown capsule inside the super gift sheet:
     * bright neutral-white rounded pills containing hot-pink digits.
     * Strictly requires BOTH pink strokes AND contiguous bright neutral-white pill interiors
     * surrounding them so solid pink CTA buttons or white-on-purple uncompleted text never match.
     */
    fun hasCompletedWhitePillPinkDigits(
        frame: Bitmap,
        roi: NormalizedRect = SUPER_GIFT_COUNTDOWN_ROW_STRIP,
    ): Boolean {
        val clamped = roi.clamped()
        val left = (clamped.left * frame.width).roundToInt().coerceIn(0, frame.width - 1)
        val top = (clamped.top * frame.height).roundToInt().coerceIn(0, frame.height - 1)
        val right = (clamped.right * frame.width).roundToInt().coerceIn(left + 1, frame.width)
        val bottom = (clamped.bottom * frame.height).roundToInt().coerceIn(top + 1, frame.height)
        val cw = right - left
        val ch = bottom - top
        if (cw < 8 || ch < 8) return false
        val pixels = IntArray(cw * ch)
        frame.getPixels(pixels, 0, cw, left, top, cw, ch)
        return detectWhitePillPinkDigits(pixels, cw, ch)
    }

    internal fun detectWhitePillPinkDigits(src: IntArray, width: Int, height: Int): Boolean {
        val total = width * height
        if (total < 64 || width < 4 || height < 4) return false

        val visited = BooleanArray(total)
        val queue = IntArray(total)
        var qHead = 0
        var qTail = 0
        var pinkCount = 0

        for (i in 0 until total) {
            val px = src[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            if (r >= 145 && (r - g) >= 35 && r > b + 15) {
                visited[i] = true
                queue[qTail++] = i
                pinkCount += 1
            }
        }
        if (pinkCount < 16 || pinkCount > (total * 0.30f).toInt()) return false

        var whitePillCount = 0
        var pinkAdjacentToWhite = 0
        while (qHead < qTail) {
            val idx = queue[qHead++]
            val cx = idx % width
            val cy = idx / width
            val px = src[idx]
            val pr = (px ushr 16) and 0xFF
            val pg = (px ushr 8) and 0xFF
            val pb = px and 0xFF
            val isCurPink = pr >= 145 && (pr - pg) >= 35 && pr > pb + 15
            var touchesWhite = false

            fun checkNeighbor(nIdx: Int) {
                val np = src[nIdx]
                val nr = (np ushr 16) and 0xFF
                val ng = (np ushr 8) and 0xFF
                val nb = np and 0xFF
                val isBrightWhite = nr >= 185 && ng >= 185 && nb >= 185 &&
                    kotlin.math.abs(nr - nb) <= 35 && kotlin.math.abs(nr - ng) <= 35
                if (isBrightWhite) touchesWhite = true
                if (!visited[nIdx] && isBrightWhite) {
                    visited[nIdx] = true
                    queue[qTail++] = nIdx
                    whitePillCount += 1
                }
            }

            if (cx > 0) checkNeighbor(idx - 1)
            if (cx + 1 < width) checkNeighbor(idx + 1)
            if (cy > 0) checkNeighbor(idx - width)
            if (cy + 1 < height) checkNeighbor(idx + width)
            if (isCurPink && touchesWhite) pinkAdjacentToWhite += 1
        }

        // Require meaningful pink strokes directly embedded in bright neutral-white pill backgrounds
        return pinkAdjacentToWhite >= 8 &&
            whitePillCount >= 40 &&
            whitePillCount >= pinkCount
    }

    fun downscaleForFullScan(frame: Bitmap, maxShortSide: Int = 540): Bitmap {
        val shortSide = min(frame.width, frame.height)
        if (shortSide <= maxShortSide) return frame
        val scale = maxShortSide.toFloat() / shortSide.toFloat()
        val outW = (frame.width * scale).roundToInt().coerceAtLeast(240)
        val outH = (frame.height * scale).roundToInt().coerceAtLeast(420)
        return Bitmap.createScaledBitmap(frame, outW, outH, true)
    }

    private fun cropAndEnhance(
        frame: Bitmap,
        roi: NormalizedRect,
        marginRatio: Float,
        targetMinHeight: Int,
        upscaleFactor: Float,
        contrast: Float = 1.18f,
    ): Pair<Bitmap, NormalizedRect> {
        val expanded = if (marginRatio > 0f) roi.expanded(marginRatio, marginRatio * 1.4f) else roi.clamped()
        val left = (expanded.left * frame.width).roundToInt().coerceIn(0, frame.width - 1)
        val top = (expanded.top * frame.height).roundToInt().coerceIn(0, frame.height - 1)
        val right = (expanded.right * frame.width).roundToInt().coerceIn(left + 1, frame.width)
        val bottom = (expanded.bottom * frame.height).roundToInt().coerceIn(top + 1, frame.height)
        val cropW = right - left
        val cropH = bottom - top

        val actualRect = NormalizedRect(
            left = left.toFloat() / frame.width,
            top = top.toFloat() / frame.height,
            right = right.toFloat() / frame.width,
            bottom = bottom.toFloat() / frame.height,
        )

        val rawScale = if (cropH < targetMinHeight) {
            max(upscaleFactor, targetMinHeight.toFloat() / cropH.toFloat()).coerceAtMost(2.2f)
        } else {
            1f
        }
        val maxWidthScale = if (cropW > 0) MAX_OCR_WIDTH.toFloat() / cropW.toFloat() else 1f
        val scale = min(rawScale, maxWidthScale.coerceAtLeast(0.5f)).coerceAtMost(2.2f)
        val outW = (cropW * scale).roundToInt().coerceAtLeast(1)
        val outH = (cropH * scale).roundToInt().coerceAtLeast(1)

        val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        if (contrast != 1.0f) {
            val translate = (-0.5f * contrast + 0.5f) * 255f
            val matrix = ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, translate,
                    0f, contrast, 0f, 0f, translate,
                    0f, 0f, contrast, 0f, translate,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            paint.colorFilter = ColorMatrixColorFilter(matrix)
        }
        val src = android.graphics.Rect(left, top, right, bottom)
        val dst = android.graphics.Rect(0, 0, outW, outH)
        canvas.drawBitmap(frame, src, dst, paint)
        return output to actualRect
    }

    fun computeBadgeColorHint(frame: Bitmap, candidateBounds: NormalizedRect): Float {
        val sampleTop = ((candidateBounds.top - candidateBounds.height * 2.2f).coerceAtLeast(0.05f) * frame.height).roundToInt()
        val sampleBottom = (candidateBounds.bottom * frame.height).roundToInt().coerceAtMost(frame.height - 1)
        val sampleLeft = ((candidateBounds.left - candidateBounds.width * 0.25f).coerceAtLeast(0f) * frame.width).roundToInt()
        val sampleRight = ((candidateBounds.right + candidateBounds.width * 0.25f).coerceAtMost(1f) * frame.width).roundToInt()
        if (sampleRight <= sampleLeft || sampleBottom <= sampleTop) return 0f

        val stepX = max(1, (sampleRight - sampleLeft) / 14)
        val stepY = max(1, (sampleBottom - sampleTop) / 12)
        val hsv = FloatArray(3)
        var total = 0
        var matched = 0

        var y = sampleTop
        while (y < sampleBottom) {
            var x = sampleLeft
            while (x < sampleRight) {
                val pixel = frame.getPixel(x, y)
                Color.colorToHSV(pixel, hsv)
                val hue = hsv[0]
                val sat = hsv[1]
                val value = hsv[2]
                val isGiftHue = (hue in 250f..360f || hue in 0f..55f) && sat > 0.30f && value > 0.35f
                if (isGiftHue) matched += 1
                total += 1
                x += stepX
            }
            y += stepY
        }
        if (total == 0) return 0f
        val ratio = matched.toFloat() / total.toFloat()
        return min(1f, ratio * 3.5f)
    }

    /**
     * Pink-purple affinity of the icon body just ABOVE an outer countdown strip (hue 265..355).
     * Unlike [computeBadgeColorHint], excludes orange/yellow coupon badges (hue ~20..50).
     */
    fun computeOuterBadgePinkPurpleHint(frame: Bitmap, countdownBounds: NormalizedRect): Float {
        val halfW = maxOf(countdownBounds.width * frame.width * 1.25f, 18f)
        val cx = countdownBounds.centerX * frame.width
        val sampleLeft = (cx - halfW).coerceAtLeast(0f).roundToInt()
        val sampleRight = (cx + halfW).coerceAtMost(frame.width - 1f).roundToInt()
        val sampleTop = ((countdownBounds.top - countdownBounds.height * 4.5f).coerceAtLeast(0.10f) * frame.height).roundToInt()
        val sampleBottom = ((countdownBounds.top - countdownBounds.height * 0.3f).coerceAtLeast(0.11f) * frame.height)
            .roundToInt().coerceAtMost(frame.height - 1)
        if (sampleRight <= sampleLeft || sampleBottom <= sampleTop) return 0f

        val pixels = IntArray(((sampleBottom - sampleTop) + 1) * ((sampleRight - sampleLeft) + 1))
        var idx = 0
        var y = sampleTop
        while (y <= sampleBottom) {
            var x = sampleLeft
            while (x <= sampleRight) {
                pixels[idx++] = frame.getPixel(x, y)
                x += 1
            }
            y += 1
        }
        return computePinkPurpleRatio(pixels.copyOf(idx))
    }

    internal fun computePinkPurpleRatio(pixels: IntArray): Float {
        if (pixels.isEmpty()) return 0f
        var matched = 0
        for (p in pixels) {
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            if (isPinkPurpleRgb(r, g, b)) matched += 1
        }
        return min(1f, (matched.toFloat() / pixels.size) * 4f)
    }

    internal fun isPinkPurpleRgb(r: Int, g: Int, b: Int): Boolean {
        val maxC = maxOf(r, g, b).toFloat()
        val minC = minOf(r, g, b).toFloat()
        if (maxC < 72f) return false
        val delta = maxC - minC
        if (delta <= 0f) return false
        val sat = delta / maxC
        if (sat < 0.20f) return false
        var hue = when (maxC.toInt()) {
            r -> ((g - b) / delta) % 6f
            g -> ((b - r) / delta) + 2f
            else -> ((r - g) / delta) + 4f
        } * 60f
        if (hue < 0f) hue += 360f
        return hue in 265f..355f
    }

    fun createPreviewThumbnail(frame: Bitmap, maxHeight: Int = 960): Bitmap {
        if (frame.height <= maxHeight) {
            return frame.copy(Bitmap.Config.ARGB_8888, false)
        }
        val scale = maxHeight.toFloat() / frame.height.toFloat()
        val targetW = (frame.width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (frame.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(frame, targetW, targetH, true)
    }
}
