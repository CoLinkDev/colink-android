package com.colink.android.network.filev4

import com.colink.android.domain.model.FileTransfer
import com.colink.android.domain.model.FileTransferDirection
import com.colink.android.domain.repository.FileTransferRepository
import javax.inject.Inject
import javax.inject.Singleton

/** Owns persistence mapping for file-v4 sessions. */
@Singleton
class FileV4TransferStore @Inject constructor(
    private val repository: FileTransferRepository,
    private val scheduler: FileV4ControlScheduler,
) {
    suspend fun create(
        sessionId: String,
        peerDeviceId: String,
        direction: FileTransferDirection,
        summary: FileV4Summary,
    ) {
        val now = scheduler.nowMillis()
        val first = summary.topLevel.first()
        val title = if (summary.topLevelCount == 1) first.name else "${first.name} +${summary.topLevelCount - 1}"
        repository.save(
            FileTransfer(
                sessionId = sessionId,
                deviceId = peerDeviceId,
                direction = direction,
                fileName = title,
                fileSize = summary.totalBytes,
                fileCount = summary.fileCount,
                dirCount = summary.dirCount,
                topLevelCount = summary.topLevelCount,
                topLevelNames = if (summary.topLevelCount > 1) summary.topLevel.take(32).map { it.name } else emptyList(),
                transferredBytes = 0,
                totalChunks = 0,
                status = "offered",
                checksum = "none:none",
                route = "pending",
                localUri = null,
                error = null,
                createdAt = now,
                updatedAt = now,
            ),
        )
    }

    suspend fun update(
        sessionId: String,
        status: String,
        route: String? = null,
        error: String? = null,
        localUri: String? = null,
        transferredBytes: Long? = null,
    ) {
        repository.updateState(
            sessionId = sessionId,
            status = status,
            route = route,
            error = error,
            localUri = localUri,
            transferredBytes = transferredBytes,
            updatedAt = scheduler.nowMillis(),
        )
    }

    suspend fun updateActiveProgress(sessionId: String, transferredBytes: Long, updatedAt: Long): Boolean =
        repository.updateActiveProgress(sessionId, transferredBytes, updatedAt)

    suspend fun updateActiveState(
        sessionId: String,
        status: String,
        route: String?,
        updatedAt: Long,
    ): Boolean = repository.updateActiveState(sessionId, status, route, updatedAt)

    suspend fun get(sessionId: String): FileTransfer? = repository.get(sessionId)
}
