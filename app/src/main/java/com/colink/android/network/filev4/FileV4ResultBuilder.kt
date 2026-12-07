package com.colink.android.network.filev4

fun buildFileV4Result(
    sessionId: String,
    messageId: String,
    publication: FileV4Publication,
    interruptedReason: String? = null,
    message: String? = null,
): FileV4ResultPayload {
    val outcome = if (interruptedReason != null && publication.outcome == "success") {
        "partial"
    } else {
        publication.outcome
    }
    return FileV4ResultPayload(
        sessionId = sessionId,
        messageId = messageId,
        outcome = outcome,
        reason = interruptedReason ?: when {
            outcome == "success" -> null
            publication.reason != null -> publication.reason
            publication.failures.any { it.reason == "colink:transfer.destination_exists.v1" } ->
                "colink:transfer.destination_exists.v1"
            else -> "colink:transfer.generic.v1"
        },
        message = message,
        counts = publication.counts,
        failures = publication.failures,
        failuresTruncated = publication.failuresTruncated,
    )
}
