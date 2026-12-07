package com.colink.android.developer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

object TrafficRedactor {
    const val MAX_BODY_CHARS = 64 * 1024
    const val MAX_CAPTURE_BYTES = 256 * 1024
    private val secretKeyParts = setOf(
        "token", "secret", "pass" + "word", "passphrase", "ticket", "signature",
        "privatekey", "otp", "authorization", "cookie", "credential",
    )
    private val exactSecretKeys = setOf("key", "nonce")
    private val urlWithQuery = Regex("([a-zA-Z][a-zA-Z0-9+.-]*://[^\\s?\\\"'<>]+)\\?[^\\s\\\"'<>]+")

    fun redactJson(json: Json, value: String): String {
        val parsed = runCatching { json.parseToJsonElement(value) }.getOrNull()
            ?: return truncate(sanitizeText(value))
        return truncate(redact(parsed).toString())
    }

    fun sanitizePath(url: okhttp3.HttpUrl): String {
        val query = url.queryParameterNames
            .filterNot(::isSecretKey)
            .flatMap { name -> url.queryParameterValues(name).map { value -> name to value } }
        return buildString {
            append(url.encodedPath)
            if (query.isNotEmpty()) {
                append('?')
                append(query.joinToString("&") { (name, value) -> "$name=$value" })
            }
        }
    }

    private fun redact(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.mapValues { (key, value) ->
            if (isSecretKey(key) || key.equals("code", ignoreCase = true) && looksLikeAuthCode(value)) {
                JsonPrimitive("[redacted]")
            } else {
                redact(value)
            }
        })
        is JsonArray -> JsonArray(element.map(::redact))
        is JsonPrimitive -> if (element.isString) JsonPrimitive(sanitizeText(element.content)) else element
        JsonNull -> element
    }

    private fun looksLikeAuthCode(value: JsonElement): Boolean =
        (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.length?.let { it >= 4 } == true

    private fun isSecretKey(key: String): Boolean {
        val normalized = normalizeKey(key)
        return normalized in exactSecretKeys || secretKeyParts.any(normalized::contains)
    }

    private fun sanitizeText(value: String): String = value.replace(urlWithQuery, "$1")
    private fun normalizeKey(key: String): String = key.lowercase().replace("_", "").replace("-", "")
    private fun truncate(value: String): String = value.take(MAX_BODY_CHARS)

    fun headersToJsonElement(headers: Iterable<Pair<String, String>>): JsonObject {
        val grouped = linkedMapOf<String, String>()
        for ((name, value) in headers) {
            val key = name.lowercase()
            grouped[key] = grouped[key]?.let { "$it, $value" } ?: value
        }
        return buildJsonObject {
            grouped.forEach { (key, value) -> put(key, JsonPrimitive(value)) }
        }
    }

    fun isBinaryContentType(contentType: String?): Boolean {
        val raw = contentType ?: return false
        val mime = raw.substringBefore(';').trim().lowercase()
        if (mime.isEmpty()) return false
        if (mime.startsWith("text/") ||
            mime == "application/json" ||
            mime.endsWith("+json") ||
            mime == "application/x-www-form-urlencoded" ||
            mime == "application/xml" ||
            mime.endsWith("+xml")
        ) {
            return false
        }
        return mime.startsWith("image/") ||
            mime.startsWith("audio/") ||
            mime.startsWith("video/") ||
            mime.startsWith("font/") ||
            mime == "application/octet-stream" ||
            mime == "application/x-tar" ||
            mime == "application/zip" ||
            mime == "application/gzip" ||
            mime == "application/pdf" ||
            mime == "application/vnd.android.package-archive" ||
            mime.startsWith("multipart/")
    }

    fun parseTextBodyElement(
        json: Json,
        bytes: ByteArray,
        contentType: String?,
    ): JsonElement? {
        if (bytes.isEmpty() || isBinaryContentType(contentType)) return null
        val bounded = if (bytes.size > MAX_CAPTURE_BYTES) bytes.copyOfRange(0, MAX_CAPTURE_BYTES) else bytes
        val text = runCatching { bounded.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
            ?: return null
        if (text.isBlank()) return null
        if (bytes.size <= MAX_CAPTURE_BYTES) {
            runCatching { json.parseToJsonElement(text) }.getOrNull()?.let { return it }
        }
        return JsonPrimitive(text)
    }

    fun httpDetailJson(
        requestHeaders: JsonObject? = null,
        responseHeaders: JsonObject? = null,
        extra: Map<String, JsonElement> = emptyMap(),
    ): String = buildJsonObject {
        extra.forEach { (key, value) -> put(key, value) }
        requestHeaders?.let { put("requestHeaders", it) }
        responseHeaders?.let { put("responseHeaders", it) }
    }.toString()

    fun httpBodyJson(
        requestBody: JsonElement? = null,
        responseBody: JsonElement? = null,
    ): String? {
        if (requestBody == null && responseBody == null) return null
        return buildJsonObject {
            requestBody?.let { put("requestBody", it) }
            responseBody?.let { put("responseBody", it) }
        }.toString()
    }
}
