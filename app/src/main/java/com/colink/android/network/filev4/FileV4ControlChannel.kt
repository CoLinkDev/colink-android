package com.colink.android.network.filev4

import com.colink.android.network.message.BusinessEnvelope
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Transport binding and protocol encoding around the transport-independent reliable outbox. */
internal class FileV4ControlChannel(
    scope: CoroutineScope,
    private val json: Json,
    scheduler: FileV4ControlScheduler,
) {
    private var transport: (suspend (String, BusinessEnvelope, String?, String?) -> Result<String>)? = null
    private val delivery = FileV4ReliableDelivery(
        scope = scope,
        scheduler = scheduler,
        send = { message ->
            val currentTransport = transport
                ?: return@FileV4ReliableDelivery Result.failure(
                    IllegalStateException("File v4 control transport is not attached"),
                )
            currentTransport(
                message.peerDeviceId,
                BusinessEnvelope(message.type, message.payload),
                message.correlationId,
                null,
            ).map { Unit }
        },
    )

    fun attach(send: suspend (String, BusinessEnvelope, String?, String?) -> Result<String>) {
        transport = send
    }

    fun receipt(peerDeviceId: String, payload: FileV4ReceiptPayload): Boolean =
        delivery.receipt(peerDeviceId, payload)

    fun inbound(
        sessionId: String,
        messageId: String,
        sessionExists: Boolean,
        isOffer: Boolean,
    ): FileV4InboundDisposition = delivery.inbound(sessionId, messageId, sessionExists, isOffer)

    fun tombstone(sessionId: String) {
        delivery.tombstone(sessionId)
    }

    suspend fun sendReceipt(
        peerDeviceId: String,
        sessionId: String,
        messageId: String,
        unknownSession: Boolean,
    ) {
        val currentTransport = transport ?: return
        val payload = FileV4ReceiptPayload(sessionId, messageId, true.takeIf { unknownSession })
        currentTransport(
            peerDeviceId,
            BusinessEnvelope(
                FILE_V4_RECEIPT,
                json.encodeToJsonElement(FileV4ReceiptPayload.serializer(), payload),
            ),
            null,
            null,
        )
    }

    suspend fun <T> sendBestEffort(
        peerDeviceId: String,
        type: String,
        payload: T,
        serializer: KSerializer<T>,
    ) {
        val currentTransport = transport ?: return
        currentTransport(
            peerDeviceId,
            BusinessEnvelope(type, json.encodeToJsonElement(serializer, payload)),
            null,
            null,
        )
    }

    suspend fun <T> deliver(
        peerDeviceId: String,
        directionForSession: (String) -> FileV4ControlDirection,
        type: String,
        payload: T,
        serializer: KSerializer<T>,
        correlationId: String? = null,
        retry: Boolean = true,
        deadlineAtMillis: Long? = null,
    ): FileV4ControlDelivery {
        val payloadElement = json.encodeToJsonElement(serializer, payload)
        val objectValue = payloadElement.jsonObject
        val sessionId = requireNotNull(objectValue["sessionId"]?.jsonPrimitive?.content)
        val messageId = requireNotNull(objectValue["messageId"]?.jsonPrimitive?.content)
        val outcome = delivery.deliver(
            FileV4ReliableMessage(
                peerDeviceId = peerDeviceId,
                direction = directionForSession(sessionId),
                type = type,
                sessionId = sessionId,
                messageId = messageId,
                payload = payloadElement,
                correlationId = correlationId,
            ),
            retry = retry,
            deadlineAtMillis = deadlineAtMillis,
        )
        return FileV4ControlDelivery(sessionId, outcome)
    }
}

internal data class FileV4ControlDelivery(
    val sessionId: String,
    val outcome: FileV4DeliveryOutcome,
)
