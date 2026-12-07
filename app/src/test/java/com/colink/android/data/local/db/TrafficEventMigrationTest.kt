package com.colink.android.data.local.db

import androidx.sqlite.db.SupportSQLiteDatabase
import io.mockk.mockk
import io.mockk.verify
import org.junit.Test

class TrafficEventMigrationTest {
    @Test
    fun migrationCreatesTrafficTableAndCreatedAtIndex() {
        val database = mockk<SupportSQLiteDatabase>(relaxed = true)

        CoLinkDatabase.MIGRATION_16_17.migrate(database)

        verify { database.execSQL(match { it.contains("CREATE TABLE IF NOT EXISTS traffic_events") }) }
        verify { database.execSQL(match { it.contains("index_traffic_events_createdAt") }) }
    }
}
