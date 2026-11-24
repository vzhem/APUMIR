package com.vladimir.messenger.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Разбор `/proc/self/task/<tid>/stat` для строки «кто держит ядро».
 *
 * Повод — отчёт `apu-diag/6` (2026-11-24): `foreground_cpu_percent_one_core`
 * 105.6 при почти пустых счётчиках работы. Число настоящее (в AOSP это
 * `clock_gettime(CLOCK_PROCESS_CPUTIME_ID)`), значит нужен ответ «какой поток»,
 * иначе правка выбирается наугад.
 *
 * Строки в тестах — настоящего формата ядра: `pid (comm) state ... utime stime ...`,
 * где utime и stime — поля 14 и 15, то есть индексы 11 и 12 после `comm`.
 */
class ProcessThreadCpuTest {

    private fun line(comm: String, utime: Long, stime: Long) =
        "1234 ($comm) S 1 1234 0 0 -1 4194560 1234 0 0 0 $utime $stime 0 0 20 0 1 0 12345 123 456"

    @Test
    fun `user and system ticks are summed and turned into milliseconds`() {
        val parsed = ProcessThreadCpu.parse(line("RenderThread", 500, 300))
        assertEquals("RenderThread", parsed!!.name)
        // 800 тиков по 10 мс.
        assertEquals(8_000L, parsed.cpuMs)
    }

    @Test
    fun `thread name with spaces and brackets is kept whole`() {
        val parsed = ProcessThreadCpu.parse(line("pool (2)", 10, 5))
        assertEquals("pool (2)", parsed!!.name)
        assertEquals(150L, parsed.cpuMs)
    }

    @Test
    fun `truncated stat line is refused rather than guessed`() {
        assertNull(ProcessThreadCpu.parse("1234 (main) S 1 1234 0"))
        assertNull(ProcessThreadCpu.parse(""))
        assertNull(ProcessThreadCpu.parse("без скобок"))
    }

    @Test
    fun `threads with the same name are merged and the top is bounded`() {
        val entries = listOf(
            ProcessThreadCpu.ThreadCpu("tokio-runtime-worker", 1_000),
            ProcessThreadCpu.ThreadCpu("tokio-runtime-worker", 2_500),
            ProcessThreadCpu.ThreadCpu("main", 500),
            ProcessThreadCpu.ThreadCpu("RenderThread", 300),
        )
        val top = ProcessThreadCpu.topThreads(entries, top = 2)
        assertEquals(2, top.size)
        assertEquals("tokio-runtime-worker", top[0].name)
        assertEquals(3_500L, top[0].cpuMs)
        assertEquals("main", top[1].name)
    }

    @Test
    fun `empty input gives empty top instead of an invented row`() {
        assertEquals(emptyList<ProcessThreadCpu.ThreadCpu>(), ProcessThreadCpu.topThreads(emptyList()))
    }
}
