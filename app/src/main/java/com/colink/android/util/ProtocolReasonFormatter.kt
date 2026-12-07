package com.colink.android.util

import android.content.Context
import com.colink.android.R

object ProtocolReasonFormatter {
    fun format(context: Context, reason: String?): String {
        if (reason.isNullOrBlank()) return ""
        if (!reason.startsWith("colink:")) return reason
        
        return when (reason) {
            "colink:transfer.checksum_mismatch.v1" -> context.getString(R.string.err_transfer_checksum_mismatch)
            "colink:transfer.destination_exists.v1" -> context.getString(R.string.err_transfer_destination_exists)
            "colink:transfer.generic.v1" -> context.getString(R.string.err_transfer_generic)
            "colink:transfer.interrupted.v1" -> context.getString(R.string.err_transfer_interrupted)
            "colink:transfer.manifest_invalid.v1" -> context.getString(R.string.err_transfer_manifest_invalid)
            "colink:transfer.name_conflict.v1" -> context.getString(R.string.err_transfer_name_conflict)
            "colink:transfer.no_route.v1" -> context.getString(R.string.err_transfer_no_route)
            "colink:transfer.offer_expired.v1" -> context.getString(R.string.err_transfer_offer_expired)
            "colink:transfer.peer_unreachable.v1" -> context.getString(R.string.err_transfer_peer_unreachable)
            "colink:transfer.route_failed.v1" -> context.getString(R.string.err_transfer_route_failed)
            "colink:transfer.route_unsupported.v1" -> context.getString(R.string.err_transfer_route_unsupported)
            "colink:transfer.source_changed.v1" -> context.getString(R.string.err_transfer_source_changed)
            "colink:transfer.storage_full.v1" -> context.getString(R.string.err_transfer_storage_full)
            "colink:transfer.user_cancelled.v1" -> context.getString(R.string.err_transfer_user_cancelled)
            "colink:transfer.user_rejected.v1" -> context.getString(R.string.err_transfer_user_rejected)
            "colink:transfer.write_failed.v1" -> context.getString(R.string.err_transfer_write_failed)
            "colink:auth.signature_invalid.v1" -> context.getString(R.string.err_handshake_signature_invalid)
            "colink:auth.key_changed.v1" -> context.getString(R.string.err_handshake_key_changed)
            "colink:pairing.user_rejected.v1" -> context.getString(R.string.err_handshake_user_rejected)
            "colink:pairing.cancelled.v1" -> context.getString(R.string.err_pairing_cancelled)
            "colink:pairing.timeout.v1" -> context.getString(R.string.err_pairing_timeout)
            "colink:pairing.connection_closed.v1" -> context.getString(R.string.err_pairing_connection_closed)
            "colink:pairing.pair_string_invalid.v1",
            "colink:pairing.identity_mismatch.v1",
            -> context.getString(R.string.err_pair_qr_invalid)
            "colink:pairing.pair_string_expired.v1" -> context.getString(R.string.err_pair_qr_expired)
            "colink:pairing.pair_string_unavailable.v1" -> context.getString(R.string.err_pair_qr_unavailable)
            "colink:pairing.device_unavailable.v1" -> context.getString(R.string.err_pair_qr_device_unavailable)
            "colink:pairing.already_trusted.v1" -> context.getString(R.string.err_pair_qr_already_paired)
            "colink:pairing.local_identity_unavailable.v1" -> context.getString(R.string.err_pair_qr_not_ready)
            else -> context.getString(R.string.err_transfer_generic)
        }
    }
}
