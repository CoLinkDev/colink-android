package com.colink.android.data.local.db

import androidx.sqlite.db.SupportSQLiteDatabase
import io.mockk.every
import io.mockk.mockk
import java.sql.Connection
import java.sql.DriverManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileTransferMigrationTest {
    @Test
    fun migration18To19PreservesOldRowsAndBackfillsSingleFileCounts() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val database = mockk<SupportSQLiteDatabase>()
            every { database.execSQL(any<String>()) } answers {
                connection.createStatement().use { it.execute(firstArg<String>()) }
                Unit
            }
            // The transfer table was unchanged from its introduction through version 18.
            CoLinkDatabase.MIGRATION_2_3.migrate(database)
            connection.createStatement().use { statement ->
                statement.executeUpdate("""
                    INSERT INTO file_transfers VALUES
                    ('legacy', 'peer-a', 'incoming', 'photo.jpg', 42, 42, 1, 'completed', 'sha256:abc', 'lan', 'content://photo', NULL, 10, 20),
                    ('v4-folder', 'peer-b', 'outgoing', 'photos', 500, 200, 0, 'failed', 'none:none', 'tunnel', NULL, 'disconnected', 30, 40),
                    ('v4-multiple', 'peer-c', 'incoming', 'a.txt +1', 3, 0, 0, 'offered', 'none:none', 'pending', NULL, NULL, 50, 60)
                """.trimIndent())
            }
            val before = originalRows(connection)

            assertEquals(18, CoLinkDatabase.MIGRATION_18_19.startVersion)
            assertEquals(19, CoLinkDatabase.MIGRATION_18_19.endVersion)
            CoLinkDatabase.MIGRATION_18_19.migrate(database)

            assertEquals(before, originalRows(connection))
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT fileCount, dirCount, topLevelCount FROM file_transfers ORDER BY sessionId").use { rows ->
                    repeat(3) {
                        assertTrue(rows.next())
                        assertEquals(1, rows.getInt("fileCount"))
                        assertEquals(0, rows.getInt("dirCount"))
                        assertEquals(1, rows.getInt("topLevelCount"))
                    }
                    assertEquals(false, rows.next())
                }
                statement.executeQuery("PRAGMA table_info(file_transfers)").use { columns ->
                    val expectedDefaults = mapOf("fileCount" to "1", "dirCount" to "0", "topLevelCount" to "1")
                    var checked = 0
                    while (columns.next()) {
                        val expectedDefault = expectedDefaults[columns.getString("name")] ?: continue
                        assertEquals("INTEGER", columns.getString("type"))
                        assertEquals(1, columns.getInt("notnull"))
                        assertEquals(expectedDefault, columns.getString("dflt_value"))
                        checked++
                    }
                    assertEquals(3, checked)
                }
                statement.executeUpdate("UPDATE file_transfers SET fileCount = 7, dirCount = 3, topLevelCount = 2 WHERE sessionId = 'v4-multiple'")
                statement.executeQuery("SELECT fileCount, dirCount, topLevelCount FROM file_transfers WHERE sessionId = 'v4-multiple'").use { row ->
                    assertTrue(row.next())
                    assertEquals(7, row.getInt(1))
                    assertEquals(3, row.getInt(2))
                    assertEquals(2, row.getInt(3))
                }
            }
        }
    }

    @Test
    fun migration19To20PreservesAllColumnsAndAddsEmptyNames() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val database = mockk<SupportSQLiteDatabase>()
            every { database.execSQL(any<String>()) } answers {
                connection.createStatement().use { it.execute(firstArg<String>()) }
                Unit
            }
            CoLinkDatabase.MIGRATION_2_3.migrate(database)
            CoLinkDatabase.MIGRATION_18_19.migrate(database)
            connection.createStatement().use { statement ->
                statement.executeUpdate("""
                    INSERT INTO file_transfers VALUES
                    ('legacy', 'peer-a', 'incoming', 'photo.jpg', 42, 42, 1, 'completed', 'sha256:abc', 'lan', 'content://photo', NULL, 10, 20, 1, 0, 1),
                    ('v4-multiple', 'peer-b', 'outgoing', 'a.txt +1', 500, 200, 0, 'failed', 'none:none', 'pending', NULL, 'failed', 30, 40, 7, 3, 2)
                """.trimIndent())
            }
            fun rows(): List<List<Any?>> = connection.createStatement().use { statement ->
                statement.executeQuery("SELECT * FROM file_transfers ORDER BY sessionId").use { rows ->
                    buildList { while (rows.next()) add((1..17).map { rows.getObject(it) }) }
                }
            }
            val before = rows()
            assertEquals(19, CoLinkDatabase.MIGRATION_19_20.startVersion)
            assertEquals(20, CoLinkDatabase.MIGRATION_19_20.endVersion)
            CoLinkDatabase.MIGRATION_19_20.migrate(database)
            assertEquals(before, rows())
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT topLevelNames FROM file_transfers ORDER BY sessionId").use { rows ->
                    repeat(2) {
                        assertTrue(rows.next())
                        assertEquals("[]", rows.getString(1))
                    }
                    assertEquals(false, rows.next())
                }
                statement.executeQuery("PRAGMA table_info(file_transfers)").use { columns ->
                    var checked = false
                    while (columns.next()) {
                        if (columns.getString("name") != "topLevelNames") continue
                        assertEquals("TEXT", columns.getString("type"))
                        assertEquals(1, columns.getInt("notnull"))
                        assertEquals("'[]'", columns.getString("dflt_value"))
                        checked = true
                    }
                    assertTrue(checked)
                }
            }
        }
    }

    private fun originalRows(connection: Connection): List<List<Any?>> =
        connection.createStatement().use { statement ->
            statement.executeQuery("""
                SELECT sessionId, deviceId, direction, fileName, fileSize, transferredBytes,
                    totalChunks, status, checksum, route, localUri, error, createdAt, updatedAt
                FROM file_transfers ORDER BY sessionId
            """.trimIndent()).use { rows ->
                buildList {
                    while (rows.next()) add((1..14).map { rows.getObject(it) })
                }
            }
        }
}
