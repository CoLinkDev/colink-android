package com.colink.android.network.filev4

import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileV4StorageTest {
    @Test
    fun collidingFileCannotReplaceOrDeleteEarlierEntry() {
        val destination = Files.createTempDirectory("file-v4-file-collision").toFile()
        val manifest = FileV4Manifest(listOf(
            FileV4ManifestEntry("first", "file", 3, 1, "none:none"),
            FileV4ManifestEntry("second", "file", 3, 1, "none:none"),
        ))
        val directory = destination.resolve("staging").apply { mkdir() }
        val staging = FileV4StagingSession(destination, directory, manifest, resolveEntry = { root, path ->
            File(root, if (path == "second") "first" else path)
        })
        try {
            staging.openFile(0, false).use { it.write("one".toByteArray()) }
            assertTrue(staging.completeFile(0))
            org.junit.Assert.assertThrows(FileV4NameConflictException::class.java) { staging.openFile(1, false) }
            assertEquals("colink:transfer.name_conflict.v1", staging.failure(1))
            assertEquals("one", directory.resolve("first").readText())
            staging.restartFile(1)
            assertEquals("one", directory.resolve("first").readText())
            val published = staging.publish()
            assertEquals("partial", published.outcome)
            assertEquals(1, published.counts.succeededFiles)
            assertEquals("one", destination.resolve("first").readText())
        } finally {
            destination.deleteRecursively()
        }
    }

    @Test
    fun directoryCollisionFailsDescendantsAndPreparationIsIdempotent() {
        val destination = Files.createTempDirectory("file-v4-dir-collision").toFile()
        val manifest = FileV4Manifest(listOf(
            FileV4ManifestEntry("first", "dir"),
            FileV4ManifestEntry("first/data", "file", 3, 1, "none:none"),
            FileV4ManifestEntry("second", "dir"),
            FileV4ManifestEntry("second/data", "file", 3, 1, "none:none"),
        ))
        val directory = destination.resolve("staging").apply { mkdir() }
        val staging = FileV4StagingSession(destination, directory, manifest, resolveEntry = { root, path ->
            File(root, path.replaceFirst("second", "first"))
        })
        try {
            staging.prepareDirectories()
            staging.openFile(1, false).use { it.write("one".toByteArray()) }
            assertTrue(staging.completeFile(1))
            staging.prepareDirectories()
            assertEquals(null, staging.failure(0))
            assertEquals("colink:transfer.name_conflict.v1", staging.failure(2))
            assertEquals("colink:transfer.name_conflict.v1", staging.failure(3))
            org.junit.Assert.assertThrows(FileV4NameConflictException::class.java) { staging.openFile(3, true) }
            assertEquals("one", directory.resolve("first/data").readText())
            assertEquals("partial", staging.publish().outcome)
            assertEquals("one", destination.resolve("first/data").readText())
        } finally {
            destination.deleteRecursively()
        }
    }

    @Test
    fun unownedFileCannotBeOpenedForAppendAndOwnedFileCanRestart() {
        val destination = Files.createTempDirectory("file-v4-ownership").toFile()
        val manifest = FileV4Manifest(listOf(
            FileV4ManifestEntry("foreign", "file", 3, 1, "none:none"),
            FileV4ManifestEntry("owned", "file", 3, 1, "none:none"),
        ))
        try {
            val staging = FileV4DownloadsStorage(destination).createSession(UUID.randomUUID().toString(), manifest)
            staging.stagingDirectory.resolve("foreign").writeText("old")
            assertEquals(0, staging.stagedLength(0))
            org.junit.Assert.assertThrows(FileV4NameConflictException::class.java) { staging.openFile(0, true) }
            assertEquals("old", staging.stagingDirectory.resolve("foreign").readText())
            staging.openFile(1, false).use { it.write("one".toByteArray()) }
            staging.openFile(1, false).use { it.write("two".toByteArray()) }
            assertTrue(staging.completeFile(1))
            assertEquals("two", staging.stagingDirectory.resolve("owned").readText())
        } finally {
            destination.deleteRecursively()
        }
    }

    @Test
    fun stagesResumesEmptyDirectoriesAndPublishesWithoutReplacing() {
        val destination = Files.createTempDirectory("file-v4-dst").toFile()
        val sessionId = UUID.randomUUID().toString()
        val manifest = FileV4Manifest(
            listOf(
                FileV4ManifestEntry("Tree", "dir"),
                FileV4ManifestEntry("Tree/empty", "dir"),
                FileV4ManifestEntry("Tree/resume.bin", "file", 6, 1_763_800_000_000, "none:none"),
                FileV4ManifestEntry("note.txt", "file", 2, 1_763_800_000_000, "none:none"),
            ),
        )
        try {
            val staging = FileV4DownloadsStorage(destination).createSession(sessionId, manifest)
            staging.prepareDirectories()
            staging.openFile(2, append = false).use { it.write(byteArrayOf(1, 2, 3)) }
            assertEquals(3, staging.stagedLength(2))
            staging.openFile(2, append = true).use { it.write(byteArrayOf(4, 5, 6)) }
            assertTrue(staging.completeFile(2))
            staging.openFile(3, append = false).use { it.write(byteArrayOf(7, 8)) }
            assertTrue(staging.completeFile(3))

            val existingTree = File(destination, "Tree")
            assertTrue(existingTree.mkdir())
            File(existingTree, "existing.txt").writeText("keep")
            File(destination, "note.txt").writeText("keep")

            val publication = staging.publish()
            assertEquals("success", publication.outcome)
            assertEquals(8, publication.succeededBytes)
            assertEquals("keep", File(existingTree, "existing.txt").readText())
            assertEquals("keep", File(destination, "note.txt").readText())
            assertTrue(File(destination, "Tree (1)/empty").isDirectory)
            assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), File(destination, "Tree (1)/resume.bin").readBytes())
            assertArrayEquals(byteArrayOf(7, 8), File(destination, "note (1).txt").readBytes())
            assertFalse(staging.stagingDirectory.exists())
        } finally {
            destination.deleteRecursively()
        }
    }

    @Test
    fun incompleteFilesAreRemovedAndReportedBeforePartialPublication() {
        val destination = Files.createTempDirectory("file-v4-partial").toFile()
        val manifest = FileV4Manifest(
            listOf(
                FileV4ManifestEntry("Tree", "dir"),
                FileV4ManifestEntry("Tree/complete.bin", "file", 1, 1, "none:none"),
                FileV4ManifestEntry("Tree/partial.bin", "file", 2, 1, "none:none"),
            ),
        )
        try {
            val staging = FileV4DownloadsStorage(destination).createSession(UUID.randomUUID().toString(), manifest)
            staging.prepareDirectories()
            staging.openFile(1, append = false).use { it.write(1) }
            assertTrue(staging.completeFile(1))
            staging.openFile(2, append = false).use { it.write(2) }
            staging.failIncompleteFiles("colink:transfer.route_failed.v1")

            val publication = staging.publish()
            assertEquals("partial", publication.outcome)
            assertEquals(1, publication.counts.succeededFiles)
            assertEquals(1, publication.counts.failedFiles)
            assertEquals(1, publication.succeededBytes)
            assertTrue(File(destination, "Tree/complete.bin").isFile)
            assertFalse(File(destination, "Tree/partial.bin").exists())
        } finally {
            destination.deleteRecursively()
        }
    }

    @Test
    fun resultTruncatesFailuresAtProtocolLimitAndCountsFailedDirectories() {
        val destination = Files.createTempDirectory("file-v4-failures").toFile()
        val failedDirectoryCount = FILE_V4_MAX_FAILURES + 1
        val manifest = FileV4Manifest(
            List(failedDirectoryCount) { index -> FileV4ManifestEntry("dir-$index", "dir") },
        )
        try {
            val staging = FileV4DownloadsStorage(destination).createSession(UUID.randomUUID().toString(), manifest)
            staging.prepareDirectories()
            manifest.entries.indices.forEach { index ->
                staging.fail(index, "colink:transfer.write_failed.v1")
            }

            val publication = staging.publish()
            val result = buildFileV4Result(UUID.randomUUID().toString(), UUID.randomUUID().toString(), publication)

            assertEquals("failed", result.outcome)
            assertEquals(failedDirectoryCount, result.counts.failedDirs)
            assertEquals(FILE_V4_MAX_FAILURES, result.failures.size)
            assertEquals(0, result.failures.first().index)
            assertEquals(FILE_V4_MAX_FAILURES - 1, result.failures.last().index)
            assertTrue(result.failuresTruncated)
        } finally {
            destination.deleteRecursively()
        }
    }

    @Test
    fun receivedBytesUsesPerFileHighWaterMarksAcrossResumeRestartAndRetries() {
        val destination = Files.createTempDirectory("file-v4-progress").toFile()
        val manifest = FileV4Manifest(
            listOf(
                FileV4ManifestEntry("first.bin", "file", 6, 1, "none:none"),
                FileV4ManifestEntry("second.bin", "file", 4, 1, "none:none"),
            ),
        )
        try {
            val staging = FileV4DownloadsStorage(destination).createSession(UUID.randomUUID().toString(), manifest)
            staging.openFile(0, append = false).use { it.write(byteArrayOf(1, 2, 3)) }
            assertEquals(3, staging.receivedBytes())

            staging.openFile(0, append = true).use { it.write(byteArrayOf(4, 5)) }
            assertEquals(5, staging.receivedBytes())

            staging.restartFile(0)
            assertEquals(5, staging.receivedBytes())
            staging.openFile(0, append = false).use { it.write(byteArrayOf(1, 2, 3, 4, 5, 6)) }
            assertEquals(6, staging.receivedBytes())

            staging.restartFile(0)
            staging.openFile(0, append = false).use { it.write(byteArrayOf(9, 9, 9, 9, 9, 9)) }
            assertEquals(6, staging.receivedBytes())

            // Only bytes written inside the tar entries reach staging; archive headers are excluded.
            staging.openFile(1, append = false).use { it.write(byteArrayOf(7, 8, 9, 10)) }
            assertEquals(10, staging.receivedBytes())
        } finally {
            destination.deleteRecursively()
        }
    }

    @Test
    fun boundedWriterRejectsBytesPastManifestSize() {
        val destination = Files.createTempDirectory("file-v4-bound").toFile()
        val manifest = FileV4Manifest(
            listOf(FileV4ManifestEntry("a.bin", "file", 2, 1, "none:none")),
        )
        try {
            val staging = FileV4DownloadsStorage(destination).createSession(UUID.randomUUID().toString(), manifest)
            val error = runCatching {
                staging.openFile(0, append = false).use { it.write(byteArrayOf(1, 2, 3)) }
            }.exceptionOrNull()
            assertTrue(error is java.io.IOException)
            assertFalse(error is FileV4WriteException)
            assertEquals(0, staging.stagedLength(0))
        } finally {
            destination.deleteRecursively()
        }
    }

    @Test
    fun authorizedPublicationNeverRenamesOnConflict() {
        val destination = Files.createTempDirectory("file-v4-auth").toFile()
        val target = File(destination, "reserved.bin")
        val manifest = FileV4Manifest(
            listOf(FileV4ManifestEntry("metadata.bin", "file", 1, 1, "none:none")),
        )
        try {
            val staging = FileV4DownloadsStorage(destination).createSession(
                UUID.randomUUID().toString(),
                manifest,
                target,
            )
            staging.openFile(0, append = false).use { it.write(9) }
            assertTrue(staging.completeFile(0))
            target.writeText("existing")
            val publication = staging.publish()
            assertEquals("failed", publication.outcome)
            assertEquals("existing", target.readText())
            assertEquals("colink:transfer.destination_exists.v1", publication.failures.single().reason)
            assertEquals("colink:transfer.destination_exists.v1", publication.reason)
            assertEquals("colink:transfer.destination_exists.v1", buildFileV4Result("session", "message", publication).reason)
            assertFalse(File(destination, "metadata (1).bin").exists())
        } finally {
            destination.deleteRecursively()
        }
    }

    @Test
    fun validatorIsRememberedAndClearedOnRestartOrOverwrite() {
        val destination = Files.createTempDirectory("file-v4-validator").toFile()
        val manifest = FileV4Manifest(
            listOf(FileV4ManifestEntry("a.bin", "file", 6, 1, "none:none")),
        )
        try {
            val staging = FileV4DownloadsStorage(destination).createSession(UUID.randomUUID().toString(), manifest)
            assertNull(staging.validator(0))
            staging.openFile(0, append = false).use { it.write(byteArrayOf(1, 2, 3)) }
            staging.rememberValidator(0, "\"abc\"")
            assertEquals("\"abc\"", staging.validator(0))

            staging.openFile(0, append = false).use { it.write(byteArrayOf(4, 5, 6)) }
            assertNull(staging.validator(0))

            staging.rememberValidator(0, "\"def\"")
            staging.restartFile(0)
            assertNull(staging.validator(0))
            assertEquals(0L, staging.stagedLength(0))
        } finally {
            destination.deleteRecursively()
        }
    }
}
