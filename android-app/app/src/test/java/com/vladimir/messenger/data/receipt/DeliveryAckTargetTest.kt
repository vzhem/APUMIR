package com.vladimir.messenger.data.receipt

import com.vladimir.messenger.data.local.entity.MessageEntity
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Отчёт CUBOT KINGKONG 9 (2026-12-05): `ACK без локальной строки=3475` при трёх
 * живых сообщениях. Число читалось как массовая потеря переписки, хотя это
 * квитанции на разовые служебные кадры ядра, у которых строки нет по
 * устройству. Эти тесты держат ту грань: «нечего искать» — не «потеряли».
 */
class DeliveryAckTargetTest {

    private fun row(
        mine: Boolean = true,
        status: String = "SENT",
    ) = MessageEntity(
        id = "m1",
        chatId = "chat",
        senderId = if (mine) "pk_self" else "pk_peer",
        content = "text",
        timestamp = 1,
        isFromMe = mine,
        status = status,
    )

    @Test
    fun addressHintFrameHasNoRowByDesignAndIsNotAFailure() {
        // ppres- — подсказка адреса: ядро не кладёт её в очередь намеренно.
        assertEquals(
            DeliveryAckTarget.SERVICE,
            DeliveryAckTarget.classify("ppres-01234567-89ab-4cde-8123-456789abcdef", null),
        )
        assertEquals(
            DeliveryAckTarget.SERVICE,
            DeliveryAckTarget.classify("ppres-eph1-01234567-89ab-4cde-8123-456789abcdef", null),
        )
    }

    @Test
    fun identityRequestFrameHasNoRowByDesignAndIsNotAFailure() {
        assertEquals(
            DeliveryAckTarget.SERVICE,
            DeliveryAckTarget.classify("pidreq-pk_0123456789abcdef", null),
        )
    }

    @Test
    fun transportFrameWithoutRowStaysService() {
        assertEquals(
            DeliveryAckTarget.SERVICE,
            DeliveryAckTarget.classify("eph1-01234567-89ab-4cde-8123-456789abcdef", null),
        )
        assertEquals(
            DeliveryAckTarget.SERVICE,
            DeliveryAckTarget.classify("push1-01234567-89ab-4cde-8123-456789abcdef", null),
        )
    }

    @Test
    fun ordinaryMessageWithoutRowIsStillReportedAsMissing() {
        // Настоящая переписка: строки нет — это по-прежнему «без локальной строки».
        assertEquals(
            DeliveryAckTarget.UNKNOWN,
            DeliveryAckTarget.classify("01234567-89ab-4cde-8123-456789abcdef", null),
        )
    }

    @Test
    fun ownWaitingRowMatchesAndTerminalRowDoesNot() {
        assertEquals(DeliveryAckTarget.MATCHED, DeliveryAckTarget.classify("m1", row(status = "SENT")))
        assertEquals(DeliveryAckTarget.MATCHED, DeliveryAckTarget.classify("m1", row(status = "QUEUED_OFFLINE")))
        assertEquals(DeliveryAckTarget.TERMINAL, DeliveryAckTarget.classify("m1", row(status = "DELIVERED")))
        assertEquals(DeliveryAckTarget.TERMINAL, DeliveryAckTarget.classify("m1", row(status = "READ")))
    }

    @Test
    fun rowOfTheOtherSideIsNotMine() {
        assertEquals(DeliveryAckTarget.NOT_MINE, DeliveryAckTarget.classify("m1", row(mine = false)))
    }

    @Test
    fun serviceFrameWithForeignRowIsForeignNotMissing() {
        // Строка есть, но не наша: кадр переслан, отправляли не мы.
        assertEquals(
            DeliveryAckTarget.FOREIGN_SERVICE,
            DeliveryAckTarget.classify("eph1-01234567-89ab-4cde-8123-456789abcdef", row(mine = false)),
        )
    }
}
