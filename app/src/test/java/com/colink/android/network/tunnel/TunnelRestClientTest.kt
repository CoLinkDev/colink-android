package com.colink.android.network.tunnel

import com.colink.android.crypto.KeyManager
import com.colink.android.data.local.db.entity.TrafficEventEntity
import com.colink.android.data.remote.ApiResultCallAdapterFactory
import com.colink.android.data.remote.api.TunnelApi
import com.colink.android.developer.DeveloperFaultManager
import com.colink.android.developer.TrafficMonitor
import com.colink.android.developer.TunnelRestFault
import com.colink.android.developer.TunnelRestFaultError
import com.colink.android.developer.TunnelRestOperation
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit

class TunnelRestClientTest {
    private lateinit var server: MockWebServer
    private lateinit var api: TunnelApi
    private lateinit var client: TunnelRestClient
    private val json = Json { ignoreUnknownKeys = true }
    private val keyManager = KeyManager()
    private val keyPair = keyManager.generateKeyPair()
    private val identity = TunnelRequestIdentity(ACCOUNT_ID, DEVICE_ID, keyPair.publicKey, keyPair.privateKey)
    private val clock = FakeClock(wall = 1_764_563_400_123, monotonic = 10_000)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val retrofit = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient())
            .addCallAdapterFactory(ApiResultCallAdapterFactory(json))
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
        api = retrofit.create(TunnelApi::class.java)
        client = TunnelRestClient(
            api,
            json,
            TunnelRequestSigner(keyManager),
        ).also { it.clock = clock }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun injectedRestFailureRecordsTunnelTrafficWithoutNetworkCall() = runBlocking {
        val faults = DeveloperFaultManager().apply {
            setTunnelRest(
                TunnelRestFault(
                    operation = TunnelRestOperation.Availability,
                    error = TunnelRestFaultError.Code7001,
                    remaining = 1,
                ),
            )
        }
        val monitor = mockk<TrafficMonitor>(relaxed = true)
        every { monitor.isRecording() } returns true
        client = TunnelRestClient(api, json, TunnelRequestSigner(keyManager), faults, monitor)
        val events = mutableListOf<TrafficEventEntity>()

        val failure = runCatching { client.availability(baseUrl(), TOKEN, identity) }.exceptionOrNull()

        assertTrue(failure is TunnelException.Server)
        verify(exactly = 1) { monitor.record(capture(events)) }
        assertEquals("tunnel", events.single().category)
        assertEquals("GET /api/v1/tunnels/availability", events.single().kind)
        assertEquals("7001", events.single().status)
        assertEquals("{\"injected\":true}", events.single().detail)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun allFourEndpointsAreSignedAndCarryNoDeviceIdParameter() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"available":true},"message":"ok"}"""))
        server.enqueue(MockResponse().setBody(ticketEnvelope("allocation-ticket", 30_000, 120_000)))
        server.enqueue(MockResponse().setBody(ticketEnvelope("peer-ticket", 45_000, 110_000)))
        server.enqueue(MockResponse().setBody("""{"code":0,"data":null,"message":"ok"}"""))

        client.availability(baseUrl(), TOKEN, identity)
        allocate(maxAttempts = 1)
        ticket()
        cancel()

        val availability = server.takeRequest()
        val allocation = server.takeRequest()
        val ticket = server.takeRequest()
        val cancel = server.takeRequest()
        listOf(availability, allocation, ticket, cancel).forEach(::assertSigned)
        assertEquals("GET", availability.method)
        assertEquals("/api/v1/tunnels/availability", availability.path)
        assertEquals("POST", allocation.method)
        assertEquals("/api/v1/tunnels", allocation.path)
        assertEquals(ALLOCATION_BODY, allocation.body.readUtf8())
        assertEquals("POST", ticket.method)
        assertEquals("/api/v1/tunnels/$TUNNEL_ID/tickets", ticket.path)
        assertEquals(0, ticket.bodySize)
        assertEquals("DELETE", cancel.method)
        assertEquals("/api/v1/tunnels/$TUNNEL_ID", cancel.path)
        assertNull(cancel.requestUrl?.query)
        assertTrue(listOf(allocation, ticket, cancel).none { it.body.readUtf8().contains("deviceId") })
        assertTrue(listOf(availability, allocation, ticket, cancel).none {
            it.getHeader("Content-Encoding") != null
        })
    }

    @Test
    fun nodeUrlSchemeFollowsServerTransportAndRejectsCredentialsOrFragments() = runBlocking {
        server.enqueue(MockResponse().setBody(ticketEnvelope("allocation-ticket", 30_000, 120_000, "ws://node.example/tunnel/v1")))
        server.enqueue(MockResponse().setBody(ticketEnvelope("peer-ticket", 30_000, 120_000, "wss://node.example/tunnel/v1")))

        val allocation = allocate(maxAttempts = 1)
        val ticket = ticket()
        assertEquals("ws://node.example/tunnel/v1", allocation.nodeUrl)
        assertTrue(allocation.allowPlainWs)
        assertEquals("wss://node.example/tunnel/v1", ticket.nodeUrl)
        assertTrue(ticket.allowPlainWs)

        assertTrue(tunnelServerAllowsPlainWs("http://server.example"))
        assertTrue(!tunnelServerAllowsPlainWs("https://server.example"))
        requireAllowedNodeUrl("wss://node.example/tunnel/v1", allowPlainWs = false)
        requireAllowedNodeUrl("wss://node.example/tunnel/v1", allowPlainWs = true)
        assertTrue(runCatching { requireAllowedNodeUrl("ws://node.example/tunnel/v1", false) }.exceptionOrNull() is TunnelException.InvalidResponse)
        assertTrue(runCatching { requireAllowedNodeUrl("ws://user@node.example/tunnel/v1", true) }.exceptionOrNull() is TunnelException.InvalidResponse)
        assertTrue(runCatching { requireAllowedNodeUrl("ws://node.example/tunnel/v1#fragment", true) }.exceptionOrNull() is TunnelException.InvalidResponse)
    }

    @Test
    fun invalidEnvelopeIsNonRetryable() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"tunnelId":7},"message":"ok"}"""))

        val error = runCatching { allocate(maxAttempts = 1) }.exceptionOrNull()

        assertTrue(error is TunnelException.InvalidResponse)
        assertTrue(!requireNotNull(error as TunnelException).isRetryable)
    }

    @Test
    fun transportRetryUsesSameBodyAndRequestIdButFreshNonceAndSignature() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setBody(ticketEnvelope("second-ticket", 30_000, 120_000)))

        val allocation = allocate(maxAttempts = 2)

        assertEquals(REQUEST_ID, allocation.requestId)
        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals(ALLOCATION_BODY, first.body.readUtf8())
        assertEquals(ALLOCATION_BODY, second.body.readUtf8())
        assertNotEquals(first.getHeader("CoLink-Nonce"), second.getHeader("CoLink-Nonce"))
        assertNotEquals(first.getHeader("CoLink-Signature"), second.getHeader("CoLink-Signature"))
    }

    @Test
    fun relativeDurationsBecomeDeadlinesFromResponseReceiptMonotonicTime() = runBlocking {
        server.enqueue(MockResponse().setBody(ticketEnvelope("allocation-ticket", 30_000, 120_000)))
        server.enqueue(MockResponse().setBody(ticketEnvelope("peer-ticket", 45_000, 110_000)))

        val allocation = allocate(maxAttempts = 1)
        clock.monotonic = 20_000
        val ticket = ticket()

        assertEquals(40_000, allocation.ticketDeadlineMillis)
        assertEquals(130_000, allocation.exchangeDeadlineMillis)
        assertEquals(10_000, allocation.receivedAtMonotonicMillis)
        assertEquals(30_000, allocation.ticketExpiresInMs)
        assertEquals(120_000, allocation.exchangeExpiresInMs)
        assertEquals(65_000, ticket.ticketDeadlineMillis)
        assertEquals(130_000, ticket.exchangeDeadlineMillis)
    }

    @Test
    fun availabilityMapsSupportedAndUnsupportedResponses() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"available":true},"message":"ok"}"""))
        val supported = client.availability(baseUrl(), TOKEN, identity) as TunnelAvailabilityResult.Supported
        assertTrue(supported.availability.available)

        for (status in listOf(404, 405)) {
            server.enqueue(MockResponse().setResponseCode(status).setBody("not a CoLink envelope"))
            assertSame(TunnelAvailabilityResult.Unsupported, client.availability(baseUrl(), TOKEN, identity))
        }
    }

    @Test
    fun everyDocumentedRestErrorCodeHasTypedMappingAndClockSkewData() = runBlocking {
        val cases = listOf(
            RestError(1030, 401, TunnelServerError.UNAUTHORIZED),
            RestError(2010, 404, TunnelServerError.DEVICE_NOT_FOUND),
            RestError(2020, 400, TunnelServerError.DEVICE_SIGNATURE_INVALID),
            RestError(2021, 409, TunnelServerError.DEVICE_KEY_OUT_OF_SYNC),
            RestError(2022, 400, TunnelServerError.DEVICE_CLOCK_SKEW),
            RestError(3001, 429, TunnelServerError.RATE_LIMITED),
            RestError(4001, 400, TunnelServerError.INVALID_REQUEST),
            RestError(4002, 400, TunnelServerError.INVALID_REQUEST),
            RestError(7001, 503, TunnelServerError.TUNNEL_UNAVAILABLE),
            RestError(7002, 400, TunnelServerError.UNKNOWN),
            RestError(7003, 400, TunnelServerError.INVALID_PEER),
            RestError(7004, 404, TunnelServerError.TUNNEL_NOT_FOUND),
            RestError(7005, 410, TunnelServerError.TICKET_EXCHANGE_CLOSED),
            RestError(7006, 503, TunnelServerError.TUNNEL_NODE_UNAVAILABLE),
            RestError(7007, 429, TunnelServerError.TUNNEL_QUOTA_EXCEEDED),
            RestError(7008, 409, TunnelServerError.REQUEST_ID_CONFLICT),
            RestError(7009, 409, TunnelServerError.TUNNEL_ALREADY_PAIRED),
        )
        for (case in cases) {
            val data = if (case.code == 2022) "{\"serverTimeMs\":1764563400999}" else "null"
            server.enqueue(
                MockResponse().setResponseCode(case.httpStatus)
                    .setBody("""{"code":${case.code},"data":$data,"message":"failure"}"""),
            )
            val error = runCatching { allocate(maxAttempts = 1) }.exceptionOrNull() as TunnelException.Server
            assertEquals(case.code, error.code)
            assertEquals(case.httpStatus, error.httpStatus)
            assertEquals(case.kind, error.kind)
            val nonRetryable = case.kind in setOf(
                TunnelServerError.INVALID_PEER,
                TunnelServerError.REQUEST_ID_CONFLICT,
                TunnelServerError.DEVICE_SIGNATURE_INVALID,
                TunnelServerError.DEVICE_KEY_OUT_OF_SYNC,
                TunnelServerError.DEVICE_CLOCK_SKEW,
            )
            assertEquals(!nonRetryable, error.isRetryable)
            if (case.code == 2022) assertEquals(1_764_563_400_999, error.serverTimeMillis)
        }
    }

    @Test
    fun signatureFailureAndReceivedServerErrorsAreNotTransportRetried() = runBlocking {
        for (code in listOf(2020, 2021, 2022, 7001)) {
            val status = if (code == 2021) 409 else if (code == 7001) 503 else 400
            val data = if (code == 2022) "{\"serverTimeMs\":1764563400999}" else "null"
            server.enqueue(MockResponse().setResponseCode(status).setBody(
                """{"code":$code,"data":$data,"message":"failure"}""",
            ))
            runCatching { allocate(maxAttempts = 3) }
        }
        assertEquals(4, server.requestCount)
    }

    @Test
    fun bare404And405RemainUnsupportedForEveryEndpoint() = runBlocking {
        for (status in listOf(404, 405)) {
            server.enqueue(MockResponse().setResponseCode(status))
            val unsupported = runCatching { allocate(1) }.exceptionOrNull()
            assertSame(TunnelException.UnsupportedCapability, unsupported)
            assertTrue(!requireNotNull(unsupported as TunnelException).isRetryable)
            server.enqueue(MockResponse().setResponseCode(status))
            assertSame(TunnelException.UnsupportedCapability, runCatching { ticket() }.exceptionOrNull())
            server.enqueue(MockResponse().setResponseCode(status))
            assertSame(TunnelException.UnsupportedCapability, runCatching { cancel() }.exceptionOrNull())
        }
    }

    private fun assertSigned(request: RecordedRequest) {
        assertEquals("Bearer $TOKEN", request.getHeader("Authorization"))
        assertEquals(DEVICE_ID, request.getHeader("CoLink-Device-Id"))
        assertEquals(clock.wall.toString(), request.getHeader("CoLink-Timestamp"))
        assertTrue(requireNotNull(request.getHeader("CoLink-Nonce")).isNotBlank())
        assertTrue(requireNotNull(request.getHeader("CoLink-Key-Id")).startsWith("sha256:"))
        assertTrue(requireNotNull(request.getHeader("CoLink-Signature")).isNotBlank())
    }

    private suspend fun allocate(maxAttempts: Int): TunnelAllocation = client.allocate(
        serverUrl = baseUrl(), accessToken = TOKEN, identity = identity,
        peerDeviceId = PEER_ID, requestId = REQUEST_ID, maxAttempts = maxAttempts,
    )

    private suspend fun ticket(): TunnelTicket = client.ticket(
        serverUrl = baseUrl(), accessToken = TOKEN, identity = identity, tunnelId = TUNNEL_ID,
    )

    private suspend fun cancel() = client.cancel(
        serverUrl = baseUrl(), accessToken = TOKEN, identity = identity, tunnelId = TUNNEL_ID,
    )

    private fun ticketEnvelope(
        ticket: String,
        ticketMs: Long,
        exchangeMs: Long,
        nodeUrl: String = "wss://node.example/tunnel/v1",
    ) =
        """{"code":0,"data":{"tunnelId":"$TUNNEL_ID","nodeUrl":"$nodeUrl","ticket":"$ticket","ticketExpiresInMs":$ticketMs,"exchangeExpiresInMs":$exchangeMs},"message":"ok"}"""

    private fun baseUrl(): String = server.url("/").toString()

    private data class RestError(val code: Int, val httpStatus: Int, val kind: TunnelServerError)

    private class FakeClock(
        var wall: Long,
        var monotonic: Long,
    ) : TunnelClock {
        override fun wallTimeMillis(): Long = wall
        override fun monotonicTimeMillis(): Long = monotonic
    }

    private companion object {
        const val TOKEN = "access-token"
        const val ACCOUNT_ID = "550e8400-e29b-41d4-a716-446655440000"
        const val DEVICE_ID = "660e8400-e29b-41d4-a716-446655440001"
        const val PEER_ID = "770e8400-e29b-41d4-a716-446655440002"
        const val REQUEST_ID = "0b7d9c3e-2a41-4f6e-8c5d-7e9f1a2b3c4d"
        const val TUNNEL_ID = "a1c2d3e4-f5a6-4b7c-8d9e-0f1a2b3c4d5e"
        const val ALLOCATION_BODY = "{\"peerDeviceId\":\"$PEER_ID\",\"requestId\":\"$REQUEST_ID\"}"
    }
}
