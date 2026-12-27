package com.example.giftbag.data

import com.example.giftbag.ui.screens.QueueDisplayItem
import com.example.giftbag.ui.screens.QueueRowState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoomSearchMatcherTest {
    private fun item(id: Long, name: String, url: String = "https://v.douyin.com/$id/"): QueueDisplayItem {
        val room = Room(id = id, name = name, url = url)
        return QueueDisplayItem(
            entry = RoomWithEvent(room = room, event = null),
            rowState = QueueRowState.ACTIVE_SCHEDULED,
            remainingMillis = id * 60_000L,
            progress = 0.5f,
            effectiveLeadSeconds = 5,
        )
    }

    @Test
    fun matchesChineseSubsequenceFuzzy() {
        val atk = Room(id = 1L, name = "ATK游戏键盘官方直播间", url = "https://v.douyin.com/abc/")
        assertEquals(2, RoomSearchMatcher.matchRank(atk, "游戏官"))
        assertEquals(0, RoomSearchMatcher.matchRank(atk, "游戏键盘"))
        assertEquals(0, RoomSearchMatcher.matchRank(atk, "atk"))
    }

    @Test
    fun matchesMultiTokenAndUrl() {
        val room = Room(id = 1L, name = "ATK游戏键盘官方直播间", url = "https://v.douyin.com/xyz999/")
        assertEquals(1, RoomSearchMatcher.matchRank(room, "atk 官方"))
        assertEquals(3, RoomSearchMatcher.matchRank(room, "xyz999"))
        assertNull(RoomSearchMatcher.matchRank(room, "数码手机"))
    }

    @Test
    fun filterAndRankPreservesQueueOrderWithinSameTier() {
        val list = listOf(
            item(1L, "键盘官方一号店"),
            item(2L, "ATK游戏键盘官方直播间"),
            item(3L, "数码旗舰", url = "https://v.douyin.com/atk/"),
            item(4L, "ATK官方二号"),
        )
        val result = RoomSearchMatcher.filterAndRank(list, "atk")
        assertEquals(listOf(2L, 4L, 3L), result.map { it.entry.room.id })
    }
}
