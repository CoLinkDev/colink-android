package com.colink.android.data.remote.dto

import kotlinx.serialization.Serializable

@Serializable
data class TunnelAvailabilityResponseDto(
    val available: Boolean,
)

@Serializable
data class TunnelAllocationRequestDto(
    val peerDeviceId: String,
    val requestId: String,
)

@Serializable
data class TunnelAllocationResponseDto(
    val tunnelId: String,
    val nodeUrl: String,
    val ticket: String,
    val ticketExpiresInMs: Long,
    val exchangeExpiresInMs: Long,
)

@Serializable
data class TunnelTicketResponseDto(
    val tunnelId: String,
    val nodeUrl: String,
    val ticket: String,
    val ticketExpiresInMs: Long,
    val exchangeExpiresInMs: Long,
)
