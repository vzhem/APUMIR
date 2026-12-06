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
    fun `server runs no more often than a minute and client recovers from clock reset`() {
        val cadence = StoryPeriodicCadence()
        assertTrue(cadence.shouldRun(false, 100_000L))
        // Сервер больше не обходит истории на каждом круге: отчёт 2026-12-06
        // 12:59 показал 350 кругов и max 81158 мс за одну сессию.
        assertFalse(cadence.shouldRun(true, 100_001L))
        assertFalse(cadence.shouldRun(true, 159_999L))
        assertTrue(cadence.shouldRun(true, 160_000L))
        assertFalse(cadence.shouldRun(false, 160_001L))
        // Часы сбросились: не блокируем обход навсегда.
        assertTrue(cadence.shouldRun(false, 1L))
    }

    @Test
    fun `a long idle gap always runs and the first call is never throttled`() {
        val cadence = StoryPeriodicCadence()
        assertTrue(cadence.shouldRun(true, 0L))
        assertFalse(cadence.shouldRun(true, 59_999L))
        assertTrue(cadence.shouldRun(true, 3_600_000L))
        assertFalse(cadence.shouldRun(true, 3_600_001L))
    }
}
