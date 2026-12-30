package com.example.giftbag.ocr

import org.junit.Assert.assertTrue
import org.junit.Test

class FramePreprocessorTest {

    private fun rgb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun grayOf(px: Int): Int = px and 0xFF

    @Test
    fun unifiesWhitePillPinkDigitsAndWhiteOnPurpleTextToBlackOnWhite() {
        val w = 60
        val h = 24
        val purpleBg = rgb(30, 18, 80)
        val white = rgb(255, 255, 255)
        val pinkDigit = rgb(235, 81, 132)
        val src = IntArray(w * h) { purpleBg }

        // Draw a bright white rounded pill at x=20..36, y=4..19
        for (y in 4..19) {
            for (x in 20..36) {
                src[y * w + x] = white
            }
        }
        // Draw pink digit strokes inside the white pill (at least 12 pink pixels)
        for (y in 8..15) {
            for (x in 25..30) {
                src[y * w + x] = pinkDigit
            }
        }
        // Draw a white-on-purple colon outside the pill at x=42, y=10..13
        for (y in 10..13) {
            src[y * w + 42] = white
        }

        val out = FramePreprocessor.unifyCountdownPixels(src, w, h)

        // 1) Dark purple background -> pure white (>= 250)
        assertTrue("Expected purple bg -> white, got ${grayOf(out[2 * w + 2])}", grayOf(out[2 * w + 2]) >= 250)
        // 2) White pill background (non-pink interior) -> pure white (>= 250)
        assertTrue("Expected white pill bg -> white, got ${grayOf(out[6 * w + 22])}", grayOf(out[6 * w + 22]) >= 250)
        // 3) Pink digit inside white pill -> dark black ink (<= 30)
        assertTrue("Expected pink digit -> black ink, got ${grayOf(out[11 * w + 27])}", grayOf(out[11 * w + 27]) <= 30)
        // 4) White-on-purple colon outside pill -> dark black ink (<= 30)
        assertTrue("Expected white colon -> black ink, got ${grayOf(out[11 * w + 42])}", grayOf(out[11 * w + 42]) <= 30)
        // 5) Anti-aliased purple border next to pill -> white (no dark halo!)
        assertTrue("Expected pill edge -> white (no halo), got ${grayOf(out[3 * w + 28])}", grayOf(out[3 * w + 28]) >= 250)
    }

    @Test
    fun keepsNormalDarkPillWhiteDigitsCrispBlackOnWhite() {
        val w = 40
        val h = 20
        val darkPill = rgb(70, 60, 115)
        val white = rgb(255, 255, 255)
        val src = IntArray(w * h) { darkPill }
        for (y in 6..14) {
            src[y * w + 15] = white
        }

        val out = FramePreprocessor.unifyCountdownPixels(src, w, h)
        assertTrue("Expected dark pill bg -> white, got ${grayOf(out[2 * w + 2])}", grayOf(out[2 * w + 2]) >= 245)
        assertTrue("Expected white digit -> black ink, got ${grayOf(out[10 * w + 15])}", grayOf(out[10 * w + 15]) <= 20)
    }
}
