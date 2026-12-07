package com.colink.android.network.tunnel

import com.colink.android.network.tls.TlsServerIdentity
import com.colink.android.network.tls.createEphemeralTlsServerIdentity
import com.colink.android.network.tls.createServerKeyStore
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.application.serverConfig
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.applicationEnvironment
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationCall
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.request.receiveStream
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondOutputStream
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelFutureListener
import io.netty.handler.codec.http.DefaultHttpResponse
import io.netty.handler.codec.http.DefaultLastHttpContent
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpVersion
import java.io.IOException
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val TEST_PAYLOAD_BYTES = 4 * 1024 * 1024
private const val TEST_SESSION_SECRET = "session-secret"

class TunnelHttpTest {
    private lateinit var node: PairedFakeNode
    private lateinit var httpsServer: LocalHttpsTestServer
    private lateinit var connector: TunnelNodeConnector

    @Before
    fun setUp() {
        node = PairedFakeNode()
        httpsServer = LocalHttpsTestServer()
        connector = TunnelNodeConnector(OkHttpClient())
    }

    @After
    fun tearDown() {
        httpsServer.close()
        node.close()
    }

    @Test
    fun pinnedTlsReusesOneTunnelForLargeSequentialAndRangeRequests() = runBlocking {
        val session = openSession(httpsServer.identity.fingerprintSha256)
        val requestBytes = ByteArray(TEST_PAYLOAD_BYTES) { (it % 251).toByte() }
        val expectedResponse = ByteArray(TEST_PAYLOAD_BYTES) { (it % 241).toByte() }
        val requestDigest = MessageDigest.getInstance("SHA-256").digest(requestBytes).toHex()

        val largeRequest = Request.Builder()
            .url("$TUNNEL_HTTP_ORIGIN/interop")
            .header(HttpHeaders.Authorization, "Bearer $TEST_SESSION_SECRET")
            .post(requestBytes.toRequestBody("application/octet-stream".toMediaType()))
            .build()
        session.client.newCall(largeRequest).execute().use { response ->
            assertEquals(200, response.code)
            assertEquals(requestDigest, response.header("X-Received-Sha256"))
            assertArrayEquals(expectedResponse, checkNotNull(response.body).bytes())
        }

        repeat(3) { index ->
            val request = Request.Builder()
                .url("$TUNNEL_HTTP_ORIGIN/sequence/$index")
                .build()
            session.client.newCall(request).execute().use { response ->
                assertEquals(200, response.code)
                assertEquals("sequence-$index", checkNotNull(response.body).string())
            }
        }

        val rangeRequest = Request.Builder()
            .url("$TUNNEL_HTTP_ORIGIN/range")
            .header(HttpHeaders.Range, "bytes=100-")
            .build()
        session.client.newCall(rangeRequest).execute().use { response ->
            assertEquals(206, response.code)
            assertEquals("bytes 100-1023/1024", response.header(HttpHeaders.ContentRange))
            assertArrayEquals(httpsServer.rangeBytes.copyOfRange(100, 1024), checkNotNull(response.body).bytes())
        }

        assertEquals(2, node.openedConnections.get())
        assertEquals(5, httpsServer.requestCount.get())
        session.closeNormally()
    }

    @Test
    fun wrongFingerprintFailsBeforeAnyHttpRequest() = runBlocking {
        val correct = httpsServer.identity.fingerprintSha256
        val wrong = correct.replaceRange(0, 1, if (correct[0] == '0') "1" else "0")
        val session = openSession(wrong)
        val request = Request.Builder().url("$TUNNEL_HTTP_ORIGIN/must-not-arrive").build()

        val error = runCatching {
            session.client.newCall(request).execute().use { }
        }.exceptionOrNull()

        assertTrue(error is TunnelCertificatePinException)
        assertEquals(0, httpsServer.requestCount.get())
        session.closeNormally()
    }

    @Test
    fun missingAndWrongBearerReturn401() = runBlocking {
        val session = openSession(httpsServer.identity.fingerprintSha256)
        for (authorization in listOf(null, "Bearer wrong")) {
            val request = Request.Builder()
                .url("$TUNNEL_HTTP_ORIGIN/interop")
                .apply { authorization?.let { header(HttpHeaders.Authorization, it) } }
                .post(ByteArray(0).toRequestBody("application/octet-stream".toMediaType()))
                .build()
            session.client.newCall(request).execute().use { response ->
                assertEquals(401, response.code)
                assertEquals(0, checkNotNull(response.body).bytes().size)
            }
        }
        assertEquals(2, httpsServer.requestCount.get())
        session.closeNormally()
    }

    @Test
    fun truncatedKtorResponseSurfacesAsReadError() = runBlocking {
        val session = openSession(httpsServer.identity.fingerprintSha256)
        val request = Request.Builder().url("$TUNNEL_HTTP_ORIGIN/truncated").build()

        val error = runCatching {
            session.client.newCall(request).execute().use { response ->
                checkNotNull(response.body).bytes()
            }
        }.exceptionOrNull()

        assertTrue(error is IOException)
        session.closeAfterDisconnect()
    }

    private suspend fun openSession(fingerprint: String): TunnelTestSession {
        val clientSocket = kotlinx.coroutines.coroutineScope {
            val client = async(Dispatchers.IO) {
                connector.connect(node.clientUrl, "client-ticket", allowPlainWs = true)
            }
            val server = async(Dispatchers.IO) {
                connector.connect(node.serverUrl, "server-ticket", allowPlainWs = true)
            }
            client.await() to server.await()
        }
        val forwarder = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).async {
            TunnelHttpsForwarder().forward(clientSocket.second, httpsServer.port)
        }
        return TunnelTestSession(
            client = createTunnelHttpClient(clientSocket.first, fingerprint),
            clientSocket = clientSocket.first,
            serverSocket = clientSocket.second,
            forwarder = forwarder,
        )
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}

private class TunnelTestSession(
    val client: OkHttpClient,
    private val clientSocket: TunnelSocket,
    private val serverSocket: TunnelSocket,
    private val forwarder: kotlinx.coroutines.Deferred<TunnelNodeTermination>,
) {
    suspend fun closeAfterDisconnect() {
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
        assertEnded(withTimeout(5_000) { clientSocket.awaitTermination() })
        assertEnded(withTimeout(5_000) { forwarder.await() })
        assertEnded(withTimeout(5_000) { serverSocket.awaitTermination() })
    }

    private fun assertEnded(termination: TunnelNodeTermination) {
        assertTrue(termination == TunnelNodeTermination.Normal || termination is TunnelNodeTermination.Disconnected)
    }

    suspend fun closeNormally() {
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
        assertEquals(TunnelNodeTermination.Normal, withTimeout(5_000) { clientSocket.awaitTermination() })
        assertEquals(TunnelNodeTermination.Normal, withTimeout(5_000) { forwarder.await() })
        assertEquals(TunnelNodeTermination.Normal, withTimeout(5_000) { serverSocket.awaitTermination() })
    }
}

private class LocalHttpsTestServer : AutoCloseable {
    val identity: TlsServerIdentity = createEphemeralTlsServerIdentity(
        commonName = "CoLink tunnel test",
        subjectAlternativeIpAddresses = listOf("127.0.0.1"),
    )
    val requestCount = AtomicInteger()
    val rangeBytes = ByteArray(1024) { (it % 251).toByte() }
    private val password = "test-password".toCharArray()
    private val server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>
    val port: Int

    init {
        val keyStore = createServerKeyStore(identity, password)
        val rootConfig = serverConfig(applicationEnvironment()) {
            watchPaths = emptyList()
            module {
                routing {
                    post("/interop") {
                        requestCount.incrementAndGet()
                        if (call.request.headers[HttpHeaders.Authorization] != "Bearer $TEST_SESSION_SECRET") {
                            call.respond(HttpStatusCode.Unauthorized)
                            return@post
                        }
                        val digest = MessageDigest.getInstance("SHA-256")
                        var received = 0
                        call.receiveStream().use { input ->
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                for (index in 0 until read) {
                                    check(buffer[index] == ((received + index) % 251).toByte())
                                }
                                digest.update(buffer, 0, read)
                                received += read
                            }
                        }
                        check(received == TEST_PAYLOAD_BYTES)
                        call.response.headers.append("X-Received-Sha256", digest.digest().toHex())
                        call.respondOutputStream(
                            contentType = ContentType.Application.OctetStream,
                            status = HttpStatusCode.OK,
                            contentLength = TEST_PAYLOAD_BYTES.toLong(),
                        ) {
                            writePattern(this, TEST_PAYLOAD_BYTES, 241)
                        }
                    }
                    get("/sequence/{id}") {
                        requestCount.incrementAndGet()
                        call.respondBytes(
                            "sequence-${call.parameters["id"]}".encodeToByteArray(),
                            ContentType.Text.Plain,
                            HttpStatusCode.OK,
                        )
                    }
                    get("/range") {
                        requestCount.incrementAndGet()
                        val start = call.request.headers[HttpHeaders.Range]
                            ?.removePrefix("bytes=")
                            ?.removeSuffix("-")
                            ?.toIntOrNull()
                            ?: 0
                        call.response.headers.append(
                            HttpHeaders.ContentRange,
                            "bytes $start-${rangeBytes.lastIndex}/${rangeBytes.size}",
                        )
                        call.respondBytes(
                            rangeBytes.copyOfRange(start, rangeBytes.size),
                            ContentType.Application.OctetStream,
                            HttpStatusCode.PartialContent,
                        )
                    }
                    get("/truncated") {
                        requestCount.incrementAndGet()
                        val engineCall = (call as? RoutingCall)?.pipelineCall?.engineCall ?: call
                        val nettyContext = checkNotNull((engineCall as? NettyApplicationCall)?.context)
                        val response = DefaultHttpResponse(
                            HttpVersion.HTTP_1_1,
                            HttpResponseStatus.OK,
                        )
                        response.headers()
                            .set(HttpHeaderNames.CONTENT_TYPE, ContentType.Application.OctetStream.toString())
                            .set(HttpHeaderNames.CONTENT_LENGTH, 10)
                            .set(HttpHeaderNames.CONNECTION, "close")
                        nettyContext.write(response)
                        nettyContext.writeAndFlush(
                            DefaultLastHttpContent(Unpooled.wrappedBuffer("short".encodeToByteArray())),
                        ).addListener(ChannelFutureListener.CLOSE)
                    }
                }
            }
        }
        server = embeddedServer(
            factory = Netty,
            rootConfig = rootConfig,
            configure = {
                sslConnector(
                    keyStore = keyStore,
                    keyAlias = "server",
                    keyStorePassword = { password.copyOf() },
                    privateKeyPassword = { password.copyOf() },
                ) {
                    host = "127.0.0.1"
                    port = 0
                    enabledProtocols = listOf("TLSv1.3")
                }
            },
        ).start(wait = false)
        port = runBlocking { server.engine.resolvedConnectors().single().port }
    }

    override fun close() {
        server.stop(0, 1_000)
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun writePattern(output: java.io.OutputStream, length: Int, modulus: Int) {
        val buffer = ByteArray(32 * 1024)
        var offset = 0
        while (offset < length) {
            val count = minOf(buffer.size, length - offset)
            for (index in 0 until count) buffer[index] = ((offset + index) % modulus).toByte()
            output.write(buffer, 0, count)
            offset += count
        }
    }
}

private class PairedFakeNode : AutoCloseable {
    private val server = MockWebServer()
    private val lock = Any()
    private val waiting = mutableListOf<WebSocket>()
    private val peers = mutableMapOf<WebSocket, WebSocket>()
    val openedConnections = AtomicInteger()

    init {
        repeat(8) {
            server.enqueue(
                MockResponse().withWebSocketUpgrade(
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            openedConnections.incrementAndGet()
                            synchronized(lock) {
                                waiting += webSocket
                                if (waiting.size == 2) {
                                    val first = waiting.removeAt(0)
                                    val second = waiting.removeAt(0)
                                    peers[first] = second
                                    peers[second] = first
                                    first.send("{\"type\":\"paired\"}")
                                    second.send("{\"type\":\"paired\"}")
                                }
                            }
                        }

                        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                            synchronized(lock) { peers[webSocket] }?.send(bytes)
                        }

                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            val peer = synchronized(lock) { peers.remove(webSocket)?.also(peers::remove) }
                            peer?.close(code, "")
                            webSocket.close(code, "")
                        }
                    },
                ),
            )
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    val clientUrl: String get() = url("client")
    val serverUrl: String get() = url("server")

    private fun url(role: String): String = server.url("/tunnel/v1/$role")
        .newBuilder()
        .host("127.0.0.1")
        .build()
        .toString()
        .replaceFirst("http://", "ws://")

    override fun close() {
        server.shutdown()
    }
}
