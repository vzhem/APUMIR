package com.vladimir.messenger.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Чистые помощники сторожа главного потока (диаг 2026-12-28, @server7):
 * строка зависания, обрезка журнала и сводка для отчёта «Логи».
 */
class MainStallWatchdogTest {

    @Test
    fun formatStallLineSanitizesNewlines() {
        val line = MainStallWatchdog.formatStallLine(1_700_000_000_000L, 8_120L, "a.B <- c.D\nломает")
        assertEquals("1700000000000 stallMs=8120 top=a.B <- c.D ломает", line)
    }

    @Test
    fun emptyJournalSummarizesAsNoStalls() {
        assertEquals(
            "зависаний главного потока не записано",
            MainStallWatchdog.summarizeStalls("", 1_000L),
        )
        assertEquals(
            "зависаний главного потока не записано",
            MainStallWatchdog.summarizeStalls("мусор без числа\n", 1_000L),
        )
    }

    @Test
    fun summarizeReadsLastStallAgeDurationAndTop() {
        val text = buildString {
            append(MainStallWatchdog.formatStallLine(1_000_000L, 3_000L, "x.Y"))
            append('\n')
            append(MainStallWatchdog.formatStallLine(1_060_000L, 8_120L, "a.B <- c.D"))
            append('\n')
        }
        val summary = MainStallWatchdog.summarizeStalls(text, 1_120_000L)
        assertTrue(summary, summary.contains("записано=2"))
        assertTrue(summary, summary.contains("8120 мс"))
        assertTrue(summary, summary.contains("a.B <- c.D"))
        // 60 секунд назад — formatDuration обязан назвать минуту, а не ноль.
        assertTrue(summary, summary.contains("1 мин"))
    }

    @Test
    fun trimKeepsOnlyNewestLines() {
        val text = (1..25).joinToString("\n") { "$it stallMs=3000 top=t$it" } + "\n"
        val trimmed = MainStallWatchdog.trimStalls(text, maxLines = 20)
        val lines = trimmed.lineSequence().filter { it.isNotBlank() }.toList()
        assertEquals(20, lines.size)
        assertTrue(lines.first().startsWith("6 stallMs="))
        assertTrue(lines.last().startsWith("25 stallMs="))
    }

    @Test
    fun trimLeavesShortJournalUntouched() {
        val text = "1 stallMs=3000 top=a\n2 stallMs=3000 top=b\n"
        assertEquals(text, MainStallWatchdog.trimStalls(text, maxLines = 20))
    }
}
