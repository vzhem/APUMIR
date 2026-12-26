#!/usr/bin/env python3
"""Прямой канал в локальной сети ищется ОДНОВРЕМЕННО с сигналом через брокеры.

Владелец 2026-12-25: «Мы можем сделать так чтобы телефоны общались между собой
без внешних серверов или хотя бы довести до такого минимального соединения с
внешними ресурсами чтобы телефоны максимально стабильно работали сами».

Раньше `FileTransferRouter` искал канал по очереди: сначала сигнал через
внешние брокеры (`awaitChannel` -> `lan-seek`), и только после его неудачи —
поиск соседа сканированием своей подсети (`discoverPeer`). Два телефона в одной
Wi-Fi сети с работающим интернетом ВСЕГДА шли через Cloudflare и публичные
брокеры, хотя могли соединиться напрямую. Контракт держит параллельный запуск.
"""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ROUTER = ROOT / "android-app/app/src/main/java/com/vladimir/messenger/data/file/FileTransferRouter.kt"
RACE = ROOT / "android-app/app/src/main/java/com/vladimir/messenger/data/file/LanChannelRace.kt"
TEST = ROOT / "android-app/app/src/test/java/com/vladimir/messenger/data/file/LanChannelRaceTest.kt"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


class LanDirectChannelContractTest(unittest.TestCase):
    def test_both_channel_discovery_paths_run_in_parallel(self):
        race = read(RACE)
        # Оба пути обязаны быть запущены до ожидания любого из них.
        self.assertIn("val signalJob = async {", race)
        self.assertIn("val localJob = async { lan.discoverPeer(recipientId) }", race)
        self.assertIn("awaitFirstChannelSuccess(signalJob, localJob)", race)
        # Победивший путь отменяет проигравшего, а неудача одного не отменяет второй.
        self.assertIn("second.cancel()", race)
        self.assertIn("first.cancel()", race)
        self.assertIn("return second.await()", race)
        self.assertIn("return first.await()", race)

    def test_router_does_not_go_back_to_the_sequential_order(self):
        router = read(ROUTER)
        self.assertIn("establishLanChannel(lan, recipientId)", router)
        # Прежний последовательный порядок не должен вернуться: `||` после
        # `awaitChannel` означал бы «сначала брокеры, локальная сеть — в самом
        # конце», то есть вечную зависимость от внешних серверов.
        self.assertNotIn("val viaSignal = lan.awaitChannel", router)
        self.assertNotIn("val established = viaSignal || lan.discoverPeer", router)

    def test_router_stays_inside_its_size_ceiling(self):
        # FileTransferRouter — god-файл с потолком размера: новая логика живёт
        # рядом, в LanChannelRace.kt, а не внутри него.
        router_lines = read(ROUTER).count("\n") + 1
        self.assertLessEqual(router_lines, 1811, "god-файл нельзя раздувать")
        self.assertGreater(len(read(RACE).splitlines()), 10)

    def test_parallel_search_is_covered_by_jvm_tests(self):
        tests = read(TEST)
        for name in (
            "localSuccessCancelsTheSlowMeshSignal",
            "meshSignalStillWinsWhenThePeerIsNotLocal",
            "bothPathsFailingIsReportedAsNoChannel",
            "aFailureOfOnePathDoesNotCancelTheOther",
        ):
            self.assertIn(f"fun {name}()", tests)

    def test_subnet_scan_is_skipped_for_peers_that_are_never_local(self):
        """Скан всей /24 больше не идёт на собеседника, которого нет в нашей сети.

        Отчёт владельца 2026-12-25: `op=file_pump max_ms=4260` и `файлы=8945 мс
        (19 раз)` за шесть минут — 254 подключения по 300 мс раз в минуту на
        собеседника в мобильной сети.
        """
        local_peers = read(
            ROOT / "android-app/app/src/main/java/com/vladimir/messenger/data/file/LanLocalPeers.kt"
        )
        self.assertIn("fun shouldScanLocalNetwork(", local_peers)
        # Выключаем ТОЛЬКО при прямом свидетельстве «бывает лишь через интернет».
        self.assertIn("return !remoteSeenAt.containsKey(peerId)", local_peers)
        lan = read(ROOT / "android-app/app/src/main/java/com/vladimir/messenger/data/file/LanDirectChannel.kt")
        self.assertIn("LanLocalPeers.shouldScanLocalNetwork(", lan)
        # Признак приходит из ядра: mDNS и прямые соединения дают is_local = true.
        service = read(ROOT / "android-app/app/src/main/java/com/vladimir/messenger/service/CoreServerService.kt")
        self.assertIn("event.isLocal == true", service)
        presence = read(ROOT / "android-app/app/src/main/java/com/vladimir/messenger/service/PresenceRecovery.kt")
        self.assertIn("isLocal: Boolean = false", presence)
        tests = read(
            ROOT / "android-app/app/src/test/java/com/vladimir/messenger/data/file/LanLocalPeersTest.kt"
        )
        for name in (
            "unknownPeerIsStillScannedSoNobodyIsLost",
            "peerSeenOnlyViaBrokerIsNotWorthScanningFor",
            "localSightingWinsOverRemoteOne",
            "comingToOurWifiReopensTheScan",
            "staleLocalSightingExpiresInsteadOfBlockingForever",
        ):
            self.assertIn(f"fun {name}()", tests)

    def test_contract_is_wired_into_release_build(self):
        workflow = read(ROOT / ".github/workflows/build-release.yml")
        self.assertIn("python3 scripts/ci/check-lan-direct.py", workflow)


if __name__ == "__main__":
    unittest.main(verbosity=2)
