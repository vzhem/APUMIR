package com.vladimir.messenger.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Строка «горячий путь за сессию»: что повторялось, а не что попалось под руку.
 *
 * Повод — отчёт CUBOT KINGKONG 9 (2026-11-24 23:39, 5 ч 13 мин):
 * `background_cpu_ms=20 136 431`, из них 18 471 690 мс на четырёх потоках
 * `WM.task-1..4`, а измеренные задачи WorkManager — 3 запуска и 23 мс. Имя
 * потока на вопрос «кто» не отвечает, поэтому нужен кадр стека — и не один
 * случайный, а повторявшийся.
 */
class HotspotSummaryTest {

    @Test
    fun `the most frequent frame comes first with its share of samples`() {
        val rendered = HotspotSummary.render(
            mapOf(
                "WM.task-3: WorkerWrapper.run" to 40,
                "WM.task-1: Schedulers.schedule" to 7,
            ),
            samples = 50,
        )
        assertEquals("WM.task-3: WorkerWrapper.run (40 из 50) · WM.task-1: Schedulers.schedule (7 из 50)", rendered)
    }

    @Test
    fun `no samples means no invented line`() {
        assertEquals("", HotspotSummary.render(emptyMap(), samples = 0))
        assertEquals("", HotspotSummary.render(mapOf("main: Thread.run" to 3), samples = 0))
    }

    @Test
    fun `only the top lines survive`() {
        val counts = LinkedHashMap<String, Int>()
        repeat(HotspotSummary.MAX_LINES + 3) { index -> counts["p$index: f$index"] = 100 - index }
        val rendered = HotspotSummary.render(counts, samples = 100)
        assertTrue(rendered.contains("p0: f0"))
        assertTrue(rendered.contains("p1: f1"))
        assertTrue(!rendered.contains("p3: f3"))
    }

    /**
     * Кадр называет задачу, а не механизм.
     *
     * Отчёт 2026-11-25 03:15: верхним кадром горячего потока был
     * `SQLiteConnection.nativeExecuteForCursorWindow` («здесь SQL»), а в момент
     * отчёта — `LinkedBlockingQueue.take` («поток ждёт»). Ни то, ни другое не
     * отвечает на вопрос «кто».
     */
    @Test
    fun `frame is our worker rather than the sqlite call inside it`() {
        val stack = listOf(
            frame("android.database.sqlite.SQLiteConnection", "nativeExecuteForCursorWindow"),
            frame("androidx.room.RoomDatabase", "query"),
            frame("androidx.work.impl.WorkerWrapper", "run"),
            frame("com.vladimir.messenger.worker.PushWakeWorker", "doWork"),
            frame("java.util.concurrent.ThreadPoolExecutor", "runWorker"),
        )
        assertEquals("PushWakeWorker.doWork", HotspotSummary.pickFrame(stack))
    }

    /** Если своего кода в стеке нет — называем WorkManager: это тоже ответ. */
    @Test
    fun `workmanager frame names the job when no app frame is present`() {
        val stack = listOf(
            frame("android.database.sqlite.SQLiteSession", "endTransaction"),
            frame("androidx.work.impl.Schedulers", "schedule"),
            frame("java.lang.Thread", "run"),
        )
        assertEquals("Schedulers.schedule", HotspotSummary.pickFrame(stack))
    }

    /** Платформенный стек ничего не называет — молчим, а не выдумываем. */
    @Test
    fun `platform only stack yields nothing`() {
        val stack = listOf(
            frame("java.lang.Object", "wait"),
            frame("android.os.Handler", "handleMessage"),
        )
        assertEquals("", HotspotSummary.pickFrame(stack))
        assertEquals("", HotspotSummary.pickFrame(emptyList()))
    }

    private fun frame(className: String, method: String) =
        StackTraceElement(className, method, "File.kt", 1)

    @Test
    fun `an absurdly long frame cannot flood the report`() {
        val rendered = HotspotSummary.render(
            mapOf("WM.task-3: " + "x".repeat(500) to 5),
            samples = 5,
        )
        assertTrue(rendered.length <= HotspotSummary.MAX_LINE_CHARS * HotspotSummary.MAX_LINES)
    }
}
