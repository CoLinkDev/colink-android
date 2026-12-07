package com.colink.android.network.filev4

import android.content.Context
import android.content.ContentResolver
import android.net.Uri
import com.colink.android.R
import com.colink.android.developer.DeveloperModeManager
import com.colink.android.developer.FileV4RouteOverride
import com.colink.android.domain.repository.DeviceRepository
import com.colink.android.domain.repository.FileTransferRepository
import com.colink.android.network.ConnectionManager
import com.colink.android.network.lan.LanEndpoint
import com.colink.android.network.lan.LanRuntimeState
import com.colink.android.ui.transfers.TransfersViewModel
import androidx.lifecycle.viewModelScope
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FileV4SelectionTest {
    @Test
    fun tunnelOnlyWithLanReachableDoesNotSendLegacyOffer() = verifySelection(
        FileV4RouteOverride.TunnelOnly, lan = true, tunnel = false,
        expected = FileV4Selection.RouteUnavailable,
    )

    @Test
    fun lanOnlyWithTunnelAvailableDoesNotSendLegacyOffer() = verifySelection(
        FileV4RouteOverride.LanOnly, lan = false, tunnel = true,
        expected = FileV4Selection.RouteUnavailable,
    )

    @Test
    fun autoWithoutRoutesStillUsesLegacyForSingleFile() = verifySelection(
        FileV4RouteOverride.Auto, lan = false, tunnel = false,
        expected = FileV4Selection.Legacy,
    )

    @Test
    fun oldPeerStillUsesLegacyUnderTunnelOnly() = verifySelection(
        FileV4RouteOverride.TunnelOnly, lan = true, tunnel = false,
        expected = FileV4Selection.Legacy, version = "1.18.0",
    )

    @Test
    fun availableForcedTunnelUsesV4() = verifySelection(
        FileV4RouteOverride.TunnelOnly, lan = true, tunnel = true,
        expected = FileV4Selection.V4,
    )

    @Test
    fun availableForcedLanUsesV4() = verifySelection(
        FileV4RouteOverride.LanOnly, lan = true, tunnel = false,
        expected = FileV4Selection.V4,
    )

    private fun verifySelection(
        route: FileV4RouteOverride,
        lan: Boolean,
        tunnel: Boolean,
        expected: FileV4Selection,
        version: String = "1.19.0",
    ) = runBlocking {
        val context = mockk<Context>(relaxed = true)
        every { context.getString(R.string.file_v4_route_unavailable) } returns "localized route unavailable"
        val developer = mockk<DeveloperModeManager>()
        every { developer.fileRoute(PEER) } returns route
        val broker = mockk<FileV4TunnelBroker>()
        coEvery { broker.isAvailable() } returns tunnel
        val lanState = LanRuntimeState().apply {
            if (lan) {
                updateDiscovery(PEER, LanEndpoint("127.0.0.1", 8443), "peer", "desktop")
                updateMemberState(PEER, "alive")
            }
        }
        val coordinator = FileV4Coordinator(
            context, Json, mockk(), mockk(), SystemFileV4ControlScheduler,
            mockk(), lanState, mockk(), FileV4DataRegistry(), broker,
            mockk(), mockk(), mockk(), developer,
        )
        coordinator.attach(
            send = { _, _, _, _ -> error("selection must not send an offer") },
            version = { version },
            offerPolicy = { _, _, _, _ -> FileV4IncomingOfferPolicy() },
        )
        assertEquals(expected, coordinator.selectTransfer(PEER))
        if (expected == FileV4Selection.RouteUnavailable) {
            assertEquals(
                "localized route unavailable",
                coordinator.offerFiles(PEER, emptyList()).exceptionOrNull()?.message,
            )
        }

        // Exercise the actual UI send branch as well as the coordinator's decision.
        val manager = mockk<ConnectionManager>()
        coEvery { manager.selectFileTransfer(PEER) } coAnswers { coordinator.selectTransfer(PEER) }
        coEvery { manager.sendFileV4(PEER, any(), any()) } returns Result.failure(IllegalStateException("v4 selected"))
        coEvery { manager.beginOutgoingTransfer(any(), PEER, any()) } returns Result.failure(IllegalStateException("legacy selected"))
        val repository = mockk<FileTransferRepository>()
        every { repository.transfers } returns MutableStateFlow(emptyList())
        val devices = mockk<DeviceRepository>()
        every { devices.devices } returns MutableStateFlow(emptyList())
        coEvery { devices.localDeviceIdentity() } returns null
        coEvery { devices.ensureLocalDeviceIdentity() } returns Result.failure(IllegalStateException("no identity"))
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val model = TransfersViewModel(context, repository, devices, manager)
        try {
            model.sendBatch(mockk<ContentResolver>(), PEER, listOf(mockk<Uri>()))
            val message = withTimeout(5_000) { model.uiState.first { it.message != null }.message }
            assertEquals(
                when (expected) {
                    FileV4Selection.V4 -> "v4 selected"
                    FileV4Selection.Legacy -> "legacy selected"
                    FileV4Selection.RouteUnavailable -> "localized route unavailable"
                },
                message,
            )
            coVerify(exactly = if (expected == FileV4Selection.Legacy) 1 else 0) {
                manager.beginOutgoingTransfer(any(), any(), any())
            }
            coVerify(exactly = if (expected == FileV4Selection.V4) 1 else 0) {
                manager.sendFileV4(any(), any(), any())
            }
            coVerify(exactly = 0) { manager.sendFileOffer(any(), any(), any()) }
        } finally {
            model.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    private companion object {
        const val PEER = "770e8400-e29b-41d4-a716-446655440002"
    }
}
