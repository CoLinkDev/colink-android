package com.colink.android.network.filev4

import com.colink.android.data.local.db.entity.TrafficEventEntity
import com.colink.android.developer.TrafficMonitor
import com.colink.android.developer.TrafficRedactor
import com.colink.android.util.CoLinkLog
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.netty.NettyApplicationCall
import io.ktor.server.request.ApplicationRequest
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.respond
import io.ktor.server.response.respondOutputStream
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.io.InputStream
import java.io.OutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream

private val FILE_RANGE_HEADER = Regex("bytes=(\\d+)-")
private val MISDIRECTED_REQUEST = HttpStatusCode(421, "Misdirected Request")

fun Route.fileV4DataRoutes(
    registry: FileV4DataRegistry,
    trafficMonitor: TrafficMonitor? = null,
) {
    get("/transfer/v4/{sessionId}/manifest") { call.handleManifest(registry, trafficMonitor) }
    get("/transfer/v4/{sessionId}/files/{index}") { call.handleFile(registry, trafficMonitor) }
    get("/transfer/v4/{sessionId}/batch") { call.handleBatch(registry, trafficMonitor) }
}

private suspend fun ApplicationCall.handleManifest(
    registry: FileV4DataRegistry,
    trafficMonitor: TrafficMonitor?,
) {
    val started = System.nanoTime()
    val session = authorize(registry, trafficMonitor, started) ?: return
    response.headers.append(HttpHeaders.CacheControl, "no-store")
    disableDataPlaneTimeouts()
    var bytesServed = 0L
    var failure: Throwable? = null
    try {
        respondOutputStream(
            contentType = ContentType.Application.Json,
            status = HttpStatusCode.OK,
            contentLength = session.manifestBytes.size.toLong(),
        ) {
            write(session.manifestBytes)
            bytesServed = session.manifestBytes.size.toLong()
            session.reportProgress(bytesServed)
        }
    } catch (error: Throwable) {
        failure = error
        throw error
    } finally {
        val manifestBody = TrafficRedactor.httpBodyJson(
            responseBody = TrafficRedactor.parseTextBodyElement(
                Json,
                session.manifestBytes,
                ContentType.Application.Json.toString(),
            ),
        )
        recordDataRequest(
            monitor = trafficMonitor,
            started = started,
            kind = "GET /transfer/v4/${parameters["sessionId"]}/manifest",
            bytes = bytesServed,
            successStatus = "200",
            failure = failure,
            responseContentType = ContentType.Application.Json.toString(),
            responseContentLength = session.manifestBytes.size.toLong(),
            body = manifestBody,
        )
    }
}

private suspend fun ApplicationCall.handleFile(
    registry: FileV4DataRegistry,
    trafficMonitor: TrafficMonitor?,
) {
    val started = System.nanoTime()
    val session = authorize(registry, trafficMonitor, started) ?: return
    val index = parameters["index"]?.toIntOrNull()?.takeIf { it >= 0 } ?: run {
        respond(HttpStatusCode.BadRequest)
        return
    }
    val entry = session.entry(index)?.takeIf { it.kind == "file" } ?: run {
        respond(HttpStatusCode.NotFound)
        return
    }
    if (!session.stillMatches(index)) {
        respond(HttpStatusCode.Gone)
        return
    }
    val size = requireNotNull(entry.size)
    val etag = "\"${size}-${requireNotNull(entry.mtime)}\""
    val rangeHeader = request.headers[HttpHeaders.Range]
    val ifRange = request.headers[HttpHeaders.IfRange]
    val useRange = rangeHeader != null && (ifRange == null || ifRange == etag)
    val start = if (useRange) parseRangeStart(rangeHeader, size) else 0L
    if (start == null) {
        response.headers.append(HttpHeaders.ContentRange, "bytes */$size")
        respond(HttpStatusCode.RequestedRangeNotSatisfiable)
        return
    }
    val input = session.open(index) ?: run {
        respond(HttpStatusCode.Gone)
        return
    }
    disableDataPlaneTimeouts()
    input.use {
        val contentLength = size - start
        var bytesServed = 0L
        var failure: Throwable? = null
        response.headers.append(HttpHeaders.AcceptRanges, "bytes")
        response.headers.append(HttpHeaders.ETag, etag)
        response.headers.append(HttpHeaders.CacheControl, "no-store")
        if (useRange) response.headers.append(HttpHeaders.ContentRange, "bytes $start-${size - 1}/$size")
        try {
            respondOutputStream(
                contentType = ContentType.Application.OctetStream,
                status = if (useRange) HttpStatusCode.PartialContent else HttpStatusCode.OK,
                contentLength = contentLength,
            ) {
                input.skipExactly(start)
                var reported = 0L
                input.copyExactly(this, contentLength) { copied ->
                    bytesServed = copied
                    session.reportFileProgress(entry.path, copied - reported)
                    reported = copied
                }
                if (!session.stillMatches(index)) error("source changed while serving")
            }
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            recordDataRequest(
                monitor = trafficMonitor,
                started = started,
                kind = "GET /transfer/v4/${parameters["sessionId"]}/files/$index",
                bytes = bytesServed,
                successStatus = if (useRange) "206" else "200",
                failure = failure,
                responseContentType = ContentType.Application.OctetStream.toString(),
                responseContentLength = contentLength,
                responseBodyOmitted = "binary",
            )
        }
    }
}

private suspend fun ApplicationCall.handleBatch(
    registry: FileV4DataRegistry,
    trafficMonitor: TrafficMonitor?,
) {
    val started = System.nanoTime()
    val session = authorize(registry, trafficMonitor, started) ?: return
    val from = request.queryParameters["from"]?.toIntOrNull()
    val to = request.queryParameters["to"]?.toIntOrNull()
    if (from == null || to == null || from < 0 || to <= from || to > session.manifest.entries.size) {
        respond(HttpStatusCode.BadRequest)
        return
    }
    response.headers.append(HttpHeaders.CacheControl, "no-store")
    disableDataPlaneTimeouts()
    var bytesServed = 0L
    var failure: Throwable? = null
    try {
        respondOutputStream(ContentType.parse("application/x-tar"), HttpStatusCode.OK) {
            TarArchiveOutputStream(this).use { tar ->
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                for (index in from until to) {
                    val entry = session.entry(index) ?: continue
                    if (entry.kind != "file" || !session.stillMatches(index)) continue
                    val input = session.open(index) ?: continue
                    input.use {
                        val tarEntry = TarArchiveEntry(entry.path).apply {
                            size = requireNotNull(entry.size)
                            modTime = java.util.Date(requireNotNull(entry.mtime))
                        }
                        tar.putArchiveEntry(tarEntry)
                        val entryBase = bytesServed
                        var reported = 0L
                        input.copyExactly(tar, tarEntry.size) { copied ->
                            bytesServed = entryBase + copied
                            session.reportFileProgress(entry.path, copied - reported)
                            reported = copied
                        }
                        tar.closeArchiveEntry()
                        if (!session.stillMatches(index)) error("source changed while serving batch")
                    }
                }
                tar.finish()
            }
        }
    } catch (error: Throwable) {
        failure = error
        throw error
    } finally {
        recordDataRequest(
            monitor = trafficMonitor,
            started = started,
            kind = "GET /transfer/v4/${parameters["sessionId"]}/batch?from=$from&to=$to",
            bytes = bytesServed,
            successStatus = "200",
            failure = failure,
            responseContentType = "application/x-tar",
            responseBodyOmitted = "binary",
        )
    }
}

private fun ApplicationCall.recordDataRequest(
    monitor: TrafficMonitor?,
    started: Long,
    kind: String,
    bytes: Long,
    successStatus: String,
    failure: Throwable?,
    responseContentType: String? = null,
    responseContentLength: Long? = null,
    responseBodyOmitted: String? = null,
    body: String? = null,
) {
    if (monitor?.isRecording() != true) return
    val reqHeaders = ktorHeadersToJsonElement(request.headers)
    val respHeaderPairs = buildList {
        response.headers.allValues().forEach { name, values ->
            values.forEach { value -> add(name to value) }
        }
        if (responseContentType != null && response.headers[HttpHeaders.ContentType] == null) {
            add(HttpHeaders.ContentType to responseContentType)
        }
        if (responseContentLength != null && response.headers[HttpHeaders.ContentLength] == null) {
            add(HttpHeaders.ContentLength to responseContentLength.toString())
        }
    }
    val respHeaders = TrafficRedactor.headersToJsonElement(respHeaderPairs)
    val extra = buildMap<String, JsonElement> {
        request.headers[HttpHeaders.Range]?.let { put("range", JsonPrimitive(it)) }
        responseBodyOmitted?.let { put("responseBodyOmitted", JsonPrimitive(it)) }
        failure?.let { put("error", JsonPrimitive(it.javaClass.simpleName)) }
    }
    monitor.record(
        TrafficEventEntity(
            createdAt = System.currentTimeMillis(),
            direction = "out",
            category = "data",
            route = if (request.local.remoteHost == "127.0.0.1") "tunnel" else "lan",
            kind = kind,
            sizeBytes = bytes,
            status = if (failure == null) successStatus else "aborted",
            durationMs = (System.nanoTime() - started) / 1_000_000,
            sessionId = parameters["sessionId"],
            detail = TrafficRedactor.httpDetailJson(reqHeaders, respHeaders, extra),
            body = body,
        ),
    )
}

private fun ktorHeadersToJsonElement(headers: Headers): JsonObject {
    val pairs = buildList {
        headers.forEach { name, values ->
            values.forEach { value -> add(name to value) }
        }
    }
    return TrafficRedactor.headersToJsonElement(pairs)
}

private suspend fun ApplicationCall.authorize(
    registry: FileV4DataRegistry,
    trafficMonitor: TrafficMonitor?,
    started: Long,
): FileV4DataSession? {
    val kind = "${request.httpMethod.value} ${request.path()}"
    if (request.local.scheme != "https") {
        respond(MISDIRECTED_REQUEST)
        recordDataRequest(trafficMonitor, started, kind, 0, MISDIRECTED_REQUEST.value.toString(), null)
        return null
    }
    val sessionId = parameters["sessionId"]?.takeIf(String::isNotBlank) ?: run {
        respond(HttpStatusCode.NotFound)
        recordDataRequest(trafficMonitor, started, kind, 0, HttpStatusCode.NotFound.value.toString(), null)
        return null
    }
    if (!registry.exists(sessionId)) {
        respond(HttpStatusCode.NotFound)
        recordDataRequest(trafficMonitor, started, kind, 0, HttpStatusCode.NotFound.value.toString(), null)
        return null
    }
    val token = request.bearerToken()
    val session = token?.let { registry.authorize(sessionId, it) } ?: run {
        respond(HttpStatusCode.Unauthorized)
        recordDataRequest(trafficMonitor, started, kind, 0, HttpStatusCode.Unauthorized.value.toString(), null)
        return null
    }
    val engineCall = (this as? RoutingCall)?.pipelineCall?.engineCall ?: this
    (engineCall as? NettyApplicationCall)?.context?.channel()?.let { channel ->
        session.attachConnection(channel.id().asLongText()) { channel.close() }
    }
    return session
}

private fun ApplicationCall.disableDataPlaneTimeouts() {
    val engineCall = (this as? RoutingCall)?.pipelineCall?.engineCall ?: this
    val context = (engineCall as? NettyApplicationCall)?.context ?: run {
        CoLinkLog.d("FileV4", "Netty context unavailable while disabling data-plane timeouts")
        return
    }
    val pipeline = context.pipeline()
    for (name in listOf("readTimeout", "timeout")) {
        val handler = pipeline.get(name)
        if (handler != null) {
            pipeline.remove(handler)
        } else {
            CoLinkLog.d("FileV4", "Netty handler $name not found for data-plane stream")
        }
    }
}

private fun ApplicationRequest.bearerToken(): String? =
    headers[HttpHeaders.Authorization]
        ?.takeIf { it.startsWith("Bearer ") }
        ?.removePrefix("Bearer ")
        ?.takeIf(String::isNotEmpty)

private fun parseRangeStart(range: String?, size: Long): Long? {
    if (range == null) return 0L
    val start = FILE_RANGE_HEADER.matchEntire(range)?.groupValues?.get(1)?.toLongOrNull() ?: return null
    return start.takeIf { it < size }
}

private fun InputStream.skipExactly(count: Long) {
    var remaining = count
    while (remaining > 0) {
        val skipped = skip(remaining)
        if (skipped > 0) remaining -= skipped
        else if (read() < 0) error("source ended before requested range")
        else remaining--
    }
}

private fun InputStream.copyExactly(
    output: OutputStream,
    count: Long,
    progress: (Long) -> Unit,
) {
    var copied = 0L
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (copied < count) {
        val read = read(buffer, 0, minOf(buffer.size.toLong(), count - copied).toInt())
        if (read < 0) error("source ended before manifest size")
        if (read == 0) continue
        output.write(buffer, 0, read)
        copied += read
        progress(copied)
    }
}
