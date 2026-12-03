package com.vladimir.messenger.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriberPeriodicCadenceTest {
    @Test
    fun `client safety sweeps are independent and at least ten minutes apart`() {
        val files = SubscriberPeriodicCadence()
        val apk = SubscriberPeriodicCadence()
        assertTrue(files.shouldRun(false, 0))
        assertTrue(apk.shouldRun(false, 100))
        assertFalse(files.shouldRun(false, 599_999))
        assertTrue(files.shouldRun(false, 600_000))
        assertFalse(apk.shouldRun(false, 600_000))
        assertTrue(apk.shouldRun(false, 600_100))
        assertTrue(files.shouldRun(false, 600_001, active = true))
        assertFalse(files.shouldRun(false, 600_002))
    }

    @Test
    fun `server is unthrottled and clock reset does not block client`() {
        val cadence = SubscriberPeriodicCadence()
        assertTrue(cadence.shouldRun(false, 10_000))
        assertTrue(cadence.shouldRun(true, 10_001))
        assertTrue(cadence.shouldRun(true, 10_002))
        assertFalse(cadence.shouldRun(false, 10_003))
        assertTrue(cadence.shouldRun(false, 1))
    }
}
