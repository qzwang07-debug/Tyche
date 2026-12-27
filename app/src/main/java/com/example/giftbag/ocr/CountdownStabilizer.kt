package com.example.giftbag.ocr

import com.example.giftbag.data.NormalizedRect

sealed class StabilizationResult {
    data class Collecting(
        val lastCandidate: CountdownCandidate,
        val samplesCount: Int,
        val decreasingTicks: Int,
        val historySeconds: List<Int>,
    ) : StabilizationResult()

    data class Confirmed(
        val seconds: Int,
        val confidence: Float,
        val bounds: NormalizedRect,
        val rawText: String,
        val observedElapsedMs: Long,
        val historySeconds: List<Int>,
    ) : StabilizationResult()

    data class Unstable(
        val reason: String,
        val lastCandidate: CountdownCandidate? = null,
    ) : StabilizationResult()

    data class LostRoi(
        val missCount: Int,
    ) : StabilizationResult()
}

class CountdownStabilizer(
    private val minConfidence: Float = MIN_CONFIDENCE_DEFAULT,
    private val maxMissBeforeLost: Int = MAX_MISS_DEFAULT,
    private val minTwoSampleElapsedSec: Double = 1.5,
) {
    private var lastSeconds: Int? = null
    private var lastElapsedMs: Long = 0L
    private var samplesCount: Int = 0
    private var decreasingTicks: Int = 0
    private var missCount: Int = 0
    private var firstSampleElapsedMs: Long = 0L
    private var firstSampleSeconds: Int? = null
    private val history = ArrayDeque<Int>()

    fun reset() {
        lastSeconds = null
        lastElapsedMs = 0L
        samplesCount = 0
        decreasingTicks = 0
        missCount = 0
        firstSampleElapsedMs = 0L
        firstSampleSeconds = null
        history.clear()
    }

    fun historySeconds(): List<Int> = history.toList()

    fun record(candidate: CountdownCandidate?, elapsedMs: Long): StabilizationResult {
        if (candidate == null) {
            missCount += 1
            return if (missCount >= maxMissBeforeLost) {
                reset()
                StabilizationResult.LostRoi(maxMissBeforeLost)
            } else {
                StabilizationResult.Unstable("未检测到倒计时 ($missCount/$maxMissBeforeLost)")
            }
        }

        missCount = 0

        if (candidate.score < minConfidence) {
            return StabilizationResult.Unstable(
                reason = "置信度过低 (${(candidate.score * 100).toInt()}%)",
                lastCandidate = candidate,
            )
        }

        val prev = lastSeconds
        if (prev == null) {
            recordInitial(candidate, elapsedMs)
            return StabilizationResult.Collecting(
                lastCandidate = candidate,
                samplesCount = samplesCount,
                decreasingTicks = decreasingTicks,
                historySeconds = history.toList(),
            )
        }

        val dtSec = ((elapsedMs - lastElapsedMs).coerceAtLeast(0L) / 1000.0)
        val delta = prev - candidate.seconds

        // Value jumped UP -> reset and report unstable
        if (delta < 0) {
            reset()
            return StabilizationResult.Unstable(
                reason = "倒计时异常跳回 (${prev}s → ${candidate.seconds}s)",
                lastCandidate = candidate,
            )
        }

        // Value jumped DOWN too far compared to elapsed time -> reset
        val maxAllowedDrop = dtSec + 3.0
        if (delta > maxAllowedDrop) {
            reset()
            return StabilizationResult.Unstable(
                reason = "倒计时跳跃过大 (${prev}s → ${candidate.seconds}s)",
                lastCandidate = candidate,
            )
        }

        // Monotonic non-increasing update
        lastSeconds = candidate.seconds
        lastElapsedMs = elapsedMs
        samplesCount += 1
        if (delta > 0) {
            decreasingTicks += 1
            appendHistory(candidate.seconds)
        }

        val totalElapsedSec = (elapsedMs - firstSampleElapsedMs).coerceAtLeast(0L) / 1000.0
        val totalDrop = (firstSampleSeconds ?: candidate.seconds) - candidate.seconds
        val elapsedMatch = totalDrop > 0 && kotlin.math.abs(totalDrop - totalElapsedSec) <= 1.5

        val confirmedByThreeSamples = samplesCount >= 3 && decreasingTicks >= 2
        val confirmedByTwoDecreasing = samplesCount >= 2 && totalElapsedSec >= minTwoSampleElapsedSec && totalDrop >= 1 && elapsedMatch

        if (confirmedByThreeSamples || confirmedByTwoDecreasing) {
            val confirmedHistory = history.toList()
            reset()
            return StabilizationResult.Confirmed(
                seconds = candidate.seconds,
                confidence = candidate.score,
                bounds = candidate.bounds,
                rawText = candidate.rawText,
                observedElapsedMs = elapsedMs,
                historySeconds = confirmedHistory,
            )
        }

        return StabilizationResult.Collecting(
            lastCandidate = candidate,
            samplesCount = samplesCount,
            decreasingTicks = decreasingTicks,
            historySeconds = history.toList(),
        )
    }

    private fun recordInitial(candidate: CountdownCandidate, elapsedMs: Long) {
        lastSeconds = candidate.seconds
        lastElapsedMs = elapsedMs
        firstSampleSeconds = candidate.seconds
        firstSampleElapsedMs = elapsedMs
        samplesCount = 1
        decreasingTicks = 0
        history.clear()
        appendHistory(candidate.seconds)
    }

    private fun appendHistory(seconds: Int) {
        if (history.lastOrNull() != seconds) {
            history.addLast(seconds)
            while (history.size > 6) history.removeFirst()
        }
    }

    companion object {
        const val MIN_CONFIDENCE_DEFAULT = 0.65f
        const val MAX_MISS_DEFAULT = 4
    }
}
