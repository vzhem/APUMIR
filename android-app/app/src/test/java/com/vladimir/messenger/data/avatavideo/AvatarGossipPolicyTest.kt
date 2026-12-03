package com.vladimir.messenger.data.avatavideo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Троттлинг служебного обмена видеоаватара (см. [AvatarGossipPolicy]).
 *
 * Повод — отчёт `apu-diag/6` от 2026-11-24: телефон в простое держал 105 %
 * одного ядра, а в «[видеоаватары]» стояли 13083 принятых объявления и 35300
 * «не ушло сразу». Проверяем именно то, что даёт нагрузку: обход контактов и
 * запросы привязки не должны повторяться на каждый чужой кадр.
 */
class AvatarGossipPolicyTest {
    @Test
    fun `client background periodic sweep is halved without affecting server or foreground`() {
        assertEquals(600_000L, AvatarGossipPolicy.periodicRetryMs(false, false))
        assertEquals(300_000L, AvatarGossipPolicy.periodicRetryMs(true, false))
        assertEquals(300_000L, AvatarGossipPolicy.periodicRetryMs(false, true))
    }


    private val t0 = 1_000_000L

    @Test
    fun `first sweep always runs and then waits the full interval`() {
        assertTrue(AvatarGossipPolicy.sweepDue(t0, 0L))
        // Обход только что был — второй сразу не нужен.
        assertFalse(AvatarGossipPolicy.sweepDue(t0, t0))
        assertFalse(AvatarGossipPolicy.sweepDue(t0 + 1, t0))
        assertFalse(
            AvatarGossipPolicy.sweepDue(
                t0 + AvatarGossipPolicy.SWEEP_MIN_INTERVAL_MS - 1, t0,
            ),
        )
        assertTrue(
            AvatarGossipPolicy.sweepDue(
                t0 + AvatarGossipPolicy.SWEEP_MIN_INTERVAL_MS, t0,
            ),
        )
    }

    @Test
    fun `incoming announces cannot sweep more often than once per interval`() {
        var lastSweep = 0L
        var sweeps = 0
        // Сто чужих объявлений подряд в течение одной секунды — обход один.
        for (i in 0 until 100) {
            val now = t0 + i * 10
            if (AvatarGossipPolicy.sweepDue(now, lastSweep)) {
                lastSweep = now
                sweeps += 1
            }
        }
        assertTrue("обход не чаще раза в интервал, а был $sweeps", sweeps == 1)
    }

    @Test
    fun `clock moved backwards still allows a sweep`() {
        assertTrue(AvatarGossipPolicy.sweepDue(t0 - 60_000, t0))
        assertTrue(AvatarGossipPolicy.bindingAskDue(t0 - 60_000, t0))
    }

    @Test
    fun `binding ask is throttled per peer`() {
        assertTrue(AvatarGossipPolicy.bindingAskDue(t0, 0L))
        assertFalse(AvatarGossipPolicy.bindingAskDue(t0 + 60_000, t0))
        assertTrue(
            AvatarGossipPolicy.bindingAskDue(
                t0 + AvatarGossipPolicy.BINDING_ASK_MIN_INTERVAL_MS, t0,
            ),
        )
    }

    @Test
    fun `same video rewrites metadata only after a minute`() {
        assertTrue("новый ролик пишем сразу", AvatarGossipPolicy.metaRewriteNeeded(t0, false, t0))
        assertFalse(
            "тот же ролик и свежий lastSeen — записи нет",
            AvatarGossipPolicy.metaRewriteNeeded(t0, true, t0),
        )
        assertTrue(
            "тот же ролик, но lastSeen устарел",
            AvatarGossipPolicy.metaRewriteNeeded(
                t0 + AvatarGossipPolicy.META_REWRITE_MIN_INTERVAL_MS, true, t0,
            ),
        )
        assertTrue(
            "записи нет вовсе — пишем",
            AvatarGossipPolicy.metaRewriteNeeded(t0, true, 0L),
        )
    }

    @Test
    fun `report delta separates lifetime numbers from the window`() {
        // Отчёт 2026-11-24 14:59: «не ушло сразу» = 49 356 — это НАКОПЛЕННОЕ
        // число, и его прочитали как 13 минут повторов. Прирост и окно
        // считаются отдельно, поэтому цифра «за всё время» больше не врёт.
        assertEquals(2L, AvatarGossipPolicy.deltaSince(49_356L, 49_354L))
        assertEquals("сброс настроек не даёт отрицательного прироста", 0L, AvatarGossipPolicy.deltaSince(10L, 90L))
        assertEquals(13L, AvatarGossipPolicy.reportWindowMinutes(t0 + 13 * 60_000, t0))
        assertEquals("первого отчёта ещё не было", 0L, AvatarGossipPolicy.reportWindowMinutes(t0, 0L))
        assertEquals("часы перевели назад — окна нет", 0L, AvatarGossipPolicy.reportWindowMinutes(t0, t0 + 60_000))
    }

    @Test
    fun `counters are flushed in batches rather than per event`() {
        assertTrue(AvatarGossipPolicy.counterFlushDue(t0, 0L))
        assertFalse(AvatarGossipPolicy.counterFlushDue(t0 + 1_000, t0))
        assertTrue(
            AvatarGossipPolicy.counterFlushDue(t0 + AvatarGossipPolicy.COUNTER_FLUSH_MS, t0),
        )
    }
}
