package com.vladimir.messenger.data.group

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GroupPacketProcessingTest {
    @Test fun failedHandlingDoesNotRememberOrReachAcknowledgementAndCanRetry() = runBlocking {
        var remembered = 0
        var acknowledgements = 0
        var attempts = 0
        suspend fun receive() {
            groupPacketProcessed(
                handle = { if (++attempts == 1) throw IllegalStateException("failure") },
                remember = { remembered++ },
            )
            acknowledgements++
        }
        try { receive(); fail("failure must propagate") } catch (_: IllegalStateException) { }
        assertEquals(0, remembered)
        assertEquals(0, acknowledgements)
        receive()
        assertEquals(1, remembered)
        assertEquals(1, acknowledgements)
    }

    @Test fun cancellationIsNotRemembered() = runBlocking {
        var remembered = false
        try {
            groupPacketProcessed(handle = { throw CancellationException("cancel") }, remember = { remembered = true })
            fail("cancellation must propagate")
        } catch (_: CancellationException) { }
        assertFalse(remembered)
    }
}
