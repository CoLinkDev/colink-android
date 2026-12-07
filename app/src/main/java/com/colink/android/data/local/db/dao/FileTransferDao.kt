package com.colink.android.data.local.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.colink.android.data.local.db.entity.FileTransferEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface FileTransferDao {
    @Query("SELECT * FROM file_transfers ORDER BY updatedAt DESC LIMIT :limit")
    fun observeTransfers(limit: Int = 200): Flow<List<FileTransferEntity>>

    @Query("SELECT * FROM file_transfers WHERE sessionId = :sessionId LIMIT 1")
    suspend fun getTransfer(sessionId: String): FileTransferEntity?

    @Upsert
    suspend fun upsert(transfer: FileTransferEntity)

    @Query(
        """
        UPDATE file_transfers
        SET transferredBytes = :transferredBytes,
            updatedAt = :updatedAt
        WHERE sessionId = :sessionId
          AND status IN ('sending', 'receiving')
          AND transferredBytes < :transferredBytes
        """,
    )
    suspend fun updateActiveProgress(
        sessionId: String,
        transferredBytes: Long,
        updatedAt: Long,
    ): Int

    @Query(
        """
        UPDATE file_transfers
        SET status = :status,
            route = COALESCE(:route, route),
            updatedAt = :updatedAt
        WHERE sessionId = :sessionId
          AND status IN ('offered', 'accepted', 'connecting', 'sending', 'receiving', 'verifying')
        """,
    )
    suspend fun updateActiveState(
        sessionId: String,
        status: String,
        route: String?,
        updatedAt: Long,
    ): Int

    @Query(
        """
        UPDATE file_transfers
        SET status = :status,
            route = COALESCE(:route, route),
            error = COALESCE(:error, error),
            localUri = COALESCE(:localUri, localUri),
            transferredBytes = CASE
                WHEN :transferredBytes IS NULL THEN transferredBytes
                WHEN :transferredBytes > transferredBytes THEN :transferredBytes
                ELSE transferredBytes
            END,
            updatedAt = :updatedAt
        WHERE sessionId = :sessionId
        """,
    )
    suspend fun updateState(
        sessionId: String,
        status: String,
        route: String?,
        error: String?,
        localUri: String?,
        transferredBytes: Long?,
        updatedAt: Long,
    ): Int

    @Query("DELETE FROM file_transfers WHERE status NOT IN ('offered', 'sending', 'receiving', 'verifying')")
    suspend fun clearFinished()

    @Query(
        """
        UPDATE file_transfers
        SET status = 'failed',
            error = :reason,
            updatedAt = :updatedAt
        WHERE status IN ('offered', 'accepted', 'sending', 'receiving', 'verifying')
        """,
    )
    suspend fun failUnfinished(reason: String, updatedAt: Long)
}
