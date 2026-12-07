package com.colink.android.developer

import com.colink.android.network.tunnel.TunnelException
import com.colink.android.network.tunnel.tunnelServerError
import com.colink.android.util.CoLinkLog
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class DataRouteTarget { Lan, Tunnel }
enum class DataCutTrigger { Bytes, Seconds }
enum class FaultRepeat { Once, EveryAttempt }
data class DataCutFault(
    val target: DataRouteTarget = DataRouteTarget.Lan,
    val trigger: DataCutTrigger = DataCutTrigger.Bytes,
    val threshold: Long = 0,
    val repeat: FaultRepeat = FaultRepeat.Once,
    val armed: Boolean = false,
    val fired: Int = 0,
)
enum class TunnelRestOperation { Availability, Allocate, Ticket, Cancel, Any }
enum class TunnelRestFaultError {
    Code7001, Code7003, Code7005, Code7006, Code7007, Code7008,
    Code2020, Code2021, Code2022, Http503, Bare404, InvalidResponse,
}
data class TunnelRestFault(
    val operation: TunnelRestOperation = TunnelRestOperation.Any,
    val error: TunnelRestFaultError = TunnelRestFaultError.Code7001,
    val remaining: Int = 0,
    val fired: Int = 0,
)
data class EnvelopeSendFault(val prefix: String = "", val remaining: Int = 0, val fired: Int = 0)
enum class NodeFaultMode { Connect, CloseAfterPairing }
data class TunnelNodeFault(val mode: NodeFaultMode = NodeFaultMode.Connect, val closeCode: Int = 4002, val remaining: Int = 0, val fired: Int = 0)
enum class ServerFaultError { Http401, Http503, Timeout, InvalidResponse, CoLinkCode }
data class ServerApiFault(val prefix: String = "/api/", val error: ServerFaultError = ServerFaultError.Http503, val code: Int = 3001, val remaining: Int = 0, val fired: Int = 0)
data class DeveloperFaultState(
    val lanDataCut: DataCutFault = DataCutFault(),
    val tunnelDataCut: DataCutFault = DataCutFault(target = DataRouteTarget.Tunnel),
    val lanSend: EnvelopeSendFault = EnvelopeSendFault(),
    val cloudSend: EnvelopeSendFault = EnvelopeSendFault(),
    val tunnelRest: TunnelRestFault = TunnelRestFault(),
    val tunnelNode: TunnelNodeFault = TunnelNodeFault(),
    val serverApi: ServerApiFault = ServerApiFault(),
    val lanBandwidthKbps: Int = 0,
    val tunnelBandwidthKbps: Int = 0,
) {
    fun cut(target: DataRouteTarget) = if (target == DataRouteTarget.Lan) lanDataCut else tunnelDataCut
    fun bandwidth(target: DataRouteTarget) = if (target == DataRouteTarget.Lan) lanBandwidthKbps else tunnelBandwidthKbps
    val activeCount: Int get() = listOf(lanDataCut.armed, tunnelDataCut.armed, lanSend.remaining > 0,
        cloudSend.remaining > 0, tunnelRest.remaining > 0, tunnelNode.remaining > 0, serverApi.remaining > 0,
        lanBandwidthKbps > 0, tunnelBandwidthKbps > 0).count { it }
}

@Singleton
class DeveloperFaultManager @Inject constructor() {
    private val _state = MutableStateFlow(DeveloperFaultState())
    val state: StateFlow<DeveloperFaultState> = _state.asStateFlow()
    private val lanLimiter = DeveloperBandwidthLimiter(limitKbps = { _state.value.lanBandwidthKbps })
    private val tunnelLimiter = DeveloperBandwidthLimiter(limitKbps = { _state.value.tunnelBandwidthKbps })
    fun bandwidthLimiter(target: DataRouteTarget) = if (target == DataRouteTarget.Lan) lanLimiter else tunnelLimiter

    @Synchronized fun setDataCut(fault: DataCutFault) {
        val next = fault.copy(threshold = fault.threshold.coerceAtLeast(0), fired = 0)
        _state.value = if (fault.target == DataRouteTarget.Lan) _state.value.copy(lanDataCut = next) else _state.value.copy(tunnelDataCut = next)
    }
    @Synchronized fun setTunnelRest(fault: TunnelRestFault) { _state.value = _state.value.copy(tunnelRest = fault.copy(remaining = fault.remaining.coerceAtLeast(0), fired = 0)) }
    @Synchronized fun setTunnelNode(fault: TunnelNodeFault) { _state.value = _state.value.copy(tunnelNode = fault.copy(remaining = fault.remaining.coerceAtLeast(0), fired = 0)) }
    @Synchronized fun setServerApi(fault: ServerApiFault) { _state.value = _state.value.copy(serverApi = fault.copy(remaining = fault.remaining.coerceAtLeast(0), fired = 0)) }
    @Synchronized fun setSendFailure(lan: Boolean, fault: EnvelopeSendFault) {
        val next = fault.copy(remaining = fault.remaining.coerceAtLeast(0), fired = 0)
        _state.value = if (lan) _state.value.copy(lanSend = next) else _state.value.copy(cloudSend = next)
    }
    @Synchronized fun setBandwidthKbps(target: DataRouteTarget, value: Int) {
        val kbps = value.coerceAtLeast(0)
        _state.value = if (target == DataRouteTarget.Lan) _state.value.copy(lanBandwidthKbps = kbps)
            else _state.value.copy(tunnelBandwidthKbps = kbps)
        bandwidthLimiter(target).reset()
        // A limit is continuous, so it is logged once when set instead of on every throttled read.
        if (kbps > 0) log("bandwidth_$kbps", target.name.lowercase())
    }
    @Synchronized fun resetAll() {
        _state.value = DeveloperFaultState()
        lanLimiter.reset()
        tunnelLimiter.reset()
    }
    @Synchronized fun failSend(lan: Boolean, type: String): Boolean {
        val fault = if (lan) _state.value.lanSend else _state.value.cloudSend
        if (fault.remaining <= 0 || !type.startsWith(fault.prefix)) return false
        val next = fault.copy(remaining = fault.remaining - 1, fired = fault.fired + 1)
        _state.value = if (lan) _state.value.copy(lanSend = next) else _state.value.copy(cloudSend = next)
        log("send", if (lan) "lan" else "cloud")
        return true
    }
    @Synchronized fun nodeFailure(mode: NodeFaultMode): TunnelNodeFault? {
        val fault = _state.value.tunnelNode
        if (fault.remaining <= 0 || fault.mode != mode) return null
        _state.value = _state.value.copy(tunnelNode = fault.copy(remaining = fault.remaining - 1, fired = fault.fired + 1))
        log("node", "tunnel")
        return fault
    }
    @Synchronized fun serverFailure(path: String): ServerApiFault? {
        val fault = _state.value.serverApi
        if (fault.remaining <= 0 || path == "/api/v1/tunnels" || path.startsWith("/api/v1/tunnels/") || !path.startsWith(fault.prefix)) return null
        _state.value = _state.value.copy(serverApi = fault.copy(remaining = fault.remaining - 1, fired = fault.fired + 1))
        log("rest", "server")
        return fault
    }
    fun timedDataCutDelayMillis(route: String): Long? {
        val fault = _state.value.cut(target(route))
        return fault.threshold.takeIf { fault.armed && fault.trigger == DataCutTrigger.Seconds }
            ?.coerceAtMost(Long.MAX_VALUE / 1_000)?.times(1_000)
    }
    @Synchronized fun fireTimedDataCut(route: String): Boolean = fireCut(target(route), DataCutTrigger.Seconds, 0)
    @Synchronized fun checkDataCut(route: String, attemptBytes: Long) {
        if (fireCut(target(route), DataCutTrigger.Bytes, attemptBytes)) throw IOException("Injected transport connection failure")
    }
    private fun fireCut(target: DataRouteTarget, trigger: DataCutTrigger, bytes: Long): Boolean {
        val fault = _state.value.cut(target)
        if (!fault.armed || fault.trigger != trigger || trigger == DataCutTrigger.Bytes && bytes < fault.threshold) return false
        val next = fault.copy(armed = fault.repeat == FaultRepeat.EveryAttempt, fired = fault.fired + 1)
        _state.value = if (target == DataRouteTarget.Lan) _state.value.copy(lanDataCut = next) else _state.value.copy(tunnelDataCut = next)
        log("stream_cut", target.name.lowercase())
        return true
    }
    @Synchronized fun tunnelRestFailure(operation: TunnelRestOperation): TunnelException? {
        val fault = _state.value.tunnelRest
        if (fault.remaining <= 0 || fault.operation != TunnelRestOperation.Any && fault.operation != operation) return null
        _state.value = _state.value.copy(tunnelRest = fault.copy(remaining = fault.remaining - 1, fired = fault.fired + 1))
        log("rest", "tunnel")
        return fault.error.toException()
    }
    private fun target(route: String) = if (route == "lan") DataRouteTarget.Lan else DataRouteTarget.Tunnel
    private fun log(kind: String, transport: String) { CoLinkLog.w("Developer", "fault fired kind=$kind transport=$transport") }
}

internal fun TunnelRestFaultError.toException(): TunnelException = when (this) {
    TunnelRestFaultError.Http503 -> TunnelException.Http(503, "Service Unavailable")
    TunnelRestFaultError.Bare404 -> TunnelException.UnsupportedCapability
    TunnelRestFaultError.InvalidResponse -> TunnelException.InvalidResponse("injected invalid tunnel response")
    else -> {
        val code = when (this) {
            TunnelRestFaultError.Code7001 -> 7001
            TunnelRestFaultError.Code7003 -> 7003
            TunnelRestFaultError.Code7005 -> 7005
            TunnelRestFaultError.Code7006 -> 7006
            TunnelRestFaultError.Code7007 -> 7007
            TunnelRestFaultError.Code7008 -> 7008
            TunnelRestFaultError.Code2020 -> 2020
            TunnelRestFaultError.Code2021 -> 2021
            TunnelRestFaultError.Code2022 -> 2022
            else -> error("not a server error")
        }
        TunnelException.Server(
            tunnelServerError(code),
            code,
            when (code) { 7001, 7006 -> 503; 7005 -> 410; 7007 -> 429; 7008, 2021 -> 409; else -> 400 },
            "injected tunnel error",
            serverTimeMillis = System.currentTimeMillis().takeIf { code == 2022 },
        )
    }
}

class DeveloperBandwidthLimiter internal constructor(
    private val limitKbps: () -> Int,
    private val nanoTime: () -> Long = System::nanoTime,
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {
    private var nextNanos = 0L

    suspend fun acquire(bytes: Int) {
        val waitMillis = reserve(bytes)
        if (waitMillis > 0) sleeper(waitMillis)
    }

    fun acquireBlocking(bytes: Int) {
        val waitMillis = reserve(bytes)
        if (waitMillis > 0) Thread.sleep(waitMillis)
    }

    internal fun reserve(bytes: Int): Long {
        val kbps = limitKbps()
        if (kbps <= 0 || bytes <= 0) return 0
        val now = nanoTime()
        synchronized(this) {
            val start = maxOf(now, nextNanos)
            val waitNanos = (start - now).coerceAtLeast(0)
            val duration = bytes.toDouble() * 1_000_000_000.0 / (kbps.toDouble() * 1024.0)
            nextNanos = start + duration.toLong()
            return (waitNanos + 999_999) / 1_000_000
        }
    }

    @Synchronized
    fun reset() {
        nextNanos = 0L
    }
}
