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
}
