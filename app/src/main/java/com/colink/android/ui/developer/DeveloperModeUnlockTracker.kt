package com.colink.android.ui.developer

internal class DeveloperModeUnlockTracker(
    private val requiredTaps: Int = 5,
    private val windowMillis: Long = 3_000,
) {
    private var firstTapMillis = 0L
    private var tapCount = 0

    fun tap(nowMillis: Long): UnlockTapResult {
        if (tapCount == 0 || nowMillis - firstTapMillis > windowMillis) {
            firstTapMillis = nowMillis
            tapCount = 1
        } else {
            tapCount++
        }
        if (tapCount >= requiredTaps) {
            tapCount = 0
            firstTapMillis = 0L
            return UnlockTapResult.Enabled
        }
        return if (tapCount >= 2) {
            UnlockTapResult.Countdown(requiredTaps - tapCount)
        } else {
            UnlockTapResult.None
        }
    }
}

internal sealed interface UnlockTapResult {
    data object None : UnlockTapResult
    data class Countdown(val remaining: Int) : UnlockTapResult
    data object Enabled : UnlockTapResult
}
