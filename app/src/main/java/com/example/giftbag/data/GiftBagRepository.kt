package com.example.giftbag.data

import android.content.Context
import android.os.SystemClock
import com.example.giftbag.launcher.DouyinHostResolver
import com.example.giftbag.scheduler.BootRecoveryAction
import com.example.giftbag.scheduler.GiftQueuePlanner
import com.example.giftbag.scheduler.TimeReconcileAction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class GiftBagRepository private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val database = GiftBagDatabase(appContext)
    private val lock = Any()

    private val _roomsFlow = MutableStateFlow<List<RoomWithEvent>>(emptyList())
    val roomsFlow: StateFlow<List<RoomWithEvent>> = _roomsFlow.asStateFlow()

    val settingsFlow: StateFlow<AppSettings> = SettingsStore.flow(appContext)

    init {
        database.deduplicateRoomsByName()
        refresh()
        applyDailyAutoExpireIfNeeded()
    }

    fun refresh(): List<RoomWithEvent> = synchronized(lock) {
        database.getAllRoomsWithLatestEvent().also { _roomsFlow.value = it }
    }

    fun getRoomsSnapshot(): List<RoomWithEvent> = synchronized(lock) {
        database.getAllRoomsWithLatestEvent().also { _roomsFlow.value = it }
    }

    fun getRoom(roomId: Long): RoomWithEvent? = synchronized(lock) {
        database.getRoomWithEvent(roomId)
    }

    fun getSettings(): AppSettings = SettingsStore.load(appContext)

    fun saveRoom(
        id: Long?,
        name: String,
        url: String,
        enabled: Boolean = true,
        priority: Int = 5,
        leadSecondsOverride: Int? = null,
        lastPrizeName: String? = null,
        loopPatrolEnabled: Boolean? = null,
    ): Room = synchronized(lock) {
        val saved = database.upsertRoom(
            id = id,
            name = name,
            url = url,
            enabled = enabled,
            priority = priority,
            leadSecondsOverride = leadSecondsOverride,
            lastPrizeName = lastPrizeName,
            loopPatrolEnabled = loopPatrolEnabled,
        )
        refresh()
        if (getSettings().expiredJumpToProfileEnabled && saved.hostSecUserId.isNullOrBlank()) {
            DouyinHostResolver.prefetchMissingHostsAsync(appContext, listOf(saved))
        }
        saved
    }

    fun updateRoomHostSecUserId(roomId: Long, secUserId: String) = synchronized(lock) {
        database.updateRoomHostSecUserId(roomId, secUserId)
        refresh()
    }

    fun setRoomEnabled(roomId: Long, enabled: Boolean) = synchronized(lock) {
        database.setRoomEnabled(roomId, enabled)
        refresh()
    }

    fun setRoomLoopPatrolEnabled(roomId: Long, enabled: Boolean) = synchronized(lock) {
        database.setRoomLoopPatrolEnabled(roomId, enabled)
        refresh()
    }

    fun saveSavedRoi(roomId: Long, roi: NormalizedRect?) = synchronized(lock) {
        database.updateRoomRoi(roomId, roi)
        refresh()
    }

    fun deleteRoom(roomId: Long) = synchronized(lock) {
        database.deleteRoom(roomId)
        refresh()
    }

    fun markRoomLinkExpiredByUrl(url: String): Room? = synchronized(lock) {
        val expiredRoom = database.invalidateRoomLinkByUrl(url)
        if (expiredRoom != null) refresh()
        expiredRoom
    }

    fun applyDailyAutoExpireIfNeeded(
        nowWall: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ): Int = synchronized(lock) {
        val settings = getSettings()
        if (!settings.dailyAutoExpireEnabled) return 0
        val currentRooms = _roomsFlow.value.ifEmpty { database.getAllRoomsWithLatestEvent() }
        val idsToExpire = DailyExpirePolicy.findRoomIdsToExpire(
            rooms = currentRooms,
            enabled = true,
            minutesOfDay = settings.dailyAutoExpireMinutesOfDay,
            nowWall = nowWall,
            nowElapsed = nowElapsed,
        )
        if (idsToExpire.isEmpty()) return 0
        val changed = database.markRoomsLinkExpiredByIds(idsToExpire)
        if (changed > 0) refresh()
        changed
    }

    fun consumeImminentEventByUrl(
        url: String,
        nowElapsed: Long = SystemClock.elapsedRealtime(),
        nowWall: Long = System.currentTimeMillis(),
    ): RoomWithEvent? = synchronized(lock) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) return null
        val settings = getSettings()
        val matched = database.getAllRoomsWithLatestEvent().firstOrNull { entry ->
            val ev = entry.event ?: return@firstOrNull false
            entry.room.url == cleanUrl && GiftQueuePlanner.shouldConsumeAlarmOnManualJump(
                event = ev,
                effectiveLeadSeconds = entry.room.effectiveLeadSeconds(settings.defaultLeadSeconds),
                nowElapsed = nowElapsed,
                nowWall = nowWall,
            )
        } ?: return null
        val event = matched.event ?: return null
        database.updateEventStatus(event.id, EventStatus.TRIGGERED)
        refresh()
        matched
    }

    fun recordEvent(
        roomId: Long,
        remainingSeconds: Int,
        confidence: Float,
        source: EventSource,
        rawText: String = "",
        roi: NormalizedRect? = null,
        observedAt: Long = System.currentTimeMillis(),
        observedElapsedRealtime: Long = SystemClock.elapsedRealtime(),
        status: EventStatus = EventStatus.SCHEDULED,
        prizeName: String? = null,
    ): GiftEvent? = synchronized(lock) {
        if (database.getRoomWithEvent(roomId) == null) return null
        val safeSeconds = remainingSeconds.coerceAtLeast(0)
        val durationMs = safeSeconds * 1000L
        val event = GiftEvent(
            id = 0L,
            roomId = roomId,
            observedAt = observedAt,
            observedElapsedRealtime = observedElapsedRealtime,
            remainingSeconds = safeSeconds,
            triggerAt = observedAt + durationMs,
            triggerElapsedRealtime = observedElapsedRealtime + durationMs,
            confidence = confidence.coerceIn(0f, 1f),
            status = status,
            roi = roi?.takeIf { it.isValid() }?.clamped(),
            rawText = rawText,
            source = source,
        )
        val stored = database.upsertActiveEventForRoom(event)
        if (!prizeName.isNullOrBlank()) {
            database.updateRoomLastPrizeName(roomId, prizeName)
        }
        refresh()
        stored
    }

    fun updateEventStatus(eventId: Long, status: EventStatus) = synchronized(lock) {
        database.updateEventStatus(eventId, status)
        refresh()
    }

    fun updateEventStatusByRoom(roomId: Long, status: EventStatus) = synchronized(lock) {
        database.updateEventStatusByRoom(roomId, status)
        refresh()
    }

    fun clearEvent(roomId: Long) = synchronized(lock) {
        database.clearEventForRoom(roomId)
        refresh()
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings): AppSettings =
        SettingsStore.update(appContext, transform)

    fun rebaseAfterBoot(
        nowWall: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ) = synchronized(lock) {
        val scheduled = database.getScheduledEvents()
        val actions = GiftQueuePlanner.computeBootRecovery(scheduled, nowWall, nowElapsed)
        actions.forEach { action ->
            when (action) {
                is BootRecoveryAction.Reschedule -> database.updateEventTiming(
                    eventId = action.eventId,
                    triggerAt = action.triggerAtWall,
                    observedElapsedRealtime = action.newObservedElapsed,
                    triggerElapsedRealtime = action.newTriggerElapsed,
                )
                is BootRecoveryAction.MarkExpired -> database.updateEventStatus(
                    eventId = action.eventId,
                    status = EventStatus.EXPIRED,
                )
            }
        }
        refresh()
    }

    fun reconcileAfterTimeChange(
        nowWall: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ) = synchronized(lock) {
        val scheduled = database.getScheduledEvents()
        val actions = GiftQueuePlanner.computeTimeChangeReconcile(scheduled, nowWall, nowElapsed)
        actions.forEach { action ->
            when (action) {
                is TimeReconcileAction.UpdateWallClock -> database.updateEventTiming(
                    eventId = action.eventId,
                    triggerAt = action.newTriggerAtWall,
                    observedElapsedRealtime = action.observedElapsed,
                    triggerElapsedRealtime = action.triggerElapsed,
                )
            }
        }
        refresh()
    }

    companion object {
        @Volatile
        private var instance: GiftBagRepository? = null

        fun getInstance(context: Context): GiftBagRepository {
            return instance ?: synchronized(this) {
                instance ?: GiftBagRepository(context).also { instance = it }
            }
        }
    }
}
