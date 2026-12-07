package com.colink.android.network.filev4

import com.colink.android.network.lan.LanEndpoint
import com.colink.android.network.lan.LanRuntimeState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileV4WriteFailureTest {
    @Test
    fun openFailureOnlyFailsEntryOnBothDownloadPaths() = runBlocking {
        for (batch in listOf(false, true)) receiveWithFault(Fault.Open, batch)
    }

    @Test
    fun writeFailureOnlyFailsEntryOnBothDownloadPaths() = runBlocking {
        for (batch in listOf(false, true)) receiveWithFault(Fault.Write, batch)
    }

    @Test
    fun flushFailureOnlyFailsEntryOnBothDownloadPaths() = runBlocking {
        for (batch in listOf(false, true)) receiveWithFault(Fault.Flush, batch)
    }

    @Test
    fun closeFailureOnlyFailsEntryOnBothDownloadPaths() = runBlocking {
        for (batch in listOf(false, true)) receiveWithFault(Fault.Close, batch)
    }

    @Test
    fun networkReadFailureStillConsumesRouteAttemptAndRetries() = runBlocking {
        receiveWithFault(Fault.Network, batch = false)
    }

    @Test
    fun storageFullStillEndsSessionOnBothDownloadPaths() = runBlocking {
        for (batch in listOf(false, true)) receiveWithFault(Fault.StorageFull, batch)
    }

    @Test
    fun cancellationStillPropagatesOnBothDownloadPaths() = runBlocking {
        for (batch in listOf(false, true)) receiveWithFault(Fault.Cancel, batch)
    }

    private suspend fun receiveWithFault(fault: Fault, batch: Boolean) {
        val destination = Files.createTempDirectory("file-v4-write-failure").toFile()
        val manifest = FileV4Manifest(listOf(
            FileV4ManifestEntry("first", "file", 1, 1, "none:none"),
            FileV4ManifestEntry("second", "file", 1, 1, "none:none"),
        ))
        val sessionId = UUID.randomUUID().toString()
        val staging = spyk(FileV4DownloadsStorage(destination).createSession(sessionId, manifest))
        if (fault != Fault.Network) every { staging.openFile(0, any()) } answers {
            val output = callOriginal() as OutputStream
            if (fault == Fault.Open) {
                output.close()
                fileV4StorageWrite { throw IOException("open failed") }
            }
            FileV4StorageOutputStream(object : OutputStream() {
                override fun write(value: Int) {
                    when (fault) {
                        Fault.Write -> {
                            output.write(value)
                            throw IOException("write failed")
                        }
                        Fault.StorageFull -> throw IOException("No space left on device")
                        Fault.Cancel -> throw CancellationException("cancelled")
                        else -> output.write(value)
                    }
                }
                override fun flush() {
                    if (fault == Fault.Flush) throw IOException("flush failed")
                    output.flush()
                }
                override fun close() {
                    try {
                        flush()
                    } finally {
                        output.close()
                    }
                    if (fault == Fault.Close) throw IOException("close failed")
                }
            })
        }
        val requests = mutableListOf<String>()
        var interruptRead = fault == Fault.Network
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            requests += path
            var code = 200
            val body = when {
                path.endsWith("/manifest") -> Json.encodeToString(manifest).toResponseBody()
                path.endsWith("/batch") -> if (batch) tarBody().toResponseBody() else {
                    code = 404
                    "".toResponseBody()
                }
                path.endsWith("/files/0") && interruptRead -> {
                    interruptRead = false
                    interruptedBody()
                }
                path.endsWith("/files/0") -> "a".toResponseBody()
                path.endsWith("/files/1") -> "b".toResponseBody()
                else -> error("Unexpected request: $path")
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("test").body(body).build()
        }.build()
        val http = spyk(FileV4HttpClient(client))
        every { http.directClient(any()) } returns client
        val factory = mockk<FileV4StorageFactory>(relaxed = true)
        val storage = mockk<FileV4DownloadsStorage>()
        every { factory.create(any()) } returns storage
        every { factory.authorizedTarget(any()) } returns null
        every { storage.createSession(any(), any(), any()) } returns staging
        val broker = mockk<FileV4TunnelBroker>()
        coEvery { broker.isAvailable() } returns (fault != Fault.Network)
        val scheduler = object : FileV4ControlScheduler {
            private var now = 0L
            override fun nowMillis(): Long = now
            override suspend fun delay(millis: Long) { now += millis }
            override suspend fun <T> await(value: Deferred<T>, timeoutMillis: Long): T? = error("No tunnel expected")
        }
        val lan = LanRuntimeState().apply {
            updateDiscovery("peer", LanEndpoint("127.0.0.1", 8443), "peer", "android")
            updateMemberState("peer", "alive")
        }
        val machine = FileV4ReceiverSessionMachine(sessionId, "peer", 0).apply {
            accept()
            ready(listOf("lan", "tunnel"), 0)
        }
        val session = FileV4IncomingSession("peer", machine, buildFileV4Summary(manifest, 0), null,
            token = "token", fingerprint = "sha256:${"00".repeat(32)}")
        val statuses = mutableListOf<Pair<String, String?>>()
        val hooks = FileV4ReceiveHooks(
            isCurrent = { true }, onStatus = { status, route -> statuses += status to route },
            onProgress = {}, onPublicationStarting = {},
            sendTunnelRoute = { _, _, _ -> error("Local write failure must not switch routes") },
        )
        try {
            val received = runCatching { FileV4ReceiverDataPlane(scheduler, lan, http, broker, factory).receive(session, hooks) }
            if (fault == Fault.Cancel) {
                assertTrue(received.exceptionOrNull() is CancellationException)
            } else {
                val outcome = received.getOrThrow() as FileV4ReceiveOutcome.Published
                when (fault) {
                    Fault.StorageFull -> {
                        assertEquals("colink:transfer.storage_full.v1", outcome.interruptedReason)
                        assertEquals("failed", outcome.publication.outcome)
                        assertFalse(destination.resolve("second").exists())
                    }
                    Fault.Network -> {
                        assertNull(outcome.interruptedReason)
                        assertEquals("success", outcome.publication.outcome)
                        assertEquals("a", destination.resolve("first").readText())
                        assertEquals(2, requests.count { it.endsWith("/files/0") })
                    }
                    else -> {
                        assertNull(outcome.interruptedReason)
                        assertEquals("partial", outcome.publication.outcome)
                        assertEquals(FileV4Failure(0, "colink:transfer.write_failed.v1"), outcome.publication.failures.single())
                        assertFalse(staging.stagingDirectory.resolve("first").exists())
                        assertFalse(destination.resolve("first").exists())
                        assertEquals("b", destination.resolve("second").readText())
                        assertEquals(if (batch) 0 else 1, requests.count { it.endsWith("/files/1") })
                    }
                }
            }
            assertEquals(if (fault == Fault.Network) 2 else 1, machine.snapshot.routeAttempts)
            assertEquals(if (fault == Fault.Network) 2 else 1, statuses.count { it.first == "connecting" })
            assertTrue(statuses.all { it.second == "lan" || it.first == "verifying" })
            coVerify(exactly = 0) { broker.allocateClient(any()) }
        } finally {
            destination.deleteRecursively()
        }
    }

    private fun tarBody(): ByteArray = ByteArrayOutputStream().also { bytes ->
        TarArchiveOutputStream(bytes).use { tar ->
            for ((name, content) in listOf("first" to 'a', "second" to 'b')) {
                tar.putArchiveEntry(TarArchiveEntry(name).apply { size = 1 })
                tar.write(content.code)
                tar.closeArchiveEntry()
            }
        }
    }.toByteArray()

    private fun interruptedBody(): ResponseBody = object : ResponseBody() {
        private val input = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long = throw IOException("network read interrupted")
            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }.buffer()
        override fun contentType() = null
        override fun contentLength(): Long = 1
        override fun source(): BufferedSource = input
    }

    private enum class Fault { Open, Write, Flush, Close, Network, StorageFull, Cancel }
}
