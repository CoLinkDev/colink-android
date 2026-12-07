package com.colink.android.developer

import com.colink.android.network.tunnel.NodeListener
import com.colink.android.network.tunnel.TunnelException
import com.colink.android.network.tunnel.TunnelNodeTermination
import com.colink.android.network.tunnel.tunnelNodeCloseKind
import io.mockk.mockk
import io.netty.buffer.Unpooled
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.http.DefaultHttpContent
import io.netty.handler.codec.http.DefaultHttpRequest
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpVersion
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class TransportFaultTest {
    @Test
    fun cutsApplyToBothDirectionsOnEachTransportAndResetCounters() {
        DataRouteTarget.entries.forEach { target ->
            listOf(false, true).forEach { writing ->
                val manager = DeveloperFaultManager()
                manager.setDataCut(DataCutFault(target, threshold = 2, armed = true))
                var disconnected = false
                TransportFaultSession(manager, target) { disconnected = true }.use { session ->
                    assertThrows(IOException::class.java) {
                        if (writing) session.output(ByteArrayOutputStream()).write(byteArrayOf(1, 2))
                        else session.input(ByteArrayInputStream(byteArrayOf(1, 2))).read(ByteArray(2))
                    }
                }
                assertTrue(disconnected)
                assertEquals(1, manager.state.value.cut(target).fired)
                assertFalse(manager.state.value.cut(target).armed)
                manager.resetAll()
                assertEquals(0, manager.state.value.cut(target).fired)
            }
        }
    }

    @Test
    fun everyAttemptCutsAgainAndOneTransportCannotConsumeTheOtherFault() {
        val manager = DeveloperFaultManager()
        manager.setDataCut(DataCutFault(DataRouteTarget.Tunnel, threshold = 1, repeat = FaultRepeat.EveryAttempt, armed = true))
        TransportFaultSession(manager, DataRouteTarget.Lan) { fail() }.use { it.output(ByteArrayOutputStream()).write(1) }
        repeat(2) {
            TransportFaultSession(manager, DataRouteTarget.Tunnel) {}.use { session ->
                assertThrows(IOException::class.java) { session.output(ByteArrayOutputStream()).write(1) }
            }
        }
        assertEquals(2, manager.state.value.tunnelDataCut.fired)
        assertTrue(manager.state.value.tunnelDataCut.armed)
    }

    @Test
    fun disabledHooksPassThroughAllTransports() {
        val manager = DeveloperFaultManager()
        assertFalse(manager.failSend(true, "file.v4.offer"))
        assertFalse(manager.failSend(false, "message.v1.text"))
        assertNull(manager.serverFailure("/api/v1/devices"))
        assertNull(manager.tunnelRestFailure(TunnelRestOperation.Cancel))
        assertNull(manager.nodeFailure(NodeFaultMode.Connect))
        DataRouteTarget.entries.forEach { target ->
            val output = ByteArrayOutputStream()
            TransportFaultSession(manager, target) { fail() }.use { session ->
                session.output(output).write(byteArrayOf(1, 2, 3))
                assertEquals(1, session.input(ByteArrayInputStream(byteArrayOf(1))).read())
            }
            assertArrayEquals(byteArrayOf(1, 2, 3), output.toByteArray())
        }
    }

    @Test
    fun envelopeFaultsMatchPrefixCountAndResetIndependently() {
        val manager = DeveloperFaultManager()
        manager.setSendFailure(true, EnvelopeSendFault("file.v4.", 2))
        assertFalse(manager.failSend(true, "message.v1.text"))
        assertFalse(manager.failSend(false, "file.v4.offer"))
        repeat(2) { assertTrue(manager.failSend(true, "file.v4.offer")) }
        assertFalse(manager.failSend(true, "file.v4.offer"))
        assertEquals(2, manager.state.value.lanSend.fired)
        manager.setSendFailure(false, EnvelopeSendFault(remaining = 1))
        assertTrue(manager.failSend(false, "message.v1.text"))
        assertEquals(1, manager.state.value.cloudSend.fired)
        manager.resetAll()
        assertEquals(DeveloperFaultState(), manager.state.value)
    }

    @Test
    fun allInjectedNodeCloseCodesUseTheRealTerminationClassification() = runBlocking {
        (listOf(1000, 1003, 1008, 1009) + (4001..4009)).forEach { code ->
            val manager = DeveloperFaultManager()
            manager.setTunnelNode(TunnelNodeFault(NodeFaultMode.CloseAfterPairing, code, 1))
            val listener = NodeListener(manager)
            val socket = mockk<okhttp3.WebSocket>(relaxed = true)
            listener.attach(socket)
            listener.onMessage(socket, "{\"type\":\"paired\"}")
            val stream = listener.awaitPaired()
            val termination = stream.awaitTermination()
            if (code == 1000) assertEquals(TunnelNodeTermination.Normal, termination)
            else {
                assertEquals(TunnelNodeTermination.Abnormal(code, tunnelNodeCloseKind(code)), termination)
                val error = assertThrows(TunnelException.NodeClosed::class.java) { stream.getInputStream().read() }
                assertEquals(code, error.code)
                assertTrue(error.isRetryable)
            }
            assertEquals(0, manager.state.value.tunnelNode.remaining)
            assertEquals(1, manager.state.value.tunnelNode.fired)
        }
    }

    @Test
    fun serverFaultsUseRealHttpAndTimeoutTypesAndExcludeTunnelCalls() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("ok"))
            val manager = DeveloperFaultManager()
            val client = OkHttpClient.Builder().addInterceptor(ServerFaultInterceptor(manager)).build()
            manager.setServerApi(ServerApiFault(error = ServerFaultError.Http401, remaining = 1))
            assertNull(manager.serverFailure("/api/v1/tunnels/availability"))
            client.newCall(Request.Builder().url(server.url("/api/v1/devices")).build()).execute().use { assertEquals(401, it.code) }
            assertEquals(0, server.requestCount)
            assertEquals(1, manager.state.value.serverApi.fired)
            client.newCall(Request.Builder().url(server.url("/api/v1/devices")).build()).execute().use { assertEquals(200, it.code) }
            assertEquals(1, server.requestCount)
            manager.setServerApi(ServerApiFault(error = ServerFaultError.Timeout, remaining = 1))
            assertThrows(SocketTimeoutException::class.java) { client.newCall(Request.Builder().url(server.url("/api/v1/devices")).build()).execute() }
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun lanHttpReceiverCutsThroughOkHttpAndServerCutsThroughNetty() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("payload"))
            val manager = DeveloperFaultManager()
            manager.setDataCut(DataCutFault(threshold = 2, armed = true))
            val client = OkHttpClient.Builder().addInterceptor(LanHttpFaultInterceptor(manager)).build()
            assertThrows(IOException::class.java) {
                client.newCall(Request.Builder().url(server.url("/data")).build()).execute().use { it.body!!.string() }
            }
            assertEquals(1, manager.state.value.lanDataCut.fired)
        }
        val manager = DeveloperFaultManager()
        manager.setDataCut(DataCutFault(threshold = 2, armed = true))
        val channel = EmbeddedChannel(LanHttpFaultHandler(manager))
        channel.writeInbound(DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/arbitrary-feature"))
        try { channel.writeOutbound(DefaultHttpContent(Unpooled.wrappedBuffer(byteArrayOf(1, 2)))) } catch (_: IOException) { }
        assertFalse(channel.isActive)
        assertEquals(1, manager.state.value.lanDataCut.fired)
        channel.finishAndReleaseAll()
    }
}
