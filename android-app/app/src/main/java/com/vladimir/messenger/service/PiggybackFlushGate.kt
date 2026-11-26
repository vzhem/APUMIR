package com.vladimir.messenger.service

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay

/** Let an interactive send use the network first; coalesce auxiliary triggers.
 * The wait starts at the first trigger and is not extended by a busy chat.
 * This does not wait for or claim delivery of the user's message.
 */
internal object PiggybackFlushGate {
    const val INTERACTIVE_HEAD_START_MS = 2_000L

    suspend fun awaitHeadStart(
        triggers: Channel<Unit>,
        wait: suspend (Long) -> Unit = { delay(it) },
    ) {
        wait(INTERACTIVE_HEAD_START_MS)
        // Triggers already represented by this pass need no extra pass. A new
        // trigger arriving after this drain is retained for the following pass.
        while (triggers.tryReceive().isSuccess) { /* coalesce */ }
    }
}
