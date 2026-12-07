package com.colink.android.network.filev4

import android.system.ErrnoException
import android.system.OsConstants
import io.mockk.mockk
import java.io.IOException
import java.io.OutputStream
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FileV4StorageErrorsTest {
    @Test
    fun localIoErrorsAreWrappedAtOpenWriteFlushAndClose() {
        val failure = IOException("permission denied")
        val output = FileV4StorageOutputStream(object : OutputStream() {
            override fun write(value: Int): Unit = throw failure
            override fun flush(): Unit = throw failure
            override fun close(): Unit = throw failure
        })
        val operations = listOf<() -> Unit>(
            { fileV4StorageWrite { throw failure } },
            { output.write(1) }, { output.write(byteArrayOf(1)) }, { output.flush() }, { output.close() },
        )
        operations.forEach { operation ->
            assertSame(failure, assertThrows(FileV4WriteException::class.java, operation).cause)
        }
    }

    @Test
    fun storageClassificationPreservesConflictFullCancellationAndExistingWrapper() {
        val errors = listOf(
            FileV4NameConflictException(), FileV4StorageFullException(IOException()),
            FileV4WriteException(IOException()), kotlinx.coroutines.CancellationException("cancelled"),
        )
        errors.forEach { error ->
            assertSame(error, assertThrows(error.javaClass) { fileV4StorageWrite { throw error } })
        }
    }

    @Test
    fun recognizesNestedErrnoAndIOExceptionMessageButNotOtherErrors() {
        val errno = mockk<ErrnoException>(relaxed = true)
        ErrnoException::class.java.getField("errno").setInt(errno, OsConstants.ENOSPC)
        assertTrue(IOException("write failed", errno).isFileV4StorageFull())
        assertTrue(IOException("write failed", IOException("No space left on device")).isFileV4StorageFull())
        assertFalse(IOException("connection reset").isFileV4StorageFull())
    }

    @Test
    fun wrapsStorageWritesFlushAndCloseWithoutLosingCause() {
        val full = IOException("No space left on device")
        val output = FileV4StorageOutputStream(object : OutputStream() {
            override fun write(value: Int): Unit = throw full
            override fun flush(): Unit = throw full
            override fun close(): Unit = throw full
        })
        listOf<() -> Unit>({ output.write(1) }, { output.write(byteArrayOf(1)) }, { output.flush() }, { output.close() }).forEach { operation ->
            assertSame(full, assertThrows(FileV4StorageFullException::class.java, operation).cause)
        }
    }
}
