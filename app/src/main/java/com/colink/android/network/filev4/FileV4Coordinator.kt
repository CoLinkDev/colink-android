package com.colink.android.network.filev4

import android.content.Context
import android.net.Uri
import com.colink.android.R
import com.colink.android.util.LocaleHelper
import com.colink.android.ui.transfers.displayTitle
import com.colink.android.data.local.datastore.SettingsDataStore
import com.colink.android.developer.DeveloperModeManager
import com.colink.android.developer.FileV4RouteOverride
import com.colink.android.developer.availableFileV4Routes
import com.colink.android.domain.model.FileTransferDirection
import com.colink.android.network.lan.LanRuntimeState
import com.colink.android.network.lan.LanWebSocketServer
import com.colink.android.network.filesystem.AuthorizedUploadDestination
import com.colink.android.network.message.BusinessEnvelope
import com.colink.android.network.tunnel.TunnelHttpsForwarder
import com.colink.android.notification.CoLinkNotifier
import com.colink.android.util.CoLinkLog
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

enum class FileV4Selection { V4, Legacy, RouteUnavailable }

@Singleton
class FileV4Coordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val json: Json,
    private val settingsDataStore: SettingsDataStore,
    private val transferStore: FileV4TransferStore,
    private val controlScheduler: FileV4ControlScheduler,
    private val sessionIdFactory: FileV4SessionIdFactory,
    private val lanRuntimeState: LanRuntimeState,
    private val lanServer: LanWebSocketServer,
    private val dataRegistry: FileV4DataRegistry,
    private val tunnelBroker: FileV4TunnelBroker,
    private val receiverDataPlane: FileV4ReceiverDataPlane,
    private val notifier: CoLinkNotifier,
    private val storageFactory: FileV4StorageFactory,
    private val developerModeManager: DeveloperModeManager? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val outgoing = ConcurrentHashMap<String, FileV4OutgoingSession>()
    private val incoming = ConcurrentHashMap<String, FileV4IncomingSession>()
    private val controlChannel = FileV4ControlChannel(scope, json, controlScheduler)
    private var peerBusinessVersion: ((String) -> String?)? = null
    private var incomingOfferPolicy: (suspend (String, String?, String, FileV4Summary) -> FileV4IncomingOfferPolicy)? = null

    fun attach(
        send: suspend (String, BusinessEnvelope, String?, String?) -> Result<String>,
        version: (String) -> String?,
        offerPolicy: suspend (String, String?, String, FileV4Summary) -> FileV4IncomingOfferPolicy,
    ) {
        controlChannel.attach(send)
        peerBusinessVersion = version
        incomingOfferPolicy = offerPolicy
    }

    fun owns(sessionId: String): Boolean = outgoing.containsKey(sessionId) || incoming.containsKey(sessionId)

    suspend fun selectTransfer(deviceId: String): FileV4Selection {
        val version = peerBusinessVersion?.invoke(deviceId)
        if (selectFileTransferVersion(version, true, 1, false) != FileTransferSelection.V4) {
            return FileV4Selection.Legacy
        }
        val routeOverride = developerModeManager?.fileRoute(deviceId) ?: FileV4RouteOverride.Auto
        val routes = availableFileV4Routes(
            routeOverride,
            lanAvailable = lanRuntimeState.peer(deviceId)?.isReachable == true,
            tunnelAvailable = tunnelAvailable(),
        )
        return when {
            routes.isNotEmpty() -> FileV4Selection.V4
            routeOverride != FileV4RouteOverride.Auto -> FileV4Selection.RouteUnavailable
            else -> FileV4Selection.Legacy
        }
    }

    private suspend fun requireV4(deviceId: String, unsupportedMessage: String) {
        when (selectTransfer(deviceId)) {
            FileV4Selection.V4 -> Unit
            FileV4Selection.Legacy -> error(unsupportedMessage)
            FileV4Selection.RouteUnavailable -> error(
                LocaleHelper.localized(context).getString(R.string.file_v4_route_unavailable),
            )
        }
    }

    suspend fun offerUris(
        deviceId: String,
        uris: List<Uri>,
        correlationId: String? = null,
    ): Result<String> = runCatching {
        requireV4(deviceId, "File transfer v4 has no available route to this device")
        val source = FileV4SourceBuilder(context, context.contentResolver).fromUris(uris)
        offer(deviceId, source, correlationId)
    }

    suspend fun offerTree(
        deviceId: String,
        treeUri: Uri,
        correlationId: String? = null,
    ): Result<String> = runCatching {
        requireV4(deviceId, "Folder transfer requires file transfer v4 and an available route")
        val source = FileV4SourceBuilder(context, context.contentResolver).fromTreeUri(treeUri)
        offer(deviceId, source, correlationId)
    }

    suspend fun offerFiles(
        deviceId: String,
        files: List<File>,
        correlationId: String? = null,
    ): Result<String> = runCatching {
        requireV4(deviceId, "File transfer v4 has no available route to this device")
        offer(deviceId, buildFileV4Source(files), correlationId)
    }

    private suspend fun offer(deviceId: String, source: BuiltFileV4Source, correlationId: String?): String {
        val sessionId = sessionIdFactory.create()
        val summary = buildFileV4Summary(source.manifest, source.skippedCount)
        val now = controlScheduler.nowMillis()
        transferStore.create(sessionId, deviceId, FileTransferDirection.Outgoing, summary)
        val session = FileV4OutgoingSession(
            peerDeviceId = deviceId,
            machine = FileV4SenderSessionMachine(sessionId, deviceId, now),
            source = source,
            summary = summary,
            correlationId = correlationId,
        )
        outgoing[sessionId] = session
        session.expiryJob = launchOutgoing(session) {
            controlScheduler.delay(OFFER_EXPIRY_MILLIS)
            if (outgoing[sessionId] === session &&
                session.machine.offerExpired(controlScheduler.nowMillis(), OFFER_EXPIRY_MILLIS).isNotEmpty()
            ) {
                terminateOutgoingWithCancel(
                    sessionId,
                    session,
                    "colink:transfer.offer_expired.v1",
                    "File offer expired",
                )
            }
        }
        try {
            sendReliable(
                peerDeviceId = deviceId,
                type = FILE_V4_OFFER,
                payload = FileV4OfferPayload(sessionId, UUID.randomUUID().toString(), summary),
                serializer = FileV4OfferPayload.serializer(),
                correlationId = correlationId,
            )
        } catch (error: Throwable) {
            if (outgoing[sessionId] === session) {
                failOutgoing(sessionId, "colink:transfer.peer_unreachable.v1", error.message)
                sendCancelOnce(deviceId, sessionId, "File offer delivery failed")
            }
            throw error
        }
        return sessionId
    }

    suspend fun handle(
        fromDeviceId: String,
        correlationId: String?,
        business: BusinessEnvelope,
    ) {
        try {
            handleControl(fromDeviceId, correlationId, business)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            handleUnexpectedControl(fromDeviceId, business, error)
        }
    }

    private suspend fun handleControl(
        fromDeviceId: String,
        correlationId: String?,
        business: BusinessEnvelope,
    ) {
        if (!isFileV4Control(business.type)) return
        if (business.type == FILE_V4_RECEIPT) {
            decode(business.payload, FileV4ReceiptPayload.serializer())?.let { receipt ->
                controlChannel.receipt(fromDeviceId, receipt)
            }
            return
        }
        if (business.type == FILE_V4_PROGRESS) {
            decode(business.payload, FileV4ProgressPayload.serializer())?.let { progress ->
                if (isUuidV4(progress.sessionId) && progress.receivedBytes >= 0) {
                    processProgress(fromDeviceId, progress)
                }
            }
            return
        }
        val base = business.payload.jsonObject
        val sessionId = base["sessionId"]?.jsonPrimitive?.content ?: return
        val messageId = base["messageId"]?.jsonPrimitive?.content ?: return
        if (!isUuidV4(sessionId) || !isUuidV4(messageId)) return

        val existingIncoming = incoming[sessionId]
        val existingOutgoing = outgoing[sessionId]
        val existingPeer = existingIncoming?.peerDeviceId ?: existingOutgoing?.peerDeviceId
        if (existingPeer != null && existingPeer != fromDeviceId) return
        val disposition = controlChannel.inbound(
            sessionId = sessionId,
            messageId = messageId,
            sessionExists = existingPeer != null,
            isOffer = business.type == FILE_V4_OFFER,
        )
        if (disposition != FileV4InboundDisposition.Process) {
            controlChannel.sendReceipt(
                fromDeviceId,
                sessionId,
                messageId,
                disposition == FileV4InboundDisposition.UnknownSession,
            )
            return
        }

        var acceptedSession: FileV4OutgoingSession? = null
        var readyReceiver: FileV4IncomingSession? = null
        when (business.type) {
            FILE_V4_OFFER -> {
                val offer = decode(business.payload, FileV4OfferPayload.serializer()) ?: return
                if (!validSummary(offer.summary)) return
                val now = controlScheduler.nowMillis()
                val session = FileV4IncomingSession(
                    peerDeviceId = fromDeviceId,
                    machine = FileV4ReceiverSessionMachine(sessionId, fromDeviceId, now),
                    summary = offer.summary,
                    correlationId = correlationId,
                )
                session.offerPolicy = incomingOfferPolicy?.invoke(fromDeviceId, correlationId, sessionId, offer.summary)
                    ?: FileV4IncomingOfferPolicy()
                if (incoming.putIfAbsent(sessionId, session) != null) {
                    controlChannel.sendReceipt(fromDeviceId, sessionId, messageId, unknownSession = false)
                    return
                }
                recordIncomingOffer(sessionId, session)
            }
            FILE_V4_ACCEPT -> decode(business.payload, FileV4AcceptPayload.serializer())?.let { payload ->
                acceptedSession = processAccept(fromDeviceId, payload)
            }
            FILE_V4_REJECT -> decode(business.payload, FileV4RejectPayload.serializer())?.let { payload ->
                terminalFromPeer(payload.sessionId, "rejected", payload.reason, payload.message)
            }
            FILE_V4_READY -> decode(business.payload, FileV4ReadyPayload.serializer())?.let { payload ->
                readyReceiver = processReady(fromDeviceId, payload)
            }
            FILE_V4_ROUTE -> decode(business.payload, FileV4RoutePayload.serializer())?.let { payload ->
                processRoute(fromDeviceId, payload)
            }
            FILE_V4_ROUTE_FAILED -> decode(business.payload, FileV4RouteFailedPayload.serializer())?.let { payload ->
                incoming[payload.sessionId]?.let { session ->
                    if (session.machine.routeFailed(FileV4Route.Tunnel, payload.tunnelId).isNotEmpty()) {
                        session.routeFailure.complete(IllegalStateException(payload.message))
                    }
                }
            }
            FILE_V4_CANCEL -> decode(business.payload, FileV4CancelPayload.serializer())?.let { payload ->
                processCancel(payload.sessionId, payload.reason, payload.message)
            }
            FILE_V4_RESULT -> decode(business.payload, FileV4ResultPayload.serializer())?.let { payload ->
                processResult(payload)
            }
        }
        controlChannel.sendReceipt(fromDeviceId, sessionId, messageId, unknownSession = false)
        when (business.type) {
            FILE_V4_OFFER -> afterOfferRecorded(sessionId)
            FILE_V4_ACCEPT -> acceptedSession?.let { session ->
                launchOutgoing(session) { completeAccept(fromDeviceId, session) }
            }
            FILE_V4_READY -> readyReceiver?.let { session ->
                session.dataJob?.cancel()
                session.dataJob = launchIncoming(session) { receive(session) }
            }
        }
    }

    suspend fun accept(sessionId: String): Result<Unit> = runCatching {
        val session = incoming[sessionId] ?: error("Transfer not found")
        check(session.machine.snapshot.state == FileV4State.Pending) { "Transfer is not pending" }
        if (!storageFactory.hasSpace(session.offerPolicy, session.summary.totalBytes)) {
            reject(sessionId, "colink:transfer.storage_full.v1", "Not enough storage").getOrThrow()
            return@runCatching
        }
        session.expiryJob?.cancel()
        notifier.cancelFileOffer(sessionId)
        session.token = newToken()
        session.machine.accept()
        updateTransfer(sessionId, status = "connecting")
        sendReliable(
            session.peerDeviceId,
            FILE_V4_ACCEPT,
            FileV4AcceptPayload(sessionId, UUID.randomUUID().toString(), requireNotNull(session.token)),
            FileV4AcceptPayload.serializer(),
        )
    }

    suspend fun reject(
        sessionId: String,
        reason: String = "colink:transfer.user_rejected.v1",
        message: String = "User rejected the transfer",
    ): Result<Unit> = runCatching {
        val session = incoming[sessionId] ?: error("Transfer not found")
        session.expiryJob?.cancel()
        session.machine.reject(reason)
        updateTransfer(sessionId, status = "rejected", error = reason)
        sendReliable(
            session.peerDeviceId,
            FILE_V4_REJECT,
            FileV4RejectPayload(sessionId, UUID.randomUUID().toString(), reason, message),
            FileV4RejectPayload.serializer(),
        )
        finishIncoming(sessionId)
    }

    suspend fun cancel(
        sessionId: String,
        reason: String = "colink:transfer.user_cancelled.v1",
        message: String = "User cancelled the transfer",
    ): Result<Unit> = runCatching {
        val receiver = incoming[sessionId]
        val sender = outgoing[sessionId]
        val machine = receiver?.machine ?: sender?.machine ?: error("Transfer not found")
        if (machine.cancel(reason).any { it is FileV4SessionEffect.CancelIgnoredDuringPublication }) return@runCatching
        receiver?.staging?.discard()
        receiver?.dataJob?.cancel()
        receiver?.expiryJob?.cancel()
        sender?.expiryJob?.cancel()
        dataRegistry.unregister(sessionId)
        updateTransfer(sessionId, status = "cancelled", error = reason)
        val peer = receiver?.peerDeviceId ?: requireNotNull(sender).peerDeviceId
        sendReliable(
            peer,
            FILE_V4_CANCEL,
            FileV4CancelPayload(sessionId, UUID.randomUUID().toString(), reason, message),
            FileV4CancelPayload.serializer(),
            retry = reason != "colink:transfer.peer_unreachable.v1",
        )
        if (receiver != null) finishIncoming(sessionId) else finishOutgoing(sessionId)
    }

    private suspend fun recordIncomingOffer(sessionId: String, session: FileV4IncomingSession) {
        transferStore.create(sessionId, session.peerDeviceId, FileTransferDirection.Incoming, session.summary)
        session.expiryJob = launchIncoming(session) {
            controlScheduler.delay(OFFER_EXPIRY_MILLIS)
            if (incoming[sessionId] === session &&
                session.machine.offerExpired(controlScheduler.nowMillis(), OFFER_EXPIRY_MILLIS).isNotEmpty()
            ) {
                terminateIncomingWithCancel(
                    sessionId,
                    session,
                    "colink:transfer.offer_expired.v1",
                    "File offer expired",
                )
            }
        }
    }

    private fun afterOfferRecorded(sessionId: String) {
        val session = incoming[sessionId] ?: return
        launchIncoming(session) {
            val policy = session.offerPolicy
            if (policy.rejectReason != null) {
                reject(sessionId, policy.rejectReason, policy.rejectMessage ?: "File offer rejected").getOrThrow()
                return@launchIncoming
            }
            if (policy.autoAccept) {
                accept(sessionId).getOrThrow()
            } else if (settingsDataStore.currentSettings().autoAcceptFileOffers) {
                accept(sessionId).getOrThrow()
            } else {
                notifier.notifyFileOffer(
                    sessionId,
                    session.peerDeviceId,
                    session.peerDeviceId,
                    transferStore.get(sessionId)?.displayTitle(LocaleHelper.localized(context).resources).orEmpty(),
                )
            }
        }
    }

    private fun processAccept(fromDeviceId: String, payload: FileV4AcceptPayload): FileV4OutgoingSession? {
        val session = outgoing[payload.sessionId] ?: return null
        if (session.peerDeviceId != fromDeviceId || session.machine.snapshot.state != FileV4State.Offered) return null
        session.expiryJob?.cancel()
        val now = controlScheduler.nowMillis()
        session.machine.peerAccepted(now)
        session.token = payload.transferToken
        dataRegistry.register(payload.sessionId, payload.transferToken, session.source) {
            session.machine.activity(controlScheduler.nowMillis())
            val route = if (session.machine.snapshot.route == FileV4Route.Tunnel) "tunnel" else "lan"
            if (outgoing[payload.sessionId] === session && session.claimPersistedState("sending", route)) {
                launchOutgoing(session) {
                    transferStore.updateActiveState(
                        payload.sessionId,
                        status = "sending",
                        route = route,
                        updatedAt = controlScheduler.nowMillis(),
                    )
                }
            }
        }
        session.idleJob = launchOutgoing(session) {
            while (outgoing[payload.sessionId] === session) {
                controlScheduler.delay(SENDER_IDLE_CHECK_MILLIS)
                if (session.machine.idleExpired(controlScheduler.nowMillis(), SENDER_IDLE_TIMEOUT_MILLIS).isNotEmpty()) {
                    terminateOutgoingWithCancel(
                        payload.sessionId,
                        session,
                        "colink:transfer.peer_unreachable.v1",
                        "File transfer receiver became idle",
                    )
                    break
                }
            }
        }
        return session
    }

    private suspend fun completeAccept(fromDeviceId: String, session: FileV4OutgoingSession) {
        val sessionId = session.machine.snapshot.sessionId
        val loopbackAvailable = lanServer.startFileV4Endpoint() != null
        val fingerprint = lanServer.currentTlsFingerprint() ?: run {
            cancel(sessionId, "colink:transfer.no_route.v1", "HTTPS endpoint is unavailable")
            return
        }
        val routeOverride = developerModeManager?.fileRoute(fromDeviceId) ?: FileV4RouteOverride.Auto
        val routes = availableFileV4Routes(
            routeOverride,
            lanAvailable = lanServer.isRunning(),
            tunnelAvailable = loopbackAvailable && tunnelAvailable(),
        )
        if (routes.isEmpty()) {
            cancel(sessionId, "colink:transfer.no_route.v1", "No data route is available")
            return
        }
        persistOutgoingState(session, status = "sending", route = "pending")
        val ready = FileV4ReadyPayload(sessionId, UUID.randomUUID().toString(), fingerprint, routes)
        runCatching {
            sendReliable(fromDeviceId, FILE_V4_READY, ready, FileV4ReadyPayload.serializer())
        }.onFailure { error ->
            if (outgoing[sessionId] === session) {
                failOutgoing(sessionId, "colink:transfer.peer_unreachable.v1", error.message)
                sendCancelOnce(fromDeviceId, sessionId, "File transfer control delivery failed")
            }
        }
    }

    private fun processReady(fromDeviceId: String, payload: FileV4ReadyPayload): FileV4IncomingSession? {
        val session = incoming[payload.sessionId] ?: return null
        if (session.peerDeviceId != fromDeviceId || session.machine.snapshot.state != FileV4State.Connecting) return null
        session.fingerprint = payload.certFingerprint
        session.machine.ready(payload.routes, controlScheduler.nowMillis())
        return session
    }

    private suspend fun receive(session: FileV4IncomingSession) {
        val sessionId = session.machine.snapshot.sessionId
        session.progressPublisher = FileV4ProgressPublisher(
            scope,
            controlScheduler,
            canSend = { session.machine.snapshot.state == FileV4State.Transferring },
        ) { receivedBytes ->
            controlChannel.sendBestEffort(
                session.peerDeviceId,
                FILE_V4_PROGRESS,
                FileV4ProgressPayload(sessionId, receivedBytes),
                FileV4ProgressPayload.serializer(),
            )
        }
        val outcome = receiverDataPlane.receive(
            session,
            FileV4ReceiveHooks(
                isCurrent = { incoming[sessionId] === session },
                onStatus = { status, route ->
                    transferStore.updateActiveState(
                        sessionId,
                        status,
                        route,
                        controlScheduler.nowMillis(),
                    )
                },
                onProgress = { transferred ->
                    val now = controlScheduler.nowMillis()
                    transferStore.updateActiveProgress(sessionId, transferred, now)
                    session.progressPublisher?.report(transferred)
                    notifier.notifyFileTransferProgress(
                        sessionId,
                        transferStore.get(sessionId)?.fileName.orEmpty(),
                        transferred,
                        session.summary.totalBytes,
                        session.peerDeviceId,
                    )
                },
                onPublicationStarting = { session.progressPublisher?.stop() },
                sendTunnelRoute = { tunnelId, attempt, deadlineAtMillis ->
                    scope.async { sendTunnelRoute(session, tunnelId, attempt, deadlineAtMillis) }
                },
            ),
        )
        when (outcome) {
            is FileV4ReceiveOutcome.Published -> completePublishedResult(session, outcome)
            is FileV4ReceiveOutcome.Failed -> sendFailedResult(session, outcome.reason, outcome.message)
            FileV4ReceiveOutcome.Stopped -> Unit
        }
    }

    private suspend fun sendTunnelRoute(
        session: FileV4IncomingSession,
        tunnelId: String,
        attempt: Int,
        deadlineAtMillis: Long,
    ): FileV4DeliveryOutcome {
        val sessionId = session.machine.snapshot.sessionId
        val payload = FileV4RoutePayload(
            sessionId,
            UUID.randomUUID().toString(),
            "tunnel",
            tunnelId,
            attempt,
        )
        val delivery = controlChannel.deliver(
            peerDeviceId = session.peerDeviceId,
            directionForSession = { FileV4ControlDirection.ReceiverToSender },
            type = FILE_V4_ROUTE,
            payload = payload,
            serializer = FileV4RoutePayload.serializer(),
            deadlineAtMillis = deadlineAtMillis,
        )
        return when (delivery.outcome) {
            FileV4DeliveryOutcome.Acknowledged,
            FileV4DeliveryOutcome.Sent,
            FileV4DeliveryOutcome.DeadlineExceeded,
            -> delivery.outcome
            FileV4DeliveryOutcome.UnknownSession -> {
                if (interrupt(sessionId)) {
                    throw FileV4DeliveryException("colink:transfer.interrupted.v1")
                }
                FileV4DeliveryOutcome.Sent
            }
        }
    }

    private suspend fun sendFailedResult(session: FileV4IncomingSession, reason: String, message: String?) {
        val sessionId = session.machine.snapshot.sessionId
        if (incoming[sessionId] !== session) return
        session.machine.fail(reason)
        runCatching { session.staging?.discard() }
        val result = FileV4ResultPayload(
            sessionId = sessionId,
            messageId = UUID.randomUUID().toString(),
            outcome = "failed",
            reason = reason,
            message = message,
            counts = FileV4ResultCounts(
                files = session.summary.fileCount,
                dirs = session.summary.dirCount,
                succeededFiles = 0,
                failedFiles = session.summary.fileCount,
                failedDirs = session.summary.dirCount,
            ),
            failures = emptyList(),
            failuresTruncated = false,
        )
        runCatching { updateTransfer(sessionId, "failed", error = reason) }
        runCatching { notifier.cancelFileTransferProgress(sessionId) }
        runCatching {
            sendReliable(session.peerDeviceId, FILE_V4_RESULT, result, FileV4ResultPayload.serializer())
        }
        finishIncoming(sessionId)
    }

    private suspend fun processRoute(fromDeviceId: String, payload: FileV4RoutePayload) {
        val session = outgoing[payload.sessionId] ?: return
        val now = controlScheduler.nowMillis()
        if (!session.machine.acceptRouteAttempt(fromDeviceId, payload.attempt, now)) return
        if (payload.kind != "tunnel" || payload.tunnelId == null) {
            sendRouteFailed(fromDeviceId, payload.sessionId, payload.tunnelId, "colink:transfer.route_unsupported.v1", "Unsupported route")
            return
        }
        val effects = session.machine.tunnelRoute(payload.tunnelId, now)
        effects.filterIsInstance<FileV4SessionEffect.AbandonTunnel>().forEach { abandoned ->
            session.tunnelJob?.cancel()
            runCatching { tunnelBroker.cancel(abandoned.tunnelId) }
        }
        session.tunnelJob = launchOutgoing(session) {
            persistOutgoingState(session, status = "sending", route = "tunnel")
            try {
                val socket = tunnelBroker.connectServer(payload.tunnelId)
                TunnelHttpsForwarder().forward(socket, lanServer.startFileV4Endpoint() ?: error("HTTPS endpoint stopped"))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                sendRouteFailed(
                    fromDeviceId,
                    payload.sessionId,
                    payload.tunnelId,
                    "colink:transfer.route_failed.v1",
                    error.message ?: "Tunnel route failed",
                )
            }
        }
    }

    private suspend fun sendRouteFailed(deviceId: String, sessionId: String, tunnelId: String?, reason: String, message: String) {
        runCatching {
            sendReliable(
                deviceId,
                FILE_V4_ROUTE_FAILED,
                FileV4RouteFailedPayload(sessionId, UUID.randomUUID().toString(), tunnelId, reason, message),
                FileV4RouteFailedPayload.serializer(),
            )
        }.onFailure { error ->
            if (outgoing[sessionId]?.peerDeviceId == deviceId) {
                failOutgoing(sessionId, "colink:transfer.peer_unreachable.v1", error.message)
                sendCancelOnce(deviceId, sessionId, "File transfer route failure could not be delivered")
            }
        }
    }

    private suspend fun completePublishedResult(
        session: FileV4IncomingSession,
        received: FileV4ReceiveOutcome.Published,
    ) {
        val sessionId = session.machine.snapshot.sessionId
        if (incoming[sessionId] !== session || session.machine.isTerminal()) return
        val result = buildFileV4Result(
            sessionId = sessionId,
            messageId = UUID.randomUUID().toString(),
            publication = received.publication,
            interruptedReason = received.interruptedReason,
            message = received.message,
        )
        val outcome = result.outcome
        val localUri = received.publication.published.firstOrNull()?.toURI()?.toString()
        runCatching { notifier.cancelFileTransferProgress(sessionId) }
        runCatching {
            updateTransfer(
                sessionId,
                status = if (outcome == "success") "completed" else "failed",
                error = result.reason,
                localUri = localUri,
                transferredBytes = received.publication.succeededBytes,
            )
        }
        val delivered = runCatching {
            sendReliable(session.peerDeviceId, FILE_V4_RESULT, result, FileV4ResultPayload.serializer())
        }.isSuccess
        if (!delivered || incoming[sessionId] !== session) return
        session.machine.complete()
        finishIncoming(sessionId)
        runCatching {
            notifier.notifyEvent(
                title = transferStore.get(sessionId)?.fileName.orEmpty(),
                text = if (outcome == "success") "Transfer completed" else "Transfer completed with errors",
                deviceId = session.peerDeviceId,
            )
        }
    }

    private suspend fun processProgress(fromDeviceId: String, payload: FileV4ProgressPayload) {
        val session = outgoing[payload.sessionId] ?: return
        if (session.peerDeviceId != fromDeviceId || session.machine.isTerminal()) return
        val now = controlScheduler.nowMillis()
        val highest = session.machine.progress(payload.receivedBytes, session.summary.totalBytes, now) ?: return
        if (transferStore.updateActiveProgress(payload.sessionId, highest, now)) {
            notifier.notifyFileTransferProgress(
                payload.sessionId,
                transferStore.get(payload.sessionId)?.fileName.orEmpty(),
                highest,
                session.summary.totalBytes,
                session.peerDeviceId,
            )
        }
    }

    private suspend fun processResult(payload: FileV4ResultPayload) {
        val session = outgoing[payload.sessionId] ?: return
        session.machine.activity(controlScheduler.nowMillis())
        dataRegistry.unregister(payload.sessionId)
        notifier.cancelFileTransferProgress(payload.sessionId)
        session.tunnelJob?.cancel()
        val success = payload.outcome == "success"
        updateTransfer(
            payload.sessionId,
            status = if (success) "completed" else "failed",
            error = payload.reason,
            transferredBytes = if (success) session.summary.totalBytes else null,
        )
        session.machine.result(payload.outcome, payload.reason)
        finishOutgoing(payload.sessionId)
    }

    private fun processCancel(sessionId: String, reason: String, message: String) {
        val receiver = incoming[sessionId]
        if (receiver != null) {
            if (receiver.machine.cancel(reason).any { it is FileV4SessionEffect.CancelIgnoredDuringPublication }) return
            receiver.dataJob?.cancel()
            receiver.staging?.discard()
            scope.launch { updateTransfer(sessionId, "cancelled", error = reason) }
            finishIncoming(sessionId)
            return
        }
        val sender = outgoing[sessionId] ?: return
        sender.machine.cancel(reason)
        sender.expiryJob?.cancel()
        sender.idleJob?.cancel()
        sender.tunnelJob?.cancel()
        dataRegistry.unregister(sessionId)
        scope.launch { updateTransfer(sessionId, "cancelled", error = reason.ifBlank { message }) }
        finishOutgoing(sessionId)
    }

    private fun terminalFromPeer(sessionId: String, status: String, reason: String, message: String) {
        val session = outgoing[sessionId] ?: return
        session.machine.reject(reason)
        session.expiryJob?.cancel()
        dataRegistry.unregister(sessionId)
        scope.launch { updateTransfer(sessionId, status, error = reason.ifBlank { message }) }
        finishOutgoing(sessionId)
    }

    private fun launchIncoming(
        session: FileV4IncomingSession,
        block: suspend () -> Unit,
    ): Job = scope.launch {
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            handleUnexpectedIncoming(session, error)
        }
    }

    private fun launchOutgoing(
        session: FileV4OutgoingSession,
        block: suspend () -> Unit,
    ): Job = scope.launch {
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            handleUnexpectedOutgoing(session, error)
        }
    }

    private suspend fun handleUnexpectedControl(
        fromDeviceId: String,
        business: BusinessEnvelope,
        error: Throwable,
    ) {
        val sessionId = runCatching {
            business.payload.jsonObject["sessionId"]?.jsonPrimitive?.content
        }.getOrNull()
        val receiver = sessionId?.let(incoming::get)?.takeIf { it.peerDeviceId == fromDeviceId }
        val sender = sessionId?.let(outgoing::get)?.takeIf { it.peerDeviceId == fromDeviceId }
        when {
            receiver != null -> handleUnexpectedIncoming(receiver, error)
            sender != null -> handleUnexpectedOutgoing(sender, error)
            else -> CoLinkLog.e("FileV4", "control handling failed type=${business.type}", error)
        }
    }

    private suspend fun handleUnexpectedIncoming(session: FileV4IncomingSession, error: Throwable) {
        val sessionId = session.machine.snapshot.sessionId
        if (incoming[sessionId] !== session) return
        CoLinkLog.e("FileV4", "incoming session crashed session=${sessionId.take(8)}", error)
        sendFailedResult(session, "colink:transfer.generic.v1", error.message)
    }

    private suspend fun handleUnexpectedOutgoing(session: FileV4OutgoingSession, error: Throwable) {
        val sessionId = session.machine.snapshot.sessionId
        if (outgoing[sessionId] !== session) return
        CoLinkLog.e("FileV4", "outgoing session crashed session=${sessionId.take(8)}", error)
        terminateOutgoingWithCancel(
            sessionId,
            session,
            "colink:transfer.generic.v1",
            error.message ?: "File transfer sender failed",
        )
    }

    private suspend fun terminateOutgoingWithCancel(
        sessionId: String,
        session: FileV4OutgoingSession,
        reason: String,
        message: String,
    ) {
        if (outgoing[sessionId] !== session) return
        session.machine.cancel(reason)
        dataRegistry.unregister(sessionId)
        runCatching { updateTransfer(sessionId, "cancelled", error = reason) }
        runCatching {
            sendReliable(
                session.peerDeviceId,
                FILE_V4_CANCEL,
                FileV4CancelPayload(sessionId, UUID.randomUUID().toString(), reason, message),
                FileV4CancelPayload.serializer(),
                retry = reason != "colink:transfer.peer_unreachable.v1",
            )
        }
        finishOutgoing(sessionId)
    }

    private suspend fun terminateIncomingWithCancel(
        sessionId: String,
        session: FileV4IncomingSession,
        reason: String,
        message: String,
    ) {
        if (incoming[sessionId] !== session) return
        session.machine.cancel(reason)
        runCatching { session.staging?.discard() }
        runCatching { updateTransfer(sessionId, "cancelled", error = reason) }
        runCatching {
            sendReliable(
                session.peerDeviceId,
                FILE_V4_CANCEL,
                FileV4CancelPayload(sessionId, UUID.randomUUID().toString(), reason, message),
                FileV4CancelPayload.serializer(),
                retry = reason != "colink:transfer.peer_unreachable.v1",
            )
        }
        finishIncoming(sessionId)
    }

    private suspend fun sendCancelOnce(deviceId: String, sessionId: String, message: String) {
        val payload = FileV4CancelPayload(
            sessionId,
            UUID.randomUUID().toString(),
            "colink:transfer.peer_unreachable.v1",
            message,
        )
        runCatching {
            sendReliable(deviceId, FILE_V4_CANCEL, payload, FileV4CancelPayload.serializer(), retry = false)
        }
    }

    private suspend fun handleDeliveryFailure(sessionId: String, peerDeviceId: String) {
        val incomingSession = incoming[sessionId]?.takeIf { it.peerDeviceId == peerDeviceId }
        if (incomingSession != null) {
            incomingSession.machine.deliveryDeadline()
            incomingSession.dataJob?.cancel()
            incomingSession.staging?.discard()
            notifier.cancelFileTransferProgress(sessionId)
            updateTransfer(sessionId, "failed", error = "colink:transfer.peer_unreachable.v1")
            finishIncoming(sessionId)
        }
        val outgoingSession = outgoing[sessionId]?.takeIf { it.peerDeviceId == peerDeviceId }
        if (outgoingSession != null) {
            failOutgoing(sessionId, "colink:transfer.peer_unreachable.v1", "File transfer control delivery failed")
        }
    }

    private suspend fun <T> sendReliable(
        peerDeviceId: String,
        type: String,
        payload: T,
        serializer: KSerializer<T>,
        correlationId: String? = null,
        retry: Boolean = true,
    ) {
        val delivery = controlChannel.deliver(
            peerDeviceId = peerDeviceId,
            directionForSession = { sessionId ->
                if (outgoing.containsKey(sessionId)) {
                    FileV4ControlDirection.SenderToReceiver
                } else {
                    FileV4ControlDirection.ReceiverToSender
                }
            },
            type = type,
            payload = payload,
            serializer = serializer,
            correlationId = correlationId,
            retry = retry,
        )
        // Publication (or the failed result) is already persisted. The receiver's result
        // remains final even when its receipt is lost or the sender forgot the session.
        if (type == FILE_V4_RESULT && incoming[delivery.sessionId]?.peerDeviceId == peerDeviceId) return
        when (delivery.outcome) {
            FileV4DeliveryOutcome.Acknowledged,
            FileV4DeliveryOutcome.Sent,
            -> Unit
            FileV4DeliveryOutcome.UnknownSession -> {
                if (interrupt(delivery.sessionId)) {
                    throw FileV4DeliveryException("colink:transfer.interrupted.v1")
                }
            }
            FileV4DeliveryOutcome.DeadlineExceeded -> {
                handleDeliveryFailure(delivery.sessionId, peerDeviceId)
                if (type != FILE_V4_CANCEL) {
                    sendCancelOnce(peerDeviceId, delivery.sessionId, "File transfer control delivery failed")
                }
                throw FileV4DeliveryException("colink:transfer.peer_unreachable.v1")
            }
        }
    }

    private suspend fun tunnelAvailable(): Boolean = tunnelBroker.isAvailable()

    private suspend fun persistOutgoingState(
        session: FileV4OutgoingSession,
        status: String,
        route: String,
    ): Boolean {
        val sessionId = session.machine.snapshot.sessionId
        if (outgoing[sessionId] !== session || !session.claimPersistedState(status, route)) return false
        return transferStore.updateActiveState(
            sessionId,
            status,
            route,
            controlScheduler.nowMillis(),
        )
    }

    private suspend fun updateTransfer(
        sessionId: String,
        status: String,
        route: String? = null,
        error: String? = null,
        localUri: String? = null,
        transferredBytes: Long? = null,
    ) {
        transferStore.update(sessionId, status, route, error, localUri, transferredBytes)
    }

    private suspend fun failIncoming(sessionId: String, reason: String, message: String?) {
        incoming[sessionId]?.machine?.fail(reason)
        incoming[sessionId]?.staging?.discard()
        updateTransfer(sessionId, "failed", error = reason)
        finishIncoming(sessionId)
        CoLinkLog.w("FileV4", "incoming transfer failed session=${sessionId.take(8)} reason=$reason message=$message")
    }

    private suspend fun failOutgoing(sessionId: String, reason: String, message: String?) {
        outgoing[sessionId]?.machine?.fail(reason)
        dataRegistry.unregister(sessionId)
        updateTransfer(sessionId, "failed", error = reason)
        finishOutgoing(sessionId)
        CoLinkLog.w("FileV4", "outgoing transfer failed session=${sessionId.take(8)} reason=$reason message=$message")
    }

    private suspend fun interrupt(sessionId: String): Boolean {
        // Terminal sessions can remain registered while their final control message is in flight.
        // A late unknown-session receipt must neither rewrite them nor trigger failure cleanup.
        var interrupted = false
        if (incoming[sessionId]?.machine?.isTerminal() == false) {
            failIncoming(sessionId, "colink:transfer.interrupted.v1", null)
            interrupted = true
        }
        if (outgoing[sessionId]?.machine?.isTerminal() == false) {
            failOutgoing(sessionId, "colink:transfer.interrupted.v1", null)
            interrupted = true
        }
        return interrupted
    }

    private fun finishIncoming(sessionId: String) {
        val session = incoming.remove(sessionId) ?: return
        session.expiryJob?.cancel()
        session.progressPublisher?.stop()
        controlChannel.tombstone(sessionId)
        notifier.cancelFileOffer(sessionId)
    }

    private fun finishOutgoing(sessionId: String) {
        val session = outgoing.remove(sessionId) ?: return
        session.idleJob?.cancel()
        controlChannel.tombstone(sessionId)
    }

    private fun <T> decode(element: JsonElement, serializer: KSerializer<T>): T? =
        runCatching { json.decodeFromJsonElement(serializer, element) }.getOrNull()

    private fun validSummary(summary: FileV4Summary): Boolean {
        val expectedTopLevelSize = minOf(32, summary.topLevelCount)
        val topNames = summary.topLevel.map { foldFileV4Path(it.name) }
        val listedBytes = runCatching {
            summary.topLevel.fold(0L) { total, item -> Math.addExact(total, item.size) }
        }.getOrNull() ?: return false
        return summary.topLevelCount > 0 && summary.topLevel.size == expectedTopLevelSize &&
            summary.fileCount >= 0 && summary.dirCount >= 0 && summary.totalBytes >= 0 && summary.skippedCount >= 0 &&
            summary.fileCount + summary.dirCount in summary.topLevelCount..FILE_V4_MAX_ENTRIES &&
            topNames.size == topNames.toSet().size &&
            summary.topLevel.count { it.kind == "file" } <= summary.fileCount &&
            summary.topLevel.count { it.kind == "dir" } <= summary.dirCount &&
            (summary.topLevelCount > 32 && listedBytes <= summary.totalBytes || listedBytes == summary.totalBytes) &&
            summary.topLevel.all {
                it.kind in setOf("file", "dir") && it.size >= 0 && '/' !in it.name && validateFileV4Path(it.name) == null
            }
    }

    private fun newToken(): String = ByteArray(32)
        .also(SecureRandom()::nextBytes)
        .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    private fun isUuidV4(value: String): Boolean = runCatching {
        val uuid = UUID.fromString(value)
        uuid.version() == 4 && uuid.toString() == value.lowercase()
    }.getOrDefault(false)

    private companion object {
        const val OFFER_EXPIRY_MILLIS = 60_000L
        const val SENDER_IDLE_CHECK_MILLIS = 15_000L
        const val SENDER_IDLE_TIMEOUT_MILLIS = 5 * 60_000L
    }
}
