package com.colink.android.ui.developer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeveloperModeUnlockTrackerTest {
    @Test
    fun unlocksAfterFiveTapsWithinWindow() {
        val tracker = DeveloperModeUnlockTracker()

        assertEquals(UnlockTapResult.None, tracker.tap(0))
        assertEquals(UnlockTapResult.Countdown(3), tracker.tap(500))
        assertEquals(UnlockTapResult.Countdown(2), tracker.tap(1_000))
        assertEquals(UnlockTapResult.Countdown(1), tracker.tap(1_500))
        assertEquals(UnlockTapResult.Enabled, tracker.tap(2_000))
    }

    @Test
    fun resetsWhenTapWindowExpires() {
        val tracker = DeveloperModeUnlockTracker()

        tracker.tap(0)
        tracker.tap(500)
        tracker.tap(1_000)
        tracker.tap(1_500)

        assertEquals(UnlockTapResult.None, tracker.tap(3_001))
        assertEquals(UnlockTapResult.Countdown(3), tracker.tap(3_100))
    }

    @Test
    fun successfulUnlockStartsANewSequence() {
        val tracker = DeveloperModeUnlockTracker()
        repeat(4) { index -> tracker.tap(index * 500L) }
        assertTrue(tracker.tap(2_000) is UnlockTapResult.Enabled)

        assertEquals(UnlockTapResult.None, tracker.tap(2_100))
    }
}
