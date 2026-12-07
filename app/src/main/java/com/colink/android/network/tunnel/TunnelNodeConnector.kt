package com.colink.android.network.tunnel

import com.colink.android.developer.TrafficMonitor
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Authenticator
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

private const val MAX_OUTGOING_QUEUE_BYTES = 8L * 1024L * 1024L
private const val BACKPRESSURE_PARK_NANOS = 1_000_000L
private const val INBOUND_MESSAGE_CAPACITY = 32

@Singleton
class TunnelNodeConnector @Inject constructor(
    okHttpClient: OkHttpClient,
    private val trafficMonitor: TrafficMonitor? = null,
    private val developerFaultManager: com.colink.android.developer.DeveloperFaultManager? = null,
) {
    private val client = okHttpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .authenticator(Authenticator.NONE)
        .build()

    suspend fun connect(allocation: TunnelAllocation): TunnelSocket =
        connect(allocation.nodeUrl, allocation.ticket, allocation.allowPlainWs)

    suspend fun connect(ticket: TunnelTicket): TunnelSocket =
        connect(ticket.nodeUrl, ticket.ticket, ticket.allowPlainWs)

    suspend fun connect(
        nodeUrl: String,
        ticket: String,
        allowPlainWs: Boolean = false,
    ): TunnelSocket {
        require(ticket.isNotBlank()) { "ticket must not be blank" }
        requireAllowedNodeUrl(nodeUrl, allowPlainWs)
        if (developerFaultManager?.nodeFailure(com.colink.android.developer.NodeFaultMode.Connect) != null) {
            throw TunnelException.NodeDisconnected(IOException("node connection failed"))
        }
        val request = Request.Builder()
            .url(nodeUrl)
            .header("Authorization", "Bearer $ticket")
            .build()
        val reqHeaders = com.colink.android.developer.TrafficRedactor.headersToJsonElement(
            (0 until request.headers.size).map { i -> request.headers.name(i) to request.headers.value(i) },
        )
        val listener = NodeListener(developerFaultManager) { kind, status, detail, body ->
            trafficMonitor?.recordWebSocket(kind, "tunnel", status, detail, body)
        }.also { it.setRequestHeaders(reqHeaders) }
        val webSocket = try {
            client.newWebSocket(request, listener)
        } catch (error: Throwable) {
            throw TunnelException.Transport(error)
        }
        listener.attach(webSocket)
        return try {
            listener.awaitPaired()
        } catch (error: CancellationException) {
            webSocket.cancel()
            throw error
        }
    }
}

class TunnelSocket internal constructor(
    private val listener: NodeListener,
) : Socket() {
    private val faults = listener.developerFaultManager?.let { manager ->
        com.colink.android.developer.TransportFaultSession(manager, com.colink.android.developer.DataRouteTarget.Tunnel) { listener.abort() }
    }
    private val input = TunnelInputStream(listener).let { faults?.input(it) ?: it }
    private val output = TunnelOutputStream(listener).let { faults?.output(it) ?: it }
    internal fun finishFaultSession() { faults?.close() }
    private val closeStarted = AtomicBoolean(false)
    @Volatile private var soTimeoutMillis: Int = 0
    @Volatile private var inputShutdown = false
    @Volatile private var outputShutdown = false

    override fun getInputStream(): InputStream {
        if (inputShutdown) throw IOException("tunnel input is shut down")
        return input
    }

    override fun getOutputStream(): OutputStream {
        if (outputShutdown) throw IOException("tunnel output is shut down")
        return output
    }

    override fun connect(endpoint: SocketAddress?) {
        connect(endpoint, 0)
    }

    override fun connect(endpoint: SocketAddress?, timeout: Int) {
        require(timeout >= 0) { "timeout must not be negative" }
        if (isClosed) throw IOException("tunnel stream is closed")
    }

    override fun close() {
        if (closeStarted.compareAndSet(false, true)) {
            outputShutdown = true
            listener.closeNormally()
        }
    }

    fun abort() {
        if (closeStarted.compareAndSet(false, true)) {
            inputShutdown = true
            outputShutdown = true
            listener.abort()
        }
    }

    suspend fun awaitTermination(): TunnelNodeTermination = listener.termination.await()

    override fun isConnected(): Boolean = true
    override fun isBound(): Boolean = true
    override fun isClosed(): Boolean = closeStarted.get()
    override fun isInputShutdown(): Boolean = inputShutdown
    override fun isOutputShutdown(): Boolean = outputShutdown

    override fun shutdownInput() {
        if (!inputShutdown) {
            inputShutdown = true
            listener.finishInput()
        }
    }

    override fun shutdownOutput() {
        outputShutdown = true
    }

    override fun setSoTimeout(timeout: Int) {
        require(timeout >= 0) { "timeout must not be negative" }
        soTimeoutMillis = timeout
    }

    override fun getSoTimeout(): Int = soTimeoutMillis

    override fun getInetAddress(): InetAddress = InetAddress.getLoopbackAddress()
    override fun getLocalAddress(): InetAddress = InetAddress.getLoopbackAddress()
    override fun getPort(): Int = 443
    override fun getLocalPort(): Int = 0
    override fun getRemoteSocketAddress(): SocketAddress = InetSocketAddress(InetAddress.getLoopbackAddress(), 443)
    override fun getLocalSocketAddress(): SocketAddress = InetSocketAddress(InetAddress.getLoopbackAddress(), 0)

    internal fun readTimeoutMillis(): Int = soTimeoutMillis
}

internal class NodeListener(
    internal val developerFaultManager: com.colink.android.developer.DeveloperFaultManager? = null,
    private val onEvent: (kind: String, status: String, detail: String, body: String?) -> Unit = { _, _, _, _ -> },
) : WebSocketListener() {
    private var reqHeaders: kotlinx.serialization.json.JsonObject? = null
    fun setRequestHeaders(headers: kotlinx.serialization.json.JsonObject) { reqHeaders = headers }
    val termination = CompletableDeferred<TunnelNodeTermination>()
    private val paired = CompletableDeferred<TunnelSocket>()
    private val socket = AtomicReference<WebSocket?>()
    private val tunnelSocket = AtomicReference<TunnelSocket?>()
    private val terminalResult = AtomicReference<TunnelNodeTermination?>()
    private val finished = AtomicBoolean(false)
    private val inputFinished = AtomicBoolean(false)
    private val pairedReceived = AtomicBoolean(false)
    val inbound = ArrayBlockingQueue<Inbound>(INBOUND_MESSAGE_CAPACITY)

    fun attach(webSocket: WebSocket) {
        socket.compareAndSet(null, webSocket)
        if (finished.get()) webSocket.cancel()
    }

    suspend fun awaitPaired(): TunnelSocket = paired.await()

    override fun onOpen(webSocket: WebSocket, response: Response) {
        attach(webSocket)
        val respHeaders = com.colink.android.developer.TrafficRedactor.headersToJsonElement(
            (0 until response.headers.size).map { i -> response.headers.name(i) to response.headers.value(i) },
        )
        onEvent(
            "connect",
            response.code.toString(),
            com.colink.android.developer.TrafficRedactor.httpDetailJson(reqHeaders, respHeaders),
            null,
        )
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
        if (pairedReceived.get()) {
            fail(TunnelException.Protocol("text frame received after paired"))
            return
        }
        val isPaired = runCatching {
            val value = Json.parseToJsonElement(text).jsonObject
            value.size == 1 && value["type"]?.jsonPrimitive?.content == "paired"
        }.getOrDefault(false)
        if (!isPaired || !pairedReceived.compareAndSet(false, true)) {
            fail(TunnelException.Protocol("unexpected text frame before paired"))
            return
        }
        val stream = TunnelSocket(this)
        tunnelSocket.set(stream)
        paired.complete(stream)
        developerFaultManager?.nodeFailure(com.colink.android.developer.NodeFaultMode.CloseAfterPairing)?.let { fault ->
            onClosed(webSocket, fault.closeCode, "")
            webSocket.cancel()
        }
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
        if (!pairedReceived.get()) {
            fail(TunnelException.Protocol("data frame received before paired"))
            return
        }
        if (bytes.size > TUNNEL_MAX_NODE_MESSAGE_BYTES) {
            fail(TunnelException.Protocol("node message exceeds 1 MiB"))
            return
        }
        if (bytes.size == 0) return
        putInbound(Inbound.Data(bytes.toByteArray()))
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(code, "")
    }

    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
        val extra = if (reason.isNotBlank()) {
            mapOf("reason" to kotlinx.serialization.json.JsonPrimitive(reason))
        } else {
            emptyMap()
        }
        onEvent(
            "disconnect",
            code.toString(),
            com.colink.android.developer.TrafficRedactor.httpDetailJson(extra = extra),
            null,
        )
        val kind = tunnelNodeCloseKind(code)
        if (code == 1000 && pairedReceived.get()) {
            finish(TunnelNodeTermination.Normal, null)
        } else {
            val error = TunnelException.NodeClosed(code, kind)
            finish(TunnelNodeTermination.Abnormal(code, kind), error)
        }
    }

    override fun onFailure(webSocket: WebSocket, error: Throwable, response: Response?) {
        val respHeaders = response?.headers?.let { headers ->
            com.colink.android.developer.TrafficRedactor.headersToJsonElement(
                (0 until headers.size).map { i -> headers.name(i) to headers.value(i) },
            )
        }
        val extra = error.message?.let {
            mapOf("error" to kotlinx.serialization.json.JsonPrimitive(it))
        } ?: emptyMap()
        onEvent(
            "error",
            response?.code?.toString() ?: "failed",
            com.colink.android.developer.TrafficRedactor.httpDetailJson(reqHeaders, respHeaders, extra),
            null,
        )
        if (response != null) {
            val rejection = TunnelException.NodeRejected(response.code, tunnelNodeRejection(response.code))
            response.close()
            finish(
                TunnelNodeTermination.Disconnected(rejection),
                rejection,
            )
        } else {
            val disconnected = TunnelException.NodeDisconnected(error)
            finish(TunnelNodeTermination.Disconnected(error), disconnected)
        }
    }

    fun closeNormally() {
        val webSocket = socket.get()
        if (webSocket == null || !webSocket.close(1000, "")) {
            abort()
        }
    }

    fun abort() {
        socket.get()?.cancel()
        val error = TunnelException.Closed
        finish(TunnelNodeTermination.Disconnected(error), error)
    }

    fun currentWebSocket(): WebSocket = socket.get() ?: throw TunnelException.Closed

    fun readTimeoutMillis(): Int = tunnelSocket.get()?.readTimeoutMillis() ?: 0

    fun terminalExceptionOrNull(): IOException? {
        return when (val result = terminalResult.get() ?: return null) {
            TunnelNodeTermination.Normal -> null
            is TunnelNodeTermination.Abnormal -> TunnelException.NodeClosed(result.code, result.kind)
            is TunnelNodeTermination.Disconnected ->
                if (result.cause is IOException) result.cause else TunnelException.NodeDisconnected(result.cause)
        }
    }

    fun isTerminated(): Boolean = terminalResult.get() != null

    fun finishInput(error: IOException? = null) {
        if (inputFinished.compareAndSet(false, true)) {
            putInbound(Inbound.End(error))
        }
    }

    private fun fail(error: TunnelException) {
        socket.get()?.cancel()
        finish(TunnelNodeTermination.Disconnected(error), error)
    }

    private fun finish(terminal: TunnelNodeTermination, pairingError: TunnelException?) {
        if (!finished.compareAndSet(false, true)) return
        tunnelSocket.get()?.finishFaultSession()
        terminalResult.set(terminal)
        termination.complete(terminal)
        if (!paired.isCompleted) {
            paired.completeExceptionally(pairingError ?: TunnelException.Protocol("node closed before pairing"))
        }
        finishInput(pairingError)
    }

    private fun putInbound(value: Inbound) {
        try {
            inbound.put(value)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}

internal sealed interface Inbound {
    data class Data(val bytes: ByteArray) : Inbound
    data class End(val error: IOException?) : Inbound
}

private class TunnelInputStream(
    private val listener: NodeListener,
) : InputStream() {
    private var pending: ByteArray? = null
    private var pendingOffset = 0
    private var terminal: Inbound.End? = null

    override fun read(): Int {
        val single = ByteArray(1)
        return if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        checkBounds(buffer, offset, length)
        if (length == 0) return 0
        terminal?.let { return finish(it) }
        val data = pending ?: when (val next = takeInbound()) {
            is Inbound.Data -> next.bytes
            is Inbound.End -> {
                terminal = next
                return finish(next)
            }
        }
        val count = minOf(length, data.size - pendingOffset)
        data.copyInto(buffer, offset, pendingOffset, pendingOffset + count)
        pendingOffset += count
        if (pendingOffset == data.size) {
            pending = null
            pendingOffset = 0
        } else {
            pending = data
        }
        return count
    }

    private fun takeInbound(): Inbound {
        try {
            val timeout = listener.readTimeoutMillis()
            return if (timeout == 0) {
                listener.inbound.take()
            } else {
                listener.inbound.poll(timeout.toLong(), TimeUnit.MILLISECONDS)
                    ?: throw SocketTimeoutException("tunnel read timed out")
            }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("tunnel read interrupted")
        }
    }

    private fun finish(end: Inbound.End): Int {
        end.error?.let { throw it }
        return -1
    }
}

private class TunnelOutputStream(
    private val listener: NodeListener,
) : OutputStream() {
    override fun write(value: Int) {
        write(byteArrayOf(value.toByte()))
    }

    @Synchronized
    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        checkBounds(buffer, offset, length)
        var position = offset
        val end = offset + length
        while (position < end) {
            listener.terminalExceptionOrNull()?.let { throw it }
            val webSocket = listener.currentWebSocket()
            while (webSocket.queueSize() >= MAX_OUTGOING_QUEUE_BYTES) {
                listener.terminalExceptionOrNull()?.let { throw it }
                if (listener.isTerminated()) throw TunnelException.Closed
                LockSupport.parkNanos(BACKPRESSURE_PARK_NANOS)
                if (Thread.interrupted()) {
                    throw InterruptedIOException("tunnel write interrupted")
                }
            }
            val count = minOf(TUNNEL_WRITE_MESSAGE_BYTES, end - position)
            if (!webSocket.send(buffer.toByteString(position, count))) {
                throw listener.terminalExceptionOrNull()
                    ?: TunnelException.Transport(IOException("node send queue rejected data"))
            }
            position += count
        }
    }
}

private fun checkBounds(buffer: ByteArray, offset: Int, length: Int) {
    if (offset < 0 || length < 0 || offset > buffer.size - length) {
        throw IndexOutOfBoundsException()
    }
}
