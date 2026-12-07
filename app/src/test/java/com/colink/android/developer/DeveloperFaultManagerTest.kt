package com.colink.android.developer

import com.colink.android.network.tunnel.TunnelException
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeveloperFaultManagerTest {
    @Test
    fun dataCutFiresAtThresholdAsRetryableConnectionFailureAndDisarmsOnce() {
        val manager = DeveloperFaultManager()
        manager.setDataCut(
            DataCutFault(
                target = DataRouteTarget.Lan,
                trigger = DataCutTrigger.Bytes,
                threshold = 5L * 1024 * 1024,
                repeat = FaultRepeat.Once,
                armed = true,
            ),
        )

        manager.checkDataCut("lan", 5L * 1024 * 1024 - 1)
        assertThrows(IOException::class.java) {
            manager.checkDataCut("lan", 5L * 1024 * 1024)
        }
        assertFalse(manager.state.value.lanDataCut.armed)
        manager.checkDataCut("lan", 6L * 1024 * 1024)
    }

    @Test
    fun everyAttemptDataCutRemainsArmedAndFiresAgain() {
        val manager = DeveloperFaultManager()
        manager.setDataCut(
            DataCutFault(
                target = DataRouteTarget.Lan,
                trigger = DataCutTrigger.Bytes,
                threshold = 1,
                repeat = FaultRepeat.EveryAttempt,
                armed = true,
            ),
        )

        repeat(2) {
            assertThrows(IOException::class.java) { manager.checkDataCut("lan", 1) }
        }
        assertTrue(manager.state.value.lanDataCut.armed)
    }

    @Test
    fun timedDataCutDisarmsAndSignalsConnectionClosure() {
        val manager = DeveloperFaultManager()
        manager.setDataCut(
            DataCutFault(
                target = DataRouteTarget.Tunnel,
                trigger = DataCutTrigger.Seconds,
                threshold = 3,
                repeat = FaultRepeat.Once,
                armed = true,
            ),
        )

        assertEquals(3_000L, manager.timedDataCutDelayMillis("tunnel"))
        assertTrue(manager.fireTimedDataCut("tunnel"))
        assertFalse(manager.state.value.tunnelDataCut.armed)
        assertFalse(manager.fireTimedDataCut("tunnel"))
    }

    @Test
    fun tunnelErrorsUseNormalClassificationAndCountDown() {
        val manager = DeveloperFaultManager()
        manager.setTunnelRest(TunnelRestFault(error = TunnelRestFaultError.Code7001, remaining = 2))

        val retryable = manager.tunnelRestFailure(TunnelRestOperation.Allocate)
        assertTrue(requireNotNull(retryable).isRetryable)
        assertEquals(1, manager.state.value.tunnelRest.remaining)
        manager.tunnelRestFailure(TunnelRestOperation.Allocate)
        assertEquals(0, manager.state.value.tunnelRest.remaining)
        assertEquals(null, manager.tunnelRestFailure(TunnelRestOperation.Allocate))

        manager.setTunnelRest(TunnelRestFault(error = TunnelRestFaultError.Code7008, remaining = 1))
        val terminal = manager.tunnelRestFailure(TunnelRestOperation.Allocate)
        assertTrue(terminal is TunnelException.Server)
        assertFalse(requireNotNull(terminal).isRetryable)
    }

    @Test
    fun bandwidthLimiterPacesBytesAtConfiguredRate() = runTest {
        var nowNanos = 0L
        val waits = mutableListOf<Long>()
        val limiter = DeveloperBandwidthLimiter(
            limitKbps = { 1 },
            nanoTime = { nowNanos },
            sleeper = { millis ->
                waits += millis
                nowNanos += millis * 1_000_000
            },
        )

        limiter.acquire(512)
        limiter.acquire(512)
        limiter.acquire(512)

        assertEquals(listOf(500L, 500L), waits)
    }
}
