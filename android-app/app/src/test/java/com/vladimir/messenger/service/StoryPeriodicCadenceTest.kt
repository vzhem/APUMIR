package com.vladimir.messenger.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryPeriodicCadenceTest {
    @Test
    fun `client runs initially then no more often than five minutes`() {
        val cadence = StoryPeriodicCadence()
        assertTrue(cadence.shouldRun(false, 10_000L))
        assertFalse(cadence.shouldRun(false, 309_999L))
        assertTrue(cadence.shouldRun(false, 310_000L))
        assertFalse(cadence.shouldRun(false, 310_001L))
    }

    @Test
    fun `server never throttled and client recovers from clock reset`() {
        val cadence = StoryPeriodicCadence()
        assertTrue(cadence.shouldRun(false, 100_000L))
        assertTrue(cadence.shouldRun(true, 100_001L))
        assertTrue(cadence.shouldRun(true, 100_002L))
        assertFalse(cadence.shouldRun(false, 100_003L))
        assertTrue(cadence.shouldRun(false, 1L))
    }
}
