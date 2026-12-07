package com.colink.android.network.cloud

import com.colink.android.developer.TrafficMonitor
import com.colink.android.developer.TrafficRedactor
import com.colink.android.network.message.CloudClientEnvelope
import com.colink.android.network.message.CloudServerEnvelope
import com.colink.android.util.CoLinkLog
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

@Singleton
class CloudWebSocketClient @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json,
    private val trafficMonitor: TrafficMonitor,
    private val developerFaultManager: com.colink.android.developer.DeveloperFaultManager? = null,
) {
    private var webSocket: WebSocket? = null

    fun connect(
        url: String,
        listener: Listener,
    ) {
        close()
        val request = Request.Builder().url(url).build()
        CoLinkLog.i("Cloud", "opening cloud websocket url=$url")
        val reqHeaders = TrafficRedactor.headersToJsonElement(
            (0 until request.headers.size).map { i -> request.headers.name(i) to request.headers.value(i) },
        )
        webSocket = okHttpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    CoLinkLog.i("Cloud", "cloud websocket opened")
                    val respHeaders = TrafficRedactor.headersToJsonElement(
                        (0 until response.headers.size).map { i -> response.headers.name(i) to response.headers.value(i) },
                    )
                    trafficMonitor.recordWebSocket(
                        "connect",
                        "server",
                        response.code.toString(),
                        TrafficRedactor.httpDetailJson(reqHeaders, respHeaders),
                    )
                    listener.onOpen()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val message = runCatching {
                        json.decodeFromString<CloudServerEnvelope>(text)
                    }.onFailure { error ->
                        CoLinkLog.w("Cloud", "failed to decode cloud websocket message", error)
                    }.getOrNull() ?: return
                    listener.onMessage(webSocket, message)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    CoLinkLog.w("Cloud", "cloud websocket closed code=$code reason=$reason")
                    val extra = if (reason.isNotBlank()) mapOf("reason" to JsonPrimitive(reason)) else emptyMap()
                    trafficMonitor.recordWebSocket(
                        "disconnect",
                        "server",
                        code.toString(),
                        TrafficRedactor.httpDetailJson(extra = extra),
                    )
                    listener.onClosed(reason.ifBlank { "closed" })
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    CoLinkLog.w("Cloud", "cloud websocket failed", t)
                    val respHeaders = response?.headers?.let { headers ->
                        TrafficRedactor.headersToJsonElement(
                            (0 until headers.size).map { i -> headers.name(i) to headers.value(i) },
                        )
                    }
                    val extra = buildMap<String, kotlinx.serialization.json.JsonElement> {
                        t.message?.let { put("error", JsonPrimitive(it)) }
                    }
                    trafficMonitor.recordWebSocket(
                        "error",
                        "server",
                        response?.code?.toString() ?: "failed",
                        TrafficRedactor.httpDetailJson(reqHeaders, respHeaders, extra),
                    )
                    listener.onClosed(t.message ?: "websocket failure")
                }
            },
        )
    }

    fun send(envelope: CloudClientEnvelope): Boolean {
        val socket = webSocket ?: return false
        return send(socket, envelope)
    }

    fun send(webSocket: WebSocket, envelope: CloudClientEnvelope): Boolean {
        if (envelope.type == "relay") {
            val type = (envelope.payload as? kotlinx.serialization.json.JsonObject)?.get("type")
                ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty()
            if (developerFaultManager?.failSend(false, type) == true) return false
        }
        val payload = json.encodeToString(envelope)
        val sent = webSocket.send(payload)
        if (!sent) {
            CoLinkLog.w("Cloud", "cloud websocket send failed type=${envelope.type}")
        }
        return sent
    }

    fun dropConnection(): Boolean {
        val active = webSocket ?: return false
        active.cancel() // OkHttp invokes onFailure, then the existing reconnect listener.
        CoLinkLog.w("Developer", "fault fired kind=disconnect transport=cloud")
        return true
    }

    fun queuedBytes(): Long = webSocket?.queueSize() ?: 0L

    fun close() {
        CoLinkLog.d("Cloud", "closing cloud websocket")
        webSocket?.close(1000, "client closing")
        webSocket = null
    }

    interface Listener {
        fun onOpen()

        fun onMessage(webSocket: WebSocket, message: CloudServerEnvelope)

        fun onClosed(reason: String?)
    }
}
