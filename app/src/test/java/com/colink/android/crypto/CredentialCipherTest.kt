package com.colink.android.crypto

import java.util.Base64
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

class CredentialCipherTest {
    @Test
    fun randomIvRoundTripAndAuthenticatedTamperRejection() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = AesGcmCredentialCipher { key }
        val first = cipher.encrypt("https://a.test", "密码🔐")
        val second = cipher.encrypt("https://a.test", "密码🔐")
        assertNotEquals(first, second)
        assertEquals("密码🔐", cipher.decrypt("https://a.test", first))
        assertTrue(runCatching { cipher.decrypt("https://b.test", first) }.isFailure)
        val tampered = Base64.getDecoder().decode(first)
        tampered[tampered.lastIndex] = (tampered.last().toInt() xor 1).toByte()
        assertTrue(runCatching {
            cipher.decrypt("https://a.test", Base64.getEncoder().encodeToString(tampered))
        }.isFailure)
        assertTrue(runCatching { cipher.decrypt("https://a.test", "not-base64") }.isFailure)
        assertTrue(runCatching { cipher.decrypt("https://a.test", "AA==") }.isFailure)
        val replacementKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        assertTrue(runCatching { AesGcmCredentialCipher { replacementKey }.decrypt("https://a.test", first) }.isFailure)
    }
}
