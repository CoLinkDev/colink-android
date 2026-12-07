package com.colink.android.data.repository

import com.colink.android.data.local.db.dao.FileTransferDao
import com.colink.android.data.local.db.entity.toEntity
import com.colink.android.domain.model.FileTransfer
import com.colink.android.domain.repository.FileTransferRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Singleton
class FileTransferRepositoryImpl @Inject constructor(
    private val fileTransferDao: FileTransferDao,
) : FileTransferRepository {
    override val transfers: Flow<List<FileTransfer>> =
        fileTransferDao.observeTransfers().map { entities -> entities.map { it.toDomain() } }

    override suspend fun save(transfer: FileTransfer) {
        fileTransferDao.upsert(transfer.toEntity())
    }

    override suspend fun updateActiveProgress(
        sessionId: String,
        transferredBytes: Long,
        updatedAt: Long,
    ): Boolean =
        fileTransferDao.updateActiveProgress(sessionId, transferredBytes, updatedAt) == 1

    override suspend fun updateActiveState(
        sessionId: String,
        status: String,
        route: String?,
        updatedAt: Long,
    ): Boolean =
        fileTransferDao.updateActiveState(sessionId, status, route, updatedAt) == 1

    override suspend fun updateState(
        sessionId: String,
        status: String,
        route: String?,
        error: String?,
        localUri: String?,
        transferredBytes: Long?,
        updatedAt: Long,
    ): Boolean = fileTransferDao.updateState(
        sessionId,
        status,
        route,
        error,
        localUri,
        transferredBytes,
        updatedAt,
    ) == 1

    override suspend fun get(sessionId: String): FileTransfer? =
        fileTransferDao.getTransfer(sessionId)?.toDomain()

    override suspend fun clearFinished() {
        fileTransferDao.clearFinished()
    }

    override suspend fun failUnfinished(reason: String) {
        fileTransferDao.failUnfinished(reason, System.currentTimeMillis())
    }
}
