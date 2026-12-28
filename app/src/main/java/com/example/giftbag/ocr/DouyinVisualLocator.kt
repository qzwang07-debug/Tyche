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
    private val prizeStopKeywords = listOf(
        "0元带走", "元带走", "参考价值", "免费购", "福袋任务", "任务已完成", "等待开奖",
        "一键发表评论", "加入直播粉丝团", "请勿离开",
    )
    private val prizeSkipKeywords = listOf(
        "成功参与", "后开奖", "福袋奖品", "超级福袋", "完成任务", "抽取奖品",
    )
    private val prizeCountOnlyRegex = Regex("""^共\s*\d+\s*份$""")
    private val prizePriceLineRegex = Regex("""^[¥￥$]\s*\d.*""")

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
        return boxes.any { box ->
            box.bounds.centerY >= 0.46f &&
                superGiftSheetKeywords.any { kw -> box.text.contains(kw) }
        }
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
