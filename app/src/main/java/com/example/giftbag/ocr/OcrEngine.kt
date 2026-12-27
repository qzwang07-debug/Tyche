package com.example.giftbag.ocr

import android.graphics.Bitmap
import com.example.giftbag.data.NormalizedRect

interface OcrEngine : AutoCloseable {
    fun recognize(bitmap: Bitmap, offsetRect: NormalizedRect = FULL_FRAME): List<OcrTextBox>

    companion object {
        val FULL_FRAME = NormalizedRect(0f, 0f, 1f, 1f)
    }
}
