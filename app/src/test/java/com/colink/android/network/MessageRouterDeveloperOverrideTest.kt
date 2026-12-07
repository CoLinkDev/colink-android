package com.colink.android.network

import android.content.Context
import com.colink.android.data.local.datastore.SettingsDataStore
import com.colink.android.developer.DeveloperModeManager
import com.colink.android.developer.MessageRouteOverride
import com.colink.android.network.message.BusinessEnvelope
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class MessageRouterDeveloperOverrideTest {
    private val settings = mockk<SettingsDataStore>(relaxed = true) {
        every { developerModeEnabled } returns flowOf(true)
    }
    private val manager = DeveloperModeManager(settings)
    private val router = MessageRouter(mockk<Context>(relaxed = true), manager)
    private val business = BusinessEnvelope("test.v1", kotlinx.serialization.json.JsonObject(emptyMap()))

    @Test
    fun injectedLanSendErrorRunsExistingRelayFallbackAndCountsOnce() = runTest {
        val faults = com.colink.android.developer.DeveloperFaultManager()
        faults.setSendFailure(true, com.colink.android.developer.EnvelopeSendFault("test.", 1))
        var relayCalls = 0
        val result = router.send("phone", business,
            sendLan = { runCatching { check(!faults.failSend(true, business.type)) { "LAN peer connection failed" }; "lan" } },
            sendCloud = { relayCalls++; Result.success("relay") })
        assertEquals("relay", result.getOrThrow())
        assertEquals(1, relayCalls)
        assertEquals(1, faults.state.value.lanSend.fired)
        assertEquals(0, faults.state.value.lanSend.remaining)
    }

    @Test
    fun lanOnlyNeverCallsRelay() = runTest {
        manager.setGlobalMessageRoute(MessageRouteOverride.LanOnly)
        var relayCalls = 0

        val result = router.send(
            targetDeviceId = "phone",
            business = business,
            sendLan = { Result.success("lan") },
            sendCloud = { relayCalls++; Result.success("relay") },
        )

        assertEquals("lan", result.getOrThrow())
        assertEquals(0, relayCalls)
    }

    @Test
    fun relayOnlyNeverCallsLan() = runTest {
        manager.setGlobalMessageRoute(MessageRouteOverride.RelayOnly)
        var lanCalls = 0

        val result = router.send(
            targetDeviceId = "phone",
            business = business,
            sendLan = { lanCalls++; Result.success("lan") },
            sendCloud = { Result.success("relay") },
        )

        assertEquals("relay", result.getOrThrow())
        assertEquals(0, lanCalls)
    }
}
