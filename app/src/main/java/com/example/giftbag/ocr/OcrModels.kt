package com.example.giftbag.ocr

import com.example.giftbag.data.NormalizedRect

data class OcrTextBox(
    val text: String,
    val bounds: NormalizedRect,
    val confidence: Float = 0.85f,
)

data class ParsedTimeToken(
    val seconds: Int,
    val rawText: String,
    val baseConfidence: Float,
)

data class CountdownCandidate(
    val seconds: Int,
    val rawText: String,
    val bounds: NormalizedRect,
    val baseConfidence: Float,
    val score: Float,
    val nearGiftKeyword: Boolean = false,
    val isStatusBar: Boolean = false,
    val isSuperGiftSheet: Boolean = false,
)

data class CandidateAnalysis(
    val candidates: List<CountdownCandidate>,
    val best: CountdownCandidate?,
    val hasConflict: Boolean,
)
