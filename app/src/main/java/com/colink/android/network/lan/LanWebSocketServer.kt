package com.colink.android.network.lan

import android.content.Context
import android.net.Uri
import com.colink.android.crypto.Handshake
import com.colink.android.crypto.LanSessionCrypto
import com.colink.android.data.local.datastore.SettingsDataStore
import com.colink.android.domain.model.DeviceIdentity
import com.colink.android.developer.DeveloperFaultManager
import com.colink.android.developer.TrafficMonitor
import com.colink.android.network.message.AuthChallengePayload
import com.colink.android.network.message.AuthResponsePayload
import com.colink.android.network.message.BUSINESS_PROTOCOL_VERSION
import com.colink.android.network.message.BusinessEnvelope
import com.colink.android.network.message.BusinessKeyExchangeNoncePayload
import com.colink.android.network.message.BusinessKeyExchangePayload
import com.colink.android.network.message.BusinessNegotiatePayload
import com.colink.android.network.message.BusinessVersionAckPayload
import com.colink.android.network.message.BusinessVersionPayload
import com.colink.android.network.message.EmptyPayload
import com.colink.android.network.message.EncryptedBusinessPayload
import com.colink.android.network.message.LAN_PROTOCOL_VERSION
import com.colink.android.network.message.LanEnvelope
import com.colink.android.network.message.LanRejectPayload
import com.colink.android.network.message.PairingIdentityPayload
import com.colink.android.network.message.ProtocolHelloAckEnvelope
import com.colink.android.network.message.ProtocolHelloEnvelope
import com.colink.android.network.message.ProtocolHelloPayload
import com.colink.android.network.message.SwimEnvelope
import com.colink.android.network.message.SwimGossip
import com.colink.android.network.message.SwimPayload
import com.colink.android.network.message.VersionAckPayload
import com.colink.android.network.message.checkBusinessProtocolVersion
import com.colink.android.network.message.checkLanProtocolVersion
import com.colink.android.network.filev4.FileV4DataRegistry
import com.colink.android.network.filev4.fileV4DataRoutes
import com.colink.android.network.message.negotiatedLanProtocolVersion
import com.colink.android.network.message.supportsLanKeyExchange
import com.colink.android.network.message.supportsLanKeyExchangeNonce
import com.colink.android.network.message.supportsLanPairString
import com.colink.android.network.message.supportsLanPairStringV2
import com.colink.android.network.transfer.FileDataFrame
import com.colink.android.network.tls.createEphemeralTlsServerIdentity
import com.colink.android.network.camera.CameraDataFrame
import com.colink.android.util.CoLinkLog
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.application.serverConfig
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.EngineConnectorBuilder
import io.ktor.server.engine.applicationEnvironment
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.netty.NettyApplicationCall
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.netty.buffer.ByteBuf
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.ByteToMessageDecoder
import io.netty.handler.ssl.SslContext
import io.netty.handler.ssl.SslContextBuilder
import io.netty.handler.ssl.SslHandler
import io.netty.handler.timeout.ReadTimeoutHandler
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.BindException
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

const val LAN_PORT = 27_777
private const val MIN_LAN_PORT = 1_024
private const val RANDOM_LAN_PORT_MIN = 20_000
private const val MAX_LAN_PORT = 65_535
private const val HANDSHAKE_TIMEOUT_MILLIS = 10_000L
private const val PAIRING_TIMEOUT_MILLIS = 240_000L
private const val HEARTBEAT_INTERVAL_MILLIS = 15_000L
private const val KEEPALIVE_TIMEOUT_MILLIS = 45_000L
private const val KEY_EXCHANGE_TIMESTAMP_WINDOW_MILLIS = 30_000L
private const val SWIM_MAX_BODY_BYTES = 16 * 1024
private const val CAMERA_SEND_BUFFER_CAPACITY = 3
private const val FILE_V3_PROGRESS_INTERVAL_MILLIS = 500L
private const val WEBSOCKET_SHUTDOWN_TIMEOUT_MILLIS = 1_000L
private val RANGE_HEADER = Regex("bytes=(\\d+)-")
private val HTTP_MISDIRECTED_REQUEST = HttpStatusCode(421, "Misdirected Request")
private const val REASON_AUTH_UNKNOWN_DEVICE = "colink:auth.unknown_device.v1"
private const val REASON_AUTH_KEY_CHANGED = "colink:auth.key_changed.v1"
private const val REASON_KEY_EXCHANGE_SIGNATURE_INVALID = "colink:key_exchange.signature_invalid.v1"
private const val REASON_KEY_EXCHANGE_TIMESTAMP_EXPIRED = "colink:key_exchange.timestamp_expired.v1"
private const val REASON_KEY_EXCHANGE_GENERIC = "colink:key_exchange.generic.v1"
private val SERVER_STOPPING_CLOSE_REASON = CloseReason(CloseReason.Codes.GOING_AWAY, "LAN server stopping")
private const val MESSAGE_AUTH_UNKNOWN_DEVICE = "No trust record for this device"
private const val MESSAGE_AUTH_KEY_CHANGED = "Peer public key differs from stored trust record"
private const val MESSAGE_KEY_EXCHANGE_SIGNATURE_INVALID = "Ephemeral key signature verification failed"
private const val MESSAGE_KEY_EXCHANGE_TIMESTAMP_EXPIRED = "Ephemeral key timestamp expired"
private const val MESSAGE_KEY_EXCHANGE_GENERIC = "Ephemeral key exchange failed"

@Singleton
class LanWebSocketServer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsDataStore: SettingsDataStore,
    private val lanRuntimeState: LanRuntimeState,
    private val json: Json,
    private val handshake: Handshake,
    private val lanSwimClient: LanSwimClient,
    private val lanTrustStore: LanTrustStore,
    private val pairingCoordinator: LanPairingCoordinator,
    private val pairStringStore: PairStringStore,
    private val fileV4DataRegistry: FileV4DataRegistry,
    private val developerFaultManager: DeveloperFaultManager? = null,
    private val trafficMonitor: TrafficMonitor? = null,
) {
    private val peers = ConcurrentHashMap<String, ServerPeerConnection>()
    private val transferTokens = ConcurrentHashMap<String, String>()
    private val transferConnections = ConcurrentHashMap<String, DefaultWebSocketServerSession>()
    private val fileV3Transfers = ConcurrentHashMap<String, FileV3Transfer>()
    private val cameraTokens = ConcurrentHashMap<String, String>()
    private val cameraV2Tokens = ConcurrentHashMap<String, String>()
    private val cameraConnections = ConcurrentHashMap<String, DefaultWebSocketServerSession>()
    private val cameraSenders = ConcurrentHashMap<String, Channel<CameraDataFrame>>()
    private val activeSessions = ConcurrentHashMap.newKeySet<DefaultWebSocketServerSession>()
    private val activeSessionJobs = ConcurrentHashMap.newKeySet<Job>()
    private val stopping = AtomicBoolean(true)
    private var engine: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>? = null
    private var port: Int? = null
    private var tlsCertificate: TemporaryTlsCertificate? = null
    private var fileV4Engine: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>? = null
    private var fileV4Port: Int? = null
    private var listener: Listener? = null
    internal var requestReadTimeoutSeconds: Int = (HANDSHAKE_TIMEOUT_MILLIS / 1_000L).toInt()

    @Synchronized
    fun start(listener: Listener): Int? {
        if (engine != null) {
            this.listener = listener
            return port
        }
        stopping.set(false)
        this.listener = listener
        val temporaryTlsCertificate = runCatching { persistentTlsCertificate() }
            .getOrElse { error ->
                CoLinkLog.w("LAN", "failed to create TLS certificate", error)
                stopping.set(true)
                this.listener = null
                return null
            }
        for (candidatePort in lanPortCandidates()) {
            if (!isLanPortAvailable(candidatePort)) {
                continue
            }
            val candidate = createEngine(candidatePort, temporaryTlsCertificate)
            val startResult = runCatching { candidate.start(wait = false) }
            if (startResult.isSuccess) {
                engine = candidate
                port = candidatePort
                tlsCertificate = temporaryTlsCertificate
                CoLinkLog.i(
                    "LAN",
                    "LAN server started port=$candidatePort preferredPort=$LAN_PORT",
                )
                return candidatePort
            }
            runCatching { candidate.stop(gracePeriodMillis = 0, timeoutMillis = 0) }
            val error = requireNotNull(startResult.exceptionOrNull())
            if (!error.isLanPortInUse()) {
                CoLinkLog.w("LAN", "LAN server failed to start port=$candidatePort", error)
                stopping.set(true)
                this.listener = null
                return null
            }
        }
        CoLinkLog.w("LAN", "no available LAN port")
        stopping.set(true)
        this.listener = null
        return null
    }

    @Synchronized
    fun stop() {
        stopping.set(true)
        cameraSenders.values.forEach { it.close() }
        closeActiveSessions()
        val runningEngine = engine
        try {
            runningEngine?.stop(gracePeriodMillis = 500, timeoutMillis = 1_000)
        } finally {
            engine = null
            port = null
            peers.clear()
            transferTokens.clear()
            transferConnections.clear()
            fileV3Transfers.clear()
            cameraTokens.clear()
            cameraV2Tokens.clear()
            cameraConnections.clear()
            cameraSenders.clear()
            activeSessions.clear()
            activeSessionJobs.clear()
            pairStringStore.clear()
            listener = null
        }
        CoLinkLog.i("LAN", "LAN server stopped")
    }

    @Synchronized
    fun isRunning(): Boolean = engine != null

    @Synchronized
    fun currentPort(): Int? = port

    @Synchronized
    fun currentTlsFingerprint(): String? = tlsCertificate?.fingerprint

    private fun persistentTlsCertificate(): TemporaryTlsCertificate =
        tlsCertificate ?: createTemporaryTlsCertificate().also { tlsCertificate = it }

    /** Independent of LAN availability; retained until ConnectionManager stops. */
    @Synchronized
    fun startFileV4Endpoint(): Int? {
        fileV4Port?.let { return it }
        var candidate: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>? = null
        return try {
            val certificate = persistentTlsCertificate()
            val rootConfig = serverConfig(applicationEnvironment()) {
                watchPaths = emptyList()
                module {
                    routing { fileV4DataRoutes(fileV4DataRegistry, trafficMonitor = trafficMonitor) }
                }
            }
            val endpoint = embeddedServer(Netty, rootConfig = rootConfig, configure = {
                connectors.add(EngineConnectorBuilder().apply {
                    host = "127.0.0.1"
                    port = 0
                })
                channelPipelineConfig = {
                    addFirst("ssl", certificate.sslContext.newHandler(channel().alloc()))
                }
            })
            candidate = endpoint
            endpoint.start(wait = false)
            val boundPort = runBlocking { endpoint.engine.resolvedConnectors().single().port }
            fileV4Engine = endpoint
            fileV4Port = boundPort
            boundPort
        } catch (error: Exception) {
            runCatching { candidate?.stop(gracePeriodMillis = 0, timeoutMillis = 0) }
            CoLinkLog.w("LAN", "failed to start file v4 loopback endpoint", error)
            null
        }
    }

    @Synchronized
    fun stopFileV4Endpoint() {
        try {
            fileV4Engine?.stop(gracePeriodMillis = 500, timeoutMillis = 1_000)
        } finally {
            fileV4Engine = null
            fileV4Port = null
        }
    }

    fun createPairString(identity: DeviceIdentity, legacy: Boolean = false): String =
        pairStringStore.issue(identity, legacy)

    private fun createEngine(
        port: Int,
        certificate: TemporaryTlsCertificate,
    ): EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration> {
        val rootConfig = serverConfig(applicationEnvironment()) {
            watchPaths = emptyList()
            module {
                install(WebSockets)
                routing {
                    post("/peer/swim/v1") { call.handleSwimPing() }
                    webSocket("/peer") {
                        trafficMonitor?.recordWebSocket("connect", "lan", "ok")
                        try {
                            trackSession(this, ::handlePeer)
                        } finally {
                            trafficMonitor?.recordWebSocket("disconnect", "lan", "closed")
                        }
                    }
                    webSocket("/transfer/{sessionId}") { trackSession(this, ::handleTransfer) }
                    webSocket("/camera-stream/{sessionId}") { trackSession(this, ::handleCamera) }
                    get("/transfer/v3/{sessionId}") { call.handleFileV3Transfer() }
                    fileV4DataRoutes(fileV4DataRegistry, trafficMonitor = trafficMonitor)
                    get("/camera/v2/{sessionId}") { call.handleCameraV2Stream() }
                }
            }
        }
        return embeddedServer(
            factory = Netty,
            rootConfig = rootConfig,
            configure = {
                connectors.add(EngineConnectorBuilder().apply {
                    host = "0.0.0.0"
                    this.port = port
                })
                requestReadTimeoutSeconds = this@LanWebSocketServer.requestReadTimeoutSeconds
                channelPipelineConfig = {
                    addFirst("colink-tls-multiplexer", TlsOrPlaintextHandler(certificate.sslContext))
                    developerFaultManager?.let { addAfter("codec", "developer-lan-http", com.colink.android.developer.LanHttpFaultHandler(it)) }
                }
            },
        )
    }

    private suspend fun trackSession(
        session: DefaultWebSocketServerSession,
        handler: suspend (DefaultWebSocketServerSession) -> Unit,
    ) {
        val job = currentCoroutineContext()[Job]
        activeSessions.add(session)
        job?.let(activeSessionJobs::add)
        try {
            if (stopping.get()) {
                session.close(SERVER_STOPPING_CLOSE_REASON)
                return
            }
            handler(session)
        } finally {
            activeSessions.remove(session)
            job?.let(activeSessionJobs::remove)
        }
    }

    private fun closeActiveSessions() {
        if (activeSessions.isEmpty()) return
        val completed = runBlocking {
            withTimeoutOrNull(WEBSOCKET_SHUTDOWN_TIMEOUT_MILLIS) {
                activeSessions.toList()
                    .map { session ->
                        launch {
                            runCatching { session.close(SERVER_STOPPING_CLOSE_REASON) }
                                .onFailure { error -> CoLinkLog.w("LAN", "failed to close WebSocket session", error) }
                        }
                    }
                    .joinAll()
                activeSessionJobs.toList().joinAll()
                true
            }
        } == true
        if (!completed) {
            CoLinkLog.w(
                "LAN",
                "timed out waiting for WebSocket shutdown sessions=${activeSessions.size} jobs=${activeSessionJobs.size}",
            )
        }
    }

    private suspend fun ApplicationCall.handleFileV3Transfer() {
        if (request.local.scheme != "https") {
            respond(HTTP_MISDIRECTED_REQUEST)
            return
        }
        val sessionId = parameters["sessionId"]?.takeIf { it.isNotBlank() } ?: run {
            respond(HttpStatusCode.NotFound)
            return
        }
        val transfer = fileV3Transfers[sessionId] ?: run {
            respond(HttpStatusCode.NotFound)
            return
        }
        val token = request.headers[HttpHeaders.Authorization]
            ?.takeIf { it.startsWith("Bearer ") }
            ?.removePrefix("Bearer ")
            ?.takeIf { it.isNotEmpty() }
        if (token == null || !constantTimeEquals(token, transfer.token)) {
            respond(HttpStatusCode.Unauthorized)
            return
        }
        val start = parseRangeStart(request.headers[HttpHeaders.Range], transfer.fileSize) ?: run {
            respond(HttpStatusCode.RequestedRangeNotSatisfiable)
            return
        }
        if (!transfer.active.compareAndSet(false, true)) {
            respond(HttpStatusCode.Conflict)
            return
        }
        transfer.started.set(true)
        try {
            val input = context.contentResolver.openInputStream(Uri.parse(transfer.localUri)) ?: run {
                respond(HttpStatusCode.NotFound)
                return
            }
            input.use {
                val contentLength = transfer.fileSize - start
                val status = if (start == 0L && request.headers[HttpHeaders.Range] == null) {
                    HttpStatusCode.OK
                } else {
                    HttpStatusCode.PartialContent
                }
                response.headers.append(HttpHeaders.AcceptRanges, "bytes")
                if (status == HttpStatusCode.PartialContent) {
                    response.headers.append(
                        HttpHeaders.ContentRange,
                        "bytes $start-${transfer.fileSize - 1}/${transfer.fileSize}",
                    )
                }
                respondOutputStream(
                    contentType = ContentType.Application.OctetStream,
                    status = status,
                    contentLength = contentLength,
                ) {
                    skipFully(input, start)
                    copyRange(input, this, contentLength) { copiedBytes ->
                        transfer.reportProgress(start + copiedBytes)
                    }
                    transfer.reportProgress(start + contentLength)
                }
            }
        } finally {
            transfer.active.set(false)
        }
    }

    private suspend fun ApplicationCall.handleCameraV2Stream() {
        if (request.local.scheme != "https") {
            respond(HTTP_MISDIRECTED_REQUEST)
            return
        }
        val sessionId = parameters["sessionId"]?.takeIf { it.isNotBlank() } ?: run {
            respond(HttpStatusCode.NotFound)
            return
        }
        val expected = cameraV2Tokens[sessionId] ?: run {
            respond(HttpStatusCode.NotFound)
            return
        }
        val token = request.headers[HttpHeaders.Authorization]
            ?.takeIf { it.startsWith("Bearer ") }
            ?.removePrefix("Bearer ")
            ?.takeIf { it.isNotEmpty() }
        if (token == null || !constantTimeEquals(token, expected)) {
            respond(HttpStatusCode.Unauthorized)
            return
        }
        if (!cameraV2Tokens.remove(sessionId, expected)) {
            respond(HttpStatusCode.Unauthorized)
            return
        }
        val sender = Channel<CameraDataFrame>(CAMERA_SEND_BUFFER_CAPACITY)
        val previous = cameraSenders.putIfAbsent(sessionId, sender)
        if (previous != null) {
            sender.close()
            respond(HttpStatusCode.Conflict)
            return
        }
        response.headers.append(HttpHeaders.CacheControl, "no-store")
        val engineCall = (this as? RoutingCall)?.pipelineCall?.engineCall ?: this
        val nettyContext = checkNotNull((engineCall as? NettyApplicationCall)?.context) {
            "camera v2 streaming requires the Netty engine"
        }
        // Ktor's request read timeout remains active after the GET has been parsed. Camera V2 is
        // a server-to-controller stream, so no further request bytes arrive and that handler would
        // otherwise close a healthy stream after the global request timeout.
        nettyContext.pipeline().get(ReadTimeoutHandler::class.java)?.let { timeoutHandler ->
            nettyContext.pipeline().remove(timeoutHandler)
        }
        var connected = false
        try {
            respondOutputStream(ContentType.Application.OctetStream, HttpStatusCode.OK) {
                // Commit the status and headers before waiting for camera.v2.ready. The controller
                // cannot send ready until it has received this response, and the host cannot emit
                // frames until ready and alive have both arrived.
                flush()
                nettyContext.executor().execute(nettyContext::flush)
                connected = true
                CoLinkLog.i(
                    "CameraLAN",
                    "v2 data stream attached session=${CoLinkLog.shortId(sessionId)} sendCapacity=$CAMERA_SEND_BUFFER_CAPACITY",
                )
                listener?.onCameraConnected(sessionId)
                for (frame in sender) {
                    write(frame.encode())
                    flush()
                }
            }
        } finally {
            cameraSenders.remove(sessionId, sender)
            sender.close()
            if (connected) {
                CoLinkLog.i("CameraLAN", "v2 data stream detached session=${CoLinkLog.shortId(sessionId)}")
                listener?.onCameraClosed(sessionId)
            }
        }
    }

    private fun parseRangeStart(range: String?, fileSize: Long): Long? {
        if (range == null) {
            return 0L
        }
        val match = RANGE_HEADER.matchEntire(range) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        return start.takeIf { it < fileSize }
    }

    private fun constantTimeEquals(left: String, right: String): Boolean =
        MessageDigest.isEqual(left.encodeToByteArray(), right.encodeToByteArray())

    private fun skipFully(input: InputStream, offset: Long) {
        var remaining = offset
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else {
                if (input.read() == -1) {
                    error("file ended before requested range")
                }
                remaining -= 1
            }
        }
    }

    private fun copyRange(
        input: InputStream,
        output: java.io.OutputStream,
        byteCount: Long,
        onProgress: (Long) -> Unit,
    ) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var remaining = byteCount
        var copied = 0L
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) {
                error("file ended before response completed")
            }
            output.write(buffer, 0, read)
            remaining -= read
            copied += read
            onProgress(copied)
        }
    }

    private fun isLanPortAvailable(port: Int): Boolean =
        runCatching {
            ServerSocket().use { socket ->
                socket.reuseAddress = false
                socket.bind(InetSocketAddress("0.0.0.0", port))
            }
        }.isSuccess

    suspend fun send(
        deviceId: String,
        message: BusinessEnvelope,
        correlationId: String? = null,
        envelopeId: String? = null,
    ): Boolean {
        val connection = peers[deviceId] ?: return false
        val payload = connection.crypto.encrypt(message)
        val sent = runCatching {
            if (envelopeId == null) {
                connection.session.sendLanMessage(
                    connection.identity,
                    deviceId,
                    "business.v1.message",
                    payload,
                    correlationId,
                    connection.sequence,
                )
            } else {
                connection.session.sendLanMessageWithId(
                    connection.identity,
                    deviceId,
                    "business.v1.message",
                    payload,
                    envelopeId,
                    correlationId,
                    connection.sequence,
                )
            }
            true
        }.getOrDefault(false)
        if (!sent) {
            peers.remove(deviceId, connection)
        }
        return sent
    }

    fun hasPeer(deviceId: String): Boolean = peers.containsKey(deviceId)

    fun peerBusinessVersion(deviceId: String): String? = peers[deviceId]?.businessVersion

    fun dropConnection(deviceId: String): Boolean {
        val active = peers[deviceId] ?: return false
        active.session.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        CoLinkLog.w("Developer", "fault fired kind=disconnect transport=lan")
        return true
    }

    suspend fun disconnect(deviceId: String) {
        peers.remove(deviceId)?.let { runCatching { it.session.close() } }
    }

    fun registerTransferToken(sessionId: String, token: String) {
        transferTokens[sessionId] = token
    }

    suspend fun unregisterTransfer(sessionId: String) {
        transferTokens.remove(sessionId)
        transferConnections.remove(sessionId)?.let { runCatching { it.close() } }
    }

    suspend fun sendTransferFrame(sessionId: String, frame: FileDataFrame): Boolean {
        val session = transferConnections[sessionId] ?: return false
        return runCatching {
            session.send(Frame.Binary(fin = true, data = frame.encode()))
            true
        }.getOrDefault(false)
    }

    fun registerFileV3Transfer(
        sessionId: String,
        token: String,
        localUri: String,
        fileSize: Long,
        onProgress: (Long) -> Unit,
    ): String {
        require(fileSize >= 0) { "file size must not be negative" }
        val certificate = checkNotNull(tlsCertificate) { "LAN server is not running" }
        val transfer = FileV3Transfer(
            token = token,
            localUri = localUri,
            fileSize = fileSize,
            onProgress = onProgress,
        )
        check(fileV3Transfers.putIfAbsent(sessionId, transfer) == null) { "file transfer is already registered" }
        return certificate.fingerprint
    }

    fun unregisterFileV3Transfer(sessionId: String) {
        fileV3Transfers.remove(sessionId)
    }

    fun hasFileV3TransferStarted(sessionId: String): Boolean =
        fileV3Transfers[sessionId]?.started?.get() == true

    fun registerCameraToken(sessionId: String, token: String) {
        cameraTokens[sessionId] = token
    }

    fun registerCameraV2(sessionId: String, token: String): String {
        val certificate = checkNotNull(tlsCertificate) { "LAN server is not running" }
        check(cameraV2Tokens.putIfAbsent(sessionId, token) == null) { "camera stream is already registered" }
        return certificate.fingerprint
    }

    suspend fun unregisterCamera(sessionId: String) {
        cameraTokens.remove(sessionId)
        cameraV2Tokens.remove(sessionId)
        cameraSenders.remove(sessionId)?.close()
        cameraConnections.remove(sessionId)?.let { runCatching { it.close() } }
    }

    fun sendCameraFrame(sessionId: String, frame: CameraDataFrame): Boolean {
        val accepted = cameraSenders[sessionId]?.trySend(frame)?.isSuccess == true
        if (!accepted && frame.keyframe) {
            CoLinkLog.w(
                "CameraLAN",
                "keyframe rejected session=${CoLinkLog.shortId(sessionId)} sequence=${frame.sequence} bytes=${frame.payload.size}",
            )
        }
        return accepted
    }

    private suspend fun handlePeer(session: DefaultWebSocketServerSession) {
        val identity = settingsDataStore.currentDeviceIdentity() ?: return session.close()
        val state = ServerPeerState(identity = identity, expectedDeviceId = null, allowPairing = true, initiator = false)
        var connectedPeerId: String? = null
        var connection: ServerPeerConnection? = null
        var keepaliveJob: Job? = null
        try {
            sendHello(session, identity)
            val ready = runPeerHandshake(session, state)
            if (ready == null) {
                session.close()
                return
            }
            connectedPeerId = ready.peerId
            peers.remove(ready.peerId)?.let { runCatching { it.session.close() } }
            val establishedConnection = ServerPeerConnection(session, ready.crypto, identity, ready.businessVersion, state.sequence)
            connection = establishedConnection
            peers[ready.peerId] = establishedConnection
            listener?.onConnected(ready.peerId)
            keepaliveJob = launchKeepaliveMonitor(ready.peerId, establishedConnection)
            while (true) {
                val remainingMillis = KEEPALIVE_TIMEOUT_MILLIS - (System.currentTimeMillis() - establishedConnection.lastApplicationActivityMillis)
                if (remainingMillis <= 0) {
                    session.close()
                    break
                }
                val frame = withTimeoutOrNull(remainingMillis) {
                    session.incoming.receiveCatching().getOrNull()
                } ?: continue
                val text = (frame as? Frame.Text)?.readText() ?: continue
                val envelope = runCatching { json.decodeFromString(LanEnvelope.serializer(), text) }.getOrNull() ?: continue
                if (envelope.from != ready.peerId || envelope.to != identity.deviceId) {
                    continue
                }
                if (envelope.type == "heartbeat.v1.ping") {
                    establishedConnection.touchApplicationActivity()
                    session.sendLanMessage(identity, ready.peerId, "heartbeat.v1.pong", EmptyPayload, envelope.id, establishedConnection.sequence)
                    continue
                }
                if (envelope.type == "heartbeat.v1.pong") {
                    if (establishedConnection.consumeHeartbeat(envelope.correlationId)) {
                        establishedConnection.touchApplicationActivity()
                    }
                    continue
                }
                if (envelope.type != "business.v1.message") {
                    establishedConnection.touchApplicationActivity()
                    continue
                }
                establishedConnection.touchApplicationActivity()
                val payload = runCatching {
                    json.decodeFromJsonElement(EncryptedBusinessPayload.serializer(), envelope.payload)
                }.getOrNull() ?: continue
                val message = runCatching { ready.crypto.decrypt(payload) }.getOrNull() ?: continue
                listener?.onMessage(ready.peerId, envelope.id, envelope.correlationId, message)
            }
        } finally {
            state.pairStringToken?.let(pairStringStore::cancel)
            keepaliveJob?.cancelAndJoin()
            val peerId = connectedPeerId
            val disconnectedConnection = connection
            if (peerId != null && disconnectedConnection != null && peers.remove(peerId, disconnectedConnection)) {
                listener?.onDisconnected(peerId)
            }
        }
    }

    private suspend fun runPeerHandshake(session: DefaultWebSocketServerSession, state: ServerPeerState): ReadyPeer? {
        val startedAt = System.currentTimeMillis()
        while (System.currentTimeMillis() - startedAt < PAIRING_TIMEOUT_MILLIS) {
            val pairingRequestId = state.pairingRequestId
            val remainingMillis = PAIRING_TIMEOUT_MILLIS - (System.currentTimeMillis() - startedAt)
            val readTimeoutMillis = if (pairingRequestId == null) {
                minOf(HANDSHAKE_TIMEOUT_MILLIS, remainingMillis)
            } else {
                remainingMillis + HANDSHAKE_TIMEOUT_MILLIS
            }
            val text = try {
                withTimeout(readTimeoutMillis) { session.readTextMessage() }
            } catch (_: TimeoutCancellationException) {
                pairingRequestId?.let { pairingCoordinator.fail(it, REASON_PAIRING_TIMEOUT) }
                state.setPairingRequest(null)
                return null
            }
            if (text == null) {
                pairingRequestId?.let { pairingCoordinator.fail(it, REASON_PAIRING_CONNECTION_CLOSED) }
                state.setPairingRequest(null)
                return null
            }
            if (!state.helloAckReceived) {
                val ack = runCatching { json.decodeFromString(ProtocolHelloAckEnvelope.serializer(), text) }.getOrNull()
                if (ack?.type == "protocol.hello-ack") {
                    if (!ack.payload.compatible) {
                        state.rejectProtocol()
                    } else {
                        state.markHelloAckReceived()
                    }
                    continue
                }
            }

            if (!state.helloReceived) {
                val hello = runCatching { json.decodeFromString(ProtocolHelloEnvelope.serializer(), text) }.getOrNull()
                if (hello?.type != "protocol.hello") {
                    continue
                }
                state.receiveHello(hello.payload.deviceId, hello.payload.protocolVersion)
                listener?.onPeerP2pVersion(hello.payload.deviceId, hello.payload.protocolVersion)
                val compatibility = checkLanProtocolVersion(hello.payload.protocolVersion)
                sendHelloAck(session, VersionAckPayload(compatibility.compatible, compatibility.reason, compatibility.message))
                state.markHelloAckSent()
                if (!compatibility.compatible) {
                    state.rejectProtocol()
                    continue
                }
                val forcePairing = hello.payload.extensions.jsonObject["forcePairing"]
                    ?.jsonPrimitive
                    ?.booleanOrNull == true
                val record = lanTrustStore.get(hello.payload.deviceId)
                if (!forcePairing && record?.let { it.trustedByLan || it.trustedByCloud } == true) {
                    state.prepareAuthentication(record.publicKey, record.name)
                }
                continue
            }

            if (!state.helloAckReceived) {
                if (!state.helloAckSent || state.protocolRejected) {
                    continue
                }
            }

            val envelope = runCatching { json.decodeFromString(LanEnvelope.serializer(), text) }.getOrNull() ?: continue
            val peerId = state.peerId ?: continue
            if (envelope.from != peerId || envelope.to != state.identity.deviceId) {
                continue
            }
            when (envelope.type) {
                "auth.v1.challenge" -> handleAuthChallenge(session, state, envelope)
                "auth.v1.response" -> handleAuthResponse(session, state, envelope)
                "auth.v1.verified" -> state.markPeerVerified()
                "auth.v1.reject" -> {
                    val rejection = runCatching {
                        json.decodeFromJsonElement(LanRejectPayload.serializer(), envelope.payload)
                    }.getOrNull() ?: continue
                    if (rejection.reason == REASON_AUTH_KEY_CHANGED) {
                        abortAuthForKeyChange(state)
                    }
                }
                "pairing.v1.request" -> handlePairingRequest(session, state, envelope)
                "pairing.v1.complete" -> handlePairingComplete(state)
                "pairing.v1.reject" -> {
                    val rejection = runCatching {
                        json.decodeFromJsonElement(LanRejectPayload.serializer(), envelope.payload)
                    }.getOrNull() ?: continue
                    state.pairingRequestId?.let { pairingCoordinator.fail(it, rejection.reason.ifBlank { rejection.message }) }
                    state.setPairingRequest(null)
                    state.pairStringToken?.let(pairStringStore::cancel)
                    return null
                }
                "business.v1.version" -> handleBusinessVersion(session, state, envelope)
                "business.v1.version-ack" -> handleBusinessVersionAck(state, envelope)
                "business.v1.key-exchange-nonce" -> handleBusinessKeyExchangeNonce(session, state, envelope)
                "business.v1.key-exchange" -> handleBusinessKeyExchange(session, state, envelope)
                "business.v1.key-exchange-reject" -> {
                    state.rejectKeyExchange()
                    continue
                }
                "business.v1.negotiate" -> {
                    if (state.authAborted || !state.negotiationReady) {
                        continue
                    }
                    val crypto = handleBusinessNegotiate(session, state, envelope)
                    if (crypto != null) {
                        return ReadyPeer(peerId, crypto, state.peerBusinessVersion)
                    }
                }
            }
            if (!state.authAborted && state.isSecurityReady()) {
                sendBusinessVersion(session, state)
                if (state.businessVersionReady && state.requiresKeyExchange) {
                    if (state.requiresKeyExchangeNonce) {
                        sendBusinessKeyExchangeNonce(session, state)
                    } else {
                        sendBusinessKeyExchange(session, state)
                    }
                }
                if (state.negotiationReady) {
                    sendBusinessNegotiate(session, state)
                }
            }
        }
        state.pairingRequestId?.let { pairingCoordinator.fail(it, REASON_PAIRING_TIMEOUT) }
        state.setPairingRequest(null)
        return null
    }

    private suspend fun handleAuthChallenge(session: DefaultWebSocketServerSession, state: ServerPeerState, envelope: LanEnvelope) {
        val peerId = state.peerId ?: return
        val publicKey = state.peerPublicKey
        if (publicKey == null) {
            session.sendLanMessage(state.identity, peerId, "auth.v1.reject", LanRejectPayload(REASON_AUTH_UNKNOWN_DEVICE, MESSAGE_AUTH_UNKNOWN_DEVICE), envelope.id, state.sequence)
            return
        }
        val challenge = runCatching {
            json.decodeFromJsonElement(AuthChallengePayload.serializer(), envelope.payload)
        }.getOrNull() ?: return
        if (state.localNonce == null) {
            state.ensureLocalNonce { UUID.randomUUID().toString().replace("-", "") }
            session.sendLanMessage(state.identity, peerId, "auth.v1.challenge", AuthChallengePayload(state.localNonce!!), sequence = state.sequence)
        }
        val timestamp = System.currentTimeMillis()
        val signature = handshake.signAuth(state.identity.privateKey, state.identity.deviceId, timestamp, challenge.nonce)
        session.sendLanMessageWithTimestamp(state.identity, peerId, "auth.v1.response", timestamp, AuthResponsePayload(signature), envelope.id, state.sequence)
        state.markAuthResponseSent()
    }

    private suspend fun handleAuthResponse(session: DefaultWebSocketServerSession, state: ServerPeerState, envelope: LanEnvelope) {
        val peerId = state.peerId ?: return
        val nonce = state.localNonce ?: return
        val publicKey = state.peerPublicKey ?: return
        val response = runCatching {
            json.decodeFromJsonElement(AuthResponsePayload.serializer(), envelope.payload)
        }.getOrNull() ?: return
        val valid = handshake.verifyAuth(publicKey, envelope.from, envelope.timestamp, nonce, response.signature)
        if (valid) {
            state.markLocalVerified()
            session.sendLanMessage(state.identity, peerId, "auth.v1.verified", EmptyPayload, envelope.id, state.sequence)
        } else {
            session.sendLanMessage(state.identity, peerId, "auth.v1.reject", LanRejectPayload(REASON_AUTH_KEY_CHANGED, MESSAGE_AUTH_KEY_CHANGED), envelope.id, state.sequence)
            abortAuthForKeyChange(state)
        }
    }

    private suspend fun abortAuthForKeyChange(state: ServerPeerState) {
        if (state.authAborted) {
            return
        }
        val peerId = state.peerId ?: return
        state.abortAuthentication()
        lanTrustStore.clearLanPairing(peerId)
        listener?.onKeyChanged(peerId, state.peerName ?: peerId)
    }

    private suspend fun handlePairingRequest(session: DefaultWebSocketServerSession, state: ServerPeerState, envelope: LanEnvelope) {
        val peerId = state.peerId ?: return
        val request = runCatching {
            json.decodeFromJsonElement(PairingIdentityPayload.serializer(), envelope.payload)
        }.getOrNull() ?: return
        state.receivePairingPeer(
            request.publicKey,
            request.name,
            request.nonce,
            UUID.randomUUID().toString().replace("-", ""),
        )
        if (request.pairString != null) {
            val pairString = runCatching { pairStringStore.parse(request.pairString) }
                .getOrElse { error ->
                    val failure = error as? PairStringException
                    session.sendLanMessage(
                        state.identity,
                        peerId,
                        "pairing.v1.reject",
                        LanRejectPayload(
                            failure?.reason ?: REASON_PAIR_STRING_INVALID,
                            failure?.message ?: "Pair string is invalid",
                        ),
                        envelope.id,
                        state.sequence,
                    )
                    return
                }
            if (!state.supportsPairString(pairString.version)) {
                session.sendLanMessage(
                    state.identity,
                    peerId,
                    "pairing.v1.reject",
                    LanRejectPayload(REASON_PAIR_STRING_INVALID, "Pair string is invalid"),
                    envelope.id,
                    state.sequence,
                )
                return
            }
            val reservedPairString = runCatching { pairStringStore.reserve(pairString, state.identity) }
                .getOrElse { error ->
                    val failure = error as? PairStringException
                    session.sendLanMessage(
                        state.identity,
                        peerId,
                        "pairing.v1.reject",
                        LanRejectPayload(
                            failure?.reason ?: REASON_PAIR_STRING_INVALID,
                            failure?.message ?: "Pair string is invalid",
                        ),
                        envelope.id,
                        state.sequence,
                    )
                    return
                }
            state.setPairStringToken(reservedPairString.token)
            session.sendLanMessage(
                state.identity,
                peerId,
                "pairing.v1.exchange",
                PairingIdentityPayload(state.identity.publicKey, state.identity.name, state.localNonce!!),
                envelope.id,
                state.sequence,
            )
            session.sendLanMessage(
                state.identity,
                peerId,
                "pairing.v1.confirm",
                EmptyPayload,
                envelope.id,
                state.sequence,
            )
            return
        }
        session.sendLanMessage(
            state.identity,
            peerId,
            "pairing.v1.exchange",
            PairingIdentityPayload(state.identity.publicKey, state.identity.name, state.localNonce!!),
            envelope.id,
            state.sequence,
        )
        val requestId = pairingCoordinator.request(
            deviceId = peerId,
            name = request.name,
            publicKey = request.publicKey,
            code = handshake.pairingCode(request.publicKey, state.identity.publicKey, request.nonce, state.localNonce!!),
            reason = "unknown_device",
            initiatedLocally = false,
        ) { decision ->
            CoroutineScope(Dispatchers.IO).launch {
                if (state.pairingRequestId != decision.requestId) {
                    return@launch
                }
                if (decision.accepted) {
                    session.sendLanMessage(state.identity, peerId, "pairing.v1.confirm", EmptyPayload, envelope.id, state.sequence)
                } else {
                    session.sendLanMessage(
                        state.identity,
                        peerId,
                        "pairing.v1.reject",
                        LanRejectPayload(
                            decision.reason ?: REASON_PAIRING_USER_REJECTED,
                            decision.message ?: MESSAGE_PAIRING_USER_REJECTED,
                        ),
                        envelope.id,
                        state.sequence,
                    )
                    state.setPairingRequest(null)
                }
            }
        }
        state.setPairingRequest(requestId)
    }

    private suspend fun handlePairingComplete(state: ServerPeerState) {
        val peerId = state.peerId ?: return
        val publicKey = state.peerPublicKey ?: return
        val name = state.peerName ?: peerId
        lanTrustStore.trust(peerId, name, publicKey)
        state.pairingRequestId?.let { pairingCoordinator.complete(it) }
        state.pairStringToken?.let(pairStringStore::consume)
        state.completePairing()
    }

    private suspend fun sendBusinessNegotiate(session: DefaultWebSocketServerSession, state: ServerPeerState) {
        val peerId = state.peerId ?: return
        if (state.sentBusinessNegotiate || !state.negotiationReady) {
            return
        }
        state.markBusinessNegotiateSent()
        session.sendLanMessage(
            state.identity,
            peerId,
            "business.v1.negotiate",
            BusinessNegotiatePayload(LanSessionCrypto.supportedSuites, LanSessionCrypto.preferredSuite()),
            sequence = state.sequence,
        )
    }

    private suspend fun sendBusinessKeyExchange(session: DefaultWebSocketServerSession, state: ServerPeerState) {
        val peerId = state.peerId ?: return
        if (state.sentKeyExchange || state.keyExchangeRejected || (state.requiresKeyExchangeNonce && !state.keyExchangeNonceReady)) {
            return
        }
        val ephemeral = state.localEphemeralKeyPair ?: LanSessionCrypto.generateEphemeralKeyPair().also {
            state.setLocalEphemeralKeyPair(it)
        }
        val timestamp = System.currentTimeMillis()
        val signature = if (state.requiresKeyExchangeNonce) {
            handshake.signKeyExchangeV2(
                privateKey = state.identity.privateKey,
                from = state.identity.deviceId,
                to = peerId,
                ephemeralPublicKey = ephemeral.publicKey,
                localNonce = state.localKeyExchangeNonce ?: return,
                peerNonce = state.peerKeyExchangeNonce ?: return,
            )
        } else {
            handshake.signKeyExchange(
                privateKey = state.identity.privateKey,
                from = state.identity.deviceId,
                to = peerId,
                ephemeralPublicKey = ephemeral.publicKey,
                timestamp = timestamp,
            )
        }
        state.markKeyExchangeSent()
        session.sendLanMessageWithTimestamp(
            state.identity,
            peerId,
            "business.v1.key-exchange",
            timestamp,
            BusinessKeyExchangePayload(ephemeral.publicKey, signature),
            sequence = state.sequence,
        )
    }

    private suspend fun sendBusinessKeyExchangeNonce(session: DefaultWebSocketServerSession, state: ServerPeerState) {
        val peerId = state.peerId ?: return
        if (state.sentKeyExchangeNonce || state.keyExchangeRejected) {
            return
        }
        val nonce = state.ensureLocalKeyExchangeNonce()
        state.markKeyExchangeNonceSent()
        session.sendLanMessage(
            state.identity,
            peerId,
            "business.v1.key-exchange-nonce",
            BusinessKeyExchangeNoncePayload(nonce),
            sequence = state.sequence,
        )
    }

    private suspend fun handleBusinessVersion(session: DefaultWebSocketServerSession, state: ServerPeerState, envelope: LanEnvelope) {
        val peerId = state.peerId ?: return
        val payload = runCatching {
            json.decodeFromJsonElement(BusinessVersionPayload.serializer(), envelope.payload)
        }.getOrNull()
        payload?.businessVersion?.let { version ->
            listener?.onPeerBusinessVersion(peerId, version)
        }
        val compatibility = payload
            ?.let { checkBusinessProtocolVersion(it.businessVersion) }
            ?: checkBusinessProtocolVersion("")
        session.sendLanMessage(
            state.identity,
            peerId,
            "business.v1.version-ack",
            BusinessVersionAckPayload(compatibility.compatible, compatibility.reason, compatibility.message),
            envelope.id,
            state.sequence,
        )
        if (compatibility.compatible) {
            state.receiveBusinessVersion(payload?.businessVersion)
            sendBusinessVersion(session, state)
        } else {
            state.rejectBusinessVersion()
        }
    }

    private fun handleBusinessVersionAck(state: ServerPeerState, envelope: LanEnvelope) {
        val ack = runCatching {
            json.decodeFromJsonElement(BusinessVersionAckPayload.serializer(), envelope.payload)
        }.getOrNull() ?: return
        if (ack.compatible) {
            state.acknowledgeBusinessVersion()
        } else {
            state.rejectBusinessVersion()
        }
    }

    private suspend fun handleBusinessKeyExchange(session: DefaultWebSocketServerSession, state: ServerPeerState, envelope: LanEnvelope) {
        val peerId = state.peerId ?: return
        if (!state.requiresKeyExchange || !state.businessVersionReady) {
            return
        }
        if (state.requiresKeyExchangeNonce && !state.keyExchangeNonceReady) {
            return
        }
        val publicKey = state.peerPublicKey ?: return
        val payload = runCatching {
            json.decodeFromJsonElement(BusinessKeyExchangePayload.serializer(), envelope.payload)
        }.getOrNull() ?: run {
            rejectKeyExchange(session, state, envelope.id, REASON_KEY_EXCHANGE_GENERIC, MESSAGE_KEY_EXCHANGE_GENERIC)
            return
        }
        if (!state.requiresKeyExchangeNonce && kotlin.math.abs(System.currentTimeMillis() - envelope.timestamp) > KEY_EXCHANGE_TIMESTAMP_WINDOW_MILLIS) {
            rejectKeyExchange(session, state, envelope.id, REASON_KEY_EXCHANGE_TIMESTAMP_EXPIRED, MESSAGE_KEY_EXCHANGE_TIMESTAMP_EXPIRED)
            return
        }
        val valid = if (state.requiresKeyExchangeNonce) {
            handshake.verifyKeyExchangeV2(
                publicKey = publicKey,
                from = envelope.from,
                to = envelope.to,
                ephemeralPublicKey = payload.ephemeralPublicKey,
                localNonce = state.peerKeyExchangeNonce ?: return,
                peerNonce = state.localKeyExchangeNonce ?: return,
                signature = payload.signature,
            )
        } else {
            handshake.verifyKeyExchange(
                publicKey = publicKey,
                from = envelope.from,
                to = envelope.to,
                ephemeralPublicKey = payload.ephemeralPublicKey,
                timestamp = envelope.timestamp,
                signature = payload.signature,
            )
        }
        if (!valid) {
            rejectKeyExchange(session, state, envelope.id, REASON_KEY_EXCHANGE_SIGNATURE_INVALID, MESSAGE_KEY_EXCHANGE_SIGNATURE_INVALID)
            return
        }
        state.receivePeerEphemeralKey(payload.ephemeralPublicKey)
        if (!state.sentKeyExchange) {
            sendBusinessKeyExchange(session, state)
        }
        if (state.negotiationReady) {
            sendBusinessNegotiate(session, state)
        }
    }

    private suspend fun handleBusinessKeyExchangeNonce(session: DefaultWebSocketServerSession, state: ServerPeerState, envelope: LanEnvelope) {
        if (!state.requiresKeyExchangeNonce) {
            return
        }
        val payload = runCatching {
            json.decodeFromJsonElement(BusinessKeyExchangeNoncePayload.serializer(), envelope.payload)
        }.getOrNull() ?: return
        state.receivePeerKeyExchangeNonce(payload.nonce)
        if (!state.businessVersionReady) {
            return
        }
        if (!state.sentKeyExchangeNonce) {
            sendBusinessKeyExchangeNonce(session, state)
        }
        if (state.keyExchangeNonceReady) {
            sendBusinessKeyExchange(session, state)
        }
    }

    private suspend fun rejectKeyExchange(session: DefaultWebSocketServerSession, state: ServerPeerState, correlationId: String, reason: String, message: String) {
        val peerId = state.peerId ?: return
        state.rejectKeyExchange()
        session.sendLanMessage(
            state.identity,
            peerId,
            "business.v1.key-exchange-reject",
            LanRejectPayload(reason, message),
            correlationId,
            state.sequence,
        )
    }

    private suspend fun sendBusinessVersion(session: DefaultWebSocketServerSession, state: ServerPeerState) {
        val peerId = state.peerId ?: return
        if (state.sentBusinessVersion || state.businessRejected) {
            return
        }
        state.markBusinessVersionSent()
        session.sendLanMessage(
            state.identity,
            peerId,
            "business.v1.version",
            BusinessVersionPayload(BUSINESS_PROTOCOL_VERSION),
            sequence = state.sequence,
        )
    }

    private suspend fun handleBusinessNegotiate(session: DefaultWebSocketServerSession, state: ServerPeerState, envelope: LanEnvelope): LanSessionCrypto? {
        val peerId = state.peerId ?: return null
        if (!state.sentBusinessNegotiate) {
            sendBusinessNegotiate(session, state)
        }
        val negotiation = runCatching {
            json.decodeFromJsonElement(BusinessNegotiatePayload.serializer(), envelope.payload)
        }.getOrNull() ?: return null
        val suite = LanSessionCrypto.chooseSuite(LanSessionCrypto.supportedSuites, negotiation.supported, false) ?: return null
        val publicKey = state.peerPublicKey ?: return null
        return if (state.requiresKeyExchange) {
            val localEphemeral = state.localEphemeralKeyPair ?: return null
            val peerEphemeral = state.peerEphemeralPublicKey ?: return null
            LanSessionCrypto.createWithEphemeralKeys(
                json = json,
                suite = suite,
                localEphemeralPrivateKey = localEphemeral.privateKeyBytes,
                localEphemeralPublicKey = localEphemeral.publicKey,
                peerEphemeralPublicKey = peerEphemeral,
                localDeviceId = state.identity.deviceId,
                peerDeviceId = peerId,
                protocolVersion = state.negotiatedProtocolVersion,
                localIsInitiator = false,
            )
        } else {
            LanSessionCrypto.create(json, suite, state.identity.privateKey, publicKey, false)
        }
    }

    private suspend fun ApplicationCall.handleSwimPing() {
        val startedAt = System.currentTimeMillis()
        val identity = settingsDataStore.currentDeviceIdentity()
        if (identity == null) {
            respond(HttpStatusCode.Unauthorized)
            return
        }
        if ((request.headers["Content-Length"]?.toLongOrNull() ?: 0L) > SWIM_MAX_BODY_BYTES) {
            respond(HttpStatusCode.PayloadTooLarge)
            return
        }
        val body = runCatching { receiveText() }.getOrElse {
            respond(HttpStatusCode.BadRequest)
            return
        }
        val swimRequest = runCatching { json.decodeFromString(SwimEnvelope.serializer(), body) }.getOrElse {
            respond(HttpStatusCode.BadRequest)
            return
        }
        val from = swimRequest.payload.from
        val host = request.local.remoteHost
        listener?.onSwimMessage(swimRequest, host)
        val response = when (swimRequest.type) {
            "swim.ping" -> swimAck(identity, swimRequest.payload.seq)
            "swim.ping-req" -> {
                val target = swimRequest.payload.target
                if (target.isNullOrBlank()) {
                    respond(HttpStatusCode.BadRequest)
                    return
                }
                if (target == identity.deviceId) {
                    swimAck(identity, swimRequest.payload.seq)
                } else {
                    val endpoint = lanRuntimeState.endpoint(target)
                    if (endpoint == null) {
                        respond(HttpStatusCode.NotFound)
                        return
                    }
                    lanSwimClient.ping(
                        identity = identity,
                        ip = endpoint.ip,
                        port = endpoint.port,
                        incarnation = currentSwimIncarnation(identity),
                        seq = swimRequest.payload.seq,
                        gossip = swimGossip(identity),
                    ).getOrElse {
                        if (!it.isExpectedSwimProbeFailure()) {
                            CoLinkLog.w("SWIM", "ping-req target probe failed target=${CoLinkLog.shortId(target)}", it)
                        }
                        respond(HttpStatusCode.GatewayTimeout)
                        return
                    }.also {
                        if (!it.isTargetAck(target)) {
                            respond(HttpStatusCode.GatewayTimeout)
                            return
                        }
                        listener?.onSwimMessage(it, null)
                    }
                }
            }
            else -> {
                respond(HttpStatusCode.BadRequest)
                return
            }
        }
        respondText(json.encodeToString(response), ContentType.Application.Json)
        CoLinkLog.d("SWIM", "handled ${swimRequest.type} from=${CoLinkLog.shortId(from)} host=$host total=${elapsedSince(startedAt)}ms")
    }

    private fun swimAck(identity: DeviceIdentity, seq: Long): SwimEnvelope =
        SwimEnvelope(
            type = "swim.ack",
            payload = SwimPayload(
                seq = seq,
                from = identity.deviceId,
                incarnation = currentSwimIncarnation(identity),
                gossip = swimGossip(identity),
            ),
        )

    private fun currentSwimIncarnation(identity: DeviceIdentity): Long =
        listener?.currentSwimIncarnation(identity.deviceId) ?: System.currentTimeMillis()

    private fun swimGossip(identity: DeviceIdentity): List<SwimGossip> =
        listener?.currentSwimGossip(identity.deviceId)?.takeIf { it.isNotEmpty() }
            ?: listOf(SwimGossip(identity.deviceId, "alive", System.currentTimeMillis()))

    private suspend fun handleTransfer(session: DefaultWebSocketServerSession) {
        val sessionId = session.call.parameters["sessionId"]?.takeIf { it.isNotBlank() } ?: return session.close()
        val token = session.call.request.queryParameters["token"].orEmpty()
        val expected = transferTokens.remove(sessionId)
        if (expected == null || expected != token) {
            session.close()
            return
        }
        transferConnections[sessionId] = session
        listener?.onTransferConnected(sessionId)
        try {
            for (frame in session.incoming) {
                val bytes = (frame as? Frame.Binary)?.data ?: continue
                val dataFrame = FileDataFrame.decode(bytes) ?: continue
                listener?.onTransferFrame(sessionId, dataFrame)
            }
        } finally {
            transferConnections.remove(sessionId)
            listener?.onTransferClosed(sessionId)
        }
    }

    private suspend fun handleCamera(session: DefaultWebSocketServerSession) {
        val sessionId = session.call.parameters["sessionId"]?.takeIf { it.isNotBlank() } ?: return session.close()
        val token = session.call.request.queryParameters["token"].orEmpty()
        val expected = cameraTokens.remove(sessionId)
        if (expected == null || expected != token) {
            session.close()
            return
        }
        val sender = Channel<CameraDataFrame>(CAMERA_SEND_BUFFER_CAPACITY)
        cameraConnections[sessionId] = session
        cameraSenders[sessionId] = sender
        CoLinkLog.i(
            "CameraLAN",
            "data stream attached session=${CoLinkLog.shortId(sessionId)} sendCapacity=$CAMERA_SEND_BUFFER_CAPACITY",
        )
        listener?.onCameraConnected(sessionId)
        val writer = CoroutineScope(kotlin.coroutines.coroutineContext).launch {
            for (frame in sender) {
                session.send(Frame.Binary(fin = true, data = frame.encode()))
            }
        }
        try {
            for (frame in session.incoming) {
                val bytes = (frame as? Frame.Binary)?.data ?: continue
                CameraDataFrame.decode(bytes)?.let { listener?.onCameraFrame(sessionId, it) }
            }
        } finally {
            cameraSenders.remove(sessionId, sender)
            sender.close()
            writer.cancelAndJoin()
            cameraConnections.remove(sessionId)
            CoLinkLog.i("CameraLAN", "data stream detached session=${CoLinkLog.shortId(sessionId)}")
            listener?.onCameraClosed(sessionId)
        }
    }

    private suspend fun sendHello(session: DefaultWebSocketServerSession, identity: DeviceIdentity) {
        session.send(
            Frame.Text(
                json.encodeToString(
                    ProtocolHelloEnvelope(
                        type = "protocol.hello",
                        payload = ProtocolHelloPayload(
                            deviceId = identity.deviceId,
                            protocolVersion = LAN_PROTOCOL_VERSION,
                            extensions = buildJsonObject {},
                        ),
                    ),
                ),
            ),
        )
    }

    private suspend fun sendHelloAck(session: DefaultWebSocketServerSession, payload: VersionAckPayload) {
        session.send(
            Frame.Text(
                json.encodeToString(
                    ProtocolHelloAckEnvelope(
                        type = "protocol.hello-ack",
                        payload = payload,
                    ),
                ),
            ),
        )
    }

    private suspend fun DefaultWebSocketServerSession.readTextMessage(): String? {
        while (true) {
            val frame = incoming.receiveCatching().getOrNull() ?: return null
            val text = (frame as? Frame.Text)?.readText() ?: continue
            return text
        }
    }

    private suspend inline fun <reified T> DefaultWebSocketServerSession.sendLanMessage(
        identity: DeviceIdentity,
        to: String,
        type: String,
        payload: T,
        correlationId: String? = null,
        sequence: LanSequence? = null,
    ) {
        sendLanMessageWithTimestamp(identity, to, type, System.currentTimeMillis(), payload, correlationId, sequence)
    }

    private suspend inline fun <reified T> DefaultWebSocketServerSession.sendLanMessageWithTimestamp(
        identity: DeviceIdentity,
        to: String,
        type: String,
        timestamp: Long,
        payload: T,
        correlationId: String? = null,
        sequence: LanSequence? = null,
    ) {
        val envelope = LanEnvelope(
            id = UUID.randomUUID().toString(),
            type = type,
            from = identity.deviceId,
            to = to,
            seq = sequence?.next() ?: 1,
            timestamp = timestamp,
            correlationId = correlationId,
            payload = json.encodeToJsonElement(payload),
        )
        send(Frame.Text(json.encodeToString(envelope)))
    }

    private fun launchKeepaliveMonitor(deviceId: String, connection: ServerPeerConnection) =
        CoroutineScope(Dispatchers.IO).launch {
            while (peers[deviceId] === connection) {
                val inactiveMillis = System.currentTimeMillis() - connection.lastApplicationActivityMillis
                if (inactiveMillis >= KEEPALIVE_TIMEOUT_MILLIS) {
                    peers.remove(deviceId, connection)
                    runCatching { connection.session.close() }
                    return@launch
                }
                val pingId = UUID.randomUUID().toString()
                connection.rememberHeartbeat(pingId)
                runCatching {
                    connection.session.sendLanMessageWithId(connection.identity, deviceId, "heartbeat.v1.ping", EmptyPayload, pingId, sequence = connection.sequence)
                }.onFailure {
                    peers.remove(deviceId, connection)
                    runCatching { connection.session.close() }
                    return@launch
                }
                delay(HEARTBEAT_INTERVAL_MILLIS)
            }
        }

    private suspend inline fun <reified T> DefaultWebSocketServerSession.sendLanMessageWithId(
        identity: DeviceIdentity,
        to: String,
        type: String,
        payload: T,
        id: String,
        correlationId: String? = null,
        sequence: LanSequence? = null,
    ) {
        val envelope = LanEnvelope(
            id = id,
            type = type,
            from = identity.deviceId,
            to = to,
            seq = sequence?.next() ?: 1,
            timestamp = System.currentTimeMillis(),
            correlationId = correlationId,
            payload = json.encodeToJsonElement(payload),
        )
        send(Frame.Text(json.encodeToString(envelope)))
    }

    private fun createTemporaryTlsCertificate(): TemporaryTlsCertificate {
        val identity = createEphemeralTlsServerIdentity(
            commonName = "CoLink LAN Transfer",
            subjectAlternativeIpAddresses = localIpAddresses(),
        )
        val sslContext = SslContextBuilder.forServer(identity.privateKey, identity.certificate)
            .protocols("TLSv1.3", "TLSv1.2")
            .build()
        return TemporaryTlsCertificate(
            sslContext = sslContext,
            fingerprint = "sha256:${identity.fingerprintSha256}",
        )
    }

    private fun localIpAddresses(): List<String> {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
        val addresses = linkedSetOf<String>()
        while (interfaces.hasMoreElements()) {
            val networkInterface = interfaces.nextElement()
            if (!networkInterface.isUp || networkInterface.isLoopback) {
                continue
            }
            val interfaceAddresses = networkInterface.inetAddresses
            while (interfaceAddresses.hasMoreElements()) {
                val address = interfaceAddresses.nextElement()
                if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isMulticastAddress) {
                    continue
                }
                address.hostAddress?.substringBefore('%')?.let(addresses::add)
            }
        }
        return addresses.toList()
    }

    interface Listener {
        fun onConnected(deviceId: String)
        fun onPeerP2pVersion(deviceId: String, version: String)
        fun onPeerBusinessVersion(deviceId: String, version: String)
        fun onMessage(
            fromDeviceId: String,
            envelopeId: String,
            correlationId: String?,
            message: BusinessEnvelope,
        )
        fun onDisconnected(deviceId: String)
        fun onKeyChanged(deviceId: String, name: String)
        fun onTransferConnected(sessionId: String)
        fun onTransferFrame(sessionId: String, frame: FileDataFrame)
        fun onTransferClosed(sessionId: String)
        fun onCameraConnected(sessionId: String)
        fun onCameraFrame(sessionId: String, frame: CameraDataFrame)
        fun onCameraClosed(sessionId: String)
        fun onSwimMessage(message: SwimEnvelope, sourceIp: String?)
        fun currentSwimGossip(localDeviceId: String): List<SwimGossip>
        fun currentSwimIncarnation(localDeviceId: String): Long
    }
}

private data class TemporaryTlsCertificate(
    val sslContext: SslContext,
    val fingerprint: String,
)

private data class FileV3Transfer(
    val token: String,
    val localUri: String,
    val fileSize: Long,
    private val onProgress: (Long) -> Unit,
    val active: AtomicBoolean = AtomicBoolean(false),
    val started: AtomicBoolean = AtomicBoolean(false),
    private val lastProgressAt: AtomicLong = AtomicLong(0),
    private val lastReportedBytes: AtomicLong = AtomicLong(0),
) {
    fun reportProgress(transferredBytes: Long) {
        while (true) {
            val previous = lastReportedBytes.get()
            if (transferredBytes <= previous) {
                return
            }
            val now = System.currentTimeMillis()
            if (
                transferredBytes < fileSize &&
                    now - lastProgressAt.get() < FILE_V3_PROGRESS_INTERVAL_MILLIS
            ) {
                return
            }
            if (lastReportedBytes.compareAndSet(previous, transferredBytes)) {
                lastProgressAt.set(now)
                onProgress(transferredBytes)
                return
            }
        }
    }
}

private class TlsOrPlaintextHandler(
    private val sslContext: SslContext,
) : ByteToMessageDecoder() {
    override fun decode(ctx: ChannelHandlerContext, input: ByteBuf, out: MutableList<Any>) {
        if (!input.isReadable) {
            return
        }
        when (input.getUnsignedByte(input.readerIndex()).toInt()) {
            TLS_HANDSHAKE_FIRST_BYTE -> {
                val handler = sslContext.newHandler(ctx.alloc()).apply {
                    handshakeTimeoutMillis = HANDSHAKE_TIMEOUT_MILLIS
                }
                ctx.pipeline().replace(this, "ssl", handler)
            }

            in PLAINTEXT_HTTP_FIRST_BYTES -> ctx.pipeline().remove(this)
            else -> ctx.close()
        }
    }
}

private const val TLS_HANDSHAKE_FIRST_BYTE = 0x16
private val PLAINTEXT_HTTP_FIRST_BYTES = setOf(
    'G'.code,
    'P'.code,
    'H'.code,
    'D'.code,
    'O'.code,
    'C'.code,
    'T'.code,
)

private class ServerPeerState(
    val identity: DeviceIdentity,
    val expectedDeviceId: String?,
    val allowPairing: Boolean,
    val initiator: Boolean,
    val sequence: LanSequence = LanSequence(),
) {
    var helloReceived = false
        private set
    var helloAckSent = false
        private set
    var helloAckReceived = false
        private set
    var protocolRejected = false
        private set
    var peerId: String? = expectedDeviceId
        private set
    var peerProtocolVersion: String? = null
        private set
    var peerName: String? = null
        private set
    var peerPublicKey: String? = null
        private set
    var localNonce: String? = null
        private set
    var peerNonce: String? = null
        private set
    var sentAuthResponse = false
        private set
    var localVerified = false
        private set
    var peerVerified = false
        private set
    var sentBusinessNegotiate = false
        private set
    var sentBusinessVersion = false
        private set
    var peerBusinessVersion: String? = null
        private set
    var peerBusinessVersionReceived = false
        private set
    var businessVersionAckReceived = false
        private set
    var businessRejected = false
        private set
    var sentKeyExchange = false
        private set
    var sentKeyExchangeNonce = false
        private set
    var localKeyExchangeNonce: String? = null
        private set
    var peerKeyExchangeNonce: String? = null
        private set
    var peerEphemeralPublicKey: String? = null
        private set
    var keyExchangeRejected = false
        private set
    var localEphemeralKeyPair: com.colink.android.crypto.LanEphemeralKeyPair? = null
        private set
    var authAborted = false
        private set
    var pairingRequestId: String? = null
        private set
    var pairStringToken: String? = null
        private set
    var pairingComplete = false
        private set

    fun receiveHello(deviceId: String, protocolVersion: String) {
        peerId = deviceId
        peerProtocolVersion = protocolVersion
        helloReceived = true
    }
    fun markHelloAckSent() { helloAckSent = true }
    fun markHelloAckReceived() { helloAckReceived = true }
    fun rejectProtocol() { protocolRejected = true }
    fun prepareAuthentication(publicKey: String, name: String) {
        peerPublicKey = publicKey
        peerName = name
    }
    fun ensureLocalNonce(create: () -> String): String = localNonce ?: create().also { localNonce = it }
    fun markAuthResponseSent() { sentAuthResponse = true }
    fun markLocalVerified() { localVerified = true }
    fun markPeerVerified() { peerVerified = true }
    fun abortAuthentication() { authAborted = true }
    fun receivePairingPeer(
        publicKey: String,
        name: String,
        peerNonce: String,
        localNonce: String,
    ) {
        peerPublicKey = publicKey
        peerName = name
        this.peerNonce = peerNonce
        this.localNonce = localNonce
    }
    fun setPairingRequest(requestId: String?) { pairingRequestId = requestId }
    fun setPairStringToken(token: String?) { pairStringToken = token }
    fun completePairing() {
        pairingRequestId = null
        pairingComplete = true
    }
    fun markBusinessNegotiateSent() { sentBusinessNegotiate = true }
    fun setLocalEphemeralKeyPair(value: com.colink.android.crypto.LanEphemeralKeyPair) { localEphemeralKeyPair = value }
    fun ensureLocalKeyExchangeNonce(): String = localKeyExchangeNonce ?: randomKeyExchangeNonce().also { localKeyExchangeNonce = it }
    fun markKeyExchangeNonceSent() { sentKeyExchangeNonce = true }
    fun receivePeerKeyExchangeNonce(value: String) { peerKeyExchangeNonce = value }
    fun markKeyExchangeSent() { sentKeyExchange = true }
    fun receiveBusinessVersion(version: String?) {
        peerBusinessVersion = version
        peerBusinessVersionReceived = true
    }
    fun acknowledgeBusinessVersion() { businessVersionAckReceived = true }
    fun rejectBusinessVersion() { businessRejected = true }
    fun receivePeerEphemeralKey(value: String) { peerEphemeralPublicKey = value }
    fun rejectKeyExchange() { keyExchangeRejected = true }
    fun markBusinessVersionSent() { sentBusinessVersion = true }
    val businessVersionReady: Boolean
        get() = peerBusinessVersionReceived && businessVersionAckReceived && !businessRejected

    val requiresKeyExchange: Boolean
        get() = peerProtocolVersion?.let(::supportsLanKeyExchange) == true

    val requiresKeyExchangeNonce: Boolean
        get() = peerProtocolVersion?.let(::supportsLanKeyExchangeNonce) == true

    fun supportsPairString(version: PairStringVersion): Boolean = when (version) {
        PairStringVersion.V1 -> peerProtocolVersion?.let(::supportsLanPairString) == true
        PairStringVersion.V2 -> peerProtocolVersion?.let(::supportsLanPairStringV2) == true
    }

    val keyExchangeNonceReady: Boolean
        get() = !requiresKeyExchangeNonce || (sentKeyExchangeNonce && peerKeyExchangeNonce != null)

    val negotiatedProtocolVersion: String
        get() = negotiatedLanProtocolVersion(peerProtocolVersion ?: LAN_PROTOCOL_VERSION)

    val negotiationReady: Boolean
        get() = businessVersionReady && (!requiresKeyExchange || (keyExchangeNonceReady && sentKeyExchange && peerEphemeralPublicKey != null && !keyExchangeRejected))

    fun isSecurityReady(): Boolean =
        pairingComplete || (localVerified && peerVerified && sentAuthResponse)
}

private fun randomKeyExchangeNonce(): String {
    val bytes = ByteArray(32)
    SecureRandom().nextBytes(bytes)
    return Base64.getEncoder().encodeToString(bytes)
}

private data class ReadyPeer(
    val peerId: String,
    val crypto: LanSessionCrypto,
    val businessVersion: String?,
)

private data class ServerPeerConnection(
    val session: DefaultWebSocketServerSession,
    val crypto: LanSessionCrypto,
    val identity: DeviceIdentity,
    val businessVersion: String? = null,
    val sequence: LanSequence = LanSequence(),
) {
    @Volatile
    var lastApplicationActivityMillis: Long = System.currentTimeMillis()
        private set

    private val pendingHeartbeats = ConcurrentHashMap.newKeySet<String>()

    fun touchApplicationActivity() {
        lastApplicationActivityMillis = System.currentTimeMillis()
    }

    fun rememberHeartbeat(id: String) {
        pendingHeartbeats.add(id)
    }

    fun consumeHeartbeat(correlationId: String?): Boolean =
        correlationId != null && pendingHeartbeats.remove(correlationId)
}

private fun SwimEnvelope.isTargetAck(target: String): Boolean =
    type == "swim.ack" && payload.from == target

private fun Throwable.isExpectedSwimProbeFailure(): Boolean =
    this is InterruptedIOException || cause?.isExpectedSwimProbeFailure() == true

private fun Throwable.isLanPortInUse(): Boolean =
    this is BindException || cause?.isLanPortInUse() == true

internal fun lanPortCandidates(
    preferredPort: Int = LAN_PORT,
    random: kotlin.random.Random = kotlin.random.Random.Default,
): Sequence<Int> = sequence {
    require(preferredPort in MIN_LAN_PORT..MAX_LAN_PORT)
    yield(preferredPort)
    val fallbackPorts = (RANDOM_LAN_PORT_MIN..MAX_LAN_PORT)
        .filter { it != preferredPort }
        .shuffled(random)
    yieldAll(fallbackPorts)
}

private fun elapsedSince(startedAt: Long): Long =
    System.currentTimeMillis() - startedAt
