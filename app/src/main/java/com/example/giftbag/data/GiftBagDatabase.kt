package com.example.giftbag.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class GiftBagDatabase(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_ROOMS (
                $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_NAME TEXT NOT NULL,
                $COL_URL TEXT NOT NULL UNIQUE,
                $COL_ENABLED INTEGER NOT NULL DEFAULT 1,
                $COL_PRIORITY INTEGER NOT NULL DEFAULT 5,
                $COL_LEAD_OVERRIDE INTEGER,
                $COL_ROI_LEFT REAL,
                $COL_ROI_TOP REAL,
                $COL_ROI_RIGHT REAL,
                $COL_ROI_BOTTOM REAL,
                $COL_CREATED_AT INTEGER NOT NULL,
                $COL_UPDATED_AT INTEGER NOT NULL,
                $COL_LINK_UPDATED_AT INTEGER NOT NULL DEFAULT 0,
                $COL_LINK_EXPIRED INTEGER NOT NULL DEFAULT 0,
                $COL_HOST_SEC_UID TEXT,
                $COL_LAST_PRIZE_NAME TEXT,
                $COL_LOOP_PATROL_ENABLED INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE $TABLE_EVENTS (
                $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_ROOM_ID INTEGER NOT NULL,
                $COL_OBSERVED_AT INTEGER NOT NULL,
                $COL_OBSERVED_ELAPSED INTEGER NOT NULL,
                $COL_REMAINING_SECONDS INTEGER NOT NULL,
                $COL_TRIGGER_AT INTEGER NOT NULL,
                $COL_TRIGGER_ELAPSED INTEGER NOT NULL,
                $COL_CONFIDENCE REAL NOT NULL,
                $COL_STATUS TEXT NOT NULL,
                $COL_ROI_LEFT REAL,
                $COL_ROI_TOP REAL,
                $COL_ROI_RIGHT REAL,
                $COL_ROI_BOTTOM REAL,
                $COL_RAW_TEXT TEXT NOT NULL DEFAULT '',
                $COL_SOURCE TEXT NOT NULL DEFAULT 'OCR',
                FOREIGN KEY($COL_ROOM_ID) REFERENCES $TABLE_ROOMS($COL_ID) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_events_room_id ON $TABLE_EVENTS($COL_ROOM_ID)")
        db.execSQL("CREATE INDEX idx_events_status_trigger ON $TABLE_EVENTS($COL_STATUS, $COL_TRIGGER_AT)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE $TABLE_ROOMS ADD COLUMN $COL_LINK_UPDATED_AT INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE $TABLE_ROOMS ADD COLUMN $COL_LINK_EXPIRED INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE $TABLE_ROOMS SET $COL_LINK_UPDATED_AT = $COL_UPDATED_AT")
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE $TABLE_ROOMS ADD COLUMN $COL_HOST_SEC_UID TEXT")
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE $TABLE_ROOMS ADD COLUMN $COL_LAST_PRIZE_NAME TEXT")
        }
        if (oldVersion < 5) {
            db.execSQL(MIGRATION_4_TO_5_SQL)
        }
    }

    fun getAllRoomsWithLatestEvent(): List<RoomWithEvent> {
        val db = readableDatabase
        val rooms = mutableListOf<Room>()
        db.query(
            TABLE_ROOMS,
            null,
            null,
            null,
            null,
            null,
            "$COL_ENABLED DESC, $COL_PRIORITY ASC, $COL_ID ASC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                rooms += cursor.toRoom()
            }
        }
        if (rooms.isEmpty()) return emptyList()

        val latestEvents = mutableMapOf<Long, GiftEvent>()
        db.rawQuery(
            """
            SELECT e.* FROM $TABLE_EVENTS e
            INNER JOIN (
                SELECT $COL_ROOM_ID, MAX($COL_ID) AS max_id
                FROM $TABLE_EVENTS
                GROUP BY $COL_ROOM_ID
            ) latest ON e.$COL_ID = latest.max_id
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val event = cursor.toEvent()
                latestEvents[event.roomId] = event
            }
        }
        return rooms.map { room -> RoomWithEvent(room, latestEvents[room.id]) }
    }

    fun getRoomWithEvent(roomId: Long): RoomWithEvent? {
        val db = readableDatabase
        val room = db.query(
            TABLE_ROOMS,
            null,
            "$COL_ID = ?",
            arrayOf(roomId.toString()),
            null,
            null,
            null,
            "1",
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.toRoom() else null
        } ?: return null

        val event = db.query(
            TABLE_EVENTS,
            null,
            "$COL_ROOM_ID = ?",
            arrayOf(roomId.toString()),
            null,
            null,
            "$COL_ID DESC",
            "1",
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.toEvent() else null
        }
        return RoomWithEvent(room, event)
    }

    fun getScheduledEvents(): List<GiftEvent> {
        val db = readableDatabase
        return buildList {
            db.query(
                TABLE_EVENTS,
                null,
                "$COL_STATUS = ? OR $COL_STATUS = ?",
                arrayOf(EventStatus.SCHEDULED.name, EventStatus.RELAY_PENDING.name),
                null,
                null,
                "$COL_TRIGGER_AT ASC",
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    add(cursor.toEvent())
                }
            }
        }
    }

    fun upsertRoom(
        id: Long?,
        name: String,
        url: String,
        enabled: Boolean,
        priority: Int,
        leadSecondsOverride: Int?,
        lastPrizeName: String? = null,
        loopPatrolEnabled: Boolean? = null,
        now: Long = System.currentTimeMillis(),
    ): Room {
        val db = writableDatabase
        val cleanName = name.trim().ifBlank { "未命名直播间" }
        val cleanUrl = url.trim()
        val safePriority = priority.coerceIn(1, 9)
        val safeLead = leadSecondsOverride?.let(LeadTimePolicy::normalize)
        val cleanPrize = lastPrizeName?.trim()?.takeIf { it.isNotBlank() }

        val matchedExistingId = if (id == null) findExistingRoomId(db, cleanName, cleanUrl) else null
        val existingId = id ?: matchedExistingId
        val existingRoom = existingId?.let { getRoomWithEvent(it)?.room }
        val preserveExistingPrefs = id == null && matchedExistingId != null && existingRoom != null
        val effectivePriority = if (preserveExistingPrefs) existingRoom.priority else safePriority
        val effectiveLead = if (preserveExistingPrefs) existingRoom.leadSecondsOverride else safeLead
        val urlChangedOrFreshCapture = existingRoom == null || id == null || existingRoom.url != cleanUrl
        val effectiveLinkUpdatedAt = if (urlChangedOrFreshCapture) now else existingRoom.linkUpdatedAt
        val effectiveLinkExpired = if (urlChangedOrFreshCapture) false else existingRoom.linkExpired
        val effectiveHostSecUid = when {
            existingRoom == null -> null
            id != null && existingRoom.url != cleanUrl -> null
            else -> existingRoom.hostSecUserId
        }
        val effectivePrizeName = cleanPrize ?: existingRoom?.lastPrizeName
        val effectiveLoopPatrol = loopPatrolEnabled ?: (existingRoom?.loopPatrolEnabled ?: false)

        val values = ContentValues().apply {
            put(COL_NAME, cleanName)
            put(COL_URL, cleanUrl)
            put(COL_ENABLED, if (enabled) 1 else 0)
            put(COL_PRIORITY, effectivePriority)
            if (effectiveLead != null) put(COL_LEAD_OVERRIDE, effectiveLead) else putNull(COL_LEAD_OVERRIDE)
            put(COL_UPDATED_AT, now)
            put(COL_LINK_UPDATED_AT, effectiveLinkUpdatedAt)
            put(COL_LINK_EXPIRED, if (effectiveLinkExpired) 1 else 0)
            if (!effectiveHostSecUid.isNullOrBlank()) {
                put(COL_HOST_SEC_UID, effectiveHostSecUid)
            } else {
                putNull(COL_HOST_SEC_UID)
            }
            if (!effectivePrizeName.isNullOrBlank()) {
                put(COL_LAST_PRIZE_NAME, effectivePrizeName)
            } else {
                putNull(COL_LAST_PRIZE_NAME)
            }
            put(COL_LOOP_PATROL_ENABLED, if (effectiveLoopPatrol) 1 else 0)
        }

        val finalId = if (existingId != null && existingId > 0L) {
            db.beginTransaction()
            try {
                // Remove any separate stale row that already holds cleanUrl to keep UNIQUE(url) satisfied
                db.delete(
                    TABLE_ROOMS,
                    "$COL_URL = ? AND $COL_ID != ?",
                    arrayOf(cleanUrl, existingId.toString()),
                )
                db.update(TABLE_ROOMS, values, "$COL_ID = ?", arrayOf(existingId.toString()))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            existingId
        } else {
            values.put(COL_CREATED_AT, now)
            db.insertOrThrow(TABLE_ROOMS, null, values)
        }
        return getRoomWithEvent(finalId)!!.room
    }

    private fun findExistingRoomId(db: SQLiteDatabase, cleanName: String, cleanUrl: String): Long? {
        db.query(
            TABLE_ROOMS,
            arrayOf(COL_ID),
            "$COL_URL = ?",
            arrayOf(cleanUrl),
            null,
            null,
            null,
            "1",
        ).use { cursor ->
            if (cursor.moveToFirst()) return cursor.getLong(0)
        }
        if (cleanName.isBlank() || cleanName.contains("未命名")) return null

        val all = db.query(
            TABLE_ROOMS,
            arrayOf(COL_ID, COL_NAME, COL_UPDATED_AT),
            null,
            null,
            null,
            null,
            "$COL_UPDATED_AT DESC",
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(Triple(cursor.getLong(0), cursor.getString(1), cursor.getLong(2)))
                }
            }
        }
        return all.firstOrNull { (_, existingName, _) ->
            RoomNameMatcher.isSameName(existingName, cleanName)
        }?.first
    }

    fun invalidateRoomLinkByUrl(url: String): Room? {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) return null
        val db = writableDatabase
        val target = db.query(
            TABLE_ROOMS,
            null,
            "$COL_URL = ?",
            arrayOf(cleanUrl),
            null,
            null,
            null,
            "1",
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.toRoom() else null
        } ?: return null

        db.beginTransaction()
        try {
            val roomValues = ContentValues().apply {
                put(COL_LINK_EXPIRED, 1)
            }
            db.update(TABLE_ROOMS, roomValues, "$COL_ID = ?", arrayOf(target.id.toString()))

            val expireEventValues = ContentValues().apply {
                put(COL_STATUS, EventStatus.EXPIRED.name)
            }
            db.update(
                TABLE_EVENTS,
                expireEventValues,
                "$COL_ROOM_ID = ? AND ($COL_STATUS = ? OR $COL_STATUS = ?)",
                arrayOf(target.id.toString(), EventStatus.SCHEDULED.name, EventStatus.RELAY_PENDING.name),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return if (!target.linkExpired) getRoomWithEvent(target.id)?.room else null
    }

    fun markRoomsLinkExpiredByIds(roomIds: List<Long>): Int {
        if (roomIds.isEmpty()) return 0
        val db = writableDatabase
        var updatedCount = 0
        db.beginTransaction()
        try {
            val roomValues = ContentValues().apply {
                put(COL_LINK_EXPIRED, 1)
            }
            val expireEventValues = ContentValues().apply {
                put(COL_STATUS, EventStatus.EXPIRED.name)
            }
            for (roomId in roomIds) {
                val idArg = arrayOf(roomId.toString())
                updatedCount += db.update(
                    TABLE_ROOMS,
                    roomValues,
                    "$COL_ID = ? AND $COL_LINK_EXPIRED = 0",
                    idArg,
                )
                db.update(
                    TABLE_EVENTS,
                    expireEventValues,
                    "$COL_ROOM_ID = ? AND ($COL_STATUS = ? OR $COL_STATUS = ?)",
                    arrayOf(roomId.toString(), EventStatus.SCHEDULED.name, EventStatus.RELAY_PENDING.name),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return updatedCount
    }

    fun deduplicateRoomsByName() {
        val all = getAllRoomsWithLatestEvent()
        if (all.size <= 1) return

        val groups = mutableListOf<MutableList<RoomWithEvent>>()
        for (entry in all) {
            val norm = RoomNameMatcher.normalizeName(entry.room.name)
            if (norm.isBlank() || norm.contains("未命名")) continue
            val group = groups.firstOrNull { g ->
                RoomNameMatcher.isSameName(g.first().room.name, entry.room.name)
            }
            if (group != null) group += entry else groups += mutableListOf(entry)
        }

        val toDelete = mutableListOf<Long>()
        for (group in groups) {
            if (group.size <= 1) continue
            val keeper = group.maxWith(
                compareBy<RoomWithEvent> { it.event?.observedAt ?: 0L }
                    .thenBy { it.room.updatedAt }
                    .thenBy { it.room.id },
            )
            group.filter { it.room.id != keeper.room.id }.forEach { toDelete += it.room.id }
        }
        if (toDelete.isEmpty()) return

        val db = writableDatabase
        db.beginTransaction()
        try {
            toDelete.forEach { roomId ->
                db.delete(TABLE_ROOMS, "$COL_ID = ?", arrayOf(roomId.toString()))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun setRoomEnabled(roomId: Long, enabled: Boolean, now: Long = System.currentTimeMillis()) {
        val values = ContentValues().apply {
            put(COL_ENABLED, if (enabled) 1 else 0)
            put(COL_UPDATED_AT, now)
        }
        writableDatabase.update(TABLE_ROOMS, values, "$COL_ID = ?", arrayOf(roomId.toString()))
    }

    fun setRoomLoopPatrolEnabled(roomId: Long, enabled: Boolean, now: Long = System.currentTimeMillis()) {
        val values = ContentValues().apply {
            put(COL_LOOP_PATROL_ENABLED, if (enabled) 1 else 0)
            put(COL_UPDATED_AT, now)
        }
        writableDatabase.update(TABLE_ROOMS, values, "$COL_ID = ?", arrayOf(roomId.toString()))
    }

    fun updateRoomRoi(roomId: Long, roi: NormalizedRect?, now: Long = System.currentTimeMillis()) {
        val values = ContentValues().apply {
            putRoi(roi)
            put(COL_UPDATED_AT, now)
        }
        writableDatabase.update(TABLE_ROOMS, values, "$COL_ID = ?", arrayOf(roomId.toString()))
    }

    fun updateRoomHostSecUserId(roomId: Long, secUserId: String) {
        val clean = secUserId.trim()
        if (clean.isBlank()) return
        val values = ContentValues().apply {
            put(COL_HOST_SEC_UID, clean)
        }
        writableDatabase.update(TABLE_ROOMS, values, "$COL_ID = ?", arrayOf(roomId.toString()))
    }

    fun updateRoomLastPrizeName(roomId: Long, prizeName: String?) {
        val clean = prizeName?.trim()?.takeIf { it.isNotBlank() } ?: return
        val values = ContentValues().apply {
            put(COL_LAST_PRIZE_NAME, clean)
        }
        writableDatabase.update(TABLE_ROOMS, values, "$COL_ID = ?", arrayOf(roomId.toString()))
    }

    fun deleteRoom(roomId: Long) {
        writableDatabase.delete(TABLE_ROOMS, "$COL_ID = ?", arrayOf(roomId.toString()))
    }

    fun upsertActiveEventForRoom(event: GiftEvent): GiftEvent {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val cancelValues = ContentValues().apply {
                put(COL_STATUS, EventStatus.CANCELLED.name)
            }
            db.update(
                TABLE_EVENTS,
                cancelValues,
                "$COL_ROOM_ID = ? AND ($COL_STATUS = ? OR $COL_STATUS = ? OR $COL_STATUS = ?)",
                arrayOf(
                    event.roomId.toString(),
                    EventStatus.SCHEDULED.name,
                    EventStatus.RELAY_PENDING.name,
                    EventStatus.NEEDS_CONFIRMATION.name,
                ),
            )
            val values = ContentValues().apply {
                put(COL_ROOM_ID, event.roomId)
                put(COL_OBSERVED_AT, event.observedAt)
                put(COL_OBSERVED_ELAPSED, event.observedElapsedRealtime)
                put(COL_REMAINING_SECONDS, event.remainingSeconds.coerceAtLeast(0))
                put(COL_TRIGGER_AT, event.triggerAt)
                put(COL_TRIGGER_ELAPSED, event.triggerElapsedRealtime)
                put(COL_CONFIDENCE, event.confidence.coerceIn(0f, 1f).toDouble())
                put(COL_STATUS, event.status.name)
                putRoi(event.roi)
                put(COL_RAW_TEXT, event.rawText)
                put(COL_SOURCE, event.source.name)
            }
            val id = db.insertOrThrow(TABLE_EVENTS, null, values)
            if (event.roi != null && event.roi.isValid()) {
                val roiValues = ContentValues().apply {
                    putRoi(event.roi)
                    put(COL_UPDATED_AT, event.observedAt)
                }
                db.update(TABLE_ROOMS, roiValues, "$COL_ID = ?", arrayOf(event.roomId.toString()))
            }
            db.setTransactionSuccessful()
            return event.copy(id = id)
        } finally {
            db.endTransaction()
        }
    }

    fun updateEventStatus(eventId: Long, status: EventStatus) {
        val values = ContentValues().apply { put(COL_STATUS, status.name) }
        writableDatabase.update(TABLE_EVENTS, values, "$COL_ID = ?", arrayOf(eventId.toString()))
    }

    fun updateEventStatusByRoom(roomId: Long, status: EventStatus) {
        val db = writableDatabase
        val latestId = db.query(
            TABLE_EVENTS,
            arrayOf(COL_ID),
            "$COL_ROOM_ID = ?",
            arrayOf(roomId.toString()),
            null,
            null,
            "$COL_ID DESC",
            "1",
        ).use { if (it.moveToFirst()) it.getLong(0) else null } ?: return
        updateEventStatus(latestId, status)
    }

    fun updateEventTiming(
        eventId: Long,
        triggerAt: Long,
        observedElapsedRealtime: Long,
        triggerElapsedRealtime: Long,
    ) {
        val values = ContentValues().apply {
            put(COL_TRIGGER_AT, triggerAt)
            put(COL_OBSERVED_ELAPSED, observedElapsedRealtime)
            put(COL_TRIGGER_ELAPSED, triggerElapsedRealtime)
        }
        writableDatabase.update(TABLE_EVENTS, values, "$COL_ID = ?", arrayOf(eventId.toString()))
    }

    fun clearEventForRoom(roomId: Long) {
        writableDatabase.delete(TABLE_EVENTS, "$COL_ROOM_ID = ?", arrayOf(roomId.toString()))
    }

    private fun ContentValues.putRoi(roi: NormalizedRect?) {
        if (roi != null && roi.isValid()) {
            val c = roi.clamped()
            put(COL_ROI_LEFT, c.left.toDouble())
            put(COL_ROI_TOP, c.top.toDouble())
            put(COL_ROI_RIGHT, c.right.toDouble())
            put(COL_ROI_BOTTOM, c.bottom.toDouble())
        } else {
            putNull(COL_ROI_LEFT)
            putNull(COL_ROI_TOP)
            putNull(COL_ROI_RIGHT)
            putNull(COL_ROI_BOTTOM)
        }
    }

    private fun Cursor.readRoi(): NormalizedRect? {
        val leftIdx = getColumnIndexOrThrow(COL_ROI_LEFT)
        val topIdx = getColumnIndexOrThrow(COL_ROI_TOP)
        val rightIdx = getColumnIndexOrThrow(COL_ROI_RIGHT)
        val bottomIdx = getColumnIndexOrThrow(COL_ROI_BOTTOM)
        if (isNull(leftIdx) || isNull(topIdx) || isNull(rightIdx) || isNull(bottomIdx)) return null
        val rect = NormalizedRect(
            left = getFloat(leftIdx),
            top = getFloat(topIdx),
            right = getFloat(rightIdx),
            bottom = getFloat(bottomIdx),
        )
        return rect.takeIf { it.isValid() }
    }

    private fun Cursor.toRoom(): Room {
        val leadIdx = getColumnIndexOrThrow(COL_LEAD_OVERRIDE)
        val updatedAt = getLong(getColumnIndexOrThrow(COL_UPDATED_AT))
        val linkUpdatedIdx = getColumnIndex(COL_LINK_UPDATED_AT)
        val linkExpiredIdx = getColumnIndex(COL_LINK_EXPIRED)
        val hostSecUidIdx = getColumnIndex(COL_HOST_SEC_UID)
        val lastPrizeIdx = getColumnIndex(COL_LAST_PRIZE_NAME)
        val loopPatrolIdx = getColumnIndex(COL_LOOP_PATROL_ENABLED)
        val linkUpdatedAt = if (linkUpdatedIdx >= 0) getLong(linkUpdatedIdx) else updatedAt
        val linkExpired = if (linkExpiredIdx >= 0) getInt(linkExpiredIdx) != 0 else false
        val hostSecUserId = if (hostSecUidIdx >= 0 && !isNull(hostSecUidIdx)) {
            getString(hostSecUidIdx)?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val lastPrizeName = if (lastPrizeIdx >= 0 && !isNull(lastPrizeIdx)) {
            getString(lastPrizeIdx)?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val loopPatrolEnabled = if (loopPatrolIdx >= 0) getInt(loopPatrolIdx) != 0 else false
        return Room(
            id = getLong(getColumnIndexOrThrow(COL_ID)),
            name = getString(getColumnIndexOrThrow(COL_NAME)),
            url = getString(getColumnIndexOrThrow(COL_URL)),
            enabled = getInt(getColumnIndexOrThrow(COL_ENABLED)) != 0,
            priority = getInt(getColumnIndexOrThrow(COL_PRIORITY)),
            leadSecondsOverride = if (isNull(leadIdx)) null else LeadTimePolicy.normalize(getInt(leadIdx)),
            savedRoi = readRoi(),
            createdAt = getLong(getColumnIndexOrThrow(COL_CREATED_AT)),
            updatedAt = updatedAt,
            linkUpdatedAt = linkUpdatedAt,
            linkExpired = linkExpired,
            hostSecUserId = hostSecUserId,
            lastPrizeName = lastPrizeName,
            loopPatrolEnabled = loopPatrolEnabled,
        )
    }

    private fun Cursor.toEvent(): GiftEvent = GiftEvent(
        id = getLong(getColumnIndexOrThrow(COL_ID)),
        roomId = getLong(getColumnIndexOrThrow(COL_ROOM_ID)),
        observedAt = getLong(getColumnIndexOrThrow(COL_OBSERVED_AT)),
        observedElapsedRealtime = getLong(getColumnIndexOrThrow(COL_OBSERVED_ELAPSED)),
        remainingSeconds = getInt(getColumnIndexOrThrow(COL_REMAINING_SECONDS)),
        triggerAt = getLong(getColumnIndexOrThrow(COL_TRIGGER_AT)),
        triggerElapsedRealtime = getLong(getColumnIndexOrThrow(COL_TRIGGER_ELAPSED)),
        confidence = getFloat(getColumnIndexOrThrow(COL_CONFIDENCE)),
        status = runCatching {
            EventStatus.valueOf(getString(getColumnIndexOrThrow(COL_STATUS)))
        }.getOrDefault(EventStatus.SCHEDULED),
        roi = readRoi(),
        rawText = getString(getColumnIndexOrThrow(COL_RAW_TEXT)) ?: "",
        source = runCatching {
            EventSource.valueOf(getString(getColumnIndexOrThrow(COL_SOURCE)))
        }.getOrDefault(EventSource.OCR),
    )

    companion object {
        private const val DB_NAME = "gift_bag_reminder.db"
        internal const val DB_VERSION = 5

        internal const val TABLE_ROOMS = "rooms"
        private const val TABLE_EVENTS = "gift_events"

        private const val COL_ID = "id"
        private const val COL_NAME = "name"
        private const val COL_URL = "url"
        private const val COL_ENABLED = "enabled"
        private const val COL_PRIORITY = "priority"
        private const val COL_LEAD_OVERRIDE = "lead_seconds_override"
        private const val COL_CREATED_AT = "created_at"
        private const val COL_UPDATED_AT = "updated_at"
        private const val COL_LINK_UPDATED_AT = "link_updated_at"
        private const val COL_LINK_EXPIRED = "link_expired"
        private const val COL_HOST_SEC_UID = "host_sec_uid"
        private const val COL_LAST_PRIZE_NAME = "last_prize_name"
        internal const val COL_LOOP_PATROL_ENABLED = "loop_patrol_enabled"

        internal const val MIGRATION_4_TO_5_SQL =
            "ALTER TABLE $TABLE_ROOMS ADD COLUMN $COL_LOOP_PATROL_ENABLED INTEGER NOT NULL DEFAULT 0"

        private const val COL_ROOM_ID = "room_id"
        private const val COL_OBSERVED_AT = "observed_at"
        private const val COL_OBSERVED_ELAPSED = "observed_elapsed"
        private const val COL_REMAINING_SECONDS = "remaining_seconds"
        private const val COL_TRIGGER_AT = "trigger_at"
        private const val COL_TRIGGER_ELAPSED = "trigger_elapsed"
        private const val COL_CONFIDENCE = "confidence"
        private const val COL_STATUS = "status"
        private const val COL_RAW_TEXT = "raw_text"
        private const val COL_SOURCE = "source"

        private const val COL_ROI_LEFT = "roi_left"
        private const val COL_ROI_TOP = "roi_top"
        private const val COL_ROI_RIGHT = "roi_right"
        private const val COL_ROI_BOTTOM = "roi_bottom"
    }
}
