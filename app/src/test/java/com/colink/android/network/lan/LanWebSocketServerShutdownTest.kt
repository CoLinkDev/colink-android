package com.colink.android.network.lan

import android.content.Context
import com.colink.android.crypto.Handshake
import com.colink.android.data.local.datastore.SettingsDataStore
import com.colink.android.domain.model.DeviceIdentity
import com.colink.android.network.camera.CameraDataFrame
import com.colink.android.network.filev4.BuiltFileV4Source
import com.colink.android.network.filev4.FileV4DataRegistry
import com.colink.android.network.filev4.FileV4Manifest
import com.colink.android.network.filev4.FileV4ManifestEntry
import com.colink.android.network.filev4.FileV4SourceEntry
import com.colink.android.network.message.BusinessEnvelope
import com.colink.android.network.message.SwimEnvelope
import com.colink.android.network.message.SwimGossip
import com.colink.android.network.transfer.FileDataFrame
import com.colink.android.util.CoLinkLog
import io.ktor.http.HttpStatusCode
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.io.DataInputStream
import java.io.InputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.security.cert.X509Certificate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class LanWebSocketServerShutdownTest {
    @Test
    fun `file v4 loopback survives LAN stop and certificate survives restart`() {
        mockkObject(CoLinkLog)
        every { CoLinkLog.i(any(), any()) } returns Unit
        every { CoLinkLog.w(any(), any(), any()) } returns Unit
        val server = createServer()
        try {
            val loopbackPort = checkNotNull(server.startFileV4Endpoint())
            val fingerprint = checkNotNull(server.currentTlsFingerprint())
            assertNull(server.currentPort())
            checkNotNull(server.start(NoOpLanListener))
            assertEquals(fingerprint, server.currentTlsFingerprint())
            server.stop()
            assertNull(server.currentPort())
            assertEquals(loopbackPort, server.startFileV4Endpoint())
            assertEquals(fingerprint, server.currentTlsFingerprint())
            val connection = URL("https://127.0.0.1:$loopbackPort/transfer/v4/missing/manifest")
                .openConnection() as HttpsURLConnection
            try {
                connection.sslSocketFactory = trustAllSslContext().socketFactory
                connection.hostnameVerifier = HostnameVerifier { _, _ -> true }
                connection.connectTimeout = 3_000
                connection.readTimeout = 3_000
                assertEquals(404, connection.responseCode)
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(connection.serverCertificates.first().encoded)
                    .joinToString("") { "%02x".format(it) }
                assertEquals(fingerprint, "sha256:$digest")
            } finally {
                connection.disconnect()
            }
            checkNotNull(server.start(NoOpLanListener))
            assertEquals(fingerprint, server.currentTlsFingerprint())
        } finally {
            server.stopFileV4Endpoint()
            if (server.isRunning()) server.stop()
            unmockkObject(CoLinkLog)
        }
    }

    @Test
    fun `camera v2 sends headers and survives the request read timeout`() {
        mockkObject(CoLinkLog)
        every { CoLinkLog.i(any(), any()) } returns Unit
        every { CoLinkLog.w(any(), any(), any()) } returns Unit
        val server = createServer().apply { requestReadTimeoutSeconds = 1 }
        val connected = CountDownLatch(1)
        val listener = object : LanWebSocketServer.Listener by NoOpLanListener {
            override fun onCameraConnected(sessionId: String) {
                connected.countDown()
            }
        }
        var connection: HttpsURLConnection? = null

        try {
            val port = checkNotNull(server.start(listener))
            server.registerCameraV2("camera-session", "camera-token")
            val trustManager = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val sslContext = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf(trustManager), null)
            }
            connection = (URL("https://127.0.0.1:$port/camera/v2/camera-session").openConnection()
                as HttpsURLConnection).apply {
                sslSocketFactory = sslContext.socketFactory
                hostnameVerifier = HostnameVerifier { _, _ -> true }
                connectTimeout = 3_000
                readTimeout = 3_000
                setRequestProperty("Authorization", "Bearer camera-token")
            }

            val activeConnection = checkNotNull(connection)
            val responseCode = CompletableFuture.supplyAsync { activeConnection.responseCode }
            assertTrue("server did not attach the camera stream", connected.await(3, TimeUnit.SECONDS))
            assertEquals(HttpStatusCode.OK.value, responseCode.get(3, TimeUnit.SECONDS))
            Thread.sleep(1_500)
            val frame = CameraDataFrame(
                codec = "h264",
                keyframe = true,
                sequence = 7,
                timestampMs = 11,
                payload = byteArrayOf(1, 2, 3, 4),
            )
            assertTrue("camera stream closed at the request read timeout", server.sendCameraFrame("camera-session", frame))
            val received = ByteArray(frame.encode().size)
            DataInputStream(activeConnection.inputStream).readFully(received)
            assertArrayEquals(frame.encode(), received)
        } finally {
            connection?.disconnect()
            if (server.isRunning()) server.stop()
            unmockkObject(CoLinkLog)
        }
    }

    @Test
    fun `file v4 data response survives request and write timeouts`() {
        mockkObject(CoLinkLog)
        every { CoLinkLog.d(any(), any()) } returns Unit
        every { CoLinkLog.i(any(), any()) } returns Unit
        every { CoLinkLog.w(any(), any(), any()) } returns Unit
        val registry = FileV4DataRegistry()
        val server = createServer(registry).apply { requestReadTimeoutSeconds = 1 }
        val bytes = ByteArray(20) { it.toByte() }
        val manifestEntry = FileV4ManifestEntry("slow.bin", "file", bytes.size.toLong(), 1, "none:none")
        val source = BuiltFileV4Source(
            FileV4Manifest(listOf(manifestEntry)),
            listOf(
                object : FileV4SourceEntry {
                    override val manifestEntry: FileV4ManifestEntry = manifestEntry
                    override fun stillMatches(): Boolean = true
                    override fun open(): InputStream = object : InputStream() {
                        private var offset = 0
                        override fun read(): Int = if (offset < bytes.size) bytes[offset++].toInt() and 0xff else -1
                        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                            if (this.offset >= bytes.size) return -1
                            Thread.sleep(150)
                            buffer[offset] = bytes[this.offset++]
                            return 1
                        }
                    }
                },
            ),
            0,
        )
        registry.register("slow-session", "slow-token", source) {}
        var connection: HttpsURLConnection? = null

        try {
            val port = checkNotNull(server.start(NoOpLanListener))
            connection = (URL("https://127.0.0.1:$port/transfer/v4/slow-session/files/0").openConnection()
                as HttpsURLConnection).apply {
                sslSocketFactory = trustAllSslContext().socketFactory
                hostnameVerifier = HostnameVerifier { _, _ -> true }
                connectTimeout = 3_000
                readTimeout = 5_000
                setRequestProperty("Authorization", "Bearer slow-token")
            }
            assertArrayEquals(bytes, checkNotNull(connection).inputStream.readBytes())
        } finally {
            connection?.disconnect()
            if (server.isRunning()) server.stop()
            unmockkObject(CoLinkLog)
        }
    }

    @Test
    fun `ordinary idle keepalive connection still closes at request read timeout`() {
        val server = createServer().apply { requestReadTimeoutSeconds = 1 }
        try {
            val port = checkNotNull(server.start(NoOpLanListener))
            val socket = Socket("127.0.0.1", port)
            socket.soTimeout = 4_000
            socket.getOutputStream().apply {
                write("GET /missing HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: keep-alive\r\n\r\n".encodeToByteArray())
                flush()
            }
            Thread.sleep(1_500)
            val outcome = runCatching {
                val input = socket.getInputStream()
                while (input.read() >= 0) Unit
            }
            socket.close()
            assertTrue(
                "ordinary idle keepalive connection survived the request read timeout: ${outcome.exceptionOrNull()}",
                outcome.isSuccess || outcome.exceptionOrNull() !is SocketTimeoutException,
            )
        } finally {
            if (server.isRunning()) server.stop()
        }
    }

    @Test
    fun `stops and restarts with an active websocket`() {
        mockkObject(CoLinkLog)
        every { CoLinkLog.i(any(), any()) } returns Unit
        every { CoLinkLog.w(any(), any(), any()) } returns Unit
        val server = createServer()
        val client = OkHttpClient()
        val uncaught = AtomicReference<Throwable>()
        val previousUncaughtHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, error -> uncaught.compareAndSet(null, error) }

        try {
            repeat(3) {
                val port = checkNotNull(server.start(NoOpLanListener))
                val helloReceived = CountDownLatch(1)
                val closed = CountDownLatch(1)
                val failure = AtomicReference<Throwable>()
                val webSocket = client.newWebSocket(
                    Request.Builder().url("ws://127.0.0.1:$port/peer").build(),
                    object : WebSocketListener() {
                        override fun onMessage(webSocket: WebSocket, text: String) {
                            helloReceived.countDown()
                        }

                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            webSocket.close(code, reason)
                            closed.countDown()
                        }

                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                            closed.countDown()
                        }

                        override fun onFailure(webSocket: WebSocket, error: Throwable, response: Response?) {
                            failure.set(error)
                            closed.countDown()
                        }
                    },
                )

                assertTrue("server did not establish the websocket", helloReceived.await(5, TimeUnit.SECONDS))
                server.stop()

                assertFalse(server.isRunning())
                assertTrue("client did not observe websocket shutdown", closed.await(5, TimeUnit.SECONDS))
                assertNull(failure.get())
                webSocket.cancel()
            }
            assertNull(uncaught.get())
        } finally {
            if (server.isRunning()) server.stop()
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
            Thread.setDefaultUncaughtExceptionHandler(previousUncaughtHandler)
            unmockkObject(CoLinkLog)
        }
    }

    private fun createServer(
        fileV4DataRegistry: FileV4DataRegistry = FileV4DataRegistry(),
    ): LanWebSocketServer {
        val settingsDataStore = mockk<SettingsDataStore>()
        coEvery { settingsDataStore.currentDeviceIdentity() } returns DeviceIdentity(
            userId = null,
            deviceId = "test-device",
            name = "Test Device",
            type = "android",
            publicKey = "public-key",
            privateKey = "private-key",
        )
        return LanWebSocketServer(
            context = mockk<Context>(relaxed = true),
            settingsDataStore = settingsDataStore,
            lanRuntimeState = mockk(relaxed = true),
            json = Json { ignoreUnknownKeys = true },
            handshake = mockk<Handshake>(relaxed = true),
            lanSwimClient = mockk<LanSwimClient>(relaxed = true),
            lanTrustStore = mockk<LanTrustStore>(relaxed = true),
            pairingCoordinator = mockk<LanPairingCoordinator>(relaxed = true),
            pairStringStore = mockk<PairStringStore>(relaxed = true),
            fileV4DataRegistry = fileV4DataRegistry,
        )
    }

    private fun trustAllSslContext(): SSLContext {
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), null) }
    }

    private object NoOpLanListener : LanWebSocketServer.Listener {
        override fun onConnected(deviceId: String) = Unit
        override fun onPeerP2pVersion(deviceId: String, version: String) = Unit
        override fun onPeerBusinessVersion(deviceId: String, version: String) = Unit
        override fun onMessage(
            fromDeviceId: String,
            envelopeId: String,
            correlationId: String?,
            message: BusinessEnvelope,
        ) = Unit

        override fun onDisconnected(deviceId: String) = Unit
        override fun onKeyChanged(deviceId: String, name: String) = Unit
        override fun onTransferConnected(sessionId: String) = Unit
        override fun onTransferFrame(sessionId: String, frame: FileDataFrame) = Unit
        override fun onTransferClosed(sessionId: String) = Unit
        override fun onCameraConnected(sessionId: String) = Unit
        override fun onCameraFrame(sessionId: String, frame: CameraDataFrame) = Unit
        override fun onCameraClosed(sessionId: String) = Unit
        override fun onSwimMessage(message: SwimEnvelope, sourceIp: String?) = Unit
        override fun currentSwimGossip(localDeviceId: String): List<SwimGossip> = emptyList()
        override fun currentSwimIncarnation(localDeviceId: String): Long = 0L
    }
}
