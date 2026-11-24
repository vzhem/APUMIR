package com.vladimir.messenger.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Кадры стека для отчёта: имя функции, без путей и без обфускации.
 *
 * Повод — отчёт `apu-diag/6` (CUBOT KINGKONG X, 2026-11-24 21:04): четыре потока
 * `WM.task-1..4` вместе ≈83 минуты CPU, а разбивка фоновых задач показала 29 мс.
 * По имени пула виновника не назвать, поэтому в отчёт идёт ограниченный снимок
 * стека самых занятых потоков.
 */
class ThreadHotspotTest {

    @Test
    fun `frame keeps class and method without the package`() {
        val frame = StackTraceElement("androidx.work.impl.WorkerWrapper", "run", "WorkerWrapper.java", 123)
        assertEquals("WorkerWrapper.run", ThreadHotspot.cleanFrame(frame))
    }

    @Test
    fun `frame never carries file names or line numbers`() {
        val frame = StackTraceElement("kotlinx.coroutines.EventLoop", "processNextEvent", "EventLoop.kt", 42)
        val cleaned = ThreadHotspot.cleanFrame(frame)
        assertFalse(cleaned.contains(".kt"))
        assertFalse(cleaned.contains("42"))
    }

    @Test
    fun `obfuscated library frames are dropped`() {
        // `zzz`-классы ничего не называют: в отчёте они только вытесняют
        // полезные кадры за предел длины.
        val frame = StackTraceElement("com.example.zzz", "a", "zzz.java", 7)
        assertTrue(ThreadHotspot.cleanFrame(frame).isEmpty())
    }

    @Test
    fun `frame length is bounded`() {
        val longName = "a".repeat(ThreadHotspot.MAX_FRAME_CHARS * 2)
        val frame = StackTraceElement("some.RealClass", longName, "File.kt", 1)
        assertEquals(ThreadHotspot.MAX_FRAME_CHARS, ThreadHotspot.cleanFrame(frame).length)
    }

    @Test
    fun `no threads means no invented line`() {
        assertTrue(ThreadHotspot.describe(emptyList()).isEmpty())
    }
}
