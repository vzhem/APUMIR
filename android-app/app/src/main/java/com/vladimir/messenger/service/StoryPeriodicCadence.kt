package com.vladimir.messenger.service

/** Limits only the periodic safety sweep; user actions and peer events bypass it. */
internal class StoryPeriodicCadence {
    private var lastClientSweepMs: Long? = null

    fun shouldRun(serverMode: Boolean, nowMs: Long): Boolean {
        if (serverMode) return true
        val last = lastClientSweepMs
        if (last != null && nowMs >= last && nowMs - last < CLIENT_INTERVAL_MS) return false
        lastClientSweepMs = nowMs
        return true
    }

    companion object {
        const val CLIENT_INTERVAL_MS = 5 * 60_000L
    }
}
