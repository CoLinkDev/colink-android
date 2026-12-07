package com.colink.android.network.tunnel

import java.io.IOException
import java.net.URI

const val TUNNEL_WRITE_MESSAGE_BYTES = 64 * 1024
const val TUNNEL_MAX_NODE_MESSAGE_BYTES = 1024 * 1024

data class TunnelAvailability(
    val available: Boolean,
)

sealed interface TunnelAvailabilityResult {
    data class Supported(val availability: TunnelAvailability) : TunnelAvailabilityResult
    data object Unsupported : TunnelAvailabilityResult
}

data class TunnelAllocation(
    val tunnelId: String,
    val nodeUrl: String,
    val ticket: String,
    val ticketDeadlineMillis: Long,
    val exchangeDeadlineMillis: Long,
    val requestId: String,
    val receivedAtMonotonicMillis: Long,
    internal val allowPlainWs: Boolean = false,
) {
    val ticketExpiresInMs: Long get() = ticketDeadlineMillis - receivedAtMonotonicMillis
    val exchangeExpiresInMs: Long get() = exchangeDeadlineMillis - receivedAtMonotonicMillis

    override fun toString(): String =
        "TunnelAllocation(tunnelId=$tunnelId, nodeUrl=$nodeUrl, ticket=<redacted>, " +
            "ticketDeadlineMillis=$ticketDeadlineMillis, " +
            "exchangeDeadlineMillis=$exchangeDeadlineMillis, requestId=$requestId)"
}

data class TunnelTicket(
    val tunnelId: String,
    val nodeUrl: String,
    val ticket: String,
    val ticketDeadlineMillis: Long,
    val exchangeDeadlineMillis: Long,
    internal val allowPlainWs: Boolean = false,
) {
    override fun toString(): String =
        "TunnelTicket(tunnelId=$tunnelId, nodeUrl=$nodeUrl, ticket=<redacted>, " +
            "ticketDeadlineMillis=$ticketDeadlineMillis, " +
            "exchangeDeadlineMillis=$exchangeDeadlineMillis)"
}

enum class TunnelServerError {
    TUNNEL_UNAVAILABLE,
    INVALID_PEER,
    TUNNEL_NOT_FOUND,
    TICKET_EXCHANGE_CLOSED,
    TUNNEL_NODE_UNAVAILABLE,
    TUNNEL_QUOTA_EXCEEDED,
    REQUEST_ID_CONFLICT,
    TUNNEL_ALREADY_PAIRED,
    DEVICE_NOT_FOUND,
    DEVICE_SIGNATURE_INVALID,
    DEVICE_KEY_OUT_OF_SYNC,
    DEVICE_CLOCK_SKEW,
    RATE_LIMITED,
    INVALID_REQUEST,
    UNAUTHORIZED,
    UNKNOWN,
}

enum class TunnelNodeRejection {
    INVALID_TICKET,
    ALREADY_PAIRED_OR_ENDED,
    NODE_UNAVAILABLE,
    UNEXPECTED,
}

enum class TunnelNodeCloseKind {
    NORMAL,
    UNSUPPORTED_DATA,
    POLICY_VIOLATION,
    MESSAGE_TOO_BIG,
    PAIRING_TIMEOUT,
    PEER_CLOSED,
    IDLE_TIMEOUT,
    MAX_DURATION,
    BYTE_LIMIT,
    NODE_DRAINING,
    STALLED,
    REPLACED,
    CANCELLED,
    UNKNOWN_PRIVATE,
    UNEXPECTED,
}

sealed interface TunnelNodeTermination {
    data object Normal : TunnelNodeTermination

    data class Abnormal(
        val code: Int,
        val kind: TunnelNodeCloseKind,
    ) : TunnelNodeTermination

    data class Disconnected(val cause: Throwable) : TunnelNodeTermination
}

sealed class TunnelException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause) {
    abstract val isRetryable: Boolean

    data object UnsupportedCapability :
        TunnelException("tunnels are not supported by this server") {
        override val isRetryable = false
    }

    class Server(
        val kind: TunnelServerError,
        val code: Int,
        val httpStatus: Int,
        val serverMessage: String,
        val serverTimeMillis: Long? = null,
    ) : TunnelException("tunnel API error $code ($httpStatus): $serverMessage") {
        override val isRetryable: Boolean
            get() = kind !in setOf(
                TunnelServerError.INVALID_PEER,
                TunnelServerError.REQUEST_ID_CONFLICT,
                TunnelServerError.DEVICE_SIGNATURE_INVALID,
                TunnelServerError.DEVICE_KEY_OUT_OF_SYNC,
                TunnelServerError.DEVICE_CLOCK_SKEW,
            )
    }

    class Http(
        val status: Int,
        val responseMessage: String,
    ) : TunnelException("unexpected tunnel HTTP response $status: $responseMessage") {
        override val isRetryable = true
    }

    class Transport(cause: Throwable) :
        TunnelException("tunnel transport failed", cause) {
        override val isRetryable = true
    }

    class InvalidResponse(message: String, cause: Throwable? = null) :
        TunnelException(message, cause) {
        override val isRetryable = false
    }

    class Protocol(message: String, cause: Throwable? = null) :
        TunnelException(message, cause) {
        override val isRetryable = true
    }

    class NodeRejected(
        val status: Int,
        val kind: TunnelNodeRejection,
    ) : TunnelException("tunnel node rejected WebSocket upgrade with HTTP $status") {
        override val isRetryable = true
    }

    class NodeClosed(
        val code: Int,
        val kind: TunnelNodeCloseKind,
    ) : TunnelException("tunnel node closed abnormally with code $code") {
        override val isRetryable = true
    }

    class NodeDisconnected(cause: Throwable) :
        TunnelException("tunnel node disconnected abnormally", cause) {
        override val isRetryable = true
    }

    data object Closed : TunnelException("tunnel stream is closed") {
        override val isRetryable = true
    }
}

internal fun requireAllowedNodeUrl(value: String, allowPlainWs: Boolean) {
    val uri = runCatching { URI(value) }
        .getOrElse { throw TunnelException.InvalidResponse("nodeUrl is invalid", it) }
    val allowedScheme = uri.scheme == "wss" || allowPlainWs && uri.scheme == "ws"
    if (!allowedScheme || uri.host.isNullOrBlank() || uri.userInfo != null || uri.fragment != null) {
        val schemes = if (allowPlainWs) "ws or wss" else "wss"
        throw TunnelException.InvalidResponse("nodeUrl must be an absolute $schemes URL without userinfo or fragment")
    }
}

internal fun tunnelServerError(code: Int): TunnelServerError = when (code) {
    7001 -> TunnelServerError.TUNNEL_UNAVAILABLE
    7003 -> TunnelServerError.INVALID_PEER
    7004 -> TunnelServerError.TUNNEL_NOT_FOUND
    7005 -> TunnelServerError.TICKET_EXCHANGE_CLOSED
    7006 -> TunnelServerError.TUNNEL_NODE_UNAVAILABLE
    7007 -> TunnelServerError.TUNNEL_QUOTA_EXCEEDED
    7008 -> TunnelServerError.REQUEST_ID_CONFLICT
    7009 -> TunnelServerError.TUNNEL_ALREADY_PAIRED
    2010 -> TunnelServerError.DEVICE_NOT_FOUND
    2020 -> TunnelServerError.DEVICE_SIGNATURE_INVALID
    2021 -> TunnelServerError.DEVICE_KEY_OUT_OF_SYNC
    2022 -> TunnelServerError.DEVICE_CLOCK_SKEW
    3001 -> TunnelServerError.RATE_LIMITED
    4001, 4002 -> TunnelServerError.INVALID_REQUEST
    1030 -> TunnelServerError.UNAUTHORIZED
    else -> TunnelServerError.UNKNOWN
}

internal fun tunnelNodeRejection(status: Int): TunnelNodeRejection = when (status) {
    401 -> TunnelNodeRejection.INVALID_TICKET
    409 -> TunnelNodeRejection.ALREADY_PAIRED_OR_ENDED
    503 -> TunnelNodeRejection.NODE_UNAVAILABLE
    else -> TunnelNodeRejection.UNEXPECTED
}

internal fun tunnelNodeCloseKind(code: Int): TunnelNodeCloseKind = when (code) {
    1000 -> TunnelNodeCloseKind.NORMAL
    1003 -> TunnelNodeCloseKind.UNSUPPORTED_DATA
    1008 -> TunnelNodeCloseKind.POLICY_VIOLATION
    1009 -> TunnelNodeCloseKind.MESSAGE_TOO_BIG
    4001 -> TunnelNodeCloseKind.PAIRING_TIMEOUT
    4002 -> TunnelNodeCloseKind.PEER_CLOSED
    4003 -> TunnelNodeCloseKind.IDLE_TIMEOUT
    4004 -> TunnelNodeCloseKind.MAX_DURATION
    4005 -> TunnelNodeCloseKind.BYTE_LIMIT
    4006 -> TunnelNodeCloseKind.NODE_DRAINING
    4007 -> TunnelNodeCloseKind.STALLED
    4008 -> TunnelNodeCloseKind.REPLACED
    4009 -> TunnelNodeCloseKind.CANCELLED
    in 4000..4999 -> TunnelNodeCloseKind.UNKNOWN_PRIVATE
    else -> TunnelNodeCloseKind.UNEXPECTED
}
