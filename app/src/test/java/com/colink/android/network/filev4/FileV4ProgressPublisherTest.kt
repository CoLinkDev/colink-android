package com.colink.android.network.filev4

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FileV4ProgressPublisherTest {
    @Test
    fun sendsOnlyChangesAtMostOncePerSecondAndStopsBeforePublication() {
        val clock = TestCoroutineScheduler()
        val scope = TestScope(StandardTestDispatcher(clock))
        val sent = mutableListOf<Pair<Long, Long>>()
        val publisher = FileV4ProgressPublisher(scope, TestScheduler(clock)) { bytes ->
            sent += clock.currentTime to bytes
        }

        publisher.report(10)
        scope.runCurrent()
        publisher.report(10)
        publisher.report(20)
        publisher.report(15)
        scope.runCurrent()
        assertEquals(listOf(0L to 10L), sent)

        scope.advanceTimeBy(999)
        scope.runCurrent()
        assertEquals(1, sent.size)
        scope.advanceTimeBy(1)
        scope.runCurrent()
        assertEquals(listOf(0L to 10L, 1_000L to 20L), sent)

        publisher.report(30)
        publisher.stop()
        scope.advanceTimeBy(1_000)
        scope.runCurrent()
        assertEquals(2, sent.size)
    }

    private class TestScheduler(private val scheduler: TestCoroutineScheduler) : FileV4ControlScheduler {
        override fun nowMillis(): Long = scheduler.currentTime
        override suspend fun <T> await(value: Deferred<T>, timeoutMillis: Long): T? = error("unused")
        override suspend fun delay(millis: Long) = kotlinx.coroutines.delay(millis)
    }
}
