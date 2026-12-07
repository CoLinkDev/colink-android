package com.colink.android.network.filev4

import com.colink.android.data.local.db.entity.toEntity
import com.colink.android.ui.transfers.TransferContentKind
import com.colink.android.ui.transfers.TransferContentPresentation
import com.colink.android.ui.transfers.contentPresentation
import com.colink.android.domain.model.FileTransfer
import com.colink.android.domain.model.FileTransferDirection
import com.colink.android.domain.repository.FileTransferRepository
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class FileV4TransferStoreTest {
    @Test
    fun usesInjectedSchedulerForCreatedAndUpdatedTimestamps() = runBlocking {
        val repository = FakeTransferRepository()
        val scheduler = FakeScheduler(123)
        val store = FileV4TransferStore(repository, scheduler)
        val summary = FileV4Summary(
            topLevelCount = 1,
            topLevel = listOf(FileV4TopLevel("a.txt", "file", 3)),
            fileCount = 1,
            dirCount = 0,
            totalBytes = 3,
            skippedCount = 0,
        )

        store.create("session", "peer", FileTransferDirection.Incoming, summary)
        assertEquals(123L, repository.saved?.createdAt)
        assertEquals(123L, repository.saved?.updatedAt)

        scheduler.now = 456
        store.update("session", status = "receiving")
        assertEquals(456L, repository.saved?.updatedAt)
    }

    @Test
    fun singleFolderKeepsNameAndRecursiveFileCountInBothDirections() = verifyPresentation(
        listOf(FileV4TopLevel("photos", "dir", 3)), fileCount = 4, dirCount = 2,
        expected = TransferContentPresentation(TransferContentKind.Folder, "photos", fileCount = 4),
    )

    @Test
    fun mixedSelectionShowsBothCountsInBothDirections() = verifyPresentation(
        listOf(FileV4TopLevel("photos", "dir", 0), FileV4TopLevel("notes.txt", "file", 3)),
        fileCount = 7, dirCount = 3,
        expected = TransferContentPresentation(TransferContentKind.MultipleItems, fileCount = 7, dirCount = 3),
    )

    @Test
    fun singleFilePresentationIsUnchangedInBothDirections() = verifyPresentation(
        listOf(FileV4TopLevel("notes.txt", "file", 3)), fileCount = 1, dirCount = 0,
        expected = TransferContentPresentation(TransferContentKind.File, "notes.txt"),
    )

    @Test
    fun multipleFilesOmitZeroFolderCount() = verifyPresentation(
        listOf(FileV4TopLevel("a.txt", "file", 1), FileV4TopLevel("b.txt", "file", 2)),
        fileCount = 2, dirCount = 0,
        expected = TransferContentPresentation(TransferContentKind.MultipleItems, fileCount = 2),
    )

    @Test
    fun multipleEmptyFoldersOmitZeroFileCount() = verifyPresentation(
        listOf(FileV4TopLevel("a", "dir", 0), FileV4TopLevel("b", "dir", 0)), fileCount = 0, dirCount = 2,
        expected = TransferContentPresentation(TransferContentKind.MultipleItems, dirCount = 2),
    )

    @Test
    fun singleEmptyFolderStillShowsZeroFiles() = verifyPresentation(
        listOf(FileV4TopLevel("empty", "dir", 0)), fileCount = 0, dirCount = 1,
        expected = TransferContentPresentation(TransferContentKind.Folder, "empty", fileCount = 0),
    )

    private fun verifyPresentation(
        topLevel: List<FileV4TopLevel>,
        fileCount: Int,
        dirCount: Int,
        expected: TransferContentPresentation,
    ) = runBlocking {
        FileTransferDirection.entries.forEach { direction ->
            val repository = FakeTransferRepository()
            val store = FileV4TransferStore(repository, FakeScheduler(123))
            val summary = FileV4Summary(topLevel.size, topLevel, fileCount, dirCount, 3, 0)
            store.create("session", "peer", direction, summary)
            store.update("session", status = "completed", transferredBytes = 3)
            val saved = requireNotNull(repository.saved)
            assertEquals(fileCount, saved.fileCount)
            assertEquals(dirCount, saved.dirCount)
            assertEquals(topLevel.size, saved.topLevelCount)
            assertEquals(if (topLevel.size > 1) topLevel.map { it.name } else emptyList(), saved.topLevelNames)
            val restored = saved.toEntity().toDomain()
            assertEquals(saved, restored)
            assertEquals(expected, restored.contentPresentation())
        }
    }

    @Test
    fun capsNamesAt32InSummaryOrderForBothDirectionsAndRoundTripsJson() = runBlocking {
        val names = listOf("quote\".txt", "back\\slash.txt", "中文.txt") + (3..39).map { "$it.txt" }
        FileTransferDirection.entries.forEach { direction ->
            val repository = FakeTransferRepository()
            val store = FileV4TransferStore(repository, FakeScheduler(123))
            val summary = FileV4Summary(40, names.map { FileV4TopLevel(it, "file", 1) }, 40, 0, 40, 0)
            store.create("session", "peer", direction, summary)
            val saved = requireNotNull(repository.saved)
            assertEquals(names.take(32), saved.topLevelNames)
            assertEquals(saved, saved.toEntity().toDomain())
        }
    }

    private class FakeScheduler(var now: Long) : FileV4ControlScheduler {
        override fun nowMillis(): Long = now

        override suspend fun <T> await(value: Deferred<T>, timeoutMillis: Long): T? = value.await()

        override suspend fun delay(millis: Long) = Unit
    }

    private class FakeTransferRepository : FileTransferRepository {
        private val flow = MutableStateFlow<List<FileTransfer>>(emptyList())
        override val transfers: Flow<List<FileTransfer>> = flow
        var saved: FileTransfer? = null

        override suspend fun save(transfer: FileTransfer) {
            saved = transfer
            flow.value = listOf(transfer)
        }

        override suspend fun updateActiveProgress(
            sessionId: String,
            transferredBytes: Long,
            updatedAt: Long,
        ): Boolean = false

        override suspend fun updateActiveState(
            sessionId: String,
            status: String,
            route: String?,
            updatedAt: Long,
        ): Boolean = false

        override suspend fun updateState(
            sessionId: String,
            status: String,
            route: String?,
            error: String?,
            localUri: String?,
            transferredBytes: Long?,
            updatedAt: Long,
        ): Boolean {
            val current = saved?.takeIf { it.sessionId == sessionId } ?: return false
            save(
                current.copy(
                    status = status,
                    route = route ?: current.route,
                    error = error ?: current.error,
                    localUri = localUri ?: current.localUri,
                    transferredBytes = maxOf(current.transferredBytes, transferredBytes ?: 0),
                    updatedAt = updatedAt,
                ),
            )
            return true
        }

        override suspend fun get(sessionId: String): FileTransfer? = saved?.takeIf { it.sessionId == sessionId }

        override suspend fun clearFinished() = Unit

        override suspend fun failUnfinished(reason: String) = Unit
    }
}
