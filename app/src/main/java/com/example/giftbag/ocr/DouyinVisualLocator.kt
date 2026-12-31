package com.example.giftbag.ocr

import com.example.giftbag.data.NormalizedRect

object DouyinVisualLocator {
    private val headerIgnoreKeywords = listOf(
        "关注", "粉丝团", "抖音旗舰", "抖音商城", "服务保障", "人已买", "万人", "人搜过", "推荐榜", "带货总榜",
        "直播中", "老店", "好评率", "退货", "配件榜", "新品", "官方自营", "人气榜", "小时榜",
        "年终狂欢", "狂欢季", "新年焕新", "年货节", "双十二", "双11", "加购过", "纸品榜",
    )
    private val headerRankRegex = Regex("""第\s*\d+\s*名""")
    private val superGiftSheetKeywords = listOf(
        "超级福袋", "福袋奖品", "福袋任务", "完成任务",
    )
    private val taskCompletedKeywords = listOf(
        "任务已完成", "等待开奖", "请勿离开", "已成功参与", "参与成功", "已参与福袋", "等待主播开奖",
    )
    private val taskIncompleteCtaKeywords = listOf(
        "一键发表评论", "去完成", "未完成", "参与福袋", "立即参与", "一键加入粉丝团", "点击参与", "一键关注",
    )
    private val outerGiftBadgeKeywords = listOf(
        "超级福袋", "红包福袋", "福袋",
    )
    private val outerGiftBadgeRejectKeywords = listOf(
        "已开奖", "开奖中", "未中奖", "恭喜中奖", "中奖名单", "买福袋", "送福袋", "发福袋", "抢福袋攻略",
    )
    private val outerBadgeDateOrPromoKeywords = listOf(
        "月", "日", "开播", "预售", "限量", "免单", "元", "折", "券", "¥", "￥", "抢购", "秒杀",
    )
    private val prizeStopKeywords = listOf(
        "0元带走", "元带走", "参考价值", "免费购", "福袋任务", "任务已完成", "等待开奖",
        "一键发表评论", "加入直播粉丝团", "请勿离开",
    )
    private val prizeSkipKeywords = listOf(
        "成功参与", "后开奖", "福袋奖品", "超级福袋", "完成任务", "抽取奖品",
    )
    private val prizeCountOnlyRegex = Regex("""^共\s*\d+\s*份$""")
    private val prizePriceLineRegex = Regex("""^[¥￥$]\s*\d.*""")
    private val drawResultWinnerRegex = Regex("""等\s*\d+\s*人抽中""")
    private val drawResultModalContextKeywords = listOf(
        "未中奖", "好运在路上", "好运", "祝你一句祝福", "祝福",
        "超级福袋助手", "查看全部名单", "通知消息", "很遗憾", "抽中", "开奖",
    )
    private val winningClaimCtaKeywords = listOf(
        "立即领取", "去领取", "去填写地址", "填写收货地址", "填写地址", "查看奖品",
    )

    fun extractRoomName(boxes: List<OcrTextBox>): String? {
        val candidates = boxes.filter { box ->
            val t = box.text.trim()
            if (t.length < 2) return@filter false
            if (box.bounds.centerY !in 0.056f..0.108f) return@filter false
            if (box.bounds.left !in 0.10f..0.52f) return@filter false
            if (CountdownParser.parse(t).isNotEmpty()) return@filter false
            if (t.all { it.isDigit() || it == ':' || it == '：' || it == '.' }) return@filter false
            if (headerIgnoreKeywords.any { kw -> t.contains(kw) }) return@filter false
            if (headerRankRegex.containsMatchIn(t)) return@filter false
            true
        }
        if (candidates.isEmpty()) return null

        // Douyin's live streamer title ALWAYS starts right next to the top-left avatar
        // (left ~ 0.11..0.24, centerY ~ 0.060..0.095). Prioritizing this anchor prevents
        // studio background promo text ("年终狂欢季" at left ~ 0.38) from ever winning on Y.
        val primaryAnchors = candidates.filter { box ->
            box.bounds.left <= 0.25f && box.bounds.centerY <= 0.096f
        }
        val pool = primaryAnchors.ifEmpty {
            candidates.filter { it.bounds.left <= 0.28f }.ifEmpty { candidates }
        }
        val anchor = pool.minWithOrNull(
            compareBy<OcrTextBox> { it.bounds.left }
                .thenBy { it.bounds.top },
        ) ?: return null

        // Chain tightly-adjacent fragments on the exact same title row (e.g. "Walch" + "清可新3X香...")
        // while stopping immediately if the title already ends with "..." / "…" or exceeds the pill area.
        val rowFragments = mutableListOf(anchor)
        val sameRowRight = candidates
            .filter { other ->
                other !== anchor &&
                    other.bounds.left >= anchor.bounds.left &&
                    kotlin.math.abs(other.bounds.centerY - anchor.bounds.centerY) <=
                    maxOf(anchor.bounds.height, other.bounds.height, 0.012f) * 0.70f
            }
            .sortedBy { it.bounds.left }

        var curRight = anchor.bounds.right
        var endsWithEllipsis = hasTruncationEllipsis(anchor.text)
        for (frag in sameRowRight) {
            if (endsWithEllipsis) break
            val gap = frag.bounds.left - curRight
            if (gap in -0.02f..0.032f && frag.bounds.right <= 0.485f) {
                if (rowFragments.none { it.text.contains(frag.text.trim()) && it.bounds.overlaps(frag.bounds) }) {
                    rowFragments += frag
                    curRight = maxOf(curRight, frag.bounds.right)
                    if (hasTruncationEllipsis(frag.text)) {
                        endsWithEllipsis = true
                    }
                }
            }
        }

        val combined = rowFragments.joinToString("") { it.text.trim() }
            .replace(Regex("""\s+"""), "")
            .trimEnd('.', '…', '·')
            .trim()
        return combined.takeIf { it.length >= 2 }
    }

    private fun hasTruncationEllipsis(raw: String): Boolean {
        val t = raw.trim()
        return t.endsWith("…") || t.endsWith("..") || t.endsWith("···")
    }

    fun findCopyLinkBox(boxes: List<OcrTextBox>): NormalizedRect? {
        val merged = OcrLineMerger.mergeAdjacentBoxes(boxes)
        val inActionArea = merged.filter { box ->
            val t = box.text.trim()
            box.bounds.centerY in 0.62f..0.96f &&
                !t.contains("分享给") &&
                !t.contains("最近分享")
        }

        // Priority 1: Verified Douyin live action button 「分享链接」
        inActionArea.firstOrNull { it.text.contains("分享链接") }?.let {
            return it.bounds.clamped()
        }
        // Priority 2: Legacy / secondary dialog labels
        inActionArea.firstOrNull {
            it.text.contains("复制链接") || it.text.contains("复制口令")
        }?.let {
            return it.bounds.clamped()
        }

        // Priority 3: Adjacent split boxes ("分享" + "链接" or "复制" + "链接")
        val lowerRaw = boxes.filter { box ->
            val t = box.text.trim()
            box.bounds.centerY in 0.62f..0.96f &&
                !t.contains("分享给") &&
                !t.contains("最近分享")
        }
        val linkBox = lowerRaw.firstOrNull { it.text.contains("链接") } ?: return null
        val shareOrCopyBox = lowerRaw.firstOrNull {
            (it.text.trim() == "分享" || it.text.contains("复制")) &&
                it.bounds.distanceTo(linkBox.bounds) < 0.12f
        } ?: return null
        return NormalizedRect(
            left = minOf(shareOrCopyBox.bounds.left, linkBox.bounds.left),
            top = minOf(shareOrCopyBox.bounds.top, linkBox.bounds.top),
            right = maxOf(shareOrCopyBox.bounds.right, linkBox.bounds.right),
            bottom = maxOf(shareOrCopyBox.bounds.bottom, linkBox.bounds.bottom),
        ).clamped()
    }

    fun isSuperGiftSheetVisible(boxes: List<OcrTextBox>): Boolean {
        if (isDrawResultDialogBoxes(boxes)) return false
        return boxes.any { box ->
            box.bounds.centerY >= 0.46f &&
                !box.text.contains("超级福袋助手") &&
                superGiftSheetKeywords.any { kw -> box.text.contains(kw) }
        }
    }

    /** Matches physical-prize win claim CTAs so winning dialogs are never auto-clicked or navigated away. */
    fun isWinningClaimDialogText(raw: String?): Boolean {
        val compact = raw?.replace("\uFEFF", "")?.replace(Regex("""\s+"""), "")?.trim().orEmpty()
        if (compact.length !in 2..20) return false
        if (compact.contains(':') || compact.contains('：')) return false
        return winningClaimCtaKeywords.any { kw -> compact == kw || compact.contains(kw) }
    }

    fun isWinningClaimDialogBoxes(boxes: List<OcrTextBox>): Boolean {
        if (boxes.isEmpty()) return false
        return boxes.any { box ->
            box.bounds.centerY in 0.45f..0.80f &&
                box.bounds.centerX in 0.15f..0.85f &&
                isWinningClaimDialogText(box.text)
        }
    }

    /** Matches draw-result modal text (e.g. 「未中奖，好运在路上」「祝你一句祝福」「超级福袋助手」「等1人抽中」). */
    fun isDrawResultDialogText(raw: String?): Boolean {
        val compact = raw?.replace("\uFEFF", "")?.replace(Regex("""\s+"""), "")?.trim().orEmpty()
        if (compact.isEmpty() || compact.length > 48) return false
        if (compact.contains(':') || compact.contains('：')) return false
        return compact.contains("好运在路上") ||
            compact.contains("祝你一句祝福") ||
            compact.contains("超级福袋助手") ||
            compact.contains("查看全部名单") ||
            compact.contains("未中奖，") ||
            compact.contains("未中奖,") ||
            compact.contains("很遗憾未中奖") ||
            compact.contains("本轮未中奖") ||
            compact.contains("差一点就中") ||
            drawResultWinnerRegex.containsMatchIn(compact)
    }

    fun matchesDrawResultAckButtonLabel(raw: String?): Boolean {
        val compact = raw?.replace("\uFEFF", "")?.replace(Regex("""\s+"""), "")?.trim().orEmpty()
        if (compact.length !in 3..10) return false
        if (compact.contains(':') || compact.contains('：')) return false
        return compact == "我知道了" ||
            compact == "开心收下" ||
            compact == "开心收下我知道了" ||
            compact.contains("我知道了")
    }

    fun hasCenteredDrawAckButton(boxes: List<OcrTextBox>): Boolean {
        return boxes.any { box ->
            box.bounds.centerY in 0.45f..0.75f &&
                box.bounds.centerX in 0.20f..0.80f &&
                matchesDrawResultAckButtonLabel(box.text)
        }
    }

    fun hasDrawResultDialogHeaderHint(boxes: List<OcrTextBox>): Boolean {
        return boxes.any { box ->
            box.bounds.centerY in 0.18f..0.52f && run {
                val compact = box.text.replace("\uFEFF", "").replace(Regex("""\s+"""), "").trim()
                compact.length in 2..36 &&
                    !compact.contains(':') && !compact.contains('：') &&
                    (compact.contains("未中奖") ||
                        compact.contains("好运在路上") ||
                        compact.contains("祝你一句祝福") ||
                        compact.contains("很遗憾") ||
                        drawResultWinnerRegex.containsMatchIn(compact))
            }
        }
    }

    fun isDrawResultDialogBoxes(boxes: List<OcrTextBox>): Boolean {
        if (boxes.isEmpty()) return false
        if (isWinningClaimDialogBoxes(boxes)) return false
        if (boxes.any { box ->
                box.bounds.centerY in 0.20f..0.82f && isDrawResultDialogText(box.text)
            }
        ) {
            return true
        }
        if (!hasCenteredDrawAckButton(boxes)) return false
        return boxes.any { box ->
            box.bounds.centerY in 0.18f..0.76f && run {
                val compact = box.text.replace("\uFEFF", "").replace(Regex("""\s+"""), "").trim()
                !compact.contains(':') && !compact.contains('：') &&
                    (drawResultModalContextKeywords.any { kw -> compact.contains(kw) } ||
                        drawResultWinnerRegex.containsMatchIn(compact))
            }
        }
    }

    /**
     * Locates the clickable acknowledgment button ("我知道了" / "开心收下") on a confirmed
     * draw-result modal. If OCR confirmed the modal footer ("超级福袋助手" / "查看全部名单")
     * but missed the bright pill text, anchors directly above the footer onto the pill center.
     */
    fun findDrawResultDialogAckRect(boxes: List<OcrTextBox>): NormalizedRect? {
        if (!isDrawResultDialogBoxes(boxes)) return null
        val directAck = boxes.filter { box ->
            box.bounds.centerY in 0.45f..0.75f &&
                box.bounds.centerX in 0.20f..0.80f &&
                matchesDrawResultAckButtonLabel(box.text)
        }.minByOrNull { kotlin.math.abs(it.bounds.centerX - 0.5f) }
        if (directAck != null) return directAck.bounds.clamped()

        val footerBox = boxes.firstOrNull { box ->
            box.bounds.centerY in 0.58f..0.72f && run {
                val compact = box.text.replace("\uFEFF", "").replace(Regex("""\s+"""), "").trim()
                compact.contains("超级福袋助手") || compact.contains("查看全部名单")
            }
        }
        if (footerBox != null) {
            val cx = footerBox.bounds.centerX.coerceIn(0.42f, 0.58f)
            val cy = (footerBox.bounds.top - 0.042f).coerceIn(0.52f, 0.62f)
            return NormalizedRect(cx - 0.12f, cy - 0.02f, cx + 0.12f, cy + 0.02f).clamped()
        }
        return null
    }

    /**
     * Checks whether a single label (from Accessibility node or OCR box) indicates that
     * the user has completed the super gift-bag participation task and is waiting for draw.
     */
    fun matchesTaskCompletedLabel(raw: String?): Boolean {
        val compact = raw?.replace("\uFEFF", "")?.replace(Regex("""\s+"""), "")?.trim().orEmpty()
        if (compact.length !in 3..40) return false
        if (compact.contains("未完成") || compact.contains("去完成")) return false
        return taskCompletedKeywords.any { kw -> compact.contains(kw) }
    }

    private fun isSheetAreaBox(box: OcrTextBox): Boolean = box.bounds.centerY >= 0.46f

    /** Strong sheet completion header ("任务已完成" inside sheet zone), immune to weak bottom disclaimers. */
    internal fun hasStrongTaskCompletedHeader(boxes: List<OcrTextBox>): Boolean {
        val merged = OcrLineMerger.mergeAdjacentBoxes(boxes)
        return (boxes + merged).any { box ->
            if (!isSheetAreaBox(box)) return@any false
            val compact = box.text.replace("\uFEFF", "").replace(Regex("""\s+"""), "").trim()
            compact.contains("任务已完成") && !compact.contains("未完成") && !compact.contains("去完成")
        }
    }

    internal fun hasVisibleOneKeyCommentButton(boxes: List<OcrTextBox>): Boolean {
        return boxes.any { box ->
            box.bounds.centerY in 0.70f..0.98f &&
                box.bounds.centerX in 0.08f..0.92f &&
                matchesOneKeyCommentButtonLabel(box.text)
        }
    }

    fun isSuperGiftTaskCompleted(boxes: List<OcrTextBox>): Boolean {
        if (boxes.isEmpty()) return false
        val merged = OcrLineMerger.mergeAdjacentBoxes(boxes)
        val all = boxes + merged
        if (hasStrongTaskCompletedHeader(all)) return true
        // A still-visible 「一键发表评论」 CTA button means participation has NOT been submitted yet;
        // weak bottom disclaimer text ("请勿离开直播间...") must NOT override it.
        if (hasVisibleOneKeyCommentButton(all)) return false
        return all.any { box ->
            box.bounds.centerY >= 0.46f && matchesTaskCompletedLabel(box.text)
        }
    }

    /**
     * Checks whether the super gift sheet still displays an explicit uncompleted participation CTA
     * (e.g. "一键发表评论" / "参与福袋" / "去完成"). Intentionally excludes task-list descriptions like
     * "加入直播粉丝团" / "发送评论" which remain visible alongside "已达成" after completion.
     */
    fun isSuperGiftTaskIncomplete(boxes: List<OcrTextBox>): Boolean {
        if (boxes.isEmpty()) return false
        if (hasStrongTaskCompletedHeader(boxes)) return false
        if (hasVisibleOneKeyCommentButton(boxes)) return true
        val merged = OcrLineMerger.mergeAdjacentBoxes(boxes)
        return (boxes + merged).any { box ->
            if (box.bounds.centerY < 0.46f) return@any false
            val compact = box.text.replace("\uFEFF", "").replace(Regex("""\s+"""), "").trim()
            if (compact.isEmpty()) return@any false
            taskIncompleteCtaKeywords.any { kw -> compact.contains(kw) }
        } && !isSuperGiftTaskCompleted(boxes)
    }

    /**
     * Checks whether a label in the top-left live overlay zone identifies a fresh outer
     * gift-bag badge (excluding post-draw settlement / result banners).
     */
    fun matchesOuterGiftBadgeLabel(raw: String?): Boolean {
        val compact = raw?.replace("\uFEFF", "")?.replace(Regex("""\s+"""), "")?.trim().orEmpty()
        if (compact.length !in 2..24) return false
        if (outerGiftBadgeRejectKeywords.any { kw -> compact.contains(kw) }) return false
        return outerGiftBadgeKeywords.any { kw -> compact.contains(kw) }
    }

    /**
     * Excludes OCR boxes that overlap an app-owned floating overlay (such as the patrol capsule)
     * so our own countdown text can NEVER self-trigger gift-bag detection.
     */
    fun filterOutExcludedRect(
        boxes: List<OcrTextBox>,
        excludedRect: NormalizedRect?,
    ): List<OcrTextBox> {
        if (excludedRect == null || !excludedRect.isValid()) return boxes
        val padded = NormalizedRect(
            left = (excludedRect.left - 0.012f).coerceAtLeast(0f),
            top = (excludedRect.top - 0.012f).coerceAtLeast(0f),
            right = (excludedRect.right + 0.012f).coerceAtMost(1f),
            bottom = (excludedRect.bottom + 0.012f).coerceAtMost(1f),
        )
        return boxes.filterNot { box -> box.bounds.overlaps(padded) }
    }

    /**
     * Detects whether a fresh outer gift-bag badge is visible in Douyin's top-left live overlay
     * strip (`x <= 0.62`, `y in 0.105..0.36`). Rejects dying tails (`< 15s`), status bar clocks,
     * and room title banners.
     */
    fun detectOuterGiftBadgeOcr(
        boxes: List<OcrTextBox>,
        badgeColorHintProvider: ((NormalizedRect) -> Float)? = null,
    ): Boolean {
        if (boxes.isEmpty()) return false
        val badgeZoneBoxes = boxes.filter { box ->
            box.bounds.centerX <= 0.62f && box.bounds.centerY in 0.105f..0.36f
        }
        if (badgeZoneBoxes.isEmpty()) return false

        // Reject if settling/result text is shown in badge zone
        if (badgeZoneBoxes.any { box ->
                val compact = box.text.replace(Regex("""\s+"""), "")
                outerGiftBadgeRejectKeywords.any { kw -> compact.contains(kw) }
            }
        ) {
            return false
        }

        // Direct gift-bag text cue below streamer header row
        val hasGiftWord = badgeZoneBoxes.any { box ->
            box.bounds.centerY >= 0.112f && matchesOuterGiftBadgeLabel(box.text)
        }

        // Exclude studio date/promo signage (e.g. "11月23日 20:00", "限量1500张") from countdown scoring
        val candidateBoxes = badgeZoneBoxes.filterNot { box ->
            val compact = box.text.replace(Regex("""\s+"""), "")
            !matchesOuterGiftBadgeLabel(compact) &&
                outerBadgeDateOrPromoKeywords.any { kw -> compact.contains(kw) }
        }
        val colorHints = if (badgeColorHintProvider != null) {
            candidateBoxes.associate { it.bounds.clamped() to badgeColorHintProvider(it.bounds) }
        } else {
            emptyMap()
        }
        val analysis = CandidateScorer.analyze(
            boxes = candidateBoxes,
            badgeColorHints = colorHints,
        )
        val hasDyingCountdown = analysis.candidates.any { candidate ->
            !candidate.isStatusBar &&
                candidate.seconds < MIN_FRESH_OUTER_BADGE_SECONDS &&
                candidate.bounds.centerX <= 0.60f &&
                candidate.bounds.centerY in 0.105f..0.36f
        }

        // Inspect ALL fresh candidates so a studio timestamp can never shadow the real outer badge
        val hasValidFreshBadge = analysis.candidates.any { candidate ->
            if (candidate.isStatusBar ||
                candidate.seconds < MIN_FRESH_OUTER_BADGE_SECONDS ||
                candidate.bounds.centerX > 0.60f ||
                candidate.bounds.centerY !in 0.105f..0.36f ||
                candidate.score < 0.72f
            ) {
                return@any false
            }
            if (hasGiftWord || candidate.nearGiftKeyword) {
                true
            } else {
                val inCompactBadgeSlot = candidate.bounds.centerX <= 0.50f &&
                    candidate.bounds.centerY in 0.115f..0.30f &&
                    candidate.bounds.width <= 0.24f
                val colorHint = colorHints[candidate.bounds.clamped()]
                    ?: badgeColorHintProvider?.invoke(candidate.bounds)
                    ?: 0f
                inCompactBadgeSlot && colorHint >= MIN_OUTER_BADGE_COLOR_HINT
            }
        }
        if (hasValidFreshBadge) return true

        // If "超级福袋" explicitly appears in top-left outer badge zone (only when NO dying <15s tail is present)
        if (hasDyingCountdown) return false
        if (badgeZoneBoxes.any { box ->
                box.bounds.centerY >= 0.112f &&
                    box.text.replace(" ", "").contains("超级福袋")
            }
        ) {
            return true
        }

        // Douyin also renders a 「待参与」 pill on the bottom of a fresh outer gift icon WITHOUT
        // an MM:SS timer until participation/draw; accept it as a positive fresh-badge signal.
        return findPendingBadgeLabelBox(boxes, pinkHintProvider = null, badgeColorHintProvider = badgeColorHintProvider) != null
    }

    private fun findPendingBadgeLabelBox(
        boxes: List<OcrTextBox>,
        pinkHintProvider: ((NormalizedRect) -> Float)?,
        badgeColorHintProvider: ((NormalizedRect) -> Float)?,
    ): OcrTextBox? {
        return boxes.filter { box ->
            val compact = box.text.replace(" ", "")
            matchesPendingParticipationLabel(box.text) &&
                box.bounds.centerX in 0.02f..0.35f &&
                box.bounds.centerY in 0.115f..0.30f &&
                box.bounds.width in 0.03f..0.20f &&
                box.bounds.height <= 0.05f &&
                (badgeColorHintProvider == null ||
                    badgeColorHintProvider(box.bounds) >= MIN_OUTER_BADGE_COLOR_HINT)
        }.maxByOrNull { box -> pinkHintProvider?.invoke(box.bounds) ?: 0f }
    }

    fun matchesPendingParticipationLabel(raw: String?): Boolean {
        val compact = raw?.replace("\uFEFF", "")?.replace(Regex("""\s+"""), "")?.trim().orEmpty()
        if (compact.length !in 3..8 || !compact.contains("待参与")) return false
        return outerGiftBadgeRejectKeywords.none { kw -> compact.contains(kw) }
    }

    /** Exact outer pill shown when user has already joined this bag (「已参与」). */
    fun matchesParticipatedOuterPill(raw: String?): Boolean {
        val compact = raw?.replace("\uFEFF", "")?.replace(Regex("""\s+"""), "")?.trim().orEmpty()
        return compact == "已参与" || compact == "已参与抽奖"
    }

    /**
     * True when outer badge strip contains a 「已参与」 pill WITHOUT any unparticipated 「待参与」 pill.
     * If both appear (e.g. two badges side by side), conservatively returns false so 待参与 is not skipped.
     */
    fun isOuterBadgeAlreadyParticipatedOcr(boxes: List<OcrTextBox>): Boolean {
        if (boxes.isEmpty()) return false
        val hasParticipated = boxes.any { box ->
            box.bounds.centerX <= 0.40f && matchesParticipatedOuterPill(box.text)
        }
        if (!hasParticipated) return false
        return boxes.none { box -> matchesPendingParticipationLabel(box.text) }
    }

    const val MIN_FRESH_OUTER_BADGE_SECONDS = 15
    const val MIN_OUTER_BADGE_COLOR_HINT = 0.28f

    /** Matches the pink CTA button 「一键发表评论」 inside the Super Gift Bag sheet. */
    fun matchesOneKeyCommentButtonLabel(raw: String?): Boolean {
        val compact = raw?.replace("\uFEFF", "")?.replace(Regex("""\s+"""), "")?.trim().orEmpty()
        if (compact.length !in 5..24) return false
        return compact.contains("一键发表评论")
    }

    /**
     * Returns the button bounds for 「一键发表评论」 from OCR boxes when the sheet is NOT completed.
     * Button sits in the lower CTA area of the sheet; tapping text center hits the pink button center.
     */
    fun findOneKeyCommentButtonRect(boxes: List<OcrTextBox>): NormalizedRect? {
        if (boxes.isEmpty() || hasStrongTaskCompletedHeader(boxes)) return null
        return boxes.filter { box ->
            box.bounds.centerY in 0.70f..0.98f &&
                box.bounds.centerX in 0.12f..0.88f &&
                matchesOneKeyCommentButtonLabel(box.text)
        }.minWithOrNull(
            compareBy<OcrTextBox> { kotlin.math.abs(it.bounds.centerX - 0.5f) }
                .thenByDescending { it.bounds.width },
        )?.bounds?.clamped()
    }

    /**
     * Given OCR boxes in which [detectOuterGiftBadgeOcr] is positive, returns the tap point
     * on the outer gift-bag icon itself (just above its countdown text).
     */
    fun findOuterBadgeIconTapPoint(
        boxes: List<OcrTextBox>,
        pinkHintProvider: ((NormalizedRect) -> Float)? = null,
        badgeColorHintProvider: ((NormalizedRect) -> Float)? = null,
    ): Pair<Float, Float>? {
        if (!detectOuterGiftBadgeOcr(boxes, badgeColorHintProvider)) return null
        val badgeZoneBoxes = boxes.filter { box ->
            box.bounds.centerX <= 0.62f && box.bounds.centerY in 0.105f..0.36f
        }
        val candidateBoxes = badgeZoneBoxes.filterNot { box ->
            val compact = box.text.replace(Regex("""\s+"""), "")
            !matchesOuterGiftBadgeLabel(compact) &&
                outerBadgeDateOrPromoKeywords.any { kw -> compact.contains(kw) }
        }
        val colorHints = if (badgeColorHintProvider != null) {
            candidateBoxes.associate { it.bounds.clamped() to badgeColorHintProvider(it.bounds) }
        } else {
            emptyMap()
        }
        val analysis = CandidateScorer.analyze(boxes = candidateBoxes, badgeColorHints = colorHints)
        val hasGiftWord = badgeZoneBoxes.any { box ->
            box.bounds.centerY >= 0.112f && matchesOuterGiftBadgeLabel(box.text)
        }
        val eligible = analysis.candidates.filter { candidate ->
            if (candidate.isStatusBar ||
                candidate.seconds < MIN_FRESH_OUTER_BADGE_SECONDS ||
                candidate.bounds.centerX > 0.60f ||
                candidate.bounds.centerY !in 0.105f..0.36f ||
                candidate.bounds.width > 0.22f ||
                candidate.score < 0.72f
            ) {
                false
            } else if (hasGiftWord || candidate.nearGiftKeyword) {
                true
            } else {
                val inCompactBadgeSlot = candidate.bounds.centerX <= 0.50f &&
                    candidate.bounds.centerY in 0.115f..0.30f &&
                    candidate.bounds.width <= 0.24f
                val colorHint = colorHints[candidate.bounds.clamped()]
                    ?: badgeColorHintProvider?.invoke(candidate.bounds)
                    ?: 0f
                inCompactBadgeSlot && colorHint >= MIN_OUTER_BADGE_COLOR_HINT
            }
        }
        if (eligible.isEmpty()) {
            val pendingBox = findPendingBadgeLabelBox(boxes, pinkHintProvider, badgeColorHintProvider)
                ?: return null
            val tapX = pendingBox.bounds.centerX.coerceIn(0.02f, 0.35f)
            // Icon body sits directly above the bottom 「待参与」 pill
            val tapY = (pendingBox.bounds.top - pendingBox.bounds.height * 0.8f).coerceIn(0.11f, 0.28f)
            return tapX to tapY
        }
        val target = eligible.maxByOrNull { candidate ->
            val pinkHint = pinkHintProvider?.invoke(candidate.bounds) ?: 0f
            pinkHint * 1.6f + (if (candidate.nearGiftKeyword) 0.35f else 0f) + candidate.score * 0.25f
        } ?: return null

        // Countdown strip sits on the lower part of the bag graphic: tapping slightly above its
        // center lands on the icon body regardless of where the icon moved horizontally.
        val tapX = target.bounds.centerX.coerceIn(0.02f, 0.52f)
        val tapY = (target.bounds.centerY - target.bounds.height * 0.4f).coerceIn(0.115f, 0.30f)
        return tapX to tapY
    }

    /**
     * Extracts the clean gift-bag prize title from the cropped area below the
     * 「超级福袋」 countdown row (supports 1–2 wrapped lines, deduplicates overlapping
     * ML Kit line/element boxes, and stops before "0元带走" / "¥...").
     */
    fun extractGiftPrizeName(boxes: List<OcrTextBox>): String? {
        val valid = boxes.filter { it.text.isNotBlank() && it.bounds.isValid() }
        if (valid.isEmpty()) return null

        // Group into distinct visual rows (top-to-bottom)
        val rows = mutableListOf<MutableList<OcrTextBox>>()
        for (box in valid.sortedBy { it.bounds.centerY }) {
            val matchRow = rows.firstOrNull { row ->
                row.any { existing ->
                    val maxH = maxOf(existing.bounds.height, box.bounds.height).coerceAtLeast(0.008f)
                    kotlin.math.abs(existing.bounds.centerY - box.bounds.centerY) <= maxH * 0.65f
                }
            }
            if (matchRow != null) matchRow += box else rows += mutableListOf(box)
        }

        val sortedRowTexts = rows
            .sortedBy { row -> row.minOf { it.bounds.top } }
            .mapNotNull { row ->
                // Deduplicate overlapping fragments (e.g. ML Kit line + element on same span)
                val kept = mutableListOf<OcrTextBox>()
                for (box in row.sortedByDescending { it.text.trim().length }) {
                    val text = box.text.trim()
                    val overlapsLonger = kept.any { prev ->
                        prev.bounds.overlaps(box.bounds) &&
                            (prev.text.contains(text) || kotlin.math.abs(prev.bounds.centerX - box.bounds.centerX) < 0.04f)
                    }
                    if (!overlapsLonger) kept += box
                }
                val joinedRow = buildString {
                    for (box in kept.sortedBy { it.bounds.left }) {
                        val part = box.text.replace(Regex("""\s+"""), " ").trim()
                        if (part.isEmpty()) continue
                        if (isNotEmpty()) {
                            val prevChar = last()
                            val nextChar = part.first()
                            val needsSpace = prevChar.isLetterOrDigit() && nextChar.isLetterOrDigit() &&
                                prevChar.code < 128 && nextChar.code < 128
                            if (needsSpace) append(' ')
                        }
                        append(part)
                    }
                }.trim()
                joinedRow.takeIf { it.isNotEmpty() }
            }

        val titleLines = mutableListOf<String>()
        for (cleaned in sortedRowTexts) {
            val compact = cleaned.replace(" ", "")
            if (prizeStopKeywords.any { kw -> compact.contains(kw) }) break
            if (prizePriceLineRegex.matches(compact)) break
            if (prizeCountOnlyRegex.matches(compact)) continue
            if (prizeSkipKeywords.any { kw -> compact.contains(kw) }) continue
            if (compact.length < 2) continue
            if (compact.all { it.isDigit() || it == ':' || it == '：' || it == '.' || it == '/' }) continue

            titleLines += cleaned
            if (titleLines.size >= 2) break
        }

        if (titleLines.isEmpty()) return null
        val joined = titleLines.joinToString("")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
            .trimEnd('·', '.', '…')
            .trim()
        return joined.takeIf { it.length >= 2 }?.take(48)
    }
}
