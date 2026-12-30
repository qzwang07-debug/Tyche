package com.example.giftbag.ocr

object CountdownParser {
    private const val MAX_SECONDS = 3599

    private val priceOrInvalidContextRegex = Regex("""[¥￥]\s*\d+|\d+\s*(?:元|折|人|万|w|W|%|件|份|个)|成功参与\s*[/|\\]""")

    // Clock patterns like 04:08, 13:31, O4:08, 0l:25, 02：35, 05 : 52 后开奖, 05 . 52 后开奖
    private val clockWithDrawRegex = Regex(
        """(?<![0-9A-Za-z])([0-9OoDQIl|ZBS]{1,2})\s*[:：;；.·]\s*([0-9OoDQIl|ZBS]{2})\s*(?:后开奖|后截止|开奖)""",
    )
    private val splitBoxDrawRegex = Regex(
        """(?<![0-9A-Za-z])([0-9OoDQIl|ZBS]{1,2})\s+([0-9OoDQIl|ZBS]{2})\s*(?:后开奖|后截止|开奖)""",
    )
    private val clockTokenRegex = Regex("""(?<![0-9A-Za-z])([0-9OoDQIl|ZBS]{1,2})\s*[:：;；]\s*([0-9OoDQIl|ZBS]{2})(?![0-9A-Za-z])""")

    // Numeric or Chinese "X分Y秒" / "X分Y"
    private val minSecNumericRegex = Regex("""(?<![0-9.])([0-9OoDQIl|ZBS]{1,2})\s*分\s*([0-9OoDQIl|ZBS]{1,2})\s*秒?""")
    private val minSecChineseRegex = Regex("""([零一二两三四五六七八九十]{1,3})\s*分\s*([零一二两三四五六七八九十]{1,3})\s*秒?""")

    // Numeric seconds: "25秒", "还剩25秒", "45s" (avoid stripping trailing 's' unit)
    private val secNumericRegex = Regex("""(?<![0-9.])(?:还?剩|倒计时|距开奖)?\s*([0-9OoDQIl|ZBS]{1,4})\s*(秒|s|S)(?![a-zA-Z0-9])""")
    private val secChineseRegex = Regex("""(?:还?剩|倒计时)?\s*([零一二两三四五六七八九十]{1,3})\s*秒""")

    // Whole minutes: "2分钟", "两分钟"
    private val minOnlyNumericRegex = Regex("""(?:还?剩|倒计时)?\s*([0-9OoDQIl|ZBS]{1,2})\s*分钟""")
    private val minOnlyChineseRegex = Regex("""(?:还?剩|倒计时)?\s*([零一二两三四五六七八九十]{1,3})\s*分钟""")

    fun parse(text: String): List<ParsedTimeToken> {
        if (text.isBlank()) return emptyList()
        val normalized = normalizeFullWidth(text)
        val tokens = mutableListOf<ParsedTimeToken>()

        val sanitized = priceOrInvalidContextRegex.replace(normalized) { match ->
            " ".repeat(match.value.length)
        }

        val consumedRanges = mutableListOf<IntRange>()

        // 0) Super gift sheet: "05 : 52 后开奖" (highest confidence)
        clockWithDrawRegex.findAll(sanitized).forEach { match ->
            parseMinSecMatch(match.groupValues[1], match.groupValues[2])?.let { total ->
                val hadOcrFix = match.groupValues[1] != ocrFixDigits(match.groupValues[1]) ||
                    match.groupValues[2] != ocrFixDigits(match.groupValues[2])
                tokens += ParsedTimeToken(total, match.value.trim(), if (hadOcrFix) 0.80f else 0.88f)
                consumedRanges += match.range
            }
        }

        // 0b) Split-box super gift sheet when colon was dropped: "05 52 后开奖"
        splitBoxDrawRegex.findAll(sanitized).forEach { match ->
            if (overlapsAny(match.range, consumedRanges)) return@forEach
            parseMinSecMatch(match.groupValues[1], match.groupValues[2])?.let { total ->
                val hadOcrFix = match.groupValues[1] != ocrFixDigits(match.groupValues[1]) ||
                    match.groupValues[2] != ocrFixDigits(match.groupValues[2])
                tokens += ParsedTimeToken(total, match.value.trim(), if (hadOcrFix) 0.78f else 0.86f)
                consumedRanges += match.range
            }
        }

        // 1) MM:SS
        clockTokenRegex.findAll(sanitized).forEach { match ->
            if (overlapsAny(match.range, consumedRanges)) return@forEach
            val rawMin = match.groupValues[1]
            val rawSec = match.groupValues[2]
            parseMinSecMatch(rawMin, rawSec)?.let { total ->
                val hadOcrFix = rawMin != ocrFixDigits(rawMin) || rawSec != ocrFixDigits(rawSec)
                val conf = if (hadOcrFix) 0.76f else 0.82f
                tokens += ParsedTimeToken(total, match.value.trim(), conf)
                consumedRanges += match.range
            }
        }

        // 2) X分Y秒 (numeric)
        minSecNumericRegex.findAll(sanitized).forEach { match ->
            if (overlapsAny(match.range, consumedRanges)) return@forEach
            val rawMin = match.groupValues[1]
            val rawSec = match.groupValues[2]
            parseMinSecMatch(rawMin, rawSec)?.let { total ->
                val hadOcrFix = rawMin != ocrFixDigits(rawMin) || rawSec != ocrFixDigits(rawSec)
                tokens += ParsedTimeToken(total, match.value.trim(), if (hadOcrFix) 0.74f else 0.80f)
                consumedRanges += match.range
            }
        }

        // 3) X分Y秒 (Chinese)
        minSecChineseRegex.findAll(sanitized).forEach { match ->
            if (overlapsAny(match.range, consumedRanges)) return@forEach
            val minutes = parseChineseNumber(match.groupValues[1]) ?: return@forEach
            val seconds = parseChineseNumber(match.groupValues[2]) ?: return@forEach
            if (minutes in 0..59 && seconds in 0..59) {
                val total = minutes * 60 + seconds
                if (total in 1..MAX_SECONDS) {
                    tokens += ParsedTimeToken(total, match.value.trim(), 0.74f)
                    consumedRanges += match.range
                }
            }
        }

        // 4) N秒 / Ns (numeric)
        secNumericRegex.findAll(sanitized).forEach { match ->
            if (overlapsAny(match.range, consumedRanges)) return@forEach
            val rawSec = match.groupValues[1]
            if (rawSec.none(Char::isDigit)) return@forEach
            val secStr = ocrFixDigits(rawSec) ?: return@forEach
            val seconds = secStr.toIntOrNull() ?: return@forEach
            if (seconds in 1..MAX_SECONDS) {
                val hasPrefix = match.value.contains("剩") || match.value.contains("倒计时")
                val hadOcrFix = rawSec != secStr
                val conf = when {
                    hadOcrFix -> 0.68f
                    hasPrefix -> 0.78f
                    else -> 0.72f
                }
                tokens += ParsedTimeToken(seconds, match.value.trim(), conf)
                consumedRanges += match.range
            }
        }

        // 5) N秒 (Chinese)
        secChineseRegex.findAll(sanitized).forEach { match ->
            if (overlapsAny(match.range, consumedRanges)) return@forEach
            val seconds = parseChineseNumber(match.groupValues[1]) ?: return@forEach
            if (seconds in 1..MAX_SECONDS) {
                tokens += ParsedTimeToken(seconds, match.value.trim(), 0.72f)
                consumedRanges += match.range
            }
        }

        // 6) N分钟 (numeric & Chinese)
        minOnlyNumericRegex.findAll(sanitized).forEach { match ->
            if (overlapsAny(match.range, consumedRanges)) return@forEach
            val rawMin = match.groupValues[1]
            if (rawMin.none(Char::isDigit)) return@forEach
            val minStr = ocrFixDigits(rawMin) ?: return@forEach
            val minutes = minStr.toIntOrNull() ?: return@forEach
            if (minutes in 1..59) {
                tokens += ParsedTimeToken(minutes * 60, match.value.trim(), 0.70f)
                consumedRanges += match.range
            }
        }
        minOnlyChineseRegex.findAll(sanitized).forEach { match ->
            if (overlapsAny(match.range, consumedRanges)) return@forEach
            val minutes = parseChineseNumber(match.groupValues[1]) ?: return@forEach
            if (minutes in 1..59) {
                tokens += ParsedTimeToken(minutes * 60, match.value.trim(), 0.68f)
                consumedRanges += match.range
            }
        }

        return tokens
            .groupBy { it.seconds }
            .map { (_, group) -> group.maxBy { it.baseConfidence } }
            .sortedByDescending { it.baseConfidence }
    }

    private fun parseMinSecMatch(rawMin: String, rawSec: String): Int? {
        if (rawMin.none(Char::isDigit) && rawSec.none(Char::isDigit)) return null
        val minDigits = ocrFixDigits(rawMin) ?: return null
        val secDigits = ocrFixDigits(rawSec) ?: return null
        val minutes = minDigits.toIntOrNull() ?: return null
        val seconds = secDigits.toIntOrNull() ?: return null
        if (minutes !in 0..59 || seconds !in 0..59) return null
        val total = minutes * 60 + seconds
        return total.takeIf { it in 1..MAX_SECONDS }
    }

    fun parseManualInput(input: String): Int? {
        val trimmed = normalizeFullWidth(input).trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.all(Char::isDigit)) {
            return trimmed.toIntOrNull()?.takeIf { it in 1..MAX_SECONDS }
        }
        val clock = Regex("""^(\d{1,2})\s*:\s*(\d{1,2})$""").matchEntire(trimmed)
        if (clock != null) {
            val m = clock.groupValues[1].toIntOrNull() ?: return null
            val s = clock.groupValues[2].toIntOrNull() ?: return null
            if (m in 0..59 && s in 0..59) {
                val total = m * 60 + s
                return total.takeIf { it in 1..MAX_SECONDS }
            }
            return null
        }
        return parse(trimmed).firstOrNull()?.seconds
    }

    fun parseChineseNumber(token: String): Int? {
        val cleaned = token.trim()
        if (cleaned.isEmpty()) return null
        val digitMap = mapOf(
            '零' to 0, '〇' to 0,
            '一' to 1,
            '二' to 2, '两' to 2, '兩' to 2,
            '三' to 3,
            '四' to 4,
            '五' to 5,
            '六' to 6,
            '七' to 7,
            '八' to 8,
            '九' to 9,
        )
        if (cleaned == "十") return 10
        if (!cleaned.contains('十')) {
            if (cleaned.length == 1) return digitMap[cleaned[0]]
            val digits = cleaned.map { digitMap[it] ?: return null }
            return digits.fold(0) { acc, d -> acc * 10 + d }.takeIf { it in 0..99 }
        }
        val parts = cleaned.split('十')
        if (parts.size != 2) return null
        val tens = when {
            parts[0].isEmpty() -> 1
            parts[0].length == 1 -> digitMap[parts[0][0]] ?: return null
            else -> return null
        }
        val ones = when {
            parts[1].isEmpty() -> 0
            parts[1].length == 1 -> digitMap[parts[1][0]] ?: return null
            else -> return null
        }
        return (tens * 10 + ones).takeIf { it in 0..99 }
    }

    private fun normalizeFullWidth(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '０'..'９' -> sb.append((ch.code - '０'.code + '0'.code).toChar())
                '：' -> sb.append(':')
                '；' -> sb.append(';')
                '　' -> sb.append(' ')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun ocrFixDigits(raw: String): String? {
        if (raw.isEmpty()) return null
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            val mapped = when (ch) {
                in '0'..'9' -> ch
                'O', 'o', 'D', 'Q' -> '0'
                'I', 'l', '|' -> '1'
                'Z' -> '2'
                'B' -> '8'
                'S' -> '5'
                else -> return null
            }
            sb.append(mapped)
        }
        return sb.toString()
    }

    private fun overlapsAny(range: IntRange, existing: List<IntRange>): Boolean {
        return existing.any { other -> range.first <= other.last && range.last >= other.first }
    }
}
