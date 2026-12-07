package com.colink.android.network.filev4

import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PublicDownloadsStorageTest {
    @Test
    fun appOwnedDownloadsTreeSupportsStagingResumeAndPublication() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            assertFalse(
                "Verification must run without the all-files access app-op",
                Environment.isExternalStorageManager(),
            )
        }

        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        assertTrue(downloads.isDirectory || downloads.mkdirs())
        val suffix = UUID.randomUUID().toString()
        val staging = File(downloads, ".colink-partial-$suffix")
        val baseDirectoryName = "colink-v4-storage-$suffix"
        val baseFileName = "colink-v4-storage-$suffix.bin"
        val conflictDirectory = File(downloads, baseDirectoryName)
        val publishedDirectory = File(downloads, "$baseDirectoryName (1)")
        val conflictFile = File(downloads, baseFileName)
        val publishedFile = File(downloads, "${baseFileName.removeSuffix(".bin")} (1).bin")

        try {
            assertTrue(staging.mkdirs())
            assertTrue(File(staging, ".nomedia").createNewFile())

            val stagedDirectory = File(staging, baseDirectoryName)
            val emptyDirectory = File(stagedDirectory, "empty")
            assertTrue(emptyDirectory.mkdirs())
            val resumedFile = File(stagedDirectory, "nested/resumed.bin")
            assertTrue(resumedFile.parentFile!!.mkdirs())
            FileOutputStream(resumedFile).use { it.write(byteArrayOf(1, 2, 3)) }
            FileOutputStream(resumedFile, true).use { it.write(byteArrayOf(4, 5, 6)) }
            assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), resumedFile.readBytes())

            val stagedFile = File(staging, baseFileName)
            stagedFile.writeBytes(byteArrayOf(7, 8, 9))

            // Existing empty directories and files must remain untouched while publication picks
            // the next conflict-free top-level name.
            assertTrue(conflictDirectory.mkdirs())
            conflictFile.writeText("existing")
            assertFalse(publishedDirectory.exists())
            assertFalse(publishedFile.exists())
            assertTrue(stagedDirectory.renameTo(publishedDirectory))
            assertTrue(stagedFile.renameTo(publishedFile))

            assertTrue(conflictDirectory.isDirectory)
            assertEquals("existing", conflictFile.readText())
            assertTrue(File(publishedDirectory, "empty").isDirectory)
            assertArrayEquals(
                byteArrayOf(1, 2, 3, 4, 5, 6),
                File(publishedDirectory, "nested/resumed.bin").readBytes(),
            )
            assertArrayEquals(byteArrayOf(7, 8, 9), publishedFile.readBytes())

            val scanned = scanFile(File(publishedDirectory, "nested/resumed.bin"))
            assertNotNull(scanned)
            context.contentResolver.query(
                checkNotNull(scanned),
                arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )!!.use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("resumed.bin", cursor.getString(0))
            }
        } finally {
            staging.deleteRecursively()
            conflictDirectory.deleteRecursively()
            publishedDirectory.deleteRecursively()
            conflictFile.delete()
            publishedFile.delete()
        }
    }

    private fun scanFile(file: File): android.net.Uri? {
        val latch = CountDownLatch(1)
        var result: android.net.Uri? = null
        MediaScannerConnection.scanFile(
            InstrumentationRegistry.getInstrumentation().targetContext,
            arrayOf(file.absolutePath),
            null,
        ) { _, uri ->
            result = uri
            latch.countDown()
        }
        assertTrue("MediaStore scan timed out", latch.await(10, TimeUnit.SECONDS))
        return result
    }
}
