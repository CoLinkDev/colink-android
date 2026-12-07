package com.colink.android.network.filev4

import com.colink.android.network.filesystem.AuthorizedUploadDestination

data class FileV4IncomingOfferPolicy(
    val autoAccept: Boolean = false,
    val uploadDestination: AuthorizedUploadDestination? = null,
    val rejectReason: String? = null,
    val rejectMessage: String? = null,
)

fun matchesFileV4TopLevelKind(summary: FileV4Summary, expectedKind: String): Boolean =
    summary.topLevelCount == 1 && summary.topLevel.singleOrNull()?.kind == expectedKind

fun isFileV4AuthorizationFresh(authorizedAt: Long, now: Long, lifetimeMillis: Long): Boolean =
    authorizedAt <= now && now - authorizedAt <= lifetimeMillis

fun isFileV4AuthorizationBound(
    authorizedDeviceId: String,
    authorizedCorrelationId: String,
    authorizedAt: Long,
    fromDeviceId: String,
    correlationId: String?,
    now: Long,
    lifetimeMillis: Long,
): Boolean =
    authorizedDeviceId == fromDeviceId &&
        authorizedCorrelationId == correlationId &&
        isFileV4AuthorizationFresh(authorizedAt, now, lifetimeMillis)
