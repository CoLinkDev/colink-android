package com.colink.android.network.filev4

import android.system.ErrnoException
import android.system.OsConstants
import java.io.IOException
import java.io.OutputStream

class FileV4StorageFullException(cause: Throwable) : IOException("No space left on device", cause)

internal class FileV4WriteException(cause: IOException) : IOException("Cannot write staged file", cause)

internal fun Throwable.isFileV4StorageFull(): Boolean {
    val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
    var current: Throwable? = this
    while (current != null && seen.add(current)) {
        if (current is FileV4StorageFullException ||
            current is ErrnoException && current.errno == OsConstants.ENOSPC ||
            current is IOException && current.message?.contains("No space left on device", ignoreCase = true) == true
        ) return true
        current = current.cause
    }
    return false
}

internal inline fun <T> fileV4StorageWrite(block: () -> T): T = try {
    block()
} catch (error: IOException) {
    if (error is FileV4StorageFullException || error is FileV4NameConflictException || error is FileV4WriteException) throw error
    if (error.isFileV4StorageFull()) throw FileV4StorageFullException(error)
    throw FileV4WriteException(error)
}

internal class FileV4StorageOutputStream(private val output: OutputStream) : OutputStream() {
    override fun write(value: Int) = fileV4StorageWrite { output.write(value) }
    override fun write(buffer: ByteArray, offset: Int, length: Int) =
        fileV4StorageWrite { output.write(buffer, offset, length) }
    override fun flush() = fileV4StorageWrite { output.flush() }
    override fun close() = fileV4StorageWrite { output.close() }
}
