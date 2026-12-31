#!/usr/bin/env python3
"""Контракт исправлений сетевых настроек (аудит 2026-12-31, FIX-1..FIX-5).

Что защищаем. Аудит нашёл пять дефектов; проверки держат исправления на
месте, чтобы они не откатились молча:

  1) сброс «Сеть» возвращает ВСЕ сетевые настройки к умолчаниям
     (свой брокер, «только через relay», экономия трафика, IPv6);
  2) голый IPv6-адрес брокера не принимается ни Kotlin, ни ядром —
     `2a00:1fa0::1` не должен превращаться в хост `2a00:1fa0:` и порт 1;
  3) проба брокера снимает скобки `[IPv6]` перед TcpStream::connect;
  4) реестр узлов не даёт подменить чужой public_key (409);
  5) секреты подписи и переподпись — только на релизном теге, не на ветке.

Запуск: python3 scripts/ci/check-network-settings-fixes.py
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "android-app/app/src/main/java/com/vladimir/messenger"
RUST = ROOT / "rust-core/src"
WORKER = ROOT / "tools/worker/p2p_relay_worker.js"
WORKFLOW = ROOT / ".github/workflows/build-release.yml"
WORKFLOW_COPY = ROOT / "scripts/ci/build-release.yml"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def code_only(text: str) -> str:
    """Убрать комментарии: проверяем код, а не пояснения к нему."""
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return "\n".join(re.sub(r"(^|\s)//.*$", "", line) for line in text.splitlines())


def step_header(text: str, name: str) -> str:
    """Строки шага до `run:` — имя, `if:`, `env:`. Комментарии отброшены."""
    start = text.index(f"- name: {name}")
    body = text[start:]
    end = body.index("run:")
    header = body[:end]
    return "\n".join(
        line for line in header.splitlines() if not line.lstrip().startswith("#")
    )


class NetworkSettingsFixesContract(unittest.TestCase):
    # ---- FIX-1 -----------------------------------------------------------
    def test_network_reset_restores_every_network_setting(self):
        reset = code_only(read(JAVA / "data/settings/SettingsResetStore.kt"))
        network = reset[reset.index("fun resetNetwork("):]
        network = network[: network.index("\n    }")]
        self.assertIn("BrokerSettings.set(app, \"\")", network,
                      "сброс должен снимать свой брокер")
        self.assertIn("NetworkPathSettings.setRelayOnly(app, false)", network)
        self.assertIn("NetworkPathSettings.setSaveTraffic(app, false)", network)
        self.assertIn("NetworkPathSettings.setIpv6Enabled(app, true)", network)
        self.assertIn("Ipv6NetworkSettings.setEnabled(context, false)", network)

    def test_reset_texts_mention_what_is_reset(self):
        ru = read(ROOT / "android-app/app/src/main/res/values/strings.xml")
        en = read(ROOT / "android-app/app/src/main/res/values-en/strings.xml")
        self.assertIn("relay", ru.lower())
        self.assertIn("relay", en.lower())
        for text in (ru, en):
            line = next(l for l in text.splitlines() if "settings_reset_details_network" in l)
            self.assertIn("relay", line.lower(),
                          "текст сброса обязан называть путь доставки")

    # ---- FIX-2 -----------------------------------------------------------
    def test_kotlin_rejects_bare_ipv6_and_validates_bracket_content(self):
        src = code_only(read(JAVA / "data/swarm/BrokerSettings.kt"))
        self.assertIn("withoutPath.count { it == ':' } > 1", src)
        self.assertIn("isIpv6Literal", src)
        test = read(ROOT / "android-app/app/src/test/java/com/vladimir/messenger/data/swarm/OwnBrokerAddressTest.kt")
        self.assertIn('normalize("2a00:1fa0::1")', test)
        self.assertIn('normalize("[abc]:1883")', test)

    def test_core_rejects_bare_ipv6_and_keeps_brackets(self):
        src = code_only(read(RUST / "network/multi_broker.rs"))
        parse = src[src.index("pub fn parse_broker_endpoint"):]
        parse = parse[: parse.index("\n}\n")]
        self.assertIn("strip_prefix('[')", parse)
        self.assertIn("Ipv6Addr", parse)
        self.assertIn("split_once(':')", parse)
        self.assertNotIn("rsplit_once", parse,
                         "rsplit_once снова примет 2a00:1fa0::1 за host:port")
        self.assertIn('"2a00:1fa0::1"', src)

    # ---- FIX-3 -----------------------------------------------------------
    def test_probe_strips_brackets_before_connect(self):
        src = code_only(read(RUST / "network/multi_broker.rs"))
        probe = src[src.index("pub async fn probe_broker"):]
        probe = probe[: probe.index("stream.write_all(CONNECT)")]
        self.assertIn("dial_host", probe)
        self.assertNotIn("TcpStream::connect((host, port))", probe)
        self.assertIn("bracketed_ipv6_loopback_probe_succeeds", src)

    # ---- FIX-4 -----------------------------------------------------------
    def test_registry_rejects_foreign_public_key(self):
        worker = read(WORKER)
        reg = worker[worker.index("async function handleRegister"):]
        reg = reg[: reg.index("\n}\n")]
        self.assertIn("public_key mismatch", reg)
        self.assertIn("409", reg)
        self.assertIn("existing.public_key !== public_key", reg)
        test = read(ROOT / "tools/worker/test-mqtt-bridge.mjs")
        self.assertIn("handleRegister(", test)

    # ---- FIX-5 -----------------------------------------------------------
    def test_signing_secrets_only_on_release_tags(self):
        for source in (WORKFLOW, WORKFLOW_COPY):
            text = read(source)
            step = step_header(text, "Re-sign with the rotated release key")
            self.assertIn("github.ref_type == 'tag'", step,
                          f"{source.name}: переподпись без условия по тегу")
            # Шаги ветки закрытой задачи больше не должны висеть на имени ветки.
            for line in text.splitlines():
                if line.lstrip().startswith("#"):
                    continue
                self.assertNotIn("arena/b18267ab-apumir", line,
                                 f"{source.name}: шаг всё ещё привязан к закрытой ветке")
        live = read(WORKFLOW)
        build = step_header(live, "Build Uptodown QA candidate (no publication)")
        self.assertIn("github.ref_type == 'tag'", build)
        # Зашитая версия QA-кандидата ушла: версия берётся из тега.
        start = live.index("- name: Build Uptodown QA candidate (no publication)")
        run_line = live[start:].split("run:", 1)[1].splitlines()[0]
        self.assertNotIn("releaseVersionName", run_line,
                         "версия QA-кандидата снова зашита строкой строкой")


if __name__ == "__main__":
    unittest.main(verbosity=2)
