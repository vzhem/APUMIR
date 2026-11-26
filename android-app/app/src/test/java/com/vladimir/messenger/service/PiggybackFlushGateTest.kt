package com.vladimir.messenger.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PiggybackFlushGateTest {
    @Test fun `auxiliary work waits without blocking interactive sender and coalesces triggers`() = runBlocking {
        val triggers = Channel<Unit>(Channel.CONFLATED)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var passed = false
        var delayMs = 0L
        val task = launch {
            PiggybackFlushGate.awaitHeadStart(triggers) {
                delayMs = it
                entered.complete(Unit)
                release.await()
            }
            passed = true
        }
        entered.await()
        assertFalse(passed)
        assertTrue(triggers.trySend(Unit).isSuccess)
        assertTrue(triggers.trySend(Unit).isSuccess)
        release.complete(Unit)
        task.join()
        assertEquals(2_000L, delayMs)
        assertTrue(passed)
        assertTrue(triggers.tryReceive().isFailure)
        // A trigger after the drain remains available for the next pass.
        triggers.trySend(Unit)
        assertTrue(triggers.tryReceive().isSuccess)
    }

    @Test fun `cancellation does not consume a pending trigger`() = runBlocking {
        val triggers = Channel<Unit>(Channel.CONFLATED)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val task = launch {
            PiggybackFlushGate.awaitHeadStart(triggers) { entered.complete(Unit); release.await() }
        }
        entered.await()
        triggers.trySend(Unit)
        task.cancel()
        task.join()
        assertTrue(triggers.tryReceive().isSuccess)
    }
}
