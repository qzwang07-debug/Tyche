package com.example.giftbag.data

import com.example.giftbag.ui.screens.QueueDisplayItem

object RoomSearchMatcher {
    fun matchRank(room: Room, rawQuery: String): Int? {
        val query = rawQuery.trim()
        if (query.isEmpty()) return 0

        val lowerQuery = query.lowercase()
        val nameLower = room.name.lowercase()
        val prizeLower = room.lastPrizeName.orEmpty().lowercase()
        val urlLower = room.url.lowercase()

        // Rank 0: direct contiguous substring match on room name
        if (nameLower.contains(lowerQuery)) return 0

        // Rank 1: direct substring match on last prize name OR all whitespace-separated tokens match
        if (prizeLower.isNotEmpty() && prizeLower.contains(lowerQuery)) return 1
        val tokens = lowerQuery.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.size >= 2 && tokens.all { nameLower.contains(it) || prizeLower.contains(it) || urlLower.contains(it) }) {
            return 1
        }

        // Rank 2: ordered character subsequence match on whitespace-stripped room name or prize
        val compactQuery = lowerQuery.filterNot { it.isWhitespace() }
        val compactName = nameLower.filterNot { it.isWhitespace() }
        val compactPrize = prizeLower.filterNot { it.isWhitespace() }
        if (compactQuery.isNotEmpty() && (isSubsequence(compactQuery, compactName) || isSubsequence(compactQuery, compactPrize))) {
            return 2
        }

        // Rank 3: direct substring match on URL
        if (urlLower.contains(lowerQuery)) return 3

        return null
    }

    fun filterAndRank(items: List<QueueDisplayItem>, rawQuery: String): List<QueueDisplayItem> {
        if (rawQuery.isBlank()) return items
        return items
            .mapIndexedNotNull { index, item ->
                val rank = matchRank(item.entry.room, rawQuery) ?: return@mapIndexedNotNull null
                Triple(rank, index, item)
            }
            .sortedWith(compareBy<Triple<Int, Int, QueueDisplayItem>> { it.first }.thenBy { it.second })
            .map { it.third }
    }

    private fun isSubsequence(needle: String, haystack: String): Boolean {
        var ni = 0
        var hi = 0
        while (ni < needle.length && hi < haystack.length) {
            if (needle[ni] == haystack[hi]) ni++
            hi++
        }
        return ni == needle.length
    }
}
