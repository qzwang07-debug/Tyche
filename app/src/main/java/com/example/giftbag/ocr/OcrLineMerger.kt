package com.example.giftbag.ocr

import com.example.giftbag.data.NormalizedRect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

object OcrLineMerger {
    private const val MIN_VERTICAL_OVERLAP_RATIO = 0.45f
    private const val MAX_CENTER_Y_FACTOR = 0.65f
    private const val MAX_HORIZONTAL_GAP = 0.09f

    fun mergeAdjacentBoxes(boxes: List<OcrTextBox>): List<OcrTextBox> {
        if (boxes.size <= 1) return boxes

        val validBoxes = boxes.filter { it.text.isNotBlank() && it.bounds.isValid() }
        val result = ArrayList<OcrTextBox>(validBoxes.size * 2)
        result += validBoxes

        // Group boxes into horizontal visual rows
        val rows = mutableListOf<MutableList<OcrTextBox>>()
        for (box in validBoxes.sortedBy { it.bounds.centerY }) {
            val matchingRow = rows.firstOrNull { row ->
                row.any { existing -> isSameRow(existing.bounds, box.bounds) }
            }
            if (matchingRow != null) {
                matchingRow += box
            } else {
                rows += mutableListOf(box)
            }
        }

        val seenMergedTexts = HashSet<String>()
        for (row in rows) {
            if (row.size < 2) continue
            val sorted = row.sortedBy { it.bounds.left }

            // Partition row into horizontally contiguous runs (gap <= MAX_HORIZONTAL_GAP)
            val runs = mutableListOf<MutableList<OcrTextBox>>()
            for (box in sorted) {
                val lastRun = runs.lastOrNull()
                if (lastRun != null) {
                    val prevRight = lastRun.maxOf { it.bounds.right }
                    val gap = box.bounds.left - prevRight
                    if (gap <= MAX_HORIZONTAL_GAP) {
                        lastRun += box
                        continue
                    }
                }
                runs += mutableListOf(box)
            }

            for (run in runs) {
                if (run.size < 2) continue
                // Deduplicate identical overlapping fragments inside the same run (e.g. element + line)
                val deduped = deduplicateOverlapping(run)
                if (deduped.size < 2) continue

                val fullText = deduped.joinToString(" ") { it.text.trim() }
                val fullBounds = unionBounds(deduped)
                val avgConf = deduped.map { it.confidence }.average().toFloat()
                val fullKey = "$fullText@${"%.2f".format(fullBounds.left)}:${"%.2f".format(fullBounds.top)}"
                if (seenMergedTexts.add(fullKey)) {
                    result += OcrTextBox(fullText, fullBounds, avgConf)
                }

                // Synthesize tight sliding windows (size 2..4) around numeric/colon/draw tokens
                // so the bounding box wraps "[05] : [52]" tightly instead of the whole row width
                for (start in deduped.indices) {
                    val maxLen = min(4, deduped.size - start)
                    for (len in 2..maxLen) {
                        val slice = deduped.subList(start, start + len)
                        if (!slice.any { looksTimeRelated(it.text) }) continue
                        val text = slice.joinToString(" ") { it.text.trim() }
                        val bounds = unionBounds(slice)
                        val key = "$text@${"%.2f".format(bounds.left)}:${"%.2f".format(bounds.top)}"
                        if (seenMergedTexts.add(key)) {
                            result += OcrTextBox(
                                text = text,
                                bounds = bounds,
                                confidence = slice.map { it.confidence }.average().toFloat(),
                            )
                        }
                    }
                }
            }
        }
        return result
    }

    private fun isSameRow(a: NormalizedRect, b: NormalizedRect): Boolean {
        val overlapTop = max(a.top, b.top)
        val overlapBottom = min(a.bottom, b.bottom)
        val overlapH = (overlapBottom - overlapTop).coerceAtLeast(0f)
        val minH = min(a.height, b.height).coerceAtLeast(0.001f)
        if (overlapH / minH >= MIN_VERTICAL_OVERLAP_RATIO) return true
        val maxH = max(a.height, b.height).coerceAtLeast(0.001f)
        return abs(a.centerY - b.centerY) <= maxH * MAX_CENTER_Y_FACTOR
    }

    private fun deduplicateOverlapping(run: List<OcrTextBox>): List<OcrTextBox> {
        val kept = mutableListOf<OcrTextBox>()
        for (box in run) {
            val existingIdx = kept.indexOfFirst { prev ->
                val textDup = prev.text.trim() == box.text.trim()
                val sameSpace = prev.bounds.overlaps(box.bounds) &&
                    abs(prev.bounds.centerX - box.bounds.centerX) < 0.02f
                val contained = (prev.text.contains(box.text.trim()) || box.text.contains(prev.text.trim())) &&
                    prev.bounds.overlaps(box.bounds)
                (textDup && sameSpace) || (contained && prev.bounds.width > box.bounds.width * 1.4f)
            }
            if (existingIdx < 0) {
                kept += box
            } else if (box.text.trim().length > kept[existingIdx].text.trim().length) {
                kept[existingIdx] = box
            }
        }
        return kept.sortedBy { it.bounds.left }
    }

    private fun unionBounds(items: List<OcrTextBox>): NormalizedRect {
        var l = 1f
        var t = 1f
        var r = 0f
        var b = 0f
        for (item in items) {
            l = min(l, item.bounds.left)
            t = min(t, item.bounds.top)
            r = max(r, item.bounds.right)
            b = max(b, item.bounds.bottom)
        }
        return NormalizedRect(l, t, r, b).clamped()
    }

    private fun looksTimeRelated(text: String): Boolean {
        val t = text.trim()
        return t.any(Char::isDigit) ||
            t.contains(':') ||
            t.contains('：') ||
            t.contains("开奖") ||
            t.contains("秒") ||
            t.contains("分") ||
            t.contains("截止")
    }
}
