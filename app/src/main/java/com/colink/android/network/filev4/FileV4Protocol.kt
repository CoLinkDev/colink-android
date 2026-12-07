package com.colink.android.network.filev4

import com.colink.android.network.transfer.isValidFileChecksum
import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

const val FILE_V4_OFFER = "file.v4.offer"
const val FILE_V4_ACCEPT = "file.v4.accept"
const val FILE_V4_REJECT = "file.v4.reject"
const val FILE_V4_READY = "file.v4.ready"
const val FILE_V4_ROUTE = "file.v4.route"
const val FILE_V4_ROUTE_FAILED = "file.v4.route-failed"
const val FILE_V4_CANCEL = "file.v4.cancel"
const val FILE_V4_RESULT = "file.v4.result"
const val FILE_V4_PROGRESS = "file.v4.progress"
const val FILE_V4_RECEIPT = "file.v4.receipt"
const val FILE_V4_MIN_BUSINESS_MINOR = 19
const val FILE_V4_MAX_ENTRIES = 100_000
const val FILE_V4_MAX_MANIFEST_BYTES = 16 * 1024 * 1024
const val FILE_V4_MAX_FAILURES = 1_000

internal val FILE_V4_MANIFEST_JSON = Json {
    encodeDefaults = true
    explicitNulls = false
    ignoreUnknownKeys = true
}

fun encodeFileV4Manifest(manifest: FileV4Manifest): ByteArray =
    FILE_V4_MANIFEST_JSON.encodeToString(manifest).encodeToByteArray()

@Serializable
data class FileV4TopLevel(
    val name: String,
    val kind: String,
    val size: Long,
)

@Serializable
data class FileV4Summary(
    val topLevelCount: Int,
    val topLevel: List<FileV4TopLevel>,
    val fileCount: Int,
    val dirCount: Int,
    val totalBytes: Long,
    val skippedCount: Int,
)

@Serializable
data class FileV4OfferPayload(
    val sessionId: String,
    val messageId: String,
    val summary: FileV4Summary,
)

@Serializable
data class FileV4AcceptPayload(
    val sessionId: String,
    val messageId: String,
    val transferToken: String,
)

@Serializable
data class FileV4RejectPayload(
    val sessionId: String,
    val messageId: String,
    val reason: String,
    val message: String,
    val details: JsonObject? = null,
)

@Serializable
data class FileV4ReadyPayload(
    val sessionId: String,
    val messageId: String,
    val certFingerprint: String,
    val routes: List<String>,
)

@Serializable
data class FileV4RoutePayload(
    val sessionId: String,
    val messageId: String,
    val kind: String,
    val tunnelId: String? = null,
    val attempt: Int,
)

@Serializable
data class FileV4RouteFailedPayload(
    val sessionId: String,
    val messageId: String,
    val tunnelId: String? = null,
    val reason: String,
    val message: String,
)

@Serializable
data class FileV4CancelPayload(
    val sessionId: String,
    val messageId: String,
    val reason: String,
    val message: String,
    val details: JsonObject? = null,
)

@Serializable
data class FileV4ResultCounts(
    val files: Int,
    val dirs: Int,
    val succeededFiles: Int,
    val failedFiles: Int,
    val failedDirs: Int,
)

@Serializable
data class FileV4Failure(
    val index: Int,
    val reason: String,
)

@Serializable
data class FileV4ResultPayload(
    val sessionId: String,
    val messageId: String,
    val outcome: String,
    val reason: String? = null,
    val message: String? = null,
    val counts: FileV4ResultCounts,
    val failures: List<FileV4Failure>,
    val failuresTruncated: Boolean,
)

@Serializable
data class FileV4ProgressPayload(
    val sessionId: String,
    val receivedBytes: Long,
)

@Serializable
data class FileV4ReceiptPayload(
    val sessionId: String,
    val messageId: String,
    val unknownSession: Boolean? = null,
)

@Serializable
data class FileV4Manifest(val entries: List<FileV4ManifestEntry>)

@Serializable
data class FileV4ManifestEntry(
    val path: String,
    val kind: String,
    val size: Long? = null,
    val mtime: Long? = null,
    val checksum: String? = null,
)

fun validateFileV4Manifest(manifest: FileV4Manifest, summary: FileV4Summary): List<String> {
    val errors = mutableListOf<String>()
    if (manifest.entries.isEmpty()) errors += "manifest is empty"
    if (manifest.entries.size > FILE_V4_MAX_ENTRIES) errors += "manifest has too many entries"
    val seen = hashSetOf<String>()
    val filePaths = hashSetOf<String>()
    val directoryPaths = hashSetOf<String>()
    manifest.entries.forEachIndexed { index, entry ->
        val pathError = validateFileV4Path(entry.path)
        if (pathError != null) errors += "entry $index: $pathError"
        val folded = foldFileV4Path(entry.path)
        if (!seen.add(folded)) errors += "entry $index conflicts with an earlier path"
        val parentSegments = entry.path.split('/').dropLast(1)
        var parent = ""
        parentSegments.forEach { segment ->
            parent = if (parent.isEmpty()) segment else "$parent/$segment"
            val foldedParent = foldFileV4Path(parent)
            when {
                foldedParent in filePaths -> errors += "entry $index is below a file"
                foldedParent !in directoryPaths -> errors += "entry $index has a missing or out-of-order directory"
            }
        }
        when (entry.kind) {
            "file" -> {
                if (entry.size == null || entry.size < 0 || entry.mtime == null ||
                    entry.checksum == null || !isValidFileChecksum(entry.checksum)
                ) {
                    errors += "entry $index has invalid file metadata"
                }
                filePaths += folded
            }
            "dir" -> {
                if (entry.size != null || entry.mtime != null || entry.checksum != null) {
                    errors += "entry $index has file metadata on a directory"
                }
                directoryPaths += folded
            }
            else -> errors += "entry $index has invalid kind"
        }
    }
    val topLevel = manifest.entries.filter { '/' !in it.path }
    val files = manifest.entries.filter { it.kind == "file" }
    val dirs = manifest.entries.filter { it.kind == "dir" }
    if (topLevel.size != summary.topLevelCount) errors += "top-level count does not match offer"
    if (files.size != summary.fileCount) errors += "file count does not match offer"
    if (dirs.size != summary.dirCount) errors += "directory count does not match offer"
    val totalBytes = fileV4SizeSum(files)
    if (totalBytes == null) errors += "total bytes overflow"
    else if (totalBytes != summary.totalBytes) errors += "total bytes do not match offer"
    val actualTop = topLevel.take(32).map { root ->
        FileV4TopLevel(
            name = root.path,
            kind = root.kind,
            size = if (root.kind == "file") root.size ?: 0 else fileV4SizeSum(
                files.filter { it.path.startsWith("${root.path}/") },
            ) ?: Long.MIN_VALUE,
        )
    }
    if (actualTop != summary.topLevel) errors += "top-level summary does not match manifest"
    return errors.distinct()
}

fun validateFileV4Path(path: String): String? {
    if (path.isEmpty() || path.startsWith('/') || path.endsWith('/') || '\\' in path) return "invalid relative path"
    if (Normalizer.normalize(path, Normalizer.Form.NFC) != path) return "path is not NFC"
    if (path.toByteArray(Charsets.UTF_8).size > 1024) return "path is too long"
    val segments = path.split('/')
    if (segments.size !in 1..64) return "path has an invalid segment count"
    for (segment in segments) {
        val bytes = segment.toByteArray(Charsets.UTF_8).size
        if (bytes !in 1..255 || segment == "." || segment == "..") return "invalid path segment"
        if (segment.endsWith('.') || segment.endsWith(' ')) return "path segment has an invalid suffix"
        if (segment.any { it.code in 0..31 || it.code == 127 || it in "\\:*?\"<>|" }) return "path segment has invalid characters"
        val base = segment.substringBefore('.').uppercase(Locale.ROOT)
        if (base in setOf("CON", "PRN", "AUX", "NUL") ||
            base.matches(Regex("COM[1-9]|LPT[1-9]"))) return "path segment is a reserved device name"
    }
    return null
}

fun foldFileV4Path(path: String): String = buildString(path.length) {
    Normalizer.normalize(path, Normalizer.Form.NFC).forEach { character ->
        append(if (character in 'A'..'Z') character.lowercaseChar() else character)
    }
}

fun buildFileV4Summary(manifest: FileV4Manifest, skippedCount: Int): FileV4Summary {
    val files = manifest.entries.filter { it.kind == "file" }
    val dirs = manifest.entries.filter { it.kind == "dir" }
    val top = manifest.entries.filter { '/' !in it.path }
    val totalBytes = requireNotNull(fileV4SizeSum(files)) { "Transfer size exceeds the protocol limit" }
    return FileV4Summary(
        topLevelCount = top.size,
        topLevel = top.take(32).map { root ->
            FileV4TopLevel(
                root.path,
                root.kind,
                if (root.kind == "file") root.size ?: 0 else requireNotNull(
                    fileV4SizeSum(files.filter { it.path.startsWith("${root.path}/") }),
                ) { "Transfer size exceeds the protocol limit" },
            )
        },
        fileCount = files.size,
        dirCount = dirs.size,
        totalBytes = totalBytes,
        skippedCount = skippedCount,
    )
}

private fun fileV4SizeSum(entries: List<FileV4ManifestEntry>): Long? =
    runCatching {
        entries.fold(0L) { total, entry -> Math.addExact(total, entry.size ?: 0) }
    }.getOrNull()

fun isFileV4Control(type: String): Boolean = type.startsWith("file.v4.")

fun isFileV4Reliable(type: String): Boolean =
    isFileV4Control(type) && type != FILE_V4_RECEIPT && type != FILE_V4_PROGRESS

enum class FileTransferSelection { V4, V3, V2, Unsupported }

fun selectFileTransferVersion(
    peerBusinessVersion: String?,
    hasV4Route: Boolean,
    topLevelCount: Int,
    containsDirectory: Boolean,
): FileTransferSelection {
    val rawParts = peerBusinessVersion?.split('.')
    val parts = rawParts
        ?.takeIf { it.size == 3 }
        ?.map { it.toIntOrNull() }
        ?.takeIf { values -> values.all { it != null && it >= 0 } }
        ?.map { requireNotNull(it) }
        ?.takeIf { it[0] == 1 }
    if (parts != null && parts[1] >= FILE_V4_MIN_BUSINESS_MINOR && hasV4Route) return FileTransferSelection.V4
    if (topLevelCount != 1 || containsDirectory) return FileTransferSelection.Unsupported
    return when {
        parts != null && parts[1] >= 15 -> FileTransferSelection.V3
        parts != null -> FileTransferSelection.V2
        else -> FileTransferSelection.Unsupported
    }
}
