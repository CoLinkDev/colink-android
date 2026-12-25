package com.colink.android.network.filev4

import android.os.Environment
import android.os.StatFs
import com.colink.android.network.transfer.matchesFileChecksum
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files

class FileV4DownloadsStorage(
    private val destination: File = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
) {
    fun hasSpace(totalBytes: Long): Boolean {
        if (!destination.isDirectory && !destination.mkdirs()) return false
        return runCatching { StatFs(destination.absolutePath).availableBytes >= totalBytes }.getOrDefault(false)
    }

    fun createSession(
        sessionId: String,
        manifest: FileV4Manifest,
        authorizedTarget: File? = null,
    ): FileV4StagingSession {
        require(validateFileV4PathEntries(manifest).isEmpty()) { "Invalid transfer manifest" }
        check(destination.isDirectory || destination.mkdirs()) { "Downloads is unavailable" }
        val staging = File(destination, ".colink-partial-$sessionId")
        check(!staging.exists() && staging.mkdir()) { "Transfer staging directory already exists" }
        File(staging, ".nomedia").createNewFile()
        return FileV4StagingSession(destination, staging, manifest, authorizedTarget)
    }
}

class FileV4StagingSession internal constructor(
    private val destination: File,
    val stagingDirectory: File,
    val manifest: FileV4Manifest,
    private val authorizedTarget: File? = null,
    private val resolveEntry: (File, String) -> File = ::File,
) {
    private val failures = linkedMapOf<Int, String>()
    private val completed = hashSetOf<Int>()
    private val created = hashSetOf<Int>()
    private val checksumFailures = hashMapOf<Int, Int>()
    private val validators = hashMapOf<Int, String>()
    private val highestWrittenOffsets = LongArray(manifest.entries.size)
    private var receivedBytes = 0L
    private var publicationStarted = false

    fun prepareDirectories() {
        manifest.entries.forEachIndexed { index, entry ->
            if (entry.kind != "dir" || index in failures || ancestorFailed(index) || index in created) return@forEachIndexed
            val target = resolve(entry.path)
            if (!target.mkdir()) fail(index, "colink:transfer.name_conflict.v1")
            else {
                created += index
                completed += index
            }
        }
    }

    fun stagedLength(index: Int): Long =
        if (index in created) stagedFile(index).takeIf(File::isFile)?.length() ?: 0L else 0L

    fun openFile(index: Int, append: Boolean): OutputStream = fileV4StorageWrite {
        val entry = manifest.entries.getOrNull(index) ?: error("Manifest index is out of range")
        require(entry.kind == "file") { "Manifest entry is not a file" }
        if (index in failures || ancestorFailed(index)) throw FileV4NameConflictException()
        val file = resolve(entry.path)
        check(file.parentFile?.isDirectory == true) { "Parent directory was not prepared" }
        if (!append && index in created) restartFile(index)
        if (index !in created || !file.exists()) {
            if (!file.createNewFile()) {
                fail(index, "colink:transfer.name_conflict.v1")
                throw FileV4NameConflictException()
            }
            created += index
        }
        BoundedFileOutputStream(file, append, entry.size ?: 0) { offset ->
            recordWrittenOffset(index, offset)
        }
    }

    @Synchronized
    fun receivedBytes(): Long = receivedBytes

    @Synchronized
    private fun recordWrittenOffset(index: Int, offset: Long) {
        val maximum = manifest.entries[index].size ?: 0L
        val capped = offset.coerceIn(0L, maximum)
        val previous = highestWrittenOffsets[index]
        if (capped > previous) {
            highestWrittenOffsets[index] = capped
            receivedBytes += capped - previous
        }
    }

    fun completeFile(index: Int): Boolean {
        val entry = manifest.entries.getOrNull(index) ?: return false
        val file = resolve(entry.path)
        if (entry.kind != "file" || index !in created || index in failures || file.length() != entry.size) return false
        entry.mtime?.let(file::setLastModified)
        completed += index
        return true
    }

    @Synchronized
    fun validator(index: Int): String? = validators[index]

    @Synchronized
    fun rememberValidator(index: Int, etag: String) {
        validators[index] = etag
    }

    @Synchronized
    fun clearValidator(index: Int) {
        validators.remove(index)
    }

    fun restartFile(index: Int): Unit = fileV4StorageWrite {
        if (index in created) {
            val file = stagedFile(index)
            if (file.exists() && !file.delete()) throw IOException("Cannot restart staged file")
            created -= index
        }
        completed -= index
        clearValidator(index)
    }

    fun verifyChecksum(index: Int): Boolean {
        val checksum = manifest.entries[index].checksum ?: return false
        return checksum == "none:none" || stagedFile(index).matchesFileChecksum(checksum)
    }

    fun recordChecksumMismatch(index: Int) {
        val failures = (checksumFailures[index] ?: 0) + 1
        checksumFailures[index] = failures
        restartFile(index)
        if (failures >= 2) fail(index, "colink:transfer.checksum_mismatch.v1")
    }

    fun fail(index: Int, reason: String) {
        failures.putIfAbsent(index, reason)
        completed -= index
        val prefix = manifest.entries.getOrNull(index)?.path?.plus('/') ?: return
        manifest.entries.forEachIndexed { childIndex, child ->
            if (child.path.startsWith(prefix)) {
                failures.putIfAbsent(childIndex, reason)
                completed -= childIndex
            }
        }
        // A colliding entry does not own the existing path (possibly another entry's data).
        if (index in created) {
            resolve(manifest.entries[index].path).deleteRecursively()
            created.removeAll { createdIndex ->
                createdIndex == index || manifest.entries[createdIndex].path.startsWith(prefix)
            }
        }
    }

    fun failIncompleteFiles(reason: String) {
        manifest.entries.forEachIndexed { index, entry ->
            if (entry.kind == "file" && index !in completed && index !in failures) fail(index, reason)
        }
    }

    fun publish(): FileV4Publication {
        publicationStarted = true
        val published = mutableListOf<File>()
        var reason: String? = null
        val roots = manifest.entries.withIndex().filter { '/' !in it.value.path }
        if (authorizedTarget != null && roots.size != 1) {
            roots.forEach { fail(it.index, "colink:transfer.write_failed.v1") }
        }
        roots.forEach { (index, root) ->
            val hasSuccess = index in completed || manifest.entries.withIndex().any { (childIndex, child) ->
                child.path.startsWith("${root.path}/") && childIndex in completed
            }
            if (!hasSuccess) return@forEach
            val source = resolve(root.path)
            if (!source.exists()) return@forEach
            var candidateNumber = 0
            var publishedTarget: File? = null
            while (publishedTarget == null) {
                val target = authorizedTarget ?: File(destination, conflictName(root.path, candidateNumber++))
                try {
                    Files.move(source.toPath(), target.toPath())
                    publishedTarget = target
                } catch (_: FileAlreadyExistsException) {
                    if (authorizedTarget != null) {
                        reason = "colink:transfer.destination_exists.v1"
                        fail(index, reason)
                        break
                    }
                } catch (_: Exception) {
                    fail(index, "colink:transfer.write_failed.v1")
                    break
                }
            }
            publishedTarget?.let(published::add)
        }
        stagingDirectory.deleteRecursively()
        val fileCount = manifest.entries.count { it.kind == "file" }
        val dirCount = manifest.entries.size - fileCount
        val failedFiles = failures.keys.count { manifest.entries[it].kind == "file" }
        val failedDirs = failures.keys.count { manifest.entries[it].kind == "dir" }
        val succeededBytes = manifest.entries.withIndex().sumOf { (index, entry) ->
            if (entry.kind == "file" && index in completed && index !in failures) entry.size ?: 0 else 0
        }
        val outcome = when {
            failures.isEmpty() && published.isNotEmpty() -> "success"
            published.isNotEmpty() -> "partial"
            else -> "failed"
        }
        return FileV4Publication(
            outcome = outcome,
            published = published,
            counts = FileV4ResultCounts(
                files = fileCount,
                dirs = dirCount,
                succeededFiles = fileCount - failedFiles,
                failedFiles = failedFiles,
                failedDirs = failedDirs,
            ),
            failures = failures.entries.take(FILE_V4_MAX_FAILURES).map { FileV4Failure(it.key, it.value) },
            failuresTruncated = failures.size > FILE_V4_MAX_FAILURES,
            succeededBytes = succeededBytes,
            reason = reason,
        )
    }

    fun discard(): Boolean {
        if (publicationStarted) return false
        return stagingDirectory.deleteRecursively()
    }

    fun isComplete(index: Int): Boolean = index in completed
    fun failure(index: Int): String? = failures[index]

    private fun stagedFile(index: Int): File = resolve(manifest.entries[index].path)

    private fun resolve(path: String): File {
        val file = resolveEntry(stagingDirectory, path)
        check(file.canonicalPath.startsWith(stagingDirectory.canonicalPath + File.separator)) { "Path escaped staging" }
        return file
    }

    private fun ancestorFailed(index: Int): Boolean {
        val path = manifest.entries[index].path
        return failures.keys.any { failedIndex ->
            val failedPath = manifest.entries[failedIndex].path
            path.startsWith("$failedPath/")
        }
    }
}

internal class FileV4NameConflictException : IOException("Staged entry already exists")

data class FileV4Publication(
    val outcome: String,
    val published: List<File>,
    val counts: FileV4ResultCounts,
    val failures: List<FileV4Failure>,
    val failuresTruncated: Boolean,
    val succeededBytes: Long,
    // Kept separately because the root failure may fall outside the bounded failures list.
    val reason: String? = null,
)

private class BoundedFileOutputStream(
    file: File,
    append: Boolean,
    private val expectedSize: Long,
    private val onWritten: (Long) -> Unit,
) : OutputStream() {
    private val output = FileV4StorageOutputStream(FileOutputStream(file, append))
    private var written = if (append) file.length() else 0L

    override fun write(value: Int) {
        requireCapacity(1)
        output.write(value)
        written++
        onWritten(written)
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        requireCapacity(length)
        output.write(buffer, offset, length)
        written += length
        onWritten(written)
    }

    override fun flush() = output.flush()
    override fun close() = output.close()

    private fun requireCapacity(count: Int) {
        if (written + count > expectedSize) throw IOException("Response exceeds manifest size")
    }
}

private fun conflictName(name: String, attempt: Int): String {
    if (attempt == 0) return name
    val dot = name.lastIndexOf('.')
    return if (dot > 0) "${name.substring(0, dot)} ($attempt)${name.substring(dot)}" else "$name ($attempt)"
}

private fun validateFileV4PathEntries(manifest: FileV4Manifest): List<String> =
    manifest.entries.mapNotNull { validateFileV4Path(it.path) }
