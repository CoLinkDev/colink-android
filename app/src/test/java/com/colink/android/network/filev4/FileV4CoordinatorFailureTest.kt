package com.colink.android.network.filev4

import android.content.Context
import com.colink.android.data.local.datastore.SettingsDataStore
import com.colink.android.domain.model.FileTransfer
import com.colink.android.domain.repository.FileTransferRepository
import com.colink.android.network.lan.LanEndpoint
import com.colink.android.network.lan.LanRuntimeState
import com.colink.android.network.lan.LanWebSocketServer
import com.colink.android.network.message.BusinessEnvelope
import com.colink.android.network.tunnel.TunnelException
import com.colink.android.notification.CoLinkNotifier
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.nio.file.Files
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileV4CoordinatorFailureTest {
    @Test
    fun routeSelectionFailureSendsResultAndTerminates() = runBlocking {
        assertReceiverFailureTerminates(FailureStage.RouteSelection)
    }

    @Test
    fun tunnelOpenFailureSendsResultAndTerminates() = runBlocking {
        assertReceiverFailureTerminates(FailureStage.TunnelOpen)
    }

    @Test
    fun manifestFailureSendsResultAndTerminates() = runBlocking {
        assertReceiverFailureTerminates(FailureStage.Manifest)
    }

    @Test
    fun downloadFailurePublishesPartialResultAndTerminates() = runBlocking {
        assertReceiverFailureTerminates(FailureStage.Download)
    }

    @Test
    fun publicationFailureSendsResultAndTerminates() = runBlocking {
        assertReceiverFailureTerminates(FailureStage.Publication)
    }

    @Test
    fun progressIsBestEffortPeerBoundAndCappedWithoutReceipts() = runBlocking {
        assertSenderProgress(lanAvailable = true)
    }

    @Test
    fun senderWithoutLanAdvertisesOnlyTunnelWithPersistentFingerprint() = runBlocking {
        assertSenderProgress(lanAvailable = false)
    }

    private suspend fun assertSenderProgress(lanAvailable: Boolean) {
        val peerDeviceId = UUID.randomUUID().toString()
        val otherDeviceId = UUID.randomUUID().toString()
        val repository = FailureTransferRepository()
        val scheduler = SystemFileV4ControlScheduler
        val lanRuntimeState = LanRuntimeState().apply {
            updateDiscovery(peerDeviceId, LanEndpoint("127.0.0.1", 1), "peer", "desktop")
            updateMemberState(peerDeviceId, "alive")
        }
        val lanServer = mockk<LanWebSocketServer>()
        every { lanServer.startFileV4Endpoint() } returns 1
        every { lanServer.currentTlsFingerprint() } returns "sha256:${"00".repeat(32)}"
        every { lanServer.isRunning() } returns lanAvailable
        every { lanServer.currentPort() } returns null
        val tunnelBroker = mockk<FileV4TunnelBroker>()
        coEvery { tunnelBroker.isAvailable() } returns !lanAvailable
        val sent = Collections.synchronizedList(mutableListOf<BusinessEnvelope>())
        val dataRegistry = FileV4DataRegistry()
        val coordinator = FileV4Coordinator(
            context = mockk(relaxed = true),
            json = json,
            settingsDataStore = mockk(relaxed = true),
            transferStore = FileV4TransferStore(repository, scheduler),
            controlScheduler = scheduler,
            sessionIdFactory = FileV4SessionIdFactory { UUID.randomUUID().toString() },
            lanRuntimeState = lanRuntimeState,
            lanServer = lanServer,
            dataRegistry = dataRegistry,
            tunnelBroker = tunnelBroker,
            receiverDataPlane = mockk(relaxed = true),
            notifier = mockk(relaxed = true),
            storageFactory = mockk(relaxed = true),
        )
        coordinator.attach(
            send = { _, business, _, _ ->
                sent += business
                if (isFileV4Reliable(business.type)) {
                    val payload = business.payload.jsonObject
                    coordinator.handle(
                        peerDeviceId,
                        null,
                        BusinessEnvelope(
                            FILE_V4_RECEIPT,
                            json.encodeToJsonElement(
                                FileV4ReceiptPayload.serializer(),
                                FileV4ReceiptPayload(
                                    requireNotNull(payload["sessionId"]?.jsonPrimitive?.content),
                                    requireNotNull(payload["messageId"]?.jsonPrimitive?.content),
                                ),
                            ),
                        ),
                    )
                }
                Result.success("control")
            },
            version = { "1.19.0" },
            offerPolicy = { _, _, _, _ -> FileV4IncomingOfferPolicy() },
        )

        val unknownId = UUID.randomUUID().toString()
        coordinator.handle(peerDeviceId, null, envelope(FILE_V4_PROGRESS, FileV4ProgressPayload(unknownId, 1)))
        assertTrue(sent.isEmpty())

        val root = Files.createTempDirectory("file-v4-progress-control").toFile()
        try {
            val source = root.resolve("payload.bin").apply { writeText("payload") }
            val sessionId = coordinator.offerFiles(peerDeviceId, listOf(source)).getOrThrow()
            coordinator.handle(
                peerDeviceId,
                null,
                envelope(FILE_V4_ACCEPT, FileV4AcceptPayload(sessionId, UUID.randomUUID().toString(), "token")),
            )
            withTimeout(5_000) {
                while (repository.get(sessionId)?.status != "sending" || sent.none { it.type == FILE_V4_READY }) delay(10)
            }
            val ready = json.decodeFromJsonElement(FileV4ReadyPayload.serializer(), sent.first { it.type == FILE_V4_READY }.payload)
            assertEquals(listOf(if (lanAvailable) "lan" else "tunnel"), ready.routes)
            assertEquals("sha256:${"00".repeat(32)}", ready.certFingerprint)
            delay(25)
            val sentBeforeProgress = sent.size
            val dataSession = requireNotNull(dataRegistry.authorize(sessionId, "token"))

            dataSession.reportProgress(1)
            dataSession.reportProgress(1)
            dataSession.reportProgress(1)
            withTimeout(5_000) {
                while (repository.activeStateUpdates < 2) delay(10)
            }
            assertEquals(2, repository.activeStateUpdates)

            coordinator.handle(otherDeviceId, null, envelope(FILE_V4_PROGRESS, FileV4ProgressPayload(sessionId, 5)))
            assertEquals(0L, repository.get(sessionId)?.transferredBytes)
            coordinator.handle(peerDeviceId, null, envelope(FILE_V4_PROGRESS, FileV4ProgressPayload(sessionId, 99)))
            assertEquals(7L, repository.get(sessionId)?.transferredBytes)
            coordinator.handle(peerDeviceId, null, envelope(FILE_V4_PROGRESS, FileV4ProgressPayload(sessionId, 3)))
            assertEquals(7L, repository.get(sessionId)?.transferredBytes)
            assertEquals(sentBeforeProgress, sent.size)

            if (!lanAvailable) {
                java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { endpoint ->
                    endpoint.soTimeout = 5_000
                    every { lanServer.startFileV4Endpoint() } returns endpoint.localPort
                    val tunnel = mockk<com.colink.android.network.tunnel.TunnelSocket>(relaxed = true)
                    every { tunnel.getInputStream() } returns java.io.ByteArrayInputStream(byteArrayOf(1, 2, 3))
                    every { tunnel.getOutputStream() } returns java.io.ByteArrayOutputStream()
                    coEvery { tunnelBroker.connectServer(any()) } returns tunnel
                    coordinator.handle(peerDeviceId, null, BusinessEnvelope(FILE_V4_ROUTE,
                        json.encodeToJsonElement(FileV4RoutePayload.serializer(), FileV4RoutePayload(
                            sessionId, UUID.randomUUID().toString(), "tunnel", UUID.randomUUID().toString(), 1,
                        )),
                    ))
                    endpoint.accept().use { connection ->
                        connection.soTimeout = 5_000
                        org.junit.Assert.assertArrayEquals(byteArrayOf(1, 2, 3), connection.getInputStream().readBytes())
                    }
                    io.mockk.verify(exactly = 0) { lanServer.currentPort() }
                }
            }

            val result = FileV4ResultPayload(
                sessionId,
                UUID.randomUUID().toString(),
                "success",
                counts = FileV4ResultCounts(1, 0, 1, 0, 0),
                failures = emptyList(),
                failuresTruncated = false,
            )
            coordinator.handle(peerDeviceId, null, envelope(FILE_V4_RESULT, result))
            dataSession.reportProgress(1)
            delay(50)
            assertEquals("completed", repository.get(sessionId)?.status)
            assertEquals(if (lanAvailable) 2 else 3, repository.activeStateUpdates)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun unexpectedSenderControlFailureSendsCancelAndTerminates() = runBlocking {
        val peerDeviceId = UUID.randomUUID().toString()
        val repository = FailureTransferRepository()
        val scheduler = SystemFileV4ControlScheduler
        val lanRuntimeState = LanRuntimeState().apply {
            updateDiscovery(peerDeviceId, LanEndpoint("127.0.0.1", 1), "peer", "desktop")
            updateMemberState(peerDeviceId, "alive")
        }
        val lanServer = mockk<LanWebSocketServer>()
        every { lanServer.startFileV4Endpoint() } returns 1
        every { lanServer.currentTlsFingerprint() } throws IllegalStateException("sender route selection crashed")
        val tunnelBroker = mockk<FileV4TunnelBroker>()
        coEvery { tunnelBroker.isAvailable() } returns false
        val storageFactory = mockk<FileV4StorageFactory>(relaxed = true)
        val coordinator = FileV4Coordinator(
            context = mockk<Context>(relaxed = true),
            json = json,
            settingsDataStore = mockk<SettingsDataStore>(relaxed = true),
            transferStore = FileV4TransferStore(repository, scheduler),
            controlScheduler = scheduler,
            sessionIdFactory = FileV4SessionIdFactory { UUID.randomUUID().toString() },
            lanRuntimeState = lanRuntimeState,
            lanServer = lanServer,
            dataRegistry = FileV4DataRegistry(),
            tunnelBroker = tunnelBroker,
            receiverDataPlane = mockk(relaxed = true),
            notifier = mockk(relaxed = true),
            storageFactory = storageFactory,
        )
        val cancel = CompletableDeferred<FileV4CancelPayload>()
        lateinit var attachedCoordinator: FileV4Coordinator
        attachedCoordinator = coordinator
        coordinator.attach(
            send = { deviceId, business, _, _ ->
                check(deviceId == peerDeviceId)
                if (business.type != FILE_V4_RECEIPT && business.type != FILE_V4_PROGRESS) {
                    val payload = business.payload.jsonObject
                    attachedCoordinator.handle(
                        peerDeviceId,
                        null,
                        BusinessEnvelope(
                            FILE_V4_RECEIPT,
                            json.encodeToJsonElement(
                                FileV4ReceiptPayload.serializer(),
                                FileV4ReceiptPayload(
                                    requireNotNull(payload["sessionId"]?.jsonPrimitive?.content),
                                    requireNotNull(payload["messageId"]?.jsonPrimitive?.content),
                                ),
                            ),
                        ),
                    )
                    if (business.type == FILE_V4_CANCEL) {
                        cancel.complete(json.decodeFromJsonElement(FileV4CancelPayload.serializer(), business.payload))
                    }
                }
                Result.success("control")
            },
            version = { "1.19.0" },
            offerPolicy = { _, _, _, _ -> FileV4IncomingOfferPolicy() },
        )

        val root = Files.createTempDirectory("file-v4-sender-failure").toFile()
        try {
            val source = root.resolve("payload.bin").apply { writeText("payload") }
            val sessionId = coordinator.offerFiles(peerDeviceId, listOf(source)).getOrThrow()
            coordinator.handle(
                peerDeviceId,
                null,
                envelope(
                    FILE_V4_ACCEPT,
                    FileV4AcceptPayload(sessionId, UUID.randomUUID().toString(), "token"),
                ),
            )

            val terminalCancel = withTimeout(5_000) { cancel.await() }
            withTimeout(5_000) {
                while (coordinator.owns(sessionId)) delay(10)
            }
            assertEquals("colink:transfer.generic.v1", terminalCancel.reason)
            assertEquals("cancelled", repository.get(sessionId)?.status)
            assertTrue(repository.get(sessionId)?.error == "colink:transfer.generic.v1")
            assertFalse(coordinator.owns(sessionId))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun publishedResultSurvivesReceiptDeadline() = runBlocking {
        for (success in listOf(true, false)) assertFinalResult(success, unknownSession = false)
    }

    @Test
    fun publishedResultSurvivesUnknownSession() = runBlocking {
        for (success in listOf(true, false)) assertFinalResult(success, unknownSession = true)
    }

    private suspend fun assertFinalResult(success: Boolean, unknownSession: Boolean) {
        val peer = UUID.randomUUID().toString()
        val sessionId = UUID.randomUUID().toString()
        val repository = FailureTransferRepository()
        val scheduler = object : FileV4ControlScheduler {
            private val now = java.util.concurrent.atomic.AtomicLong(0)
            override fun nowMillis(): Long = now.get()
            override suspend fun delay(millis: Long) = kotlinx.coroutines.delay(millis)
            override suspend fun <T> await(value: kotlinx.coroutines.Deferred<T>, timeoutMillis: Long): T? {
                if (value.isCompleted) return value.await()
                now.addAndGet(timeoutMillis)
                return null
            }
        }
        val notifier = mockk<CoLinkNotifier>(relaxed = true)
        val storageFactory = mockk<FileV4StorageFactory>(relaxed = true)
        every { storageFactory.hasSpace(any(), any()) } returns true
        val dataPlane = mockk<FileV4ReceiverDataPlane>()
        val published = java.io.File("published.bin")
        coEvery { dataPlane.receive(any(), any()) } answers {
            val session = firstArg<FileV4IncomingSession>()
            session.machine.beginPublishing()
            session.machine.beginFinalizing()
            FileV4ReceiveOutcome.Published(
                FileV4Publication(
                    if (success) "success" else "partial", listOf(published),
                    FileV4ResultCounts(2, 0, if (success) 2 else 1, if (success) 0 else 1, 0),
                    if (success) emptyList() else listOf(FileV4Failure(1, "colink:transfer.checksum_mismatch.v1")),
                    false, if (success) 3 else 2,
                ),
                interruptedReason = null,
                message = null,
            )
        }
        val coordinator = FileV4Coordinator(
            mockk(relaxed = true), json, mockk(relaxed = true), FileV4TransferStore(repository, scheduler),
            scheduler, FileV4SessionIdFactory { UUID.randomUUID().toString() }, LanRuntimeState(),
            mockk(relaxed = true), FileV4DataRegistry(), mockk(relaxed = true), dataPlane, notifier, storageFactory,
        )
        val sent = Collections.synchronizedList(mutableListOf<BusinessEnvelope>())
        var persisted: FileTransfer? = null
        coordinator.attach(
            send = { _, business, _, _ ->
                sent += business
                if (isFileV4Reliable(business.type)) {
                    val payload = business.payload.jsonObject
                    val isResult = business.type == FILE_V4_RESULT
                    if (isResult && persisted == null) persisted = repository.get(sessionId)
                    if (!isResult || unknownSession) {
                        coordinator.handle(peer, null, BusinessEnvelope(FILE_V4_RECEIPT,
                            json.encodeToJsonElement(FileV4ReceiptPayload.serializer(), FileV4ReceiptPayload(
                                sessionId, requireNotNull(payload["messageId"]?.jsonPrimitive?.content),
                                true.takeIf { isResult && unknownSession },
                            )),
                        ))
                    }
                }
                Result.success("control")
            },
            version = { "1.19.0" },
            offerPolicy = { _, _, _, _ -> FileV4IncomingOfferPolicy(autoAccept = true) },
        )
        val summary = FileV4Summary(2, listOf(FileV4TopLevel("a", "file", 2), FileV4TopLevel("b", "file", 1)), 2, 0, 3, 0)
        coordinator.handle(peer, null, envelope(FILE_V4_OFFER, FileV4OfferPayload(sessionId, UUID.randomUUID().toString(), summary)))
        withTimeout(5_000) { while (sent.none { it.type == FILE_V4_ACCEPT }) delay(10) }
        coordinator.handle(peer, null, envelope(FILE_V4_READY,
            FileV4ReadyPayload(sessionId, UUID.randomUUID().toString(), "sha256:${"00".repeat(32)}", listOf("lan"))))
        withTimeout(5_000) { while (coordinator.owns(sessionId)) delay(10) }
        io.mockk.coVerify(timeout = 5_000, exactly = 1) { notifier.notifyEvent(any(), any(), deviceId = peer) }
        val after = requireNotNull(repository.get(sessionId))
        assertEquals(if (success) "completed" else "failed", after.status)
        assertEquals(persisted, after)
        assertEquals(published.toURI().toString(), after.localUri)
        assertEquals(if (success) 3L else 2L, after.transferredBytes)
        assertTrue(sent.none { it.type == FILE_V4_CANCEL })
    }

    private suspend fun assertReceiverFailureTerminates(stage: FailureStage) {
        val peerDeviceId = UUID.randomUUID().toString()
        val sessionId = UUID.randomUUID().toString()
        val summary = FileV4Summary(
            topLevelCount = 1,
            topLevel = listOf(FileV4TopLevel("payload.bin", "file", 3)),
            fileCount = 1,
            dirCount = 0,
            totalBytes = 3,
            skippedCount = 0,
        )
        val manifest = FileV4Manifest(
            listOf(FileV4ManifestEntry("payload.bin", "file", 3, 1, "none:none")),
        )
        val repository = FailureTransferRepository()
        val scheduler = SystemFileV4ControlScheduler
        val transferStore = FileV4TransferStore(repository, scheduler)
        val lanRuntimeState = LanRuntimeState()
        if (stage !in setOf(FailureStage.RouteSelection, FailureStage.TunnelOpen)) {
            lanRuntimeState.updateDiscovery(peerDeviceId, LanEndpoint("127.0.0.1", 1), "peer", "desktop")
            lanRuntimeState.updateMemberState(peerDeviceId, "alive")
        }

        val httpClient = mockk<FileV4HttpClient>()
        val tunnelBroker = mockk<FileV4TunnelBroker>()
        val storageFactory = mockk<FileV4StorageFactory>()
        val storage = mockk<FileV4DownloadsStorage>()
        val staging = mockk<FileV4StagingSession>(relaxed = true)
        val client = OkHttpClient()

        every { httpClient.directClient(any()) } returns client
        coEvery { tunnelBroker.isAvailable() } answers {
            when (stage) {
                FailureStage.RouteSelection -> throw IllegalStateException("route selection crashed")
                FailureStage.TunnelOpen -> true
                else -> false
            }
        }
        coEvery { tunnelBroker.allocateClient(any()) } throws TunnelException.InvalidResponse("tunnel open crashed")
        coEvery { httpClient.fetchManifest(any(), any(), any(), any(), any()) } answers {
            if (stage == FailureStage.Manifest) throw FileV4ManifestException("manifest crashed")
            manifest
        }
        every { storageFactory.hasSpace(any(), any()) } returns true
        every { storageFactory.create(any()) } returns storage
        every { storageFactory.authorizedTarget(any()) } returns null
        every { storageFactory.revalidateForPublication(any()) } returns Unit
        every { storage.createSession(any(), any(), any()) } returns staging
        every { staging.manifest } returns manifest
        every { staging.publish() } answers {
            if (stage == FailureStage.Publication) throw IOException("publication crashed")
            FileV4Publication(
                outcome = "partial",
                published = emptyList(),
                counts = FileV4ResultCounts(1, 0, 0, 1, 0),
                failures = listOf(FileV4Failure(0, "colink:transfer.route_failed.v1")),
                failuresTruncated = false,
                succeededBytes = 0,
            )
        }
        coEvery { httpClient.download(any(), any(), any(), any(), any(), any(), any()) } answers {
            if (stage == FailureStage.Download) {
                lanRuntimeState.removeDiscovery(peerDeviceId)
                throw IOException("download crashed")
            }
        }

        val receiverDataPlane = FileV4ReceiverDataPlane(
            scheduler,
            lanRuntimeState,
            httpClient,
            tunnelBroker,
            storageFactory,
        )
        val lanServer = mockk<LanWebSocketServer>(relaxed = true)
        val coordinator = FileV4Coordinator(
            context = mockk<Context>(relaxed = true),
            json = json,
            settingsDataStore = mockk<SettingsDataStore>(relaxed = true),
            transferStore = transferStore,
            controlScheduler = scheduler,
            sessionIdFactory = FileV4SessionIdFactory { UUID.randomUUID().toString() },
            lanRuntimeState = lanRuntimeState,
            lanServer = lanServer,
            dataRegistry = FileV4DataRegistry(),
            tunnelBroker = tunnelBroker,
            receiverDataPlane = receiverDataPlane,
            notifier = mockk<CoLinkNotifier>(relaxed = true),
            storageFactory = storageFactory,
        )
        val sent = Collections.synchronizedList(mutableListOf<BusinessEnvelope>())
        val result = CompletableDeferred<FileV4ResultPayload>()
        coordinator.attach(
            send = { deviceId, business, _, _ ->
                check(deviceId == peerDeviceId)
                sent += business
                if (business.type != FILE_V4_RECEIPT && business.type != FILE_V4_PROGRESS) {
                    val payload = business.payload.jsonObject
                    val receipt = FileV4ReceiptPayload(
                        sessionId = requireNotNull(payload["sessionId"]?.jsonPrimitive?.content),
                        messageId = requireNotNull(payload["messageId"]?.jsonPrimitive?.content),
                    )
                    coordinator.handle(
                        peerDeviceId,
                        null,
                        BusinessEnvelope(
                            FILE_V4_RECEIPT,
                            json.encodeToJsonElement(FileV4ReceiptPayload.serializer(), receipt),
                        ),
                    )
                    if (business.type == FILE_V4_RESULT) {
                        result.complete(json.decodeFromJsonElement(FileV4ResultPayload.serializer(), business.payload))
                    }
                }
                Result.success("control")
            },
            version = { "1.19.0" },
            offerPolicy = { _, _, _, _ -> FileV4IncomingOfferPolicy(autoAccept = true) },
        )

        coordinator.handle(
            peerDeviceId,
            null,
            envelope(FILE_V4_OFFER, FileV4OfferPayload(sessionId, UUID.randomUUID().toString(), summary)),
        )
        withTimeout(5_000) {
            while (sent.none { it.type == FILE_V4_ACCEPT }) delay(10)
        }
        val routes = if (stage in setOf(FailureStage.RouteSelection, FailureStage.TunnelOpen)) {
            listOf("tunnel")
        } else {
            listOf("lan")
        }
        coordinator.handle(
            peerDeviceId,
            null,
            envelope(
                FILE_V4_READY,
                FileV4ReadyPayload(sessionId, UUID.randomUUID().toString(), "sha256:${"00".repeat(32)}", routes),
            ),
        )

        val terminalResult = withTimeout(10_000) { result.await() }
        withTimeout(5_000) {
            while (coordinator.owns(sessionId)) delay(10)
        }
        val transfer = requireNotNull(repository.get(sessionId))
        assertFalse("$stage left a live session", coordinator.owns(sessionId))
        assertEquals("$stage did not persist a terminal transfer", "failed", transfer.status)
        assertEquals(expectedOutcome(stage), terminalResult.outcome)
        assertEquals(expectedReason(stage), terminalResult.reason)
    }

    private fun envelope(type: String, payload: FileV4AcceptPayload): BusinessEnvelope =
        BusinessEnvelope(type, json.encodeToJsonElement(FileV4AcceptPayload.serializer(), payload))

    private fun envelope(type: String, payload: FileV4OfferPayload): BusinessEnvelope =
        BusinessEnvelope(type, json.encodeToJsonElement(FileV4OfferPayload.serializer(), payload))

    private fun envelope(type: String, payload: FileV4ProgressPayload): BusinessEnvelope =
        BusinessEnvelope(type, json.encodeToJsonElement(FileV4ProgressPayload.serializer(), payload))

    private fun envelope(type: String, payload: FileV4ResultPayload): BusinessEnvelope =
        BusinessEnvelope(type, json.encodeToJsonElement(FileV4ResultPayload.serializer(), payload))

    private fun envelope(type: String, payload: FileV4ReadyPayload): BusinessEnvelope =
        BusinessEnvelope(type, json.encodeToJsonElement(FileV4ReadyPayload.serializer(), payload))

    private fun expectedOutcome(stage: FailureStage): String =
        if (stage == FailureStage.Download) "partial" else "failed"

    private fun expectedReason(stage: FailureStage): String = when (stage) {
        FailureStage.RouteSelection, FailureStage.Publication -> "colink:transfer.generic.v1"
        FailureStage.TunnelOpen, FailureStage.Download -> "colink:transfer.route_failed.v1"
        FailureStage.Manifest -> "colink:transfer.manifest_invalid.v1"
    }

    private enum class FailureStage {
        RouteSelection,
        TunnelOpen,
        Manifest,
        Download,
        Publication,
    }

    private class FailureTransferRepository : FileTransferRepository {
        private val records = mutableMapOf<String, FileTransfer>()
        private val state = MutableStateFlow<List<FileTransfer>>(emptyList())
        override val transfers: Flow<List<FileTransfer>> = state

        override suspend fun save(transfer: FileTransfer) {
            records[transfer.sessionId] = transfer
            state.value = records.values.toList()
        }

        override suspend fun updateActiveProgress(
            sessionId: String,
            transferredBytes: Long,
            updatedAt: Long,
        ): Boolean {
            val transfer = records[sessionId] ?: return false
            save(transfer.copy(transferredBytes = transferredBytes, updatedAt = updatedAt))
            return true
        }

        var activeStateUpdates = 0
            private set

        override suspend fun updateActiveState(
            sessionId: String,
            status: String,
            route: String?,
            updatedAt: Long,
        ): Boolean {
            val transfer = records[sessionId] ?: return false
            if (transfer.status !in setOf("offered", "accepted", "connecting", "sending", "receiving", "verifying")) return false
            activeStateUpdates++
            save(transfer.copy(status = status, route = route ?: transfer.route, updatedAt = updatedAt))
            return true
        }

        override suspend fun updateState(
            sessionId: String,
            status: String,
            route: String?,
            error: String?,
            localUri: String?,
            transferredBytes: Long?,
            updatedAt: Long,
        ): Boolean {
            val transfer = records[sessionId] ?: return false
            save(
                transfer.copy(
                    status = status,
                    route = route ?: transfer.route,
                    error = error ?: transfer.error,
                    localUri = localUri ?: transfer.localUri,
                    transferredBytes = maxOf(transfer.transferredBytes, transferredBytes ?: 0),
                    updatedAt = updatedAt,
                ),
            )
            return true
        }

        override suspend fun get(sessionId: String): FileTransfer? = records[sessionId]
        override suspend fun clearFinished() = Unit
        override suspend fun failUnfinished(reason: String) = Unit
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}
