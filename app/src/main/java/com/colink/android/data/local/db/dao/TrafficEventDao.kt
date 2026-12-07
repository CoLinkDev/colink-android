package com.colink.android.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.colink.android.data.local.db.entity.TrafficEventEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TrafficEventDao {
    @Insert
    suspend fun insertAll(events: List<TrafficEventEntity>)

    @Query("SELECT * FROM traffic_events ORDER BY createdAt DESC, id DESC LIMIT :limit")
    fun observeNewest(limit: Int = 2_000): Flow<List<TrafficEventEntity>>

    @androidx.room.RawQuery
    suspend fun query(query: androidx.sqlite.db.SupportSQLiteQuery): List<TrafficEventEntity>

    @Query("SELECT COUNT(*) FROM traffic_events")
    fun observeCount(): Flow<Int>

    @Query("DELETE FROM traffic_events")
    suspend fun clear()

    @Query("DELETE FROM traffic_events WHERE createdAt < :cutoffMillis")
    suspend fun deleteOlderThan(cutoffMillis: Long)

    @Query(
        """
        DELETE FROM traffic_events WHERE id NOT IN (
            SELECT id FROM traffic_events ORDER BY createdAt DESC, id DESC LIMIT :maxRows
        )
        """,
    )
    suspend fun trimTo(maxRows: Int)
}
