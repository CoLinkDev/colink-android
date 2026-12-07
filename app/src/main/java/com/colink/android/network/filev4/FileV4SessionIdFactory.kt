package com.colink.android.network.filev4

import java.util.UUID

fun interface FileV4SessionIdFactory {
    fun create(): String
}

object RandomFileV4SessionIdFactory : FileV4SessionIdFactory {
    override fun create(): String = UUID.randomUUID().toString()
}
