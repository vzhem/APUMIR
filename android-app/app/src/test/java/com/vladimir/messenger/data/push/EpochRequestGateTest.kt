package com.vladimir.messenger.data.push

import org.junit.Assert.assertEquals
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
    fun clocksGoingBackDoNotOpenTheWindow() {
        // Смена часового пояса/синхронизация: «прошло» становится отрицательным.
        // Раньше это читалось как «прошло очень давно» и давало новую просьбу.
        assertEquals(
            EpochRequestGate.Verdict.CLOCK_WENT_BACK,
            EpochRequestGate.decide(start, start - 60_000L, window),
        )
    }

    @Test
    fun theWindowIsPerPairBecauseTheInputIsOnePair() {
        // Адрес просьбы — конкретная пара: у второй пары свой отсчёт, и «первая
        // просьба» для неё разрешена, хотя у первой окно ещё открыто.
        assertEquals(EpochRequestGate.Verdict.THROTTLE, EpochRequestGate.decide(start, start + 1_000L, window))
        assertEquals(EpochRequestGate.Verdict.ALLOW, EpochRequestGate.decide(0L, start + 1_000L, window))
    }
}
