package com.vladimir.messenger.service

import android.os.SystemClock
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/** Process-local, monotonic conversation activity. No identifiers or text. */
internal class ConversationActivity(
    private val clock: () -> Long,
    private val quietMs: Long = QUIET_MS,
) {
    private val activeUntil = AtomicLong(0L)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun note() {
        val until = clock().coerceAtLeast(1L) + quietMs
        activeUntil.updateAndGet { maxOf(it, until) }
        listeners.forEach { it() }
    }

    fun remainingMs(): Long = (activeUntil.get() - clock()).coerceAtLeast(0L)
    fun isActive(): Boolean = remainingMs() > 0L
    fun listen(listener: () -> Unit): () -> Unit {
        listeners.add(listener)
        return { listeners.remove(listener) }
    }

    companion object {
        const val QUIET_MS = 15_000L
        val shared = ConversationActivity(SystemClock::elapsedRealtime)
    }
}
