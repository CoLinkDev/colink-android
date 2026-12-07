package com.colink.android.developer

import com.colink.android.data.local.db.entity.TrafficEventEntity
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TrafficMonitorInterceptorTest {
    private lateinit var server: MockWebServer
    private val monitor = mockk<TrafficMonitor>(relaxed = true)

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        every { monitor.isRecording() } returns true
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun dataBodyFailureRecordsReceivedBytesAndFailureStatus() {
        val client = OkHttpClient.Builder().addInterceptor(TrafficMonitorInterceptor(monitor)).build()
        server.enqueue(
            MockResponse()
                .setBody("x".repeat(128 * 1024))
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
        )

        val thrown = assertThrows(java.io.IOException::class.java) {
            client.newCall(
                Request.Builder().url(server.url("/transfer/v4/session/files/0")).build(),
            ).execute().use { response -> checkNotNull(response.body).bytes() }
        }

        val event = slot<TrafficEventEntity>()
        verify(exactly = 1) { monitor.record(capture(event)) }
        assertEquals("data", event.captured.category)
        assertEquals("failed", event.captured.status)
        assertTrue(event.captured.sizeBytes > 0)
        assertTrue(event.captured.detail.contains(thrown.javaClass.simpleName))
    }

    @Test
    fun mapsRestTunnelAndDataCategories() {
        val client = OkHttpClient.Builder().addInterceptor(TrafficMonitorInterceptor(monitor)).build()
        listOf("/api/v1/devices", "/api/v1/tunnels", "/transfer/v4/session/manifest").forEach { path ->
            server.enqueue(MockResponse().setBody("{}"))
            client.newCall(Request.Builder().url(server.url(path)).build()).execute().close()
        }

        val events = mutableListOf<TrafficEventEntity>()
        verify(exactly = 3) { monitor.record(capture(events)) }
        assertEquals(listOf("rest", "tunnel", "data"), events.map { it.category })
    }

    @Test
    fun capturesRequestResponseHeadersAndJsonBodiesAndOmitsBinaryDataBodies() {
        val client = OkHttpClient.Builder().addInterceptor(TrafficMonitorInterceptor(monitor)).build()
        server.enqueue(
            MockResponse()
                .addHeader("Content-Type", "application/json")
                .addHeader("Set-Cookie", "sid=cookie-secret")
                .setBody("""{"code":0,"data":{"accessToken":"resp-secret","device":"pc"}}"""),
        )
        server.enqueue(
            MockResponse()
                .addHeader("Content-Type", "application/octet-stream")
                .setBody("binary-bytes"),
        )

        val postBody = """{"refreshToken":"req-secret","hello":"world"}"""
            .toRequestBody("application/json".toMediaType())
        client.newCall(
            Request.Builder()
                .url(server.url("/api/v1/auth/refresh"))
                .addHeader("Authorization", "Bearer bearer-secret")
                .addHeader("X-Test-Header", "ok-value")
                .post(postBody)
                .build(),
        ).execute().close()

        client.newCall(
            Request.Builder()
                .url(server.url("/transfer/v4/session/files/0"))
                .addHeader("Authorization", "Bearer transfer-secret")
                .addHeader("Range", "bytes=0-")
                .build(),
        ).execute().use { response -> checkNotNull(response.body).bytes() }

        val events = mutableListOf<TrafficEventEntity>()
        verify(exactly = 2) { monitor.record(capture(events)) }

        val rest = events[0]
        assertEquals("rest", rest.category)
        assertTrue(rest.detail.contains("\"requestHeaders\""))
        assertTrue(rest.detail.contains("\"responseHeaders\""))
        assertTrue(rest.detail.contains("\"x-test-header\":\"ok-value\""))
        assertTrue(rest.detail.contains("\"set-cookie\":\"sid=cookie-secret\""))
        assertTrue(rest.body!!.contains("\"requestBody\""))
        assertTrue(rest.body!!.contains("\"responseBody\""))
        assertTrue(rest.body!!.contains("\"hello\":\"world\""))
        assertTrue(rest.body!!.contains("\"device\":\"pc\""))

        val binary = events[1]
        assertEquals("data", binary.category)
        assertTrue(binary.detail.contains("\"requestHeaders\""))
        assertTrue(binary.detail.contains("\"responseHeaders\""))
        assertTrue(binary.detail.contains("\"range\":\"bytes=0-\""))
        assertTrue(binary.detail.contains("\"responseBodyOmitted\":\"binary\""))
        assertEquals(null, binary.body)
    }
}
