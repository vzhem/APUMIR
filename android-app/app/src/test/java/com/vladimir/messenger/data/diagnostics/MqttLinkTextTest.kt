package com.vladimir.messenger.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Разбор строки MQTT ядра: одна и та же человекочитаемая строка нужна и
 * карточке «Сообщения сети», и отчёту «Логи». Тест чистый (без Android),
 * поэтому его гоняет scripts/ci/check-chat-history.sh на runner.
 */
class MqttLinkTextTest {

    @Test
    fun connectedLineIsReadAsLiveSession() {
        val state = requireNotNull(
            MqttLinkText.parse(
                "MQTT: tcp broker.example:1883, ConnAck 5 с назад, ошибка 12 с назад: Network timeout",
            ),
        )

        assertEquals("через брокер по TCP", state.path)
        assertEquals(5, state.connAckAgoSec)
        assertEquals(12, state.errorAgoSec)
        // Ошибка была РАНЬШЕ подтверждения: текущая сессия жива.
        assertTrue(state.connected)
        assertFalse(state.droppedAfterConnect)
        assertTrue(MqttLinkText.humanize("MQTT: tcp broker.example:1883, ConnAck 5 с назад").contains("На связи"))
    }

    @Test
    fun errorAfterConnectIsReadAsOwnReconnect() {
        val state = requireNotNull(
            MqttLinkText.parse(
                "MQTT: tcp broker.example:1883, ConnAck 120 с назад, ошибка 12 с назад: Connection refused",
            ),
        )

        assertFalse(state.connected)
        assertTrue(state.droppedAfterConnect)
        val human = MqttLinkText.humanize(
            "MQTT: tcp broker.example:1883, ConnAck 120 с назад, ошибка 12 с назад: Connection refused",
        )
        assertTrue(human.contains("Был перебой"))
        assertTrue(human.contains("подключаемся снова сами"))
    }

    @Test
    fun bridgeAndFailingLineKeepHumanWords() {
        val raw = "MQTT: wss bridge, ошибка 3 с назад: DNS lookup failed"
        val state = requireNotNull(MqttLinkText.parse(raw))

        assertEquals("через relay по TLS-443", state.path)
        assertNull(state.connAckAgoSec)
        assertFalse(state.connected)
        assertEquals("не удалось найти адрес узла", MqttLinkText.humanError(state.errorText))
        assertTrue(MqttLinkText.humanize(raw).contains("соединение восстанавливается автоматически"))
    }

    @Test
    fun initialRelayModeIsShownAsTls443() {
        val raw = "MQTT: наш брокер на relay-домене (единый рой), ConnAck 2 с назад"
        assertEquals("через relay по TLS-443", MqttLinkText.parse(raw)?.path)
        assertTrue(MqttLinkText.humanize(raw).contains("TLS-443"))
    }

    @Test
    fun unknownPathAndForeignTextAreNotMistakenForMqtt() {
        assertEquals("через наш сервер", MqttLinkText.parse("MQTT: наш брокер, ConnAck 1 с назад")?.path)
        assertEquals(
            "через наш сервер (прямой путь не прошёл)",
            MqttLinkText.parse("MQTT: наш брокер, переход на запасной, ConnAck 1 с назад")?.path,
        )
        // Продовый текст уточнили до «SOCKS5-мост»: человек должен видеть,
        // каким путём идёт связь, а не гадать, что за «мост».
        assertEquals("через SOCKS5-мост", MqttLinkText.parse("MQTT: SOCKS5 мост, ConnAck 1 с назад")?.path)
        assertNull(MqttLinkText.parse(""))
        assertNull(MqttLinkText.parse("MQTT: , ConnAck 1 с назад"))
        assertEquals("", MqttLinkText.humanize("не строка mqtt"))
    }

    @Test
    fun secondaryReserveIsParsedAndSeparatedFromError() {
        val state = requireNotNull(
            MqttLinkText.parse(
                "MQTT: tcp broker.example:1883, ConnAck 12 с назад, ошибка 12 с назад: " +
                    "Network timeout · mqtt_secondary=wss/starting",
            ),
        )

        assertEquals("wss/starting", state.secondary)
        // Хвост резерва не должен читаться как часть текста ошибки.
        assertEquals("Network timeout", state.errorText)
        // Резерв на relay ещё не готов — общего пути с роем на relay нет.
        assertFalse(state.hasCommonRelay)
    }

    @Test
    fun reserveReasonIsParsedAndHumanized() {
        // Отчёт server67 (2026-12-18): резерв висел в `starting`, и причины не
        // было видно. Теперь причина приходит кодом и не прилипает к ошибке.
        val state = requireNotNull(
            MqttLinkText.parse(
                "MQTT: tcp broker.example:1883, ConnAck 12 с назад, ошибка 12 с назад: " +
                    "Network timeout · mqtt_secondary=wss/backoff reason=network",
            ),
        )

        assertEquals("wss/backoff", state.secondary)
        assertEquals("network", state.secondaryReason)
        assertEquals("Network timeout", state.errorText)
        assertEquals("сеть не ответила или обрыв", MqttLinkText.humanSecondaryReason(state.secondaryReason))

        val bridge = requireNotNull(
            MqttLinkText.parse("MQTT: tcp broker.example:1883, ConnAck 12 с назад · mqtt_secondary=wss/starting reason=bridge_unavailable"),
        )
        assertEquals("bridge_unavailable", bridge.secondaryReason)
        assertTrue(MqttLinkText.humanSecondaryReason(bridge.secondaryReason).contains("мост отказал"))
    }

    @Test
    fun liveReserveHasNoReasonAndOldBuildingsAreTolerated() {
        val live = requireNotNull(
            MqttLinkText.parse("MQTT: tcp broker.example:1883, ConnAck 12 с назад · mqtt_secondary=wss/ready"),
        )
        assertEquals("wss/ready", live.secondary)
        assertNull(live.secondaryReason)

        val old = requireNotNull(
            MqttLinkText.parse("MQTT: tcp broker.example:1883, ConnAck 12 с назад · mqtt_secondary=wss/backoff"),
        )
        assertEquals("wss/backoff", old.secondary)
        assertNull(old.secondaryReason)
        assertEquals("нет данных", MqttLinkText.humanSecondaryReason(old.secondaryReason))
    }

    @Test
    fun readyRelayReserveMeansCommonBroker() {
        val raw = "MQTT: tcp broker.example:1883, ConnAck 12 с назад · mqtt_secondary=wss/ready"
        val state = requireNotNull(MqttLinkText.parse(raw))

        assertEquals("wss/ready", state.secondary)
        assertTrue(state.hasCommonRelay)
        assertTrue(MqttLinkText.commonBrokerLine(raw)!!.contains("общий брокер: есть"))
    }

    @Test
    fun relayPrimaryKeepsCommonBrokerEvenWithPublicReserve() {
        // Основной канал — relay, резерв — общий публичный брокер (разводка
        // «оба общих брокера»). Relay уже удержан основным каналом, поэтому
        // общий брокер есть, хотя резерв передатчиком не является.
        val raw = "MQTT: наш брокер на relay-домене (прямые брокеры не ответили), " +
            "ConnAck 2 с назад · mqtt_secondary=public_tcp/starting"
        val state = requireNotNull(MqttLinkText.parse(raw))

        assertEquals("public_tcp/starting", state.secondary)
        assertTrue(state.primaryIsRelay)
        assertTrue(state.hasCommonRelay)
        assertTrue(MqttLinkText.commonBrokerLine(raw)!!.contains("общий брокер: есть"))
    }

    @Test
    fun relayPrimaryWithoutSecondaryTailStillCommon() {
        // Старые сборки не присылают хвост mqtt_secondary: режим всё равно
        // говорит, что основной канал — наш relay-домен.
        val raw = "MQTT: наш брокер на relay-домене (единый рой), ConnAck 2 с назад"
        val state = requireNotNull(MqttLinkText.parse(raw))

        assertNull(state.secondary)
        assertTrue(state.primaryIsRelay)
        assertTrue(state.hasCommonRelay)
    }

    @Test
    fun theErrorLineDoesNotRepeatItselfWhenTheTranslationMatches() {
        // Отчёт HONOR ALI-NX1 (2026-12-18): перевод совпадал с сырым текстом,
        // и строка читалась как две ошибки подряд.
        val unknown = "Mqtt state: Last pingreq isn't acked"
        assertEquals("last_error=$unknown", MqttLinkText.errorLine(unknown))
        // Известная ошибка переводится, и сырой текст всё же добавляем: он короче
        // и отличается, значит несёт то, чего в переводе нет.
        assertEquals("last_error=не дождались ответа (timed out)", MqttLinkText.errorLine("timed out"))
    }

    @Test
    fun agoAndErrorsAreHumanReadable() {
        assertEquals("45 с назад", MqttLinkText.humanAgo(45))
        assertEquals("6 мин назад", MqttLinkText.humanAgo(6 * 60))
        assertEquals("3 ч назад", MqttLinkText.humanAgo(3 * 3600))
        assertEquals("2 дн назад", MqttLinkText.humanAgo(2 * 86_400))
        assertEquals("не дождались ответа", MqttLinkText.humanError("timed out"))
        assertEquals("узел не принял связь", MqttLinkText.humanError("connection refused"))
        assertEquals("сеть не ответила", MqttLinkText.humanError(""))
    }
}
