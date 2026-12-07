package com.colink.android.network.filev4

import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FileV4ReliableDeliveryTest {
    @Test
    fun retransmitsWithBackoffUntilReceipt() = runTest {
        val transmissionTimes = mutableListOf<Long>()
        lateinit var delivery: FileV4ReliableDelivery
        val message = message()
        delivery = delivery { sent ->
            transmissionTimes += testScheduler.currentTime
            if (transmissionTimes.size == 2) {
                delivery.receipt(sent.peerDeviceId, receipt(sent))
            }
            Result.success(Unit)
        }

        assertEquals(FileV4DeliveryOutcome.Acknowledged, delivery.deliver(message))
        assertEquals(listOf(0L, 100L), transmissionTimes)
    }

    @Test
    fun deadlineIsExactWhenReceiptsAreLost() = runTest {
        val transmissionTimes = mutableListOf<Long>()
        val delivery = delivery(deadlineMillis = 250) {
            transmissionTimes += testScheduler.currentTime
            Result.success(Unit)
        }

        assertEquals(FileV4DeliveryOutcome.DeadlineExceeded, delivery.deliver(message()))
        assertEquals(listOf(0L, 100L, 200L), transmissionTimes)
        assertEquals(250L, testScheduler.currentTime)
    }

    @Test
    fun abandoningDeliveryStopsRetransmissionAndReleasesOutboxImmediately() = runTest {
        val sent = mutableListOf<FileV4ReliableMessage>()
        val delivery = delivery(deadlineMillis = 10_000) { message ->
            sent += message
            Result.success(Unit)
        }
        val abandoned = message()
        val replacement = message(messageId = UUID.randomUUID().toString())

        val abandonedJob = async { delivery.deliver(abandoned) }
        runCurrent()
        assertEquals(listOf(abandoned.messageId), sent.map { it.messageId })
        abandonedJob.cancel()
        runCurrent()

        val replacementJob = async { delivery.deliver(replacement) }
        runCurrent()
        assertEquals(listOf(abandoned.messageId, replacement.messageId), sent.map { it.messageId })
        advanceTimeBy(500)
        runCurrent()
        assertEquals(1, sent.count { it.messageId == abandoned.messageId })
        assertTrue(delivery.receipt("peer", receipt(replacement)))
        assertEquals(FileV4DeliveryOutcome.Acknowledged, replacementJob.await())
    }

    @Test
    fun supersededDeadlineReleasesOutboxAndIgnoresLateReceipt() = runTest {
        val sent = mutableListOf<FileV4ReliableMessage>()
        val delivery = delivery(deadlineMillis = 1_000) { message ->
            sent += message
            Result.success(Unit)
        }
        val superseded = message()
        val replacement = message(messageId = UUID.randomUUID().toString())

        assertEquals(
            FileV4DeliveryOutcome.DeadlineExceeded,
            delivery.deliver(superseded, deadlineAtMillis = 150),
        )
        assertFalse(delivery.receipt("peer", receipt(superseded)))
        val replacementResult = async { delivery.deliver(replacement) }
        runCurrent()
        assertEquals(replacement.messageId, sent.last().messageId)
        assertTrue(delivery.receipt("peer", receipt(replacement)))
        assertEquals(FileV4DeliveryOutcome.Acknowledged, replacementResult.await())
    }

    @Test
    fun stopAndWaitSerializesOneSessionDirection() = runTest {
        val sent = mutableListOf<FileV4ReliableMessage>()
        val delivery = delivery { message -> sent += message; Result.success(Unit) }
        val firstMessage = message(messageId = UUID.randomUUID().toString())
        val secondMessage = message(messageId = UUID.randomUUID().toString())

        val first = async { delivery.deliver(firstMessage) }
        runCurrent()
        val second = async { delivery.deliver(secondMessage) }
        runCurrent()
        assertEquals(listOf(firstMessage.messageId), sent.map { it.messageId })

        assertTrue(delivery.receipt("peer", receipt(firstMessage)))
        runCurrent()
        assertEquals(listOf(firstMessage.messageId, secondMessage.messageId), sent.map { it.messageId })
        assertTrue(delivery.receipt("peer", receipt(secondMessage)))
        runCurrent()

        assertEquals(FileV4DeliveryOutcome.Acknowledged, first.await())
        assertEquals(FileV4DeliveryOutcome.Acknowledged, second.await())
    }

    @Test
    fun oppositeDirectionsAndCancelBypassBlockedOutbox() = runTest {
        val sent = mutableListOf<FileV4ReliableMessage>()
        val delivery = delivery { message -> sent += message; Result.success(Unit) }
        val blocked = message()
        val reverse = message(
            messageId = UUID.randomUUID().toString(),
            direction = FileV4ControlDirection.ReceiverToSender,
        )
        val cancel = message(messageId = UUID.randomUUID().toString(), type = FILE_V4_CANCEL)

        val blockedResult = async { delivery.deliver(blocked) }
        runCurrent()
        val reverseResult = async { delivery.deliver(reverse) }
        val cancelResult = async { delivery.deliver(cancel, retry = false) }
        runCurrent()

        assertEquals(setOf(blocked.messageId, reverse.messageId, cancel.messageId), sent.map { it.messageId }.toSet())
        assertEquals(FileV4DeliveryOutcome.Sent, cancelResult.await())
        assertTrue(delivery.receipt("peer", receipt(blocked)))
        assertTrue(delivery.receipt("peer", receipt(reverse)))
        runCurrent()
        assertEquals(FileV4DeliveryOutcome.Acknowledged, blockedResult.await())
        assertEquals(FileV4DeliveryOutcome.Acknowledged, reverseResult.await())
    }

    @Test
    fun receiptMustComeFromBoundPeerAndUnknownSessionIsReported() = runTest {
        lateinit var delivery: FileV4ReliableDelivery
        val message = message()
        delivery = delivery { Result.success(Unit) }
        val result = async { delivery.deliver(message) }
        runCurrent()

        assertFalse(delivery.receipt("other-peer", receipt(message)))
        assertTrue(delivery.receipt("peer", receipt(message, unknownSession = true)))
        runCurrent()
        assertEquals(FileV4DeliveryOutcome.UnknownSession, result.await())
    }

    @Test
    fun deduplicatesAcrossTransportsAndExpiresTombstones() = runTest {
        val delivery = delivery { Result.success(Unit) }
        val sessionId = UUID.randomUUID().toString()
        val firstId = UUID.randomUUID().toString()
        val secondId = UUID.randomUUID().toString()

        assertEquals(FileV4InboundDisposition.Process, delivery.inbound(sessionId, secondId, true, false))
        assertEquals(FileV4InboundDisposition.Process, delivery.inbound(sessionId, firstId, true, false))
        assertEquals(FileV4InboundDisposition.Duplicate, delivery.inbound(sessionId, secondId, true, false))
        delivery.tombstone(sessionId)
        assertTrue(delivery.isTombstoned(sessionId))
        assertEquals(
            FileV4InboundDisposition.Duplicate,
            delivery.inbound(sessionId, UUID.randomUUID().toString(), false, false),
        )

        advanceTimeBy(120)
        runCurrent()
        assertFalse(delivery.isTombstoned(sessionId))
        assertEquals(
            FileV4InboundDisposition.UnknownSession,
            delivery.inbound(sessionId, UUID.randomUUID().toString(), false, false),
        )
    }

    @Test
    fun duplicateOfferCannotRecreateKnownOrTombstonedSession() = runTest {
        val delivery = delivery { Result.success(Unit) }
        val sessionId = UUID.randomUUID().toString()

        assertEquals(
            FileV4InboundDisposition.Duplicate,
            delivery.inbound(sessionId, UUID.randomUUID().toString(), sessionExists = true, isOffer = true),
        )
        delivery.tombstone(sessionId)
        assertEquals(
            FileV4InboundDisposition.Duplicate,
            delivery.inbound(sessionId, UUID.randomUUID().toString(), sessionExists = false, isOffer = true),
        )
    }

    private fun kotlinx.coroutines.test.TestScope.delivery(
        deadlineMillis: Long = 1_000,
        send: suspend (FileV4ReliableMessage) -> Result<Unit>,
    ) = FileV4ReliableDelivery(
        scope = this,
        scheduler = TestScheduler(testScheduler),
        send = send,
        retryDelaysMillis = longArrayOf(100, 100, 100),
        deliveryDeadlineMillis = deadlineMillis,
        tombstoneMillis = 120,
    )

    private fun message(
        messageId: String = UUID.randomUUID().toString(),
        direction: FileV4ControlDirection = FileV4ControlDirection.SenderToReceiver,
        type: String = FILE_V4_READY,
    ) = FileV4ReliableMessage(
        peerDeviceId = "peer",
        direction = direction,
        type = type,
        sessionId = SESSION_ID,
        messageId = messageId,
        payload = JsonObject(emptyMap()),
    )

    private fun receipt(message: FileV4ReliableMessage, unknownSession: Boolean? = null) =
        FileV4ReceiptPayload(message.sessionId, message.messageId, unknownSession)

    private class TestScheduler(private val scheduler: TestCoroutineScheduler) : FileV4ControlScheduler {
        override fun nowMillis(): Long = scheduler.currentTime

        override suspend fun <T> await(value: Deferred<T>, timeoutMillis: Long): T? =
            withTimeoutOrNull(timeoutMillis) { value.await() }

        override suspend fun delay(millis: Long) {
            kotlinx.coroutines.delay(millis)
        }
    }

    private companion object {
        val SESSION_ID: String = UUID.randomUUID().toString()
    }
}
