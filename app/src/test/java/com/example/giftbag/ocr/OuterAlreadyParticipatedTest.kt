package com.example.giftbag.ocr

import com.example.giftbag.data.NormalizedRect
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OuterAlreadyParticipatedTest {

    @Test
    fun detectsParticipatedPillWhenNoPendingPillPresent() {
        val boxes = listOf(
            OcrTextBox("福袋", NormalizedRect(0.03f, 0.12f, 0.12f, 0.16f)),
            OcrTextBox("13:12", NormalizedRect(0.03f, 0.17f, 0.14f, 0.21f)),
            OcrTextBox("已参与", NormalizedRect(0.04f, 0.22f, 0.14f, 0.26f)),
        )
        assertTrue(DouyinVisualLocator.isOuterBadgeAlreadyParticipatedOcr(boxes))
        val spaced = listOf(
            OcrTextBox("已 参 与 抽 奖", NormalizedRect(0.04f, 0.22f, 0.16f, 0.26f)),
        )
        assertTrue(DouyinVisualLocator.isOuterBadgeAlreadyParticipatedOcr(spaced))
    }

    @Test
    fun doesNotSkipWhenPendingPillAlsoPresentOrParticipatedMissing() {
        val both = listOf(
            OcrTextBox("已参与", NormalizedRect(0.04f, 0.22f, 0.14f, 0.26f)),
            OcrTextBox("待参与", NormalizedRect(0.20f, 0.22f, 0.32f, 0.26f)),
        )
        assertFalse(DouyinVisualLocator.isOuterBadgeAlreadyParticipatedOcr(both))

        val pendingOnly = listOf(
            OcrTextBox("13:12", NormalizedRect(0.03f, 0.17f, 0.14f, 0.21f)),
            OcrTextBox("待参与", NormalizedRect(0.04f, 0.22f, 0.14f, 0.26f)),
        )
        assertFalse(DouyinVisualLocator.isOuterBadgeAlreadyParticipatedOcr(pendingOnly))

        // Chat-like non-exact strings or far-right labels must not trigger skip
        val chatLike = listOf(
            OcrTextBox("我已参与了", NormalizedRect(0.05f, 0.22f, 0.30f, 0.26f)),
            OcrTextBox("已参与", NormalizedRect(0.65f, 0.22f, 0.78f, 0.26f)),
        )
        assertFalse(DouyinVisualLocator.isOuterBadgeAlreadyParticipatedOcr(chatLike))
        assertFalse(DouyinVisualLocator.isOuterBadgeAlreadyParticipatedOcr(emptyList()))
    }
}
