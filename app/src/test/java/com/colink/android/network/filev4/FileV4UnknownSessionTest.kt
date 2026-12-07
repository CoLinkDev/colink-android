package com.colink.android.network.filev4

import android.content.Context
import android.content.res.Resources
import com.colink.android.R
import com.colink.android.util.LocaleHelper
import com.colink.android.domain.model.FileTransfer
import com.colink.android.domain.repository.FileTransferRepository
import com.colink.android.network.lan.LanEndpoint
import com.colink.android.network.lan.LanRuntimeState
import com.colink.android.network.message.BusinessEnvelope
import com.colink.android.notification.CoLinkNotifier
import io.mockk.Called
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import java.nio.file.Files
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileV4UnknownSessionTest {
    @Test
    fun incomingOfferNotificationUsesFormattedTitleFromLocalizedResources() = runBlocking {
        val context = mockk<Context>()
        val localizedContext = mockk<Context>()
        val resources = mockk<Resources>()
        every { localizedContext.resources } returns resources
        every { resources.getQuantityString(R.plurals.transfer_file_count, 3, 3) } returns "3 个文件"
        every { resources.getQuantityString(R.plurals.transfer_folder_count, 1, 1) } returns "1 个文件夹"
        every { resources.getString(R.string.transfer_names_separator) } returns "、"
        every { resources.getString(R.string.transfer_title_names, "3 个文件 · 1 个文件夹", "a.txt、photos") } returns
            "3 个文件 · 1 个文件夹（a.txt、photos）"
        mockkObject(LocaleHelper)
        every { LocaleHelper.localized(context) } returns localizedContext
        try {
            Harness(context).use { fixture ->
                val summary = FileV4Summary(
                    2, listOf(FileV4TopLevel("a.txt", "file", 1), FileV4TopLevel("photos", "dir", 6)),
                    3, 1, 7, 0,
                )
                val id = fixture.receiveOffer(summary)
                coVerify(exactly = 1) {
                    fixture.notifier.notifyFileOffer(id, fixture.peer, fixture.peer, "3 个文件 · 1 个文件夹（a.txt、photos）")
                }
                verify(exactly = 1) { LocaleHelper.localized(context) }
                verify(exactly = 0) { context.resources }
            }
        } finally {
            unmockkObject(LocaleHelper)
        }
    }
    @Test
    fun terminalSenderCancelReceiptPreservesRecordWithoutExtraSideEffects() = runBlocking {
        for (reason in listOf(
            "colink:transfer.peer_unreachable.v1",
            "colink:transfer.route_failed.v1",
            "colink:transfer.user_cancelled.v1",
        )) {
            Harness().use { fixture ->
                val id = fixture.offer()
                var before: FileTransfer? = null
                var writesBefore = 0
                fixture.beforeReceipt = { business ->
                    if (business.type == FILE_V4_CANCEL) {
                        before = fixture.records[id]
                        writesBefore = fixture.writes.get()
                        true
                    } else false
                }

                fixture.coordinator.cancel(id, reason).getOrThrow()
                // A duplicate arriving after removal must also remain a no-op.
                fixture.receipt(fixture.sent.last(), unknown = true)

                assertEquals("cancelled", before?.status)
                assertEquals(reason, before?.error)
                assertEquals(before, fixture.records[id])
                assertEquals(writesBefore, fixture.writes.get())
                assertFalse(fixture.coordinator.owns(id))
                assertEquals(listOf(FILE_V4_OFFER, FILE_V4_CANCEL), fixture.sent.map { it.type })
                verify(exactly = 1) { fixture.registry.unregister(id) }
                coVerify(exactly = 0) { fixture.broker.cancel(any()) }
                verify { fixture.notifier wasNot Called }
            }
        }
    }

    @Test
    fun terminalReceiverRejectionReceiptPreservesRecordWithoutExtraSideEffects() = runBlocking {
        Harness().use { fixture ->
            val id = fixture.receiveOffer()
            var before: FileTransfer? = null
            var writesBefore = 0
            fixture.beforeReceipt = { business ->
                if (business.type == FILE_V4_REJECT) {
                    before = fixture.records[id]
                    writesBefore = fixture.writes.get()
                    true
                } else false
            }

            fixture.coordinator.reject(id).getOrThrow()

            assertEquals("rejected", before?.status)
            assertEquals("colink:transfer.user_rejected.v1", before?.error)
            assertEquals(before, fixture.records[id])
            assertEquals(writesBefore, fixture.writes.get())
            assertFalse(fixture.coordinator.owns(id))
            assertEquals(listOf(FILE_V4_RECEIPT, FILE_V4_REJECT), fixture.sent.map { it.type })
            verify(exactly = 1) { fixture.notifier.cancelFileOffer(id) }
            verify(exactly = 0) { fixture.notifier.cancelFileTransferProgress(any()) }
            coVerify(exactly = 0) { fixture.notifier.notifyEvent(any(), any(), any()) }
            coVerify(exactly = 0) { fixture.broker.cancel(any()) }
            verify { fixture.registry wasNot Called }
        }
    }

    @Test
    fun activeSenderUnknownSessionStillEndsAsInterrupted() = runBlocking {
        Harness().use { fixture ->
            fixture.beforeReceipt = { it.type == FILE_V4_OFFER }
            val result = fixture.coordinator.offerFiles(fixture.peer, listOf(fixture.file))
            assertEquals("colink:transfer.interrupted.v1", (result.exceptionOrNull() as FileV4DeliveryException).reason)
            val record = fixture.records.values.single()
            assertEquals("failed", record.status)
            assertEquals("colink:transfer.interrupted.v1", record.error)
            assertFalse(fixture.coordinator.owns(record.sessionId))
            assertEquals(listOf(FILE_V4_OFFER), fixture.sent.map { it.type })
        }
    }

    @Test
    fun activeReceiverUnknownSessionStillEndsAsInterrupted() = runBlocking {
        Harness().use { fixture ->
            val id = fixture.receiveOffer()
            fixture.beforeReceipt = { it.type == FILE_V4_ACCEPT }
            val result = fixture.coordinator.accept(id)
            assertEquals("colink:transfer.interrupted.v1", (result.exceptionOrNull() as FileV4DeliveryException).reason)
            assertEquals("failed", fixture.records[id]?.status)
            assertEquals("colink:transfer.interrupted.v1", fixture.records[id]?.error)
            assertFalse(fixture.coordinator.owns(id))
            assertEquals(listOf(FILE_V4_RECEIPT, FILE_V4_ACCEPT), fixture.sent.map { it.type })
        }
    }

    @Test
    fun failedReceiverResultRemainsFinalWhenReceiptIsUnknown() = runBlocking {
        Harness().use { fixture ->
            val id = fixture.receiveOffer()
            fixture.coordinator.accept(id).getOrThrow()
            val reason = "colink:transfer.route_failed.v1"
            coEvery { fixture.dataPlane.receive(any(), any()) } returns FileV4ReceiveOutcome.Failed(reason, "No route")
            var before: FileTransfer? = null
            var writesBefore = 0
            fixture.beforeReceipt = { business ->
                if (business.type == FILE_V4_RESULT) {
                    before = fixture.records[id]
                    writesBefore = fixture.writes.get()
                    true
                } else false
            }
            fixture.coordinator.handle(fixture.peer, null, BusinessEnvelope(FILE_V4_READY,
                fixture.json.encodeToJsonElement(FileV4ReadyPayload.serializer(), FileV4ReadyPayload(
                    id, UUID.randomUUID().toString(), "sha256:${"00".repeat(32)}", listOf("tunnel"),
                )),
            ))
            withTimeout(5_000) {
                while (fixture.coordinator.owns(id)) kotlinx.coroutines.delay(10)
            }

            assertEquals("failed", before?.status)
            assertEquals(reason, before?.error)
            assertEquals(before, fixture.records[id])
            assertEquals(writesBefore, fixture.writes.get())
            assertEquals(1, fixture.sent.count { it.type == FILE_V4_RESULT })
            assertTrue(fixture.sent.none { it.type == FILE_V4_CANCEL })
            coVerify(exactly = 0) { fixture.broker.cancel(any()) }
        }
    }

    @Test
    fun lateTunnelRouteReceiptDoesNotChangeAnyTerminalStateOrRunCleanup() = runBlocking {
        for (state in listOf(FileV4State.Failed, FileV4State.Cancelled, FileV4State.Rejected, FileV4State.Completed)) {
            Harness().use { fixture ->
                val id = fixture.receiveOffer()
                fixture.coordinator.accept(id).getOrThrow()
                lateinit var session: FileV4IncomingSession
                val staging = mockk<FileV4StagingSession>(relaxed = true)
                val observed = CompletableDeferred<Result<FileV4DeliveryOutcome>>()
                coEvery { fixture.dataPlane.receive(any(), any()) } coAnswers {
                    session = firstArg()
                    session.staging = staging
                    val hooks = secondArg<FileV4ReceiveHooks>()
                    observed.complete(runCatching {
                        hooks.sendTunnelRoute(UUID.randomUUID().toString(), 1, System.currentTimeMillis() + 120_000).await()
                    })
                    FileV4ReceiveOutcome.Stopped
                }
                var before: FileTransfer? = null
                var snapshot: FileV4SessionSnapshot? = null
                var writesBefore = 0
                fixture.beforeReceipt = { business ->
                    if (business.type == FILE_V4_ROUTE) {
                        // The route is in flight when another path terminates the session.
                        when (state) {
                            FileV4State.Failed -> session.machine.fail("colink:transfer.route_failed.v1")
                            FileV4State.Cancelled -> session.machine.cancel("colink:transfer.user_cancelled.v1")
                            FileV4State.Rejected -> session.machine.reject("colink:transfer.user_rejected.v1")
                            FileV4State.Completed -> {
                                session.machine.beginPublishing()
                                session.machine.beginFinalizing()
                                session.machine.complete()
                            }
                            else -> error("expected a terminal state")
                        }
                        fixture.store.update(id, state.name.lowercase(), error = session.machine.snapshot.terminalReason)
                        before = fixture.records[id]
                        snapshot = session.machine.snapshot
                        writesBefore = fixture.writes.get()
                        true
                    } else false
                }
                fixture.coordinator.handle(fixture.peer, null, BusinessEnvelope(FILE_V4_READY,
                    fixture.json.encodeToJsonElement(FileV4ReadyPayload.serializer(), FileV4ReadyPayload(
                        id, UUID.randomUUID().toString(), "sha256:${"00".repeat(32)}", listOf("tunnel"),
                    )),
                ))

                withTimeout(5_000) { observed.await() }.getOrThrow()

                assertEquals(snapshot, session.machine.snapshot)
                assertEquals(before, fixture.records[id])
                assertEquals(writesBefore, fixture.writes.get())
                // Cleanup belongs to the original terminal path, not this stale receipt.
                assertTrue(fixture.coordinator.owns(id))
                verify { staging wasNot Called }
                verify { fixture.registry wasNot Called }
                verify(exactly = 0) { fixture.notifier.cancelFileTransferProgress(any()) }
                coVerify(exactly = 0) { fixture.broker.cancel(any()) }
                coVerify(exactly = 0) { fixture.notifier.notifyEvent(any(), any(), any()) }
                verify(exactly = 1) { fixture.notifier.cancelFileOffer(id) }
                assertEquals(1, fixture.sent.count { it.type == FILE_V4_ROUTE })
                assertTrue(fixture.sent.none { it.type == FILE_V4_CANCEL || it.type == FILE_V4_RESULT })
                session.progressPublisher?.stop()
            }
        }
    }

    private class Harness(context: Context = mockk(relaxed = true)) : AutoCloseable {
        val json = Json
        val peer = UUID.randomUUID().toString()
        private val root = Files.createTempDirectory("file-v4-unknown-session").toFile()
        val file = root.resolve("payload.bin").apply { writeText("payload") }
        val records = ConcurrentHashMap<String, FileTransfer>()
        val writes = AtomicInteger()
        private val repository = mockk<FileTransferRepository>()
        val store = FileV4TransferStore(repository, SystemFileV4ControlScheduler)
        val registry = mockk<FileV4DataRegistry>(relaxed = true)
        val notifier = mockk<CoLinkNotifier>(relaxed = true)
        val broker = mockk<FileV4TunnelBroker>(relaxed = true)
        val dataPlane = mockk<FileV4ReceiverDataPlane>()
        val sent = Collections.synchronizedList(mutableListOf<BusinessEnvelope>())
        var beforeReceipt: suspend (BusinessEnvelope) -> Boolean = { false }
        val coordinator: FileV4Coordinator

        init {
            coEvery { repository.save(any()) } answers {
                val record = firstArg<FileTransfer>()
                records[record.sessionId] = record
                writes.incrementAndGet()
                Unit
            }
            coEvery { repository.get(any()) } answers { records[firstArg<String>()] }
            coEvery { repository.updateState(any(), any(), any(), any(), any(), any(), any()) } answers {
                val id = firstArg<String>()
                val record = records[id] ?: return@answers false
                records[id] = record.copy(
                    status = arg(1), route = arg<String?>(2) ?: record.route,
                    error = arg<String?>(3) ?: record.error, localUri = arg<String?>(4) ?: record.localUri,
                    transferredBytes = arg<Long?>(5) ?: record.transferredBytes, updatedAt = arg(6),
                )
                writes.incrementAndGet()
                true
            }
            val lan = LanRuntimeState().apply {
                updateDiscovery(peer, LanEndpoint("127.0.0.1", 8443), "peer", "desktop")
                updateMemberState(peer, "alive")
            }
            val storage = mockk<FileV4StorageFactory>(relaxed = true)
            every { storage.hasSpace(any(), any()) } returns true
            coordinator = FileV4Coordinator(
                context, json, mockk(relaxed = true), store, SystemFileV4ControlScheduler,
                FileV4SessionIdFactory { UUID.randomUUID().toString() }, lan, mockk(relaxed = true),
                registry, broker, dataPlane, notifier, storage,
            )
            coordinator.attach(
                send = { _, business, _, _ ->
                    sent += business
                    if (isFileV4Reliable(business.type)) {
                        receipt(business, beforeReceipt(business))
                    }
                    Result.success("control")
                },
                version = { "1.19.0" },
                offerPolicy = { _, _, _, _ -> FileV4IncomingOfferPolicy() },
            )
        }

        suspend fun receipt(business: BusinessEnvelope, unknown: Boolean) {
            val payload = business.payload.jsonObject
            coordinator.handle(peer, null, BusinessEnvelope(FILE_V4_RECEIPT,
                json.encodeToJsonElement(FileV4ReceiptPayload.serializer(), FileV4ReceiptPayload(
                    requireNotNull(payload["sessionId"]?.jsonPrimitive?.content),
                    requireNotNull(payload["messageId"]?.jsonPrimitive?.content),
                    true.takeIf { unknown },
                )),
            ))
        }

        suspend fun offer(): String = coordinator.offerFiles(peer, listOf(file)).getOrThrow()

        suspend fun receiveOffer(
            summary: FileV4Summary = FileV4Summary(1, listOf(FileV4TopLevel("payload.bin", "file", 7)), 1, 0, 7, 0),
        ): String {
            val id = UUID.randomUUID().toString()
            coordinator.handle(peer, null, BusinessEnvelope(FILE_V4_OFFER,
                json.encodeToJsonElement(FileV4OfferPayload.serializer(), FileV4OfferPayload(id, UUID.randomUUID().toString(), summary)),
            ))
            coVerify(timeout = 5_000, exactly = 1) { notifier.notifyFileOffer(id, any(), any(), any()) }
            return id
        }

        override fun close() {
            root.deleteRecursively()
        }
    }
}
