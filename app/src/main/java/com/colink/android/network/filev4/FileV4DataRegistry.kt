package com.colink.android.network.filev4

import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FileV4DataRegistry @Inject constructor() {
    @Volatile private var nextOneShotCut: Pair<String, Long>? = null
    private val sessions = ConcurrentHashMap<String, FileV4DataSession>()

    fun register(
        sessionId: String,
        token: String,
        source: BuiltFileV4Source,
        onProgress: (Long) -> Unit,
    ) {
        val manifestBytes = encodeFileV4Manifest(source.manifest)
        require(manifestBytes.size <= FILE_V4_MAX_MANIFEST_BYTES) { "Manifest exceeds 16 MiB" }
        val session = FileV4DataSession(token, source, manifestBytes, onProgress)
        synchronized(this) {
            nextOneShotCut?.let { (path, afterBytes) -> session.configureOneShotCut(path, afterBytes) }
            nextOneShotCut = null
        }
        check(sessions.putIfAbsent(sessionId, session) == null) { "Session is already registered" }
    }

    fun unregister(sessionId: String) {
        sessions.remove(sessionId)?.closeConnection()
    }

    fun authorize(sessionId: String, token: String): FileV4DataSession? {
        val session = sessions[sessionId] ?: return null
        return session.takeIf { constantTimeEquals(token, it.token) }
    }

    fun exists(sessionId: String): Boolean = sessions.containsKey(sessionId)

    internal fun configureNextOneShotCut(path: String, afterBytes: Long) {
        require(afterBytes > 0) { "cut offset must be positive" }
        synchronized(this) {
            check(nextOneShotCut == null) { "A next-session cut is already configured" }
            nextOneShotCut = path to afterBytes
        }
    }

    internal fun configureOneShotCut(sessionId: String, path: String, afterBytes: Long) {
        requireNotNull(sessions[sessionId]) { "Session is not registered" }
            .configureOneShotCut(path, afterBytes)
    }

    private fun constantTimeEquals(left: String, right: String): Boolean =
        MessageDigest.isEqual(left.encodeToByteArray(), right.encodeToByteArray())

}

class FileV4DataSession internal constructor(
    internal val token: String,
    private val source: BuiltFileV4Source,
    val manifestBytes: ByteArray,
    private val onProgress: (Long) -> Unit,
) {
    val manifest: FileV4Manifest get() = source.manifest
    private val sentBytes = AtomicLong(0)
    private val connectionLock = Any()
    private var connectionId: String? = null
    private var closeConnection: (() -> Unit)? = null
    @Volatile private var cutPath: String? = null
    private val cutRemaining = AtomicLong(Long.MAX_VALUE)
    private val cutTriggered = AtomicBoolean(false)

    fun attachConnection(id: String, close: () -> Unit) {
        val previous = synchronized(connectionLock) {
            if (connectionId == id) return
            val old = closeConnection
            connectionId = id
            closeConnection = close
            old
        }
        previous?.invoke()
    }

    fun closeConnection() {
        val close = synchronized(connectionLock) {
            connectionId = null
            closeConnection.also { closeConnection = null }
        }
        close?.invoke()
    }

    fun entry(index: Int): FileV4ManifestEntry? = manifest.entries.getOrNull(index)

    fun open(index: Int): InputStream? {
        val sourceEntry = source.entries.getOrNull(index) ?: return null
        if (sourceEntry.manifestEntry.kind != "file" || !sourceEntry.stillMatches()) return null
        return sourceEntry.open()
    }

    fun stillMatches(index: Int): Boolean = source.entries.getOrNull(index)?.stillMatches() == true

    fun reportProgress(count: Long) {
        onProgress(sentBytes.addAndGet(count))
    }

    fun reportFileProgress(path: String, count: Long) {
        reportProgress(count)
        if (path == cutPath && cutRemaining.addAndGet(-count) <= 0 && cutTriggered.compareAndSet(false, true)) {
            closeConnection()
        }
    }

    internal fun configureOneShotCut(path: String, afterBytes: Long) {
        require(afterBytes > 0) { "cut offset must be positive" }
        cutPath = path
        cutRemaining.set(afterBytes)
        cutTriggered.set(false)
    }
}
