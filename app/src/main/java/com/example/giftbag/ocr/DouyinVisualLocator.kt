package com.example.giftbag.ocr

import com.example.giftbag.data.NormalizedRect

object DouyinVisualLocator {
    private val headerIgnoreKeywords = listOf(
        "关注", "粉丝团", "抖音旗舰", "服务保障", "人已买", "万人", "推荐榜", "带货总榜",
        "直播中", "老店", "好评率", "退货", "配件榜", "新品", "官方自营",
    )
    private val superGiftSheetKeywords = listOf(
        "超级福袋", "福袋奖品", "福袋任务", "完成任务",
    )

    fun extractRoomName(boxes: List<OcrTextBox>): String? {
        val candidates = boxes.filter { box ->
            val t = box.text.trim()
            if (t.length < 2) return@filter false
            if (box.bounds.centerY !in 0.055f..0.115f) return@filter false
            if (box.bounds.left !in 0.10f..0.62f) return@filter false
            if (CountdownParser.parse(t).isNotEmpty()) return@filter false
            if (t.all { it.isDigit() || it == ':' || it == '：' || it == '.' }) return@filter false
            if (headerIgnoreKeywords.any { kw -> t.contains(kw) }) return@filter false
            true
        }
        val best = candidates.minWithOrNull(
            compareBy<OcrTextBox> { it.bounds.top }
                .thenBy { it.bounds.left },
        ) ?: return null

        val cleaned = best.text
            .trim()
            .trimEnd('.', '…', '·')
            .trim()
        return cleaned.takeIf { it.length >= 2 }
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
}
