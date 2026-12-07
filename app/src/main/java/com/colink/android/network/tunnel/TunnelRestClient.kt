package com.colink.android.network.tunnel

import com.colink.android.data.local.db.entity.TrafficEventEntity
import com.colink.android.data.remote.api.TunnelApi
import com.colink.android.developer.DeveloperFaultManager
import com.colink.android.developer.TrafficMonitor
import com.colink.android.developer.TunnelRestOperation
import com.colink.android.data.remote.api.apiEndpoint
import com.colink.android.data.remote.dto.ApiEnvelope
import com.colink.android.data.remote.dto.TunnelAllocationRequestDto
import com.colink.android.data.remote.dto.TunnelAllocationResponseDto
import com.colink.android.data.remote.dto.TunnelAvailabilityResponseDto
import com.colink.android.data.remote.dto.TunnelTicketResponseDto
import java.net.URI
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import retrofit2.Response

@Singleton
class TunnelRestClient @Inject constructor(
    private val api: TunnelApi,
    private val json: Json,
    private val signer: TunnelRequestSigner,
    private val developerFaultManager: DeveloperFaultManager? = null,
    private val trafficMonitor: TrafficMonitor? = null,
) {
    internal var clock: TunnelClock = SystemTunnelClock

    suspend fun availability(
        serverUrl: String,
        accessToken: String,
        identity: TunnelRequestIdentity,
    ): TunnelAvailabilityResult {
        val target = "/api/v1/tunnels/availability"
        injectedFailure(TunnelRestOperation.Availability, "GET", target)?.let {
            if (it == TunnelException.UnsupportedCapability) return TunnelAvailabilityResult.Unsupported
            throw it
        }
        val response = call {
            api.availability(
                url = apiEndpoint(serverUrl, target),
                authorization = bearer(accessToken),
                signedHeaders = signedHeaders("GET", target, identity, EMPTY_BODY),
            )
        }
        val envelope = decodeResponse(
            response = response,
            serializer = TunnelAvailabilityResponseDto.serializer(),
            unsupportedAsNull = true,
        ) ?: return TunnelAvailabilityResult.Unsupported
        val data = envelope.requireSuccessfulData(response.code())
        return TunnelAvailabilityResult.Supported(TunnelAvailability(data.available))
    }

    suspend fun allocate(
        serverUrl: String,
        accessToken: String,
        identity: TunnelRequestIdentity,
        peerDeviceId: String,
        requestId: String = UUID.randomUUID().toString(),
        maxAttempts: Int = 3,
    ): TunnelAllocation {
        require(maxAttempts >= 1) { "maxAttempts must be positive" }
        requireCanonicalUuid(identity.deviceId, "deviceId")
        requireCanonicalUuid(peerDeviceId, "peerDeviceId")
        requireCanonicalUuid(requestId, "requestId")
        require(identity.deviceId != peerDeviceId) { "peerDeviceId must differ from deviceId" }
        val body = json.encodeToString(TunnelAllocationRequestDto(peerDeviceId, requestId)).encodeToByteArray()
        val target = "/api/v1/tunnels"

        var lastTransport: TunnelException.Transport? = null
        repeat(maxAttempts) { attempt ->
            try {
                injectedFailure(TunnelRestOperation.Allocate, "POST", target)?.let { throw it }
                val response = call {
                    api.allocate(
                        url = apiEndpoint(serverUrl, target),
                        authorization = bearer(accessToken),
                        signedHeaders = signedHeaders("POST", target, identity, body),
                        request = body.toRequestBody(JSON_MEDIA_TYPE),
                    )
                }
                val receivedAt = clock.monotonicTimeMillis()
                val dto = requireNotNull(
                    decodeResponse(response, TunnelAllocationResponseDto.serializer()),
                ).requireSuccessfulData(response.code())
                val allowPlainWs = tunnelServerAllowsPlainWs(serverUrl)
                return dto.toAllocation(requestId, receivedAt, allowPlainWs)
            } catch (error: TunnelException.Transport) {
                lastTransport = error
                if (attempt == maxAttempts - 1) throw error
            }
        }
        throw checkNotNull(lastTransport)
    }

    suspend fun ticket(
        serverUrl: String,
        accessToken: String,
        identity: TunnelRequestIdentity,
        tunnelId: String,
    ): TunnelTicket {
        requireCanonicalUuid(tunnelId, "tunnelId")
        val target = "/api/v1/tunnels/$tunnelId/tickets"
        injectedFailure(TunnelRestOperation.Ticket, "POST", target)?.let { throw it }
        val response = call {
            api.ticket(
                url = apiEndpoint(serverUrl, target),
                authorization = bearer(accessToken),
                signedHeaders = signedHeaders("POST", target, identity, EMPTY_BODY),
            )
        }
        val receivedAt = clock.monotonicTimeMillis()
        val dto = requireNotNull(
            decodeResponse(response, TunnelTicketResponseDto.serializer()),
        ).requireSuccessfulData(response.code())
        val allowPlainWs = tunnelServerAllowsPlainWs(serverUrl)
        return dto.toTicket(receivedAt, allowPlainWs)
    }

    suspend fun cancel(
        serverUrl: String,
        accessToken: String,
        identity: TunnelRequestIdentity,
        tunnelId: String,
    ) {
        requireCanonicalUuid(tunnelId, "tunnelId")
        val target = "/api/v1/tunnels/$tunnelId"
        injectedFailure(TunnelRestOperation.Cancel, "DELETE", target)?.let { throw it }
        val response = call {
            api.cancel(
                url = apiEndpoint(serverUrl, target),
                authorization = bearer(accessToken),
                signedHeaders = signedHeaders("DELETE", target, identity, EMPTY_BODY),
            )
        }
        requireNotNull(
            decodeResponse(response, kotlinx.serialization.json.JsonElement.serializer()),
        )
    }

    private fun injectedFailure(
        operation: TunnelRestOperation,
        method: String,
        target: String,
    ): TunnelException? {
        val error = developerFaultManager?.tunnelRestFailure(operation) ?: return null
        if (trafficMonitor?.isRecording() == true) {
            val status = when (error) {
                is TunnelException.Server -> error.code.toString()
                is TunnelException.Http -> error.status.toString()
                TunnelException.UnsupportedCapability -> "404"
                else -> "failed"
            }
            trafficMonitor.record(
                TrafficEventEntity(
                    createdAt = System.currentTimeMillis(),
                    direction = "out",
                    category = "tunnel",
                    route = "server",
                    kind = "$method $target",
                    sizeBytes = 0,
                    status = status,
                    durationMs = 0,
                    detail = "{\"injected\":true}",
                ),
            )
        }
        return error
    }

    private fun signedHeaders(
        method: String,
        target: String,
        identity: TunnelRequestIdentity,
        body: ByteArray,
    ): Map<String, String> = signer.sign(method, target, identity, body, clock).asMap()

    private suspend fun call(block: suspend () -> Response<ResponseBody>): Response<ResponseBody> =
        try {
            block()
        } catch (error: TunnelException) {
            throw error
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            throw TunnelException.Transport(error)
        }

    private fun <T> decodeResponse(
        response: Response<ResponseBody>,
        serializer: KSerializer<T>,
        unsupportedAsNull: Boolean = false,
    ): ApiEnvelope<T>? {
        val raw = runCatching {
            if (response.isSuccessful) response.body()?.string() else response.errorBody()?.string()
        }.getOrElse { throw TunnelException.Transport(it) }
        val isEnvelope = raw?.let(::isCoLinkEnvelope) == true
        if (response.code() in setOf(404, 405) && !isEnvelope) {
            if (unsupportedAsNull) return null
            throw TunnelException.UnsupportedCapability
        }
        if (!isEnvelope) throw TunnelException.Http(response.code(), response.message())
        val jsonObject = json.parseToJsonElement(checkNotNull(raw)).jsonObject
        val code = checkNotNull(jsonObject["code"]?.jsonPrimitive?.intOrNull)
        val message = jsonObject["message"]?.jsonPrimitive?.content.orEmpty()
        if (!response.isSuccessful || code != 0) {
            val serverTimeMillis = if (code == 2022) {
                jsonObject["data"]?.let { data ->
                    runCatching { data.jsonObject["serverTimeMs"]?.jsonPrimitive?.longOrNull }.getOrNull()
                }
            } else {
                null
            }
            throw TunnelException.Server(
                kind = tunnelServerError(code),
                code = code,
                httpStatus = response.code(),
                serverMessage = message,
                serverTimeMillis = serverTimeMillis,
            )
        }
        return runCatching { json.decodeFromString(ApiEnvelope.serializer(serializer), raw) }
            .getOrElse { throw TunnelException.InvalidResponse("invalid CoLink tunnel response envelope", it) }
    }

    private fun isCoLinkEnvelope(raw: String): Boolean =
        runCatching {
            val value = json.parseToJsonElement(raw) as? JsonObject ?: return false
            value.containsKey("data") &&
                value["code"]?.jsonPrimitive?.let { !it.isString && it.intOrNull != null } == true &&
                value["message"]?.jsonPrimitive?.isString == true
        }.getOrDefault(false)

    private fun <T> ApiEnvelope<T>.requireSuccessfulData(status: Int): T {
        if (code != 0) throw TunnelException.Server(tunnelServerError(code), code, status, message)
        return data ?: throw TunnelException.InvalidResponse("successful tunnel response is missing data")
    }

    private fun TunnelAllocationResponseDto.toAllocation(
        requestId: String,
        receivedAt: Long,
        allowPlainWs: Boolean,
    ): TunnelAllocation {
        validateTicketResponse(allowPlainWs)
        return TunnelAllocation(
            tunnelId = tunnelId,
            nodeUrl = nodeUrl,
            ticket = ticket.requireTicket(),
            ticketDeadlineMillis = deadline(receivedAt, ticketExpiresInMs, "ticketExpiresInMs"),
            exchangeDeadlineMillis = deadline(receivedAt, exchangeExpiresInMs, "exchangeExpiresInMs"),
            requestId = requestId,
            receivedAtMonotonicMillis = receivedAt,
            allowPlainWs = allowPlainWs,
        )
    }

    private fun TunnelTicketResponseDto.toTicket(receivedAt: Long, allowPlainWs: Boolean): TunnelTicket {
        validateTicketResponse(allowPlainWs)
        return TunnelTicket(
            tunnelId = tunnelId,
            nodeUrl = nodeUrl,
            ticket = ticket.requireTicket(),
            ticketDeadlineMillis = deadline(receivedAt, ticketExpiresInMs, "ticketExpiresInMs"),
            exchangeDeadlineMillis = deadline(receivedAt, exchangeExpiresInMs, "exchangeExpiresInMs"),
            allowPlainWs = allowPlainWs,
        )
    }

    private fun TunnelAllocationResponseDto.validateTicketResponse(allowPlainWs: Boolean) {
        requireCanonicalUuid(tunnelId, "tunnelId")
        requireAllowedNodeUrl(nodeUrl, allowPlainWs)
    }

    private fun TunnelTicketResponseDto.validateTicketResponse(allowPlainWs: Boolean) {
        requireCanonicalUuid(tunnelId, "tunnelId")
        requireAllowedNodeUrl(nodeUrl, allowPlainWs)
    }

    private fun deadline(receivedAt: Long, duration: Long, field: String): Long {
        if (duration < 0) throw TunnelException.InvalidResponse("$field must be non-negative")
        return try {
            Math.addExact(receivedAt, duration)
        } catch (error: ArithmeticException) {
            throw TunnelException.InvalidResponse("$field overflows the monotonic deadline", error)
        }
    }

    private fun String.requireTicket(): String =
        takeIf { it.isNotBlank() } ?: throw TunnelException.InvalidResponse("ticket is empty")

    private fun bearer(token: String): String = "Bearer $token"

    private companion object {
        val EMPTY_BODY = ByteArray(0)
        val JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}

internal fun tunnelServerAllowsPlainWs(serverUrl: String): Boolean {
    val scheme = runCatching { URI(serverUrl).scheme?.lowercase() }
        .getOrElse { throw TunnelException.InvalidResponse("server URL is invalid", it) }
    return when (scheme) {
        "http" -> true
        "https" -> false
        else -> throw TunnelException.InvalidResponse("server URL must use http or https")
    }
}

internal fun requireCanonicalUuid(value: String, field: String) {
    val parsed = runCatching { UUID.fromString(value) }.getOrNull()
    require(parsed != null && parsed.toString() == value) {
        "$field must be a lowercase canonical UUID"
    }
}
