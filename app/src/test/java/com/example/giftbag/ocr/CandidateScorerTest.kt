package com.example.giftbag.ocr

import com.example.giftbag.data.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidateScorerTest {
    @Test
    fun filtersStatusBarClockAndSelectsGiftBagCountdown() {
        val boxes = listOf(
            OcrTextBox("21:43", NormalizedRect(0.05f, 0.015f, 0.16f, 0.042f)),
            OcrTextBox("13:31", NormalizedRect(0.04f, 0.16f, 0.11f, 0.19f)),
            OcrTextBox("福袋免费抽", NormalizedRect(0.13f, 0.15f, 0.30f, 0.19f)),
        )
        val analysis = CandidateScorer.analyze(boxes)
        assertEquals(1, analysis.candidates.size)
        val best = requireNotNull(analysis.best)
        assertEquals(13 * 60 + 31, best.seconds)
        assertTrue(best.nearGiftKeyword)
        assertFalse(analysis.hasConflict)
    }

    @Test
    fun boostsSavedRoiAndPenalizesPromo() {
        val savedRoi = NormalizedRect(0.04f, 0.16f, 0.12f, 0.20f)
        val boxes = listOf(
            OcrTextBox("04:08", NormalizedRect(0.04f, 0.16f, 0.12f, 0.20f)),
            OcrTextBox("09:59", NormalizedRect(0.70f, 0.17f, 0.85f, 0.21f)),
            OcrTextBox("狂欢季优惠券 满减抢购", NormalizedRect(0.65f, 0.15f, 0.96f, 0.21f)),
        )
        val analysis = CandidateScorer.analyze(boxes, savedRoi = savedRoi)
        assertEquals(248, analysis.best!!.seconds)
        assertFalse(analysis.hasConflict)
        assertTrue(analysis.candidates[0].score > analysis.candidates[1].score + 0.3f)
    }

    @Test
    fun detectsConflictForCompetingCountdowns() {
        val boxes = listOf(
            OcrTextBox("02:30", NormalizedRect(0.08f, 0.20f, 0.20f, 0.24f)),
            OcrTextBox("05:10", NormalizedRect(0.35f, 0.20f, 0.47f, 0.24f)),
        )
        val analysis = CandidateScorer.analyze(boxes)
        assertEquals(2, analysis.candidates.size)
        assertTrue(analysis.hasConflict)
    }

    @Test
    fun prioritizesSuperGiftSheetCountdownOverDelayedOuterBadge() {
        val boxes = listOf(
            // Status bar clock (must be excluded)
            OcrTextBox("10:43", NormalizedRect(0.06f, 0.015f, 0.16f, 0.042f)),
            // Delayed outer top-left badge
            OcrTextBox("06:15", NormalizedRect(0.04f, 0.16f, 0.11f, 0.19f)),
            // Super gift bag bottom sheet (modeled after live_now.png)
            OcrTextBox("超级福袋", NormalizedRect(0.38f, 0.50f, 0.62f, 0.54f)),
            OcrTextBox("福袋奖品（免费购）", NormalizedRect(0.05f, 0.585f, 0.40f, 0.615f)),
            OcrTextBox("4人 成功参与", NormalizedRect(0.50f, 0.59f, 0.68f, 0.615f)),
            OcrTextBox("05", NormalizedRect(0.70f, 0.59f, 0.74f, 0.615f)),
            OcrTextBox(":", NormalizedRect(0.75f, 0.59f, 0.765f, 0.615f)),
            OcrTextBox("52", NormalizedRect(0.775f, 0.59f, 0.815f, 0.615f)),
            OcrTextBox("后开奖", NormalizedRect(0.83f, 0.59f, 0.92f, 0.615f)),
        )
        val analysis = CandidateScorer.analyze(boxes)
        val best = requireNotNull(analysis.best)
        assertEquals(352, best.seconds)
        assertTrue(best.isSuperGiftSheet)
        assertFalse(analysis.hasConflict)
    }
}
