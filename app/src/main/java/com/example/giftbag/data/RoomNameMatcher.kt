package com.example.giftbag.data

object RoomNameMatcher {
    private val trailingSymbols = charArrayOf('.', '…', '·', ' ', '　', '-', '—', '_', '|')
    private val whitespaceRegex = Regex("""\s+""")
    private val genericNames = setOf(
        "官方旗舰店", "品牌旗舰店", "旗舰店", "专卖店", "官方店", "官方自营",
        "抖音旗舰", "服务保障", "带货总榜", "官方", "直播间",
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

    fun isSameName(a: String, b: String): Boolean {
        val na = normalizeName(a)
        val nb = normalizeName(b)
        if (na.isBlank() || nb.isBlank()) return false
        if (na.contains("未命名") || nb.contains("未命名")) return false
        if (isGenericStoreSuffixOnly(na) || isGenericStoreSuffixOnly(nb)) return false
        if (na == nb) return true
        if (na.length >= 4 && nb.length >= 4 && (na.startsWith(nb) || nb.startsWith(na))) {
            return true
        }
        return false
    }

    fun findUniqueMatchingRoom(
        detectedHeaderName: String?,
        rooms: List<RoomWithEvent>,
    ): Room? {
        if (detectedHeaderName.isNullOrBlank() || rooms.isEmpty()) return null
        val detectedNorm = normalizeName(detectedHeaderName)
        if (detectedNorm.length < 3 ||
            detectedNorm.contains("当前") ||
            detectedNorm.contains("未命名") ||
            isGenericStoreSuffixOnly(detectedNorm)
        ) {
            return null
        }

        val exactMatches = rooms.filter { entry ->
            normalizeName(entry.room.name) == detectedNorm
        }
        if (exactMatches.size == 1) return exactMatches.first().room
        if (exactMatches.size > 1) return null

        if (detectedNorm.length < 4) return null
        val prefixMatches = rooms.filter { entry ->
            val existingNorm = normalizeName(entry.room.name)
            existingNorm.length >= 4 &&
                (existingNorm.startsWith(detectedNorm) || detectedNorm.startsWith(existingNorm))
        }
        return if (prefixMatches.size == 1) prefixMatches.first().room else null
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

    const val LINK_MAX_AGE_MS = 2L * 60L * 60L * 1000L
    const val RECENT_SESSION_GAP_MS = 25L * 60L * 1000L
}
