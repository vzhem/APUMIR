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

    private fun tasks(
        slow: suspend () -> Unit,
        fast: suspend () -> Unit,
        coreRunning: Boolean = true,
    ) = PiggybackTasks(
        registerInDirectoryIfDue = fast,
        heartGameBroadcast = fast,
        peerRankBroadcast = fast,
        publishProfile = fast,
        gifBootstrap = fast,
        stickerSync = slow,
        proxyCycle = fast,
        addressBookShare = fast,
        addressBookBackup = fast,
        coreRunning = { coreRunning },
    )

    private fun awaitFinished(unit: PiggybackTasks) = runBlocking {
        withTimeout(20_000) {
            while (unit.isRunning()) delay(20)
        }
    }

    @Test
    fun `a slow task does not hold the others`() {
        val started = AtomicInteger()
        val concurrent = AtomicInteger()
        val peak = AtomicInteger()
        suspend fun enter() {
            started.incrementAndGet()
            peak.updateAndGet { maxOf(it, concurrent.incrementAndGet()) }
        }
        suspend fun leave() = concurrent.decrementAndGet()

        // Стикеры «висят» 600 мс; остальные задачи обязаны пройти, не дожидаясь
        // его, — именно этого не было при последовательной цепочке.
        val unit = tasks(
            slow = { enter(); delay(600); leave() },
            fast = { enter(); delay(10); leave() },
        )
        unit.launch()
        awaitFinished(unit)
        assertEquals("all nine steps ran", 9, started.get())
        assertTrue("steps overlapped, peak=$peak", peak.get() > 1)
        assertEquals("nothing is left running", 0, concurrent.get())
    }

    @Test
    fun `core-only steps are skipped when the engine is down`() {
        val started = AtomicInteger()
        val unit = tasks(
            slow = { started.incrementAndGet() },
            fast = { started.incrementAndGet() },
            coreRunning = false,
        )
        unit.launch()
        awaitFinished(unit)
        // Три шага без ядра, шесть — с ядром (профиль, gif, стикеры, прокси,
        // адресная книга ×2).
        assertEquals(3, started.get())
    }

    @Test
    fun `a failing task is counted as run and does not cancel its neighbours`() {
        val started = AtomicInteger()
        val unit = tasks(
            slow = { started.incrementAndGet(); throw IllegalStateException("boom") },
            fast = { started.incrementAndGet(); delay(5) },
        )
        unit.launch()
        awaitFinished(unit)
        assertEquals(9, started.get())
    }
}
