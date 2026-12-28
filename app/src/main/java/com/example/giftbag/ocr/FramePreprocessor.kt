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
    val SHARE_SHEET_STRIP = NormalizedRect(0f, 0.52f, 1f, 0.98f)
    private const val MAX_OCR_WIDTH = 720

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
        return cropAndEnhance(frame, roi, marginRatio = 0.16f, targetMinHeight = 96, upscaleFactor = 1.6f)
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
