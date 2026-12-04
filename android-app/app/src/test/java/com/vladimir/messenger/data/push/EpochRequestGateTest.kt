package com.vladimir.messenger.data.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Окно просьбы об эпохе проверяется арифметикой, без Android и без сети.
 *
 * Отчёт владельца на `v11.74.560`: `просьб_об_эпохе=421` за 1 ч 16 мин при семи
 * собеседниках, у которых эпоха уже была сохранена (`эпоха_чужая: повтор=926`).
 * Ограничитель в просьбе не был проблемой сам по себе — его снимали из другой
 * ветки, и повторялся ровно тот кадр, который уже не менял ничего.
 */
class EpochRequestGateTest {
    private val window = 5 * 60_000L
    private val start = 1_700_000_000_000L

    @Test
    fun aFirstRequestIsAlwaysAllowed() {
        assertEquals(EpochRequestGate.Verdict.ALLOW, EpochRequestGate.decide(0L, start, window))
    }

    @Test
    fun aSecondRequestInsideTheWindowIsHeld() {
        assertEquals(
            EpochRequestGate.Verdict.THROTTLE,
            EpochRequestGate.decide(start, start + window - 1, window),
        )
    }

    @Test
    fun aRequestExactlyOneWindowLaterIsAllowed() {
        assertEquals(
            EpochRequestGate.Verdict.ALLOW,
            EpochRequestGate.decide(start, start + window, window),
        )
    }

    @Test
    fun anUnansweredPairIsAskedLessAndLessOften() {
        // Отчёт CUBOT KINGKONG 9 (2026-11-23, 3 ч 23 мин): `просьб_об_эпохе=649`
        // — это одна просьба в пять минут каждой паре всю сессию, хотя
        // собеседники на старых сборках не отвечают никогда.
        val base = EpochRequestGate.BASE_WINDOW_MS
        assertEquals(base, EpochRequestGate.requestWindowMs(0))
        assertEquals(base, EpochRequestGate.requestWindowMs(1))
        assertEquals(base * 2, EpochRequestGate.requestWindowMs(2))
        assertEquals(base * 4, EpochRequestGate.requestWindowMs(3))
        assertEquals(base * 8, EpochRequestGate.requestWindowMs(4))
        // Потолок — час: дальше ждать бессмысленно, а кадр всё равно уходит.
        assertEquals(60 * 60_000L, EpochRequestGate.requestWindowMs(5))
        assertEquals(60 * 60_000L, EpochRequestGate.requestWindowMs(Int.MAX_VALUE))
        var previous = 0L
        for (unanswered in 0..40) {
            val windowMs = EpochRequestGate.requestWindowMs(unanswered)
            assert(windowMs >= previous) { "окно не должно убывать: $unanswered" }
            assert(windowMs <= 60 * 60_000L) { "окно не должно превышать час: $unanswered" }
            previous = windowMs
        }
        // Ступенчатое окно работает вместе с решением, а не вместо него.
        val start = 1_700_000_000_000L
        val window60 = EpochRequestGate.requestWindowMs(6)
        assertEquals(
            EpochRequestGate.Verdict.THROTTLE,
            EpochRequestGate.decide(start, start + 20 * 60_000L, window60),
        )
        assertEquals(
            EpochRequestGate.Verdict.ALLOW,
            EpochRequestGate.decide(start, start + window60, window60),
        )
    }

    @Test
    fun clocksGoingBackDoNotOpenTheWindow() {
        // Смена часового пояса/синхронизация: «прошло» становится отрицательным.
        // Раньше это читалось как «прошло очень давно» и давало новую просьбу.
        assertEquals(
            EpochRequestGate.Verdict.CLOCK_WENT_BACK,
            EpochRequestGate.decide(start, start - 60_000L, window),
        )
    }

    @Test
    fun aPairThatNeverAnswersIsAskedThreeTimesOnly() {
        // Отчёт 2026-12-04 (CUBOT KINGKONG 9, 17 ч): `просьб_об_эпохе=1084` при
        // `эпох_собеседников=7` и 11 маршрутах. Просьба — тот же кадр, что и
        // объявление, и каждая добавляет durable-копию в relay-очередь. После
        // третьей она не узнаёт ничего нового: старая сборка не ответит
        // никогда, а вернувшийся из офлайна собеседник получит уже
        // отправленную копию.
        assertTrue(EpochRequestGate.shouldAsk(0))
        assertTrue(EpochRequestGate.shouldAsk(1))
        assertTrue(EpochRequestGate.shouldAsk(2))
        assertFalse(EpochRequestGate.shouldAsk(3))
        assertFalse(EpochRequestGate.shouldAsk(8))
        assertEquals(3, EpochRequestGate.MAX_REQUESTS_PER_PAIR)
    }

    @Test
    fun theWindowIsPerPairBecauseTheInputIsOnePair() {
        // Адрес просьбы — конкретная пара: у второй пары свой отсчёт, и «первая
        // просьба» для неё разрешена, хотя у первой окно ещё открыто.
        assertEquals(EpochRequestGate.Verdict.THROTTLE, EpochRequestGate.decide(start, start + 1_000L, window))
        assertEquals(EpochRequestGate.Verdict.ALLOW, EpochRequestGate.decide(0L, start + 1_000L, window))
    }
}
