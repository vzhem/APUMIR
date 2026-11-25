package com.vladimir.messenger.data.swarm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Чужие сообщения — только по выключателю «Я сервер».
 *
 * Владелец 2026-11-25: «Телефон с хорошим зарядом на вайфай и на зарядке должен
 * тоже спокойно работать. Дополнительную работу нужно сделать чтобы можно
 * включить в настройках что я сервер». Отчёт того же дня (CUBOT KINGKONG X,
 * 4 ч 02 мин, зарядка 100 %, Wi-Fi, «Я сервер» = выкл): 115,8 % одного ядра,
 * 199 128 входящих кадров брокера, 4 238 чужих записей на 12 получателей и
 * ноль своей переписки. Правило проверяется арифметикой, без Android.
 */
class ForeignTransitPolicyTest {

    /** Выключено — телефон работает абонентом, даже на зарядке в Wi-Fi. */
    @Test
    fun aChargedPhoneOnWifiTakesNoForeignMessagesWithoutServerRole() {
        assertFalse(ForeignTransitPolicy.allowed(serverMode = false))
        assertFalse(ForeignTransitPolicy.allowed(serverMode = false, throttled = false))
    }

    /** Включённое «Я сервер» — единственное условие для чужой работы. */
    @Test
    fun theServerRoleAloneEnablesForeignMessages() {
        assertTrue(ForeignTransitPolicy.allowed(serverMode = true))
    }

    /** Самоконтроль нагрузки сильнее любого режима, включая серверный. */
    @Test
    fun aThrottledPhoneTakesNothingEvenWhenItIsTheServer() {
        assertFalse(ForeignTransitPolicy.allowed(serverMode = true, throttled = true))
        assertFalse(ForeignTransitPolicy.allowed(serverMode = false, throttled = true))
    }
}
