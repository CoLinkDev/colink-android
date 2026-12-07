package com.colink.android.network.filev4

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FileV4ResultBuilderTest {
    @Test
    fun destinationExistsIsTopLevelReason() {
        val publication = publication("failed", 0).copy(
            failures = listOf(FileV4Failure(0, "colink:transfer.destination_exists.v1")),
        )
        val result = buildFileV4Result("session", "message", publication)
        assertEquals("failed", result.outcome)
        assertEquals("colink:transfer.destination_exists.v1", result.reason)
    }

    @Test
    fun interruptedReasonTakesPrecedenceOverDestinationExists() {
        val publication = publication("failed", 0).copy(
            failures = listOf(FileV4Failure(0, "colink:transfer.destination_exists.v1")),
            reason = "colink:transfer.destination_exists.v1",
        )
        val result = buildFileV4Result("session", "message", publication,
            interruptedReason = "colink:transfer.storage_full.v1")
        assertEquals("colink:transfer.storage_full.v1", result.reason)
    }

    @Test
    fun destinationExistsSurvivesTruncatedEntryFailures() {
        val publication = publication("failed", 0).copy(reason = "colink:transfer.destination_exists.v1")
        val result = buildFileV4Result("session", "message", publication)
        assertEquals("colink:transfer.destination_exists.v1", result.reason)
        assertEquals(publication.failures, result.failures)
    }

    @Test
    fun successPreservesCountsFailuresAndHasNoReason() {
        val publication = publication(outcome = "success", succeededBytes = 12)

        val result = buildFileV4Result("session", "message", publication)

        assertEquals("success", result.outcome)
        assertNull(result.reason)
        assertEquals(publication.counts, result.counts)
        assertEquals(publication.failures, result.failures)
        assertEquals(publication.failuresTruncated, result.failuresTruncated)
        assertEquals(12, publication.succeededBytes)
    }

    @Test
    fun interruptedSuccessBecomesPartialWithSpecificReason() {
        val result = buildFileV4Result(
            sessionId = "session",
            messageId = "message",
            publication = publication(outcome = "success", succeededBytes = 7),
            interruptedReason = "colink:transfer.route_failed.v1",
            message = "route stopped",
        )

        assertEquals("partial", result.outcome)
        assertEquals("colink:transfer.route_failed.v1", result.reason)
        assertEquals("route stopped", result.message)
    }

    @Test
    fun publicationFailureGetsGenericReasonWithoutOverridingSpecificReason() {
        val generic = buildFileV4Result("session", "message", publication(outcome = "failed", succeededBytes = 0))
        assertEquals("failed", generic.outcome)
        assertEquals("colink:transfer.generic.v1", generic.reason)

        val specific = buildFileV4Result(
            "session",
            "message",
            publication(outcome = "partial", succeededBytes = 1),
            interruptedReason = "colink:transfer.checksum_mismatch.v1",
        )
        assertEquals("partial", specific.outcome)
        assertEquals("colink:transfer.checksum_mismatch.v1", specific.reason)
    }

    private fun publication(outcome: String, succeededBytes: Long) = FileV4Publication(
        outcome = outcome,
        published = emptyList(),
        counts = FileV4ResultCounts(files = 2, dirs = 1, succeededFiles = 1, failedFiles = 1, failedDirs = 0),
        failures = listOf(FileV4Failure(1, "colink:transfer.write_failed.v1")),
        failuresTruncated = true,
        succeededBytes = succeededBytes,
    )
}
