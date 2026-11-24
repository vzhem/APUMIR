package com.vladimir.messenger.data.swarm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Посредничество для чужих сообщений — только на зарядке и в Wi-Fi.
 *
 * Отчёт владельца CUBOT KINGKONG 9 (2026-11-23, 3 ч 23 мин, переписки ноль):
 * чужих записей 4 433 на 12 получателей и ядро, занятое круглосуточно. Правило
 * проверяется арифметикой, без Android: спор «а точно ли оно работает» не
 * должен зависеть от телефона под рукой.
 */
class ForeignTransitPolicyTest {

    @Test
    fun foreignMessagesAreTakenOnlyOnChargerAndWifi() {
        assertTrue(ForeignTransitPolicy.allowed(charging = true, metered = false))
    }

    @Test
    fun aPhoneOnBatteryTakesNoForeignMessages() {
        assertFalse(ForeignTransitPolicy.allowed(charging = false, metered = false))
    }

    @Test
    fun aChargerOnMobileInternetTakesNoForeignMessages() {
        assertFalse(ForeignTransitPolicy.allowed(charging = true, metered = true))
    }

    @Test
    fun neitherConditionAloneIsEnough() {
        assertFalse(ForeignTransitPolicy.allowed(charging = false, metered = true))
    }

    /**
     * Владелец 2026-11-24: включённый «Я сервер» означает «выполняй весь
     * процесс», а не «жди зарядку». Отчёт с того же телефона (21:04) показал,
     * как дорого это стоит: 120 % ядра за сессию.
     */
    @Test
    fun serverModeTakesForeignMessagesWithoutACharger() {
        assertTrue(
            ForeignTransitPolicy.allowed(charging = false, metered = false, serverMode = true),
        )
        assertTrue(
            ForeignTransitPolicy.allowed(charging = false, metered = true, serverMode = true),
        )
    }

    /** Самоконтроль нагрузки сильнее любого режима, включая серверный. */
    @Test
    fun aThrottledPhoneTakesNothingEvenWhenItIsTheServer() {
        assertFalse(
            ForeignTransitPolicy.allowed(
                charging = true,
                metered = false,
                serverMode = true,
                throttled = true,
            ),
        )
        assertFalse(
            ForeignTransitPolicy.allowed(
                charging = true,
                metered = false,
                serverMode = false,
                throttled = true,
            ),
        )
    }
}
