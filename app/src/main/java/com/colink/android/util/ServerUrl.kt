package com.colink.android.util

import java.net.URI
import java.util.Locale

fun normalizeServerUrl(value: String): String? {
    val normalized = value.trim().trimEnd('/')
    if (normalized.isBlank()) {
        return null
    }

    val uri = runCatching { URI(normalized) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    val host = uri.host?.lowercase(Locale.ROOT)
    if (scheme !in setOf("http", "https") || host.isNullOrBlank()) {
        return null
    }
    // Preserve raw path/query/fragment escaping and case when rebuilding the authority.
    val defaultPort = if (scheme == "http") 80 else 443
    val authority = buildString {
        uri.rawUserInfo?.let { append(it).append('@') }
        append(host)
        if (uri.port != -1 && uri.port != defaultPort) append(':').append(uri.port)
    }
    // Slice using the original authority length, including any default port removed above.
    return "$scheme://$authority" + normalized.substringAfter("://").substring(uri.rawAuthority.length)
}
