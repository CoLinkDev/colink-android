package com.colink.android.developer

import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrafficRedactorTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun redactsSecretsRecursivelyAndTruncatesBodies() {
        val redacted = TrafficRedactor.redactJson(
            json,
            """{"token":"one","nested":{"privateKey":"two","name":"kept"},"items":[{"signature":"three"}]}""",
        )

        assertFalse(redacted.contains("one"))
        assertFalse(redacted.contains("two"))
        assertFalse(redacted.contains("three"))
        assertTrue(redacted.contains("[redacted]"))
        assertTrue(redacted.contains("kept"))

        val truncated = TrafficRedactor.redactJson(json, "x".repeat(TrafficRedactor.MAX_BODY_CHARS + 100))
        assertTrue(truncated.length <= TrafficRedactor.MAX_BODY_CHARS)
    }

    @Test
    fun redactsFileOfferAndNestedCredentialNamesBySubstring() {
        val redacted = TrafficRedactor.redactJson(
            json,
            """{"type":"file.v4.offer","transferToken":"offer-secret","nested":{"accessToken":"access-secret","refreshToken":"refresh-secret","devicePrivateKey":"private-secret"}}""",
        )

        assertFalse(redacted.contains("offer-secret"))
        assertFalse(redacted.contains("access-secret"))
        assertFalse(redacted.contains("refresh-secret"))
        assertFalse(redacted.contains("private-secret"))
        assertTrue(redacted.contains("file.v4.offer"))
    }

    @Test
    fun stripsSecretQueriesFromNonJsonErrorsAndJsonStrings() {
        val nonJson = TrafficRedactor.redactJson(
            json,
            "connection failed for https://node.example/connect?ticket=ticket-secret&safe=value",
        )
        val jsonValue = TrafficRedactor.redactJson(
            json,
            """{"error":"failed at https://node.example/connect?ticket=ticket-secret"}""",
        )

        assertFalse(nonJson.contains("ticket-secret"))
        assertFalse(nonJson.contains("?ticket="))
        assertFalse(jsonValue.contains("ticket-secret"))
        assertTrue(nonJson.contains("https://node.example/connect"))
    }

    @Test
    fun stripsSensitiveQueryParametersWithoutDroppingSafeOnes() {
        val path = TrafficRedactor.sanitizePath(
            "https://server.example/api?token=temporary-value&page=2".toHttpUrl(),
        )

        assertEquals("/api?page=2", path)
    }

    private fun assertEquals(expected: String, actual: String) {
        org.junit.Assert.assertEquals(expected, actual)
    }
}
