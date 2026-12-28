package com.vladimir.messenger.data.diagnostics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Свежесть следа падения для отчёта «Логи» (диаг 2026-12-28): полная трасса
 * падения от 2026-11-19 ездила в каждом отчёте владельца, хотя к текущей
 * сборке отношения не имела. Старше порога — только дата и первая строка.
 */
class CrashTraceTest {

    @Test
    fun freshTraceShowsFully() {
        assertTrue(traceIsFresh(0L))
        assertTrue(traceIsFresh(3_600_000L))
        assertTrue(traceIsFresh(TRACE_FRESH_MS))
    }

    @Test
    fun staleTraceIsTrimmed() {
        assertFalse(traceIsFresh(TRACE_FRESH_MS + 1))
        assertFalse(traceIsFresh(40L * 24 * 60 * 60 * 1000))
    }

    @Test
    fun negativeAgeCountsAsFresh() {
        // Перевод часов назад не должен прятать свежее падение.
        assertTrue(traceIsFresh(-3_600_000L))
    }
}
