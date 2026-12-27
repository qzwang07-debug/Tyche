package com.example.giftbag.ocr

import com.example.giftbag.data.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CountdownStabilizerTest {
    private val rect = NormalizedRect(0.04f, 0.16f, 0.12f, 0.20f)

    private fun cand(seconds: Int, score: Float = 0.9f) = CountdownCandidate(
        seconds = seconds,
        rawText = "%02d:%02d".format(seconds / 60, seconds % 60),
        bounds = rect,
        baseConfidence = 0.82f,
        score = score,
    )

    @Test
    fun confirmsDecreasingSequence() {
        val stabilizer = CountdownStabilizer()
        val r1 = stabilizer.record(cand(155), elapsedMs = 1000L)
        assertTrue(r1 is StabilizationResult.Collecting)

        val r2 = stabilizer.record(cand(154), elapsedMs = 2000L)
        assertTrue(r2 is StabilizationResult.Collecting)

        val r3 = stabilizer.record(cand(153), elapsedMs = 3000L)
        assertTrue(r3 is StabilizationResult.Confirmed)
        assertEquals(153, (r3 as StabilizationResult.Confirmed).seconds)
        assertEquals(listOf(155, 154, 153), r3.historySeconds)
    }

    @Test
    fun neverConfirmsStaticClock() {
        val stabilizer = CountdownStabilizer()
        for (i in 1..6) {
            val res = stabilizer.record(cand(120), elapsedMs = i * 1000L)
            assertTrue("Expected Collecting for static value, got $res", res is StabilizationResult.Collecting)
        }
    }

    @Test
    fun resetsWhenCountdownJumpsUpOrDownAbnormally() {
        val stabilizer = CountdownStabilizer()
        stabilizer.record(cand(100), 1000L)
        val jumpUp = stabilizer.record(cand(105), 2000L)
        assertTrue(jumpUp is StabilizationResult.Unstable)

        stabilizer.record(cand(100), 3000L)
        val jumpDown = stabilizer.record(cand(80), 4000L)
        assertTrue(jumpDown is StabilizationResult.Unstable)
    }

    @Test
    fun rejectsLowConfidenceCandidate() {
        val stabilizer = CountdownStabilizer()
        val res = stabilizer.record(cand(90, score = 0.45f), 1000L)
        assertTrue(res is StabilizationResult.Unstable)
    }

    @Test
    fun triggersLostRoiAfterFourMisses() {
        val stabilizer = CountdownStabilizer()
        assertTrue(stabilizer.record(null, 1000L) is StabilizationResult.Unstable)
        assertTrue(stabilizer.record(null, 1500L) is StabilizationResult.Unstable)
        assertTrue(stabilizer.record(null, 2000L) is StabilizationResult.Unstable)
        assertTrue(stabilizer.record(null, 2500L) is StabilizationResult.LostRoi)
    }

    @Test
    fun confirmsTwoDecreasingSamplesWithFastIntervalThreshold() {
        val stabilizer = CountdownStabilizer(minTwoSampleElapsedSec = 0.95)
        val r1 = stabilizer.record(cand(352), elapsedMs = 1000L)
        assertTrue(r1 is StabilizationResult.Collecting)

        val r2 = stabilizer.record(cand(351), elapsedMs = 2050L)
        assertTrue(r2 is StabilizationResult.Confirmed)
        assertEquals(351, (r2 as StabilizationResult.Confirmed).seconds)

        // Still rejects static clocks even with fast threshold
        val static1 = stabilizer.record(cand(120), elapsedMs = 3000L)
        val static2 = stabilizer.record(cand(120), elapsedMs = 4200L)
        assertTrue(static1 is StabilizationResult.Collecting)
        assertTrue(static2 is StabilizationResult.Collecting)
    }
}
