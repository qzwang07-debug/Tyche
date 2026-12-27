package com.example.giftbag.data

enum class ClipboardGuardDecision {
    ACCEPT,
    WAIT_FOR_VALID_URL,
    REJECT_STALE_TIMESTAMP,
    REJECT_ROOM_MISMATCH,
}

data class ClipboardGuardResult(
    val decision: ClipboardGuardDecision,
    val conflictingRoomName: String? = null,
)

/**
 * Pure validation guard for clipboard reads during quick capture.
 *
 * Prevents an old/stale clipboard entry from a previously captured live room
 * (e.g. FlyDiGi) from ever being attached to the countdown of the current live room
 * (e.g. Betop) when auto-fetching a share link takes longer than expected or misses.
 */
object ClipboardGuard {
    const val TIMESTAMP_JITTER_MS = 300L

    fun evaluate(
        fromAutoFetch: Boolean,
        minClipTimestamp: Long,
        clipTimestamp: Long,
        extractedUrl: String?,
        suggestedName: String?,
        detectedRoomName: String?,
        existingRoomForUrl: Room?,
    ): ClipboardGuardResult {
        if (extractedUrl.isNullOrBlank() || !ShareLinkParser.isValidUrl(extractedUrl)) {
            return ClipboardGuardResult(ClipboardGuardDecision.WAIT_FOR_VALID_URL)
        }

        if (!fromAutoFetch) {
            return ClipboardGuardResult(ClipboardGuardDecision.ACCEPT)
        }

        // 1. Strict timestamp freshness check: NEVER fall back to accepting a clip
        //    written before we tapped 「分享链接」.
        if (minClipTimestamp > 0L && clipTimestamp > 0L && clipTimestamp < minClipTimestamp - TIMESTAMP_JITTER_MS) {
            return ClipboardGuardResult(
                decision = ClipboardGuardDecision.REJECT_STALE_TIMESTAMP,
                conflictingRoomName = suggestedName ?: existingRoomForUrl?.name,
            )
        }

        // 2. Belt-and-suspenders check: if the clipboard URL already belongs to an existing
        //    room in the DB AND we have a concrete detected live-room header that clearly
        //    contradicts both the clipboard title and that existing room's name, reject it
        //    rather than overwriting another room's countdown.
        if (existingRoomForUrl != null && isConcreteDetectedName(detectedRoomName)) {
            val candidateClipName = suggestedName?.takeIf { it.isNotBlank() } ?: existingRoomForUrl.name
            val matchesExisting = RoomNameMatcher.isSameName(detectedRoomName!!, existingRoomForUrl.name) ||
                RoomNameMatcher.isSameName(detectedRoomName, candidateClipName) ||
                hasSignificantOverlap(detectedRoomName, existingRoomForUrl.name) ||
                hasSignificantOverlap(detectedRoomName, candidateClipName)
            if (!matchesExisting) {
                return ClipboardGuardResult(
                    decision = ClipboardGuardDecision.REJECT_ROOM_MISMATCH,
                    conflictingRoomName = existingRoomForUrl.name,
                )
            }
        }

        return ClipboardGuardResult(ClipboardGuardDecision.ACCEPT)
    }

    private fun isConcreteDetectedName(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val norm = RoomNameMatcher.normalizeName(raw)
        if (norm.length < 3) return false
        if (norm.contains("当前") || norm.contains("未命名")) return false
        if (RoomNameMatcher.isGenericStoreSuffixOnly(norm)) return false
        return true
    }

    /**
     * Checks whether two room names share at least 2 consecutive non-generic brand characters
     * (handles cases where the live header omits an English prefix like "FlyDiGi" or truncates
     * slightly differently from the share text).
     */
    internal fun hasSignificantOverlap(a: String, b: String): Boolean {
        val na = stripGenericSuffixes(RoomNameMatcher.normalizeName(a))
        val nb = stripGenericSuffixes(RoomNameMatcher.normalizeName(b))
        if (na.length < 2 || nb.length < 2) return false
        if (na.contains(nb) || nb.contains(na)) return true
        for (i in 0..na.length - 2) {
            val bigram = na.substring(i, i + 2)
            if (nb.contains(bigram)) return true
        }
        return false
    }

    private fun stripGenericSuffixes(norm: String): String {
        var s = norm
        val suffixes = listOf(
            "官方旗舰店", "品牌旗舰店", "官方自营店", "官方授权店", "授权直播间",
            "旗舰店", "专卖店", "官方店", "自营店", "专营店", "官方", "授权", "精选", "优选",
        )
        var changed = true
        while (changed) {
            changed = false
            for (suffix in suffixes) {
                if (s.endsWith(suffix) && s.length > suffix.length + 1) {
                    s = s.removeSuffix(suffix)
                    changed = true
                }
            }
        }
        return s
    }
}
