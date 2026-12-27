package com.example.giftbag.data

object ShareLinkParser {
    private val urlRegex = Regex("""https?://[^\s\u4e00-\u9fff<>"{}|\\^`\[\]，。！？、；：（）【】《》]+""", RegexOption.IGNORE_CASE)
    private val bracketTitleRegex = Regex("""【([^】]{1,40})】""")
    private val trailingPunctuation = charArrayOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '\'', '"')

    fun extractUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val match = urlRegex.find(trimmed) ?: return null
        val cleaned = match.value.trimEnd(*trailingPunctuation)
        return if (cleaned.startsWith("http://", ignoreCase = true) || cleaned.startsWith("https://", ignoreCase = true)) {
            cleaned
        } else {
            null
        }
    }

    fun isValidUrl(url: String): Boolean {
        val candidate = url.trim()
        if (!candidate.startsWith("http://", ignoreCase = true) && !candidate.startsWith("https://", ignoreCase = true)) {
            return false
        }
        if (candidate.any(Char::isWhitespace)) return false
        val afterScheme = candidate.substringAfter("://")
        val host = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        return host.contains('.') && host.length >= 4
    }

    fun extractSuggestedName(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val bracketMatch = bracketTitleRegex.find(trimmed)
        if (bracketMatch != null) {
            val cleaned = bracketMatch.groupValues[1]
                .replace(Regex("""^\s*\d+[-–—\s]*"""), "")
                .replace("正在直播", "")
                .replace("抖音直播", "")
                .trim()
            if (cleaned.isNotBlank()) return cleaned
        }
        val quoteRegex = Regex("""["“]([^"”]{2,28})["”]""")
        val quoteMatch = quoteRegex.find(trimmed)
        if (quoteMatch != null) {
            val candidate = quoteMatch.groupValues[1].trim()
            if (candidate.isNotBlank()) return candidate
        }
        return null
    }
}
