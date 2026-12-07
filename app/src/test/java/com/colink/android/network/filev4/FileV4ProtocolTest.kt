package com.colink.android.network.filev4

import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileV4ProtocolTest {
    @Test
    fun versionSelectionFollowsV4FallbackTable() {
        assertEquals(FileTransferSelection.V4, selectFileTransferVersion("1.19.0", true, 2, true))
        assertEquals(FileTransferSelection.V3, selectFileTransferVersion("1.19.0", false, 1, false))
        assertEquals(FileTransferSelection.V3, selectFileTransferVersion("1.18.9", true, 1, false))
        assertEquals(FileTransferSelection.V2, selectFileTransferVersion("1.14.0", true, 1, false))
        assertEquals(FileTransferSelection.Unsupported, selectFileTransferVersion("1.18.0", true, 2, false))
        assertEquals(FileTransferSelection.Unsupported, selectFileTransferVersion("2.19.0", true, 1, false))
        assertEquals(FileTransferSelection.Unsupported, selectFileTransferVersion(null, true, 1, false))
    }

    @Test
    fun tunnelRouteAttemptIsRequiredOnTheWire() {
        val payload = FileV4RoutePayload(
            sessionId = UUID.randomUUID().toString(),
            messageId = UUID.randomUUID().toString(),
            kind = "tunnel",
            tunnelId = UUID.randomUUID().toString(),
            attempt = 1,
        )
        val encoded = Json.encodeToString(payload)
        assertTrue("\"attempt\":1" in encoded)
        val missingAttempt = encoded.replace(",\"attempt\":1", "")
        assertTrue(runCatching { Json.decodeFromString<FileV4RoutePayload>(missingAttempt) }.isFailure)
    }

    @Test
    fun pathValidationRejectsTraversalReservedNamesAndCaseConflicts() {
        assertNull(validateFileV4Path("Tree/empty"))
        assertNull(validateFileV4Path("日本語 ファイル.txt"))
        assertTrue(validateFileV4Path("../escape") != null)
        assertTrue(validateFileV4Path("Tree/CON.txt") != null)
        assertTrue(validateFileV4Path("Tree/bad?.txt") != null)
        assertTrue(validateFileV4Path("Tree/trailing. ") != null)

        val manifest = FileV4Manifest(
            listOf(
                FileV4ManifestEntry("Tree", "dir"),
                FileV4ManifestEntry("Tree/A.txt", "file", 1, 10, "none:none"),
                FileV4ManifestEntry("tree/a.txt", "file", 1, 10, "none:none"),
            ),
        )
        val summary = FileV4Summary(1, listOf(FileV4TopLevel("Tree", "dir", 2)), 2, 1, 2, 0)
        assertTrue(validateFileV4Manifest(manifest, summary).any { "conflicts" in it })

        val missingParent = FileV4Manifest(
            listOf(FileV4ManifestEntry("Tree/a.txt", "file", 1, 1, "none:none")),
        )
        assertTrue(
            validateFileV4Manifest(missingParent, buildFileV4Summary(missingParent, 0))
                .any { "missing or out-of-order" in it },
        )

        val invalidChecksum = FileV4Manifest(
            listOf(FileV4ManifestEntry("a.txt", "file", 1, 1, "sha256:ABC")),
        )
        assertTrue(
            validateFileV4Manifest(invalidChecksum, buildFileV4Summary(invalidChecksum, 0))
                .any { "invalid file metadata" in it },
        )
    }

    @Test
    fun pathAndManifestLimitsRejectDepthLengthCountAndByteOverflow() {
        assertTrue(validateFileV4Path(List(65) { "a" }.joinToString("/"))?.contains("segment count") == true)
        assertTrue(validateFileV4Path("a".repeat(256))?.contains("segment") == true)
        assertTrue(validateFileV4Path(List(5) { "a".repeat(220) }.joinToString("/"))?.contains("too long") == true)
        assertTrue(validateFileV4Path("e\u0301.txt")?.contains("NFC") == true)

        val overflowing = FileV4Manifest(
            listOf(
                FileV4ManifestEntry("first.bin", "file", Long.MAX_VALUE, 1, "none:none"),
                FileV4ManifestEntry("second.bin", "file", 1, 1, "none:none"),
            ),
        )
        val overflowSummary = FileV4Summary(
            2,
            listOf(
                FileV4TopLevel("first.bin", "file", Long.MAX_VALUE),
                FileV4TopLevel("second.bin", "file", 1),
            ),
            2,
            0,
            0,
            0,
        )
        assertTrue(validateFileV4Manifest(overflowing, overflowSummary).contains("total bytes overflow"))
        assertTrue(runCatching { buildFileV4Summary(overflowing, 0) }.isFailure)

        val entries = List(FILE_V4_MAX_ENTRIES + 1) { index -> FileV4ManifestEntry("d$index", "dir") }
        val oversized = FileV4Manifest(entries)
        val oversizedSummary = FileV4Summary(
            topLevelCount = entries.size,
            topLevel = entries.take(32).map { FileV4TopLevel(it.path, "dir", 0) },
            fileCount = 0,
            dirCount = entries.size,
            totalBytes = 0,
            skippedCount = 0,
        )
        assertTrue(validateFileV4Manifest(oversized, oversizedSummary).contains("manifest has too many entries"))
    }

    @Test
    fun manifestSummaryIncludesExplicitEmptyDirectories() {
        val manifest = FileV4Manifest(
            listOf(
                FileV4ManifestEntry("Tree", "dir"),
                FileV4ManifestEntry("Tree/empty", "dir"),
                FileV4ManifestEntry("Tree/a.txt", "file", 3, 100, "none:none"),
                FileV4ManifestEntry("notes.txt", "file", 5, 101, "none:none"),
            ),
        )
        val summary = buildFileV4Summary(manifest, skippedCount = 1)
        assertEquals(2, summary.topLevelCount)
        assertEquals(2, summary.fileCount)
        assertEquals(2, summary.dirCount)
        assertEquals(8, summary.totalBytes)
        assertEquals(3, summary.topLevel.first().size)
        assertTrue(validateFileV4Manifest(manifest, summary).isEmpty())
    }

    @Test
    fun filesystemOfferPolicyBindsDeviceCorrelationKindAndAuthorizationLifetime() {
        val directory = FileV4Summary(1, listOf(FileV4TopLevel("Tree", "dir", 0)), 0, 1, 0, 0)
        assertTrue(matchesFileV4TopLevelKind(directory, "dir"))
        assertFalse(matchesFileV4TopLevelKind(directory, "file"))
        assertTrue(isFileV4AuthorizationFresh(1_000, 61_000, 60_000))
        assertFalse(isFileV4AuthorizationFresh(1_000, 61_001, 60_000))
        assertFalse(isFileV4AuthorizationFresh(2_000, 1_000, 60_000))
        assertTrue(isFileV4AuthorizationBound("device", "request", 1_000, "device", "request", 61_000, 60_000))
        assertFalse(isFileV4AuthorizationBound("device", "request", 1_000, "attacker", "request", 61_000, 60_000))
        assertFalse(isFileV4AuthorizationBound("device", "request", 1_000, "device", "other", 61_000, 60_000))
        assertFalse(isFileV4AuthorizationBound("device", "request", 1_000, "device", null, 61_000, 60_000))
        assertFalse(isFileV4AuthorizationBound("device", "request", 1_000, "device", "request", 61_001, 60_000))
    }

    @Test
    fun reliableControlExcludesReceiptsAndProgress() {
        assertTrue(isFileV4Reliable(FILE_V4_OFFER))
        assertFalse(isFileV4Reliable(FILE_V4_RECEIPT))
        assertFalse(isFileV4Reliable(FILE_V4_PROGRESS))
        assertFalse(isFileV4Reliable("file.v3.offer"))

        val progress = FileV4ProgressPayload(UUID.randomUUID().toString(), 123)
        val encoded = Json.encodeToString(progress)
        assertFalse("messageId" in encoded)
        assertEquals(123L, Json.decodeFromString<FileV4ProgressPayload>(encoded).receivedBytes)
    }

    @Test
    fun receiverMachineIgnoresCancelDuringPublication() {
        val sessionId = UUID.randomUUID().toString()
        val machine = FileV4ReceiverSessionMachine(sessionId, UUID.randomUUID().toString(), 0)
        machine.accept()
        machine.ready(listOf("lan"), 1)
        assertTrue(machine.selectRoute(1, lanAvailable = true, tunnelAvailable = false) is FileV4RouteDecision.Start)
        machine.connected()
        machine.progress(12, 2)
        machine.beginPublishing()
        assertTrue(machine.cancel("colink:transfer.user_cancelled.v1").single() is FileV4SessionEffect.CancelIgnoredDuringPublication)
        machine.beginFinalizing()
        machine.complete()
        assertEquals(FileV4State.Completed, machine.snapshot.state)
    }
}
