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
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.request.receiveStream
import io.ktor.server.response.respond
import io.ktor.server.response.respondOutputStream
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

private const val INTEROP_PAYLOAD_BYTES = 4 * 1024 * 1024

/**
 * Opt-in cross-client interoperability contract. See README.md in this directory.
 * The production node connector, tunnel HTTP client and local-HTTPS forwarder are used directly.
 */
class TunnelInteropTest {
    @Test
    fun exchangesHttpOverPinnedTls() {
        val fixturePath = System.getenv("COLINK_TUNNEL_INTEROP_FIXTURE")
        val deviceId = System.getenv("COLINK_TUNNEL_INTEROP_DEVICE")
        assumeTrue(
            "set COLINK_TUNNEL_INTEROP_FIXTURE and COLINK_TUNNEL_INTEROP_DEVICE to run interop",
            !fixturePath.isNullOrBlank() && !deviceId.isNullOrBlank(),
        )
        val fixtureFile = File(requireNotNull(fixturePath))
        val fixture = json.decodeFromString<InteropFixture>(fixtureFile.readText())
        val device = requireNotNull(fixture.devices[requireNotNull(deviceId)]) {
            "selected device is absent from fixture"
        }
        val tlsRole = requireNotNull(InteropTlsRole.fromWire(device.tlsRole)) { "invalid fixture tlsRole" }
        validateFixture(fixture, deviceId, device.side, tlsRole)
        require(device.ticket.isNotBlank()) { "fixture ticket is empty" }
        val expectation = System.getenv("COLINK_TUNNEL_INTEROP_EXPECT").orEmpty()
        var sent = 0
        var received = 0

        try {
            runBlocking {
                withTimeout(120_000L) {
                    when (tlsRole) {
                        InteropTlsRole.SERVER -> {
                            val httpsServer = InteropHttpsServer(fixture.sessionSecret)
                            try {
                                writeFingerprintAtomically(fixtureFile, httpsServer.identity.fingerprintSha256)
                                val socket = TunnelNodeConnector(OkHttpClient()).connect(fixture.nodeUrl, device.ticket)
                                val terminal = TunnelHttpsForwarder().forward(socket, httpsServer.port)
                                assertEquals(TunnelNodeTermination.Normal, terminal)
                                if (expectation == "fingerprint-mismatch") {
                                    assertTrue("HTTP dispatch occurred despite pin mismatch", !httpsServer.completed.get())
                                } else {
                                    assertTrue("interop HTTP request was not completed", httpsServer.completed.get())
                                    sent = INTEROP_PAYLOAD_BYTES
                                    received = INTEROP_PAYLOAD_BYTES
                                }
                            } finally {
                                httpsServer.close()
                            }
                        }

                        InteropTlsRole.CLIENT -> {
                            var fingerprint = waitForFingerprint(fixtureFile)
                            if (expectation == "fingerprint-mismatch") {
                                fingerprint = flipFingerprint(fingerprint)
                            }
                            val socket = TunnelNodeConnector(OkHttpClient()).connect(fixture.nodeUrl, device.ticket)
                            val client = createTunnelHttpClient(socket, fingerprint)
                            try {
                                val requestBody = ByteArray(INTEROP_PAYLOAD_BYTES) { (it % 251).toByte() }
                                val requestDigest = MessageDigest.getInstance("SHA-256").digest(requestBody).toHex()
                                val request = Request.Builder()
                                    .url("$TUNNEL_HTTP_ORIGIN/interop")
                                    .header(HttpHeaders.Authorization, "Bearer ${fixture.sessionSecret}")
                                    .post(requestBody.toRequestBody("application/octet-stream".toMediaType()))
                                    .build()
                                val result = runCatching {
                                    client.newCall(request).execute().use { response ->
                                        assertEquals(200, response.code)
                                        assertEquals(requestDigest, response.header("X-Received-Sha256"))
                                        val responseBody = checkNotNull(response.body).bytes()
                                        assertEquals(INTEROP_PAYLOAD_BYTES, responseBody.size)
                                        assertArrayEquals(ByteArray(INTEROP_PAYLOAD_BYTES) { (it % 241).toByte() }, responseBody)
                                        responseBody.size
                                    }
                                }
                                if (expectation == "fingerprint-mismatch") {
                                    assertTrue(result.exceptionOrNull() is TunnelCertificatePinException)
                                } else {
                                    sent = INTEROP_PAYLOAD_BYTES
                                    received = result.getOrThrow()
                                }
                            } finally {
                                client.connectionPool.evictAll()
                                client.dispatcher.executorService.shutdown()
                            }
                            assertEquals(
                                TunnelNodeTermination.Normal,
                                withTimeout(10_000L) { socket.awaitTermination() },
                            )
                        }
                    }
                }
            }
            println("INTEROP OK side=${device.side} tlsRole=${device.tlsRole} sent=$sent received=$received")
        } catch (error: Throwable) {
            println("INTEROP FAIL side=${device.side} tlsRole=${device.tlsRole} error=${error.javaClass.simpleName}")
            throw error
        }
    }

    private fun validateFixture(
        fixture: InteropFixture,
        deviceId: String,
        side: String,
        tlsRole: InteropTlsRole,
    ) {
        requireCanonicalUuid(fixture.tunnelId, "tunnelId")
        requireCanonicalUuid(fixture.requesterDeviceId, "requesterDeviceId")
        requireCanonicalUuid(fixture.peerDeviceId, "peerDeviceId")
        require(fixture.devices.keys == setOf(fixture.requesterDeviceId, fixture.peerDeviceId))
        require(deviceId in fixture.devices)
        val expectedSide = if (deviceId == fixture.requesterDeviceId) "requester" else "peer"
        require(side == expectedSide) { "fixture device side differs from its tunnel side" }
        require(tlsRole in InteropTlsRole.entries)
        require(Base64.getUrlDecoder().decode(fixture.sessionSecret).size == 32) {
            "sessionSecret must be 32 base64url bytes"
        }
    }

    private fun writeFingerprintAtomically(fixture: File, fingerprint: String) {
        val destination = File(fixture.path + ".fingerprint")
        val temporary = File(destination.path + ".tmp-${System.nanoTime()}")
        temporary.writeText(fingerprint + "\n")
        try {
            Files.move(
                temporary.toPath(),
                destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun waitForFingerprint(fixture: File): String {
        val fingerprintFile = File(fixture.path + ".fingerprint")
        val deadline = System.nanoTime() + 60_000_000_000L
        while (System.nanoTime() < deadline) {
            if (fingerprintFile.isFile) return fingerprintFile.readText().trim()
            Thread.sleep(25)
        }
        throw IOException("interop fingerprint file was not created within 60 seconds")
    }

    private fun flipFingerprint(value: String): String =
        value.replaceRange(0, 1, if (value[0] == '0') "1" else "0")

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}

private class InteropHttpsServer(
    private val sessionSecret: String,
) : AutoCloseable {
    val identity: TlsServerIdentity = createEphemeralTlsServerIdentity(
        commonName = "CoLink tunnel interop",
        subjectAlternativeIpAddresses = listOf("127.0.0.1"),
    )
    val completed = AtomicBoolean(false)
    private val password = "interop-password".toCharArray()
    private val server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>
    val port: Int

    init {
        val keyStore = createServerKeyStore(identity, password)
        val rootConfig = serverConfig(applicationEnvironment()) {
            watchPaths = emptyList()
            module {
                routing {
                    post("/interop") {
                        if (call.request.headers[HttpHeaders.Authorization] != "Bearer $sessionSecret") {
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
                        check(received == INTEROP_PAYLOAD_BYTES)
                        call.response.headers.append("X-Received-Sha256", digest.digest().toHex())
                        call.respondOutputStream(
                            contentType = ContentType.Application.OctetStream,
                            status = HttpStatusCode.OK,
                            contentLength = INTEROP_PAYLOAD_BYTES.toLong(),
                        ) {
                            writePattern(this, INTEROP_PAYLOAD_BYTES, 241)
                            completed.set(true)
                        }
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

private enum class InteropTlsRole(val wireValue: String) {
    CLIENT("client"),
    SERVER("server");

    companion object {
        fun fromWire(value: String): InteropTlsRole? = entries.firstOrNull { it.wireValue == value }
    }
}

@Serializable
private data class InteropFixture(
    val nodeUrl: String,
    val tunnelId: String,
    val requesterDeviceId: String,
    val peerDeviceId: String,
    val sessionSecret: String,
    val devices: Map<String, InteropDevice>,
)

@Serializable
private data class InteropDevice(
    val side: String,
    val tlsRole: String,
    val ticket: String,
)
