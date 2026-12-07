package com.colink.android.network.filev4

enum class FileV4Role { Sender, Receiver }

enum class FileV4State {
    Offered,
    Pending,
    Connecting,
    Transferring,
    Publishing,
    Finalizing,
    Serving,
    Completed,
    Rejected,
    Cancelled,
    Failed,
}

enum class FileV4Route { Lan, Tunnel }

data class FileV4SessionSnapshot(
    val sessionId: String,
    val peerDeviceId: String,
    val role: FileV4Role,
    val state: FileV4State,
    val route: FileV4Route? = null,
    val routeAttempts: Int = 0,
    val transferredBytes: Long = 0,
    val terminalReason: String? = null,
)

sealed interface FileV4SessionEffect {
    data class StateChanged(val snapshot: FileV4SessionSnapshot) : FileV4SessionEffect
    data class StartRoute(val route: FileV4Route, val attempt: Int) : FileV4SessionEffect
    data class AbandonTunnel(val tunnelId: String) : FileV4SessionEffect
    data class Terminal(val reason: String) : FileV4SessionEffect
    data object CancelIgnoredDuringPublication : FileV4SessionEffect
}

sealed interface FileV4RouteDecision {
    data class Start(val route: FileV4Route, val effects: List<FileV4SessionEffect>) : FileV4RouteDecision
    data class Exhausted(val reason: String, val effects: List<FileV4SessionEffect>) : FileV4RouteDecision
    data object Unavailable : FileV4RouteDecision
}

abstract class FileV4SessionMachine protected constructor(
    sessionId: String,
    peerDeviceId: String,
    role: FileV4Role,
    initialState: FileV4State,
) {
    protected var current = FileV4SessionSnapshot(sessionId, peerDeviceId, role, initialState)
    val snapshot: FileV4SessionSnapshot get() = current

    fun cancel(reason: String): List<FileV4SessionEffect> {
        if (current.state in setOf(FileV4State.Publishing, FileV4State.Finalizing)) {
            return listOf(FileV4SessionEffect.CancelIgnoredDuringPublication)
        }
        if (isTerminal()) return emptyList()
        return terminal(FileV4State.Cancelled, reason)
    }

    fun unknownSession(): List<FileV4SessionEffect> =
        if (isTerminal()) emptyList() else terminal(FileV4State.Failed, "colink:transfer.interrupted.v1")

    fun deliveryDeadline(): List<FileV4SessionEffect> =
        if (isTerminal()) emptyList() else terminal(FileV4State.Failed, "colink:transfer.peer_unreachable.v1")

    fun fail(reason: String): List<FileV4SessionEffect> =
        if (isTerminal()) emptyList() else terminal(FileV4State.Failed, reason)

    fun reject(reason: String): List<FileV4SessionEffect> =
        if (isTerminal()) emptyList() else terminal(FileV4State.Rejected, reason)

    fun isTerminal(): Boolean = current.state in setOf(
        FileV4State.Completed,
        FileV4State.Rejected,
        FileV4State.Cancelled,
        FileV4State.Failed,
    )

    protected fun transition(transform: (FileV4SessionSnapshot) -> FileV4SessionSnapshot): List<FileV4SessionEffect> {
        current = transform(current)
        return listOf(FileV4SessionEffect.StateChanged(current))
    }

    protected fun terminal(state: FileV4State, reason: String): List<FileV4SessionEffect> {
        current = current.copy(state = state, terminalReason = reason)
        return listOf(
            FileV4SessionEffect.StateChanged(current),
            FileV4SessionEffect.Terminal(reason),
        )
    }
}

class FileV4SenderSessionMachine(
    sessionId: String,
    peerDeviceId: String,
    private val offeredAtMillis: Long,
) : FileV4SessionMachine(sessionId, peerDeviceId, FileV4Role.Sender, FileV4State.Offered) {
    private var lastActivityMillis = offeredAtMillis
    private var currentTunnelId: String? = null
    private var highestRouteAttempt = 0

    fun peerAccepted(nowMillis: Long): List<FileV4SessionEffect> {
        check(current.state == FileV4State.Offered)
        lastActivityMillis = nowMillis
        return transition { it.copy(state = FileV4State.Serving) }
    }

    fun activity(nowMillis: Long) {
        lastActivityMillis = maxOf(lastActivityMillis, nowMillis)
    }

    fun progress(receivedBytes: Long, totalBytes: Long, nowMillis: Long): Long? {
        require(receivedBytes >= 0 && totalBytes >= 0)
        if (current.state != FileV4State.Serving) return null
        activity(nowMillis)
        val capped = receivedBytes.coerceAtMost(totalBytes)
        val highest = maxOf(current.transferredBytes, capped)
        if (highest == current.transferredBytes) return null
        current = current.copy(transferredBytes = highest)
        return highest
    }

    fun offerExpired(nowMillis: Long, timeoutMillis: Long): List<FileV4SessionEffect> =
        if (current.state == FileV4State.Offered && nowMillis - offeredAtMillis >= timeoutMillis) {
            terminal(FileV4State.Cancelled, "colink:transfer.offer_expired.v1")
        } else {
            emptyList()
        }

    fun idleExpired(nowMillis: Long, timeoutMillis: Long): List<FileV4SessionEffect> =
        if (current.state == FileV4State.Serving && nowMillis - lastActivityMillis >= timeoutMillis) {
            terminal(FileV4State.Failed, "colink:transfer.peer_unreachable.v1")
        } else {
            emptyList()
        }

    fun acceptRouteAttempt(fromDeviceId: String, attempt: Int, nowMillis: Long): Boolean {
        if (fromDeviceId != current.peerDeviceId) return false
        activity(nowMillis)
        if (attempt <= highestRouteAttempt) return false
        highestRouteAttempt = attempt
        return true
    }

    fun tunnelRoute(tunnelId: String, nowMillis: Long): List<FileV4SessionEffect> {
        activity(nowMillis)
        val previous = currentTunnelId
        currentTunnelId = tunnelId
        current = current.copy(route = FileV4Route.Tunnel)
        return buildList {
            if (previous != null && previous != tunnelId) add(FileV4SessionEffect.AbandonTunnel(previous))
        }
    }

    fun result(outcome: String, reason: String?): List<FileV4SessionEffect> = when (outcome) {
        "success" -> {
            check(current.state == FileV4State.Serving)
            transition { it.copy(state = FileV4State.Completed) }
        }
        else -> fail(reason ?: "colink:transfer.generic.v1")
    }
}

class FileV4ReceiverSessionMachine(
    sessionId: String,
    peerDeviceId: String,
    private val offeredAtMillis: Long,
    private val maxRouteAttempts: Int = 8,
    private val noProgressBudgetMillis: Long = 60_000,
) : FileV4SessionMachine(sessionId, peerDeviceId, FileV4Role.Receiver, FileV4State.Pending) {
    private var routes: Set<FileV4Route> = emptySet()
    private var lastAttemptWasFailedLan = false
    private var lastProgressMillis = offeredAtMillis
    private var currentTunnelId: String? = null
    private var routeMessageAttempt = 0
    private var quotaWaitMillis = 0L

    fun accept(): List<FileV4SessionEffect> {
        check(current.state == FileV4State.Pending)
        return transition { it.copy(state = FileV4State.Connecting) }
    }

    fun ready(routeNames: Collection<String>, nowMillis: Long): List<FileV4SessionEffect> {
        check(current.state == FileV4State.Connecting)
        routes = routeNames.mapNotNull {
            when (it) {
                "lan" -> FileV4Route.Lan
                "tunnel" -> FileV4Route.Tunnel
                else -> null
            }
        }.toSet()
        lastProgressMillis = nowMillis
        return emptyList()
    }

    fun offerExpired(nowMillis: Long, timeoutMillis: Long): List<FileV4SessionEffect> =
        if (current.state == FileV4State.Pending && nowMillis - offeredAtMillis >= timeoutMillis) {
            terminal(FileV4State.Cancelled, "colink:transfer.offer_expired.v1")
        } else {
            emptyList()
        }

    fun selectRoute(
        nowMillis: Long,
        lanAvailable: Boolean,
        tunnelAvailable: Boolean,
    ): FileV4RouteDecision {
        if (current.routeAttempts >= maxRouteAttempts || nowMillis - lastProgressMillis >= noProgressBudgetMillis) {
            return FileV4RouteDecision.Exhausted("colink:transfer.route_failed.v1", emptyList())
        }
        val route = when {
            FileV4Route.Lan in routes && lanAvailable && !lastAttemptWasFailedLan -> FileV4Route.Lan
            FileV4Route.Tunnel in routes && tunnelAvailable -> FileV4Route.Tunnel
            FileV4Route.Lan in routes && lanAvailable -> FileV4Route.Lan
            else -> return FileV4RouteDecision.Unavailable
        }
        lastAttemptWasFailedLan = false
        val nextAttempt = current.routeAttempts + 1
        current = current.copy(
            state = FileV4State.Connecting,
            route = route,
            routeAttempts = if (route == FileV4Route.Lan) nextAttempt else current.routeAttempts,
        )
        return FileV4RouteDecision.Start(
            route,
            buildList {
                add(FileV4SessionEffect.StateChanged(current))
                if (route == FileV4Route.Lan) add(FileV4SessionEffect.StartRoute(route, nextAttempt))
            },
        )
    }

    fun beginTunnelAttempt(): Int {
        check(current.state == FileV4State.Connecting && current.route == FileV4Route.Tunnel)
        current = current.copy(routeAttempts = current.routeAttempts + 1)
        return current.routeAttempts
    }

    fun quotaWait(waitMillis: Long, maxQuotaWaitMillis: Long): Boolean {
        require(waitMillis >= 0)
        check(current.route == FileV4Route.Tunnel && current.routeAttempts > 0)
        current = current.copy(routeAttempts = current.routeAttempts - 1)
        if (quotaWaitMillis + waitMillis > maxQuotaWaitMillis) return false
        quotaWaitMillis += waitMillis
        lastProgressMillis += waitMillis
        return true
    }

    fun nextRouteMessageAttempt(): Int {
        routeMessageAttempt += 1
        return routeMessageAttempt
    }

    fun connected(): List<FileV4SessionEffect> {
        check(current.state == FileV4State.Connecting && current.route != null)
        return transition { it.copy(state = FileV4State.Transferring) }
    }

    fun dataActivity(nowMillis: Long) {
        check(current.state == FileV4State.Transferring)
        lastProgressMillis = maxOf(lastProgressMillis, nowMillis)
    }

    fun progress(bytes: Long, nowMillis: Long): List<FileV4SessionEffect> {
        require(bytes >= 0)
        check(current.state == FileV4State.Transferring)
        val transferred = maxOf(current.transferredBytes, bytes)
        if (transferred > current.transferredBytes) lastProgressMillis = maxOf(lastProgressMillis, nowMillis)
        return transition { it.copy(transferredBytes = transferred) }
    }

    fun routeFailed(route: FileV4Route, tunnelId: String? = null): List<FileV4SessionEffect> {
        if (route == FileV4Route.Tunnel && tunnelId != currentTunnelId) return emptyList()
        if (route == FileV4Route.Lan) lastAttemptWasFailedLan = true
        else lastAttemptWasFailedLan = false
        return if (current.state in setOf(FileV4State.Connecting, FileV4State.Transferring)) {
            transition { it.copy(state = FileV4State.Connecting) }
        } else {
            emptyList()
        }
    }

    fun setCurrentTunnel(tunnelId: String) {
        currentTunnelId = tunnelId
    }

    fun isCurrentTunnel(tunnelId: String?): Boolean = tunnelId != null && tunnelId == currentTunnelId

    fun beginPublishing(): List<FileV4SessionEffect> {
        check(current.state in setOf(FileV4State.Connecting, FileV4State.Transferring))
        return transition { it.copy(state = FileV4State.Publishing) }
    }

    fun beginFinalizing(): List<FileV4SessionEffect> {
        check(current.state == FileV4State.Publishing)
        return transition { it.copy(state = FileV4State.Finalizing) }
    }

    fun complete(): List<FileV4SessionEffect> {
        check(current.state == FileV4State.Finalizing)
        return transition { it.copy(state = FileV4State.Completed) }
    }
}
