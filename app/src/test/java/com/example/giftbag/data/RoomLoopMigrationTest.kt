package com.example.giftbag.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomLoopMigrationTest {

    @Test
    fun databaseVersionAndMigrationSqlMatchSchemaContract() {
        assertEquals(5, GiftBagDatabase.DB_VERSION)
        assertEquals("loop_patrol_enabled", GiftBagDatabase.COL_LOOP_PATROL_ENABLED)
        assertEquals(
            "ALTER TABLE rooms ADD COLUMN loop_patrol_enabled INTEGER NOT NULL DEFAULT 0",
            GiftBagDatabase.MIGRATION_4_TO_5_SQL,
        )
    }

    @Test
    fun defaultsLeaveExistingRoomsAndSettingsOptIn() {
        val room = Room(id = 1L, name = "Demo", url = "https://v.douyin.com/demo/")
        assertFalse(room.loopPatrolEnabled)
        assertTrue(room.copy(loopPatrolEnabled = true).loopPatrolEnabled)

        val settings = AppSettings()
        assertFalse(settings.loopPatrolEnabled)
        assertTrue(settings.copy(loopPatrolEnabled = true).loopPatrolEnabled)
    }
}
