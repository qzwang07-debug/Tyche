package com.example.giftbag.data

object RoomNameMatcher {
    private val trailingSymbols = charArrayOf('.', '…', '·', ' ', '　', '-', '—', '_', '|')
    private val whitespaceRegex = Regex("""\s+""")
    private val genericNames = setOf(
        "官方旗舰店", "品牌旗舰店", "旗舰店", "专卖店", "官方店", "官方自营",
        "抖音旗舰", "服务保障", "带货总榜", "官方", "直播间",
    )
    private val genericTrailingSuffixes = listOf(
        "官方旗舰店", "品牌旗舰店", "官方自营店", "官方授权店", "官方直营店",
        "旗舰店", "专卖店", "官方店", "自营店", "专营店", "旗舰", "官方", "自营", "授权", "直营", "精选", "优选", "直播",
    )

    fun isGenericStoreSuffixOnly(normalized: String): Boolean = normalized in genericNames

    fun normalizeName(raw: String): String {
        var s = raw.trim().trimEnd(*trailingSymbols)
        s = s.replace(whitespaceRegex, "")
        while (s.endsWith("直播间") && s.length > 3) {
            s = s.removeSuffix("直播间").trimEnd(*trailingSymbols)
        }
        while (s.endsWith("的直播") && s.length > 3) {
            s = s.removeSuffix("的直播").trimEnd(*trailingSymbols)
        }
        return s.lowercase()
    }

    /**
     * Strict normalized full-name equality used for database deduplication.
     *
     * Share links always carry the streamer's complete full name (never "..." truncated),
     * so we intentionally DO NOT merge via prefix (`startsWith`) — otherwise distinct
     * matrix accounts like "超能官方旗舰店" and "超能官方旗舰店2号" would overwrite each other.
     */
    fun isSameName(a: String, b: String): Boolean {
        val na = normalizeName(a)
        val nb = normalizeName(b)
        if (na.isBlank() || nb.isBlank()) return false
        if (na.contains("未命名") || nb.contains("未命名")) return false
        if (isGenericStoreSuffixOnly(na) || isGenericStoreSuffixOnly(nb)) return false
        return na == nb
    }

    /**
     * Computes how many distinctive (non-generic brand/category) characters remain
     * after stripping common e-commerce suffixes like "官方", "旗舰店", "自营".
     * Used to guard truncated header prefix matching against matrix-account collisions
     * (e.g. "超能官方..." -> only "超能" = 2 chars -> too ambiguous;
     *       "ATK游戏键盘官方..." -> "atk游戏键盘" = 7 chars -> distinctive enough).
     */
    internal fun distinctivePrefixLength(normalized: String): Int {
        var s = normalized
        var changed = true
        while (changed) {
            changed = false
            for (suffix in genericTrailingSuffixes) {
                if (s.endsWith(suffix) && s.length > suffix.length) {
                    s = s.removeSuffix(suffix)
                    changed = true
                }
            }
        }
        return s.length
    }

    fun findUniqueMatchingRoom(
        detectedHeaderName: String?,
        rooms: List<RoomWithEvent>,
    ): Room? {
        if (detectedHeaderName.isNullOrBlank() || rooms.isEmpty()) return null
        val detectedNorm = normalizeName(detectedHeaderName)
        if (detectedNorm.length < 2 ||
            detectedNorm.contains("当前") ||
            detectedNorm.contains("未命名") ||
            isGenericStoreSuffixOnly(detectedNorm)
        ) {
            return null
        }

        // 1. Exact full-name match (untruncated header) -> always safe to skip Share
        val exactMatches = rooms.filter { entry ->
            normalizeName(entry.room.name) == detectedNorm
        }
        if (exactMatches.size == 1) return exactMatches.first().room
        if (exactMatches.size > 1) return null

        // 2. Truncated header prefix match (Option 1 matrix-account guard):
        //    Require >= 5 distinctive non-generic characters AND a unique match in DB.
        //    Short generic prefixes like "超能官方..." ("超能" = 2 chars) fall through
        //    to share-link fetch so sibling matrix accounts never collide.
        if (distinctivePrefixLength(detectedNorm) < MIN_DISTINCTIVE_PREFIX_LEN) return null
        val prefixMatches = rooms.filter { entry ->
            val existingNorm = normalizeName(entry.room.name)
            existingNorm.length >= detectedNorm.length && existingNorm.startsWith(detectedNorm)
        }
        if (prefixMatches.size == 1) return prefixMatches.first().room
        if (prefixMatches.size > 1) return null

        // 3. Bounded OCR-typo tolerance on long distinctive headers (>= 6 chars, >= 5 distinctive):
        //    Handles 1 single-char OCR slip over busy video backdrops (e.g. "Wa1ch清可新3X香" or
        //    "Walch清可新3X看") only when the fuzzy match is strictly unique in DB.
        if (detectedNorm.length >= 6) {
            val maxEdits = if (detectedNorm.length >= 10) 2 else 1
            val fuzzyMatches = rooms.filter { entry ->
                val existingNorm = normalizeName(entry.room.name)
                if (existingNorm.length < detectedNorm.length - 1) return@filter false
                val comparedPrefix = existingNorm.take(detectedNorm.length)
                levenshteinDistance(detectedNorm, comparedPrefix) <= maxEdits
            }
            if (fuzzyMatches.size == 1) return fuzzyMatches.first().room
        }
        return null
    }

    private fun levenshteinDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = minOf(
                    prev[j] + 1,
                    curr[j - 1] + 1,
                    prev[j - 1] + cost,
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }

    /**
     * Returns an existing room whose saved Douyin live URL is still fresh enough to reuse
     * without re-tapping Share.
     *
     * Douyin live share links bind to a single broadcast session and go permanently dead once
     * the streamer ends that broadcast. Therefore we ONLY skip Share when:
     *  1) Room name matches uniquely and saved URL is valid;
     *  2) The URL was NOT invalidated (updatedAt > 0) and is <= [LINK_MAX_AGE_MS] (2h) old;
     *  3) The room either still has an active countdown OR its last gift bag finished within
     *     [RECENT_SESSION_GAP_MS] (25m), indicating the user is farming the same live session.
     *
     * Otherwise returns null so capture fetches a fresh share link and overwrites the stale URL.
     */
    fun findReusableLiveRoom(
        detectedHeaderName: String?,
        rooms: List<RoomWithEvent>,
        nowWall: Long,
        nowElapsed: Long,
    ): Room? {
        val matched = findUniqueMatchingRoom(detectedHeaderName, rooms) ?: return null
        if (!ShareLinkParser.isValidUrl(matched.url)) return null
        val entry = rooms.firstOrNull { it.room.id == matched.id } ?: return null

        // Link explicitly invalidated (e.g. detected 「直播已结束」) or never timestamped
        if (matched.linkExpired) return null
        val linkUpdatedAt = matched.linkUpdatedAt.takeIf { it > 0L } ?: matched.updatedAt
        if (linkUpdatedAt <= 0L) return null
        if (nowWall - linkUpdatedAt > LINK_MAX_AGE_MS) return null

        val event = entry.event
        if (event != null) {
            if ((event.status == EventStatus.SCHEDULED || event.status == EventStatus.RELAY_PENDING) &&
                event.remainingMillisAt(nowElapsed, nowWall) > 0L
            ) {
                return matched
            }
            val lastAnchorWall = maxOf(event.triggerAt, event.observedAt)
            if (lastAnchorWall > 0L && nowWall - lastAnchorWall <= RECENT_SESSION_GAP_MS) {
                return matched
            }
            return null
        }

        // Room with no recorded event yet: only reuse if its link was just saved in this session
        return if (nowWall - linkUpdatedAt <= RECENT_SESSION_GAP_MS) matched else null
    }

    const val MIN_DISTINCTIVE_PREFIX_LEN = 5
    const val LINK_MAX_AGE_MS = 6L * 60L * 60L * 1000L
    const val RECENT_SESSION_GAP_MS = 60L * 60L * 1000L
}
