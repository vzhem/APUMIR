package com.vladimir.messenger.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/**
 * Раскладка запуска ядра должна читаться из журнала и попадать в раздел,
 * который владелец присылает.
 */
@RunWith(JUnit4::class)
class EngineStartBreakdownTest {

    @Test
    fun readsTheLineTheCorePrints() {
        val lines = listOf(
            "12-25 16:22:13.100 I/p2p_core: Network stack initialized",
            "12-25 16:22:19.202 I/p2p_core: ENGINE START BREAKDOWN: restore=5123ms save_user=4ms network=800ms runtime=12ms total=6000ms",
            "12-25 16:22:19.300 I/p2p_core: something else",
        )
        val parsed = EngineStartBreakdown.parse(lines)
        assertEquals(5123L, parsed?.restoreMs)
        assertEquals(4L, parsed?.saveUserMs)
        assertEquals(800L, parsed?.networkMs)
        assertEquals(12L, parsed?.runtimeMs)
        assertEquals(6000L, parsed?.totalMs)
    }

    @Test
    fun takesTheLatestLineNotTheFirst() {
        val lines = listOf(
            "ENGINE START BREAKDOWN: restore=1000ms save_user=1ms network=2ms runtime=3ms total=1006ms",
            "ENGINE START BREAKDOWN: restore=7000ms save_user=1ms network=2ms runtime=3ms total=7006ms",
        )
        assertEquals(7000L, EngineStartBreakdown.parse(lines)?.restoreMs)
    }

    @Test
    fun noLineMeansNothingInvented() {
        assertNull(EngineStartBreakdown.parse(listOf("12-25 16:22:13 I/p2p_core: nothing here")))
        assertNull(EngineStartBreakdown.parse(emptyList()))
    }

    @Test
    fun brokenLineIsIgnoredRatherThanGuessed() {
        assertNull(EngineStartBreakdown.parse(listOf("ENGINE START BREAKDOWN: restore=5123ms total=6000ms")))
    }

    @Test
    fun renderedLineNamesEveryStep() {
        val text = EngineStartBreakdown(5123, 4, 800, 12, 6000).render()
        assertTrue(text.contains("core_start_breakdown="))
        assertTrue(text.contains("склад:5123"))
        assertTrue(text.contains("сеть:800"))
        assertTrue(text.contains("всего:6000"))
    }
}
