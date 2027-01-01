package com.vladimir.messenger.ui.motion

/** Pure timing shared by all low-rate animations; unit-testable without Android. */
internal object DecorClock {
    const val FRAME_MS = 33L

    fun phase(nowMs: Long, durationMs: Int): Float {
        val duration = durationMs.coerceAtLeast(1).toLong()
        return (nowMs % duration).toFloat() / duration
    }

    /** Sleep until the next multiple of [interval], so independent loops wake together. */
    fun delayToNextTick(nowMs: Long, interval: Long = FRAME_MS): Long = interval - nowMs % interval
}
