package com.colink.android.developer

import com.colink.android.data.local.datastore.SettingsDataStore
import com.colink.android.data.local.db.dao.TrafficEventDao
import com.colink.android.data.local.db.entity.TrafficEventEntity
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Singleton
class TrafficMonitor @Inject constructor(
    private val dao: TrafficEventDao,
    private val settingsDataStore: SettingsDataStore,
    private val json: Json,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<TrafficEventEntity>(capacity = 1_000)
    private val droppedCounter = AtomicLong()
    private val _dropped = MutableStateFlow(0L)
    val dropped: StateFlow<Long> = _dropped.asStateFlow()
    val events = dao.observeNewest()
    val count = dao.observeCount()

    @Volatile private var recording = false

    init {
        scope.launch { settingsDataStore.trafficRecordingEnabled.collectLatest { recording = it } }
        scope.launch { writerLoop() }
    }

    fun isRecording(): Boolean = recording

    fun record(event: TrafficEventEntity) {
        if (!recording) return
        val normalized = event.copy(
            category = trafficCategory(event.category, event.route),
            detail = TrafficRedactor.redactJson(json, event.detail),
            body = event.body?.let { TrafficRedactor.redactJson(json, it) },
        )
        if (queue.trySend(normalized).isFailure) {
            _dropped.value = droppedCounter.incrementAndGet()
        }
    }

    fun recordWebSocket(
        kind: String,
        route: String,
        status: String,
        detail: String = "{}",
        body: String? = null,
    ) {
        if (!recording) return
        record(
            TrafficEventEntity(
                createdAt = System.currentTimeMillis(),
                direction = "out",
                category = "ws",
                route = route,
                kind = kind,
                sizeBytes = 0,
                status = status,
                durationMs = 0,
                detail = detail,
                body = body,
            ),
        )
    }

    fun recordMessage(
        direction: String,
        peerDeviceId: String,
        route: String?,
        kind: String,
        sizeBytes: Long,
        status: String,
        durationMs: Long,
        correlationId: String?,
        body: String? = null,
    ) {
        if (!recording) return
        record(
            TrafficEventEntity(
                createdAt = System.currentTimeMillis(),
                direction = direction,
                category = "message",
                peerDeviceId = peerDeviceId,
                route = route,
                kind = kind,
                sizeBytes = sizeBytes,
                status = status,
                durationMs = durationMs,
                correlationId = correlationId,
                detail = "{}",
                body = body,
            ),
        )
    }

    fun setRecording(enabled: Boolean) = scope.launch { settingsDataStore.setTrafficRecordingEnabled(enabled) }
    fun clear() = scope.launch { dao.clear() }

    suspend fun query(filter: TrafficFilter, afterId: Long? = null, beforeId: Long? = null): List<TrafficEventEntity> =
        dao.query(filter.query(afterId, beforeId))

    suspend fun exportJsonl(output: OutputStream, filter: TrafficFilter) {
        // Descending ID pages freeze the upper boundary at export start and bound memory.
        var before: Long? = null
        while (true) {
            val page = dao.query(filter.query(beforeId = before, limit = 500))
            if (page.isEmpty()) return
            page.forEach { event ->
                output.write(json.encodeToString(event.asJson()).encodeToByteArray())
                output.write('\n'.code)
            }
            before = page.last().id
        }
    }

    private suspend fun writerLoop() {
        var batches = 0
        while (true) {
            val first = queue.receive()
            val batch = ArrayList<TrafficEventEntity>(50).apply { add(first) }
            val deadline = System.currentTimeMillis() + 250
            while (batch.size < 50 && System.currentTimeMillis() < deadline) {
                val next = queue.tryReceive().getOrNull()
                if (next != null) batch.add(next) else delay(10)
            }
            dao.insertAll(batch)
            batches++
            if (batches % 20 == 0) {
                dao.deleteOlderThan(System.currentTimeMillis() - RETENTION_MILLIS)
                dao.trimTo(MAX_ROWS)
            }
        }
    }

    companion object {
        const val MAX_ROWS = 50_000
        const val RETENTION_MILLIS = 7L * 24 * 60 * 60 * 1_000
    }
}
