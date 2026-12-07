package com.colink.android.developer

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteProgram
import com.colink.android.data.local.db.CoLinkDatabase
import com.colink.android.data.local.db.dao.TrafficEventDao
import com.colink.android.data.local.db.entity.TrafficEventEntity
import com.colink.android.data.local.datastore.SettingsDataStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayOutputStream
import java.sql.DriverManager
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class TrafficQueryTest {
    @Test
    fun migrationAndFiltersExecuteAgainstStoredRows() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val database = mockk<SupportSQLiteDatabase>()
            every { database.execSQL(any<String>()) } answers {
                connection.createStatement().use { it.execute(firstArg<String>()) }; Unit
            }
            CoLinkDatabase.MIGRATION_16_17.migrate(database)
            val fixtures = listOf(
                Triple("message", "lan", "ok"), Triple("message", "relay", "aborted"),
                Triple("ws", "server", "299"), Triple("ws", "tunnel", "closed"),
                Triple("rest", "server", "503"), Triple("data", "lan", "206"),
                Triple("message", "unknown", "failed"), Triple("tunnel", "server", "7007"),
            )
            fixtures.forEachIndexed { index, (category, route, status) ->
                connection.prepareStatement("INSERT INTO traffic_events (createdAt,direction,category,peerDeviceId,route,kind,sizeBytes,status,durationMs,detail) VALUES (?, 'out', ?, 'phone', ?, 'file.v4.offer', 0, ?, 0, '{}')").use {
                    it.setLong(1, index.toLong()); it.setString(2, category); it.setString(3, route); it.setString(4, status); it.executeUpdate()
                }
            }
            CoLinkDatabase.MIGRATION_17_18.migrate(database)
            connection.createStatement().executeQuery("SELECT category, status, isError FROM traffic_events ORDER BY id").use { result ->
                val expected = listOf("lan", "cloud", "cloud", "tunnel", "server", "data", "other", "tunnel")
                expected.forEach { category ->
                    assertTrue(result.next())
                    assertEquals(category, result.getString(1))
                    assertEquals(trafficStatusIsError(result.getString(2)), result.getBoolean(3))
                }
                assertFalse(result.next())
            }
            fun query(filter: TrafficFilter, after: Long? = null, before: Long? = null): List<Long> {
                val query = filter.query(after, before, 2)
                return connection.prepareStatement(query.sql).use { statement ->
                    val binder = mockk<SupportSQLiteProgram>(relaxed = true)
                    every { binder.bindLong(any(), any()) } answers { statement.setLong(firstArg(), secondArg()) }
                    every { binder.bindString(any(), any()) } answers { statement.setString(firstArg(), secondArg()) }
                    query.bindTo(binder)
                    statement.executeQuery().use { result -> buildList { while (result.next()) add(result.getLong("id")) } }
                }
            }
            assertEquals(listOf(8L, 7L), query(TrafficFilter(errorsOnly = true)))
            assertEquals(listOf(2L), query(TrafficFilter(category = "cloud", errorsOnly = true, feature = "file", direction = "out", device = "phone", search = "OFFER")))
            assertEquals(listOf(3L, 4L), query(TrafficFilter(), after = 2))
            assertEquals(listOf(3L, 2L), query(TrafficFilter(), before = 4))
            assertTrue(query(TrafficFilter(search = "%' OR 1=1 --")).isEmpty())
        }
    }

    @Test
    fun exportPagesThroughFilterAndIncludesErrorClassification() = runTest {
        val dao = mockk<TrafficEventDao>(relaxed = true)
        val settings = mockk<SettingsDataStore>(relaxed = true)
        every { settings.trafficRecordingEnabled } returns flowOf(false)
        val row = TrafficEventEntity(id = 9, createdAt = 0, direction = "out", category = "lan", kind = "file.v4.offer", sizeBytes = 0, status = "aborted", durationMs = 0, detail = "{}")
        coEvery { dao.query(any()) } returnsMany listOf(listOf(row), emptyList())
        val monitor = TrafficMonitor(dao, settings, Json)
        val output = ByteArrayOutputStream()
        monitor.exportJsonl(output, TrafficFilter(category = "lan", errorsOnly = true))
        assertEquals(1, output.toString().trim().lines().size)
        assertTrue(output.toString().contains("\"isError\":true"))
        coVerify(exactly = 1) { dao.query(match { it.sql.contains("id < ?") && it.sql.contains("isError = 1") && it.sql.contains("category = ?") }) }
    }

    @Test
    fun every2xxStatusIsSuccessfulAndAbortedIsAnError() {
        (200..299).forEach { assertFalse(trafficStatusIsError(it.toString())) }
        assertFalse(trafficStatusIsError("ok"))
        listOf("aborted", "failed", "closed", "300", "199", "2000", "2xx").forEach { assertTrue(trafficStatusIsError(it)) }
    }
}
