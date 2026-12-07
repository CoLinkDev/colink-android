package com.colink.android.util

import android.content.Context
import com.colink.android.R
import io.mockk.every
import io.mockk.mockk
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.w3c.dom.Element

class ProtocolReasonFormatterTest {
    private val transferResources = mapOf(
        "checksum_mismatch" to R.string.err_transfer_checksum_mismatch,
        "destination_exists" to R.string.err_transfer_destination_exists,
        "generic" to R.string.err_transfer_generic,
        "interrupted" to R.string.err_transfer_interrupted,
        "manifest_invalid" to R.string.err_transfer_manifest_invalid,
        "name_conflict" to R.string.err_transfer_name_conflict,
        "no_route" to R.string.err_transfer_no_route,
        "offer_expired" to R.string.err_transfer_offer_expired,
        "peer_unreachable" to R.string.err_transfer_peer_unreachable,
        "route_failed" to R.string.err_transfer_route_failed,
        "route_unsupported" to R.string.err_transfer_route_unsupported,
        "source_changed" to R.string.err_transfer_source_changed,
        "storage_full" to R.string.err_transfer_storage_full,
        "user_cancelled" to R.string.err_transfer_user_cancelled,
        "user_rejected" to R.string.err_transfer_user_rejected,
        "write_failed" to R.string.err_transfer_write_failed,
    )

    @Test
    fun all16TransferCodesUseTheirTranslatedResourceInAllEightLocales() {
        assertEquals(16, transferResources.size)
        for (locale in listOf("values", "values-zh-rCN", "values-ja", "values-ko", "values-zh-rTW", "values-de", "values-es", "values-ru")) {
            val strings = readStrings(locale)
            val context = mockk<Context>()
            transferResources.forEach { (code, resource) ->
                every { context.getString(resource) } returns strings.getValue("err_transfer_$code")
            }
            transferResources.forEach { (code, _) ->
                val reason = "colink:transfer.$code.v1"
                val formatted = ProtocolReasonFormatter.format(context, reason)
                assertEquals("$locale / $code", strings.getValue("err_transfer_$code"), formatted)
                assertFalse("$locale / $code", formatted.isBlank())
                assertNotEquals(reason, formatted)
            }
            for (unknown in listOf("colink:transfer.future.v1", "colink:unknown.reason.v2", "colink:")) {
                assertEquals(strings.getValue("err_transfer_generic"), ProtocolReasonFormatter.format(context, unknown))
            }
        }
    }

    @Test
    fun plainTextAndEmptyReasonsKeepExistingBehavior() {
        val context = mockk<Context>()
        for (reason in listOf("No space left", "网络错误", "custom:failure", " colink:transfer.generic.v1")) {
            assertEquals(reason, ProtocolReasonFormatter.format(context, reason))
        }
        for (reason in listOf(null, "", "  ")) assertEquals("", ProtocolReasonFormatter.format(context, reason))
    }

    @Test
    fun existingNonTransferProtocolMappingsRemainLocalized() {
        val context = mockk<Context>()
        every { context.getString(R.string.err_handshake_signature_invalid) } returns "Signature invalid"
        every { context.getString(R.string.err_pairing_timeout) } returns "Pairing timed out"
        assertEquals("Signature invalid", ProtocolReasonFormatter.format(context, "colink:auth.signature_invalid.v1"))
        assertEquals("Pairing timed out", ProtocolReasonFormatter.format(context, "colink:pairing.timeout.v1"))
    }

    private fun readStrings(locale: String): Map<String, String> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$locale/strings.xml"))
        val nodes = document.getElementsByTagName("string")
        return (0 until nodes.length).associate { index ->
            val element = nodes.item(index) as Element
            element.getAttribute("name") to element.textContent
        }
    }
}
