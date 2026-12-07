package com.colink.android.ui.transfers

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferRoutePresentationTest {
    @Test
    fun terminalStatesHidePendingRoute() {
        for (status in listOf("completed", "partial", "failed", "cancelled", "rejected", "unconfirmed")) {
            assertFalse(status, shouldShowTransferRoute("pending", status))
        }
    }

    @Test
    fun activeStatesKeepPendingRoute() {
        for (status in listOf("offered", "computing", "accepted", "connecting", "sending", "receiving", "verifying")) {
            assertTrue(status, shouldShowTransferRoute("pending", status))
        }
    }

    @Test
    fun selectedAndUnknownRoutesRemainVisibleRegardlessOfStatus() {
        for (route in listOf("lan", "cloud", "tunnel", "unknown", "")) {
            for (status in listOf("offered", "completed", "partial", "failed", "cancelled", "rejected", "unconfirmed")) {
                assertTrue("$route / $status", shouldShowTransferRoute(route, status))
            }
        }
    }
}
