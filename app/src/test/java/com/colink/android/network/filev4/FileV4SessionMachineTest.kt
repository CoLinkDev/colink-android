package com.colink.android.network.filev4

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FileV4SessionMachineTest {
    @Test
    fun senderOwnsOfferIdleResultAndReplacementTunnelTransitions() {
        val machine = FileV4SenderSessionMachine(sessionId(), "peer", offeredAtMillis = 1_000)

        assertTrue(machine.offerExpired(60_999, 60_000).isEmpty())
        machine.peerAccepted(2_000)
        assertEquals(FileV4State.Serving, machine.snapshot.state)
        assertTrue(machine.idleExpired(61_999, 60_000).isEmpty())
        machine.activity(10_000)
        assertTrue(machine.acceptRouteAttempt("peer", 1, 10_000))
        assertTrue(!machine.acceptRouteAttempt("peer", 1, 10_001))
        assertTrue(!machine.acceptRouteAttempt("peer", 0, 10_002))
        assertTrue(machine.tunnelRoute("first", 10_001).isEmpty())
        assertTrue(machine.acceptRouteAttempt("peer", 3, 10_003))
        assertTrue(!machine.acceptRouteAttempt("peer", 2, 10_004))
        val replacement = machine.tunnelRoute("second", 10_002)
        assertEquals(FileV4SessionEffect.AbandonTunnel("first"), replacement.single())
        machine.result("success", null)
        assertEquals(FileV4State.Completed, machine.snapshot.state)
        assertTrue(machine.unknownSession().isEmpty())
    }

    @Test
    fun senderRejectsForeignRouteBeforeAdvancingHighestAttempt() {
        val machine = FileV4SenderSessionMachine(sessionId(), "peer", offeredAtMillis = 0)
        machine.peerAccepted(1)

        assertTrue(!machine.acceptRouteAttempt("attacker", 100, 2))
        assertTrue(machine.acceptRouteAttempt("peer", 1, 3))
        assertTrue(!machine.acceptRouteAttempt("peer", 1, 4))
    }

    @Test
    fun senderOfferAndIdleTimeoutsHaveExactBoundaries() {
        val offered = FileV4SenderSessionMachine(sessionId(), "peer", offeredAtMillis = 1_000)
        assertTrue(offered.offerExpired(60_999, 60_000).isEmpty())
        offered.offerExpired(61_000, 60_000)
        assertTerminal(offered.snapshot, FileV4State.Cancelled, "colink:transfer.offer_expired.v1")

        val idle = FileV4SenderSessionMachine(sessionId(), "peer", offeredAtMillis = 1_000)
        idle.peerAccepted(2_000)
        assertTrue(idle.idleExpired(61_999, 60_000).isEmpty())
        idle.idleExpired(62_000, 60_000)
        assertTerminal(idle.snapshot, FileV4State.Failed, "colink:transfer.peer_unreachable.v1")
    }

    @Test
    fun senderProgressIsMonotonicCappedAndCountsAsIdleActivity() {
        val machine = FileV4SenderSessionMachine(sessionId(), "peer", offeredAtMillis = 0)
        machine.peerAccepted(1)

        assertEquals(40L, machine.progress(40, totalBytes = 100, nowMillis = 10))
        assertEquals(null, machine.progress(20, totalBytes = 100, nowMillis = 50))
        assertEquals(100L, machine.progress(200, totalBytes = 100, nowMillis = 90))
        assertEquals(100L, machine.snapshot.transferredBytes)
        assertTrue(machine.idleExpired(149, timeoutMillis = 60).isEmpty())
        machine.idleExpired(150, timeoutMillis = 60)
        assertTerminal(machine.snapshot, FileV4State.Failed, "colink:transfer.peer_unreachable.v1")
    }

    @Test
    fun unknownSessionAndDeliveryDeadlineTerminateUnlessAlreadyTerminal() {
        val unknown = FileV4SenderSessionMachine(sessionId(), "peer", 0)
        unknown.unknownSession()
        assertTerminal(unknown.snapshot, FileV4State.Failed, "colink:transfer.interrupted.v1")
        assertTrue(unknown.deliveryDeadline().isEmpty())

        val deadline = FileV4ReceiverSessionMachine(sessionId(), "peer", 0)
        deadline.deliveryDeadline()
        assertTerminal(deadline.snapshot, FileV4State.Failed, "colink:transfer.peer_unreachable.v1")
        assertTrue(deadline.unknownSession().isEmpty())
    }

    @Test
    fun cancelIsImmediateExceptDuringPublicationOrAfterTerminal() {
        val pending = FileV4ReceiverSessionMachine(sessionId(), "peer", 0)
        pending.cancel("colink:transfer.user_cancelled.v1")
        assertTerminal(pending.snapshot, FileV4State.Cancelled, "colink:transfer.user_cancelled.v1")
        assertTrue(pending.cancel("ignored").isEmpty())

        val publishing = receiverReadyForTransfer()
        publishing.beginPublishing()
        assertEquals(
            FileV4SessionEffect.CancelIgnoredDuringPublication,
            publishing.cancel("colink:transfer.user_cancelled.v1").single(),
        )
        assertEquals(FileV4State.Publishing, publishing.snapshot.state)
    }

    @Test
    fun receiverReconsidersLanAfterFailedTunnelAttempt() {
        val machine = receiverReadyForTransfer()
        val lan = machine.selectRoute(1, lanAvailable = true, tunnelAvailable = true)
        assertStart(lan, FileV4Route.Lan, attempt = 1)
        machine.connected()
        machine.progress(10, 2)
        machine.routeFailed(FileV4Route.Lan)

        val tunnel = machine.selectRoute(3, lanAvailable = true, tunnelAvailable = true)
        assertRoute(tunnel, FileV4Route.Tunnel)
        assertEquals(2, machine.beginTunnelAttempt())
        machine.setCurrentTunnel("abandoned")
        machine.connected()
        machine.routeFailed(FileV4Route.Tunnel, "abandoned")
        val retry = machine.selectRoute(4, lanAvailable = true, tunnelAvailable = true)
        assertStart(retry, FileV4Route.Lan, attempt = 3)
        assertEquals(10, machine.snapshot.transferredBytes)
        machine.connected()
        machine.routeFailed(FileV4Route.Lan)
        val secondTunnel = machine.selectRoute(5, lanAvailable = true, tunnelAvailable = true)
        assertRoute(secondTunnel, FileV4Route.Tunnel)
        assertEquals(4, machine.beginTunnelAttempt())
        machine.setCurrentTunnel("current")
        machine.connected()

        assertTrue(machine.routeFailed(FileV4Route.Tunnel, "abandoned").isEmpty())
        assertEquals(FileV4State.Transferring, machine.snapshot.state)
        assertTrue(machine.routeFailed(FileV4Route.Tunnel, "current").isNotEmpty())
        assertEquals(FileV4State.Connecting, machine.snapshot.state)
    }

    @Test
    fun loneLanIsRetriedAfterFailureAndActiveTunnelDoesNotReselect() {
        val loneLan = receiverReadyForTransfer(routes = listOf("lan"))
        assertStart(loneLan.selectRoute(1, true, false), FileV4Route.Lan, attempt = 1)
        loneLan.routeFailed(FileV4Route.Lan)
        assertStart(loneLan.selectRoute(2, true, false), FileV4Route.Lan, attempt = 2)

        val tunnel = receiverReadyForTransfer()
        tunnel.selectRoute(1, lanAvailable = false, tunnelAvailable = true)
        tunnel.beginTunnelAttempt()
        tunnel.setCurrentTunnel("current")
        tunnel.connected()
        assertEquals(FileV4Route.Tunnel, tunnel.snapshot.route)
        assertEquals(FileV4State.Transferring, tunnel.snapshot.state)
    }

    @Test
    fun routeAttemptsAndNoProgressBudgetTerminateRecovery() {
        val attempts = receiverReadyForTransfer(maxRouteAttempts = 2)
        assertTrue(attempts.selectRoute(1, true, true) is FileV4RouteDecision.Start)
        attempts.routeFailed(FileV4Route.Lan)
        assertTrue(attempts.selectRoute(2, true, true) is FileV4RouteDecision.Start)
        assertEquals(2, attempts.beginTunnelAttempt())
        attempts.setCurrentTunnel("tunnel")
        attempts.routeFailed(FileV4Route.Tunnel, "tunnel")
        val exhausted = attempts.selectRoute(3, true, true)
        assertTrue(exhausted is FileV4RouteDecision.Exhausted)
        assertEquals(FileV4State.Connecting, attempts.snapshot.state)
        attempts.fail((exhausted as FileV4RouteDecision.Exhausted).reason)
        assertTerminal(attempts.snapshot, FileV4State.Failed, "colink:transfer.route_failed.v1")

        val stalled = receiverReadyForTransfer(noProgressBudgetMillis = 60)
        val noProgress = stalled.selectRoute(60, true, true)
        assertTrue(noProgress is FileV4RouteDecision.Exhausted)
        assertEquals(FileV4State.Connecting, stalled.snapshot.state)
    }

    @Test
    fun progressIsMonotonicAndOnlyRealProgressExtendsRecoveryBudget() {
        val machine = receiverReadyForTransfer(noProgressBudgetMillis = 60)
        machine.selectRoute(1, true, false)
        machine.connected()
        machine.progress(20, 10)
        machine.progress(10, 50)
        assertEquals(20, machine.snapshot.transferredBytes)
        machine.routeFailed(FileV4Route.Lan)
        assertTrue(machine.selectRoute(70, false, true) is FileV4RouteDecision.Exhausted)
    }

    @Test
    fun quotaWaitDoesNotConsumeAttemptsOrNoProgressBudget() {
        val machine = receiverReadyForTransfer(noProgressBudgetMillis = 60)
        machine.selectRoute(1, lanAvailable = false, tunnelAvailable = true)
        assertEquals(1, machine.beginTunnelAttempt())
        assertTrue(machine.quotaWait(60, maxQuotaWaitMillis = 120))
        assertEquals(0, machine.snapshot.routeAttempts)
        assertTrue(machine.selectRoute(60, lanAvailable = false, tunnelAvailable = true) is FileV4RouteDecision.Start)
        assertEquals(1, machine.beginTunnelAttempt())
        assertTrue(!machine.quotaWait(61, maxQuotaWaitMillis = 120))
        assertEquals(0, machine.snapshot.routeAttempts)
    }

    @Test
    fun tunnelRouteMessageAttemptsStartAtOneAndIncreaseIndependently() {
        val machine = receiverReadyForTransfer()
        machine.selectRoute(1, lanAvailable = true, tunnelAvailable = true)
        machine.routeFailed(FileV4Route.Lan)
        machine.selectRoute(2, lanAvailable = false, tunnelAvailable = true)
        machine.beginTunnelAttempt()
        assertEquals(1, machine.nextRouteMessageAttempt())
        assertEquals(2, machine.nextRouteMessageAttempt())
    }

    @Test
    fun invalidOutOfOrderTransitionsAreRejected() {
        val sender = FileV4SenderSessionMachine(sessionId(), "peer", 0)
        assertThrows { sender.result("success", null) }

        val receiver = FileV4ReceiverSessionMachine(sessionId(), "peer", 0)
        assertThrows { receiver.connected() }
        receiver.accept()
        assertThrows { receiver.beginFinalizing() }
        receiver.ready(listOf("lan"), 1)
        assertTrue(receiver.selectRoute(1, false, false) is FileV4RouteDecision.Unavailable)
    }

    private fun receiverReadyForTransfer(
        maxRouteAttempts: Int = 8,
        noProgressBudgetMillis: Long = 60_000,
        routes: List<String> = listOf("lan", "tunnel"),
    ): FileV4ReceiverSessionMachine = FileV4ReceiverSessionMachine(
        sessionId = sessionId(),
        peerDeviceId = "peer",
        offeredAtMillis = 0,
        maxRouteAttempts = maxRouteAttempts,
        noProgressBudgetMillis = noProgressBudgetMillis,
    ).also {
        it.accept()
        it.ready(routes, 0)
    }

    private fun assertRoute(decision: FileV4RouteDecision, route: FileV4Route) {
        assertTrue(decision is FileV4RouteDecision.Start)
        assertEquals(route, (decision as FileV4RouteDecision.Start).route)
    }

    private fun assertStart(decision: FileV4RouteDecision, route: FileV4Route, attempt: Int) {
        assertTrue(decision is FileV4RouteDecision.Start)
        decision as FileV4RouteDecision.Start
        assertEquals(route, decision.route)
        assertTrue(decision.effects.contains(FileV4SessionEffect.StartRoute(route, attempt)))
    }

    private fun assertTerminal(snapshot: FileV4SessionSnapshot, state: FileV4State, reason: String) {
        assertEquals(state, snapshot.state)
        assertEquals(reason, snapshot.terminalReason)
    }

    private fun assertThrows(block: () -> Unit) {
        try {
            block()
            fail("expected IllegalStateException")
        } catch (_: IllegalStateException) {
            Unit
        }
    }

    private fun sessionId(): String = UUID.randomUUID().toString()
}
