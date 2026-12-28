package com.vladimir.messenger.data.diagnostics

import com.vladimir.messenger.service.resolveUpdateCheckOutcome
import com.vladimir.messenger.service.shouldTryRelayFallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Формат отчёта «Логи»: разделы, сводка и перевод состояний передач.
 * Тест чистый (без Android), поэтому его гоняет scripts/ci/check-chat-history.sh
 * на runner — то есть формат проверяется до выпуска, а не на телефоне.
 */
class DiagnosticsReportTest {

    private fun facts(
        networkAvailable: Boolean = true,
        networkInternet: Boolean = true,
        networkVpn: Boolean = false,
        coreRunning: Boolean = true,
        coreRunningKnown: Boolean = true,
        coreReady: Boolean = true,
        coreStage: String = "Ядро поднято",
        networkStatus: String = "connected",
        batteryExempt: Boolean = true,
        transferStates: Map<String, Long> = emptyMap(),
        counters: Map<String, Long> = emptyMap(),
        mqttLine: String = "MQTT: tcp broker.example:1883, ConnAck 5 с назад",
        failureCodes: List<TransferErrorLine> = emptyList(),
        lastFailureAtMs: Long? = null,
        lastIncomingAtMs: Long = 0L,
        peerKeyChangedAtMs: Long = 0L,
        coreMessageSignals: Long = 0L,
        relayQueueFull: Long = 0L,
        relayQueueOwn: Long? = null,
        relayQueueForeign: Long? = null,
        relayQueueOwnSignals: Long? = null,
        relayQueueRecipients: Long? = null,
        relayQueueOwnLimit: Long? = null,
        relayQueueOwnDrained: Long? = null,
        relayQueueOwnOldestSecs: Long? = null,
        relayQueueByClass: String? = null,
        relayQueueOwnEvictions: Long = 0L,
        relayQueueOwnEvictionsAreCumulative: Boolean = false,
        stunFailedCycles: Long = 0L,
        stunSuccessfulBindings: Long = 0L,
        stunLastAttemptFailed: Boolean? = null,
        logcatWarnings: Long = 0L,
        logcatErrors: Long = 0L,
        onlineHelperParticipationEnabled: Boolean? = null,
        helperRoutes: HelperRouteDiagnostics = HelperRouteDiagnostics.EMPTY,
        updateDiagnostics: UpdateDiagnosticFacts = UpdateDiagnosticFacts.EMPTY,
        signingSeedMode: String = "unknown",
        installedSigningMode: String = "unknown",
        fileExchangeMode: String = "unknown",
        signingInstallBeforeCore: String = "unknown",
        fileExchangeInstallBeforeCore: String = "unknown",
        signingMatchesCoreRouting: Boolean? = null,
        liveDirectSwarmPeers: Int? = null,
        externalTransportAllowed: Boolean? = null,
    ) = DiagnosticsFacts(
        createdAtMs = 1_700_000_000_000L,
        sessionStartedAtMs = 1_700_000_000_000L - 168_000L,
        appVersion = "v11.74.182 (11074182)",
        androidRelease = "14",
        androidSdk = 34,
        device = "CUBOT KINGKONG X",
        abis = "arm64-v8a",
        locale = "ru_RU",
        memoryUsedMb = 24,
        memoryLimitMb = 128,
        storageFreeMb = 12_000,
        networkAvailable = networkAvailable,
        networkTransport = "мобильная сеть",
        networkInternet = networkInternet,
        networkMetered = true,
        networkVpn = networkVpn,
        notificationsAllowed = true,
        proxyTunnel = true,
        swarmMode = "Обычный",
        serverMode = true,
        batteryPercent = 85,
        batteryCharging = false,
        powerSave = false,
        batteryExempt = batteryExempt,
        deviceIdle = false,
        coreRunning = coreRunning,
        coreRunningKnown = coreRunningKnown,
        coreBuild = "p2p_core 0.1.0 · сборка v11.74.182 · 2 брокера",
        coreStage = coreStage,
        coreReady = coreReady,
        coreRestarts = 1,
        networkStatus = networkStatus,
        connectedPeers = 1,
        pendingEvents = 0,
        relayCustody = "durable-encrypted",
        relayQuarantine = 0,
        mqttLine = mqttLine,
        transferStates = transferStates,
        failureCodes = failureCodes,
        lastFailureAtMs = lastFailureAtMs,
        custodyBytes = 0,
        counters = counters,
        lastIncomingAtMs = lastIncomingAtMs,
        peerKeyChangedAtMs = peerKeyChangedAtMs,
        coreMessageSignals = coreMessageSignals,
        relayQueueFull = relayQueueFull,
        relayQueueOwn = relayQueueOwn,
        relayQueueForeign = relayQueueForeign,
        relayQueueOwnSignals = relayQueueOwnSignals,
        relayQueueRecipients = relayQueueRecipients,
        relayQueueOwnLimit = relayQueueOwnLimit,
        relayQueueOwnDrained = relayQueueOwnDrained,
        relayQueueOwnOldestSecs = relayQueueOwnOldestSecs,
        relayQueueByClass = relayQueueByClass,
        relayQueueOwnEvictions = relayQueueOwnEvictions,
        relayQueueOwnEvictionsAreCumulative = relayQueueOwnEvictionsAreCumulative,
        stunFailedCycles = stunFailedCycles,
        stunSuccessfulBindings = stunSuccessfulBindings,
        stunLastAttemptFailed = stunLastAttemptFailed,
        logcatWarnings = logcatWarnings,
        logcatErrors = logcatErrors,
        onlineHelperParticipationEnabled = onlineHelperParticipationEnabled,
        helperRoutes = helperRoutes,
        updateDiagnostics = updateDiagnostics,
        signingSeedMode = signingSeedMode,
        installedSigningMode = installedSigningMode,
        fileExchangeMode = fileExchangeMode,
        signingInstallBeforeCore = signingInstallBeforeCore,
        fileExchangeInstallBeforeCore = fileExchangeInstallBeforeCore,
        signingMatchesCoreRouting = signingMatchesCoreRouting,
        liveDirectSwarmPeers = liveDirectSwarmPeers,
        externalTransportAllowed = externalTransportAllowed,
    )

    private fun titles(lines: List<DiagnosticsLine>): List<String> = lines.map { it.title }

    @Test
    fun summaryCoversEveryPartTheOwnerAsksAbout() {
        val lines = DiagnosticsReport.summaryLines(facts())
        assertEquals(
            listOf("Сеть", "Брокер", "Ядро", "Сообщения", "Передачи", "Прямой канал", "Батарея"),
            titles(lines),
        )
        assertTrue(lines.all { it.value.isNotBlank() })
    }

    @Test
    fun helperRouteParserTracksSelectionFallbackDeclinesAndSignedReceiptWithoutIds() {
        val events = listOf(
            "10-12 10:00:00.001 1000 1000 I p2p_core: ONLINE_HELPER event=attempt_started cause=direct_send_failed",
            "10-12 10:00:00.010 1000 1000 I p2p_core: ONLINE_HELPER event=candidates selected=2",
            "10-12 10:00:00.020 1000 1000 I p2p_core: ONLINE_HELPER event=leg_started slot=1",
            "10-12 10:00:00.030 1000 1000 I p2p_core: ONLINE_HELPER event=leg_write slot=1 result=success",
            "10-12 10:00:00.040 1000 1000 I p2p_core: ONLINE_HELPER event=signed_decline_received slot=1",
            "10-12 10:00:00.050 1000 1000 I p2p_core: ONLINE_HELPER event=reserve_started trigger=primary_failed",
            "10-12 10:00:00.060 1000 1000 I p2p_core: ONLINE_HELPER event=leg_started slot=2",
            "10-12 10:00:00.070 1000 1000 I p2p_core: ONLINE_HELPER event=leg_write slot=2 result=success",
            "10-12 10:00:00.230 1000 1000 I p2p_core: ONLINE_HELPER event=recipient_receipt_issued",
            "10-12 10:00:00.240 1000 1000 I p2p_core: ONLINE_HELPER event=receipt_verified return_leg=2",
            "10-12 10:00:00.241 1000 1000 I p2p_core: ONLINE_HELPER event=attempt_result outcome=receipt_verified elapsed_ms=240",
            "10-12 10:00:01.001 1000 1000 I p2p_core: ONLINE_HELPER event=route_unavailable reason=runtime",
            "10-12 10:00:01.002 1000 1000 I p2p_core: ONLINE_HELPER event=route_unavailable reason=identity",
            "10-12 10:00:01.003 1000 1000 I p2p_core: ONLINE_HELPER event=route_unavailable reason=recipient_identity recipient_id=private-value",
            "10-12 10:00:01.004 1000 1000 I p2p_core: ONLINE_HELPER event=attempt_result outcome=not_prepared elapsed_ms=1",
            // Отчёт CUBOT KINGKONG 9 2026-12-05: попытка отложена до ответа
            // собеседника на просьбу о его ключе — помощники не искались.
            "10-12 10:00:01.005 1000 1000 I p2p_core: ONLINE_HELPER event=attempt_skipped reason=identity_pending",
            "10-12 10:00:01.006 1000 1000 I p2p_core: ONLINE_HELPER event=attempt_skipped reason=identity_pending",
            "unrelated log line must not affect helper counters",
        )

        val parsed = HelperRouteDiagnosticsParser.parse(events)
        assertEquals(1L, parsed.attempts)
        assertEquals(3L, parsed.routeUnavailable)
        assertEquals(1L, parsed.routeUnavailableRuntime)
        assertEquals(1L, parsed.routeUnavailableLocalIdentity)
        assertEquals(1L, parsed.routeUnavailableRecipientIdentity)
        assertEquals(1L, parsed.attemptsNotPrepared)
        assertEquals(2L, parsed.attemptsSkippedIdentityPending)
        assertEquals(2L, parsed.selectedCandidates)
        assertEquals(1L, parsed.primaryLegsStarted)
        assertEquals(1L, parsed.reserveLegsStarted)
        assertEquals(2L, parsed.legWritesSucceeded)
        assertEquals(1L, parsed.signedDeclinesReceived)
        assertEquals(1L, parsed.reserveAfterPrimaryFailure)
        assertEquals(1L, parsed.recipientReceiptsIssued)
        assertEquals(1L, parsed.senderReceiptsVerified)
        assertEquals(1L, parsed.receiptReturnedByReserve)
        assertEquals(0L, parsed.receiptReturnedByPrimary)
        assertEquals(240L, parsed.averageVerifiedReceiptMs ?: -1L)
    }

    @Test
    fun helperReportLabelsStreamWritesAndSignedReceiptsSeparately() {
        val report = DiagnosticsReport.render(
            facts = facts(
                onlineHelperParticipationEnabled = false,
                helperRoutes = HelperRouteDiagnostics(
                    attempts = 2L,
                    selectedCandidates = 3L,
                    attemptsWithoutCandidates = 1L,
                    routeUnavailable = 3L,
                    routeUnavailableRuntime = 1L,
                    routeUnavailableLocalIdentity = 1L,
                    routeUnavailableRecipientIdentity = 1L,
                    primaryLegsStarted = 2L,
                    reserveLegsStarted = 1L,
                    legWritesSucceeded = 2L,
                    legWritesFailed = 1L,
                    reserveAfterPrimaryFailure = 1L,
                    signedDeclinesReceived = 1L,
                    recipientReceiptsIssued = 1L,
                    senderReceiptsVerified = 1L,
                    receiptReturnedByReserve = 1L,
                    attemptsWithoutReceipt = 1L,
                    averageVerifiedReceiptMs = 240L,
                ),
            ),
            journal = emptyList(),
            logcat = emptyList(),
        )
        assertTrue(report.contains("local_participation_enabled=false"))
        assertTrue(report.contains("attempts_after_direct_failure=2"))
        assertTrue(report.contains("route_unavailable=3"))
        assertTrue(report.contains("route_unavailable_runtime=1"))
        assertTrue(report.contains("route_unavailable_local_identity=1"))
        assertTrue(report.contains("route_unavailable_recipient_identity=1"))
        assertTrue(report.contains("selected_helper_slots_total=3"))
        assertFalse(report.contains("private-value"))
        assertTrue(report.contains("reserve_after_primary_failure=1"))
        assertTrue(report.contains("helper_stream_writes_succeeded=2 (не подтверждение доставки)"))
        assertTrue(report.contains("recipient_signed_receipts_verified=1"))
        assertTrue(report.contains("verified_receipt_return_leg_2=1"))
        assertTrue(report.contains("verified_receipt_average_elapsed_ms=240"))
        assertTrue(report.contains("не личность/уникальность помощника"))
    }

    @Test
    fun cubotReportShowsLocalCryptoAndRealSwarmWithoutDiagnosingPeerFromFailedOpens() {
        val facts = facts(
            counters = mapOf(
                Counters.MSG_OUT to 2L,
                Counters.MSG_IN_NOT_OPENED to 1271L,
                Counters.MSG_IN_LOCAL_CRYPTO_UNAVAILABLE to 1271L,
                Counters.FILE_STARTED_OUT to 16L,
            ),
            relayQueueOwn = 94L,
            signingSeedMode = "unavailable",
            installedSigningMode = "legacy-only",
            fileExchangeMode = "unavailable",
            signingInstallBeforeCore = "timeout",
            fileExchangeInstallBeforeCore = "skipped_no_signing",
            liveDirectSwarmPeers = 0,
            externalTransportAllowed = true,
        )
        val summary = DiagnosticsReport.summaryLines(facts)
        assertEquals(DiagnosticsLevel.WARN, summary.first { it.title == "Локальные ключи" }.level)
        assertTrue(summary.first { it.title == "Прямой рой" }.value.contains("подтверждённых соседей 0"))
        val message = summary.first { it.title == "Сообщения" }
        assertTrue(message.value.contains("1271 попыток"))
        assertFalse(message.value.contains("устаревший ключ"))
        val report = DiagnosticsReport.render(facts, emptyList(), emptyList())
        assertTrue(report.contains("signing_seed_keystore=unavailable"))
        assertTrue(report.contains("installed_signing_identity=legacy-only"))
        assertTrue(report.contains("signing_install_before_core=timeout"))
        assertTrue(report.contains("file_exchange_keystore=unavailable"))
        assertTrue(report.contains("file_exchange_install_before_core=skipped_no_signing"))
        assertTrue(report.contains("signed_direct_swarm_peers=0"))
        assertTrue(report.contains("external_transport_allowed_now=true (политика на момент снимка, не факт обращения)"))
        assertTrue(report.contains("из них при неготовой локальной identity при старте=1271"))
        assertTrue(report.contains("передач начато (отправка)=16"))
        assertTrue(report.contains("включая самосев APK"))
        assertFalse(report.contains("устаревшая копия ключа"))
    }

    @Test
    fun confirmedDirectNeighborReportsExternalPolicyWithoutClaimingActualRequests() {
        val reportFacts = facts(
            signingSeedMode = "ready",
            installedSigningMode = "legacy+ed25519-sidecar-v1",
            fileExchangeMode = "ready",
            signingInstallBeforeCore = "ready",
            fileExchangeInstallBeforeCore = "ready",
            signingMatchesCoreRouting = true,
            liveDirectSwarmPeers = 1,
            externalTransportAllowed = false,
        )
        val lines = DiagnosticsReport.summaryLines(reportFacts)
        assertEquals(DiagnosticsLevel.OK, lines.first { it.title == "Локальные ключи" }.level)
        val direct = lines.first { it.title == "Прямой рой" }
        assertEquals(DiagnosticsLevel.OK, direct.level)
        assertTrue(direct.value.contains("подтверждённых соседей 1"))
        assertTrue(direct.value.contains("внешний транспорт сейчас не разрешён"))
        val report = DiagnosticsReport.render(reportFacts, emptyList(), emptyList())
        assertTrue(report.contains("external_transport_allowed_now=false (политика на момент снимка, не факт обращения)"))
        assertTrue(report.contains("signing_routing_matches_core=true (без идентификаторов)"))
    }

    @Test
    fun lateReadyKeyModesWithoutVerifiedPreEngineInstallAreNotGreen() {
        val line = DiagnosticsReport.summaryLines(facts(
            signingSeedMode = "ready",
            installedSigningMode = "legacy+ed25519-sidecar-v1",
            fileExchangeMode = "ready",
            signingInstallBeforeCore = "timeout",
            fileExchangeInstallBeforeCore = "skipped_no_signing",
        )).first { it.title == "Локальные ключи" }
        assertEquals(DiagnosticsLevel.WARN, line.level)
        assertTrue(line.value.contains("до ядра подпись/обмен timeout/skipped_no_signing"))
    }

    @Test
    fun readySeedWithDifferentCoreRoutingIsNotReportedAsWorkingSigningIdentity() {
        val facts = facts(
            signingSeedMode = "ready",
            installedSigningMode = "legacy+ed25519-sidecar-v1",
            fileExchangeMode = "ready",
            signingInstallBeforeCore = "ready",
            fileExchangeInstallBeforeCore = "ready",
            signingMatchesCoreRouting = false,
        )
        val line = DiagnosticsReport.summaryLines(facts).first { it.title == "Локальные ключи" }
        assertEquals(DiagnosticsLevel.WARN, line.level)
        assertTrue(line.value.contains("совпадение с routing ID false"))
        assertTrue(DiagnosticsReport.render(facts, emptyList(), emptyList())
            .contains("signing_routing_matches_core=false (без идентификаторов)"))
    }

    /**
     * Главная жалоба владельца 2026-10-07: «мои сообщения до него доходят, а от
     * него ко мне не приходят». В сводке это должно быть предупреждением, а не
     * строкой «всё хорошо»: свои уходят и подтверждаются, входящих нет.
     */
    @Test
    fun summarySpotsOutgoingWithoutIncoming() {
        val lines = DiagnosticsReport.summaryLines(
            facts(
                counters = mapOf(
                    Counters.MSG_OUT to 5L,
                    Counters.MSG_ACK to 5L,
                    Counters.MSG_IN_NOT_OPENED to 3L,
                ),
            ),
        )
        val message = lines.first { it.title == "Сообщения" }
        assertEquals(DiagnosticsLevel.WARN, message.level)
        assertTrue(message.value.contains("входящих нет"))
        assertTrue(message.value.contains("не вскрылось 3"))
    }

    /** Не вскрывшийся конверт — потеря настоящего сообщения, и её видно. */
    @Test
    fun messageSectionShowsDirectionsAndReasons() {
        val report = DiagnosticsReport.render(
            facts = facts(
                counters = mapOf(
                    Counters.MSG_IN to 4L,
                    Counters.MSG_OUT to 7L,
                    Counters.MSG_ACK to 6L,
                    Counters.MSG_IN_NOT_OPENED to 2L,
                ),
                lastIncomingAtMs = 1_700_000_000_000L - 120_000L,
                coreMessageSignals = 42L,
                relayQueueFull = 9L,
            ),
            journal = emptyList(),
            logcat = emptyList(),
        )
        for (marker in listOf(
            "[сообщения]",
            "входящих показано=4",
            "исходящих отправлено=7",
            "подтверждений доставки=6",
            "отложено (ожидает связь/ключи; сколько раз отправка осталась в очереди)=0",
            "не ушло (узел отказал или нет сети)=0",
            "последнее входящее=",
            "не вскрылось (попытки; адресат/причина не подтверждены)=2",
            "ядро передало сигналов=42",
            "пересылка: отброшено из-за полной очереди=9",
            "очередь ядра: своё ждёт получателя=нет данных",
            "очередь ядра: чужая пересылка=нет данных",
        )) {
            assertTrue("в отчёте нет строки: $marker", report.contains(marker))
        }
        // Журнал процесса показывал «EMITTED to EventBus», а показано было 4:
        // разница между этими числами и есть предмет разбора.
        assertTrue(report.contains("по журналу процесса"))
        assertTrue(report.contains("не сбрасывайте ключи по этому счётчику"))
        assertFalse(report.contains("устаревшая копия ключа"))
    }

    /** Тихий вечер без переписки не должен выглядеть поломкой. */
    @Test
    fun quietSessionIsNotAWarning() {
        val message = DiagnosticsReport.summaryLines(facts())
            .first { it.title == "Сообщения" }
        assertEquals(DiagnosticsLevel.INFO, message.level)
        assertTrue(message.value.contains("ещё не было"))
    }

    /** Обычный живой обмен: принято, отправлено, подтверждено. */
    @Test
    fun healthyExchangeReadsAsOk() {
        val message = DiagnosticsReport.summaryLines(
            facts(
                counters = mapOf(
                    Counters.MSG_IN to 9L,
                    Counters.MSG_OUT to 9L,
                    Counters.MSG_ACK to 8L,
                ),
                lastIncomingAtMs = 1_700_000_000_000L - 60_000L,
            ),
        ).first { it.title == "Сообщения" }
        assertEquals(DiagnosticsLevel.OK, message.level)
        assertTrue(message.value.contains("принято 9"))
        assertTrue(message.value.contains("отправлено 9"))
        assertTrue(message.value.contains("последнее входящее"))
    }

    /** Only a verified signed HELLO pin mismatch is evidence of a changed peer binding. */
    @Test
    fun peerKeyChangeExplainsSilentChat() {
        val lines = DiagnosticsReport.summaryLines(
            facts(
                counters = mapOf(Counters.MSG_OUT to 3L, Counters.MSG_ACK to 3L),
                peerKeyChangedAtMs = 1_700_000_000_000L - 300_000L,
            ),
        )
        val message = lines.first { it.title == "Сообщения" }
        assertEquals(DiagnosticsLevel.WARN, message.level)
        assertTrue(message.value.contains("подписанный ключ"))
        assertTrue(message.value.contains("проверьте его личность"))
        val report = DiagnosticsReport.render(
            facts = facts(
                counters = mapOf(Counters.MSG_PEER_KEY_CHANGED to 1L),
                peerKeyChangedAtMs = 1_700_000_000_000L - 300_000L,
            ),
            journal = emptyList(),
            logcat = emptyList(),
        )
        assertTrue(report.contains("смена ключа у собеседника (раз)=1"))
        assertTrue(report.contains("проверьте личность собеседника"))
        assertFalse(report.contains("отсканируйте его QR-код заново"))
    }

    /**
     * Владелец 2026-10-07: «нужно разделить свои и чужие, свои всегда
     * первостепенны». В отчёте своя переписка и чужая пересылка — разные
     * строки, и «своё ждёт получателя» не прячется за общим числом.
     */
    @Test
    fun queueIsSplitBetweenOwnAndForeign() {
        val report = DiagnosticsReport.render(
            facts = facts(relayQueueOwn = 2L, relayQueueForeign = 340L),
            journal = emptyList(),
            logcat = emptyList(),
        )
        assertTrue(report.contains("очередь ядра: своё ждёт получателя=2"))
        assertTrue(report.contains("очередь ядра: чужая пересылка=340"))
        assertTrue(report.contains("не делит лимит с чужой пересылкой"))

        // И в сводке: своё ждёт получателя — это оговорка, а не «всё хорошо».
        val message = DiagnosticsReport.summaryLines(
            facts(
                counters = mapOf(Counters.MSG_IN to 3L, Counters.MSG_OUT to 4L),
                lastIncomingAtMs = 1_700_000_000_000L - 60_000L,
                relayQueueOwn = 2L,
            ),
        ).first { it.title == "Сообщения" }
        assertTrue(message.value.contains("своё ждёт получателя 2"))
    }

    /**
     * Владелец 2026-10-15: «своё ждёт получателя=1000» само по себе не отвечает,
     * стоит очередь или течёт: то же число даёт и вставшая на сутки переписка, и
     * свежий поток. Рядом с числом — предел своего резерва и возраст старейшей
     * своей записи; если ядро этих полей ещё не печатает, отчёт их не выдумывает.
     */
    @Test
    fun ownQueueNumberIsExplainedByLimitAndOldestAge() {
        val report = DiagnosticsReport.render(
            facts = facts(
                relayQueueOwn = 1000L,
                relayQueueOwnSignals = 19L,
                relayQueueOwnLimit = 1000L,
                relayQueueOwnOldestSecs = 86_400L,
            ),
            journal = emptyList(),
            logcat = emptyList(),
        )
        assertTrue(report.contains("очередь ядра: своё ждёт получателя=1000"))
        assertTrue(report.contains("отдельно сигналов и пакетов=19"))
        assertFalse(report.contains("из них сигналов и пакетов"))
        assertTrue(report.contains("предел-своих=1000"))
        assertTrue(report.contains("старейшее-своё=1 дн 0 ч"))

        // И в сводке рядом с числом: «стоит или течёт» решается пределом и возрастом.
        val summary = DiagnosticsReport.summaryLines(
            facts(
                counters = mapOf(Counters.MSG_IN to 3L, Counters.MSG_OUT to 4L),
                lastIncomingAtMs = 1_700_000_000_000L - 60_000L,
                relayQueueOwn = 1000L,
                relayQueueOwnSignals = 19L,
                relayQueueOwnLimit = 1000L,
                relayQueueOwnOldestSecs = 86_400L,
            ),
        ).first { it.title == "Сообщения" }
        assertTrue(summary.value.contains("своё ждёт получателя 1000"))
        assertTrue(summary.value.contains("отдельно сигналов и пакетов 19"))
        assertFalse(summary.value.contains("из них сигналов и пакетов"))
        assertTrue(summary.value.contains("предел-своих 1000"))
        assertTrue(summary.value.contains("старейшее-своё 1 дн 0 ч"))

        val legacy = DiagnosticsReport.render(
            facts = facts(relayQueueOwn = 1000L),
            journal = emptyList(),
            logcat = emptyList(),
        )
        assertFalse(legacy.contains("предел-своих="))
        assertFalse(legacy.contains("старейшее-своё="))
    }

    /**
     * Отчёт `сервер7` (2026-11-22): `своё ждёт получателя=500` при
     * `предел-своих=1000` и 12 получателях. 500 — это сумма по всем, а не
     * предел одного; ядро печатало разбивку `по-важности=[...]` с 2026-11-17,
     * но отчёт её не показывал, поэтому по отчёту нельзя было понять, чем
     * занят резерв. Теперь разбивка рядом с числом, а её отсутствие честно
     * названо отсутствием, а не нулём.
     */
    @Test
    fun ownQueueShowsWhatTheReserveIsActuallyFilledWith() {
        val withBreakdown = DiagnosticsReport.render(
            facts = facts(
                relayQueueOwn = 500L,
                relayQueueOwnLimit = 1000L,
                relayQueueByClass = "пробуждение 12, личное 470, прочее 18",
            ),
            journal = emptyList(),
            logcat = emptyList(),
        )
        assertTrue(withBreakdown.contains("по-важности=[пробуждение 12, личное 470, прочее 18]"))
        assertFalse(withBreakdown.contains("ядро этой сборки не сообщило"))

        // Число без разбивки не объясняет причину — так и написано.
        val withoutBreakdown = DiagnosticsReport.render(
            facts = facts(relayQueueOwn = 500L, relayQueueOwnLimit = 1000L),
            journal = emptyList(),
            logcat = emptyList(),
        )
        assertTrue(withoutBreakdown.contains("сумма своих записей по всем получателям"))
        assertFalse(withoutBreakdown.contains("по-важности=["))
    }

    /**
     * Отчёт 2026-12-03 (CUBOT KINGKONG X): `своё ждёт получателя=52`, 10
     * получателей, регистрация свежая, прямых соседей 0. По одному числу это
     * читалось как «52 недоставленных сообщения», хотя часть очереди — адреса
     * ящика (`пробуждение`), и лечатся они анонсом эпохи, а не повторной
     * отправкой. Теперь такой случай назван словами.
     */
    @Test
    fun anAddressOnlyReserveIsExplainedAsAMissingAnnouncement() {
        val addressOnly = DiagnosticsReport.render(
            facts = facts(
                relayQueueOwn = 12L,
                relayQueueByClass = "пробуждение 12",
            ),
            journal = emptyList(),
            logcat = emptyList(),
        )
        assertTrue(addressOnly.contains("в резерве только адреса (пробуждение 12)"))

        // Есть переписка — это уже недоставленные сообщения, и подсказка про
        // анонс была бы вводящей в заблуждение.
        val mixed = DiagnosticsReport.render(
            facts = facts(
                relayQueueOwn = 52L,
                relayQueueByClass = "пробуждение 12, личное 40",
            ),
            journal = emptyList(),
            logcat = emptyList(),
        )
        assertFalse(mixed.contains("в резерве только адреса"))

        // Разбивки нет — выдумывать причину нельзя.
        val unknown = DiagnosticsReport.render(
            facts = facts(relayQueueOwn = 52L),
            journal = emptyList(),
            logcat = emptyList(),
        )
        assertFalse(unknown.contains("в резерве только адреса"))
    }

    /** Разбор строки ядра: разбивка читается, мусор и старые строки — нет. */
    @Test
    fun classBreakdownIsParsedOnlyWhenItIsReallyAClassList() {
        val coreLine =
            "Relay-очередь: своих=500 сигналов=126 чужих=4191 всего=4817 получателей=12 " +
                "снято-по-ACK=551 склеено=0 вытеснено-своих=7 предел-своих=1000 " +
                "старейшее-своё=72120 по-важности=[пробуждение 12, личное 470, прочее 18]"
        assertEquals(
            "пробуждение 12, личное 470, прочее 18",
            parseRelayQueueByClass(listOf(coreLine)),
        )
        // Свежая строка (последняя в журнале) заменяет старую — как и все
        // остальные поля сводки.
        val older =
            "Relay-очередь: своих=9 сигналов=0 чужих=0 всего=9 получателей=1 " +
                "по-важности=[пробуждение 9]"
        assertEquals(
            "пробуждение 12, личное 470, прочее 18",
            parseRelayQueueByClass(listOf(older, coreLine)),
        )
        assertEquals("пробуждение 9", parseRelayQueueByClass(listOf(coreLine, older)))
        // Старая сборка ядра разбивку не печатает — отчёт не выдумывает её.
        assertNull(parseRelayQueueByClass(listOf(coreLine.substringBefore(" по-важности"))))
        // Не «слово число» — не разбивка.
        assertNull(
            parseRelayQueueByClass(
                listOf("Relay-очередь: своих=1 по-важности=[что-то пошло не так]"),
            ),
        )
    }

    @Test
    fun ownQueueEvictionCounterResetsAtTheNewestCoreStartAndUsesLegacySamples() {
        val previousCoreSummary =
            "Relay-очередь: своих=3 сигналов=0 чужих=0 всего=3 получателей=1 снято-по-ACK=0 вытеснено-своих=9"
        val restartedCore =
            "MESH durable: restored 0/0 relay record(s) after startup (своих 0, чужих 0, own_capacity_evictions=0)"
        val reset = DiagnosticsPrivacy.parseRelayQueueOwnEvictions(
            listOf(previousCoreSummary, restartedCore),
        )
        assertEquals(0L, reset.count)
        assertTrue(reset.cumulative)

        val afterNewEviction = DiagnosticsPrivacy.parseRelayQueueOwnEvictions(
            listOf(previousCoreSummary, restartedCore, previousCoreSummary.replace("=9", "=2")),
        )
        assertEquals(2L, afterNewEviction.count)
        assertTrue(afterNewEviction.cumulative)

        val legacy = DiagnosticsPrivacy.parseRelayQueueOwnEvictions(
            listOf("Relay-очередь: запас своих для получателя исчерпан, вытеснено самое старое своё pk_0123456789abcdef"),
        )
        assertEquals(1L, legacy.count)
        assertFalse(legacy.cumulative)
    }

    @Test
    fun ownQueueEvictionsAreReportedAsCumulativeRamCachePressure() {
        val facts = facts(
            relayQueueOwn = 1_000L,
            relayQueueForeign = 3_292L,
            relayQueueRecipients = 18L,
            relayQueueOwnEvictions = 3L,
            relayQueueOwnEvictionsAreCumulative = true,
        )
        val message = DiagnosticsReport.summaryLines(facts).first { it.title == "Сообщения" }
        assertEquals(DiagnosticsLevel.INFO, message.level)
        assertTrue(message.value.contains("своё ждёт получателя 1000"))
        assertTrue(message.value.contains("вытеснений своего из ограниченного RAM-кэша: 3 (с запуска ядра)"))
        assertTrue(message.value.contains("само по себе не доказывает потерю"))

        val report = DiagnosticsReport.render(facts, emptyList(), emptyList())
        assertTrue(report.contains("очередь ядра: получателей=18"))
        assertTrue(report.contains("вытеснений своих из RAM-кэша=3 (с запуска ядра"))
        assertTrue(report.contains("при успешной durable/outbox-записи копия остаётся для досылки"))
    }

    /** Чужая очередь сама по себе — не повод пугать: она для других узлов. */
    @Test
    fun foreignQueueAloneIsNotAWarning() {
        val message = DiagnosticsReport.summaryLines(
            facts(
                counters = mapOf(Counters.MSG_IN to 1L),
                relayQueueForeign = 480L,
            ),
        ).first { it.title == "Сообщения" }
        assertEquals(DiagnosticsLevel.OK, message.level)
        assertFalse(message.value.contains("ждёт получателя"))
    }

    /** «Отложено до сети» — это не молчание и не поломка, так и должно звучать. */
    @Test
    fun offlineQueueIsNotMistakenForSilence() {
        val message = DiagnosticsReport.summaryLines(
            facts(counters = mapOf(Counters.MSG_QUEUED_OFFLINE to 4L)),
        ).first { it.title == "Сообщения" }
        assertEquals(DiagnosticsLevel.INFO, message.level)
        assertTrue(message.value.contains("отложено до сети/ключей 4"))
    }

    @Test
    fun nothingSentWithANonEmptyQueueIsNotAGreenTick() {
        // Отчёт HONOR ALI-NX1 (2026-12-18): сводка показывала «✔ Сообщения:
        // принято 9, отправлено 0» рядом с 16 отложенными — читалось как «всё
        // в порядке», хотя с телефона не ушло ничего.
        val message = DiagnosticsReport.summaryLines(
            facts(counters = mapOf(Counters.MSG_IN to 9L, Counters.MSG_QUEUED_OFFLINE to 16L)),
        ).first { it.title == "Сообщения" }
        assertEquals(DiagnosticsLevel.WARN, message.level)
        assertTrue(message.value.contains("принято 9, отправлено 0, подтверждено 0"))
        assertTrue(message.value.contains("отложено до сети 16"))

        // Чтение без ответа (очередь пуста) — по-прежнему зелёное.
        val quiet = DiagnosticsReport.summaryLines(
            facts(counters = mapOf(Counters.MSG_IN to 9L)),
        ).first { it.title == "Сообщения" }
        assertEquals(DiagnosticsLevel.OK, quiet.level)
    }

    /** Сбой отправки обязан быть назван, а не спрятан в «всё хорошо». */
    @Test
    fun refusedSendIsNamedInTheSummary() {
        val message = DiagnosticsReport.summaryLines(
            facts(
                counters = mapOf(
                    Counters.MSG_IN to 2L,
                    Counters.MSG_OUT to 5L,
                    Counters.MSG_ACK to 5L,
                    Counters.MSG_SEND_FAILED to 3L,
                ),
                lastIncomingAtMs = 1_700_000_000_000L - 60_000L,
            ),
        ).first { it.title == "Сообщения" }
        assertTrue(message.value.contains("не ушло 3"))
    }

    /** Ядро отдало приложению сигналы, а показано ноль — это и есть разбор. */
    @Test
    fun relayQueueOverflowIsExplainedNotJustCounted() {
        val report = DiagnosticsReport.render(
            facts = facts(relayQueueFull = 14L, coreMessageSignals = 30L),
            journal = emptyList(),
            logcat = emptyList(),
        )
        assertTrue(report.contains("пересылка: отброшено из-за полной очереди=14"))
        // 2026-10-07: текст уточнён — отказано ЧУЖОМУ, чужая очередь на получателя.
        assertTrue(report.contains("это пакеты для ДРУГИХ узлов"))
        assertTrue(report.contains("чужой лимит на получателя"))
    }

    @Test
    fun summaryMarksProblemsInsteadOfHidingThem() {
        val offline = DiagnosticsReport.summaryLines(facts(networkAvailable = false))
        assertEquals(DiagnosticsLevel.BAD, offline.first().level)
        assertTrue(offline.first().value.contains("нет подключения"))

        val noCore = DiagnosticsReport.summaryLines(facts(coreRunning = false))
        assertEquals(DiagnosticsLevel.BAD, noCore.first { it.title == "Ядро" }.level)

        val batteryRisk = DiagnosticsReport.summaryLines(facts(batteryExempt = false))
        assertEquals(DiagnosticsLevel.WARN, batteryRisk.first { it.title == "Батарея" }.level)
        assertTrue(batteryRisk.first { it.title == "Батарея" }.value.contains("оптимизация батареи не снята"))

        val failing = DiagnosticsReport.summaryLines(
            facts(transferStates = mapOf("COMPLETE" to 4L, "FAILED" to 2L)),
        )
        assertEquals(DiagnosticsLevel.WARN, failing.first { it.title == "Передачи" }.level)
    }

    @Test
    fun f4LineShowsNegotiatedSessionsAndBytes() {
        val lines = DiagnosticsReport.summaryLines(
            facts(
                counters = mapOf(
                    Counters.F4_NEGOTIATED to 2L,
                    Counters.F4_RANGES_SENT to 37L,
                    Counters.F4_BYTES_SENT to 8_808_038L,
                    Counters.F4_RANGES_RECEIVED to 12L,
                    Counters.F4_BYTES_RECEIVED to 2_345_678L,
                ),
            ),
        )
        val direct = lines.first { it.title == "Прямой канал" }
        assertTrue(direct.value.contains("исходящих сессий согласовано 2"))
        assertTrue(direct.value.contains("отдано 37 диапазонов"))
        assertTrue(direct.value.contains("8.4 МиБ"))

        // Inbound ranges do not increment the locally negotiated outbound-session counter.
        val inboundOnly = DiagnosticsReport.summaryLines(
            facts(
                counters = mapOf(
                    Counters.F4_RANGES_RECEIVED to 46L,
                    Counters.F4_BYTES_RECEIVED to 5_866_672L,
                ),
            ),
        ).first { it.title == "Прямой канал" }
        assertTrue(inboundOnly.value.contains("исходящих сессий согласовано 0"))
        assertTrue(inboundOnly.value.contains("принято 46"))
    }

    @Test
    fun seedingWaitsForAReceiverAndHistoricalStunFailureIsExplained() {
        val waiting = DiagnosticsReport.summaryLines(
            facts(transferStates = mapOf("SEEDING" to 1L)),
        ).first { it.title == "Прямой канал" }
        assertEquals(DiagnosticsLevel.INFO, waiting.level)
        assertTrue(waiting.value.contains("файл раздаётся"))
        assertTrue(waiting.value.contains("когда получатель запросит данные"))
        assertFalse(waiting.value.contains("запустите передачу файла"))

        val blockedUdp = DiagnosticsReport.summaryLines(
            facts(
                networkVpn = true,
                transferStates = mapOf("SEEDING" to 1L),
                stunFailedCycles = 2L,
                stunLastAttemptFailed = true,
            ),
        ).first { it.title == "Прямой канал" }
        assertEquals(DiagnosticsLevel.INFO, blockedUdp.level)
        assertTrue(blockedUdp.value.contains("последний STUN в выборке не ответил; безуспешных циклов 2"))
        assertTrue(blockedUdp.value.contains("VPN может блокировать UDP"))
        assertTrue(blockedUdp.value.contains("ждёт запроса получателя"))

        // Исторические W/E в выборке logcat не должны маскироваться под ошибку текущего состояния.
        val historicalOnly = DiagnosticsReport.summaryLines(
            facts(logcatWarnings = 5L, logcatErrors = 1L),
        )
        assertFalse(historicalOnly.any { it.level == DiagnosticsLevel.WARN || it.level == DiagnosticsLevel.BAD })

        val report = DiagnosticsReport.render(
            facts = facts(
                stunFailedCycles = 2L,
                stunLastAttemptFailed = true,
                logcatWarnings = 5L,
                logcatErrors = 1L,
            ),
            journal = emptyList(),
            logcat = emptyList(),
        )
        assertTrue(report.contains("уровни в ограниченной выборке logcat: предупреждений W=5"))
        assertTrue(report.contains("ошибок/фатальных E/F=1"))
        assertTrue(report.contains("STUN в выборке: ответов=0, циклов без ответа=2, последний результат=неудача"))
    }

    @Test
    fun updatePolicyFallsBackOnlyWhenTheDirectCheckDidNotConfirmCurrentVersion() {
        assertTrue(shouldTryRelayFallback("network_error"))
        assertTrue(shouldTryRelayFallback("http_error"))
        assertTrue(shouldTryRelayFallback("invalid_response"))
        assertFalse(shouldTryRelayFallback("up_to_date"))
        assertFalse(shouldTryRelayFallback("update_available"))
        assertEquals(
            "fallback_not_due",
            resolveUpdateCheckOutcome(false, "network_error", "not_due"),
        )
        assertEquals(
            "unavailable",
            resolveUpdateCheckOutcome(false, "http_error", "network_error"),
        )
        assertEquals(
            "up_to_date",
            resolveUpdateCheckOutcome(false, "http_error", "up_to_date"),
        )
        assertEquals(
            "unavailable",
            resolveUpdateCheckOutcome(false, "asset_missing", "up_to_date"),
        )
    }

    @Test
    fun updateSectionExplainsCheckSourceAndNotificationWithoutUrls() {
        val report = DiagnosticsReport.render(
            facts = facts(
                updateDiagnostics = UpdateDiagnosticFacts(
                    currentVersion = "v11.74.340",
                    latestVersion = "v11.74.341",
                    lastCheckAtMs = 1_700_000_000_000L - 60_000L,
                    checkDurationMs = 842L,
                    trigger = "manual",
                    source = "github",
                    outcome = "update_available",
                    manualExternalWindow = "opened",
                    httpStatus = 200,
                    githubOutcome = "update_available",
                    githubHttpStatus = 200,
                    relayOutcome = "not_attempted",
                    notificationVersion = "v11.74.341",
                    notificationKind = "official",
                    notificationAtMs = 1_700_000_000_000L - 30_000L,
                    notificationResult = "posted",
                    notificationsAllowed = true,
                    notificationChannelEnabled = true,
                    notificationChannelImportance = 3,
                    startupCoreReady = true,
                    startupWaitMs = 321L,
                    pendingOfficialVersion = "v11.74.341",
                ),
            ),
            journal = emptyList(),
            logcat = emptyList(),
        )

        assertTrue(report.contains("current_version=v11.74.340"))
        assertTrue(report.contains("latest_version=v11.74.341"))
        assertTrue(report.contains("last_check_trigger=manual"))
        assertTrue(report.contains("last_check_source=github"))
        assertTrue(report.contains("last_check_result=update_available"))
        assertTrue(report.contains("last_check_manual_external_window=opened"))
        assertTrue(report.contains("github_http_status=200"))
        assertTrue(report.contains("relay_check_result=not_attempted"))
        assertTrue(report.contains("last_check_duration_ms=842"))
        assertTrue(report.contains("last_notification_attempt_kind=official"))
        assertTrue(report.contains("last_notification_attempt_result=posted"))
        assertTrue(report.contains("notifications_allowed=true"))
        assertTrue(report.contains("update_channel_enabled=true"))
        assertTrue(report.contains("update_channel_importance=3"))
        assertTrue(report.contains("startup_core_ready=true"))
        assertTrue(report.contains("startup_wait_ms=321"))
        assertTrue(report.contains("pending_official_version=v11.74.341"))
        assertFalse(report.contains("https://"))
        assertFalse(report.contains("downloadUrl"))
        assertFalse(report.contains("releaseNotes"))
    }

    @Test
    fun reportHasStableSectionsForMachinesAndRussianForHumans() {
        val report = DiagnosticsReport.render(
            facts = facts(transferStates = mapOf("COMPLETE" to 4L, "FAILED" to 1L)),
            journal = listOf(
                DiagnosticsJournalEntry(1_700_000_000_000L, DiagnosticsLevel.OK, "app", "процесс приложения запущен"),
                DiagnosticsJournalEntry(1_700_000_001_000L, DiagnosticsLevel.WARN, "net", "сеть пропала"),
            ),
            logcat = listOf("10-06 12:40:00.000  1234  1234 I ApuDiagnostics: F4 прямой канал"),
        )

        listOf(
            "apu-diag/6",
            "[сводка]",
            "[окружение]",
            "[сеть]",
            "[обновления]",
            "[ядро]",
            "[mqtt]",
            "[помощники]",
            "[передачи]",
            "[сессия]",
            "[журнал]",
            "[лог процесса]",
        ).forEach { section ->
            assertTrue("нет раздела $section", report.contains(section))
        }
        assertTrue(report.contains("Приватность"))
        assertTrue(report.contains("app=v11.74.182 (11074182)"))
        assertTrue(report.contains("завершено=4"))
        assertTrue(report.contains("ошибок=1"))
        assertTrue(report.contains("предупреждений 1"))
        assertTrue(report.contains("ошибок 0"))
        assertFalse(report.contains("null"))
    }

    @Test
    fun transferStatesAreGroupedIntoHumanSums() {
        val sums = DiagnosticsReport.transferSums(
            mapOf(
                "TRANSFERRING" to 1L,
                "WAITING_RECIPIENT" to 2L,
                "CUSTODIED" to 3L,
                "HOLDING" to 1L,
                "COMPLETE" to 4L,
                "FAILED" to 5L,
                "CANCELLED" to 6L,
            ),
        )
        assertEquals(1L, sums.working)
        assertEquals(2L, sums.waiting)
        assertEquals(3L, sums.custodied)
        assertEquals(1L, sums.custody)
        assertEquals(4L, sums.completed)
        assertEquals(5L, sums.failed)
        assertEquals(6L, sums.cancelled)
    }

    @Test
    fun fileFallbackDiagnosticsSeparateAttemptsFromActualQueueAdmission() {
        val text = DiagnosticsReport.render(
            facts(counters = mapOf(
                Counters.FILE_BROKER_FALLBACK_ATTEMPTS to 12L,
                Counters.APK_DIRECT_UNREACHABLE to 3L,
            )),
            emptyList(),
            emptyList(),
        )
        assertTrue(text.contains("file_broker_fallback_attempts=12 (сессия; не доказательство постановки в relay)"))
        assertTrue(text.contains("apk_direct_unreachable=3 (сессия; APK-пакет в брокер не отправлялся)"))
    }

    @Test
    fun sizesAndDurationsAreReadable() {
        assertEquals("0 Б", DiagnosticsReport.formatBytes(0))
        assertEquals("512.0 КиБ", DiagnosticsReport.formatBytes(512L * 1024L))
        assertEquals("8.4 МиБ", DiagnosticsReport.formatBytes(8_808_038L))
        assertEquals("45 с", DiagnosticsReport.formatDuration(45_000L))
        assertEquals("2 мин 48 с", DiagnosticsReport.formatDuration(168_000L))
        assertEquals("1 ч 05 мин", DiagnosticsReport.formatDuration(3_900_000L))
        assertEquals("3 дн 4 ч", DiagnosticsReport.formatDuration(3L * 86_400_000L + 4L * 3_600_000L))
    }

    @Test
    fun logTimestampsSurviveRedaction() {
        // Первый отчёт владельца (2026-10-06) терял время суток: правило IPv6
        // «две группы через двоеточие» превращало 13:58:27 в [ipv6].
        val line = "10-06 13:58:27.154  6993  7082 I p2p_core: MQTT: initializing primary session"
        val redacted = DiagnosticsPrivacy.redact(line)
        assertTrue(redacted.contains("13:58:27.154"))
        assertFalse(redacted.contains("[ipv6]"))

        // Строки модулей ядра тоже не должны пострадать: «p2p_core::engine»
        // похоже на IPv6 («e::e»), но адресом не является.
        val moduleLine = DiagnosticsPrivacy.redact(
            "10-06 13:58:28.170 I p2p_core: p2p_core::engine::core: MESH durable",
        )
        assertTrue(moduleLine.contains("p2p_core::engine::core"))
        assertFalse(moduleLine.contains("[ipv6]"))

        val addresses = DiagnosticsPrivacy.redact(
            "peer 2001:db8:12::7 and fe80::1 and 2606:4700:3033::6815:2b3b, host 192.168.10.25:7777",
        )
        assertEquals(3, Regex("\\[ipv6]").findAll(addresses).count())
        assertTrue(addresses.contains("[ip]"))
        assertFalse(addresses.contains("192.168.10.25"))
    }

    @Test
    fun messageUuidsAreRedactedFromJournalAndLogcat() {
        val id = "11111111-2222-4333-8444-555555555555"
        val safe = DiagnosticsPrivacy.redact("direct delivery ACK: msgId=$id")
        assertTrue(safe.contains("msgId=[id]"))
        assertFalse(safe.contains(id))

        val report = DiagnosticsReport.render(
            facts = facts(),
            journal = listOf(
                DiagnosticsJournalEntry(1_700_000_000_000L, DiagnosticsLevel.INFO, "msg", safe),
            ),
            logcat = listOf(safe),
        )
        assertFalse(report.contains(id))
        assertTrue(report.contains("UUID сообщений"))
    }

    @Test
    fun messageDerivedSha256ReceiptKeysAreRedactedFromMqttTopics() {
        val messageHash = "0123456789abcdef".repeat(4)
        val line = "MQTT IN: topic=p2pm2/msg/[contact]/receipt/$messageHash " +
            "cleanup=p2pm2/receipt/cleanup/$messageHash payload=[скрыто]"

        val safe = DiagnosticsPrivacy.redact(line)

        assertTrue(safe.contains("topic=[route]"))
        assertTrue(safe.contains("p2pm2/receipt/cleanup/[id]"))
        assertFalse(safe.contains(messageHash))
    }

    @Test
    fun logcatCountsWarningsAndErrorsAndKeepsHeartbeatTail() {
        val levels = DiagnosticsPrivacy.countLogcatSeverities(
            listOf(
                "10-08 08:32:14.915 17568 23168 W p2p_core: STUN failed",
                "10-08 08:32:15.915 17568 23168 E p2p_core: request failed",
                "10-08 08:32:16.915 17568 23168 I p2p_core: connected",
            ),
        )
        assertEquals(DiagnosticsLogcatLevels(warnings = 1L, errors = 1L), levels)

        val longLine = "MQTT LIVENESS HEARTBEAT: " + "prefix-field ".repeat(30) + "request_errors=7"
        val clipped = DiagnosticsPrivacy.clipLogcatLine(longLine, maxChars = 100)
        assertEquals(100, clipped.length)
        assertTrue(clipped.startsWith("MQTT LIVENESS HEARTBEAT:"))
        assertTrue(clipped.endsWith("request_errors=7"))
        assertTrue(clipped.contains("середина строки скрыта"))
    }

    @Test
    fun absolutePathsAndNamedFileFieldsAreRedacted() {
        val safe = DiagnosticsPrivacy.redact(
            "open failed path=/storage/emulated/0/Download/private-report.pdf " +
                "uri=file:///data/user/0/com.apu/files/account.db",
        )
        assertFalse(safe.contains("/storage"))
        assertFalse(safe.contains("private-report.pdf"))
        assertFalse(safe.contains("/data/user"))
        assertFalse(safe.contains("account.db"))
        assertTrue(safe.contains("path=[скрыто]"))
        assertTrue(safe.contains("uri=[скрыто]"))
    }

    @Test
    fun logcatErrorPriorityKeepsEAndFLinesWithinTheReportLimit() {
        val lines = buildList {
            repeat(20) { index ->
                add("10-08 08:32:${index.toString().padStart(2, '0')}.000 17568 23168 W p2p_core: repeated warning $index")
            }
            add("10-08 08:33:00.000 17568 23168 E p2p_core: distinctive error that must survive")
            add("10-08 08:33:01.000 17568 23168 F p2p_core: fatal error that must survive")
            repeat(20) { index ->
                add("10-08 08:34:${index.toString().padStart(2, '0')}.000 17568 23168 I p2p_core: routine info $index")
            }
        }

        val selected = DiagnosticsPrivacy.prioritizeLogcatErrors(lines, limit = 10, maxErrorLines = 4)
        assertTrue("строк больше лимита: ${selected.size}", selected.size <= 10)
        assertTrue(selected.any { it.contains("distinctive error that must survive") })
        assertTrue(selected.any { it.contains("fatal error that must survive") })
        assertEquals(2L, DiagnosticsPrivacy.countLogcatSeverities(selected).errors)
        assertEquals(1L, DiagnosticsPrivacy.countLogcatSeverities(selected).warnings)

        val oneSlot = DiagnosticsPrivacy.prioritizeLogcatErrors(
            lines = List(12) { index ->
                "10-08 08:35:${index.toString().padStart(2, '0')}.000 17568 23168 E p2p_core: unique failure $index"
            },
            limit = 1,
            maxErrorLines = 1,
        )
        assertEquals(1, oneSlot.size)
        assertTrue(oneSlot.single().contains("E p2p_core:"))
    }

    @Test
    fun mqttPayloadBodiesNeverReachTheReport() {
        val line = "MQTT IN: broker=hivemq topic=p2pm2/msg/[contact] payload_len=880 " +
            "payload=\"APUSEAL1|AQD5AQsecret\""
        val hidden = DiagnosticsPrivacy.hidePayloadBodies(line)
        assertTrue(hidden.contains("payload_len=880"))
        assertTrue(hidden.contains("payload=[скрыто]"))
        assertFalse(hidden.contains("APUSEAL1"))
        assertFalse(hidden.contains("AQD5AQsecret"))
    }

    @Test
    fun repeatedLogLinesCollapseInsteadOfFillingTheReport() {
        val noisy = List(30) { i ->
            "10-06 13:58:2${i % 10}.000  6993  7092 I p2p_core: MQTT FANOUT QUEUED: " +
                "operation=mesh relay publish brokers=$i max_fanout=2"
        }
        val useful = List(4) { i ->
            "10-06 13:59:0$i.000  6993  7092 I p2p_core: MQTT: connection acknowledged by broker"
        }
        val collapsed = DiagnosticsPrivacy.collapseRepeatedLogLines(
            lines = noisy + useful,
            limit = 12,
            maxPerShape = 3,
        )
        assertTrue("строк больше лимита: ${collapsed.size}", collapsed.size <= 12)
        val real = collapsed.filterNot { it.startsWith("…") }
        assertEquals(3, real.count { it.contains("FANOUT QUEUED") })
        // Оставляем самые свежие строки формы, а не первые попавшиеся.
        assertTrue(real.any { it.contains("brokers=29") })
        assertFalse(real.any { it.contains("brokers=0 ") })
        val note = collapsed.first { it.startsWith("… ещё") }
        assertTrue(note.contains("FANOUT QUEUED"))
        // Служебная шапка logcat в счётчике не нужна: раньше было
        // «… ещё 68 строк: #-# #:#:#.# # # I p#p_core: …».
        assertFalse(note.contains("#-#"))
        assertFalse(note.contains("I p#p_core"))
        assertTrue("падеж: $note", note.contains("27 строк"))
        assertEquals(3, real.count { it.contains("connection acknowledged") })
    }

    @Test
    fun freshBrokerErrorShowsUpInTheSummary() {
        val lines = DiagnosticsReport.summaryLines(
            facts(mqttLine = "MQTT: tcp broker.example:1883, ConnAck 10 с назад, ошибка 15 с назад: Network timeout"),
        )
        val broker = lines.first { it.title == "Брокер" }
        assertEquals(DiagnosticsLevel.WARN, broker.level)
        assertTrue(broker.value.contains("на связи"))
        assertTrue(broker.value.contains("была ошибка"))
        assertTrue(broker.value.contains("не дождались ответа"))
        // В отчёте владельца (v11.74.184) было «1 мин назад назад была ошибка».
        assertFalse(broker.value.contains("назад назад"))

        val calm = DiagnosticsReport.summaryLines(
            facts(mqttLine = "MQTT: tcp broker.example:1883, ConnAck 10 с назад"),
        )
        assertEquals(DiagnosticsLevel.OK, calm.first { it.title == "Брокер" }.level)
    }

    @Test
    fun anUnknownMqttErrorIsNotPrintedTwice() {
        // Отчёт HONOR ALI-NX1 (2026-12-18): `last_error=Mqtt state: Last pingreq
        // isn't acked (Mqtt state: Last pingreq isn't acked)` — перевод совпадал с
        // сырым текстом, и фраза читалась как две разные ошибки подряд.
        val report = DiagnosticsReport.render(
            facts = facts(
                mqttLine = "MQTT: wss relay, ConnAck 1064 с назад, ошибка 1071 с назад: " +
                    "Mqtt state: Last pingreq isn't acked · mqtt_secondary=wss/same_as_primary",
            ),
            journal = emptyList(),
            logcat = emptyList(),
        )
        assertTrue(report.contains("last_error=Mqtt state: Last pingreq isn't acked"))
        assertFalse(report.contains("last_error=Mqtt state: Last pingreq isn't acked ("))
        // Хвост резерва по-прежнему разбирается отдельно, а не как часть ошибки.
        assertTrue(report.contains("secondary=wss/same_as_primary"))
        assertFalse(report.contains("· mqtt_secondary=wss/same_as_primary (Mqtt state"))
    }

    @Test
    fun theLastRecoveryTimeIsReadInsteadOfAlwaysSayingNever() {
        // Отчёт HONOR ALI-NX1 (2026-12-18): `восстановление_маршрута=46 раз ·
        // последнее=запуск приложения (не было)`. Время писалось, но ключ не был в
        // KEY_IS_NUMBER, читался как строка и всегда превращалось в 0.
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 7,
            phase = PushPhase.REGISTERED,
            lastRegisterAtMs = 1_700_000_000_000L,
            signalsReceived = 150,
            signalsRejected = 0,
            lastSignalAtMs = 1_700_000_000_000L,
            wakeAttempts = 777,
            wakeNetworkAttempts = 12,
            lastWake = PushWakeOutcome.ACCEPTED,
            lastWakeAtMs = 1_700_000_000_000L,
            recoveryTriggers = 46,
            lastRecovery = "start",
            lastRecoveryAtMs = 1_700_000_000_000L - 7_000L,
            inboxPending = "пусто",
            endpointReachable = true,
            lastError = "-",
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        assertTrue(report.contains("восстановление_маршрута=46 раз"))
        assertTrue(report.contains("последнее=запуск приложения (7 с назад)"))
        assertFalse(report.contains("последнее=запуск приложения (не было)"))
    }

    @Test
    fun seedingIsSharingNotWorkInProgress() {
        val lines = DiagnosticsReport.summaryLines(
            facts(transferStates = mapOf("SEEDING" to 1L, "FAILED" to 14L)),
        )
        val transfers = lines.first { it.title == "Передачи" }
        assertTrue(transfers.value.contains("в работе 0"))
        assertTrue(transfers.value.contains("раздаётся 1"))
        assertTrue(transfers.value.contains("ошибок 14 за всё время"))

        val sums = DiagnosticsReport.transferSums(mapOf("SEEDING" to 1L))
        assertEquals(0L, sums.working)
        assertEquals(1L, sums.seeding)
    }

    @Test
    fun failureCodesExplainTheFailureCount() {
        val report = DiagnosticsReport.render(
            facts = facts(
                transferStates = mapOf("FAILED" to 14L),
                failureCodes = listOf(
                    TransferErrorLine("RESTORED_ELSEWHERE", 12L),
                    TransferErrorLine("NO_SPACE", 2L),
                ),
                lastFailureAtMs = 1_700_000_000_000L - 3_600_000L,
            ),
            journal = emptyList(),
            logcat = emptyList(),
        )
        assertTrue(report.contains("ошибок=14 (за всё время работы приложения)"))
        assertTrue(report.contains("ошибка.RESTORED_ELSEWHERE=12 — передача продолжилась на другом устройстве"))
        assertTrue(report.contains("ошибка.NO_SPACE=2 — на телефоне не хватило места"))
        assertTrue(report.contains("last_failure_ago=1 ч 00 мин"))
    }

    @Test
    fun coreAndNetworkStatesAreExplainedInRussian() {
        val ready = DiagnosticsReport.render(
            facts = facts(coreReady = true, networkStatus = "connecting"),
            journal = emptyList(),
            logcat = emptyList(),
        )
        // «Поднимаем ядро и сеть… → готово» выглядело противоречием.
        assertTrue(ready.contains("stage=готово (ядро поднято)"))
        assertTrue(ready.contains("network=подключается"))
        assertFalse(ready.contains("→ ещё поднимается"))

        val starting = DiagnosticsReport.render(
            facts = facts(coreReady = false, coreStage = "Поднимаем ядро и сеть…"),
            journal = emptyList(),
            logcat = emptyList(),
        )
        assertTrue(starting.contains("stage=Поднимаем ядро и сеть… → ещё поднимается"))

        for (lastStage in listOf("Ядро в ограниченном режиме", "Зеркальный режим: сеть ведёт партнёр", "Поднимаем ядро и сеть…")) {
            val stopped = DiagnosticsReport.render(
                facts = facts(coreRunning = false, coreReady = true, coreStage = lastStage),
                journal = emptyList(), logcat = emptyList(),
            )
            assertTrue(stopped.contains("stage=ядро не запущено; последний этап: $lastStage"))
            assertFalse(stopped.contains("stage=готово (ядро поднято)"))
        }
        val unknown = DiagnosticsReport.render(
            facts = facts(coreRunning = false, coreRunningKnown = false, coreReady = true),
            journal = emptyList(), logcat = emptyList(),
        )
        assertTrue(unknown.contains("running=unknown"))
        assertTrue(unknown.contains("stage=состояние ядра неизвестно"))
        assertFalse(unknown.contains("stage=готово (ядро поднято)"))
        assertTrue(DiagnosticsReport.summaryLines(facts(coreRunning = false, coreRunningKnown = false))
            .any { it.title == "Ядро" && it.level == DiagnosticsLevel.WARN })
    }

    /**
     * Владелец 2026-10-07: «нужно сделать в нашем красивом стиле». Окно
     * «Логи» подсвечивает разделы, ошибки и предупреждения — цвет выбирает
     * UI, а само правило живёт здесь, чтобы его проверял JVM-тест.
     */
    /**
     * Владелец 2026-10-07: «У нас нет такого что некоторые потеряшки живут в
     * очереди вечно?» — у незавершённых передач строку никто не удалял. Теперь
     * просроченное убирает FileTransferRouter.purgeExpiredTransfers, а отчёт
     * показывает и правило сроков, и что именно убрано.
     */
    @Test
    fun expiredTransfersAreSweptAndTheRuleIsVisible() {
        val quiet = DiagnosticsReport.render(
            facts = facts(),
            journal = emptyList(),
            logcat = emptyList(),
        )
        // Задача 35: по умолчанию отчёт говорит про вечное хранение завершённого.
        assertTrue(
            quiet.contains(
                "новые передачи: окно приёма 24 ч; завершённые хранятся всегда, пока владелец сам не удалит",
            ),
        )
        assertTrue(quiet.contains("убрано просроченного=0 (копий на диске освобождено=0)"))

        val swept = DiagnosticsReport.render(
            facts = facts(
                counters = mapOf(
                    Counters.TRANSFER_EXPIRED_ROWS to 3L,
                    Counters.TRANSFER_EXPIRED_COPIES to 5L,
                ),
            ),
            journal = emptyList(),
            logcat = emptyList(),
        )
        assertTrue(swept.contains("убрано просроченного=3 (копий на диске освобождено=5)"))
    }

    @Test
    fun reportHighlightMarksSectionsFailuresAndWarnings() {
        assertEquals(DiagnosticsLineTone.SECTION, diagnosticsLineTone("[ядро]"))
        assertEquals(DiagnosticsLineTone.SECTION, diagnosticsLineTone("[обновления]"))
        assertEquals(
            DiagnosticsLineTone.SECTION,
            diagnosticsLineTone("[журнал] (последние события этой сессии)"),
        )
        assertEquals(DiagnosticsLineTone.BAD, diagnosticsLineTone("✖ Сеть: нет связи"))
        assertEquals(DiagnosticsLineTone.WARN, diagnosticsLineTone("! Передачи: 2 ошибки"))
        assertEquals(
            DiagnosticsLineTone.BAD,
            diagnosticsLineTone("12:41:58 ✖ net: MESH origin: cannot retain offline relay"),
        )
        assertEquals(
            DiagnosticsLineTone.WARN,
            diagnosticsLineTone("12:41:58 ! mqtt: соединение оборвалось"),
        )

        // Обычный текст остаётся обычным: порядок, значения и метки приватности
        // не должны превращаться в «ошибку» из-за одной квадратной скобки.
        assertNull(diagnosticsLineTone("✔ Сеть: на связи"))
        assertNull(diagnosticsLineTone("running=true"))
        assertNull(diagnosticsLineTone("  payload=[скрыто]"))
        assertNull(diagnosticsLineTone("payload=[contact]"))
        assertNull(diagnosticsLineTone("итого: записей 12, предупреждений 3, ошибок 1"))
        assertNull(diagnosticsLineTone(""))
    }

    @Test
    fun reportHighlightKeepsEveryCharacterOfTheShownText() {
        // Подсветка — только краски: разбиение на строки и обратная сборка
        // обязаны вернуть ровно тот же текст, иначе копия разойдётся с экраном.
        val report = DiagnosticsReport.render(
            facts = facts(relayQueueOwn = 1L, relayQueueForeign = 2L),
            journal = listOf(
                DiagnosticsJournalEntry(1_700_000_001_000L, DiagnosticsLevel.WARN, "net", "сеть пропала"),
            ),
            logcat = listOf("10-06 12:40:00.000  1234  1234 I ApuDiagnostics: F4 прямой канал"),
        )
        val rebuilt = buildString {
            report.split('\n').forEachIndexed { index, line ->
                if (index > 0) append('\n')
                append(line)
            }
        }
        assertEquals(report, rebuilt)
    }
    @Test fun storageAuditAppearsInTheSharedReportWithoutPayloads() {
        val report = DiagnosticsReport.render(facts().copy(relayStorage = RelayStorageDiagnostics(status = "ready")), emptyList(), emptyList())
        assertTrue(report.contains("[хранилище пересылки]"))
        assertTrue(report.contains("storage_audit=ready"))
    }

    @Test fun runtimeAndValidatedNetworkFactsReachTheFullReport() {
        val report = DiagnosticsReport.render(facts().copy(
            networkValidated = false,
            networkCaptivePortal = true,
            dataSaverStatus = 3,
            backgroundRestricted = true,
            runtimeHealth = RuntimeHealthSnapshot(
                ui = UiResponsiveness(true, 4, 1, 1, 2200, null),
                exitStatus = ExitHistoryStatus.UNSUPPORTED,
            ),
        ), emptyList(), emptyList())
        assertTrue(report.contains("validated_by_android=false"))
        assertTrue(report.contains("captive_portal=true"))
        assertTrue(report.contains("background_restricted=true"))
        assertTrue(report.contains("[отзывчивость и работа служб]"))
        assertTrue(report.contains("ui_max_completed_lag_ms=2200"))
        assertTrue(report.contains("os_exit_history=unsupported"))
    }

    @Test fun shortIdentityTopicsAndProcessNumbersAreRedacted() {
        val line = "10-14 14:00:37.485   653   688 W CoreServerService: sender=deadbeef peer=ab12cd34 topic=p2pm2/msg/Server3.local. payload=[hidden]"
        val safe = DiagnosticsPrivacy.redact(line)
        assertFalse(safe.contains("deadbeef"))
        assertFalse(safe.contains("ab12cd34"))
        assertFalse(safe.contains("Server3"))
        assertFalse(safe.contains("653"))
        assertFalse(safe.contains("688"))
        assertEquals("W", DiagnosticsPrivacy.logcatSeverity(safe))
    }

    @Test fun errorLinesFromAnyOurTagPassButFileTagsDoNot() {
        // Диаг 2026-12-28: счётчик E/F показывал 7, а строк ошибок в выборке
        // не было — короткий белый список тегов резал их до prioritize.
        // Выборка читается по нашему PID: ошибка любого нашего тега видна,
        // кроме файловых (могут нести имена файлов — отчёт их не обещает).
        val fileTags = listOf("FileTransfer", "FileTransferRouter")
        fun line(level: String, tag: String) =
            "12-28 09:38:41.061  1234  5678 $level $tag: boom"
        assertTrue(DiagnosticsPrivacy.logcatErrorPasses(line("E", "SomeWorker"), fileTags))
        assertTrue(DiagnosticsPrivacy.logcatErrorPasses(line("F", "AndroidRuntime"), fileTags))
        assertFalse(DiagnosticsPrivacy.logcatErrorPasses(line("E", "FileTransferRouter"), fileTags))
        assertFalse(DiagnosticsPrivacy.logcatErrorPasses(line("W", "SomeWorker"), fileTags))
        assertFalse(DiagnosticsPrivacy.logcatErrorPasses(line("I", "p2p_core"), fileTags))
        assertFalse(DiagnosticsPrivacy.logcatErrorPasses("без уровня вообще", fileTags))
    }

    @Test fun uuidIdentityFieldsDoNotLeakTheirDashedTails() {
        val id = "1234abcd-5678-4abc-9def-123456789abc"
        for (field in listOf("msgId", "msg", "sender", "peer", "recipient", "from", "to")) {
            val safe = DiagnosticsPrivacy.redact("$field=$id bytes=1207")
            assertEquals("$field=[id] bytes=1207", safe)
            assertEquals(safe, DiagnosticsPrivacy.redact(safe))
        }
    }

    @Test fun pushSectionAnswersWhereTheWakeStopped() {
        // Раздел существует ровно потому, что отчёт v11.74.512 не сказал о push
        // ни слова: провал приёма выглядел как «тихое приложение».
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = false,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 0,
            phase = PushPhase.FAILED,
            lastRegisterAtMs = 1_700_000_000_000L,
            signalsReceived = 0,
            signalsRejected = 2,
            lastSignalAtMs = 0L,
            wakeAttempts = 1,
            lastWake = PushWakeOutcome.NOT_REGISTERED,
            lastWakeAtMs = 1_700_000_000_000L,
            inboxPending = "0",
            endpointReachable = true,
            lastError = "token registration",
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        for (line in listOf(
            "[push]",
            "гейт=открыт",
            "приём=off",
            "адрес_службы=задан",
            "токен=записан",
            "маршрутов=0",
            "фаза=failed",
            "сигналов=0 · отклонено=2",
            "сигнал_назад=не было",
            "последнее=not_registered",
            "служба=отвечала",
        )) {
            assertTrue("нет строки: $line", report.contains(line))
        }
        // Значение токена и маршрут в раздел не попадают — только «записан»/«нет».
        assertFalse(report.contains("маршрут="))
    }

    @Test fun aRouteKeptLocallyIsNotProofTheServerRemembersIt() {
        // Отчёт 2026-12-03: `фаза=registered`, 10 маршрутов, а маршрута на
        // сервере могло не быть месяц. Раздел обязан сказать, запускалось ли
        // восстановление: иначе «registered» читается как «всё в порядке».
        val absent = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 10,
            phase = PushPhase.REGISTERED,
            lastRegisterAtMs = 1_700_000_000_000L,
            signalsReceived = 12,
            signalsRejected = 0,
            lastSignalAtMs = 1_699_000_000_000L,
            wakeAttempts = 30,
            lastWake = PushWakeOutcome.NO_PEER_EPOCH,
            lastWakeAtMs = 1_700_000_000_000L,
            inboxPending = "0",
            endpointReachable = true,
            lastError = "-",
        )
        val quiet = DiagnosticsReport.render(facts().copy(push = absent), emptyList(), emptyList())
        assertTrue(
            "без триггеров выпуск не должен выглядеть проверенным",
            quiet.contains("восстановление маршрута не запускалось"),
        )

        val healed = absent.copy(
            recoveryTriggers = 3,
            lastRecovery = "mailbox_403",
            lastRecoveryAtMs = 1_700_000_600_000L,
        )
        val report = DiagnosticsReport.render(facts().copy(push = healed), emptyList(), emptyList())
        for (line in listOf(
            "восстановление_маршрута=3 раз",
            "ящик ответил 403",
        )) {
            assertTrue("нет строки: $line", report.contains(line))
        }
        assertFalse(report.contains("восстановление маршрута не запускалось"))
    }

    @Test fun symmetricEpochCountersAreNamedAsALoopNotADelivery() {
        // Отчёт 2026-12-04 (CUBOT KINGKONG 9): `эпоха_своя: обычным_сообщением=2277`
        // при `эпоха_чужая: повтор=2177`. Раньше эти две строки стояли рядом без
        // связи, и число 2277 читалось как «двести объявлений доставлено».
        // Просьба об эпохе — тот же кадр, поэтому симметрия означает встречные
        // копии в relay-очереди, а не обмен адресами.
        val loop = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 11,
            phase = PushPhase.REGISTERED,
            lastRegisterAtMs = 1_700_000_000_000L,
            signalsReceived = 19,
            signalsRejected = 0,
            lastSignalAtMs = 1_699_000_000_000L,
            wakeAttempts = 3092,
            lastWake = PushWakeOutcome.NO_PEER_EPOCH,
            lastWakeAtMs = 1_700_000_000_000L,
            inboxPending = "?",
            endpointReachable = true,
            lastError = "-",
            epochOfferMessage = 2277,
            epochImportDuplicate = 2177,
            peerEpochs = 7,
        )
        val report = DiagnosticsReport.render(facts().copy(push = loop), emptyList(), emptyList())
        assertTrue(
            "симметрия должна называться кругом, а не обменом",
            report.contains("просьба и объявление — один кадр"),
        )

        // Обычное расхождение (много объявлений, мало повторов) — не круг:
        // подсказки быть не должно, иначе она обесценится на каждом отчёте.
        val quiet = loop.copy(epochImportDuplicate = 12)
        assertFalse(
            DiagnosticsReport.render(facts().copy(push = quiet), emptyList(), emptyList())
                .contains("обмен замкнулся"),
        )
        // Сам порог — относительный: при больших числах абсолютная разница
        // ничего не значит (в отчёте 2277 против 2177 — это 100, а не «много»).
        assertTrue(epochLoopSuspected(2277, 2177))
        assertTrue(epochLoopSuspected(10, 10))
        assertFalse(epochLoopSuspected(2000, 12))
        assertFalse(epochLoopSuspected(0, 2177))
        assertFalse(epochLoopSuspected(2277, 0))
    }

    @Test fun recoveryTriggersHaveAFixedVocabulary() {
        assertEquals("запуск приложения", triggerView("start"))
        assertEquals("вернулась сеть", triggerView("network"))
        assertTrue(triggerView("mailbox_403").contains("403"))
        // Неизвестная метка не превращается в текст исключения внутри отчёта.
        assertEquals("-", triggerView("java.io.IOException: host unreachable"))
    }

    @Test fun pushSectionNamesWhichHalfOfTheAddressIsMissing() {
        // Отчёт 523: регистрация прошла (`маршрутов=8`), а сигналов ноль.
        // Владелец спрашивал «может push работает, а я не вижу». Раздел обязан
        // отвечать по-разному: «меня ещё никто не будил» и «мне нечем будить».
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 8,
            phase = PushPhase.REGISTERED,
            lastRegisterAtMs = 1_699_998_800_000L,
            signalsReceived = 0,
            signalsRejected = 0,
            lastSignalAtMs = 0L,
            wakeAttempts = 30,
            lastWake = PushWakeOutcome.NO_PEER_EPOCH,
            lastWakeAtMs = 1_699_940_000_000L,
            peerEpochs = 0,
            endpointReachable = false,
            endpointCheckedAtMs = 1_699_998_810_000L,
            lastWakeAcceptedAtMs = 0L,
            inboxPending = "?",
            lastError = "-",
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        for (line in listOf(
            "маршрутов=8",
            "фаза=registered",
            "последнее=no_peer_epoch",
            "принято_службой=не было (ни одно пробуждение служба ещё не приняла)",
            "эпох_собеседников=0",
            "ни один собеседник ещё не присылал свою эпоху",
            "телефон не зафиксировал входящих push",
            "сохранённое наблюдение, не текущая проверка",
        )) {
            assertTrue("нет строки: $line", report.contains(line))
        }
    }

    @Test fun aMissingPeerEpochNamesWhichHalfIsMissing() {
        // «no_peer_epoch» покрывал четыре разные поломки: собеседник ещё не
        // присылал эпоху, присылал и мы её потеряли, отозвал, или запись есть,
        // но больше не совпадает с привязками этой пары. Чинят их в разных
        // местах — на его телефоне и на нашем.
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 10,
            phase = PushPhase.REGISTERED,
            lastRegisterAtMs = 1_699_998_800_000L,
            signalsReceived = 2,
            signalsRejected = 0,
            lastSignalAtMs = 1_699_998_000_000L,
            wakeAttempts = 378,
            lastWake = PushWakeOutcome.NO_PEER_EPOCH,
            lastWakeAtMs = 1_699_998_790_000L,
            lastWakeDetail = "epoch_unreadable",
            peerEpochs = 4,
            endpointReachable = true,
            endpointCheckedAtMs = 1_699_998_810_000L,
            lastWakeAcceptedAtMs = 1_699_998_800_000L,
            inboxPending = "?",
            lastError = "-",
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        assertTrue(
            report.contains("последнее=no_peer_epoch · запись эпохи не совпала с привязками этой пары"),
        )
        // Счётчик строк и причина чтения — два разных факта: 4 записи могут
        // все не подходить этой паре, и отчёт не должен это скрывать.
        assertTrue(report.contains("эпох_собеседников=4"))
    }

    @Test fun aWakeWithoutTrustNamesTheMissingHalf() {
        // «not_registered» покрывал три разные поломки сразу: у собеседника нет
        // закреплённого ключа, свой ключ обмена не готов, хранилище не читается.
        // Чинят их в разных местах, поэтому причина печатается рядом с исходом.
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 8,
            phase = PushPhase.REGISTERED,
            lastRegisterAtMs = 1_699_998_800_000L,
            signalsReceived = 0,
            signalsRejected = 0,
            lastSignalAtMs = 0L,
            wakeAttempts = 28,
            lastWake = PushWakeOutcome.NOT_REGISTERED,
            lastWakeAtMs = 1_699_998_780_000L,
            lastWakeDetail = "no_pin",
            inboxPending = "?",
            lastError = "-",
            endpointReachable = null,
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        assertTrue(report.contains("последнее=not_registered · у собеседника нет закреплённого ключа"))
    }

    @Test fun aRefusedWakeSaysWhichRefusalItWas() {
        // Отчёт v11.74.583 (2026-12-05, Samsung SM-G9980): `пробуждения=10071 ·
        // последнее=unavailable` без пояснения. Ветка отказа возвращала
        // Unavailable БЕЗ detail, тот писался как `-`, и по отчёту нельзя было
        // отличить 429 (наш троттлинг) от 503 (гейт службы снаружи).
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 9,
            phase = PushPhase.REGISTERED,
            lastRegisterAtMs = 1_699_998_800_000L,
            signalsReceived = 38,
            signalsRejected = 0,
            lastSignalAtMs = 1_699_998_780_000L,
            wakeAttempts = 10_071,
            lastWake = PushWakeOutcome.UNAVAILABLE,
            lastWakeAtMs = 1_699_998_700_000L,
            lastWakeDetail = "wake_rejected_5xx",
            inboxPending = "?",
            lastError = "-",
            endpointReachable = null,
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        assertTrue(
            report,
            report.contains("последнее=unavailable · нет точной причины: прежняя запись не различает HTTP и сбой соединения"),
        )
    }

    @Test fun wakeAttemptsAreSplitIntoRealServiceCallsAndBudgetedOnes() {
        // Отчёты server7/server10 (2026-12-18): `исходящие_попытки_пробуждения=
        // 30722` при 16 принятых. Одно число читалось как поток запросов, хотя
        // большая часть погашена бюджетом и до службы не дошла. Теперь рядом
        // стоит, сколько реально ушло.
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 13,
            phase = PushPhase.REGISTERED,
            lastRegisterAtMs = 1_700_000_000_000L,
            signalsReceived = 136,
            signalsRejected = 0,
            lastSignalAtMs = 1_700_000_000_000L,
            wakeAttempts = 30_722,
            wakeNetworkAttempts = 16,
            lastWake = PushWakeOutcome.WITHIN_BUDGET,
            lastWakeAtMs = 1_700_000_000_000L,
            inboxPending = "пусто",
            endpointReachable = true,
            lastError = "-",
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        assertTrue(
            report,
            report.contains(
                "исходящие_попытки_пробуждения=30722 · из них в службу=16 (с момента обновления)",
            ),
        )
    }

    @Test fun theEpochExchangeSaysWhichHalfIsMissing() {
        // «эпох_собеседников=0» на обеих сторонах читается одинаково, хотя
        // причины разные: свой анонс не ушёл, ушёл и не дошёл, дошёл и был
        // отвергнут. Счётчики разделяют эти три случая.
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 7,
            phase = PushPhase.REGISTERED,
            lastRegisterAtMs = 1_699_998_800_000L,
            signalsReceived = 0,
            signalsRejected = 0,
            lastSignalAtMs = 0L,
            wakeAttempts = 7,
            lastWake = PushWakeOutcome.NO_PEER_EPOCH,
            lastWakeAtMs = 1_699_998_790_000L,
            peerEpochs = 0,
            epochOfferMessage = 2,
            epochOfferBlocked = 3,
            epochOfferBlockReason = "deferred",
            epochImportRejected = 1,
            epochImportReason = "rejected",
            inboxPending = "?",
            lastError = "-",
            endpointReachable = true,
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        for (line in listOf(
            "эпоха_своя: обычным_сообщением=2 через_ящик=0 не_ушла=3 (ящик отложил отправку)",
            "эпоха_чужая: принято=0 отклонено=1 (доверие не совпало)",
            "анонсы доходили, но не прошли проверку",
        )) {
            assertTrue("нет строки: $line", report.contains(line))
        }
    }

    @Test fun anAcceptedWakeSaysWhenItWasAccepted() {
        // «30 пробуждений» читалось и как «30 запросов ушло», и как «30 раз не
        // смогли начать». Принятие заявки печатается отдельно и со временем.
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 8,
            phase = PushPhase.REGISTERED,
            lastRegisterAtMs = 1_699_998_800_000L,
            signalsReceived = 1,
            signalsRejected = 0,
            lastSignalAtMs = 1_699_999_000_000L,
            wakeAttempts = 31,
            lastWake = PushWakeOutcome.ACCEPTED,
            lastWakeAtMs = 1_699_998_900_000L,
            peerEpochs = 3,
            endpointReachable = true,
            endpointCheckedAtMs = 1_699_999_000_000L,
            lastWakeAcceptedAtMs = 1_699_998_900_000L,
            inboxPending = "0",
            lastError = "-",
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        assertTrue(report.contains("последнее=accepted"))
        assertTrue(report.contains("принято_службой="))
        assertTrue(report.contains("принятие заявки — не доставка"))
        assertTrue(report.contains("эпох_собеседников=3"))
        // Своя регистрация есть и сигнал пришёл — подсказки «никто не будил» нет.
        assertFalse(report.contains("его ещё никто не будил"))
    }

    @Test fun aTokenThatNeverArrivedSaysWhy() {
        // Отчёт 514 с телефона Б: гейт открыт, приём on, а токена нет — и ни
        // слова о причине. «нет» без причины не диагноз.
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = false,
            endpointConfigured = true,
            registeredRoutes = 0,
            phase = PushPhase.NO_TARGETS,
            lastRegisterAtMs = 1_700_000_000_000L,
            signalsReceived = 0,
            signalsRejected = 0,
            lastSignalAtMs = 0L,
            wakeAttempts = 0,
            lastWake = PushWakeOutcome.NONE,
            lastWakeAtMs = 0L,
            tokenError = "SERVICE_NOT_AVAILABLE",
            inboxPending = "0",
            endpointReachable = true,
            lastError = "-",
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        assertTrue(report.contains("причина_отказа_токена=SERVICE_NOT_AVAILABLE"))
        assertTrue(report.contains("фаза=no_targets"))
        // Пустая очередь регистрации объясняется словами, а не «failed».
        assertTrue(report.contains("регистрировать некого"))
    }

    @Test fun aFailedRegistrationNamesTheStepInsteadOfThreeGuesses() {
        // Отчёт 2026-11-16 с телефона: «фаза=failed · маршрутов=0», и подсказка
        // под ним перечисляла сеть, отказ службы и неготовый ключ разом — то
        // есть не отвечала ни на один вопрос. Причина обязана быть строкой.
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = false,
            endpointConfigured = true,
            registeredRoutes = 0,
            phase = PushPhase.FAILED,
            lastRegisterAtMs = 1_700_000_000_000L,
            signalsReceived = 0,
            signalsRejected = 0,
            lastSignalAtMs = 0L,
            wakeAttempts = 0,
            lastWake = PushWakeOutcome.NONE,
            lastWakeAtMs = 0L,
            registrationReason = PushRegisterReason.PEER_NOT_READY,
            inboxPending = "0",
            endpointReachable = true,
            lastError = "-",
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        assertTrue(report.contains("причина=peer_not_ready (пара не готова"))
        // Маршрут, токен и идентификаторы по-прежнему не попадают в отчёт.
        assertFalse(report.contains("capability="))
        assertFalse(report.contains("signature="))
    }

    @Test fun noRecordedReasonPrintsNoReasonLine() {
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 1,
            phase = PushPhase.REGISTERED,
            lastRegisterAtMs = 1_700_000_000_000L,
            signalsReceived = 0,
            signalsRejected = 0,
            lastSignalAtMs = 0L,
            wakeAttempts = 0,
            lastWake = PushWakeOutcome.NONE,
            lastWakeAtMs = 0L,
            inboxPending = "0",
            endpointReachable = true,
            lastError = "-",
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        assertFalse(report.contains("причина="))
    }

    @Test fun aStorageFailureNamesWhatExactlyRefused() {
        // «локальное хранилище регистрации отказало» — это три разные поломки
        // под одной строкой: кончилось место, отозван ключ защиты, база не
        // открывается. Разбираются они по-разному, поэтому причина обязана быть
        // видна. Отчёт server21 (2026-12-18) показывал только общую фразу.
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 0,
            phase = PushPhase.FAILED,
            lastRegisterAtMs = 1_700_000_000_000L,
            signalsReceived = 0,
            signalsRejected = 0,
            lastSignalAtMs = 0L,
            wakeAttempts = 0,
            lastWake = PushWakeOutcome.NONE,
            lastWakeAtMs = 0L,
            registrationReason = PushRegisterReason.STORAGE_UNAVAILABLE,
            storageReason = "keystore",
            inboxPending = "0",
            endpointReachable = true,
            lastError = "-",
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        assertTrue(report.contains("причина=storage_unavailable"))
        assertTrue(report.contains("причина_хранилища=keystore (ключ защиты недоступен или отозван)"))
        // Ни пути файла, ни текста исключения в отчёт не уезжают.
        assertFalse(report.contains(".sqlite"))
    }

    @Test fun aStorageReasonFromAnOldFailureDoesNotAccompanyALaterSuccess() {
        // Код писался один раз на отказе, а `причина` перезаписывается каждым
        // проходом. Старый код не должен всплывать рядом с уже удачной
        // регистрацией: это снова читалось бы как текущая поломка.
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 1,
            phase = PushPhase.REGISTERED,
            lastRegisterAtMs = 1_700_000_000_000L,
            signalsReceived = 0,
            signalsRejected = 0,
            lastSignalAtMs = 0L,
            wakeAttempts = 0,
            lastWake = PushWakeOutcome.NONE,
            lastWakeAtMs = 0L,
            registrationReason = PushRegisterReason.REGISTERED,
            storageReason = "sqlite_full",
            inboxPending = "0",
            endpointReachable = true,
            lastError = "-",
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        assertFalse(report.contains("причина_хранилища="))
    }

    @Test fun everyStorageReasonCodeHasAHumanPhrase() {
        // Новая причина обязана получить фразу: иначе в отчёте появится код без
        // пояснения, то есть тот же пустой отчёт, только длиннее.
        for (code in listOf(
            "sqlite_full", "sqlite_locked", "sqlite_cant_open", "sqlite_io", "sqlite",
            "keystore", "cipher", "io", "state", "storage",
        )) {
            assertFalse(storageReasonView(code).isBlank())
            assertNotEquals("причина не записана", storageReasonView(code))
        }
        assertEquals("причина не записана", storageReasonView("something_new"))
    }

    @Test fun aLiveEngineNudgeIsReportedSeparatelyFromTheWorker() {
        // Сигнал, нашедший живой процесс, обязан быть виден: «разбудили на
        // месте» и «ушли в фоновую задачу» — разные ответы на вопрос владельца.
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 1,
            phase = PushPhase.REGISTERED,
            lastRegisterAtMs = 1_700_000_000_000L,
            signalsReceived = 3,
            signalsRejected = 0,
            lastSignalAtMs = 1_700_000_500_000L,
            wakeAttempts = 0,
            lastWake = PushWakeOutcome.NONE,
            lastWakeAtMs = 0L,
            inProcessWakeAtMs = 1_700_000_500_000L,
            workerWakeAtMs = 0L,
            inboxPending = "0",
            endpointReachable = true,
            lastError = "-",
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        assertTrue(report.contains("разбудили_на_месте=да"))
        // Фоновая задача не ставилась — строки о ней быть не должно.
        assertFalse(report.contains("фоновая_задача_пробуждения="))
    }

    @Test fun aFullOwnQueueWithoutAcknowledgmentsReportsObservedFacts() {
        // Владелец 2026-11-14: очередь стоит на пределе двое суток, и по отчёту
        // нельзя было понять, разгружается она или застряла.
        val stalled = facts(
            relayQueueOwn = 1000,
            relayQueueOwnLimit = 1000,
            relayQueueOwnDrained = 0,
        )
        val report = DiagnosticsReport.render(stalled, emptyList(), emptyList())
        assertTrue(report.contains("снято по подтверждению=0"))
        assertTrue(report.contains("в сводке очередь на пределе, снятий по ACK не зафиксировано"))

        val moving = facts(relayQueueOwn = 1000, relayQueueOwnLimit = 1000, relayQueueOwnDrained = 7)
        val live = DiagnosticsReport.render(moving, emptyList(), emptyList())
        assertTrue(live.contains("снято по подтверждению=7"))
        assertFalse(live.contains("в сводке очередь на пределе, снятий по ACK не зафиксировано"))
    }

    @Test fun theQueueDrainFieldIsParsedOnlyFromTheCoresOwnSummary() {
        assertEquals(5L, com.vladimir.messenger.data.diagnostics.relayQueueOwnDrained(
            listOf("Relay-очередь: своих=1000 сигналов=37 чужих=3497 снято-по-ACK=5 предел-своих=1000"),
        ))
        // Строка без сводки очереди ничего не придумывает.
        assertNull(com.vladimir.messenger.data.diagnostics.relayQueueOwnDrained(
            listOf("MQTT: delivery ACK received for [id]"),
        ))
    }

    @Test fun pushSectionSaysSoWhenItWasNotCollected() {
        val report = DiagnosticsReport.render(facts(), emptyList(), emptyList())
        assertTrue(report.contains("[push]"))
        assertTrue(report.contains("нет данных"))
    }

    @Test fun operationalMetricsAndSafeKeyReasonsReachReport() {
        val state = OperationalSnapshot(counters = mapOf(OperationalCounter.STORY_PACKET_DEFERRED to 3L))
        val report = DiagnosticsReport.render(facts().copy(operationalHealth = state,
            signingModeReason = KeyModeReason.MISSING_WRAP_KEY), emptyList(), emptyList())
        assertTrue(report.contains("[операционные метрики]"))
        assertTrue(report.contains("story_packet_deferred=3"))
        assertTrue(report.contains("signing_mode_reason=missing_wrap_key"))
    }

    @Test fun presenceSectionCountsObservationsAndNamesEveryDiscardReason() {
        val report = DiagnosticsReport.render(
            facts(
                liveDirectSwarmPeers = 0,
                counters = mapOf(
                    PresenceReportStrings.PRESENCE_OBSERVED to 12L,
                    PresenceReportStrings.PRESENCE_BECAME_ONLINE to 2L,
                    PresenceReportStrings.PRESENCE_DISCARDED_STALE to 5L,
                    PresenceReportStrings.PRESENCE_DISCARDED_CLOCK_SKEW to 1L,
                    PresenceReportStrings.PRESENCE_RETIRED_EXPIRED to 4L,
                    PresenceReportStrings.PRESENCE_LOST to 1L,
                ),
            ).copy(connectedPeers = 3L),
            emptyList(),
            emptyList(),
        )
        assertTrue(report.contains("[присутствие]"))
        assertTrue(report.contains("режим маяка: обычный (известных соседей 3, широкий с 50)"))
        assertTrue(report.contains("· подтверждённых прямых соседей 0"))
        assertTrue(report.contains("наблюдений принято: 12 (впервые вышли в сеть: 2)"))
        assertTrue(
            report.contains(
                "отброшено: 6 (без времени 0, устаревших 5, время впереди 1," +
                    " повторов потерянного 0, предел списка 0)",
            ),
        )
        assertTrue(report.contains("снято: молчанием свыше 200 с — 4, явным «пропал» — 1"))
        // Счётчики присутствия живут в своём разделе и не печатаются второй
        // раз сырым видом в [сессия].
        assertFalse(report.contains("presence_observed="))
        assertFalse(report.contains("presence_discarded_stale="))
    }

    @Test fun presenceSectionShowsHowManyPeersAreOnlineRightNow() {
        // Владелец 2026-11-17: «не показывает, что друзья на связи», хотя
        // сообщение дошло. Накопленный счётчик наблюдений этого не объясняет —
        // нужен текущий итог и возраст последней уборки.
        val now = 1_700_000_000_000L
        val report = DiagnosticsReport.render(
            facts(
                counters = mapOf(
                    PresenceReportStrings.PRESENCE_ONLINE_NOW to 2L,
                    PresenceReportStrings.PRESENCE_TRACKED_PEERS to 5L,
                    PresenceReportStrings.PRESENCE_LAST_SWEEP_AT_MS to now - 12_000L,
                ),
            ).copy(createdAtMs = now),
            emptyList(),
            emptyList(),
        )
        assertTrue(report.contains("сейчас «в сети»: 2 из 5 отслеживаемых · уборка 12 с назад"))
        assertTrue(report.contains("(каждые 60 с, порог 200 с)"))
        // Стрелки тоже не печатаются в [сессия] сырым видом.
        assertFalse(report.contains("presence_online_now="))
    }

    @Test fun presenceSectionHidesDirectPeersWhenTheCoreNeverSignedThem() {
        val report = DiagnosticsReport.render(
            facts(liveDirectSwarmPeers = null, counters = emptyMap()).copy(connectedPeers = 120L),
            emptyList(),
            emptyList(),
        )
        assertTrue(report.contains("режим маяка: широкий (известных соседей 120, широкий с 50)"))
        // Ядро не присылало подписанных соседей — строка молчит, а не выдумывает ноль.
        assertFalse(report.contains("· подтверждённых прямых соседей"))
        assertFalse(report.contains("null"))
    }

    @Test fun anAskedForEpochIsNotTheSameAsNeverWritten() {
        // Владелец 2026-11-18: server67 не будился, и отчёт говорил только
        // «эпох собеседников=0». Этого мало: «собеседник ещё не писал» чинится
        // перепиской, а «эпоху просили, ответа нет» — обновлением того телефона.
        // Третий случай — у пары нет строки чата, и обычный путь ядра (тот, что
        // переживает заморозку) недоступен.
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 8,
            phase = PushPhase.REGISTERED,
            lastRegisterAtMs = 1_699_998_800_000L,
            signalsReceived = 2,
            signalsRejected = 0,
            lastSignalAtMs = 1_699_999_000_000L,
            wakeAttempts = 3066,
            lastWake = PushWakeOutcome.NO_PEER_EPOCH,
            lastWakeAtMs = 1_699_998_900_000L,
            lastWakeDetail = "epoch_missing_requested",
            peerEpochs = 0,
            endpointReachable = true,
            endpointCheckedAtMs = 1_699_999_000_000L,
            epochOfferNoChat = 4,
            epochRequests = 2,
            lastEpochRequestAtMs = 1_699_998_000_000L,
            inboxPending = "?",
            lastError = "-",
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        assertTrue(report.contains("собеседник не ответил"))
        assertTrue(report.contains("просьб_об_эпохе=2"))
        assertTrue(report.contains("не_ушла_без_чата=4"))
    }

    @Test fun aHeldEpochRequestIsVisibleNextToTheSentOne() {
        // Отчёт владельца на v11.74.560: «просьб_об_эпохе=421» при семи
        // собеседниках, которые эпоху присылали. Одно число не отвечает, работал
        // ли ограничитель или просьбы просто перестали отправляться: рядом нужно
        // видеть, сколько попыток он погасил на месте.
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 8,
            phase = PushPhase.REGISTERED,
            lastRegisterAtMs = 1_699_998_800_000L,
            signalsReceived = 2,
            signalsRejected = 0,
            lastSignalAtMs = 1_699_999_000_000L,
            wakeAttempts = 2314,
            lastWake = PushWakeOutcome.NO_PEER_EPOCH,
            lastWakeAtMs = 1_699_998_900_000L,
            peerEpochs = 7,
            epochRequests = 3,
            epochRequestsThrottled = 41,
            lastEpochRequestAtMs = 1_699_998_000_000L,
            inboxPending = "?",
            endpointReachable = true,
            lastError = "-",
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        assertTrue(report.contains("просьб_об_эпохе=3"))
        assertTrue(report.contains("придержано ограничителем=41"))
    }

    @Test fun aRepeatedEpochIsNotANewExchange() {
        // Отчёт 536: «эпоха_чужая: принято=105» при пяти собеседниках. Считать
        // повтор принятием значит показывать сотню обменов, которых не было, и
        // прятать настоящий диагноз — собеседник жив, но нового адреса у него нет.
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 8,
            phase = PushPhase.REGISTERED,
            lastRegisterAtMs = 1_699_998_800_000L,
            signalsReceived = 10,
            signalsRejected = 0,
            lastSignalAtMs = 1_699_999_000_000L,
            wakeAttempts = 3443,
            lastWake = PushWakeOutcome.NO_PEER_EPOCH,
            lastWakeAtMs = 1_699_998_900_000L,
            peerEpochs = 5,
            endpointReachable = true,
            endpointCheckedAtMs = 1_699_999_000_000L,
            epochImportApplied = 5,
            epochImportDuplicate = 100,
            epochImportRejected = 0,
            inboxPending = "?",
            lastError = "-",
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        assertTrue(report.contains("принято=5"))
        assertTrue(report.contains("повтор=100"))
        assertTrue(report.contains("та же эпоха, что уже сохранена"))
    }

    @Test fun groupAndChannelPushWakesAreReportedWithoutIds() {
        val snapshot = PushSnapshot(
            gateOpen = true,
            receiveEnabled = true,
            tokenRecorded = true,
            endpointConfigured = true,
            registeredRoutes = 12,
            phase = PushPhase.REGISTERED,
            lastRegisterAtMs = 1_699_998_800_000L,
            signalsReceived = 3,
            signalsRejected = 0,
            lastSignalAtMs = 1_699_999_000_000L,
            wakeAttempts = 7,
            lastWake = PushWakeOutcome.ACCEPTED,
            lastWakeAtMs = 1_699_998_900_000L,
            peerEpochs = 9,
            endpointReachable = true,
            endpointCheckedAtMs = 1_699_999_000_000L,
            inboxPending = "0",
            lastError = "-",
            groupWakeAttempts = 5,
            groupWakeAccepted = 4,
        )
        val report = DiagnosticsReport.render(facts().copy(push = snapshot), emptyList(), emptyList())
        assertTrue(report.contains("пробуждения_групп=5 · принято=4"))
    }

}
