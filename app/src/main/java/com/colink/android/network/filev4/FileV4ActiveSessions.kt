package com.colink.android.network.filev4

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job

internal data class FileV4OutgoingSession(
    val peerDeviceId: String,
    val machine: FileV4SenderSessionMachine,
    val source: BuiltFileV4Source,
    val summary: FileV4Summary,
    val correlationId: String?,
    var token: String? = null,
    var expiryJob: Job? = null,
    var tunnelJob: Job? = null,
    var idleJob: Job? = null,
) {
    private val persistedStateLock = Any()
    private var persistedStatus: String = "offered"
    private var persistedRoute: String = "pending"

    fun claimPersistedState(status: String, route: String): Boolean = synchronized(persistedStateLock) {
        if (persistedStatus == status && persistedRoute == route) {
            false
        } else {
            persistedStatus = status
            persistedRoute = route
            true
        }
    }
}

internal data class FileV4IncomingSession(
    val peerDeviceId: String,
    val machine: FileV4ReceiverSessionMachine,
    val summary: FileV4Summary,
    val correlationId: String?,
    var token: String? = null,
    var fingerprint: String? = null,
    var currentTunnelId: String? = null,
    var routeFailure: CompletableDeferred<Throwable> = CompletableDeferred(),
    var staging: FileV4StagingSession? = null,
    var dataJob: Job? = null,
    var progressPublisher: FileV4ProgressPublisher? = null,
    var expiryJob: Job? = null,
    var offerPolicy: FileV4IncomingOfferPolicy = FileV4IncomingOfferPolicy(),
)
