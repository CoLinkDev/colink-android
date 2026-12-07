package com.colink.android.developer

import com.colink.android.data.local.datastore.SettingsDataStore
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DeveloperModeManagerTest {
    private fun manager(): DeveloperModeManager {
        val settings = mockk<SettingsDataStore>(relaxed = true)
        every { settings.developerModeEnabled } returns flowOf(true)
        return DeveloperModeManager(settings)
    }

    @Test
    fun disablingDeveloperModeResetsRoutesFaultsAndRecording() {
        val settings = mockk<SettingsDataStore>(relaxed = true)
        every { settings.developerModeEnabled } returns flowOf(true)
        val faults = DeveloperFaultManager()
        val manager = DeveloperModeManager(settings, faults)
        manager.setGlobalMessageRoute(MessageRouteOverride.LanOnly)
        manager.setGlobalFileRoute(FileV4RouteOverride.TunnelOnly)
        faults.setDataCut(DataCutFault(threshold = 1, armed = true))
        faults.setTunnelRest(TunnelRestFault(remaining = 2))
        faults.setBandwidthKbps(DataRouteTarget.Lan, 64)

        manager.setEnabled(false)

        assertEquals(MessageRouteOverride.Auto, manager.messageRoute("phone"))
        assertEquals(FileV4RouteOverride.Auto, manager.fileRoute("phone"))
        assertEquals(DeveloperFaultState(), faults.state.value)
        assertFalse(faults.state.value.lanDataCut.armed)
        coVerify(timeout = 2_000, atLeast = 1) { settings.disableDeveloperBehavior() }
        coVerify(timeout = 2_000, exactly = 1) { settings.setDeveloperModeEnabled(false) }
    }

    @Test
    fun perDeviceRouteOverridesGlobalRoute() {
        val manager = manager()
        manager.setGlobalMessageRoute(MessageRouteOverride.RelayOnly)
        manager.setMessageRoute("phone", "Phone", MessageRouteOverride.LanOnly)
        manager.setGlobalFileRoute(FileV4RouteOverride.LanOnly)
        manager.setFileRoute("phone", "Phone", FileV4RouteOverride.TunnelOnly)

        assertEquals(MessageRouteOverride.LanOnly, manager.messageRoute("phone"))
        assertEquals(MessageRouteOverride.RelayOnly, manager.messageRoute("tablet"))
        assertEquals(FileV4RouteOverride.TunnelOnly, manager.fileRoute("phone"))
        assertEquals(FileV4RouteOverride.LanOnly, manager.fileRoute("tablet"))
    }

    @Test
    fun explicitAutomaticPolicyOverridesGlobalAndRemainsVisibleUntilCleared() {
        val manager = manager()
        manager.setGlobalMessageRoute(MessageRouteOverride.RelayOnly)
        manager.setGlobalFileRoute(FileV4RouteOverride.TunnelOnly)
        manager.setMessageRoute("phone", "Phone", MessageRouteOverride.Auto)
        manager.setFileRoute("phone", "Phone", FileV4RouteOverride.Auto)

        assertEquals(MessageRouteOverride.Auto, manager.messageRoute("phone"))
        assertEquals(FileV4RouteOverride.Auto, manager.fileRoute("phone"))
        assertEquals(4, manager.activeItems.value.size)
        assertEquals(listOf("Phone", "Phone"), manager.activeItems.value.mapNotNull { it.deviceName })
        manager.setMessageRoute("phone", "Phone", null)
        manager.setFileRoute("phone", "Phone", null)
        assertEquals(MessageRouteOverride.RelayOnly, manager.messageRoute("phone"))
        assertEquals(FileV4RouteOverride.TunnelOnly, manager.fileRoute("phone"))
        assertEquals(2, manager.activeItems.value.size)
    }

    @Test
    fun senderAdvertisesOnlyAllowedRoutes() {
        assertEquals(
            listOf("lan"),
            availableFileV4Routes(FileV4RouteOverride.LanOnly, lanAvailable = true, tunnelAvailable = true),
        )
        assertEquals(
            listOf("tunnel"),
            availableFileV4Routes(FileV4RouteOverride.TunnelOnly, lanAvailable = true, tunnelAvailable = true),
        )
        assertEquals(
            emptyList<String>(),
            availableFileV4Routes(FileV4RouteOverride.LanOnly, lanAvailable = false, tunnelAvailable = true),
        )
    }

    @Test
    fun inheritAndResetRestoreAutomaticRouting() {
        val manager = manager()
        manager.setGlobalMessageRoute(MessageRouteOverride.RelayOnly)
        manager.setMessageRoute("phone", "Phone", MessageRouteOverride.LanOnly)
        manager.setMessageRoute("phone", "Phone", null)
        assertEquals(MessageRouteOverride.RelayOnly, manager.messageRoute("phone"))

        manager.resetAll()

        assertEquals(MessageRouteOverride.Auto, manager.messageRoute("phone"))
        assertEquals(FileV4RouteOverride.Auto, manager.fileRoute("phone"))
        assertEquals(emptyList<DeveloperActiveItem>(), manager.activeItems.value)
    }
}
