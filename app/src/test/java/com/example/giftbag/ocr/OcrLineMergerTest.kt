package com.example.giftbag.ocr

import com.example.giftbag.data.NormalizedRect
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrLineMergerTest {
    @Test
    fun mergesSplitBoxesWithColonIntoParseableCountdown() {
        val boxes = listOf(
            OcrTextBox("05", NormalizedRect(0.70f, 0.59f, 0.74f, 0.615f)),
            OcrTextBox(":", NormalizedRect(0.75f, 0.59f, 0.765f, 0.615f)),
            OcrTextBox("52", NormalizedRect(0.775f, 0.59f, 0.815f, 0.615f)),
            OcrTextBox("后开奖", NormalizedRect(0.83f, 0.59f, 0.92f, 0.615f)),
        )
        val merged = OcrLineMerger.mergeAdjacentBoxes(boxes)
        val parsed = merged.flatMap { CountdownParser.parse(it.text) }
        assertTrue("Expected 05:52 (352s) in merged boxes: ${merged.map { it.text }}", parsed.any { it.seconds == 352 })
    }

    @Test
    fun mergesSplitBoxesWhenColonWasDropped() {
        val boxes = listOf(
            OcrTextBox("05", NormalizedRect(0.70f, 0.59f, 0.74f, 0.615f)),
            OcrTextBox("52", NormalizedRect(0.775f, 0.59f, 0.815f, 0.615f)),
            OcrTextBox("后开奖", NormalizedRect(0.83f, 0.59f, 0.92f, 0.615f)),
        )
        val merged = OcrLineMerger.mergeAdjacentBoxes(boxes)
        val parsed = merged.flatMap { CountdownParser.parse(it.text) }
        assertTrue("Expected 352s when colon dropped: ${merged.map { it.text }}", parsed.any { it.seconds == 352 })
    }
}
