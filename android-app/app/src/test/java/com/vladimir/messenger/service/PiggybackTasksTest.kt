package com.vladimir.messenger.service

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Попутные задачи после отправки.
 *
 * Повод: отчёты `v11.74.559` (2026-11-22). `piggyback_flush` показывал ровно
 * 12 045 / 13 836 мс при бюджете 12 000, а сразу за ним шли
 * `sticker catalog bootstrap failed: Timed out waiting for 12000 ms` и
 * `AddressBook backup failed` — один общий таймер обрезал последовательный
 * список, и хвост выглядел как две отдельные поломки.
 */
class PiggybackTasksTest {

    private fun awaitFinished(unit: PiggybackTasks) = runBlocking {
        withTimeout(20_000) {
            while (unit.isRunning()) delay(20)
        }
    }

    @Test
    fun `conversation interrupts optional work and schedules another opportunity`() = runBlocking {
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val cancelled = kotlinx.coroutines.CompletableDeferred<Unit>()
        val activity = ConversationActivity({ 10L })
        val deferred = AtomicInteger()
        val unit = PiggybackTasks(budgetMs = 5_000, conversation = activity,
            defer = { deferred.incrementAndGet() }, measure = { it() })
        unit.launch(listOf("optional" to {
            started.complete(Unit)
            try { delay(5_000) } finally { cancelled.complete(Unit) }
        }))
        withTimeout(5_000) { started.await() }
        activity.note()
        withTimeout(5_000) { cancelled.await() }
        assertEquals(1, deferred.get())
    }

    @Test
    fun `a slow task does not hold the others`() {
        val started = AtomicInteger()
        val concurrent = AtomicInteger()
        val peak = AtomicInteger()
        suspend fun enter() {
            started.incrementAndGet()
            // Не одним updateAndGet: его лямбда может выполниться повторно при
            // конкуренции, а счётчик внутри неё тогда увеличится дважды.
            val now = concurrent.incrementAndGet()
            while (true) {
                val seen = peak.get()
                if (now <= seen || peak.compareAndSet(seen, now)) break
            }
        }
        suspend fun leave() = concurrent.decrementAndGet()

        // «Стикеры» висят 600 мс; остальные задачи обязаны пройти, не дожидаясь
        // их, — именно этого не было при последовательной цепочке.
        //
        // Бюджет 5 с: замер шага идёт через RuntimeDiagnostics, а тот на телефоне
        // поднимает Handler главного потока. В JVM без Android он бросает
        // исключение, и шаг считается упавшим — с бесконечным бюджетом тест
        // «проходил» бы, ничего не проверив.
        val unit = PiggybackTasks(conversation = ConversationActivity({ 0L }), defer = {}, budgetMs = 5_000, measure = { it() })
        unit.launch(
            listOf(
                "stickers" to { enter(); delay(600); leave() },
                "registry" to { enter(); delay(10); leave() },
                "heart" to { enter(); delay(10); leave() },
            ),
        )
        awaitFinished(unit)
        assertEquals("every step ran", 3, started.get())
        assertTrue("steps overlapped, peak=${peak.get()}", peak.get() > 1)
        // «Ещё идёт» — это про сам набор, а счётчик закрытий у дочерних задач
        // может отстать на один шаг планировщика: ждём его, а не падаем на гонке.
        val deadline = System.nanoTime() + 5_000_000_000L
        while (concurrent.get() != 0 && System.nanoTime() < deadline) Thread.sleep(10)
        assertEquals("nothing is left running", 0, concurrent.get())
    }

    @Test
    fun `a failing task does not cancel its neighbours`() {
        val started = AtomicInteger()
        val unit = PiggybackTasks(conversation = ConversationActivity({ 0L }), defer = {}, budgetMs = 5_000, measure = { it() })
        unit.launch(
            listOf(
                "stickers" to { started.incrementAndGet(); throw IllegalStateException("boom") },
                "registry" to { started.incrementAndGet(); delay(5) },
            ),
        )
        awaitFinished(unit)
        assertEquals(2, started.get())
    }

    @Test
    fun `a task over its budget is cut and reported without touching the rest`() {
        val started = AtomicInteger()
        val unit = PiggybackTasks(conversation = ConversationActivity({ 0L }), defer = {}, budgetMs = 100, measure = { it() })
        unit.launch(
            listOf(
                "stickers" to { delay(5_000); started.incrementAndGet() },
                "registry" to { started.incrementAndGet() },
            ),
        )
        awaitFinished(unit)
        // Зависшая задача обрезана по своему бюджету; соседняя дошла.
        assertEquals(1, started.get())
    }

    @Test
    fun `a second launch while running is ignored`() {
        val started = AtomicInteger()
        val unit = PiggybackTasks(conversation = ConversationActivity({ 0L }), defer = {}, budgetMs = 5_000, measure = { it() })
        val plan = listOf<Pair<String, suspend () -> Unit>>("slow" to { started.incrementAndGet(); delay(300) })
        unit.launch(plan)
        unit.launch(plan)
        awaitFinished(unit)
        assertEquals("the second window was coalesced", 1, started.get())
    }
}
