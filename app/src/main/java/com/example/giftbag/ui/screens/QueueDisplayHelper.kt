package com.example.giftbag.ui.screens

import androidx.compose.runtime.Immutable
import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.RoomWithEvent
import java.util.Calendar
import java.util.TimeZone

enum class QueueRowState {
    ACTIVE_SCHEDULED,
    PAUSED,
    ENDED,
    LINK_EXPIRED,
    DISABLED,
    IDLE,
}

@Immutable
data class QueueDisplayItem(
    val entry: RoomWithEvent,
    val rowState: QueueRowState,
    val remainingMillis: Long,
    val progress: Float,
    val effectiveLeadSeconds: Int,
    val activityWallMillis: Long = 0L,
)

@Immutable
data class QueueSection(
    val key: String,
    val title: String,
    val isActiveGroup: Boolean,
    val items: List<QueueDisplayItem>,
)

@Immutable
sealed interface MonitorFlatItem {
    val key: String
    val contentType: String

    @Immutable
    data class SectionHeader(
        val sectionKey: String,
        val title: String,
        val isFirstSection: Boolean,
    ) : MonitorFlatItem {
        override val key: String get() = "hdr_$sectionKey"
        override val contentType: String get() = "section_header"
    }

    @Immutable
    data class RoomRow(
        val item: QueueDisplayItem,
        val isFirstInGroup: Boolean,
        val isLastInGroup: Boolean,
    ) : MonitorFlatItem {
        override val key: String get() = "room_${item.entry.room.id}"
        override val contentType: String get() = "room_row"
    }
}

object QueueDisplayHelper {
    private val weekdayNames = arrayOf("周日", "周一", "周二", "周三", "周四", "周五", "周六")

    fun buildSortedItems(
        rooms: List<RoomWithEvent>,
        defaultLeadSeconds: Int,
        allPaused: Boolean,
        nowElapsed: Long,
        nowWall: Long,
    ): List<QueueDisplayItem> {
        val items = rooms.map { entry ->
            val room = entry.room
            val event = entry.event
            val lead = room.effectiveLeadSeconds(defaultLeadSeconds)
            val activityWall = resolveActivityWallMillis(entry)

            if (!room.enabled) {
                return@map QueueDisplayItem(entry, QueueRowState.DISABLED, 0L, 0f, lead, activityWall)
            }
            if (room.linkExpired) {
                return@map QueueDisplayItem(entry, QueueRowState.LINK_EXPIRED, 0L, 0f, lead, activityWall)
            }
            if (event == null) {
                return@map QueueDisplayItem(entry, QueueRowState.IDLE, 0L, 0f, lead, activityWall)
            }
            when (event.status) {
                EventStatus.SCHEDULED,
                EventStatus.RELAY_PENDING,
                -> {
                    val remaining = event.remainingMillisAt(nowElapsed, nowWall).coerceAtLeast(0L)
                    if (remaining <= 0L) {
                        QueueDisplayItem(entry, QueueRowState.ENDED, 0L, 0f, lead, activityWall)
                    } else if (allPaused) {
                        val total = (event.remainingSeconds.coerceAtLeast(1) * 1000L).toFloat()
                        QueueDisplayItem(
                            entry = entry,
                            rowState = QueueRowState.PAUSED,
                            remainingMillis = remaining,
                            progress = (remaining / total).coerceIn(0f, 1f),
                            effectiveLeadSeconds = lead,
                            activityWallMillis = activityWall,
                        )
                    } else {
                        val total = (event.remainingSeconds.coerceAtLeast(1) * 1000L).toFloat()
                        QueueDisplayItem(
                            entry = entry,
                            rowState = QueueRowState.ACTIVE_SCHEDULED,
                            remainingMillis = remaining,
                            progress = (remaining / total).coerceIn(0f, 1f),
                            effectiveLeadSeconds = lead,
                            activityWallMillis = activityWall,
                        )
                    }
                }
                EventStatus.TRIGGERED,
                EventStatus.CONFIRMED,
                EventStatus.EXPIRED,
                -> QueueDisplayItem(entry, QueueRowState.ENDED, 0L, 0f, lead, activityWall)
                EventStatus.CANCELLED,
                EventStatus.NEEDS_CONFIRMATION,
                -> QueueDisplayItem(entry, QueueRowState.IDLE, 0L, 0f, lead, activityWall)
            }
        }

        // Active countdowns first (fastest remaining time first);
        // all non-countdown rooms purely newest captured first (descending activityWallMillis).
        return items.sortedWith(
            compareBy<QueueDisplayItem> { if (isActiveCountdown(it.rowState)) 0 else 1 }
                .thenBy { if (isActiveCountdown(it.rowState)) it.remainingMillis else 0L }
                .thenByDescending { if (isActiveCountdown(it.rowState)) 0L else it.activityWallMillis }
                .thenByDescending { it.entry.room.id },
        )
    }

    /**
     * Groups sorted queue items into:
     * 1) A dedicated top "倒计时中" group (fastest countdown first), if any active rooms exist.
     * 2) Date-based groups for all non-countdown rooms (newest captured first within each day):
     *    - Today -> "今天"
     *    - Yesterday -> "昨天"
     *    - Earlier within the same Monday–Sunday week -> "周一".."周日"
     *    - Earlier within the same year -> "MM-DD"
     *    - Previous years -> "YYYY-MM-DD"
     */
    fun buildGroupedSections(
        sortedItems: List<QueueDisplayItem>,
        nowWall: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): List<QueueSection> {
        if (sortedItems.isEmpty()) return emptyList()
        val sections = mutableListOf<QueueSection>()

        val activeItems = sortedItems.filter { isActiveCountdown(it.rowState) }
        if (activeItems.isNotEmpty()) {
            sections += QueueSection(
                key = "active",
                title = "倒计时中",
                isActiveGroup = true,
                items = activeItems,
            )
        }

        val inactiveItems = sortedItems.filterNot { isActiveCountdown(it.rowState) }
        if (inactiveItems.isNotEmpty()) {
            val nowCal = startOfDayCalendar(nowWall, timeZone)
            val nowDayStartMs = nowCal.timeInMillis
            val nowYear = nowCal.get(Calendar.YEAR)
            val nowMondayMs = mondayStartMillis(nowCal, timeZone)
            val reusableCal = Calendar.getInstance(timeZone)

            val grouped = LinkedHashMap<String, Pair<String, MutableList<QueueDisplayItem>>>()
            for (item in inactiveItems) {
                val (dayKey, label) = formatDateGroupFast(
                    timestampWall = item.activityWallMillis,
                    nowDayStartMs = nowDayStartMs,
                    nowYear = nowYear,
                    nowMondayMs = nowMondayMs,
                    reusableCal = reusableCal,
                )
                val bucket = grouped.getOrPut(dayKey) { label to mutableListOf() }
                bucket.second += item
            }
            for ((dayKey, pair) in grouped) {
                sections += QueueSection(
                    key = "date_$dayKey",
                    title = pair.first,
                    isActiveGroup = false,
                    items = pair.second,
                )
            }
        }
        return sections
    }

    /**
     * Flattens grouped sections into individually keyed, content-typed LazyColumn items
     * so Compose recycles every room row independently while preserving grouped rounded corners.
     */
    fun flattenSections(sections: List<QueueSection>): List<MonitorFlatItem> {
        if (sections.isEmpty()) return emptyList()
        val result = ArrayList<MonitorFlatItem>(sections.sumOf { it.items.size + 1 })
        sections.forEachIndexed { sectionIdx, section ->
            result += MonitorFlatItem.SectionHeader(
                sectionKey = section.key,
                title = section.title,
                isFirstSection = sectionIdx == 0,
            )
            val lastIdx = section.items.lastIndex
            section.items.forEachIndexed { rowIdx, item ->
                result += MonitorFlatItem.RoomRow(
                    item = item,
                    isFirstInGroup = rowIdx == 0,
                    isLastInGroup = rowIdx == lastIdx,
                )
            }
        }
        return result
    }

    /**
     * Fast check whether any room currently holds a live counting-down event.
     * Used by UI clock & power-saving scheduler to sleep completely when idle.
     */
    fun hasAnyActiveCountdown(
        rooms: List<RoomWithEvent>,
        nowElapsed: Long,
        nowWall: Long,
    ): Boolean {
        for (entry in rooms) {
            val room = entry.room
            if (!room.enabled || room.linkExpired) continue
            val event = entry.event ?: continue
            if (event.status == EventStatus.SCHEDULED || event.status == EventStatus.RELAY_PENDING) {
                if (event.remainingMillisAt(nowElapsed, nowWall) > 0L) return true
            }
        }
        return false
    }

    fun isActiveCountdown(state: QueueRowState): Boolean =
        state == QueueRowState.ACTIVE_SCHEDULED || state == QueueRowState.PAUSED

    internal fun resolveActivityWallMillis(entry: RoomWithEvent): Long {
        val observed = entry.event?.observedAt ?: 0L
        val linkUpd = entry.room.linkUpdatedAt
        val created = entry.room.createdAt
        val updated = entry.room.updatedAt
        return maxOf(observed, linkUpd, created).takeIf { it > 0L } ?: updated
    }

    internal fun formatDateGroup(
        timestampWall: Long,
        nowWall: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Pair<String, String> {
        val nowCal = startOfDayCalendar(nowWall, timeZone)
        val nowMondayMs = mondayStartMillis(nowCal, timeZone)
        return formatDateGroupFast(
            timestampWall = timestampWall,
            nowDayStartMs = nowCal.timeInMillis,
            nowYear = nowCal.get(Calendar.YEAR),
            nowMondayMs = nowMondayMs,
            reusableCal = Calendar.getInstance(timeZone),
        )
    }

    private fun formatDateGroupFast(
        timestampWall: Long,
        nowDayStartMs: Long,
        nowYear: Int,
        nowMondayMs: Long,
        reusableCal: Calendar,
    ): Pair<String, String> {
        if (timestampWall <= 0L) return "unknown" to "更早"

        reusableCal.timeInMillis = timestampWall
        reusableCal.set(Calendar.HOUR_OF_DAY, 0)
        reusableCal.set(Calendar.MINUTE, 0)
        reusableCal.set(Calendar.SECOND, 0)
        reusableCal.set(Calendar.MILLISECOND, 0)

        val itemDayStartMs = reusableCal.timeInMillis
        val itemYear = reusableCal.get(Calendar.YEAR)
        val itemMonth = reusableCal.get(Calendar.MONTH) + 1
        val itemDay = reusableCal.get(Calendar.DAY_OF_MONTH)
        val dow = reusableCal.get(Calendar.DAY_OF_WEEK) // Sunday=1..Saturday=7
        val dayKey = "$itemYear-${if (itemMonth < 10) "0$itemMonth" else "$itemMonth"}-${if (itemDay < 10) "0$itemDay" else "$itemDay"}"

        val daysDiff = ((nowDayStartMs - itemDayStartMs) + 43_200_000L) / 86_400_000L

        val label = when {
            daysDiff == 0L -> "今天"
            daysDiff == 1L -> "昨天"
            daysDiff in 2L..6L -> {
                val daysFromMonday = if (dow == Calendar.SUNDAY) 6 else (dow - Calendar.MONDAY)
                reusableCal.add(Calendar.DAY_OF_YEAR, -daysFromMonday)
                if (reusableCal.timeInMillis == nowMondayMs) {
                    weekdayNames[(dow - 1).coerceIn(0, 6)]
                } else if (itemYear == nowYear) {
                    "${if (itemMonth < 10) "0$itemMonth" else "$itemMonth"}-${if (itemDay < 10) "0$itemDay" else "$itemDay"}"
                } else {
                    dayKey
                }
            }
            itemYear == nowYear -> "${if (itemMonth < 10) "0$itemMonth" else "$itemMonth"}-${if (itemDay < 10) "0$itemDay" else "$itemDay"}"
            else -> dayKey
        }
        return dayKey to label
    }

    private fun startOfDayCalendar(wallMillis: Long, timeZone: TimeZone): Calendar =
        Calendar.getInstance(timeZone).apply {
            timeInMillis = wallMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

    private fun isSameMondayWeek(nowDayStart: Calendar, itemDayStart: Calendar, timeZone: TimeZone): Boolean {
        val nowMonday = mondayStartMillis(nowDayStart, timeZone)
        val itemMonday = mondayStartMillis(itemDayStart, timeZone)
        return nowMonday == itemMonday
    }

    private fun mondayStartMillis(dayStart: Calendar, timeZone: TimeZone): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = dayStart.timeInMillis
            val dow = get(Calendar.DAY_OF_WEEK)
            val daysFromMonday = if (dow == Calendar.SUNDAY) 6 else (dow - Calendar.MONDAY)
            add(Calendar.DAY_OF_YEAR, -daysFromMonday)
        }
        return cal.timeInMillis
    }
}
