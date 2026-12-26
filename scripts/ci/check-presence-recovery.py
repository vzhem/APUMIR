#!/usr/bin/env python3
"""Source wiring guards for identity, presence and process-local wake recovery.

The behavioral tests run on the actual Kotlin/Rust implementations. These
checks catch integration regressions; they do not replace two-phone testing.
"""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / "android-app/app/src/main/java/com/vladimir/messenger"
RUST = ROOT / "rust-core/src"


def read(root, name):
    return (root / name).read_text(encoding="utf-8")


def section(text, start, end):
    return text[text.index(start):text.index(end, text.index(start))]


class PresenceWiring(unittest.TestCase):
    def test_original_observation_time_reaches_the_contact_and_rating(self):
        service = read(APP, "service/CoreServerService.kt")
        handler = section(service, '"peer_discovered" ->', '"peer_lost" ->')
        # Четвёртым доводом идёт признак «видели в нашей локальной сети»: по
        # нему `LanLocalPeers` решает, сканировать ли подсеть в поисках
        # собеседника для прямой передачи файла (отчёт владельца 2026-12-25:
        # `op=file_pump max_ms=4260` от 254 пустых подключений).
        self.assertIn("presence.observe(peerId, existing?.id, event.timestamp, event.isLocal == true)", handler)
        self.assertIn("nowMs = observation.seenAtMs", handler)
        self.assertIn("presence.start(serviceScope)", service)
        ffi = read(RUST, "lib.rs")
        self.assertIn("ffi.timestamp = Some(observed_at_ms)", ffi)
        dao = read(APP, "data/local/dao/ContactDao.kt")
        self.assertIn("seenAtMs > COALESCE(lastSeenAtMs, 0)", dao)
        kotlin = read(APP, "service/PresenceRecovery.kt")
        self.assertIn("isLocal: Boolean = false", kotlin)
        self.assertIn("LanLocalPeers.noteLocal(peerId, localNow)", kotlin)
        self.assertIn("LanLocalPeers.noteRemote(peerId, localNow)", kotlin)
        kotlin = read(APP, "service/PresenceRecovery.kt")
        rust = read(RUST, "network/presence_scope.rs")
        self.assertIn("const val TTL_MS = 200_000L", kotlin)
        self.assertIn("pub const LIVE_PRESENCE_TTL_MS: i64 = 200_000", rust)
        self.assertIn("const val MAX_CLOCK_SKEW_MS = 60_000L", kotlin)
        self.assertIn("pub const MAX_FUTURE_SKEW_MS: i64 = 60_000", rust)

    def test_every_discard_reason_and_retirement_is_counted_and_reachable(self):
        """Отказ наблюдателя без причины — это молчаливый сбой.

        Каждая дорожка в `PresenceRecovery` обязана звать счётчик из
        `PresenceReportStrings`, иначе в отчёте приходит ноль наблюдений и
        «ошибок 0» на телефоне, который соседей не видит.
        """
        kotlin = read(APP, "service/PresenceRecovery.kt")
        for marker in (
            "TransferDiagnostics.count(PresenceReportStrings.PRESENCE_DISCARDED_NO_TIMESTAMP)",
            "TransferDiagnostics.count(PresenceReportStrings.PRESENCE_DISCARDED_STALE)",
            "TransferDiagnostics.count(PresenceReportStrings.PRESENCE_DISCARDED_CLOCK_SKEW)",
            "TransferDiagnostics.count(PresenceReportStrings.PRESENCE_DISCARDED_DUPLICATE)",
            "TransferDiagnostics.count(PresenceReportStrings.PRESENCE_DISCARDED_LIMIT)",
            "TransferDiagnostics.count(PresenceReportStrings.PRESENCE_OBSERVED)",
            "TransferDiagnostics.count(PresenceReportStrings.PRESENCE_BECAME_ONLINE)",
            "TransferDiagnostics.count(PresenceReportStrings.PRESENCE_RETIRED_EXPIRED)",
            "TransferDiagnostics.count(PresenceReportStrings.PRESENCE_LOST)",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, kotlin)
        strings = read(APP, "data/diagnostics/PresenceReportStrings.kt")
        # Счётчики присутствия исключаются из [сессия]: иначе одно число
        # печатается дважды и выглядит как два разных факта.
        report = read(APP, "data/diagnostics/DiagnosticsReport.kt")
        self.assertIn("it.key !in PresenceReportStrings.counterKeys", report)
        declared = re.findall(r'const val (PRESENCE_[A-Z_]+) = "([a-z_]+)"', strings)
        listed = strings.split("val counterKeys", 1)[1].split(")", 1)[0]
        self.assertGreaterEqual(len(declared), 9, "every discard reason needs its own key")
        for name, key in declared:
            # counterKeys перечисляет имена констант: забыть одну — значит
            # печатать одно число дважды в [сессия].
            with self.subTest(counter=name):
                self.assertIn(name, listed, "key declared but missing from counterKeys")

    def test_gossip_invite_and_old_broker_cache_are_not_online(self):
        core = read(RUST, "engine/core.rs")
        invite = section(core, "pub fn connect_via_invite", "fn replay_file_session_ingress")
        self.assertNotIn("CoreEvent::PeerDiscovered", invite)
        gossip = section(core, 'evt.topic.starts_with("p2pm2/gossip/broadcast")',
                         'evt.topic.starts_with("p2pm2/msg/")')
        self.assertNotIn("CoreEvent::PeerDiscovered", gossip)
        observe = read(RUST, "network/presence_observation.rs")
        self.assertIn("if !live { return PresenceOutcome::Candidate; }", observe)
        self.assertIn("remember_locked(&mut map, book", observe)

    def test_a_message_that_arrived_over_a_live_path_marks_the_sender_online(self):
        """Владелец 2026-11-17: «не показывает, что друзья на связи», хотя
        сообщение от них дошло.

        Presence-кадр приходит раз в минуту и живёт 200 с: если он задержался
        или ушёл раньше, интерфейс показывал «не в сети» при дошедшем
        сообщении. Живой кадр (прямое соединение или публикация в нашу тему
        прямо сейчас) — достаточное свидетельство.

        Обратная сторона не менее важна: копия из чужой пересылки или из
        кастодии может быть часами старой, и пометить по ней отправителя «в
        сети» значило бы показать выключенный телефон онлайн.
        """
        observe = read(RUST, "network/presence_observation.rs")
        self.assertIn("pub fn note_live_sender(", observe)
        self.assertIn("network.observe_peer_at(peer_id, &name, now_ms)", observe)
        core = read(RUST, "engine/core.rs")
        # Прямой кадр: сообщение дошло по живому соединению.
        direct = section(core, "fn handle_direct_frame", "async fn run_mdns_discovery")
        self.assertIn("presence_observation::note_live_sender(", direct)
        # Публикация в нашу тему в брокере — тоже живьём.
        mqtt = section(core, 'evt.topic.starts_with("p2pm2/msg/")', "if cadence.take_presence(")
        self.assertIn("presence_observation::note_live_sender(", mqtt)
        # Отложенные пути присутствие не выдают: копия из меша могла пролежать
        # часы, и «в сети» по ней показывал бы выключенный телефон онлайн.
        relay_delivery = core.split("super::mesh_delivery::Admission::Dispatch => {", 1)[1] \
            .split("super::mesh_delivery::Admission::Suppress", 1)[0]
        self.assertNotIn("note_live_sender", relay_delivery)
        custody = section(core, "if payload.starts_with(CUSTODY_DELIVER_PREFIX.as_bytes())",
                          "if payload.starts_with(CUSTODY_DROP_PREFIX.as_bytes())")
        self.assertNotIn("note_live_sender", custody)

        # Текущее состояние видно в отчёте: сколько соседей телефон считает
        # в сети прямо сейчас, а не только накопленные счётчики.
        strings = read(APP, "data/diagnostics/PresenceReportStrings.kt")
        for marker in ('PRESENCE_ONLINE_NOW = "presence_online_now"',
                       'PRESENCE_TRACKED_PEERS = "presence_tracked_peers"',
                       'PRESENCE_LAST_SWEEP_AT_MS = "presence_last_sweep_at_ms"'):
            self.assertIn(marker, strings)
        recovery = read(APP, "service/PresenceRecovery.kt")
        self.assertIn("TransferDiagnostics.gauge(PresenceReportStrings.PRESENCE_ONLINE_NOW", recovery)
        self.assertIn("TransferDiagnostics.gauge(PresenceReportStrings.PRESENCE_LAST_SWEEP_AT_MS, now)", recovery)
        self.assertIn("presence_online_now", read(APP, "data/diagnostics/TransferDiagnostics.kt") + strings)

    def test_audience_tracks_fingerprints_and_failed_seed_retries(self):
        service = read(APP, "service/CoreServerService.kt")
        self.assertIn("PresenceAudienceObserver.start(", service)
        self.assertIn("RustBridge.setPresenceAudienceOrThrow(ids)", service)
        observer = read(APP, "service/PresenceAudienceObserver.kt")
        for marker in ("it.id to it.fingerprint", "distinctUntilChanged()", "collectLatest", "delay(retryMs)"):
            self.assertIn(marker, observer)
        directory = read(APP, "data/swarm/SwarmPeerDirectory.kt")
        self.assertIn('contact.fingerprint.takeIf { it.startsWith("pk_") }', directory)
        bridge = read(APP, "data/RustBridge.kt")
        setter = section(bridge, "internal fun setPresenceAudienceOrThrow", "fun importAddressBookJson")
        self.assertIn("checkNotNull(engine)", setter)
        self.assertNotIn("ids.isEmpty()", setter)

    def test_sidecar_and_engine_start_share_a_guard_and_preserve_saved_route(self):
        bridge = read(APP, "data/RustBridge.kt")
        startup = section(bridge, "private fun initializeLocked(", "fun shutdown()")
        self.assertIn("publicationLock = IdentitySigningKeyStore", bridge)
        for marker in ("engineSlot.startNew(", "matchesInstalledRoute(existingPublicKey)",
                       "matchesRunning(existingPublicKey, actual)"):
            self.assertIn(marker, startup)
        slot = read(APP, "data/CoreEngineSlot.kt")
        self.assertLess(slot.index("synchronized(publicationLock)"), slot.index("!allow()"))
        self.assertLess(slot.index("!allow()"), slot.index("starting = true"))
        signing = read(APP, "data/security/IdentitySigningKeyStore.kt")
        install = section(signing, "fun installIntoCore(", "fun existingVerifiedBinding(")
        self.assertIn("RustBridge.signingRouteCompatible(legacyRoutingNodeId)", install)
        self.assertIn("installedRoutingId = legacyRoutingNodeId", install)
        self.assertRegex(signing, r"@Synchronized\s+fun installIntoCore\(")
        service = read(APP, "service/CoreServerService.kt")
        worker = read(APP, "worker/RelayWakeWorker.kt")
        self.assertIn("ExistingRoutingIdentity.resolve(", service)
        self.assertIn("ExistingRoutingIdentity.resolve(", worker)
        self.assertIn('.putString("existing_private_key", existingPrivKey)', service)

    def test_same_name_merges_require_pairwise_proof_and_a_history_destination(self):
        contacts = read(APP, "data/repository/ContactRepository.kt")
        merge = section(contacts, "private suspend fun mergeDuplicateContacts()", "// ── р234:")
        self.assertIn("VerifiedContactGroups.partition", merge)
        self.assertIn(".areSameVerifiedDevice(appContext, a, b)", merge)
        self.assertIn("if (!destinationReady) continue", merge)
        self.assertLess(merge.index("chatRepository.absorbChatOf"), merge.index("contactDao.deleteContact"))
        self.assertNotIn("chatRepository.deleteChatsOf(dup.id)", merge)
        nickname = read(APP, "data/repository/NicknameIdentity.kt")
        migration = section(nickname, "// Without an existing destination contact", "\n    }\n}")
        self.assertIn("if (contact != null)", migration)
        self.assertIn("filter { it != contact.id }", migration)
        self.assertLess(migration.index("chatRepository.getOrCreateChat"), migration.index("chatRepository.absorbChatOf"))
        self.assertLess(migration.index("chatRepository.absorbChatOf"), migration.index("contactRepository.deleteContact"))
        chats = read(APP, "data/repository/ChatRepository.kt")
        absorb = section(chats, "suspend fun absorbChatOf(", "/** Удалить чат")
        self.assertIn("checkNotNull(chatDao.getChatByContactId(newContactId))", absorb)
        service = read(APP, "service/CoreServerService.kt")
        self.assertIn("error != null && contactRepository.getContactByFingerprint(peerId) == null", service)
        device = read(APP, "data/security/DeviceIdentityCoordinator.kt")
        self.assertIn("error != null && contactRepository.getContactByFingerprint(newOwnerId) == null", device)
        self.assertIn("seenReplacements.remove(dedupKey)", device)

    def test_wake_uses_process_liveness_not_old_history(self):
        keep = read(APP, "service/EmergencyKeepAlive.kt")
        worker = read(APP, "worker/ServiceWatchdogWorker.kt")
        self.assertIn("DeliveryAssurance.currentProcessLastAliveMs()", keep)
        self.assertIn("DeliveryAssurance.currentProcessLastAliveMs()", worker)
        self.assertNotIn("shouldWakeNow(status.conditions, status.lastAliveMs", keep + worker)
        stopped = section(keep, "fun onServiceStopped", "fun onTaskRemoved")
        self.assertIn("if (!DeliveryAssurance.serviceStopped(owner))", stopped)
        self.assertIn("DeliveryWakePolicy.afterRefusal(", stopped)
        receiver = section(keep, "class EmergencyKeepAliveReceiver", "object EmergencyKeepAlive")
        self.assertNotIn("invalidateLastAlive()", receiver)

    def test_network_monitor_uses_default_network_and_serialized_actions(self):
        monitor = read(APP, "service/NetworkMonitor.kt")
        self.assertIn("registerDefaultNetworkCallback(networkCallback)", monitor)
        self.assertNotIn("registerNetworkCallback(request", monitor)
        self.assertIn("DefaultNetworkState<Network>()", monitor)
        self.assertIn("DefaultNetworkActions(callbackScope", monitor)
        self.assertIn("currentCoroutineContext().ensureActive()", monitor)
        self.assertIn("actions.stop()", monitor)
        worker = read(APP, "service/DefaultNetworkActions.kt")
        self.assertIn("Channel.CONFLATED", worker)
        self.assertIn("for (signal in wake)", worker)
        self.assertIn("pending.also { pending = null }", worker)
        self.assertIn("recordFailure(error)", worker)
        self.assertIn("DefaultNetworkState.Action.POLICY", monitor)
        manifest = read(ROOT / "android-app/app/src/main", "AndroidManifest.xml")
        self.assertNotIn(".service.NetworkChangeReceiver", manifest)

    def test_foreground_hint_is_bounded_and_non_destructive(self):
        activity = read(APP, "MainActivity.kt")
        recovery = read(APP, "service/ForegroundRecovery.kt")
        self.assertIn("ForegroundRecovery.onBackground()", activity)
        self.assertIn("ForegroundRecovery.onForeground(lifecycleScope)", activity)
        self.assertIn("SystemClock.elapsedRealtime()", recovery)
        self.assertIn("minimumBackgroundMs: Long = 60_000L", recovery)
        self.assertIn("Dispatchers.IO", recovery)
        self.assertIn("RustBridge.onForegroundRecovery()", recovery)
        self.assertNotIn("onNetworkAvailable", recovery)
        native = read(RUST, "engine/foreground_recovery.rs")
        self.assertIn("AnnounceAfterIdle", native)
        self.assertIn("allow_resume_beacon", native)
        self.assertNotIn("network_changed()", native)
        core = read(RUST, "engine/core.rs")
        self.assertIn("if resume { None } else", core)
        self.assertIn("boolean on_foreground_recovery();", read(RUST, "lib.udl"))
        broker = read(RUST, "engine/broker_settings.rs")
        self.assertIn("if changed {", broker)
        self.assertIn("notify_changed();", broker)
        self.assertIn("eq_ignore_ascii_case", broker)
        self.assertIn("self.set_own_broker_with(text", core)
        multicast = read(APP, "service/CoreMulticastLock.kt")
        self.assertIn("DeliveryCadence.foregroundChanges.collect", multicast)
        self.assertIn("if (closed) return", multicast)
        self.assertIn("closed = true", multicast)

    def test_dispatch_is_separate_bounded_and_mdns_round_is_not_persistent(self):
        dispatch = read(RUST, "network/presence_dispatch.rs")
        for marker in ("fn spawn_periodic(", "MAX_OWN_PER_ROUND", "PARALLEL_SENDS: usize = 4",
                       "struct BatchGuard", "tokio::time::timeout"):
            self.assertIn(marker, dispatch)
        core = read(RUST, "engine/core.rs")
        self.assertIn("PresenceDispatcher::spawn_periodic(", core)
        mdns = read(RUST, "network/mdns.rs")
        discover = section(mdns, "pub async fn discover(", "pub async fn unpublish(")
        self.assertIn("DiscoveryRound::default()", discover)
        self.assertIn("Ok(discovered.finish())", discover)
        self.assertNotIn("self.discovered", discover)


if __name__ == "__main__":
    unittest.main(verbosity=2)
