package com.colink.android.network.filev4

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileV4HttpClientTest {
    @Test
    fun stagingCollisionSkipsEntryAndContinuesBatchOrIndividualDownload() = runBlocking {
        for (batch in listOf(true, false)) {
            val manifest = FileV4Manifest(listOf(
                FileV4ManifestEntry("a", "file", 1, 1, "none:none"),
                FileV4ManifestEntry("b", "file", 1, 1, "none:none"),
            ))
            val destination = Files.createTempDirectory("file-v4-collision-http").toFile()
            val staging = FileV4DownloadsStorage(destination).createSession(UUID.randomUUID().toString(), manifest)
            staging.stagingDirectory.resolve("a").writeText("keep")
            val server = MockWebServer()
            server.enqueue(if (batch) MockResponse().setBody(tarBody(mapOf("a" to byteArrayOf(1), "b" to byteArrayOf(2))))
                else MockResponse().setResponseCode(404))
            if (!batch) repeat(2) { server.enqueue(MockResponse().setBody("x")) }
            server.start()
            try {
                FileV4HttpClient(OkHttpClient()).download(
                    OkHttpClient(), server.url("/").toString().trimEnd('/'), "session", "token", staging,
                ) {}
                assertEquals("colink:transfer.name_conflict.v1", staging.failure(0))
                assertEquals("keep", staging.stagingDirectory.resolve("a").readText())
                assertTrue(staging.isComplete(1))
                assertEquals(if (batch) 1 else 3, server.requestCount)
            } finally {
                server.shutdown()
                destination.deleteRecursively()
            }
        }
    }

    @Test
    fun emptyFilesRefreshActivityForBatchAndIndividualDownloads() = runBlocking {
        for (batch in listOf(true, false)) {
            val manifest = FileV4Manifest(listOf(
                FileV4ManifestEntry("a", "file", 0, 1, "none:none"),
                FileV4ManifestEntry("b", "file", 0, 1, "none:none"),
            ))
            val destination = Files.createTempDirectory("file-v4-empty-activity").toFile()
            val staging = FileV4DownloadsStorage(destination).createSession(UUID.randomUUID().toString(), manifest)
            val server = MockWebServer()
            server.enqueue(if (batch) MockResponse().setBody(tarBody(mapOf("a" to byteArrayOf(), "b" to byteArrayOf())))
                else MockResponse().setResponseCode(404))
            if (!batch) repeat(2) { server.enqueue(MockResponse().setBody("")) }
            server.start()
            try {
                val machine = FileV4ReceiverSessionMachine(UUID.randomUUID().toString(), "peer", 0)
                machine.accept()
                machine.ready(listOf("lan"), 0)
                machine.selectRoute(0, true, false)
                machine.connected()
                var now = 0L
                var activities = 0
                FileV4HttpClient(OkHttpClient()).download(
                    OkHttpClient(), server.url("/").toString().trimEnd('/'), "session", "token", staging,
                    onDataActivity = {
                        now += 59_000
                        machine.dataActivity(now)
                        activities++
                    },
                ) { machine.progress(it, now) }
                assertEquals(2, activities)
                assertEquals(0L, machine.snapshot.transferredBytes)
                machine.routeFailed(FileV4Route.Lan)
                assertTrue(machine.selectRoute(now + 59_000, true, false) is FileV4RouteDecision.Start)
                assertTrue(staging.isComplete(0) && staging.isComplete(1))
            } finally {
                server.shutdown()
                destination.deleteRecursively()
            }
        }
    }

    @Test
    fun batchCancellationPropagatesWithoutIndividualDownload() = runBlocking {
        assertBatchFailure(kotlinx.coroutines.CancellationException("cancelled"), terminal = true)
    }

    @Test
    fun batchStorageFullPropagatesWithoutIndividualDownload() = runBlocking {
        assertBatchFailure(FileV4StorageFullException(java.io.IOException("No space left on device")), terminal = true)
    }

    @Test
    fun batchIoFailureStillFallsBackToIndividualDownload() = runBlocking {
        assertBatchFailure(java.io.IOException("batch unavailable"), terminal = false)
    }

    @Test
    fun batchTransportFailuresPropagateWithoutIndividualDownload() = runBlocking {
        for (failure in listOf(
            java.net.SocketTimeoutException("timed out"),
            java.net.SocketException("connection reset"),
            javax.net.ssl.SSLException("tls closed"),
        )) {
            assertBatchFailure(failure, terminal = true)
        }
    }

    private suspend fun assertBatchFailure(failure: Exception, terminal: Boolean) {
        val manifest = FileV4Manifest(listOf(FileV4ManifestEntry("a", "file", 1, 1, "none:none")))
        val destination = Files.createTempDirectory("file-v4-batch-failure").toFile()
        val staging = FileV4DownloadsStorage(destination).createSession(UUID.randomUUID().toString(), manifest)
        val http = io.mockk.spyk(FileV4HttpClient(OkHttpClient()))
        io.mockk.coEvery { http.downloadBatch(any(), any(), any(), any(), any(), any(), any(), any(), any()) } throws failure
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("a"))
        server.start()
        try {
            val error = runCatching {
                http.download(OkHttpClient(), server.url("/").toString().trimEnd('/'), "session", "token", staging) {}
            }.exceptionOrNull()
            if (terminal) {
                assertEquals(failure::class, error?.let { it::class })
                assertEquals(failure.message, error?.message)
                assertEquals(0, server.requestCount)
                assertTrue(!staging.isComplete(0))
            } else {
                assertNull(error)
                assertEquals(1, server.requestCount)
                assertTrue(staging.isComplete(0))
            }
        } finally {
            server.shutdown()
            destination.deleteRecursively()
        }
    }

    @Test
    fun directLanClientDoesNotRetryBrokenConnections() {
        val client = FileV4HttpClient(OkHttpClient()).directClient("sha256:${"00".repeat(32)}")

        assertTrue(!client.retryOnConnectionFailure)
    }

    @Test
    fun fetchesValidatedManifestWithBearerToken() = runBlocking {
        val manifest = FileV4Manifest(
            listOf(FileV4ManifestEntry("a.txt", "file", 3, 10, "none:none")),
        )
        val summary = buildFileV4Summary(manifest, 0)
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(Json.encodeToString(manifest)),
        )
        server.start()
        try {
            val result = FileV4HttpClient(OkHttpClient()).fetchManifest(
                OkHttpClient(),
                server.url("/").toString().trimEnd('/'),
                UUID.randomUUID().toString(),
                "secret-token",
                summary,
            )
            assertEquals(manifest, result)
            assertEquals("Bearer secret-token", server.takeRequest().getHeader("Authorization"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun manifestAcceptsUnknownFieldsButRejectsBom() = runBlocking {
        val summary = FileV4Summary(
            topLevelCount = 1,
            topLevel = listOf(FileV4TopLevel("a.txt", "file", 3)),
            fileCount = 1,
            dirCount = 0,
            totalBytes = 3,
            skippedCount = 0,
        )
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"entries":[{"path":"a.txt","kind":"file","size":3,"mtime":10,"checksum":"none:none","future":true}],"future":true}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("\uFEFF{\"entries\":[]}"),
        )
        server.start()
        try {
            val client = FileV4HttpClient(OkHttpClient())
            val origin = server.url("/").toString().trimEnd('/')
            assertEquals(
                "a.txt",
                client.fetchManifest(OkHttpClient(), origin, UUID.randomUUID().toString(), "token", summary)
                    .entries.single().path,
            )
            val error = runCatching {
                client.fetchManifest(OkHttpClient(), origin, UUID.randomUUID().toString(), "token", summary)
            }.exceptionOrNull()
            assertTrue(error is FileV4ManifestException)
            assertTrue(error?.message.orEmpty().contains("BOM"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun rejectsManifestLargerThanProtocolLimit() = runBlocking {
        val summary = FileV4Summary(1, listOf(FileV4TopLevel("a.txt", "file", 1)), 1, 0, 1, 0)
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(ByteArray(FILE_V4_MAX_MANIFEST_BYTES + 1) { ' '.code.toByte() })),
        )
        server.start()
        try {
            val error = runCatching {
                FileV4HttpClient(OkHttpClient()).fetchManifest(
                    OkHttpClient(),
                    server.url("/").toString().trimEnd('/'),
                    UUID.randomUUID().toString(),
                    "token",
                    summary,
                )
            }.exceptionOrNull()
            assertTrue(error is FileV4ManifestException)
            assertTrue(error?.message.orEmpty().contains("16 MiB"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun resumesFileWithSenderProvidedHexEtag() = runBlocking {
        val fileSize = 1024 * 1024 + 1
        val etag = "\"0000000000100001-000000000000002a\""
        val bytes = ByteArray(fileSize) { (it % 251).toByte() }
        val manifest = FileV4Manifest(
            listOf(FileV4ManifestEntry("large.bin", "file", fileSize.toLong(), 42, "none:none")),
        )
        val destination = Files.createTempDirectory("file-v4-http-hex-etag").toFile()
        val staging = FileV4DownloadsStorage(destination).createSession(UUID.randomUUID().toString(), manifest)
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("ETag", etag)
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                .setBody(Buffer().write(bytes)),
        )
        server.start()
        try {
            val client = FileV4HttpClient(OkHttpClient())
            val origin = server.url("/").toString().trimEnd('/')
            val sessionId = UUID.randomUUID().toString()
            val firstError = runCatching {
                client.download(OkHttpClient(), origin, sessionId, "token", staging) {}
            }.exceptionOrNull()
            assertTrue(firstError is IOException)
            val partialLength = staging.stagedLength(0).toInt()
            assertTrue("Expected partial download, got $partialLength", partialLength in 1 until fileSize)
            assertEquals(etag, staging.validator(0))
            assertNull(server.takeRequest().getHeader("Range"))

            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("ETag", etag)
                    .setHeader("Content-Length", fileSize - partialLength)
                    .setHeader("Content-Range", "bytes $partialLength-${fileSize - 1}/$fileSize")
                    .setBody(Buffer().write(bytes, partialLength, fileSize - partialLength)),
            )
            var progress = 0L
            client.download(OkHttpClient(), origin, sessionId, "token", staging) { progress = it }

            val resumedRequest = server.takeRequest()
            assertEquals("bytes=$partialLength-", resumedRequest.getHeader("Range"))
            assertEquals(etag, resumedRequest.getHeader("If-Range"))
            assertTrue(staging.isComplete(0))
            assertEquals(fileSize.toLong(), progress)
            assertArrayEquals(bytes, staging.stagingDirectory.resolve("large.bin").readBytes())
        } finally {
            server.shutdown()
            destination.deleteRecursively()
        }
    }

    @Test
    fun restartsFromZeroWhenInitialResponseOmitsEtag() = runBlocking {
        val fileSize = 1024 * 1024 + 1
        val bytes = ByteArray(fileSize) { (it % 251).toByte() }
        val manifest = FileV4Manifest(
            listOf(FileV4ManifestEntry("large.bin", "file", fileSize.toLong(), 42, "none:none")),
        )
        val destination = Files.createTempDirectory("file-v4-http-no-etag").toFile()
        val staging = FileV4DownloadsStorage(destination).createSession(UUID.randomUUID().toString(), manifest)
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                .setBody(Buffer().write(bytes)),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(bytes)),
        )
        server.start()
        try {
            val client = FileV4HttpClient(OkHttpClient())
            val origin = server.url("/").toString().trimEnd('/')
            val sessionId = UUID.randomUUID().toString()
            val firstError = runCatching {
                client.download(OkHttpClient(), origin, sessionId, "token", staging) {}
            }.exceptionOrNull()
            assertTrue(firstError is IOException)
            assertTrue(staging.stagedLength(0) in 1 until fileSize.toLong())
            assertNull(staging.validator(0))
            server.takeRequest()

            client.download(OkHttpClient(), origin, sessionId, "token", staging) {}
            val secondRequest = server.takeRequest()
            assertNull(secondRequest.getHeader("Range"))
            assertNull(secondRequest.getHeader("If-Range"))
            assertTrue(staging.isComplete(0))
            assertArrayEquals(bytes, staging.stagingDirectory.resolve("large.bin").readBytes())
        } finally {
            server.shutdown()
            destination.deleteRecursively()
        }
    }

    @Test
    fun ignoresWeakEtagAndRestartsFromZero() = runBlocking {
        val fileSize = 1024 * 1024 + 1
        val bytes = ByteArray(fileSize) { (it % 251).toByte() }
        val manifest = FileV4Manifest(
            listOf(FileV4ManifestEntry("large.bin", "file", fileSize.toLong(), 42, "none:none")),
        )
        val destination = Files.createTempDirectory("file-v4-http-weak-etag").toFile()
        val staging = FileV4DownloadsStorage(destination).createSession(UUID.randomUUID().toString(), manifest)
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("ETag", "W/\"0000000000100001-000000000000002a\"")
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                .setBody(Buffer().write(bytes)),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(bytes)),
        )
        server.start()
        try {
            val client = FileV4HttpClient(OkHttpClient())
            val origin = server.url("/").toString().trimEnd('/')
            val sessionId = UUID.randomUUID().toString()
            val firstError = runCatching {
                client.download(OkHttpClient(), origin, sessionId, "token", staging) {}
            }.exceptionOrNull()
            assertTrue(firstError is IOException)
            assertTrue(staging.stagedLength(0) in 1 until fileSize.toLong())
            assertNull(staging.validator(0))
            server.takeRequest()

            client.download(OkHttpClient(), origin, sessionId, "token", staging) {}
            val secondRequest = server.takeRequest()
            assertNull(secondRequest.getHeader("Range"))
            assertNull(secondRequest.getHeader("If-Range"))
            assertTrue(staging.isComplete(0))
            assertArrayEquals(bytes, staging.stagingDirectory.resolve("large.bin").readBytes())
        } finally {
            server.shutdown()
            destination.deleteRecursively()
        }
    }

    @Test
    fun rejectsPartialResponseWithMismatchedEtagAndClearsStaging() = runBlocking {
        val fileSize = 1024 * 1024 + 1
        val etag = "\"0000000000100001-000000000000002a\""
        val bytes = ByteArray(fileSize) { (it % 251).toByte() }
        val manifest = FileV4Manifest(
            listOf(FileV4ManifestEntry("large.bin", "file", fileSize.toLong(), 42, "none:none")),
        )
        val destination = Files.createTempDirectory("file-v4-http-mismatch-etag").toFile()
        val staging = FileV4DownloadsStorage(destination).createSession(UUID.randomUUID().toString(), manifest)
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("ETag", etag)
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                .setBody(Buffer().write(bytes)),
        )
        server.start()
        try {
            val client = FileV4HttpClient(OkHttpClient())
            val origin = server.url("/").toString().trimEnd('/')
            val sessionId = UUID.randomUUID().toString()
            val firstError = runCatching {
                client.download(OkHttpClient(), origin, sessionId, "token", staging) {}
            }.exceptionOrNull()
            assertTrue(firstError is IOException)
            val partialLength = staging.stagedLength(0).toInt()
            assertTrue(partialLength in 1 until fileSize)
            assertEquals(etag, staging.validator(0))
            server.takeRequest()

            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("ETag", "\"different-etag\"")
                    .setHeader("Content-Length", fileSize - partialLength)
                    .setHeader("Content-Range", "bytes $partialLength-${fileSize - 1}/$fileSize")
                    .setBody(Buffer().write(bytes, partialLength, fileSize - partialLength)),
            )
            val error = runCatching {
                client.download(OkHttpClient(), origin, sessionId, "token", staging) {}
            }.exceptionOrNull()
            assertTrue(error is IOException)
            val resumedRequest = server.takeRequest()
            assertEquals("bytes=$partialLength-", resumedRequest.getHeader("Range"))
            assertEquals(etag, resumedRequest.getHeader("If-Range"))
            assertEquals(0L, staging.stagedLength(0))
            assertNull(staging.validator(0))
        } finally {
            server.shutdown()
            destination.deleteRecursively()
        }
    }

    @Test
    fun partialFileWithoutValidatorRestartsFromZeroWithoutRangeHeaders() = runBlocking {
        val fileSize = 1024 * 1024 + 1
        val bytes = ByteArray(fileSize) { (it % 251).toByte() }
        val manifest = FileV4Manifest(
            listOf(FileV4ManifestEntry("large.bin", "file", fileSize.toLong(), 42, "none:none")),
        )
        val destination = Files.createTempDirectory("file-v4-http").toFile()
        val staging = FileV4DownloadsStorage(destination).createSession(UUID.randomUUID().toString(), manifest)
        staging.openFile(0, append = false).use { it.write(bytes, 0, 3) }
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                assertNull(request.getHeader("Range"))
                assertNull(request.getHeader("If-Range"))
                return MockResponse()
                    .setResponseCode(200)
                    .setBody(Buffer().write(bytes))
            }
        }
        server.start()
        try {
            var progress = 0L
            FileV4HttpClient(OkHttpClient()).download(
                OkHttpClient(),
                server.url("/").toString().trimEnd('/'),
                UUID.randomUUID().toString(),
                "token",
                staging,
            ) { progress = it }
            assertTrue(staging.isComplete(0))
            assertEquals(fileSize.toLong(), progress)
            assertArrayEquals(bytes, staging.stagingDirectory.resolve("large.bin").readBytes())
        } finally {
            server.shutdown()
            destination.deleteRecursively()
        }
    }

    @Test
    fun batchTailOmissionFallsBackToIndividualDownload() = runBlocking {
        val contents = listOf("first", "second", "third").map(String::encodeToByteArray)
        val manifest = FileV4Manifest(
            contents.mapIndexed { index, bytes ->
                FileV4ManifestEntry("$index.txt", "file", bytes.size.toLong(), 42, "none:none")
            },
        )
        val destination = Files.createTempDirectory("file-v4-batch-tail").toFile()
        val staging = FileV4DownloadsStorage(destination).createSession(UUID.randomUUID().toString(), manifest)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.contains("/batch?") == true -> MockResponse()
                    .setResponseCode(200)
                    .setBody(tarBody(mapOf("0.txt" to contents[0], "1.txt" to contents[1])))
                request.path?.endsWith("/files/2") == true -> MockResponse()
                    .setResponseCode(200)
                    .setBody(Buffer().write(contents[2]))
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            FileV4HttpClient(OkHttpClient()).download(
                OkHttpClient(),
                server.url("/").toString().trimEnd('/'),
                UUID.randomUUID().toString(),
                "token",
                staging,
            ) {}

            manifest.entries.indices.forEach { index ->
                assertTrue(staging.isComplete(index))
                assertArrayEquals(contents[index], staging.stagingDirectory.resolve("$index.txt").readBytes())
            }
            assertEquals(2, server.requestCount)
            assertTrue(server.takeRequest().path.orEmpty().contains("/batch?from=0&to=3"))
            assertTrue(server.takeRequest().path.orEmpty().endsWith("/files/2"))
        } finally {
            server.shutdown()
            destination.deleteRecursively()
        }
    }

    @Test
    fun latestRegistryConnectionReplacesAndClosesThePreviousConnection() {
        val root = Files.createTempDirectory("file-v4-connection").toFile()
        val file = File(root, "a.txt").apply { writeText("abc") }
        try {
            val registry = FileV4DataRegistry()
            val sessionId = UUID.randomUUID().toString()
            registry.register(sessionId, "token", buildFileV4Source(listOf(file))) {}
            val session = checkNotNull(registry.authorize(sessionId, "token"))
            val closed = mutableListOf<String>()

            session.attachConnection("first") { closed += "first" }
            session.attachConnection("second") { closed += "second" }
            assertEquals(listOf("first"), closed)
            session.attachConnection("second") { closed += "duplicate" }
            assertEquals(listOf("first"), closed)

            session.closeConnection()
            assertEquals(listOf("first", "second"), closed)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun registryAuthenticatesWithoutExposingSourcePaths() {
        val root = Files.createTempDirectory("file-v4-registry").toFile()
        val file = File(root, "a.txt").apply { writeText("abc") }
        try {
            val source = buildFileV4Source(listOf(file))
            val registry = FileV4DataRegistry()
            val sessionId = UUID.randomUUID().toString()
            registry.register(sessionId, "token", source) {}
            assertNull(registry.authorize(sessionId, "wrong"))
            val session = registry.authorize(sessionId, "token")
            assertNotNull(session)
            assertEquals("abc", checkNotNull(session).open(0)!!.bufferedReader().use { it.readText() })
            registry.unregister(sessionId)
            assertNull(registry.authorize(sessionId, "token"))
        } finally {
            root.deleteRecursively()
        }
    }

    private fun tarBody(entries: Map<String, ByteArray>): Buffer {
        val bytes = ByteArrayOutputStream().also { output ->
            TarArchiveOutputStream(output).use { tar ->
                entries.forEach { (path, contents) ->
                    val entry = TarArchiveEntry(path).apply { size = contents.size.toLong() }
                    tar.putArchiveEntry(entry)
                    tar.write(contents)
                    tar.closeArchiveEntry()
                }
                tar.finish()
            }
        }.toByteArray()
        return Buffer().write(bytes)
    }
}
