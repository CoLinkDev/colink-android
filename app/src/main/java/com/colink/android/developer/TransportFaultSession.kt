package com.colink.android.developer

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** One HTTP connection/paired tunnel attempt, shared by both stream directions. */
class TransportFaultSession(
    private val manager: DeveloperFaultManager,
    private val target: DataRouteTarget,
    private val disconnect: () -> Unit,
) : AutoCloseable {
    private val route = target.name.lowercase()
    private val bytes = AtomicLong()
    private val cut = AtomicBoolean(false)
    private val timer = manager.timedDataCutDelayMillis(route)?.let { millis ->
        timers.schedule({
            if (manager.fireTimedDataCut(route) && cut.compareAndSet(false, true)) disconnect()
        }, millis, TimeUnit.MILLISECONDS)
    }

    fun account(count: Int) {
        if (cut.get()) throw IOException("transport disconnected")
        if (count <= 0) return
        // Cheap pass-through when no byte-triggered cut is armed for this transport.
        val armed = manager.state.value.cut(target)
        if (!armed.armed || armed.trigger != DataCutTrigger.Bytes) {
            bytes.addAndGet(count.toLong())
            return
        }
        try {
            manager.checkDataCut(route, bytes.addAndGet(count.toLong()))
        } catch (error: IOException) {
            if (cut.compareAndSet(false, true)) disconnect()
            throw error
        }
    }

    fun throttle(count: Int) = manager.bandwidthLimiter(target).acquireBlocking(count)
    fun reserve(count: Int): Long = manager.bandwidthLimiter(target).reserve(count)

    fun input(input: InputStream): InputStream = object : InputStream() {
        override fun read(): Int { val one = ByteArray(1); return if (read(one) < 0) -1 else one[0].toInt() and 255 }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = input.read(buffer, offset, length)
            account(count)
            throttle(count)
            return count
        }
        override fun close() { this@TransportFaultSession.close(); input.close() }
    }
    fun output(output: OutputStream): OutputStream = object : OutputStream() {
        override fun write(value: Int) = write(byteArrayOf(value.toByte()))
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            var position = offset
            while (position < offset + length) {
                val count = minOf(8_192, offset + length - position)
                account(count)
                throttle(count)
                output.write(buffer, position, count)
                position += count
            }
        }
        override fun flush() = output.flush()
        override fun close() { this@TransportFaultSession.close(); output.close() }
    }
    override fun close() { timer?.cancel(false) }

    private companion object {
        val timers = Executors.newSingleThreadScheduledExecutor { runnable -> Thread(runnable, "developer-transport-timer").apply { isDaemon = true } }
    }
}
