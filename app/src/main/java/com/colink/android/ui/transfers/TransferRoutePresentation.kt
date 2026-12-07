package com.colink.android.ui.transfers

internal fun shouldShowTransferRoute(route: String, status: String): Boolean =
    route != "pending" || status !in setOf("completed", "partial", "failed", "cancelled", "rejected", "unconfirmed")
