package com.vladimir.messenger.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Разбор строки прямого канала: карточка «Сеть сообщений» должна говорить
 * словами, работает ли канал и нужен ли обходной путь. Тест чистый (без
 * Android), поэтому его гоняет scripts/ci/check-chat-history.sh на runner.
 *
 * Владелец 2026-12-22: «везде нужно скрыть ipv6» - человек не должен видеть
 * слов об адресных стеках; разбор полей остаётся, меняются только слова.
 */
class DirectChannelTextTest {

    @Test
    fun dualStackWithPublicPathNeedsNoRelay() {
        val state = requireNotNull(
            DirectChannelText.parse("DIRECT: bind=ipv6 public=ipv6 lan_v6=yes relay=not-needed"),
        )
        assertTrue(state.up)
        assertFalse(state.relayNeeded)
        val human = DirectChannelText.humanize(
            "DIRECT: bind=ipv6 public=ipv6 lan_v6=yes relay=not-needed",
        )
        assertTrue(human.contains("на связи"))
        assertTrue(human.contains("из интернета нас видно"))
        assertTrue(human.contains("обходной путь не нужен"))
    }

    @Test
    fun ipv4OnlyNetworkIsSaidPlainly() {
        val human = DirectChannelText.humanize(
            "DIRECT: bind=ipv4 public=ipv4 lan_v6=no relay=fallback",
        )
        assertTrue(human.contains("на связи"))
        assertTrue(human.contains("обходным путём"))
    }

    @Test
    fun dualStackSocketWithIpv4ReflectionExplainsVisibility() {
        // Сокет dual-stack, но в интернет выходим через NAT: человеку важно
        // только, что его видно из интернета.
        val human = DirectChannelText.humanize(
            "DIRECT: bind=ipv6 public=ipv4 lan_v6=yes relay=not-needed",
        )
        assertTrue(human.contains("из интернета нас видно"))
        assertTrue(human.contains("обходной путь не нужен"))
    }

    @Test
    fun downChannelAndUnknownFormat() {
        val down = DirectChannelText.humanize("DIRECT: bind=down public=none lan_v6=no relay=fallback")
        assertTrue(down.contains("не поднят"))
        // Не наша строка — экран покажет только MQTT, без выдумок.
        assertEquals("", DirectChannelText.humanize(""))
        assertEquals("", DirectChannelText.humanize("MQTT: tcp broker"))
        assertNull(DirectChannelText.parse("DIRECT: public=ipv4"))
    }

    @Test
    fun addressStacksAreNeverShownToThePerson() {
        // Главное правило: ни IPv6, ни IPv4 в словах не появляются ни при
        // каком состоянии ядра - стеки скрыты из интерфейса.
        val states = listOf(
            "DIRECT: bind=ipv6 public=ipv6 lan_v6=yes relay=not-needed",
            "DIRECT: bind=ipv4 public=ipv4 lan_v6=no relay=fallback",
            "DIRECT: bind=ipv6 public=ipv4 lan_v6=yes relay=not-needed",
            "DIRECT: bind=down public=none lan_v6=no relay=fallback",
            "DIRECT: bind=ipv6 public=ipv4 lan_v6=yes relay=not-needed ipv6=off",
            "DIRECT: bind=ipv6 public=none lan_v6=no relay=fallback ipv6=off",
        )
        for (raw in states) {
            val human = DirectChannelText.humanize(raw)
            assertFalse("$human <- $raw", human.contains("IPv6"))
            assertFalse("$human <- $raw", human.contains("IPv4"))
        }
    }

    @Test
    fun killSwitchFieldIsStillParsedThoughNotShown() {
        // Ядро шлёт `ipv6=off`; разбор поля остаётся (настройка может вернуться),
        // но в словах его нет.
        val state = requireNotNull(DirectChannelText.parse("DIRECT: bind=ipv4 lan_v6=no ipv6=off"))
        assertFalse(state.ipv6Enabled)
        // Строка прежнего ядра (без поля) — считается включённым.
        assertTrue(requireNotNull(DirectChannelText.parse("DIRECT: bind=ipv6 lan_v6=no")).ipv6Enabled)
    }

    @Test
    fun unknownFieldsDoNotBreakParsing() {
        // Ядро может добавить поле: старые строки обязаны читаться.
        val state = requireNotNull(
            DirectChannelText.parse("DIRECT: bind=ipv6 public=ipv6 lan_v6=yes relay=not-needed mtu=1200"),
        )
        assertEquals("ipv6", state.bind)
        assertEquals("not-needed", state.relay)
    }
}
