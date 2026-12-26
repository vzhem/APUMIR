package com.vladimir.messenger.data.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/**
 * Пробуждение не должно размножать собственные запросы.
 *
 * Отчёт владельца 2026-12-25 (10:49, CUBOT KINGKONG 9): 22 метки
 * `MAILBOX_STARTED`/`MAILBOX_RETRY` за три минуты, два `MAILBOX_STARTED` с
 * разницей 3 мс, 11 проходов пробуждения и 31,4 с за шесть минут — при том что
 * стоит `BackoffPolicy.EXPONENTIAL, 15 с` и пауза обязана была расти.
 */
@RunWith(JUnit4::class)
class PushWakeDrainPolicyTest {

    @Test
    fun theChainHasExactlyOneName() {
        assertEquals("apu_push_wake_drain_v1", PushWakeDrainPolicy.UNIQUE_NAME)
    }

    @Test
    fun anExistingChainNeverStartsItsBackoffAgain() {
        // Вот из-за этого отсчёт и начинался заново каждые 15 с: запрос был
        // каждый раз новый, и лестница WorkManager'а не успевала вырасти.
        assertFalse(PushWakeDrainPolicy.startsFreshBackoff(chainAlreadyExists = true))
    }

    @Test
    fun theFirstSignalStillStartsImmediately() {
        // Первый сигнал пробуждения ждать не должен — иначе сообщение придёт
        // с задержкой там, где её раньше не было.
        assertTrue(PushWakeDrainPolicy.startsFreshBackoff(chainAlreadyExists = false))
    }

    @Test
    fun theChainAppendsInsteadOfDroppingALateSignal() {
        // KEEP выбросил бы сигнал, пришедший пока прежняя задача ещё
        // возвращается, — то самое «потерянное прибытие».
        assertEquals("APPEND_OR_REPLACE", PushWakeDrainPolicy.CHAIN_POLICY_NAME)
    }
}
