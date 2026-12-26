package com.vladimir.messenger.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CorePolledFactsTest {
    private val full = "DIRECT: bind=ipv6 public=ipv4 lan_v6=yes relay=fallback ipv6=on " +
        "relayq=12,3,40,55,4,2,1000,3600 dropf=7 dropo=1 clsp=10 clsw=2 clsa=0 clsg=0 " +
        "pwr=3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20"

    private fun facts() = DiagnosticsFacts(
        createdAtMs = 0L, sessionStartedAtMs = 0L, appVersion = "test", androidRelease = "test",
        androidSdk = 0, device = "test", abis = "test", locale = "test",
        memoryUsedMb = 0L, memoryLimitMb = 0L, storageFreeMb = 0L,
        networkAvailable = false, networkTransport = "test", networkInternet = false,
        networkMetered = false, networkVpn = false, notificationsAllowed = false,
        proxyTunnel = false, swarmMode = "test", serverMode = false,
        batteryPercent = 0, batteryCharging = false, powerSave = false,
        batteryExempt = false, deviceIdle = false, coreRunning = false,
        coreBuild = "test", coreStage = "", coreReady = false, coreRestarts = 0L,
        networkStatus = "test", connectedPeers = 0L, pendingEvents = 0L,
        relayCustody = "test", relayQuarantine = 0L, mqttLine = "test",
        transferStates = emptyMap(), failureCodes = emptyList(), lastFailureAtMs = null,
        custodyBytes = 0L, counters = emptyMap(),
    )

    @Test fun parsesQueueDropsAndClassesFromDirectLine() {
        val facts = RelayQueueCoreFacts.parse(full)!!
        assertEquals(12L, facts.own)
        assertEquals(3L, facts.ownTransients)
        assertEquals(40L, facts.foreign)
        assertEquals(55L, facts.total)
        assertEquals(4L, facts.recipients)
        assertEquals(2L, facts.ownEvictions)
        assertEquals(1000L, facts.ownLimit)
        assertEquals(3600L, facts.ownOldestSecs)
        assertEquals(7L, facts.droppedFullForeign)
        assertEquals(1L, facts.droppedFullOwn)
        assertEquals("личное 10, пробуждение 2", facts.byClass)
    }

    @Test fun oldCoreLineWithoutTokensFallsBackToNull() {
        val old = "DIRECT: bind=ipv4 public=none lan_v6=no relay=fallback ipv6=on"
        assertNull(RelayQueueCoreFacts.parse(old))
        assertNull(parsePolledPower(old))
        assertNull(RelayQueueCoreFacts.parse(""))
        assertNull(RelayQueueCoreFacts.parse(null))
    }

    @Test fun malformedRelayqIsRejectedNotInvented() {
        assertNull(RelayQueueCoreFacts.parse("DIRECT: relayq=1,2,3"))
        assertNull(RelayQueueCoreFacts.parse("DIRECT: relayq=a,b,c,d,e,f,g,h"))
    }

    @Test fun powerTokenMapsAllCountersInSummaryLineOrder() {
        val power = parsePolledPower(full)!!
        assertTrue(power.nativePresent)
        assertEquals(3L, power.nativeWindows)
        assertEquals(4L, power.stunProbes)
        assertEquals(6L, power.mdnsPublishes)
        assertEquals(9L, power.mqttPresencePublishes)
        assertEquals(12L, power.mqttInboundEvents)
        assertEquals(13L, power.mqttInboundRelay)
        assertEquals(15L, power.mqttInboundDuplicates)
        assertEquals(18L, power.quicFramesOut)
        assertEquals(19L, power.quicFramesIn)
        assertEquals(20L, power.quicIdleClosed)
    }

    @Test fun overlayMarksQueueFactsPolledAndCumulative() {
        val facts = facts()
        val overlaid = facts.withRelayQueueCoreFacts(RelayQueueCoreFacts.parse(full))
        assertTrue(overlaid.relayQueuePolled)
        assertTrue(overlaid.relayQueueFullCumulative)
        assertTrue(overlaid.relayQueueOwnEvictionsAreCumulative)
        assertEquals(12L, overlaid.relayQueueOwn)
        assertEquals(40L, overlaid.relayQueueForeign)
        assertEquals(7L, overlaid.relayQueueFull)
        assertEquals(1L, overlaid.relayQueueDroppedOwnFull)
        assertEquals("личное 10, пробуждение 2", overlaid.relayQueueByClass)
        // Null (старое ядро) ничего не перекрывает и не выдумывает нули.
        val untouched = facts.withRelayQueueCoreFacts(null)
        assertFalse(untouched.relayQueuePolled)
        assertNull(untouched.relayQueueOwn)
    }

    @Test fun noOwnOldestMeansNullNotMinusOneSeconds() {
        val line = "DIRECT: relayq=0,0,0,0,0,0,1000,-1 dropf=0 dropo=0"
        val facts = RelayQueueCoreFacts.parse(line)!!
        assertEquals(-1L, facts.ownOldestSecs)
        assertNull(facts().withRelayQueueCoreFacts(facts).relayQueueOwnOldestSecs)
    }

    private val extended = " qfail=2,3,4,5,6 pexd=7,8,9 pexs=10,11,12 tr=13,14,15 " +
        "mr=16,17,18,19,20 pv=21,22,23 pubchg=24 stunage=25 stundue=26 sess=-1,27,28,29,30,31,32,33"

    @Test fun parsesExtendedFailureGroupsFromDirectLine() {
        val ext = CoreExtendedFacts.parse(full + extended)!!
        assertEquals(2L, ext.quicFailQueue)
        assertEquals(3L, ext.quicFailConnect)
        assertEquals(4L, ext.quicFailNoRoute)
        assertEquals(5L, ext.quicFailStreamTimeout)
        assertEquals(6L, ext.quicFailStream)
        assertEquals(7L, ext.pexDelivered)
        assertEquals(8L, ext.pexVerified)
        assertEquals(9L, ext.pexFailed)
        assertEquals(10L, ext.pexRecords)
        assertEquals(11L, ext.pexIdentities)
        assertEquals(12L, ext.pexPending)
        assertEquals(13L, ext.transitAccepted)
        assertEquals(14L, ext.transitDeclined)
        assertEquals(15L, ext.transitLiveRoutes)
        assertEquals(16L, ext.mqttRestartStalled)
        assertEquals(17L, ext.mqttRestartChannelClosed)
        assertEquals(18L, ext.mqttRestartTaskFinished)
        assertEquals(19L, ext.mqttRestartProbeStopped)
        assertEquals(20L, ext.mqttRestartPlanned)
        assertEquals(21L, ext.presenceCurrentVersion)
        assertEquals(22L, ext.presenceOldVersion)
        assertEquals(23L, ext.presenceRejectedVersion)
        assertEquals(24L, ext.publicAddrChanges)
        assertEquals(25L, ext.stunAgeSecs)
        assertEquals(26L, ext.stunDueSecs)
        assertEquals(-1L, ext.mqttFirstReadyMs)
        assertEquals(27L, ext.mqttConnacks)
        assertEquals(28L, ext.swarmWindowRemainingSecs)
        assertEquals(29L, ext.pexSuppressedRounds)
        assertEquals(30L, ext.queueRestoreCount)
        assertEquals(31L, ext.queueRestoreMs)
        assertEquals(32L, ext.queueRestorePurgeMs)
        assertEquals(33L, ext.mqttFlapDamps)
    }

    @Test fun extendedFactsAbsentOrMalformedOnOldCore() {
        // Ядро до п. F токенов не печатает: null целиком, без нулей.
        assertNull(CoreExtendedFacts.parse(full))
        assertNull(CoreExtendedFacts.parse("DIRECT: qfail=1,2,3,4 pexd=1,2,3"))
        assertNull(CoreExtendedFacts.parse(null))
    }

    @Test fun queueClassDropsAndAtLimitOverlay() {
        val line = "DIRECT: relayq=1,0,2,3,1,0,1000,60 dropf=0 dropo=2 dropp=1 dropw=1 rlim=2,3"
        val parsed = RelayQueueCoreFacts.parse(line)!!
        assertEquals(1L, parsed.droppedPersonal)
        assertEquals(1L, parsed.droppedWake)
        assertEquals(2L, parsed.ownAtLimit)
        assertEquals(3L, parsed.foreignAtLimit)
        val overlaid = facts().withRelayQueueCoreFacts(parsed)
        assertEquals(1L, overlaid.relayQueueDroppedPersonal)
        assertEquals(1L, overlaid.relayQueueDroppedWake)
        assertEquals(2L, overlaid.relayQueueOwnAtLimit)
        assertEquals(3L, overlaid.relayQueueForeignAtLimit)
        // Строка ядра до п. F (без dropp/rlim): поля честно null, не нули.
        val legacy = facts().withRelayQueueCoreFacts(RelayQueueCoreFacts.parse(full))
        assertNull(legacy.relayQueueDroppedPersonal)
        assertNull(legacy.relayQueueOwnAtLimit)
    }

    @Test fun extendedRenderShowsReasonsAndStunAge() {
        val withExt = facts()
            .withRelayQueueCoreFacts(RelayQueueCoreFacts.parse(full))
            .withCoreExtendedFacts(CoreExtendedFacts.parse(full + extended))
        val text = StringBuilder().apply { appendExtendedCoreFacts(withExt) }.toString()
        assertTrue(text.contains("прямой путь: отказы с запуска движка — очередь=2 подключение=3"))
        assertTrue(text.contains("обнаружение соседей (PEX, с запуска): доставлено=7"))
        assertTrue(text.contains("MQTT перезапуски сессии по причинам (с запуска): завис=16"))
        assertTrue(text.contains("последний успех 25 с назад, плановое обновление через 26 с"))
        assertTrue(text.contains("первой готовности в этом запуске ещё не было"))
        assertTrue(text.contains("ConnAck всего=27; окно прямого поиска: осталось 28 с; флап-демпфирование=33 раз"))
        assertTrue(text.contains("очередь восстановлена при старте: записей=30 за 31 мс (purge 32 мс)"))
        // Без расширенных фактов рендер молчит, а не печатает нули.
        val silent = StringBuilder().apply { appendExtendedCoreFacts(facts()) }.toString()
        assertEquals("", silent)
    }

    @Test fun firstReadyUnderOneSecondRendersMillis() {
        // Отчёт server7 на v11.74.632: «через 0 с» — владелец не мог отличить
        // 50 мс от 950 мс готовности быстрой сессии.
        val line = full + extended.replace("sess=-1,", "sess=450,")
        val ext = CoreExtendedFacts.parse(line)!!
        assertEquals(450L, ext.mqttFirstReadyMs)
        val text = StringBuilder().apply {
            appendExtendedCoreFacts(facts().withCoreExtendedFacts(ext))
        }.toString()
        assertTrue(text.contains("первая готовность сессии через 450 мс после запуска движка"))
    }

    @Test fun stunNeverOkRendersHonestly() {
        val line = full + extended.replace("stunage=25", "stunage=-1")
        val ext = CoreExtendedFacts.parse(line)!!
        assertEquals(-1L, ext.stunAgeSecs)
        val text = StringBuilder().apply {
            appendExtendedCoreFacts(facts().withCoreExtendedFacts(ext))
        }.toString()
        assertTrue(text.contains("публичный адрес менялся с запуска (раз)=24; STUN: успешного STUN ещё не было"))
    }
}
