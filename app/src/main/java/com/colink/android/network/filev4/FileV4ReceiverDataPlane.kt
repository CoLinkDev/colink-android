package com.colink.android.network.filev4

import com.colink.android.developer.DeveloperFaultManager
import com.colink.android.developer.DeveloperModeManager
import com.colink.android.developer.FileV4RouteOverride
import com.colink.android.developer.allowsLan
import com.colink.android.developer.allowsTunnel
import com.colink.android.network.lan.LanRuntimeState
import com.colink.android.network.tunnel.TUNNEL_HTTP_ORIGIN
import com.colink.android.network.tunnel.TunnelAllocation
import com.colink.android.network.tunnel.TunnelException
import com.colink.android.network.tunnel.TunnelServerError
import com.colink.android.network.tunnel.TunnelSocket
import com.colink.android.network.tunnel.createTunnelHttpClient
import com.colink.android.util.CoLinkLog
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import okhttp3.OkHttpClient

internal data class FileV4ReceiveHooks(
    val isCurrent: () -> Boolean,
    val onStatus: suspend (status: String, route: String?) -> Unit,
    val onProgress: suspend (bytes: Long) -> Unit,
    val onPublicationStarting: () -> Unit,
    val sendTunnelRoute: suspend (tunnelId: String, attempt: Int, deadlineAtMillis: Long) -> Deferred<FileV4DeliveryOutcome>,
)

internal sealed interface FileV4ReceiveOutcome {
    data class Published(
        val publication: FileV4Publication,
        val interruptedReason: String?,
        val message: String?,
    ) : FileV4ReceiveOutcome

    data class Failed(val reason: String, val message: String?) : FileV4ReceiveOutcome
    data object Stopped : FileV4ReceiveOutcome
}

/** Owns receiver route recovery, HTTPS downloads, staging, and publication. */
@Singleton
class FileV4ReceiverDataPlane @Inject constructor(
    private val scheduler: FileV4ControlScheduler,
    private val lanRuntimeState: LanRuntimeState,
    private val httpClient: FileV4HttpClient,
    private val tunnelBroker: FileV4TunnelBroker,
    private val storageFactory: FileV4StorageFactory,
    private val developerModeManager: DeveloperModeManager? = null,
    private val developerFaultManager: DeveloperFaultManager? = null,
    private val trafficMonitor: com.colink.android.developer.TrafficMonitor? = null,
) {
    internal suspend fun receive(
        session: FileV4IncomingSession,
        hooks: FileV4ReceiveHooks,
    ): FileV4ReceiveOutcome {
        val outcome = try {
            receiveRoutes(session, hooks)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            CoLinkLog.w(
                "FileV4",
                "data plane failed session=${session.machine.snapshot.sessionId.take(8)}",
                error,
            )
            recoverUnexpected(session, hooks, error)
        }
        if (outcome is FileV4ReceiveOutcome.Failed) session.machine.fail(outcome.reason)
        return outcome
    }

    private suspend fun receiveRoutes(
        session: FileV4IncomingSession,
        hooks: FileV4ReceiveHooks,
    ): FileV4ReceiveOutcome {
        val sessionId = session.machine.snapshot.sessionId
        var lastError: Throwable? = null
        var lastFailedRoute: FileV4Route? = null
        var routeRetryIndex = 0
        var tunnelsAvailable = true
        var manifest: FileV4Manifest? = null
        while (hooks.isCurrent() && !session.machine.isTerminal()) {
            val routeOverride = developerModeManager?.fileRoute(session.peerDeviceId) ?: FileV4RouteOverride.Auto
            val decision = session.machine.selectRoute(
                nowMillis = scheduler.nowMillis(),
                lanAvailable = routeOverride.allowsLan() &&
                    lanRuntimeState.peer(session.peerDeviceId)?.isReachable == true,
                tunnelAvailable = routeOverride.allowsTunnel() &&
                    tunnelsAvailable && tunnelBroker.isAvailable(),
            )
            val selectedRoute = when (decision) {
                is FileV4RouteDecision.Start -> decision.route
                is FileV4RouteDecision.Exhausted -> break
                FileV4RouteDecision.Unavailable -> break
            }
            val routeName = if (selectedRoute == FileV4Route.Lan) "lan" else "tunnel"
            if (selectedRoute == lastFailedRoute) {
                val waitMillis = ROUTE_RETRY_DELAYS_MILLIS[
                    minOf(routeRetryIndex, ROUTE_RETRY_DELAYS_MILLIS.lastIndex)
                ]
                scheduler.delay(waitMillis)
                routeRetryIndex++
            } else {
                routeRetryIndex = 0
            }
            hooks.onStatus("connecting", routeName)
            try {
                val fingerprint = requireNotNull(session.fingerprint)
                val token = requireNotNull(session.token)
                val (client, origin, cleanup) = if (selectedRoute == FileV4Route.Lan) {
                    val endpoint = lanRuntimeState.endpoint(session.peerDeviceId)
                        ?: error("LAN endpoint is unavailable")
                    Triple(
                        httpClient.directClient(fingerprint),
                        "https://${endpoint.ip}:${endpoint.port}",
                        {},
                    )
                } else {
                    openTunnel(session, hooks.sendTunnelRoute)
                }
                try {
                    session.machine.connected()
                    if (manifest == null) {
                        manifest = httpClient.fetchManifest(client, origin, sessionId, token, session.summary)
                        session.machine.dataActivity(scheduler.nowMillis())
                        val storage = storageFactory.create(session.offerPolicy)
                        session.staging = storage.createSession(
                            sessionId,
                            requireNotNull(manifest),
                            storageFactory.authorizedTarget(session.offerPolicy),
                        )
                    }
                    hooks.onStatus("receiving", routeName)
                    httpClient.download(
                        client, origin, sessionId, token, requireNotNull(session.staging),
                        onDataActivity = { session.machine.dataActivity(scheduler.nowMillis()) },
                    ) { bytes ->
                        val transferred = bytes.coerceAtMost(session.summary.totalBytes)
                        val previous = session.machine.snapshot.transferredBytes
                        session.machine.progress(transferred, scheduler.nowMillis())
                        if (transferred > previous) routeRetryIndex = 0
                        hooks.onProgress(transferred)
                    }
                } finally {
                    client.connectionPool.evictAll()
                    cleanup()
                }
            } catch (error: FileV4StorageFullException) {
                val reason = "colink:transfer.storage_full.v1"
                return if (session.staging != null) {
                    publish(session, hooks, reason, error.message)
                } else {
                    FileV4ReceiveOutcome.Failed(reason, error.message)
                }
            } catch (error: FileV4QuotaWaitExceededException) {
                return FileV4ReceiveOutcome.Failed("colink:transfer.route_failed.v1", error.message)
            } catch (error: FileV4ManifestException) {
                return FileV4ReceiveOutcome.Failed("colink:transfer.manifest_invalid.v1", error.message)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                lastError = error
                val retryable = selectedRoute != FileV4Route.Tunnel ||
                    (error as? TunnelException)?.isRetryable != false
                if (selectedRoute == FileV4Route.Tunnel && !retryable) tunnelsAvailable = false
                lastFailedRoute = selectedRoute
                session.machine.routeFailed(selectedRoute, session.currentTunnelId)
                CoLinkLog.w(
                    "FileV4",
                    "data route failed session=${sessionId.take(8)} route=$routeName retryable=$retryable",
                    error,
                )
                continue
            }
            return publish(session, hooks, interruptedReason = null, message = null)
        }
        if (!hooks.isCurrent() || session.machine.isTerminal()) return FileV4ReceiveOutcome.Stopped
        return if (session.staging != null) {
            publish(session, hooks, "colink:transfer.route_failed.v1", lastError?.message)
        } else {
            val reason = if (lastError == null) {
                "colink:transfer.no_route.v1"
            } else {
                "colink:transfer.route_failed.v1"
            }
            FileV4ReceiveOutcome.Failed(reason, lastError?.message)
        }
    }

    private suspend fun recoverUnexpected(
        session: FileV4IncomingSession,
        hooks: FileV4ReceiveHooks,
        error: Throwable,
    ): FileV4ReceiveOutcome {
        val reason = "colink:transfer.generic.v1"
        if (session.staging != null &&
            session.machine.snapshot.state in setOf(FileV4State.Connecting, FileV4State.Transferring)
        ) {
            return try {
                publish(session, hooks, reason, error.message)
            } catch (recoveryError: CancellationException) {
                throw recoveryError
            } catch (recoveryError: Throwable) {
                CoLinkLog.w(
                    "FileV4",
                    "partial publication failed session=${session.machine.snapshot.sessionId.take(8)}",
                    recoveryError,
                )
                session.machine.fail(reason)
                FileV4ReceiveOutcome.Failed(reason, recoveryError.message ?: error.message)
            }
        }
        session.machine.fail(reason)
        return FileV4ReceiveOutcome.Failed(reason, error.message)
    }

    private suspend fun openTunnel(
        session: FileV4IncomingSession,
        sendTunnelRoute: suspend (String, Int, Long) -> Deferred<FileV4DeliveryOutcome>,
    ): Triple<OkHttpClient, String, () -> Unit> = coroutineScope {
        val allocation = allocateTunnel(session)
        // Allocation just arrived. Only its relative lifetime can cross from the
        // tunnel monotonic clock into the control scheduler clock domain.
        val exchangeDeadlineMillis = scheduler.nowMillis() + allocation.exchangeExpiresInMs
        session.currentTunnelId = allocation.tunnelId
        session.machine.setCurrentTunnel(allocation.tunnelId)
        val connecting = async { tunnelBroker.connect(allocation) }
        session.routeFailure = kotlinx.coroutines.CompletableDeferred()
        var delivery: Deferred<FileV4DeliveryOutcome>? = null
        try {
            val routeAttempt = session.machine.nextRouteMessageAttempt()
            val startedDelivery = sendTunnelRoute(
                allocation.tunnelId,
                routeAttempt,
                exchangeDeadlineMillis,
            )
            delivery = startedDelivery
            val paired = async {
                select<TunnelSocket> {
                    connecting.onAwait { it }
                    session.routeFailure.onAwait { error -> throw error }
                }
            }
            var deliveryAcknowledged = false
            val pairingDeadlineMillis = scheduler.nowMillis() + TUNNEL_PAIR_TIMEOUT_MILLIS
            while (true) {
                val remaining = minOf(
                    pairingDeadlineMillis - scheduler.nowMillis(),
                    exchangeDeadlineMillis - scheduler.nowMillis(),
                )
                if (remaining <= 0) {
                    if (paired.isCompleted) break
                    throw FileV4RouteSupersededException()
                }
                val event = scheduler.await(
                    async {
                        select<FileV4TunnelOpenEvent> {
                            paired.onAwait { FileV4TunnelOpenEvent.Paired(it) }
                            if (!deliveryAcknowledged) {
                                startedDelivery.onAwait { FileV4TunnelOpenEvent.Delivery(it) }
                            }
                        }
                    },
                    remaining,
                )
                when (event) {
                    is FileV4TunnelOpenEvent.Paired -> {
                        val client = createTunnelHttpClient(event.socket, requireNotNull(session.fingerprint), trafficMonitor)
                        return@coroutineScope Triple(client, TUNNEL_HTTP_ORIGIN) { event.socket.close() }
                    }
                    is FileV4TunnelOpenEvent.Delivery -> when (event.outcome) {
                        FileV4DeliveryOutcome.Acknowledged,
                        FileV4DeliveryOutcome.Sent,
                        -> deliveryAcknowledged = true
                        FileV4DeliveryOutcome.DeadlineExceeded -> {
                            if (paired.isCompleted) break
                            throw FileV4RouteSupersededException()
                        }
                        FileV4DeliveryOutcome.UnknownSession -> error("unknown session delivery must throw")
                    }
                    null -> {
                        if (paired.isCompleted) break
                        throw FileV4RouteSupersededException()
                    }
                }
            }
            val socket = paired.await()
            val client = createTunnelHttpClient(socket, requireNotNull(session.fingerprint), trafficMonitor)
            Triple(client, TUNNEL_HTTP_ORIGIN) { socket.close() }
        } catch (error: Throwable) {
            delivery?.cancel()
            connecting.cancel()
            runCatching { tunnelBroker.cancel(allocation.tunnelId) }
            throw error
        }
    }

    private suspend fun allocateTunnel(session: FileV4IncomingSession): TunnelAllocation {
        var quotaRetry = 0
        while (true) {
            session.machine.beginTunnelAttempt()
            try {
                return tunnelBroker.allocateClient(session.peerDeviceId)
            } catch (error: TunnelException.Server) {
                if (error.kind != TunnelServerError.TUNNEL_QUOTA_EXCEEDED) throw error
                val waitMillis = QUOTA_RETRY_DELAYS_MILLIS[minOf(quotaRetry, QUOTA_RETRY_DELAYS_MILLIS.lastIndex)]
                if (!session.machine.quotaWait(waitMillis, MAX_QUOTA_WAIT_MILLIS)) {
                    throw FileV4QuotaWaitExceededException()
                }
                scheduler.delay(waitMillis)
                quotaRetry++
            }
        }
    }

    private suspend fun publish(
        session: FileV4IncomingSession,
        hooks: FileV4ReceiveHooks,
        interruptedReason: String?,
        message: String?,
    ): FileV4ReceiveOutcome {
        val staging = requireNotNull(session.staging)
        try {
            storageFactory.revalidateForPublication(session.offerPolicy)
        } catch (error: Throwable) {
            return FileV4ReceiveOutcome.Failed("colink:transfer.write_failed.v1", error.message)
        }
        hooks.onPublicationStarting()
        session.machine.beginPublishing()
        hooks.onStatus("verifying", null)
        if (interruptedReason != null) staging.failIncompleteFiles(interruptedReason)
        val publication = staging.publish()
        session.machine.beginFinalizing()
        return FileV4ReceiveOutcome.Published(publication, interruptedReason, message)
    }

    private companion object {
        const val TUNNEL_PAIR_TIMEOUT_MILLIS = 30_000L
        const val MAX_QUOTA_WAIT_MILLIS = 5 * 60_000L
        val ROUTE_RETRY_DELAYS_MILLIS = longArrayOf(250, 500, 1_000, 2_000, 4_000, 8_000, 16_000)
        val QUOTA_RETRY_DELAYS_MILLIS = longArrayOf(2_000, 4_000, 8_000, 16_000, 30_000)
    }
}

private sealed interface FileV4TunnelOpenEvent {
    data class Paired(val socket: TunnelSocket) : FileV4TunnelOpenEvent
    data class Delivery(val outcome: FileV4DeliveryOutcome) : FileV4TunnelOpenEvent
}

private class FileV4RouteSupersededException : IOException("Tunnel route exchange deadline elapsed")
private class FileV4QuotaWaitExceededException : IOException("Tunnel quota wait limit exceeded")
