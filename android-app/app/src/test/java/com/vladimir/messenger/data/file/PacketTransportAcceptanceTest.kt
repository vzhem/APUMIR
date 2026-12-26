package com.vladimir.messenger.data.file

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Семантика принятия пакетного транспорта (server7, v11.74.632):
 * ядро возвращает из sendMessage только прямой успех; пакет, честно
 * удержанный в relay-custody, для отправителя принят — иначе брокерный
 * путь навсегда «failed 3/3», а отправитель повторял кадр на каждой уборке.
 */
class PacketTransportAcceptanceTest {
    @Test fun directSuccessAccepts() {
        assertTrue(packetAccepted(sentDirectly = true, retainedInCustody = false))
    }

    @Test fun custodyRetentionAcceptsEvenWithoutDirect() {
        assertTrue(packetAccepted(sentDirectly = false, retainedInCustody = true))
    }

    @Test fun genuineRejectionStaysRejected() {
        assertFalse(packetAccepted(sentDirectly = false, retainedInCustody = false))
    }
}
