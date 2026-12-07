package com.colink.android.network.tunnel

import com.colink.android.crypto.KeyManager
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class TunnelRequestSignerTest {
    private val signer = TunnelRequestSigner(KeyManager())
    private val identity = TunnelRequestIdentity(
        accountId = ACCOUNT_ID,
        deviceId = DEVICE_ID,
        publicKey = PUBLIC_KEY,
        privateKey = Base64.getEncoder().encodeToString(SEED_HEX.hexToBytes()),
    )
    private val nonceBytes = ByteArray(16) { it.toByte() }

    @Test
    fun allocationVectorMatchesInputAndSignatureByteForByte() {
        val body = ALLOCATION_BODY.encodeToByteArray()
        val headers = signer.sign(
            method = "POST",
            target = "/api/v1/tunnels",
            identity = identity,
            body = body,
            timestampMillis = TIMESTAMP,
            nonceBytes = nonceBytes,
        )
        val input = signer.signingInput(
            method = "POST",
            target = "/api/v1/tunnels",
            accountId = ACCOUNT_ID,
            deviceId = DEVICE_ID,
            timestamp = TIMESTAMP.toString(),
            nonce = NONCE,
            keyId = KEY_ID,
            body = body,
        )

        assertArrayEquals(ALLOCATION_INPUT.encodeToByteArray(), input)
        assertEquals(DEVICE_ID, headers.deviceId)
        assertEquals(TIMESTAMP.toString(), headers.timestamp)
        assertEquals(NONCE, headers.nonce)
        assertEquals(KEY_ID, headers.keyId)
        assertEquals(ALLOCATION_SIGNATURE, headers.signature)
    }

    @Test
    fun cancelVectorMatchesInputAndSignatureByteForByte() {
        val target = "/api/v1/tunnels/a1c2d3e4-f5a6-4b7c-8d9e-0f1a2b3c4d5e"
        val headers = signer.sign(
            method = "DELETE",
            target = target,
            identity = identity,
            body = ByteArray(0),
            timestampMillis = TIMESTAMP,
            nonceBytes = nonceBytes,
        )
        val input = signer.signingInput(
            method = "DELETE",
            target = target,
            accountId = ACCOUNT_ID,
            deviceId = DEVICE_ID,
            timestamp = TIMESTAMP.toString(),
            nonce = NONCE,
            keyId = KEY_ID,
            body = ByteArray(0),
        )

        assertArrayEquals(CANCEL_INPUT.encodeToByteArray(), input)
        assertEquals(CANCEL_SIGNATURE, headers.signature)
    }

    @Test
    fun serverTimeUpdatesOnlyTheInMemorySigningOffset() {
        val clock = FakeClock(wall = 1_000, monotonic = 50)
        signer.updateServerTime(1_400, clock)

        val headers = signer.sign(
            method = "GET",
            target = "/api/v1/tunnels/availability",
            identity = identity,
            body = ByteArray(0),
            clock = clock,
            nonceBytes = nonceBytes,
        )

        assertEquals(400, signer.currentClockOffsetMillis())
        assertEquals("1400", headers.timestamp)
        assertEquals(50, clock.monotonicTimeMillis())
    }

    private class FakeClock(
        private val wall: Long,
        private val monotonic: Long,
    ) : TunnelClock {
        override fun wallTimeMillis(): Long = wall
        override fun monotonicTimeMillis(): Long = monotonic
    }

    private fun String.hexToBytes(): ByteArray =
        chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private companion object {
        const val SEED_HEX = "0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20"
        const val PUBLIC_KEY = "ebVWLo/mVPlAeLES6KmLp5AfhTrmlb7X4OORC60ElmQ="
        const val ACCOUNT_ID = "550e8400-e29b-41d4-a716-446655440000"
        const val DEVICE_ID = "660e8400-e29b-41d4-a716-446655440001"
        const val TIMESTAMP = 1_764_563_400_123L
        const val NONCE = "AAECAwQFBgcICQoLDA0ODw"
        const val KEY_ID = "sha256:65b60673d6ed884bf01c2c222d82ada0740f29ac3355d6a925c81f17f47a27b8"
        const val ALLOCATION_BODY = "{\"peerDeviceId\":\"770e8400-e29b-41d4-a716-446655440002\",\"requestId\":\"0b7d9c3e-2a41-4f6e-8c5d-7e9f1a2b3c4d\"}"
        const val ALLOCATION_INPUT = "colink-device-request-v1\nPOST\n/api/v1/tunnels\n$ACCOUNT_ID\n$DEVICE_ID\n$TIMESTAMP\n$NONCE\n$KEY_ID\n45bd4c12a67aa39bcd467c52f0fa04f464da14e00dd653f5be82c3ab22d20b14"
        const val ALLOCATION_SIGNATURE = "uV-8Mzvg5ykEeaH5z5LA458cTYXxNxg0LgSHXC_KZwBBcRIRN2UOvcmegSxx-VUh6htoDgh3bkpmUaeh8shlCg"
        const val CANCEL_INPUT = "colink-device-request-v1\nDELETE\n/api/v1/tunnels/a1c2d3e4-f5a6-4b7c-8d9e-0f1a2b3c4d5e\n$ACCOUNT_ID\n$DEVICE_ID\n$TIMESTAMP\n$NONCE\n$KEY_ID\ne3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        const val CANCEL_SIGNATURE = "J4CZm0azP0amTm9JhNHXelxq_GABuWZ5QnIkGufGAgDrigXq2WIUbieod8B12vffUWV_SJnme1Swr5moWmHPDA"
    }
}
