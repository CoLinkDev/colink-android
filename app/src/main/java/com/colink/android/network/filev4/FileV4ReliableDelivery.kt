package com.colink.android.network.filev4

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement

/** Monotonic time and suspension are injected so control delivery is deterministic under virtual time. */
interface FileV4ControlScheduler {
    fun nowMillis(): Long
    suspend fun <T> await(value: Deferred<T>, timeoutMillis: Long): T?
    suspend fun delay(millis: Long)
}

object SystemFileV4ControlScheduler : FileV4ControlScheduler {
    override fun nowMillis(): Long = System.currentTimeMillis()

    override suspend fun <T> await(value: Deferred<T>, timeoutMillis: Long): T? =
        withTimeoutOrNull(timeoutMillis) { value.await() }

    override suspend fun delay(millis: Long): Unit = kotlinx.coroutines.delay(millis)
}

enum class FileV4ControlDirection { SenderToReceiver, ReceiverToSender }

class FileV4DeliveryException(val reason: String) : IllegalStateException(reason)

data class FileV4ReliableMessage(
    val peerDeviceId: String,
    val direction: FileV4ControlDirection,
    val type: String,
    val sessionId: String,
    val messageId: String,
    val payload: JsonElement,
    val correlationId: String? = null,
)

sealed interface FileV4DeliveryOutcome {
    data object Acknowledged : FileV4DeliveryOutcome
    data object Sent : FileV4DeliveryOutcome
    data object UnknownSession : FileV4DeliveryOutcome
    data object DeadlineExceeded : FileV4DeliveryOutcome
}

enum class FileV4InboundDisposition { Process, Duplicate, UnknownSession }

/**
 * Transport-independent reliable control channel.
 *
 * Non-cancel messages are stop-and-wait per session and direction. Cancel bypasses that queue, so
 * it can terminate a session while another control message is waiting for a receipt.
 */
class FileV4ReliableDelivery(
    private val scope: CoroutineScope,
    private val scheduler: FileV4ControlScheduler = SystemFileV4ControlScheduler,
    private val send: suspend (FileV4ReliableMessage) -> Result<Unit>,
    private val retryDelaysMillis: LongArray = longArrayOf(2_000, 4_000, 8_000, 16_000, 30_000),
    private val deliveryDeadlineMillis: Long = 120_000,
    private val tombstoneMillis: Long = 120_000,
) {
    private val pendingReceipts = ConcurrentHashMap<FileV4ReceiptKey, CompletableDeferred<FileV4ReceiptPayload>>()
    private val outboxLocks = ConcurrentHashMap<FileV4OutboxKey, Mutex>()
    private val processed = ConcurrentHashMap<String, MutableSet<String>>()
    private val tombstones = ConcurrentHashMap<String, MutableSet<String>>()

    suspend fun deliver(
        message: FileV4ReliableMessage,
        retry: Boolean = true,
        deadlineAtMillis: Long? = null,
    ): FileV4DeliveryOutcome {
        val operation: suspend () -> FileV4DeliveryOutcome = {
            deliverUnlocked(message, retry, deadlineAtMillis)
        }
        return if (message.type == FILE_V4_CANCEL) {
            operation()
        } else {
            outboxLocks.getOrPut(outboxKey(message)) { Mutex() }.withLock { operation() }
        }
    }

    fun receipt(peerDeviceId: String, payload: FileV4ReceiptPayload): Boolean {
        val entry = pendingReceipts.entries.firstOrNull { (key, _) ->
            key.peerDeviceId == peerDeviceId &&
                key.sessionId == payload.sessionId &&
                key.messageId == payload.messageId
        } ?: return false
        return entry.value.complete(payload)
    }

    /** Classifies an inbound message independently of the transport on which it arrived. */
    fun inbound(
        sessionId: String,
        messageId: String,
        sessionExists: Boolean,
        isOffer: Boolean,
    ): FileV4InboundDisposition {
        tombstones[sessionId]?.let { messages ->
            messages.add(messageId)
            return FileV4InboundDisposition.Duplicate
        }
        if (!sessionExists && !isOffer) return FileV4InboundDisposition.UnknownSession
        val messages = processed.getOrPut(sessionId) { ConcurrentHashMap.newKeySet() }
        if (sessionExists && isOffer) {
            messages.add(messageId)
            return FileV4InboundDisposition.Duplicate
        }
        return if (messages.add(messageId)) {
            FileV4InboundDisposition.Process
        } else {
            FileV4InboundDisposition.Duplicate
        }
    }

    fun tombstone(sessionId: String) {
        processed.remove(sessionId)
        tombstones[sessionId] = ConcurrentHashMap.newKeySet()
        scope.launch {
            scheduler.delay(tombstoneMillis)
            tombstones.remove(sessionId)
            outboxLocks.keys.removeAll { it.sessionId == sessionId }
        }
    }

    fun isTombstoned(sessionId: String): Boolean = tombstones.containsKey(sessionId)

    private suspend fun deliverUnlocked(
        message: FileV4ReliableMessage,
        retry: Boolean,
        deadlineAtMillis: Long?,
    ): FileV4DeliveryOutcome {
        val receipt = CompletableDeferred<FileV4ReceiptPayload>()
        val key = FileV4ReceiptKey(
            peerDeviceId = message.peerDeviceId,
            sessionId = message.sessionId,
            messageId = message.messageId,
            direction = message.direction,
        )
        pendingReceipts[key] = receipt
        val deadline = deadlineAtMillis ?: (scheduler.nowMillis() + deliveryDeadlineMillis)
        var attempt = 0
        try {
            while (true) {
                val remainingBeforeSend = deadline - scheduler.nowMillis()
                if (remainingBeforeSend <= 0) return FileV4DeliveryOutcome.DeadlineExceeded
                send(message)
                if (!retry) return FileV4DeliveryOutcome.Sent
                val remaining = deadline - scheduler.nowMillis()
                if (remaining <= 0) return FileV4DeliveryOutcome.DeadlineExceeded
                val wait = minOf(retryDelaysMillis[minOf(attempt, retryDelaysMillis.lastIndex)], remaining)
                val received = scheduler.await(receipt, wait)
                if (received != null) {
                    return if (received.unknownSession == true) {
                        FileV4DeliveryOutcome.UnknownSession
                    } else {
                        FileV4DeliveryOutcome.Acknowledged
                    }
                }
                if (scheduler.nowMillis() >= deadline) return FileV4DeliveryOutcome.DeadlineExceeded
                attempt++
            }
        } finally {
            pendingReceipts.remove(key, receipt)
        }
    }

    private fun outboxKey(message: FileV4ReliableMessage): FileV4OutboxKey =
        FileV4OutboxKey(message.peerDeviceId, message.sessionId, message.direction)
}

private data class FileV4OutboxKey(
    val peerDeviceId: String,
    val sessionId: String,
    val direction: FileV4ControlDirection,
)

private data class FileV4ReceiptKey(
    val peerDeviceId: String,
    val sessionId: String,
    val messageId: String,
    val direction: FileV4ControlDirection,
)
