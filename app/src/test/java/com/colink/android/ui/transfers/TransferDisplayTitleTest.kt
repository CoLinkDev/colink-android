package com.colink.android.ui.transfers

import android.content.res.Resources
import com.colink.android.R
import com.colink.android.domain.model.FileTransfer
import com.colink.android.domain.model.FileTransferDirection
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Test

class TransferDisplayTitleTest {
    private val resources = mockk<Resources>().apply {
        every { getString(R.string.unnamed_file) } returns "Unnamed file"
        every { getString(R.string.transfer_names_separator) } returns ", "
        every { getString(R.string.transfer_title_names, any<String>(), any<String>()) } answers {
            val args = secondArg<Array<out Any>>()
            "${args[0]} (${args[1]})"
        }
        every { getString(R.string.transfer_title_names_more, any<String>(), any<String>()) } answers {
            val args = secondArg<Array<out Any>>()
            "${args[0]} (${args[1]}, …)"
        }
        every { getQuantityString(R.plurals.transfer_file_count, any(), any<Int>()) } answers {
            val count = secondArg<Int>()
            assertEquals(count, (thirdArg<Array<out Any>>()).single())
            if (count == 1) "$count file" else "$count files"
        }
        every { getQuantityString(R.plurals.transfer_folder_count, any(), any<Int>()) } answers {
            val count = secondArg<Int>()
            assertEquals(count, (thirdArg<Array<out Any>>()).single())
            if (count == 1) "$count folder" else "$count folders"
        }
    }

    @Test
    fun singleFileKeepsItsExactName() {
        assertEquals(" photo.jpg ", transfer(" photo.jpg ").displayTitle(resources))
        verify(exactly = 0) { resources.getQuantityString(any(), any(), *anyVararg()) }
    }

    @Test
    fun singleFolderIncludesFileCountAndUsesSingularResource() {
        assertEquals("photos · 1 file", transfer("photos", files = 1, dirs = 1).displayTitle(resources))
    }

    @Test
    fun emptyFolderIncludesZeroFiles() {
        assertEquals("empty · 0 files", transfer("empty", files = 0, dirs = 1).displayTitle(resources))
    }

    @Test
    fun multipleFilesOmitFolderCountAndRawName() {
        assertEquals("2 files", transfer("a.txt +1", files = 2, top = 2).displayTitle(resources))
    }

    @Test
    fun multipleEmptyFoldersOmitFileCount() {
        assertEquals("2 folders", transfer("a +1", files = 0, dirs = 2, top = 2).displayTitle(resources))
    }

    @Test
    fun mixedSelectionIncludesBothCounts() {
        assertEquals("3 files · 1 folder", transfer("a.txt +1", files = 3, dirs = 1, top = 2).displayTitle(resources))
    }

    @Test
    fun blankNamesUseLocalizedFallbackForFilesAndFolders() {
        assertEquals("Unnamed file", transfer("").displayTitle(resources))
        assertEquals("Unnamed file · 2 files", transfer("  ", files = 2, dirs = 1).displayTitle(resources))
    }

    @Test
    fun twoItemsIncludeOrderedNames() {
        assertEquals("2 files (a.txt, b.png)", transfer("a.txt +1", files = 2, top = 2)
            .copy(topLevelNames = listOf("a.txt", "b.png")).displayTitle(resources))
    }

    @Test
    fun moreThanTwoItemsShowOnlyFirstTwoNamesAndEllipsis() {
        assertEquals("5 files (a.txt, b.png, …)", transfer("a.txt +4", files = 5, top = 5)
            .copy(topLevelNames = listOf("a.txt", "b.png", "hidden.txt")).displayTitle(resources))
    }

    @Test
    fun mixedSelectionAppendsNamesAfterBothCounts() {
        assertEquals("3 files · 1 folder (a.txt, photos)", transfer("a.txt +1", files = 3, dirs = 1, top = 2)
            .copy(topLevelNames = listOf("a.txt", "photos")).displayTitle(resources))
    }

    private fun transfer(name: String, files: Int = 1, dirs: Int = 0, top: Int = 1) = FileTransfer(
        sessionId = "session", deviceId = "peer", direction = FileTransferDirection.Incoming,
        fileName = name, fileSize = 7, fileCount = files, dirCount = dirs, topLevelCount = top, topLevelNames = emptyList(),
        transferredBytes = 0, totalChunks = 0, status = "offered", checksum = "none:none",
        route = "pending", localUri = null, error = null, createdAt = 0, updatedAt = 0,
    )
}
