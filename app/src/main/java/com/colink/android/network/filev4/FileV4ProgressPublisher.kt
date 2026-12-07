package com.colink.android.network.filev4

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Publishes monotonic best-effort receiver progress no more than once per interval. */
internal class FileV4ProgressPublisher(
    private val scope: CoroutineScope,
    private val scheduler: FileV4ControlScheduler,
    private val intervalMillis: Long = 1_000L,
    private val canSend: () -> Boolean = { true },
    private val send: suspend (Long) -> Unit,
) {
    private val lock = Any()
    private var latestBytes = 0L
    private var sentBytes = 0L
    private var lastSentAtMillis = Long.MIN_VALUE
    private var pending: Job? = null
    private var stopped = false

    fun report(receivedBytes: Long) {
        require(receivedBytes >= 0)
        synchronized(lock) {
            if (stopped) return
            latestBytes = maxOf(latestBytes, receivedBytes)
            scheduleLocked()
        }
    }

    fun stop() {
        synchronized(lock) {
            stopped = true
            pending?.cancel()
            pending = null
        }
    }

    private fun scheduleLocked() {
        if (latestBytes <= sentBytes || pending?.isActive == true) return
        val now = scheduler.nowMillis()
        val waitMillis = if (lastSentAtMillis == Long.MIN_VALUE) {
            0L
        } else {
            (intervalMillis - (now - lastSentAtMillis)).coerceAtLeast(0L)
        }
        pending = scope.launch {
            if (waitMillis > 0) scheduler.delay(waitMillis)
            val bytes = synchronized(lock) {
                if (stopped || !canSend() || latestBytes <= sentBytes) {
                    pending = null
                    return@launch
                }
                latestBytes.also {
                    sentBytes = it
                    lastSentAtMillis = scheduler.nowMillis()
                    pending = null
                }
            }
            runCatching { send(bytes) }
            synchronized(lock) {
                if (!stopped) scheduleLocked()
            }
        }
    }
}
