package com.colink.android.network.filev4

import com.colink.android.data.local.db.entity.TrafficEventEntity
import com.colink.android.developer.TrafficMonitor
import com.colink.android.network.tls.createEphemeralTlsServerIdentity
import com.colink.android.network.tls.createServerKeyStore
import io.ktor.server.application.serverConfig
import io.ktor.server.engine.applicationEnvironment
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.routing.routing
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileV4DataRoutesTest {
    @Test
    fun productionHttpsRoutesAuthenticateServeRangesAndDownload() = runBlocking {
        val sourceRoot = Files.createTempDirectory("file-v4-routes-src").toFile()
        val destination = Files.createTempDirectory("file-v4-routes-dst").toFile()
        val sourceFile = File(sourceRoot, "payload.bin")
        val bytes = ByteArray(1024 * 1024 + 17) { (it % 239).toByte() }
        sourceFile.writeBytes(bytes)
        sourceFile.setLastModified(1_763_800_000_000)
        val source = buildFileV4Source(listOf(sourceFile))
        val sessionId = UUID.randomUUID().toString()
        val token = "test-token"
        val registry = FileV4DataRegistry().apply { register(sessionId, token, source) {} }
        val trafficMonitor = mockk<TrafficMonitor>(relaxed = true)
        every { trafficMonitor.isRecording() } returns true
        val identity = createEphemeralTlsServerIdentity("file-v4-test", listOf("127.0.0.1"))
        val password = "test-password".toCharArray()
        val keyStore = createServerKeyStore(identity, password)
        val server = embeddedServer(
            factory = Netty,
            rootConfig = serverConfig(applicationEnvironment()) {
                watchPaths = emptyList()
                module { routing { fileV4DataRoutes(registry, trafficMonitor = trafficMonitor) } }
            },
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
        val port = server.engine.resolvedConnectors().single().port
        val api = FileV4HttpClient(OkHttpClient())
        val client = api.directClient("sha256:${identity.fingerprintSha256}")
        val origin = "https://127.0.0.1:$port"
        try {
            client.newCall(Request.Builder().url("$origin/transfer/v4/$sessionId/manifest").build()).execute().use {
                assertEquals(401, it.code)
            }
            client.newCall(
                Request.Builder()
                    .url("$origin/transfer/v4/$sessionId/files/0")
                    .header("Authorization", "Bearer $token")
                    .header("Range", "bytes=7-")
                    .header("If-Range", "\"${bytes.size}-${source.manifest.entries[0].mtime}\"")
                    .build(),
            ).execute().use {
                assertEquals(206, it.code)
                assertEquals("bytes 7-${bytes.lastIndex}/${bytes.size}", it.header("Content-Range"))
                assertArrayEquals(bytes.copyOfRange(7, bytes.size), checkNotNull(it.body).bytes())
            }

            client.newCall(
                Request.Builder()
                    .url("$origin/transfer/v4/$sessionId/files/0")
                    .header("Authorization", "Bearer $token")
                    .header("Range", "bytes=${bytes.size}-")
                    .build(),
            ).execute().use {
                assertEquals(416, it.code)
                assertEquals("bytes */${bytes.size}", it.header("Content-Range"))
            }
            client.newCall(
                Request.Builder()
                    .url("$origin/transfer/v4/$sessionId/files/0")
                    .header("Authorization", "Bearer $token")
                    .header("Range", "bytes=7-")
                    .header("If-Range", "\"stale\"")
                    .build(),
            ).execute().use {
                assertEquals(200, it.code)
                assertArrayEquals(bytes, checkNotNull(it.body).bytes())
            }
            client.newCall(
                Request.Builder()
                    .url("$origin/transfer/v4/$sessionId/batch?from=0&to=1")
                    .header("Authorization", "Bearer $token")
                    .build(),
            ).execute().use {
                assertEquals(200, it.code)
                TarArchiveInputStream(checkNotNull(it.body).byteStream()).use { tar ->
                    assertEquals("payload.bin", checkNotNull(tar.nextEntry).name)
                    assertArrayEquals(bytes, tar.readBytes())
                }
            }

            val manifest = api.fetchManifest(client, origin, sessionId, token, buildFileV4Summary(source.manifest, 0))
            val staging = FileV4DownloadsStorage(destination).createSession(sessionId, manifest)
            api.download(client, origin, sessionId, token, staging) {}
            assertTrue(staging.isComplete(0))
            assertArrayEquals(bytes, staging.stagingDirectory.resolve("payload.bin").readBytes())
            val recorded = mutableListOf<TrafficEventEntity>()
            verify(atLeast = 1) { trafficMonitor.record(capture(recorded)) }
            assertTrue(recorded.any { it.category == "data" && it.status in setOf("200", "206") })

            sourceFile.appendBytes(byteArrayOf(1))
            client.newCall(
                Request.Builder()
                    .url("$origin/transfer/v4/$sessionId/files/0")
                    .header("Authorization", "Bearer $token")
                    .build(),
            ).execute().use {
                assertEquals(410, it.code)
            }
            registry.unregister(sessionId)
            client.newCall(
                Request.Builder()
                    .url("$origin/transfer/v4/$sessionId/manifest")
                    .header("Authorization", "Bearer $token")
                    .build(),
            ).execute().use {
                assertEquals(404, it.code)
            }
        } finally {
            registry.unregister(sessionId)
            client.connectionPool.evictAll()
            server.stop(0, 1_000)
            sourceRoot.deleteRecursively()
            destination.deleteRecursively()
        }
    }
}
