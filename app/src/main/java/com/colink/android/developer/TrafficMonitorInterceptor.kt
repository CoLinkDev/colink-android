package com.colink.android.developer

import com.colink.android.data.local.db.entity.TrafficEventEntity
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer

@Singleton
class TrafficMonitorInterceptor @Inject constructor(
    private val monitor: TrafficMonitor,
    private val json: Json = Json,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        if (!monitor.isRecording()) return chain.proceed(chain.request())
        val request = chain.request()
        val started = System.nanoTime()
        val path = TrafficRedactor.sanitizePath(request.url)
        val category = when {
            path.startsWith("/transfer/v4/") -> "data"
            path.startsWith("/api/v1/tunnels") -> "tunnel"
            else -> "rest"
        }
        val route = if (category == "data") dataRoute(request.url.host) else "server"
        val reqHeaders = TrafficRedactor.headersToJsonElement(headersPairs(request.headers))
        val (reqBody, reqOmitted) = captureRequestBody(request)
        return try {
            val response = chain.proceed(request)
            val respHeaders = TrafficRedactor.headersToJsonElement(headersPairs(response.headers))
            val isBinaryStream = (category == "data" && !request.url.encodedPath.endsWith("/manifest")) ||
                TrafficRedactor.isBinaryContentType(response.header("Content-Type"))
            if (isBinaryStream && category == "data") {
                monitorDataResponse(response, path, route, started, reqHeaders, respHeaders, reqBody, reqOmitted)
            } else {
                val (respBody, sizeBytes, respOmitted) = captureResponseBody(response)
                val extra = buildMap<String, JsonElement> {
                    put("responseBytes", JsonPrimitive(sizeBytes))
                    reqOmitted?.let { put("requestBodyOmitted", JsonPrimitive(it)) }
                    respOmitted?.let { put("responseBodyOmitted", JsonPrimitive(it)) }
                }
                monitor.record(
                    TrafficEventEntity(
                        createdAt = System.currentTimeMillis(),
                        direction = "out",
                        category = category,
                        route = route,
                        kind = "${request.method} $path",
                        sizeBytes = sizeBytes,
                        status = response.code.toString(),
                        durationMs = elapsedMillis(started),
                        detail = TrafficRedactor.httpDetailJson(reqHeaders, respHeaders, extra),
                        body = TrafficRedactor.httpBodyJson(reqBody, respBody),
                    ),
                )
                response
            }
        } catch (error: IOException) {
            val extra = buildMap<String, JsonElement> {
                put("error", JsonPrimitive(error.javaClass.simpleName))
                reqOmitted?.let { put("requestBodyOmitted", JsonPrimitive(it)) }
            }
            monitor.record(
                TrafficEventEntity(
                    createdAt = System.currentTimeMillis(),
                    direction = "out",
                    category = category,
                    route = route,
                    kind = "${request.method} $path",
                    sizeBytes = request.body?.contentLength()?.coerceAtLeast(0) ?: 0,
                    status = "failed",
                    durationMs = elapsedMillis(started),
                    detail = TrafficRedactor.httpDetailJson(reqHeaders, null, extra),
                    body = TrafficRedactor.httpBodyJson(reqBody, null),
                ),
            )
            throw error
        }
    }

    private fun captureRequestBody(request: Request): Pair<JsonElement?, String?> {
        val body = request.body ?: return null to null
        val contentType = body.contentType()?.toString()
        if (TrafficRedactor.isBinaryContentType(contentType)) {
            return null to "binary"
        }
        if (body.isOneShot() || body.isDuplex()) {
            return null to "streaming"
        }
        val length = runCatching { body.contentLength() }.getOrDefault(-1L)
        if (length > TrafficRedactor.MAX_CAPTURE_BYTES) {
            return null to "too_large"
        }
        val buffer = Buffer()
        val captured = runCatching {
            body.writeTo(buffer)
            buffer.readByteArray(minOf(buffer.size, TrafficRedactor.MAX_CAPTURE_BYTES.toLong()))
        }.getOrNull() ?: return null to "unreadable"
        return TrafficRedactor.parseTextBodyElement(json, captured, contentType) to null
    }

    private fun captureResponseBody(response: Response): Triple<JsonElement?, Long, String?> {
        val body = response.body ?: return Triple(null, 0L, null)
        val contentType = body.contentType()?.toString() ?: response.header("Content-Type")
        val contentLength = body.contentLength().coerceAtLeast(0)
        if (TrafficRedactor.isBinaryContentType(contentType)) {
            return Triple(null, contentLength, "binary")
        }
        val peekBytes = runCatching {
            response.peekBody((TrafficRedactor.MAX_CAPTURE_BYTES + 1).toLong()).bytes()
        }.getOrNull() ?: return Triple(null, contentLength, null)
        val actualLength = if (contentLength > 0) {
            contentLength
        } else {
            minOf(peekBytes.size, TrafficRedactor.MAX_CAPTURE_BYTES).toLong()
        }
        val bounded = if (peekBytes.size > TrafficRedactor.MAX_CAPTURE_BYTES) {
            peekBytes.copyOfRange(0, TrafficRedactor.MAX_CAPTURE_BYTES)
        } else {
            peekBytes
        }
        return Triple(TrafficRedactor.parseTextBodyElement(json, bounded, contentType), actualLength, null)
    }

    private fun monitorDataResponse(
        response: Response,
        path: String,
        route: String,
        started: Long,
        reqHeaders: JsonObject,
        respHeaders: JsonObject,
        reqBody: JsonElement?,
        reqOmitted: String?,
    ): Response {
        val body = response.body ?: run {
            recordData(response, path, route, started, 0, response.code.toString(), null, reqHeaders, respHeaders, reqBody, reqOmitted)
            return response
        }
        val finished = AtomicBoolean(false)
        var received = 0L
        fun finish(status: String, error: Throwable?) {
            if (finished.compareAndSet(false, true)) {
                recordData(response, path, route, started, received, status, error, reqHeaders, respHeaders, reqBody, reqOmitted)
            }
        }
        val monitoredBody = object : ResponseBody() {
            private val monitoredSource: BufferedSource by lazy {
                object : ForwardingSource(body.source()) {
                    override fun read(sink: okio.Buffer, byteCount: Long): Long = try {
                        super.read(sink, byteCount).also { read ->
                            if (read < 0) finish(response.code.toString(), null) else received += read
                        }
                    } catch (error: IOException) {
                        finish("failed", error)
                        throw error
                    }

                    override fun close() {
                        finish("aborted", null)
                        super.close()
                    }
                }.buffer()
            }

            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            override fun source(): BufferedSource = monitoredSource
        }
        return response.newBuilder().body(monitoredBody).build()
    }

    private fun recordData(
        response: Response,
        path: String,
        route: String,
        started: Long,
        received: Long,
        status: String,
        error: Throwable?,
        reqHeaders: JsonObject,
        respHeaders: JsonObject,
        reqBody: JsonElement?,
        reqOmitted: String?,
    ) {
        val extra = buildMap<String, JsonElement> {
            response.request.header("Range")?.let { put("range", JsonPrimitive(it)) }
            put("responseBodyOmitted", JsonPrimitive("binary"))
            reqOmitted?.let { put("requestBodyOmitted", JsonPrimitive(it)) }
            error?.let { put("error", JsonPrimitive(it.javaClass.simpleName)) }
        }
        monitor.record(
            TrafficEventEntity(
                createdAt = System.currentTimeMillis(),
                direction = "in",
                category = "data",
                route = route,
                kind = "${response.request.method} $path",
                sizeBytes = received,
                status = status,
                durationMs = elapsedMillis(started),
                detail = TrafficRedactor.httpDetailJson(reqHeaders, respHeaders, extra),
                body = TrafficRedactor.httpBodyJson(reqBody, null),
            ),
        )
    }

    private fun headersPairs(headers: Headers): List<Pair<String, String>> =
        (0 until headers.size).map { index -> headers.name(index) to headers.value(index) }

    private fun dataRoute(host: String): String = if (host == "tunnel.invalid") "tunnel" else "lan"
    private fun elapsedMillis(started: Long): Long = (System.nanoTime() - started) / 1_000_000
}
