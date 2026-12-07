package com.colink.android.network.filev4

import com.colink.android.developer.DataCutFault
import com.colink.android.developer.DataCutTrigger
import com.colink.android.developer.DataRouteTarget
import com.colink.android.developer.DeveloperFaultManager
import com.colink.android.developer.FaultRepeat
import com.colink.android.network.lan.LanEndpoint
import com.colink.android.network.lan.LanRuntimeState
import com.colink.android.network.tunnel.TunnelAllocation
import com.colink.android.network.tunnel.TunnelException
import com.colink.android.network.tunnel.TunnelServerError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import okhttp3.OkHttpClient

class FileV4ReceiverRoutePolicyTest {
    @Test
    fun manifestRefreshesNoProgressBudgetBeforeRouteRetry() = runBlocking {
        val scheduler = AdvancingScheduler()
        val broker = mockk<FileV4TunnelBroker>()
        coEvery { broker.isAvailable() } returns false
        val lanState = LanRuntimeState().apply {
            updateDiscovery(PEER_ID, LanEndpoint("127.0.0.1", 8443), "peer", "android")
            updateMemberState(PEER_ID, "alive")
        }
        val http = mockk<FileV4HttpClient>()
        val factory = mockk<FileV4StorageFactory>(relaxed = true)
        val storage = mockk<FileV4DownloadsStorage>()
        val staging = mockk<FileV4StagingSession>(relaxed = true)
        every { factory.create(any()) } returns storage
        every { factory.authorizedTarget(any()) } returns null
        every { storage.createSession(any(), any(), any()) } returns staging
        every { http.directClient(any()) } returns OkHttpClient()
        coEvery { http.fetchManifest(any(), any(), any(), any(), any()) } coAnswers {
            scheduler.delay(59_000)
            FileV4Manifest(listOf(FileV4ManifestEntry("empty", "file", 0, 1, "none:none")))
        }
        var attempts = 0
        coEvery { http.download(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            if (++attempts == 1) {
                scheduler.delay(2_000)
                throw IOException("retry after manifest")
            }
        }
        val outcome = dataPlane(scheduler, broker, lanState, http, factory).receive(
            readySession(routes = listOf("lan")), hooks(),
        )
        assertTrue(outcome is FileV4ReceiveOutcome.Published)
        assertEquals(2, attempts)
        assertEquals(61_250L, scheduler.nowMillis())
    }

    @Test
    fun storageFullPublishesCompletedFilesWithoutRetryOrRouteSwitch() = runBlocking {
        val scheduler = AdvancingScheduler()
        val broker = mockk<FileV4TunnelBroker>()
        coEvery { broker.isAvailable() } returns true
        val lanState = LanRuntimeState().apply {
            updateDiscovery(PEER_ID, LanEndpoint("127.0.0.1", 8443), "peer", "android")
            updateMemberState(PEER_ID, "alive")
        }
        val http = mockk<FileV4HttpClient>()
        val factory = mockk<FileV4StorageFactory>(relaxed = true)
        val destination = java.nio.file.Files.createTempDirectory("file-v4-full").toFile()
        val manifest = FileV4Manifest(listOf(
            FileV4ManifestEntry("complete.bin", "file", 1, 1, "none:none"),
            FileV4ManifestEntry("full.bin", "file", 1, 1, "none:none"),
        ))
        try {
            every { http.directClient(any()) } returns OkHttpClient()
            coEvery { http.fetchManifest(any(), any(), any(), any(), any()) } returns manifest
            every { factory.create(any()) } returns FileV4DownloadsStorage(destination)
            every { factory.authorizedTarget(any()) } returns null
            coEvery { http.download(any(), any(), any(), any(), any(), any(), any()) } answers {
                val staging = arg<FileV4StagingSession>(4)
                staging.openFile(0, false).use { it.write(42) }
                assertTrue(staging.completeFile(0))
                FileV4StorageOutputStream(object : java.io.OutputStream() {
                    override fun write(value: Int): Unit = throw IOException("No space left on device")
                }).write(1)
            }
            val outcome = dataPlane(scheduler, broker, lanState, http, factory).receive(
                readySession(routes = listOf("lan", "tunnel")), hooks(),
            ) as FileV4ReceiveOutcome.Published
            assertEquals("colink:transfer.storage_full.v1", outcome.interruptedReason)
            assertEquals("partial", outcome.publication.outcome)
            assertEquals(1, outcome.publication.counts.succeededFiles)
            assertEquals("colink:transfer.storage_full.v1", outcome.publication.failures.single().reason)
            assertArrayEquals(byteArrayOf(42), destination.resolve("complete.bin").readBytes())
            assertTrue(scheduler.delays.isEmpty())
            coVerify(exactly = 1) { http.download(any(), any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { broker.allocateClient(any()) }
        } finally {
            destination.deleteRecursively()
        }
    }

    @Test
    fun lanCutAfterBytesIsRetryableAndRetryCompletesWithCorrectBytes() = runBlocking {
        val scheduler = AdvancingScheduler()
        val broker = mockk<FileV4TunnelBroker>()
        coEvery { broker.isAvailable() } returns false
        val lanState = LanRuntimeState().apply {
            updateDiscovery(PEER_ID, LanEndpoint("127.0.0.1", 8443), "peer", "android")
            updateMemberState(PEER_ID, "alive")
        }
        val faults = DeveloperFaultManager().apply {
            setDataCut(
                DataCutFault(
                    target = DataRouteTarget.Lan,
                    trigger = DataCutTrigger.Bytes,
                    threshold = 2,
                    repeat = FaultRepeat.Once,
                    armed = true,
                ),
            )
        }
        val httpClient = mockk<FileV4HttpClient>()
        val storageFactory = mockk<FileV4StorageFactory>(relaxed = true)
        val storage = mockk<FileV4DownloadsStorage>()
        val staging = mockk<FileV4StagingSession>(relaxed = true)
        val publication = mockk<FileV4Publication>()
        val payload = byteArrayOf(10, 20, 30, 40)
        val received = mutableListOf<Byte>()
        val manifest = FileV4Manifest(listOf(FileV4ManifestEntry("payload.bin", "file", 4, 1, "none:none")))
        every { httpClient.directClient(any()) } returns OkHttpClient()
        coEvery { httpClient.fetchManifest(any(), any(), any(), any(), any()) } returns manifest
        every { storageFactory.create(any()) } returns storage
        every { storageFactory.authorizedTarget(any()) } returns null
        every { storage.createSession(any(), any(), any()) } returns staging
        every { staging.publish() } returns publication
        var attempts = 0
        coEvery { httpClient.download(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            attempts++
            val progress = arg<suspend (Long) -> Unit>(6)
            com.colink.android.developer.TransportFaultSession(faults, DataRouteTarget.Lan) {}.use { transport ->
                val source = java.io.ByteArrayInputStream(payload.copyOfRange(received.size, payload.size))
                val input = transport.input(source)
                while (true) {
                    val value = input.read()
                    if (value < 0) break
                    received += value.toByte()
                    progress(received.size.toLong())
                }
            }
        }
        val plane = dataPlane(scheduler, broker, lanState, httpClient, storageFactory, faults)

        val outcome = plane.receive(
            readySession(routes = listOf("lan"), totalBytes = payload.size.toLong()),
            hooks(),
        )

        assertTrue(outcome is FileV4ReceiveOutcome.Published)
        assertArrayEquals(payload, received.toByteArray())
        assertEquals(2, attempts)
        assertEquals(listOf(250L), scheduler.delays)
        assertTrue(!faults.state.value.lanDataCut.armed)
    }

    @Test
    fun quotaWaitIsBoundedAndConsumesNeitherAttemptsNorNoProgressTime() = runBlocking {
        val scheduler = AdvancingScheduler()
        val broker = mockk<FileV4TunnelBroker>()
        coEvery { broker.isAvailable() } returns true
        coEvery { broker.allocateClient(PEER_ID) } throws quotaExceeded()
        val session = readySession()
        val plane = dataPlane(scheduler, broker)

        val outcome = plane.receive(session, hooks())

        assertTrue(outcome is FileV4ReceiveOutcome.Failed)
        assertEquals("colink:transfer.route_failed.v1", (outcome as FileV4ReceiveOutcome.Failed).reason)
        assertEquals(300_000L, scheduler.nowMillis())
        assertEquals(0, session.machine.snapshot.routeAttempts)
        coVerify(exactly = 14) { broker.allocateClient(PEER_ID) }
    }

    @Test
    fun loneLanRetriesUseBackoffUntilNoProgressBudgetIsExhausted() = runBlocking {
        val scheduler = AdvancingScheduler()
        val broker = mockk<FileV4TunnelBroker>()
        coEvery { broker.isAvailable() } returns false
        val lanState = LanRuntimeState().apply {
            updateDiscovery(PEER_ID, LanEndpoint("127.0.0.1", 8443), "peer", "android")
            updateMemberState(PEER_ID, "alive")
        }
        val httpClient = mockk<FileV4HttpClient>()
        every { httpClient.directClient(any()) } returns OkHttpClient()
        coEvery { httpClient.fetchManifest(any(), any(), any(), any(), any()) } throws IOException("lan failed")
        val session = readySession(routes = listOf("lan"))
        val plane = dataPlane(scheduler, broker, lanState, httpClient)

        val outcome = plane.receive(session, hooks())

        assertTrue(outcome is FileV4ReceiveOutcome.Failed)
        assertEquals("colink:transfer.route_failed.v1", (outcome as FileV4ReceiveOutcome.Failed).reason)
        assertEquals(31_750L, scheduler.nowMillis())
        assertEquals(listOf(250L, 500L, 1_000L, 2_000L, 4_000L, 8_000L, 16_000L), scheduler.delays)
        coVerify(exactly = 8) { httpClient.fetchManifest(any(), any(), any(), any(), any()) }
    }

    @Test
    fun lanFailureSwitchesToTunnelWithoutBackoff() = runBlocking {
        val scheduler = AdvancingScheduler()
        val broker = mockk<FileV4TunnelBroker>()
        coEvery { broker.isAvailable() } returns true
        var current = true
        coEvery { broker.allocateClient(PEER_ID) } answers {
            current = false
            throw TunnelException.InvalidResponse("stop after tunnel selection")
        }
        val lanState = LanRuntimeState().apply {
            updateDiscovery(PEER_ID, LanEndpoint("127.0.0.1", 8443), "peer", "android")
            updateMemberState(PEER_ID, "alive")
        }
        val httpClient = mockk<FileV4HttpClient>()
        every { httpClient.directClient(any()) } returns OkHttpClient()
        coEvery { httpClient.fetchManifest(any(), any(), any(), any(), any()) } throws IOException("lan failed")
        val plane = dataPlane(scheduler, broker, lanState, httpClient)

        val outcome = plane.receive(
            readySession(routes = listOf("lan", "tunnel")),
            hooks(isCurrent = { current }),
        )

        assertEquals(FileV4ReceiveOutcome.Stopped, outcome)
        assertTrue(scheduler.delays.isEmpty())
        coVerify(exactly = 1) { httpClient.fetchManifest(any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { broker.allocateClient(PEER_ID) }
    }

    @Test
    fun nonRetryableTunnelFailureFallsBackToLanWithoutBackoff() = runBlocking {
        val scheduler = AdvancingScheduler()
        val broker = mockk<FileV4TunnelBroker>()
        coEvery { broker.isAvailable() } returns true
        coEvery { broker.allocateClient(PEER_ID) } throws TunnelException.InvalidResponse("invalid nodeUrl")
        val lanState = LanRuntimeState().apply {
            updateDiscovery(PEER_ID, LanEndpoint("127.0.0.1", 8443), "peer", "android")
            updateMemberState(PEER_ID, "alive")
        }
        val httpClient = mockk<FileV4HttpClient>()
        every { httpClient.directClient(any()) } returns OkHttpClient()
        var current = true
        coEvery { httpClient.fetchManifest(any(), any(), any(), any(), any()) } answers {
            current = false
            throw IOException("stop after LAN fallback")
        }
        val session = readySession(routes = listOf("lan", "tunnel"))
        session.machine.selectRoute(0, lanAvailable = true, tunnelAvailable = true)
        session.machine.routeFailed(FileV4Route.Lan)
        val plane = dataPlane(scheduler, broker, lanState, httpClient)

        val outcome = plane.receive(session, hooks(isCurrent = { current }))

        assertEquals(FileV4ReceiveOutcome.Stopped, outcome)
        assertEquals(0L, scheduler.nowMillis())
        coVerify(exactly = 1) { broker.allocateClient(PEER_ID) }
        coVerify(exactly = 1) { httpClient.fetchManifest(any(), any(), any(), any(), any()) }
    }

    @Test
    fun nonRetryableTunnelFailureIsSessionLocalAndDoesNotBurnAttempts() = runBlocking {
        val scheduler = AdvancingScheduler()
        val broker = mockk<FileV4TunnelBroker>()
        coEvery { broker.isAvailable() } returns true
        coEvery { broker.allocateClient(PEER_ID) } throws requestIdConflict()
        val plane = dataPlane(scheduler, broker)

        repeat(2) {
            val outcome = plane.receive(readySession(), hooks())
            assertTrue(outcome is FileV4ReceiveOutcome.Failed)
            assertEquals("colink:transfer.route_failed.v1", (outcome as FileV4ReceiveOutcome.Failed).reason)
        }

        assertEquals(0L, scheduler.nowMillis())
        coVerify(exactly = 2) { broker.allocateClient(PEER_ID) }
    }

    @Test
    fun retryableTunnelFailureUsesBackoffBeforeAnotherAttempt() = runBlocking {
        val scheduler = AdvancingScheduler()
        val broker = mockk<FileV4TunnelBroker>()
        coEvery { broker.isAvailable() } returns true
        var attempts = 0
        coEvery { broker.allocateClient(PEER_ID) } answers {
            attempts++
            if (attempts == 1) throw tunnelUnavailable()
            throw TunnelException.InvalidResponse("invalid response")
        }
        val plane = dataPlane(scheduler, broker)

        val outcome = plane.receive(readySession(), hooks())

        assertTrue(outcome is FileV4ReceiveOutcome.Failed)
        assertEquals("colink:transfer.route_failed.v1", (outcome as FileV4ReceiveOutcome.Failed).reason)
        assertEquals(250L, scheduler.nowMillis())
        assertEquals(listOf(250L), scheduler.delays)
        coVerify(exactly = 2) { broker.allocateClient(PEER_ID) }
    }

    @Test
    fun progressResetsSameRouteBackoffIndex() = runBlocking {
        val scheduler = AdvancingScheduler()
        val broker = mockk<FileV4TunnelBroker>()
        coEvery { broker.isAvailable() } returns false
        val lanState = LanRuntimeState().apply {
            updateDiscovery(PEER_ID, LanEndpoint("127.0.0.1", 8443), "peer", "android")
            updateMemberState(PEER_ID, "alive")
        }
        val httpClient = mockk<FileV4HttpClient>()
        val storageFactory = mockk<FileV4StorageFactory>()
        val storage = mockk<FileV4DownloadsStorage>()
        val staging = mockk<FileV4StagingSession>(relaxed = true)
        val manifest = FileV4Manifest(listOf(FileV4ManifestEntry("payload.bin", "file", 3, 1, "none:none")))
        every { httpClient.directClient(any()) } returns OkHttpClient()
        coEvery { httpClient.fetchManifest(any(), any(), any(), any(), any()) } returns manifest
        every { storageFactory.create(any()) } returns storage
        every { storageFactory.authorizedTarget(any()) } returns null
        every { storage.createSession(any(), any(), any()) } returns staging
        var downloads = 0
        var current = true
        coEvery { httpClient.download(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            downloads++
            val progress = arg<suspend (Long) -> Unit>(6)
            progress(downloads.toLong())
            if (downloads == 3) current = false
            throw IOException("lan failed after progress")
        }
        val plane = dataPlane(scheduler, broker, lanState, httpClient, storageFactory)

        val outcome = plane.receive(
            readySession(routes = listOf("lan"), totalBytes = 3),
            hooks(isCurrent = { current }),
        )

        assertEquals(FileV4ReceiveOutcome.Stopped, outcome)
        assertEquals(listOf(250L, 250L), scheduler.delays)
        assertEquals(3, downloads)
    }

    @Test
    fun pairingTimeoutCancelsOldRouteDeliveryBeforeStartingReplacement() = runBlocking {
        val scheduler = AdvancingScheduler(now = 1_000)
        val broker = mockk<FileV4TunnelBroker>()
        val allocations = listOf(
            allocation("a1c2d3e4-f5a6-4b7c-8d9e-0f1a2b3c4d5e", 121_000),
            allocation("b2c3d4e5-f6a7-4b8c-9d0e-1f2a3b4c5d6e", 151_000),
        )
        coEvery { broker.isAvailable() } returns true
        coEvery { broker.allocateClient(PEER_ID) } returnsMany allocations
        allocations.forEach { allocation ->
            coEvery { broker.connect(allocation) } coAnswers { awaitCancellation() }
            coEvery { broker.cancel(allocation.tunnelId) } returns Unit
        }
        val session = readySession()
        val firstDelivery = CompletableDeferred<FileV4DeliveryOutcome>()
        var sends = 0
        var current = true
        var replacementStartedAt = Long.MAX_VALUE
        val plane = dataPlane(scheduler, broker)

        val outcome = plane.receive(
            session,
            hooks(
                isCurrent = { current },
                sendRoute = { _, _, _ ->
                    sends++
                    if (sends == 1) {
                        firstDelivery
                    } else {
                        assertTrue(firstDelivery.isCancelled)
                        replacementStartedAt = scheduler.nowMillis()
                        current = false
                        CompletableDeferred(FileV4DeliveryOutcome.DeadlineExceeded)
                    }
                },
            ),
        )

        assertEquals(FileV4ReceiveOutcome.Stopped, outcome)
        assertEquals(2, sends)
        assertTrue(firstDelivery.isCancelled)
        assertEquals(31_250L, replacementStartedAt)
        coVerify(exactly = 1) { broker.cancel(allocations[0].tunnelId) }
    }

    @Test
    fun supersededRouteCancelsUnpairedTunnelAndStopsWaitingForItsReceipt() = runBlocking {
        val scheduler = AdvancingScheduler(now = 1_000)
        val broker = mockk<FileV4TunnelBroker>()
        val allocation = TunnelAllocation(
            tunnelId = TUNNEL_ID,
            nodeUrl = "wss://node.example/tunnel/v1",
            ticket = "ticket",
            receivedAtMonotonicMillis = 1_000,
            ticketDeadlineMillis = 2_000,
            exchangeDeadlineMillis = 1_150,
            requestId = UUID.randomUUID().toString(),
        )
        coEvery { broker.isAvailable() } returns true
        coEvery { broker.allocateClient(PEER_ID) } returns allocation
        coEvery { broker.connect(allocation) } coAnswers { awaitCancellation() }
        coEvery { broker.cancel(TUNNEL_ID) } returns Unit
        val session = readySession()
        var current = true
        var observedAttempt = 0
        var observedDeadline = 0L
        val plane = dataPlane(scheduler, broker)

        val outcome = plane.receive(
            session,
            hooks(
                isCurrent = { current },
                sendRoute = { tunnelId, attempt, deadline ->
                    assertEquals(TUNNEL_ID, tunnelId)
                    observedAttempt = attempt
                    observedDeadline = deadline
                    current = false
                    CompletableDeferred(FileV4DeliveryOutcome.DeadlineExceeded)
                },
            ),
        )

        assertEquals(FileV4ReceiveOutcome.Stopped, outcome)
        assertEquals(1, observedAttempt)
        assertEquals(1_150L, observedDeadline)
        coVerify(exactly = 1) { broker.cancel(TUNNEL_ID) }
    }

    @Test
    fun offsetClocksPairWithoutCancellingAndUseSchedulerRouteDeadline() = runBlocking {
        val now = 1_733_000_000_000L
        val clock = mockk<com.colink.android.network.tunnel.TunnelClock>()
        every { clock.monotonicTimeMillis() } returns 10_000L
        val allocation = allocation(TUNNEL_ID, 130_000).copy(
            receivedAtMonotonicMillis = clock.monotonicTimeMillis(),
        )
        val scheduler = object : FileV4ControlScheduler {
            override fun nowMillis() = now
            override suspend fun delay(millis: Long) = Unit
            override suspend fun <T> await(value: Deferred<T>, timeoutMillis: Long): T? {
                assertEquals(30_000L, timeoutMillis)
                return kotlinx.coroutines.withTimeout(5_000) { value.await() }
            }
        }
        val broker = mockk<FileV4TunnelBroker>()
        val socket = mockk<com.colink.android.network.tunnel.TunnelSocket>(relaxed = true)
        coEvery { broker.isAvailable() } returns true
        coEvery { broker.allocateClient(PEER_ID) } returns allocation
        coEvery { broker.connect(allocation) } returns socket
        val http = mockk<FileV4HttpClient>()
        var current = true
        coEvery { http.fetchManifest(any(), any(), any(), any(), any()) } answers {
            current = false
            throw IOException("stop after successful pairing")
        }

        val outcome = dataPlane(scheduler, broker, httpClient = http).receive(
            readySession(nowMillis = now),
            hooks(isCurrent = { current }, sendRoute = { _, _, deadline ->
                assertEquals(now + 120_000, deadline)
                CompletableDeferred(FileV4DeliveryOutcome.Acknowledged)
            }),
        )

        assertEquals(FileV4ReceiveOutcome.Stopped, outcome)
        coVerify(exactly = 1) { http.fetchManifest(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { broker.cancel(any()) }
    }

    @Test
    fun offsetClocksStillExpireAtExchangeDeadline() = runBlocking {
        val now = 1_733_000_000_000L
        val clock = mockk<com.colink.android.network.tunnel.TunnelClock>()
        every { clock.monotonicTimeMillis() } returns 10_000L
        val allocation = allocation(TUNNEL_ID, 10_150).copy(
            receivedAtMonotonicMillis = clock.monotonicTimeMillis(),
        )
        val scheduler = AdvancingScheduler(now)
        val broker = mockk<FileV4TunnelBroker>()
        coEvery { broker.isAvailable() } returns true
        coEvery { broker.allocateClient(PEER_ID) } returns allocation
        coEvery { broker.connect(allocation) } coAnswers { awaitCancellation() }
        coEvery { broker.cancel(TUNNEL_ID) } returns Unit
        var current = true
        val delivery = CompletableDeferred<FileV4DeliveryOutcome>()

        val outcome = dataPlane(scheduler, broker).receive(
            readySession(nowMillis = now),
            hooks(isCurrent = { current }, sendRoute = { _, _, deadline ->
                assertEquals(now + 150, deadline)
                current = false
                delivery
            }),
        )

        assertEquals(FileV4ReceiveOutcome.Stopped, outcome)
        assertEquals(now + 150, scheduler.nowMillis())
        assertTrue(delivery.isCancelled)
        coVerify(exactly = 1) { broker.cancel(TUNNEL_ID) }
    }

    private fun allocation(tunnelId: String, exchangeDeadlineMillis: Long) = TunnelAllocation(
        tunnelId = tunnelId,
        nodeUrl = "wss://node.example/tunnel/v1",
        ticket = "ticket",
        receivedAtMonotonicMillis = 1_000,
        ticketDeadlineMillis = exchangeDeadlineMillis,
        exchangeDeadlineMillis = exchangeDeadlineMillis,
        requestId = UUID.randomUUID().toString(),
    )

    private fun dataPlane(
        scheduler: FileV4ControlScheduler,
        broker: FileV4TunnelBroker,
        lanRuntimeState: LanRuntimeState = LanRuntimeState(),
        httpClient: FileV4HttpClient = mockk(),
        storageFactory: FileV4StorageFactory = mockk(),
        faultManager: DeveloperFaultManager? = null,
    ) = FileV4ReceiverDataPlane(
        scheduler = scheduler,
        lanRuntimeState = lanRuntimeState,
        httpClient = httpClient,
        tunnelBroker = broker,
        storageFactory = storageFactory,
        developerFaultManager = faultManager,
    )

    private fun readySession(
        routes: List<String> = listOf("tunnel"),
        totalBytes: Long = 1,
        nowMillis: Long = 0,
    ): FileV4IncomingSession {
        val sessionId = UUID.randomUUID().toString()
        val machine = FileV4ReceiverSessionMachine(sessionId, PEER_ID, offeredAtMillis = nowMillis).apply {
            accept()
            ready(routes, nowMillis)
        }
        return FileV4IncomingSession(
            peerDeviceId = PEER_ID,
            machine = machine,
            summary = FileV4Summary(
                topLevelCount = 1,
                topLevel = listOf(FileV4TopLevel("payload.bin", "file", totalBytes)),
                fileCount = 1,
                dirCount = 0,
                totalBytes = totalBytes,
                skippedCount = 0,
            ),
            correlationId = null,
            token = "token",
            fingerprint = "sha256:${"00".repeat(32)}",
        )
    }

    private fun hooks(
        isCurrent: () -> Boolean = { true },
        sendRoute: suspend (String, Int, Long) -> Deferred<FileV4DeliveryOutcome> = { _, _, _ ->
            error("route should not be sent")
        },
    ) = FileV4ReceiveHooks(
        isCurrent = isCurrent,
        onStatus = { _, _ -> },
        onProgress = {},
        onPublicationStarting = {},
        sendTunnelRoute = sendRoute,
    )

    private fun requestIdConflict() = TunnelException.Server(
        kind = TunnelServerError.REQUEST_ID_CONFLICT,
        code = 7008,
        httpStatus = 409,
        serverMessage = "request id conflict",
    )

    private fun tunnelUnavailable() = TunnelException.Server(
        kind = TunnelServerError.TUNNEL_UNAVAILABLE,
        code = 7001,
        httpStatus = 503,
        serverMessage = "tunnel unavailable",
    )

    private fun quotaExceeded() = TunnelException.Server(
        kind = TunnelServerError.TUNNEL_QUOTA_EXCEEDED,
        code = 7007,
        httpStatus = 429,
        serverMessage = "tunnel quota exceeded",
    )

    private class AdvancingScheduler(private var now: Long = 0) : FileV4ControlScheduler {
        val delays = mutableListOf<Long>()

        override fun nowMillis(): Long = now

        override suspend fun <T> await(value: Deferred<T>, timeoutMillis: Long): T? {
            now += timeoutMillis
            return null
        }

        override suspend fun delay(millis: Long) {
            delays += millis
            now += millis
        }
    }

    private companion object {
        const val PEER_ID = "770e8400-e29b-41d4-a716-446655440002"
        const val TUNNEL_ID = "a1c2d3e4-f5a6-4b7c-8d9e-0f1a2b3c4d5e"
    }
}
