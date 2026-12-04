package com.vladimir.messenger.data.push

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Timing rules for process-start, network-return and mailbox-rejection repair. */
class PushRecoveryTriggersTest {
    private val now = 1_700_000_000_000L
    private val interval = 6L * 60 * 60 * 1000

    @Test fun firstRunElapsedIntervalAndClockRollbackAreDue() {
        assertTrue(PushRecoveryTriggers.due(0, now, interval))
        assertTrue(PushRecoveryTriggers.due(now - interval, now, interval))
        assertTrue(PushRecoveryTriggers.due(now + 60_000, now, interval))
    }

    @Test fun aRecentTriggerIsCoalesced() {
        assertFalse(PushRecoveryTriggers.due(now - 1, now, interval))
        assertFalse(PushRecoveryTriggers.due(now, now, interval))
    }
}
