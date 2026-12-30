package com.example.giftbag.ocr

import com.example.giftbag.data.NormalizedRect
import kotlin.math.abs

object CandidateScorer {
    private val giftKeywords = listOf(
        "超级福袋", "福袋奖品", "后开奖", "成功参与", "抽取奖品", "免费购",
        "福袋", "免费抽", "开奖", "红包", "倒计时", "参与",
    )
    private val superGiftSheetKeywords = listOf(
        "超级福袋", "福袋奖品", "后开奖", "抽取奖品", "福袋任务",
    )
    private val superGiftInlineKeywords = listOf("后开奖", "福袋奖品", "成功参与", "后截止")
    private val promoKeywords = listOf("优惠券", "满减", "领券", "抢购", "秒杀", "元", "¥", "￥", "大促", "立减")

    private const val STATUS_BAR_MAX_CENTER_Y = 0.058f
    private const val GIFT_BADGE_MIN_Y = 0.07f
    private const val GIFT_BADGE_MAX_Y = 0.38f
    private const val GIFT_BADGE_MAX_X = 0.65f
    private const val SUPER_SHEET_MIN_Y = 0.48f
    private const val SUPER_SHEET_MAX_Y = 0.76f
    private const val GIFT_KEYWORD_MAX_DIST = 0.25f
    private const val PROMO_KEYWORD_MAX_DIST = 0.16f
    private const val CONFLICT_SCORE_DELTA = 0.12f

    fun analyze(
        boxes: List<OcrTextBox>,
        savedRoi: NormalizedRect? = null,
        badgeColorHints: Map<NormalizedRect, Float> = emptyMap(),
        includeStatusBar: Boolean = false,
    ): CandidateAnalysis {
        if (boxes.isEmpty()) return CandidateAnalysis(emptyList(), null, hasConflict = false)

        val mergedBoxes = OcrLineMerger.mergeAdjacentBoxes(boxes)

        val giftKeywordBoxes = mergedBoxes.filter { box ->
            giftKeywords.any { kw -> box.text.contains(kw) }
        }
        val promoKeywordBoxes = mergedBoxes.filter { box ->
            promoKeywords.any { kw -> box.text.contains(kw) } &&
                giftKeywords.none { gkw -> box.text.contains(gkw) }
        }
        val hasSuperGiftSheet = boxes.any { box ->
            box.bounds.centerY >= 0.46f &&
                !box.text.contains("超级福袋助手") &&
                superGiftSheetKeywords.any { kw -> box.text.contains(kw) }
        }

        val rawCandidates = mutableListOf<CountdownCandidate>()
        for (box in mergedBoxes) {
            val tokens = CountdownParser.parse(box.text)
            if (tokens.isEmpty()) continue
            val isStatusBar = box.bounds.centerY < STATUS_BAR_MAX_CENTER_Y
            if (isStatusBar && !includeStatusBar) continue

            val nearGift = giftKeywordBoxes.any { kwBox ->
                box.bounds.overlaps(kwBox.bounds) ||
                    box.bounds.distanceTo(kwBox.bounds) < GIFT_KEYWORD_MAX_DIST
            }
            val inlineSuperCue = superGiftInlineKeywords.any { kw -> box.text.contains(kw) }
            val inSuperSheetZone = box.bounds.centerY in SUPER_SHEET_MIN_Y..SUPER_SHEET_MAX_Y
            val isSuperGiftSheet = inSuperSheetZone && (hasSuperGiftSheet || inlineSuperCue)

            val inGiftBadgeZone = box.bounds.centerY in GIFT_BADGE_MIN_Y..GIFT_BADGE_MAX_Y &&
                box.bounds.centerX in 0f..GIFT_BADGE_MAX_X
            val matchesSavedRoi = savedRoi != null && savedRoi.isValid() &&
                (box.bounds.overlaps(savedRoi) || box.bounds.distanceTo(savedRoi) < 0.06f)
            val nearPromo = promoKeywordBoxes.any { pBox ->
                box.bounds.overlaps(pBox.bounds) ||
                    box.bounds.distanceTo(pBox.bounds) < PROMO_KEYWORD_MAX_DIST
            }
            val colorHint = badgeColorHints[box.bounds] ?: 0f

            for (token in tokens) {
                var score = token.baseConfidence
                if (isStatusBar) {
                    score = (score - 0.8f).coerceAtLeast(0.05f)
                } else {
                    if (nearGift) score += 0.22f
                    if (isSuperGiftSheet) score += 0.35f
                    if (inGiftBadgeZone) score += 0.10f
                    if (hasSuperGiftSheet && box.bounds.centerY < 0.35f) score -= 0.25f
                    if (matchesSavedRoi) score += 0.20f
                    if (colorHint > 0f) score += 0.06f * colorHint.coerceIn(0f, 1f)
                    if (nearPromo && !nearGift && !isSuperGiftSheet) score -= 0.25f
                }
                val finalScore = score.coerceIn(0f, 1f)
                rawCandidates += CountdownCandidate(
                    seconds = token.seconds,
                    rawText = token.rawText,
                    bounds = box.bounds.clamped(),
                    baseConfidence = token.baseConfidence,
                    score = finalScore,
                    nearGiftKeyword = nearGift || isSuperGiftSheet,
                    isStatusBar = isStatusBar,
                    isSuperGiftSheet = isSuperGiftSheet,
                )
            }
        }

        val filtered = rawCandidates.filter { includeStatusBar || !it.isStatusBar }

        // Deduplicate same-seconds candidates in the same area, preferring tighter bounds when scores tie
        val deduped = mutableListOf<CountdownCandidate>()
        val orderedForDedup = filtered.sortedWith(
            compareByDescending<CountdownCandidate> { it.isSuperGiftSheet }
                .thenByDescending { it.score }
                .thenBy { it.bounds.width },
        )
        for (candidate in orderedForDedup) {
            val duplicate = deduped.any { existing ->
                abs(existing.seconds - candidate.seconds) == 0 &&
                    (existing.bounds.overlaps(candidate.bounds) ||
                        existing.bounds.distanceTo(candidate.bounds) < 0.12f)
            }
            if (!duplicate) deduped += candidate
        }

        val sorted = deduped.sortedWith(
            compareByDescending<CountdownCandidate> { it.isSuperGiftSheet }
                .thenByDescending { it.score }
                .thenByDescending { it.nearGiftKeyword }
                .thenBy { it.seconds },
        )

        val best = sorted.firstOrNull()
        val hasConflict = if (sorted.size >= 2) {
            val first = sorted[0]
            val second = sorted[1]
            val superSheetResolves = first.isSuperGiftSheet && !second.isSuperGiftSheet
            val firstMatchesRoi = savedRoi != null && savedRoi.isValid() && first.bounds.overlaps(savedRoi)
            val secondMatchesRoi = savedRoi != null && savedRoi.isValid() && second.bounds.overlaps(savedRoi)
            val roiResolves = firstMatchesRoi && !secondMatchesRoi
            first.seconds != second.seconds &&
                (first.score - second.score) < CONFLICT_SCORE_DELTA &&
                !superSheetResolves &&
                !roiResolves
        } else {
            false
        }

        return CandidateAnalysis(
            candidates = sorted,
            best = best,
            hasConflict = hasConflict,
        )
    }
}
