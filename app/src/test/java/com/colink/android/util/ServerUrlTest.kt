package com.colink.android.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerUrlTest {
    @Test
    fun normalizesHttpAndHttpsServerUrls() {
        assertEquals(
            "https://sync.example.com/api",
            normalizeServerUrl("  https://sync.example.com/api/  "),
        )
        assertEquals(
            "http://127.0.0.1:8080",
            normalizeServerUrl("http://127.0.0.1:8080/"),
        )
    }

    @Test
    fun lowercasesOnlySchemeAndHostAndPreservesRawComponents() {
        assertEquals("https://sync.colink.evative7.host", normalizeServerUrl(" HTTPS://Sync.CoLink.evative7.host/// "))
        assertEquals("https://example.test/Case%2FPath?q=Value#Anchor", normalizeServerUrl("HTTPS://EXAMPLE.TEST/Case%2FPath?q=Value#Anchor"))
        assertEquals("http://[::1]:8080", normalizeServerUrl("HTTP://[::1]:8080///"))
        assertEquals("https://User:Pass@example.test:8443/Path", normalizeServerUrl("HTTPS://User:Pass@EXAMPLE.TEST:8443/Path"))
    }

    @Test
    fun removesOnlyTheDefaultPortForEachScheme() {
        assertEquals("https://example.com", normalizeServerUrl(" HTTPS://EXAMPLE.com:443/// "))
        assertEquals("http://example.com", normalizeServerUrl(" HTTP://EXAMPLE.com:80/ "))
        assertEquals("https://example.com:8443", normalizeServerUrl("HTTPS://EXAMPLE.com:8443/"))
        assertEquals("http://example.com:8080", normalizeServerUrl("HTTP://EXAMPLE.com:8080/"))
        assertEquals("https://example.com:80", normalizeServerUrl("HTTPS://EXAMPLE.com:80/"))
        assertEquals("http://example.com:443", normalizeServerUrl("HTTP://EXAMPLE.com:443/"))
    }

    @Test
    fun preservesRawSuffixWhenRemovingOrKeepingPorts() {
        val suffixes = listOf("/Case%2FPath?q=Value%2FMore#Anchor", "?q=Value#Anchor", "#Anchor")
        for ((inputAuthority, expectedAuthority) in listOf(
            "HTTPS://EXAMPLE.com:443" to "https://example.com",
            "HTTP://EXAMPLE.com:80" to "http://example.com",
            "HTTPS://EXAMPLE.com:8443" to "https://example.com:8443",
            "HTTPS://[::1]:443" to "https://[::1]",
        )) {
            for (suffix in suffixes) {
                assertEquals(expectedAuthority + suffix, normalizeServerUrl(inputAuthority + suffix))
            }
        }
    }

    @Test
    fun rejectsUrlsWithoutAnHttpHost() {
        assertNull(normalizeServerUrl(""))
        assertNull(normalizeServerUrl("  ///  "))
        assertNull(normalizeServerUrl("https://"))
        assertNull(normalizeServerUrl("https://bad host"))
        assertNull(normalizeServerUrl("sync.example.com"))
        assertNull(normalizeServerUrl("ftp://sync.example.com"))
        assertNull(normalizeServerUrl("https:///api"))
    }
}
