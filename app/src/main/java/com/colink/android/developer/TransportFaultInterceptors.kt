package com.colink.android.developer

import java.io.IOException
import java.net.SocketTimeoutException
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer

/** Installed only on the shared server client; peer HTTP paths and WebSocket upgrades bypass it. */
@Singleton
class ServerFaultInterceptor @Inject constructor(private val faults: DeveloperFaultManager) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        if (faults.state.value.serverApi.remaining <= 0) return chain.proceed(chain.request())
        val request = chain.request()
        if (!request.url.encodedPath.startsWith("/api/") || request.header("Upgrade") != null) return chain.proceed(request)
        val fault = faults.serverFailure(request.url.encodedPath) ?: return chain.proceed(request)
        if (fault.error == ServerFaultError.Timeout) throw SocketTimeoutException("server request timed out")
        val status = when (fault.error) {
            ServerFaultError.Http401 -> 401
            ServerFaultError.Http503 -> 503
            ServerFaultError.CoLinkCode -> 400
            else -> 200
        }
        val body = when (fault.error) {
            ServerFaultError.CoLinkCode -> "{\"code\":${fault.code},\"message\":\"Injected failure\",\"data\":null}"
            ServerFaultError.InvalidResponse -> "invalid response"
            else -> ""
        }
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("Injected failure")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }
}

/** LAN HTTP response bytes; all callers of this transport get the same error path. */
class LanHttpFaultInterceptor(private val faults: DeveloperFaultManager) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val state = faults.state.value
        if (!state.lanDataCut.armed && state.lanBandwidthKbps <= 0) return chain.proceed(chain.request())
        val session = TransportFaultSession(faults, DataRouteTarget.Lan) { chain.call().cancel() }
        try {
            val response = chain.proceed(chain.request())
            val body = response.body ?: run { session.close(); return response }
            val source = object : ForwardingSource(body.source()) {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    val count = super.read(sink, minOf(byteCount, 8_192))
                    if (count > 0) { session.account(count.toInt()); session.throttle(count.toInt()) }
                    if (count < 0) session.close()
                    return count
                }
                override fun close() { session.close(); super.close() }
            }.buffer()
            return response.newBuilder().body(object : ResponseBody() {
                override fun contentType() = body.contentType()
                override fun contentLength() = body.contentLength()
                override fun source(): BufferedSource = source
            }).build()
        } catch (error: IOException) {
            session.close()
            throw error
        }
    }
}
