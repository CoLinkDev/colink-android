package com.colink.android.network.filev4

import android.content.Context
import com.colink.android.data.local.datastore.SettingsDataStore
import com.colink.android.domain.model.FileTransfer
import com.colink.android.domain.repository.FileTransferRepository
import com.colink.android.network.lan.LanEndpoint
import com.colink.android.network.lan.LanRuntimeState
import com.colink.android.network.lan.LanWebSocketServer
import com.colink.android.network.message.BusinessEnvelope
import com.colink.android.network.tunnel.TunnelAllocation
import com.colink.android.network.tunnel.TunnelNodeConnector
import com.colink.android.notification.CoLinkNotifier
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient

/** Runs both opt-in interop roles through the production coordinator and receiver data plane. */
internal class FileV4CoordinatorInteropHarness(
    private val env: InteropEnvironment,
) {
    suspend fun run(sender: Boolean) {
        val fixtures = env.fixtures()
        val registry = FileV4DataRegistry()
        if (sender && env.faults == "cut-once") {
            registry.configureNextOneShotCut("big.bin", INTEROP_CUT_BYTES)
        }
        val dataServer = if (sender) InteropDataServer(registry) else null
        if (dataServer != null) writeEndpoint(env.bus, dataServer.port)

        val destination = File(env.work, "dst").apply { deleteRecursively(); mkdirs() }
        val observedRoutes = Collections.synchronizedList(mutableListOf<String>())
        val repository = InteropTransferRepository { transferredBytes ->
            if (sender && transferredBytes > 0 && "tunnel" !in observedRoutes && "lan" !in observedRoutes) {
                observedRoutes += "lan"
            }
        }
        val scheduler = SystemFileV4ControlScheduler
        val transferStore = FileV4TransferStore(repository, scheduler)
        val lanRuntimeState = LanRuntimeState()
        configureLanState(lanRuntimeState, sender)
        val tunnelBroker = tunnelBroker(fixtures)
        val storageFactory = storageFactory(destination)
        val receiverDataPlane = FileV4ReceiverDataPlane(
            scheduler,
            lanRuntimeState,
            FileV4HttpClient(OkHttpClient()),
            tunnelBroker,
            storageFactory,
        )
        val lanServer = mockk<LanWebSocketServer>()
        every { lanServer.isRunning() } returns (sender && env.scenario != "tunnel")
        every { lanServer.currentPort() } returns dataServer?.port
        every { lanServer.startFileV4Endpoint() } returns dataServer?.port
        every { lanServer.currentTlsFingerprint() } returns dataServer?.identity?.fingerprintSha256?.let { "sha256:$it" }
        val sessionIdFactory = FileV4SessionIdFactory {
            fixtures.firstOrNull()?.sessionId ?: UUID.randomUUID().toString()
        }
        val coordinator = FileV4Coordinator(
            context = mockk<Context>(relaxed = true),
            json = FileV4InteropTest.json,
            settingsDataStore = mockk<SettingsDataStore>(relaxed = true),
            transferStore = transferStore,
            controlScheduler = scheduler,
            sessionIdFactory = sessionIdFactory,
            lanRuntimeState = lanRuntimeState,
            lanServer = lanServer,
            dataRegistry = registry,
            tunnelBroker = tunnelBroker,
            receiverDataPlane = receiverDataPlane,
            notifier = mockk<CoLinkNotifier>(relaxed = true),
            storageFactory = storageFactory,
        )
        val bus = CoordinatorDirectoryBusinessBus(env)
        coordinator.attach(
            send = { deviceId, business, correlationId, _ ->
                check(deviceId == env.peer) { "unexpected control peer $deviceId" }
                bus.send(business, correlationId)
            },
            version = { "1.19.0" },
            offerPolicy = { _, _, _, _ -> FileV4IncomingOfferPolicy(autoAccept = true) },
        )

        val scope = CoroutineScope(currentCoroutineContext())
        val controlJob = scope.launch {
            while (currentCoroutineContext().isActive) {
                val message = bus.receive()
                if (message.type == FILE_V4_ROUTE && "tunnel" !in observedRoutes) observedRoutes += "tunnel"
                launch {
                    coordinator.handle(
                        env.peer,
                        message.correlationId,
                        BusinessEnvelope(message.type, message.payload),
                    )
                }
            }
        }
        try {
            val transfer = if (sender) {
                val sourceRoot = File(env.work, "src").apply { deleteRecursively(); mkdirs() }
                generateStandardTree(sourceRoot)
                val sources = listOf(File(sourceRoot, "Tree"), File(sourceRoot, "big.bin"))
                val sessionId = coordinator.offerFiles(env.peer, sources).getOrThrow()
                repository.awaitTerminal(sessionId)
            } else {
                repository.awaitTerminal()
            }
            check(transfer.status == "completed") {
                "production coordinator ended ${transfer.status}: ${transfer.error}"
            }
            if (!sender) {
                repository.routeHistory.forEach { route ->
                    if (route !in observedRoutes) observedRoutes += route
                }
                verifyStandardTree(destination)
            }
            val files = if (sender) {
                val sourceRoot = File(env.work, "src")
                sourceRoot.walkTopDown().count(File::isFile)
            } else {
                destination.walkTopDown().count(File::isFile)
            }
            val bytes = if (sender) {
                File(env.work, "src").walkTopDown().filter(File::isFile).sumOf(File::length)
            } else {
                destination.walkTopDown().filter(File::isFile).sumOf(File::length)
            }
            println(
                "FILEV4 INTEROP OK role=${env.role} scenario=${env.scenario} faults=${env.faults} " +
                    "route=${observedRoutes.distinct().joinToString(",")} files=$files bytes=$bytes",
            )
        } finally {
            controlJob.cancel()
            registry.unregister(repository.sessionId.orEmpty())
            dataServer?.close()
        }
    }

    private suspend fun configureLanState(state: LanRuntimeState, sender: Boolean) {
        val endpoint = when {
            env.scenario == "tunnel" -> null
            sender -> InteropEndpoint("127.0.0.1", 1)
            env.scenario == "lan-fail" -> InteropEndpoint("127.0.0.1", 1)
            else -> waitForEndpoint(env.bus)
        }
        if (endpoint != null) {
            state.updateDiscovery(env.peer, LanEndpoint(endpoint.host, endpoint.port), "peer", "desktop")
            state.updateMemberState(env.peer, "alive")
        }
    }

    private fun tunnelBroker(fixtures: List<FileV4InteropFixture>): FileV4TunnelBroker {
        val broker = mockk<FileV4TunnelBroker>()
        val nextAllocation = AtomicInteger(0)
        val connector = TunnelNodeConnector(OkHttpClient())
        coEvery { broker.isAvailable() } returns fixtures.isNotEmpty()
        coEvery { broker.allocateClient(env.peer) } answers {
            val fixture = fixtures.getOrNull(nextAllocation.getAndIncrement())
                ?: error("No fresh tunnel fixture remains")
            val device = requireNotNull(fixture.devices[env.device])
            TunnelAllocation(
                tunnelId = fixture.tunnelId,
                nodeUrl = fixture.nodeUrl,
                ticket = device.ticket,
                receivedAtMonotonicMillis = 10_000,
                ticketDeadlineMillis = 130_000,
                exchangeDeadlineMillis = 130_000,
                requestId = UUID.randomUUID().toString(),
            )
        }
        coEvery { broker.connect(any<TunnelAllocation>()) } coAnswers {
            val allocation = firstArg<TunnelAllocation>()
            connector.connect(allocation)
        }
        coEvery { broker.cancel(any()) } returns Unit
        coEvery { broker.connectServer(any()) } coAnswers {
            val tunnelId = firstArg<String>()
            val fixture = fixtures.single { it.tunnelId == tunnelId }
            val device = requireNotNull(fixture.devices[env.device])
            connector.connect(fixture.nodeUrl, device.ticket)
        }
        return broker
    }

    private fun storageFactory(destination: File): FileV4StorageFactory {
        val factory = mockk<FileV4StorageFactory>()
        every { factory.hasSpace(any(), any()) } returns true
        every { factory.create(any()) } answers { FileV4DownloadsStorage(destination) }
        every { factory.authorizedTarget(any()) } returns null
        every { factory.revalidateForPublication(any()) } returns Unit
        return factory
    }
}

private class InteropTransferRepository(
    private val onProgress: (Long) -> Unit,
) : FileTransferRepository {
    private val records = ConcurrentHashMap<String, FileTransfer>()
    private val state = MutableStateFlow<List<FileTransfer>>(emptyList())
    override val transfers: Flow<List<FileTransfer>> = state
    val routeHistory = Collections.synchronizedList(mutableListOf<String>())
    @Volatile var sessionId: String? = null
        private set

    override suspend fun save(transfer: FileTransfer) {
        sessionId = transfer.sessionId
        records[transfer.sessionId] = transfer
        if (transfer.route in setOf("lan", "tunnel") && transfer.route !in routeHistory) {
            routeHistory += transfer.route
        }
        state.value = records.values.sortedBy(FileTransfer::createdAt)
    }

    override suspend fun updateActiveProgress(
        sessionId: String,
        transferredBytes: Long,
        updatedAt: Long,
    ): Boolean {
        val current = records[sessionId] ?: return false
        records[sessionId] = current.copy(transferredBytes = transferredBytes, updatedAt = updatedAt)
        state.value = records.values.sortedBy(FileTransfer::createdAt)
        onProgress(transferredBytes)
        return true
    }

    override suspend fun updateActiveState(
        sessionId: String,
        status: String,
        route: String?,
        updatedAt: Long,
    ): Boolean {
        val current = records[sessionId] ?: return false
        if (current.status !in setOf("offered", "accepted", "connecting", "sending", "receiving", "verifying")) return false
        save(current.copy(status = status, route = route ?: current.route, updatedAt = updatedAt))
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
        val current = records[sessionId] ?: return false
        save(
            current.copy(
                status = status,
                route = route ?: current.route,
                error = error ?: current.error,
                localUri = localUri ?: current.localUri,
                transferredBytes = maxOf(current.transferredBytes, transferredBytes ?: 0),
                updatedAt = updatedAt,
            ),
        )
        return true
    }

    override suspend fun get(sessionId: String): FileTransfer? = records[sessionId]

    override suspend fun clearFinished() = Unit

    override suspend fun failUnfinished(reason: String) = Unit

    suspend fun awaitTerminal(expectedSessionId: String? = null): FileTransfer {
        repeat(4_800) {
            val transfer = if (expectedSessionId != null) {
                records[expectedSessionId]
            } else {
                records.values.singleOrNull()
            }
            if (transfer?.status in setOf("completed", "failed", "cancelled", "rejected")) {
                return requireNotNull(transfer)
            }
            delay(25)
        }
        error("production coordinator did not reach a terminal transfer state")
    }
}

private class CoordinatorDirectoryBusinessBus(
    private val env: InteropEnvironment,
) {
    private val inbox = File(env.bus, env.device).apply { mkdirs() }
    private val outbox = File(env.bus, env.peer).apply { mkdirs() }
    private val firstTransmissions = hashSetOf<String>()

    fun send(business: BusinessEnvelope, correlationId: String?): Result<String> {
        val message = CoordinatorInteropMessage(business.type, business.payload, correlationId)
        val reliableId = if (business.type == FILE_V4_RECEIPT) {
            null
        } else {
            business.payload.jsonObject["messageId"]?.jsonPrimitive?.content
        }
        write(message, reliableId)
        return Result.success(UUID.randomUUID().toString())
    }

    suspend fun receive(): CoordinatorInteropMessage {
        while (true) {
            val message = poll()
            if (message != null) return message
            delay(25)
        }
    }

    private fun poll(): CoordinatorInteropMessage? {
        val file = inbox.listFiles()?.filter { it.extension == "json" }?.minByOrNull(File::getName) ?: return null
        return try {
            FileV4InteropTest.json.decodeFromString<CoordinatorInteropMessage>(file.readText())
        } finally {
            file.delete()
        }
    }

    private fun write(message: CoordinatorInteropMessage, reliableId: String?) {
        if (env.faults == "lossy" && reliableId != null && firstTransmissions.add(reliableId)) return
        val copies = if (env.faults == "lossy") 2 else 1
        repeat(copies) {
            val name = "%019d-%s.json".format(System.nanoTime(), UUID.randomUUID())
            val target = File(outbox, name)
            val temporary = File(outbox, ".$name.tmp")
            temporary.writeText(FileV4InteropTest.json.encodeToString(message))
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
    }
}

@Serializable
private data class CoordinatorInteropMessage(
    val type: String,
    val payload: JsonElement,
    val correlationId: String? = null,
)
