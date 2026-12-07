package com.colink.android.network.filev4

import android.content.ContentResolver
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.text.Normalizer

interface FileV4SourceEntry {
    val manifestEntry: FileV4ManifestEntry
    fun open(): InputStream
    fun stillMatches(): Boolean
}

data class BuiltFileV4Source(
    val manifest: FileV4Manifest,
    val entries: List<FileV4SourceEntry?>,
    val skippedCount: Int,
)

class FileV4SourceBuilder(
    private val context: android.content.Context,
    private val resolver: ContentResolver,
) {
    fun fromUris(uris: List<Uri>): BuiltFileV4Source {
        require(uris.isNotEmpty()) { "No items were selected" }
        val entries = mutableListOf<FileV4SourceEntry?>()
        var skipped = 0
        uris.forEach { uri ->
            val document = fromSingleUriProviderAware(context, uri)
            if (document == null || !document.exists()) {
                skipped++
            } else {
                val name = document.name?.let { Normalizer.normalize(it, Normalizer.Form.NFC) }
                if (name == null || validateFileV4Path(name) != null) {
                    skipped++
                } else if (document.isDirectory) {
                    skipped += walkDocument(document, name, entries)
                } else if (document.isFile && document.canRead()) {
                    entries += DocumentSourceEntry(context, resolver, document.uri, fileEntry(name, document))
                } else {
                    skipped++
                }
            }
        }
        return finish(entries, skipped)
    }

    fun fromTreeUri(uri: Uri): BuiltFileV4Source {
        val root = DocumentFile.fromTreeUri(context, uri)
            ?: throw IllegalArgumentException("The selected folder is unavailable")
        val name = root.name?.let { Normalizer.normalize(it, Normalizer.Form.NFC) }
            ?: throw IllegalArgumentException("The selected folder has no name")
        require(validateFileV4Path(name) == null) { "The selected folder name cannot be transferred" }
        val entries = mutableListOf<FileV4SourceEntry?>()
        val skipped = walkDocument(root, name, entries)
        return finish(entries, skipped)
    }

    private fun walkDocument(
        document: DocumentFile,
        path: String,
        output: MutableList<FileV4SourceEntry?>,
    ): Int {
        if (!document.isDirectory || !document.canRead()) return 1
        output += StaticDirectorySourceEntry(FileV4ManifestEntry(path = path, kind = "dir"))
        var skipped = 0
        val children = runCatching { document.listFiles().toList() }.getOrElse {
            return 1
        }.sortedBy { it.name.orEmpty() }
        children.forEach { child ->
            val name = child.name?.let { Normalizer.normalize(it, Normalizer.Form.NFC) }
            val childPath = name?.let { "$path/$it" }
            if (childPath == null || validateFileV4Path(childPath) != null) {
                skipped++
            } else if (child.isDirectory && child.canRead()) {
                skipped += walkDocument(child, childPath, output)
            } else if (child.isFile && child.canRead()) {
                output += DocumentSourceEntry(context, resolver, child.uri, fileEntry(childPath, child))
            } else {
                skipped++
            }
        }
        return skipped
    }

    private fun fileEntry(path: String, document: DocumentFile) = FileV4ManifestEntry(
        path = path,
        kind = "file",
        size = document.length(),
        mtime = document.lastModified().coerceAtLeast(0),
        checksum = "none:none",
    )

    private fun finish(entries: List<FileV4SourceEntry?>, skipped: Int): BuiltFileV4Source {
        require(entries.isNotEmpty()) { "There is nothing readable to transfer" }
        require(entries.size <= FILE_V4_MAX_ENTRIES) { "The selection contains more than $FILE_V4_MAX_ENTRIES entries" }
        val manifest = FileV4Manifest(entries.map { requireNotNull(it).manifestEntry })
        require(encodeFileV4Manifest(manifest).size <= FILE_V4_MAX_MANIFEST_BYTES) { "Manifest exceeds 16 MiB" }
        val summary = buildFileV4Summary(manifest, skipped)
        require(validateFileV4Manifest(manifest, summary).isEmpty()) {
            validateFileV4Manifest(manifest, summary).first()
        }
        return BuiltFileV4Source(manifest, entries, skipped)
    }
}

fun buildFileV4Source(files: List<File>): BuiltFileV4Source {
    require(files.isNotEmpty())
    val output = mutableListOf<FileV4SourceEntry?>()
    var skipped = 0
    files.forEach { file ->
        val name = Normalizer.normalize(file.name, Normalizer.Form.NFC)
        val selected = if (java.nio.file.Files.isSymbolicLink(file.toPath())) {
            runCatching { file.toPath().toRealPath().toFile() }.getOrNull()
        } else {
            file
        }
        if (validateFileV4Path(name) != null || selected == null || !selected.exists()) {
            skipped++
        } else if (selected.isDirectory) {
            skipped += walkFile(selected, name, output)
        } else if (selected.isFile && selected.canRead()) {
            output += LocalFileSourceEntry(selected, localFileEntry(name, selected))
        } else {
            skipped++
        }
    }
    require(output.isNotEmpty()) { "There is nothing readable to transfer" }
    require(output.size <= FILE_V4_MAX_ENTRIES) { "The selection contains more than $FILE_V4_MAX_ENTRIES entries" }
    val manifest = FileV4Manifest(output.map { requireNotNull(it).manifestEntry })
    require(encodeFileV4Manifest(manifest).size <= FILE_V4_MAX_MANIFEST_BYTES) { "Manifest exceeds 16 MiB" }
    val summary = buildFileV4Summary(manifest, skipped)
    require(validateFileV4Manifest(manifest, summary).isEmpty()) { validateFileV4Manifest(manifest, summary).first() }
    return BuiltFileV4Source(manifest, output, skipped)
}

private fun walkFile(file: File, path: String, output: MutableList<FileV4SourceEntry?>): Int {
    if (!file.isDirectory || !file.canRead()) return 1
    output += StaticDirectorySourceEntry(FileV4ManifestEntry(path = path, kind = "dir"))
    var skipped = 0
    file.listFiles()?.sortedBy { it.name }?.forEach { child ->
        if (java.nio.file.Files.isSymbolicLink(child.toPath())) {
            skipped++
            return@forEach
        }
        val name = Normalizer.normalize(child.name, Normalizer.Form.NFC)
        val childPath = "$path/$name"
        if (validateFileV4Path(childPath) != null) skipped++
        else if (child.isDirectory && child.canRead()) skipped += walkFile(child, childPath, output)
        else if (child.isFile && child.canRead()) output += LocalFileSourceEntry(child, localFileEntry(childPath, child))
        else skipped++
    } ?: run { skipped++ }
    return skipped
}

private fun localFileEntry(path: String, file: File) = FileV4ManifestEntry(
    path = path,
    kind = "file",
    size = file.length(),
    mtime = file.lastModified(),
    checksum = "none:none",
)

private class StaticDirectorySourceEntry(
    override val manifestEntry: FileV4ManifestEntry,
) : FileV4SourceEntry {
    override fun open(): InputStream = error("Directories cannot be opened")
    override fun stillMatches(): Boolean = true
}

private class DocumentSourceEntry(
    private val context: android.content.Context,
    private val resolver: ContentResolver,
    private val uri: Uri,
    override val manifestEntry: FileV4ManifestEntry,
) : FileV4SourceEntry {
    override fun open(): InputStream = resolver.openInputStream(uri)
        ?: throw IllegalStateException("The source file is unavailable")

    override fun stillMatches(): Boolean {
        val current = fromSingleUriProviderAware(context, uri) ?: return false
        return current.exists() && current.isFile && current.canRead() &&
            current.length() == manifestEntry.size && current.lastModified().coerceAtLeast(0) == manifestEntry.mtime
    }
}

private class LocalFileSourceEntry(
    private val file: File,
    override val manifestEntry: FileV4ManifestEntry,
) : FileV4SourceEntry {
    override fun open(): InputStream = FileInputStream(file)
    override fun stillMatches(): Boolean = !java.nio.file.Files.isSymbolicLink(file.toPath()) &&
        file.isFile && file.canRead() && file.length() == manifestEntry.size && file.lastModified() == manifestEntry.mtime
}

private fun fromSingleUriProviderAware(
    context: android.content.Context,
    uri: Uri,
): DocumentFile? = if (android.provider.DocumentsContract.isTreeUri(uri)) {
    DocumentFile.fromTreeUri(context, uri)
} else {
    DocumentFile.fromSingleUri(context, uri)
}
