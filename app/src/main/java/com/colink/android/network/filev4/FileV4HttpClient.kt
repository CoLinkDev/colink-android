package com.colink.android.network.filev4

import com.colink.android.developer.DeveloperFaultManager
import com.colink.android.network.tls.Sha256PinHostnameVerifier
import com.colink.android.network.tls.createPinnedClientSslContext
import com.colink.android.network.tls.parseSha256Fingerprint
import com.colink.android.network.tunnel.TunnelException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.TlsVersion
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream

class FileV4HttpClient @Inject constructor(
    private val baseClient: OkHttpClient,
    private val developerFaultManager: DeveloperFaultManager? = null,
) {
    fun directClient(fingerprint: String): OkHttpClient {
        val expected = parseSha256Fingerprint(fingerprint, requirePrefix = true)
        val (sslContext, trustManager) = createPinnedClientSslContext(fingerprint)
        return baseClient.newBuilder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier(Sha256PinHostnameVerifier(expected))
            .connectionSpecs(listOf(FILE_V4_TLS_SPEC))
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .apply { developerFaultManager?.let { addInterceptor(com.colink.android.developer.LanHttpFaultInterceptor(it)) } }
            .build()
    }

    suspend fun fetchManifest(
        client: OkHttpClient,
        origin: String,
        sessionId: String,
        token: String,
        summary: FileV4Summary,
    ): FileV4Manifest = withContext(Dispatchers.IO) {
        val request = authorizedRequest("$origin/transfer/v4/$sessionId/manifest", token).build()
        client.newCall(request).execute().use { response ->
            if (response.code != 200) throw IOException("Manifest returned HTTP ${response.code}")
            val body = response.body ?: throw IOException("Manifest response has no body")
            val bytes = readBounded(body.byteStream(), FILE_V4_MAX_MANIFEST_BYTES)
            val text = runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }
                .getOrElse { throw FileV4ManifestException("Manifest is not valid UTF-8") }
            if (text.startsWith('\uFEFF')) throw FileV4ManifestException("Manifest must not contain a BOM")
            val manifest = runCatching {
                FILE_V4_MANIFEST_JSON.decodeFromString(FileV4Manifest.serializer(), text)
            }
                .getOrElse { throw FileV4ManifestException(it.message ?: "Manifest is invalid") }
            val errors = validateFileV4Manifest(manifest, summary)
            if (errors.isNotEmpty()) throw FileV4ManifestException(errors.first())
            manifest
        }
    }

    suspend fun download(
        client: OkHttpClient,
        origin: String,
        sessionId: String,
        token: String,
        staging: FileV4StagingSession,
        onDataActivity: () -> Unit = {},
        onProgress: suspend (Long) -> Unit,
    ) = withContext(Dispatchers.IO) {
        staging.prepareDirectories()
        var lastProgressAt = 0L
        suspend fun emitProgress(force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (force || now - lastProgressAt >= PROGRESS_INTERVAL_MILLIS) {
                lastProgressAt = now
                onProgress(staging.receivedBytes())
            }
        }
        var batchFrom = 0
        while (batchFrom < staging.manifest.entries.size) {
            while (
                batchFrom < staging.manifest.entries.size &&
                staging.manifest.entries[batchFrom].let { it.kind != "file" || (it.size ?: Long.MAX_VALUE) >= BATCH_FILE_BYTES }
            ) batchFrom++
            if (batchFrom >= staging.manifest.entries.size) break
            var batchTo = batchFrom
            var fileCount = 0
            var batchBytes = 0L
            while (batchTo < staging.manifest.entries.size) {
                val entry = staging.manifest.entries[batchTo]
                if (entry.kind == "file") {
                    val size = entry.size ?: break
                    if (size >= BATCH_FILE_BYTES || fileCount >= BATCH_MAX_FILES || batchBytes + size > BATCH_MAX_BYTES) break
                    fileCount++
                    batchBytes += size
                }
                batchTo++
            }
            if (fileCount > 0) try {
                downloadBatch(client, origin, sessionId, token, staging, batchFrom, batchTo, onDataActivity) {
                    emitProgress()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: FileV4StorageFullException) {
                throw error
            } catch (error: TunnelException) {
                throw error
            } catch (error: SSLException) {
                throw error
            } catch (error: SocketTimeoutException) {
                throw error
            } catch (error: SocketException) {
                throw error
            } catch (_: Exception) {
                // Unsupported or incomplete batches fall back to individual requests.
            }
            batchFrom = maxOf(batchTo, batchFrom + 1)
        }
        if (staging.receivedBytes() > 0) emitProgress(force = true)
        staging.manifest.entries.forEachIndexed { index, entry ->
            if (entry.kind != "file" || staging.failure(index) != null) return@forEachIndexed
            val expected = requireNotNull(entry.size)
            while (!staging.isComplete(index) && staging.failure(index) == null) try {
                var offset = staging.stagedLength(index)
                if (offset >= expected) {
                    staging.restartFile(index)
                    offset = 0
                }
                val requestValidator = if (offset > 0) staging.validator(index) else null
                if (offset > 0 && requestValidator == null) {
                    staging.restartFile(index)
                    offset = 0
                }
                val request = authorizedRequest("$origin/transfer/v4/$sessionId/files/$index", token)
                    .apply {
                        if (offset > 0 && requestValidator != null) {
                            header("Range", "bytes=$offset-")
                            header("If-Range", requestValidator)
                        }
                    }
                    .build()
                client.newCall(request).execute().use { response ->
                    when (response.code) {
                        410 -> {
                            staging.fail(index, "colink:transfer.source_changed.v1")
                            return@use
                        }
                        200, 206 -> Unit
                        else -> throw IOException("File $index returned HTTP ${response.code}")
                    }
                    val body = response.body ?: throw IOException("File $index response has no body")
                    val responseValidator = response.header("ETag")?.takeIf(::isStrongEtag)
                    if (response.code == 206) {
                        val expectedLength = expected - offset
                        val expectedRange = "bytes $offset-${expected - 1}/$expected"
                        if (response.header("Content-Range") != expectedRange ||
                            body.contentLength().let { it >= 0 && it != expectedLength }
                        ) {
                            throw IOException("File $index returned an invalid range")
                        }
                        if (requestValidator == null || responseValidator != requestValidator) {
                            staging.restartFile(index)
                            throw IOException("File $index returned a mismatched validator")
                        }
                    }
                    val append = response.code == 206 && offset > 0
                    if (!append && offset > 0) {
                        staging.restartFile(index)
                        offset = 0
                    }
                    staging.openFile(index, append).use { output ->
                        if (responseValidator != null) {
                            staging.rememberValidator(index, responseValidator)
                        } else {
                            staging.clearValidator(index)
                        }
                        body.byteStream().use { input ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            var fileBytes = offset
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                output.write(buffer, 0, read)
                                fileBytes += read
                                emitProgress(force = fileBytes == expected)
                            }
                        }
                    }
                    if (!staging.completeFile(index)) throw IOException("File $index ended before its manifest size")
                    if (!staging.verifyChecksum(index)) {
                        staging.recordChecksumMismatch(index)
                        emitProgress(force = true)
                    } else {
                        onDataActivity()
                    }
                }
            } catch (_: FileV4NameConflictException) {
                break
            } catch (_: FileV4WriteException) {
                staging.fail(index, "colink:transfer.write_failed.v1")
                break
            }
        }
    }

    suspend fun downloadBatch(
        client: OkHttpClient,
        origin: String,
        sessionId: String,
        token: String,
        staging: FileV4StagingSession,
        from: Int,
        to: Int,
        onDataActivity: () -> Unit = {},
        onProgress: suspend () -> Unit = {},
    ) = withContext(Dispatchers.IO) {
        val request = authorizedRequest(
            "$origin/transfer/v4/$sessionId/batch?from=$from&to=$to",
            token,
        ).build()
        client.newCall(request).execute().use { response ->
            if (response.code != 200) throw IOException("Batch returned HTTP ${response.code}")
            val expectedByPath = (from until to).associateBy { staging.manifest.entries[it].path }
            val seen = hashSetOf<Int>()
            val body = response.body ?: throw IOException("Batch response has no body")
            TarArchiveInputStream(body.byteStream()).use { tar ->
                var archiveEntry = tar.nextEntry as? TarArchiveEntry
                while (archiveEntry != null) {
                    val index = expectedByPath[archiveEntry.name]
                        ?: throw IOException("Batch contains an unexpected path")
                    val manifestEntry = staging.manifest.entries[index]
                    if (manifestEntry.kind != "file" || archiveEntry.size != manifestEntry.size || !seen.add(index)) {
                        throw IOException("Batch entry does not match the manifest")
                    }
                    if (staging.failure(index) != null || staging.isComplete(index)) {
                        archiveEntry = tar.nextEntry as? TarArchiveEntry
                        continue
                    }
                    try {
                        staging.openFile(index, append = false).use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            var remaining = archiveEntry.size
                            while (remaining > 0) {
                                val read = tar.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                                if (read < 0) throw IOException("Batch ended inside an entry")
                                output.write(buffer, 0, read)
                                remaining -= read
                                onProgress()
                            }
                        }
                        if (!staging.completeFile(index)) throw IOException("Batch entry is incomplete")
                        if (!staging.verifyChecksum(index)) staging.recordChecksumMismatch(index)
                        else onDataActivity()
                    } catch (_: FileV4NameConflictException) {
                        // The staging session has already marked this entry as failed.
                    } catch (_: FileV4WriteException) {
                        staging.fail(index, "colink:transfer.write_failed.v1")
                    }
                    archiveEntry = tar.nextEntry as? TarArchiveEntry
                }
            }
        }
    }

    private fun authorizedRequest(url: String, token: String): Request.Builder = Request.Builder()
        .url(url)
        .header("Authorization", "Bearer $token")
        .header("Accept-Encoding", "identity")

    private fun isStrongEtag(value: String): Boolean =
        value.length >= 2 && value.startsWith('"') && value.endsWith('"') && !value.startsWith("W/")

    private fun readBounded(input: java.io.InputStream, maximum: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0
        input.use {
            while (true) {
                val read = it.read(buffer)
                if (read < 0) break
                total += read
                if (total > maximum) throw FileV4ManifestException("Manifest exceeds 16 MiB")
                output.write(buffer, 0, read)
            }
        }
        return output.toByteArray()
    }

    private companion object {
        const val BATCH_FILE_BYTES = 1024L * 1024L
        const val BATCH_MAX_FILES = 1_000
        const val BATCH_MAX_BYTES = 64L * 1024L * 1024L
        const val PROGRESS_INTERVAL_MILLIS = 500L
        val FILE_V4_TLS_SPEC = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
            .tlsVersions(TlsVersion.TLS_1_3)
            .build()
    }
}

class FileV4ManifestException(message: String) : IOException(message)
