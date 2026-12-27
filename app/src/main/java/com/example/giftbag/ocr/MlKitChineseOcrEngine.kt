package com.example.giftbag.ocr

import android.graphics.Bitmap
import com.example.giftbag.data.NormalizedRect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.util.concurrent.TimeUnit

class MlKitChineseOcrEngine(
    private val keepAlive: Boolean = false,
) : OcrEngine {
    @Volatile
    private var client: TextRecognizer? = null

    @Volatile
    private var closed = false

    private fun getOrCreateClient(): TextRecognizer {
        return client ?: synchronized(this) {
            check(!closed) { "OCR engine already closed" }
            client ?: TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()).also {
                client = it
            }
        }
    }

    override fun recognize(bitmap: Bitmap, offsetRect: NormalizedRect): List<OcrTextBox> {
        if (closed || bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return emptyList()
        val recognizer = getOrCreateClient()
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        val result = Tasks.await(recognizer.process(inputImage), 8, TimeUnit.SECONDS)

        val bmpW = bitmap.width.toFloat()
        val bmpH = bitmap.height.toFloat()
        val boxes = mutableListOf<OcrTextBox>()

        for (block in result.textBlocks) {
            for (line in block.lines) {
                val lineBox = line.boundingBox
                val lineText = line.text.trim()
                if (lineBox != null && lineText.isNotEmpty()) {
                    val norm = mapRect(lineBox, bmpW, bmpH, offsetRect)
                    if (norm.isValid()) {
                        boxes += OcrTextBox(
                            text = lineText,
                            bounds = norm,
                            confidence = line.confidence.takeIf { it > 0f } ?: 0.85f,
                        )
                    }
                }
                // Also capture compact element boxes for precise badge tapping when a line has multiple parts
                if (line.elements.size > 1) {
                    for (element in line.elements) {
                        val elBox = element.boundingBox ?: continue
                        val elText = element.text.trim()
                        if (elText.isEmpty() || CountdownParser.parse(elText).isEmpty()) continue
                        val elNorm = mapRect(elBox, bmpW, bmpH, offsetRect)
                        if (elNorm.isValid()) {
                            boxes += OcrTextBox(
                                text = elText,
                                bounds = elNorm,
                                confidence = element.confidence.takeIf { it > 0f } ?: 0.85f,
                            )
                        }
                    }
                }
            }
        }
        return boxes
    }

    private fun mapRect(
        rect: android.graphics.Rect,
        bmpW: Float,
        bmpH: Float,
        offsetRect: NormalizedRect,
    ): NormalizedRect {
        val relLeft = (rect.left / bmpW).coerceIn(0f, 1f)
        val relTop = (rect.top / bmpH).coerceIn(0f, 1f)
        val relRight = (rect.right / bmpW).coerceIn(0f, 1f)
        val relBottom = (rect.bottom / bmpH).coerceIn(0f, 1f)
        return NormalizedRect(
            left = offsetRect.left + relLeft * offsetRect.width,
            top = offsetRect.top + relTop * offsetRect.height,
            right = offsetRect.left + relRight * offsetRect.width,
            bottom = offsetRect.top + relBottom * offsetRect.height,
        ).clamped()
    }

    override fun close() {
        if (keepAlive) return
        synchronized(this) {
            closed = true
            runCatching { client?.close() }
            client = null
        }
    }

    companion object {
        @Volatile
        private var sharedInstance: MlKitChineseOcrEngine? = null

        /**
         * Returns a shared warm ML Kit Chinese OCR engine so the neural model stays
         * loaded in memory across captures, eliminating 1.5–2.5s cold start latency.
         */
        fun shared(): OcrEngine {
            return sharedInstance ?: synchronized(this) {
                sharedInstance ?: MlKitChineseOcrEngine(keepAlive = true).also {
                    sharedInstance = it
                }
            }
        }
    }
}
