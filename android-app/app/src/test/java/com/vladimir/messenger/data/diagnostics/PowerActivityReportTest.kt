package com.vladimir.messenger.data.diagnostics

import com.vladimir.messenger.service.OutgoingPiggybackPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerActivityReportTest {

    @Test
    fun parsesLatestPowerLineFromLogcatAndRendersBreakdown() {
        val logcat = listOf(
            "11-21 12:00:00.000 1234 1250 I p2p_core: APU_POWER: window_active=false windows=1 stun=1 mdns_scan=1 mdns_pub=1 pex=2 ppres=0 mqtt_pres=3 mqtt_gossip=0 mqtt_relay_out=0 mqtt_in=5 quic_conn_out=1 quic_conn_in=0 quic_out=2 quic_in=1 quic_idle_closed=1",
            "11-21 12:05:00.000 1234 1250 I p2p_core: APU_POWER: window_active=true windows=2 stun=2 mdns_scan=2 mdns_pub=2 pex=4 ppres=3 mqtt_pres=8 mqtt_gossip=1 mqtt_relay_out=2 mqtt_in=19 mqtt_in_relay=12 mqtt_in_public=7 mqtt_in_dup=4 quic_conn_out=3 quic_conn_in=1 quic_out=11 quic_in=7 quic_idle_closed=2",
        )
        val parsed = PowerActivitySnapshot.parseLatest(logcat)
        assertTrue(parsed.nativePresent)
        assertTrue(parsed.nativeWindowActive)
        assertEquals(2L, parsed.nativeWindows)
        assertEquals(2L, parsed.stunProbes)
        assertEquals(4L, parsed.pexRounds)
        assertEquals(3L, parsed.directPresenceRounds)
        assertEquals(8L, parsed.mqttPresencePublishes)
        assertEquals(1L, parsed.mqttGossipPublishes)
        assertEquals(2L, parsed.mqttRelayPublishes)
        assertEquals(19L, parsed.mqttInboundEvents)
        // Разбивка по брокерам: без неё нельзя решать, нужен ли публичный брокер.
        assertEquals(12L, parsed.mqttInboundRelay)
        assertEquals(7L, parsed.mqttInboundPublic)
        assertEquals(4L, parsed.mqttInboundDuplicates)
        assertEquals(3L, parsed.quicConnectsOut)
        assertEquals(1L, parsed.quicAcceptsIn)
        assertEquals(11L, parsed.quicFramesOut)
        assertEquals(7L, parsed.quicFramesIn)
        assertEquals(2L, parsed.quicIdleClosed)

        val policy = OutgoingPiggybackPolicy()
        policy.noteUserOutgoing(10_000L)
        val ops = listOf(
            OperationHealth(
                operation = DiagnosticOperation.CORE_EVENTS,
                completed = 25,
                failed = 0,
                cancelled = 0,
                lastMs = 4,
                maxMs = 30,
                inFlight = 0,
                oldestInFlightMs = null,
                lastFinishedAgoMs = 100,
                totalMs = 210,
            ),
            OperationHealth(
                operation = DiagnosticOperation.PIGGYBACK_FLUSH,
                completed = 2,
                failed = 0,
                cancelled = 0,
                lastMs = 45,
                maxMs = 55,
                inFlight = 0,
                oldestInFlightMs = null,
                lastFinishedAgoMs = 500,
                totalMs = 95,
            ),
        )
        val rendered = parsed.render(
            piggyback = policy.snapshot(15_000L),
            operations = ops,
            chargeCounterUah = 3_850_000L,
            currentNowUa = -145_000L,
            rxBytesUid = 128_000L,
            txBytesUid = 64_000L,
        )
        assertTrue(rendered.contains("[расход энергии по узлам]"))
        assertTrue(rendered.contains("battery_charge_uah=3850000 · battery_current_now_ua=-145000"))
        assertTrue(rendered.contains("app_uid_rx_bytes=128000 · app_uid_tx_bytes=64000"))
        assertTrue(rendered.contains("piggyback_window_15s: active=true · remaining_ms=10000 · opened=1 · flushes=1"))
        assertTrue(rendered.contains("STUN=2 · mDNS_поиск=2 · mDNS_анонс=2 · PEX=4 · прямой_пульс=3"))
        assertTrue(rendered.contains("QUIC_закрыто_по_простою=2"))
        // Разбивка входящих по брокерам обязана быть в отчёте: по ней видно,
        // нужен ли публичный брокер и сколько дублей он приносит.
        assertTrue(rendered.contains("с нашего моста=12"))
        assertTrue(rendered.contains("с публичного брокера=7"))
        assertTrue(rendered.contains("дублей отброшено=4"))
        assertTrue(rendered.contains("отказываться от него нельзя"))
        assertTrue(rendered.contains("события_ядра=210мс"))
        assertTrue(rendered.contains("попутное_окно_15с=95мс"))
        // Сумма за всё время процесса не должна читаться как одна задержка
        // (отчёт `сервер7`: «файлы 69 889 411 мс»).
        assertTrue(rendered.contains("Сумма — не задержка"))
        // Без разбивки по типам строка не выдумывается.
        assertFalse(rendered.contains("события_ядра по типам"))
    }

    @Test
    fun rendersCoreEventBreakdownSoTheNextFixUsesANumber() {
        val ops = listOf(
            OperationHealth(
                operation = DiagnosticOperation.CORE_EVENTS,
                completed = 26_927,
                failed = 0,
                cancelled = 0,
                lastMs = 12,
                maxMs = 13_634,
                inFlight = 0,
                oldestInFlightMs = null,
                lastFinishedAgoMs = 7_005,
                totalMs = 3_052_285,
            ),
        )
        val details = listOf(
            OperationDetailHealth(DiagnosticOperation.CORE_EVENTS, "message_received", 900, 1_800_000, 5_200),
            OperationDetailHealth(DiagnosticOperation.CORE_EVENTS, "peer_discovered", 120, 40_000, 900),
        )
        val rendered = PowerActivitySnapshot().render(
            piggyback = OutgoingPiggybackPolicy().snapshot(5_000L),
            operations = ops,
            coreEventDetails = details,
        )
        assertTrue(rendered.contains("события_ядра=3052285мс"))
        assertTrue(
            rendered.contains(
                "события_ядра по типам (сумма за всё время процесса): " +
                    "message_received=1800000мс (900 раз, макс 5200мс), " +
                    "peer_discovered=40000мс (120 раз, макс 900мс)",
            ),
        )
    }

    /**
     * Самоконтроль нагрузки обязан быть виден в отчёте.
     *
     * Владелец 2026-11-24: серверный телефон «выполняет весь процесс, но тоже
     * себя контролирует». Проверить это можно только цифрами в отчёте: без
     * строки контроль остался бы обещанием.
     */
    @Test
    fun governorLineShowsBudgetDecisionAndReason() {
        val rendered = PowerActivitySnapshot().render(
            piggyback = OutgoingPiggybackPolicy().snapshot(5_000L),
            operations = emptyList(),
            loadGovernor = PowerActivitySnapshot.LoadGovernorLine(
                serverMode = true,
                budgetPercent = 60,
                loadPercent = 74,
                throttled = true,
                reason = "нагрузка 74% выше бюджета 60%",
                yields = 3,
            ),
        )
        assertTrue(rendered.contains("самоконтроль нагрузки: сервер=true · бюджет=60%"))
        assertTrue(rendered.contains("окно=74% · состояние=уступаем чужие копии"))
        assertTrue(rendered.contains("(нагрузка 74% выше бюджета 60%)"))
        assertTrue(rendered.contains("уступал раз=3"))
    }

    /** Нет замера — нет строки: выдумывать «0 % и всё хорошо» запрещено. */
    @Test
    fun governorLineIsAbsentUntilMeasured() {
        val rendered = PowerActivitySnapshot().render(
            piggyback = OutgoingPiggybackPolicy().snapshot(5_000L),
            operations = emptyList(),
        )
        assertFalse(rendered.contains("самоконтроль нагрузки"))
    }

    @Test
    fun emptyLogcatProducesHonestFallbackWithoutFabricatingCounters() {
        val parsed = PowerActivitySnapshot.parseLatest(emptyList())
        assertFalse(parsed.nativePresent)
        val rendered = parsed.render(
            piggyback = OutgoingPiggybackPolicy().snapshot(5_000L),
            operations = emptyList(),
        )
        assertTrue(rendered.contains("сводка APU_POWER ещё не попала в выборку logcat"))
    }
}
