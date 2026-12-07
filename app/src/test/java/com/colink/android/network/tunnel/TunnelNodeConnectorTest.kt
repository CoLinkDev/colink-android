package com.colink.android.network.tunnel

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TunnelNodeConnectorTest {
    private lateinit var server: MockWebServer
    private lateinit var connector: TunnelNodeConnector

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        connector = TunnelNodeConnector(OkHttpClient())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun sendsTicketOnlyInAuthorizationAndWaitsForPaired() = runBlocking {
        val opened = CountDownLatch(1)
        val sendPaired = CountDownLatch(1)
        server.enqueue(
            websocketResponse(
                object : ClosingListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        opened.countDown()
                        assertTrue(sendPaired.await(5, TimeUnit.SECONDS))
                        webSocket.send("{\"type\":\"paired\"}")
                    }
                },
            ),
        )

        val connecting = async(kotlinx.coroutines.Dispatchers.IO) { connector.connect(nodeUrl(), TICKET, allowPlainWs = true) }
        assertTrue(opened.await(5, TimeUnit.SECONDS))
        assertFalse(connecting.isCompleted)
        sendPaired.countDown()
        val socket = withTimeout(5_000) { connecting.await() }

        val request = server.takeRequest()
        assertEquals("Bearer $TICKET", request.getHeader("Authorization"))
        assertNull(URI(request.requestUrl.toString()).query)
        socket.abort()
    }

    @Test
    fun treatsWebSocketMessagesAsOneByteStreamInBothDirections() = runBlocking {
        val serverReceived = ByteArrayOutputStream()
        val receivedLatch = CountDownLatch(3)
        server.enqueue(
            websocketResponse(
                object : ClosingListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send("{\"type\":\"paired\"}")
                        webSocket.send(byteArrayOf(1, 2).toByteString())
                        webSocket.send(byteArrayOf(3).toByteString())
                        webSocket.send(byteArrayOf(4, 5, 6).toByteString())
                    }

                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        serverReceived.write(bytes.toByteArray())
                        receivedLatch.countDown()
                    }
                },
            ),
        )
        val socket = connector.connect(nodeUrl(), TICKET, allowPlainWs = true)

        val inbound = socket.getInputStream().readExactly(6)
        val outbound = ByteArray(TUNNEL_WRITE_MESSAGE_BYTES * 2 + 7) { (it % 251).toByte() }
        socket.getOutputStream().write(outbound)

        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), inbound)
        assertTrue(receivedLatch.await(5, TimeUnit.SECONDS))
        assertArrayEquals(outbound, serverReceived.toByteArray())
        socket.abort()
    }

    @Test
    fun mapsEveryCloseCodeAndUnknownPrivateCode() = runBlocking {
        val cases = listOf(
            1003 to TunnelNodeCloseKind.UNSUPPORTED_DATA,
            1008 to TunnelNodeCloseKind.POLICY_VIOLATION,
            1009 to TunnelNodeCloseKind.MESSAGE_TOO_BIG,
            4001 to TunnelNodeCloseKind.PAIRING_TIMEOUT,
            4002 to TunnelNodeCloseKind.PEER_CLOSED,
            4003 to TunnelNodeCloseKind.IDLE_TIMEOUT,
            4004 to TunnelNodeCloseKind.MAX_DURATION,
            4005 to TunnelNodeCloseKind.BYTE_LIMIT,
            4006 to TunnelNodeCloseKind.NODE_DRAINING,
            4007 to TunnelNodeCloseKind.STALLED,
            4008 to TunnelNodeCloseKind.REPLACED,
            4009 to TunnelNodeCloseKind.CANCELLED,
            4999 to TunnelNodeCloseKind.UNKNOWN_PRIVATE,
            3000 to TunnelNodeCloseKind.UNEXPECTED,
        )
        for ((code, expected) in cases) {
            server.enqueue(
                websocketResponse(
                    object : ClosingListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            webSocket.send("{\"type\":\"paired\"}")
                            webSocket.close(code, "not exposed")
                        }
                    },
                ),
            )
            val socket = connector.connect(nodeUrl(), TICKET, allowPlainWs = true)
            val terminal = withTimeout(5_000) { socket.awaitTermination() }
                as TunnelNodeTermination.Abnormal
            assertEquals(code, terminal.code)
            assertEquals(expected, terminal.kind)
            val readError = runCatching { socket.getInputStream().read() }.exceptionOrNull()
            assertTrue(readError is TunnelException.NodeClosed)
            assertEquals(expected, (readError as TunnelException.NodeClosed).kind)
            assertTrue(readError.isRetryable)
        }
    }

    @Test
    fun mapsNormalCloseAndReturnsEndOfStream() = runBlocking {
        server.enqueue(
            websocketResponse(
                object : ClosingListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send("{\"type\":\"paired\"}")
                        webSocket.close(1000, "")
                    }
                },
            ),
        )

        val socket = connector.connect(nodeUrl(), TICKET, allowPlainWs = true)

        assertEquals(TunnelNodeTermination.Normal, withTimeout(5_000) { socket.awaitTermination() })
        assertEquals(-1, socket.getInputStream().read())
    }

    @Test
    fun localCloseUses1000AndCompletesNormally() = runBlocking {
        val peerClose = java.util.concurrent.atomic.AtomicInteger()
        val closed = CountDownLatch(1)
        server.enqueue(
            websocketResponse(
                object : ClosingListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send("{\"type\":\"paired\"}")
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        peerClose.set(code)
                        super.onClosing(webSocket, code, reason)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        closed.countDown()
                    }
                },
            ),
        )
        val socket = connector.connect(nodeUrl(), TICKET, allowPlainWs = true)

        socket.close()

        assertTrue(closed.await(5, TimeUnit.SECONDS))
        assertEquals(1000, peerClose.get())
        assertEquals(TunnelNodeTermination.Normal, withTimeout(5_000) { socket.awaitTermination() })
    }

    @Test
    fun mapsEveryHttpUpgradeRejection() = runBlocking {
        val cases = listOf(
            401 to TunnelNodeRejection.INVALID_TICKET,
            409 to TunnelNodeRejection.ALREADY_PAIRED_OR_ENDED,
            503 to TunnelNodeRejection.NODE_UNAVAILABLE,
            418 to TunnelNodeRejection.UNEXPECTED,
        )
        for ((status, expected) in cases) {
            server.enqueue(MockResponse().setResponseCode(status))
            val error = runCatching { connector.connect(nodeUrl(), TICKET, allowPlainWs = true) }.exceptionOrNull()
                as TunnelException.NodeRejected
            assertEquals(status, error.status)
            assertEquals(expected, error.kind)
            assertTrue(error.isRetryable)
        }
    }

    @Test
    fun closeBeforePairingIsRetryable() = runBlocking {
        server.enqueue(
            websocketResponse(
                object : ClosingListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.close(1000, "")
                    }
                },
            ),
        )

        val error = runCatching {
            connector.connect(nodeUrl(), TICKET, allowPlainWs = true)
        }.exceptionOrNull()

        assertTrue(error is TunnelException.NodeClosed)
        assertTrue(requireNotNull(error as TunnelException).isRetryable)
    }

    @Test
    fun rejectsDataBeforePairedAndTextAfterPaired() = runBlocking {
        server.enqueue(
            websocketResponse(
                object : ClosingListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(byteArrayOf(1).toByteString())
                    }
                },
            ),
        )
        val beforeError = runCatching { connector.connect(nodeUrl(), TICKET, allowPlainWs = true) }.exceptionOrNull()
        assertTrue(beforeError is TunnelException.Protocol)
        assertTrue(requireNotNull(beforeError as TunnelException).isRetryable)

        server.enqueue(
            websocketResponse(
                object : ClosingListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send("{\"type\":\"paired\"}")
                        webSocket.send("unexpected")
                    }
                },
            ),
        )
        val socket = connector.connect(nodeUrl(), TICKET, allowPlainWs = true)
        val terminal = withTimeout(5_000) { socket.awaitTermination() }
        assertTrue(terminal is TunnelNodeTermination.Disconnected)
        val afterError = runCatching { socket.getInputStream().read() }.exceptionOrNull()
        assertTrue(afterError is TunnelException.Protocol)
        assertTrue(requireNotNull(afterError as TunnelException).isRetryable)
    }

    @Test
    fun transfersMultipleMiBWithBoundedBackpressure() = runBlocking {
        val payloadSize = 4 * 1024 * 1024
        val serverReceived = ByteArrayOutputStream(payloadSize)
        val complete = CountDownLatch(1)
        server.enqueue(
            websocketResponse(
                object : ClosingListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send("{\"type\":\"paired\"}")
                        repeat(payloadSize / TUNNEL_WRITE_MESSAGE_BYTES) { message ->
                            webSocket.send(
                                ByteArray(TUNNEL_WRITE_MESSAGE_BYTES) { index ->
                                    ((message * TUNNEL_WRITE_MESSAGE_BYTES + index) % 251).toByte()
                                }.toByteString(),
                            )
                        }
                    }

                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        serverReceived.write(bytes.toByteArray())
                        if (serverReceived.size() == payloadSize) complete.countDown()
                    }
                },
            ),
        )
        val socket = connector.connect(nodeUrl(), TICKET, allowPlainWs = true)
        val expected = ByteArray(payloadSize) { (it % 251).toByte() }

        val writer = async { socket.getOutputStream().write(expected) }
        val actual = socket.getInputStream().readExactly(payloadSize)
        writer.await()

        assertArrayEquals(expected, actual)
        assertTrue(complete.await(10, TimeUnit.SECONDS))
        assertArrayEquals(expected, serverReceived.toByteArray())
        socket.abort()
    }

    @Test
    fun abnormalDisconnectIsTyped() = runBlocking {
        server.enqueue(
            websocketResponse(
                object : ClosingListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send("{\"type\":\"paired\"}")
                        Thread {
                            Thread.sleep(50)
                            server.close()
                        }.start()
                    }
                },
            ).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
        )
        val socket = connector.connect(nodeUrl(), TICKET, allowPlainWs = true)

        val terminal = withTimeout(5_000) { socket.awaitTermination() }

        assertTrue(terminal is TunnelNodeTermination.Disconnected)
        assertTrue(runCatching { socket.getInputStream().read() }.exceptionOrNull() is IOException)
    }

    private fun websocketResponse(listener: WebSocketListener): MockResponse =
        MockResponse().withWebSocketUpgrade(listener)

    private fun nodeUrl(): String = server.url("/tunnel/v1")
        .newBuilder()
        .host("127.0.0.1")
        .build()
        .toString()
        .replaceFirst("http://", "ws://")

    private fun java.io.InputStream.readExactly(size: Int): ByteArray {
        val output = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val read = read(output, offset, size - offset)
            if (read < 0) throw IOException("stream ended early")
            offset += read
        }
        return output
    }

    private companion object {
        const val TICKET = "opaque-ticket"
    }
}

private open class ClosingListener : WebSocketListener() {
    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(code, "")
    }
}
