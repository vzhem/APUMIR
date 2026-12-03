package com.vladimir.messenger.service

/** A per-task safety-sweep budget, independent of the other periodic tasks. */
internal class SubscriberPeriodicCadence(private val intervalMs: Long = 10 * 60_000L) {
    private var lastClientSweepMs: Long? = null

    @Synchronized
    fun shouldRun(serverMode: Boolean, nowMs: Long, active: Boolean = false): Boolean {
        if (serverMode) return true
        if (active) { lastClientSweepMs = nowMs; return true }
        val previous = lastClientSweepMs
        if (previous != null && nowMs >= previous && nowMs - previous < intervalMs) return false
        lastClientSweepMs = nowMs
        return true
    }
}
