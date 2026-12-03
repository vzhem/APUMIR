package com.vladimir.messenger.service

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PiggybackFlushGateTest {
    @Test fun `incoming and outgoing extend quiet interval without blocking sender`() = runBlocking {
        val now = AtomicLong(100)
        val conversation = ConversationActivity(now::get, quietMs = 15_000)
        val triggers = Channel<Unit>(Channel.CONFLATED)
        conversation.note()
        var passed = false
        val task = launch {
            PiggybackFlushGate.awaitQuiet(triggers, conversation::remainingMs)
            passed = true
        }
        yield()
        assertFalse(passed)
        now.addAndGet(10_000)
        conversation.note()
        triggers.trySend(Unit)
        yield()
        assertFalse(passed)
        assertEquals(15_000L, conversation.remainingMs())
        now.addAndGet(15_000)
        triggers.trySend(Unit)
        task.join()
        assertTrue(passed)
    }

    @Test fun `activity listener is removable and window never shrinks`() {
        val now = AtomicLong(100)
        val activity = ConversationActivity(now::get, quietMs = 1000)
        var calls = 0
        val stop = activity.listen { calls++ }
        activity.note()
        now.set(50)
        activity.note()
        assertEquals(1050, activity.remainingMs())
        assertEquals(2, calls)
        stop()
        activity.note()
        assertEquals(2, calls)
    }
}
