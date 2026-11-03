package com.colink.android.network

import org.junit.Assert.assertEquals
import org.junit.Test

class FileV3TimeoutTest {
    @Test
    fun doneTimeoutScalesWithFileSizeAndIsCapped() {
        assertEquals(30_000L, fileV3DoneTimeoutMillis(0))
        assertEquals(31_000L, fileV3DoneTimeoutMillis(200L * 1024L * 1024L))
        assertEquals(32_000L, fileV3DoneTimeoutMillis(201L * 1024L * 1024L))
        assertEquals(10L * 60L * 1_000L, fileV3DoneTimeoutMillis(Long.MAX_VALUE))
    }
}
