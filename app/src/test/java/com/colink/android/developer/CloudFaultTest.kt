package com.colink.android.developer

import com.colink.android.network.cloud.CloudWebSocketClient
import com.colink.android.network.message.CloudClientEnvelope
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.Assert.*
import org.junit.Test

class CloudFaultTest {
    @Test
    fun dropUsesNetworkFailureListenerAndRelayFaultUsesSendFalsePath() {
        val faults = DeveloperFaultManager()
        val socket = mockk<WebSocket>(relaxed = true)
        val callback = slot<WebSocketListener>()
        val client = mockk<OkHttpClient> {
            every { newWebSocket(any(), capture(callback)) } returns socket
        }
        val listener = mockk<CloudWebSocketClient.Listener>(relaxed = true)
        val cloud = CloudWebSocketClient(client, Json, mockk(relaxed = true), faults)
        cloud.connect("wss://example.test/ws", listener)
        every { socket.cancel() } answers { callback.captured.onFailure(socket, IOException("network lost"), null) }
        assertTrue(cloud.dropConnection())
        verify(exactly = 1) { listener.onClosed("network lost") }
        every { socket.send(any<String>()) } returns true
        val envelope = CloudClientEnvelope(id = "id", type = "relay", to = "peer", payload = buildJsonObject { put("type", "file.v4.offer") })
        faults.setSendFailure(false, EnvelopeSendFault("file.v4.", 1))
        assertFalse(cloud.send(envelope))
        assertEquals(1, faults.state.value.cloudSend.fired)
        assertTrue(cloud.send(envelope))
        verify(exactly = 1) { socket.send(any<String>()) }
        faults.resetAll()
        assertTrue(cloud.send(envelope))
    }
}
