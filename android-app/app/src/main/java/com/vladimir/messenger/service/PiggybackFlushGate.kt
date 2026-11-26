package com.vladimir.messenger.service

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/** Wait for a full quiet interval after the latest incoming or outgoing text.
 * A continuous dialog can defer optional work indefinitely; it never blocks
 * messaging, ACKs, outbox, calls or explicitly requested transfers.
 */
internal object PiggybackFlushGate {
    suspend fun awaitQuiet(triggers: Channel<Unit>, remaining: () -> Long) {
        while (true) {
            val waitMs = remaining()
            if (waitMs <= 0L) return
            withTimeoutOrNull(waitMs) { triggers.receive() }
        }
    }
}
