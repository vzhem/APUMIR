#!/usr/bin/env python3
"""Лимит Cloudflare: приложение не должно есть запросы впустую (задача 37).

Владелец 2026-12-25 прислал письмо Cloudflare «Your account has reached 90% of
its daily requests limit for Workers and/or Pages Functions» и попросил:
«Проверь логи и посмотри не остались ли у нас места где зацикливаются запросы
или идут лишним… нужно проверить вдруг где-то ещё есть кто ест запросы в пустую
и делают большие очереди ненужные».

Разбор показал три места, где запросы уходили впустую. Контракт держит их
закрытыми:
  1) телефон без режима «Я сервер» подписывался на `p2pm2/#` и получал через
     наш Worker КАЖДУЮ публикацию каждого узла сети, а тут же её выбрасывал;
  2) на просьбу о подписанной identity отвечали ВСЕ узлы сети, а не тот, у
     кого просили, — одна просьба превращалась в N больших кадров;
  3) MQTT KeepAlive 60 с гнал пустые PINGREQ/PINGRESP через Worker.
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "rust-core/src/engine/core.rs"
TRANSPORT = ROOT / "rust-core/src/network/mqtt_transport.rs"
INITIAL = ROOT / "rust-core/src/network/mqtt_initial.rs"
IDENTITY = ROOT / "rust-core/src/network/identity_exchange.rs"
LOCAL_TESTS = ROOT / "rust-core/src/network/mqtt_transport_local_tests.rs"
TRANSPORT_TESTS = ROOT / "rust-core/src/network/mqtt_transport_tests.rs"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


class WorkerQuotaContractTest(unittest.TestCase):
    def test_subscription_is_narrow_unless_this_phone_is_a_server(self):
        transport = read(TRANSPORT)
        self.assertIn("pub(crate) fn subscription_topics(node_id: &str, relay_wildcard: bool)", transport)
        # Узкий набор обязан содержать свои темы и НЕ содержать общий wildcard.
        narrow = transport.split("if relay_wildcard {", 1)[1]
        narrow = narrow.split("}", 1)[1].split("]", 1)[0]
        self.assertIn('format!("p2pm2/msg/{node_id}")', narrow)
        self.assertNotIn('"p2pm2/#"', narrow)
        # Обе точки подписки — и старт, и переподключение — идут через один
        # выбор тем: раньше старт всегда подписывался на `p2pm2/#`.
        self.assertNotIn('"p2pm2/#", QoS::AtLeastOnce', read(INITIAL))
        self.assertIn("self.subscribe_primary_topics().await", read(INITIAL))
        self.assertIn("self.subscribe_primary_topics().await", transport)
        # Переключатель «Я сервер» меняет охват подписки на живой сессии.
        core = read(CORE)
        self.assertIn("set_relay_wildcard_allowed", core)
        self.assertIn("apply_subscription_scope", core)
        # Правила закрыты тестами ядра, и CI их запускает.
        tests = read(TRANSPORT_TESTS)
        self.assertIn("fn scoped_subscription_keeps_own_topics_and_drops_the_wildcard()", tests)
        self.assertIn("fn server_mode_keeps_the_wildcard_subscription()", tests)
        workflow = read(ROOT / ".github/workflows/build-release.yml")
        self.assertIn("mqtt_transport", workflow)

    def test_every_inbound_topic_the_core_parses_is_subscribed(self):
        """Урок v11.74.622: узкая подписка потеряла тему квитанций.

        MQTT сопоставляет темы по уровням, поэтому `p2pm2/msg/<id>` НЕ
        покрывает `p2pm2/msg/<id>/receipt/<hash>`. Проверка берёт все темы,
        которые ядро реально разбирает на входе, и требует, чтобы каждая была
        подписана в узком режиме — либо явно объяснена как «нужна только
        режиму Я сервер».
        """
        core = read(CORE)
        transport = read(TRANSPORT)
        # Что ядро разбирает на входе (префиксы из core.rs).
        inbound = set(re.findall(r'evt\.topic\.starts_with\("(p2pm2/[^"]+)"\)', core))
        inbound |= set(re.findall(r'evt\.topic == "(p2pm2/[^"]+)"', core))
        # Темы, которые подписаны узко: собираем из subscription_topics.
        narrow = transport.split("if relay_wildcard {", 1)[1].split("}", 1)[1].split("]", 1)[0]
        # Осознанно не подписаны в узком режиме: очистка чужих копий нужна
        # только узлам, которые держат чужое, то есть режиму «Я сервер»
        # (там подписка `p2pm2/#`).
        server_only = {"p2pm2/receipt/cleanup/"}
        self.assertTrue(inbound, "не удалось найти входящие темы в core.rs")
        for prefix in sorted(inbound):
            if prefix in server_only:
                continue
            covered = any(
                topic.strip('"').format(node_id="ID").startswith(prefix)
                or prefix.startswith(topic.strip('"').format(node_id="ID").rstrip("+"))
                for topic in re.findall(r'"(p2pm2/[^"]*)"', narrow)
            )
            self.assertTrue(
                covered,
                f"ядро разбирает {prefix}, но узкая подписка её не покрывает: {narrow.strip()}",
            )
        # Отдельно — самая дорогая ошибка: квитанции о доставке. Проверяем не
        # вхождение, а ЗАКРЫТЫЙ список узких тем: любая пропавшая строка роняет
        # проверку, и её нельзя не заметить.
        narrow_topics = set(
            a or b for a, b in re.findall(
                r'"(p2pm2/[^"]*)"|format!\("(p2pm2/[^"]*)"\)', narrow
            )
        )
        expected = {
            "p2pm2/msg/{node_id}",
            "p2pm2/msg/{node_id}/receipt/+",
            "p2pm2/presence/+",
            "p2pm2/gossip/broadcast",
            "p2pm2/pair/+",
            "p2pm2/ping/{node_id}",
        }
        self.assertEqual(
            narrow_topics,
            expected,
            "список узких тем изменился: каждая тема здесь — чья-то доставка, "
            "и пропажа любой из них тихо ломает её (v11.74.622 потерял так квитанции)",
        )

    def test_identity_request_is_answered_only_by_its_addressee(self):
        identity = read(IDENTITY)
        self.assertIn("pub fn request_addressed_to_us(topic: &str, node_id: &str) -> bool", identity)
        # Тема обязана иметь вид p2pm2/msg/<id>, а не просто совпасть с id.
        self.assertIn('match topic.strip_prefix("p2pm2/msg/")', identity)
        self.assertIn("fn identity_request_is_answered_only_in_our_own_topic()", identity)
        core = read(CORE)
        self.assertIn("request_addressed_to_us(", core)
        # Прежнее условие (отвечаем, когда тема ЧУЖАЯ) не должно вернуться.
        self.assertNotIn("let requester = evt.topic.trim_start_matches(\"p2pm2/msg/\");", core)
        # Ответ уходит просившему, а не в тему, где кадр случайно услышали.
        self.assertIn("transport.send_mesh_relay_bulk(&asker, &reply).await", core)

    def test_keepalive_does_not_burn_requests(self):
        transport = read(TRANSPORT)
        self.assertNotIn("set_keep_alive(Duration::from_secs(60))", transport)
        found = [int(m) for m in re.findall(r"set_keep_alive\(Duration::from_secs\((\d+)\)\)", transport)]
        self.assertTrue(found, "keep_alive должен задаваться явно")
        for value in found:
            self.assertGreaterEqual(value, 120, f"keep_alive {value} с слишком частый")

    def test_local_broker_tests_count_connections_not_subscribe_packets(self):
        # Подписок на одно подключение теперь несколько, поэтому тесты,
        # ждущие переподключения, обязаны считать соединения.
        tests = read(LOCAL_TESTS)
        self.assertIn("connections: Arc<AtomicU64>", tests)
        # Счётчик подписок считает соединения, а не пакеты подписки: иначе
        # тест решил бы, что подписались все клиенты, когда второй ещё нет.
        self.assertIn("counted_this_connection", tests)
        self.assertNotIn(".subscriptions.load(Ordering::Acquire) < 2", tests)
        self.assertNotIn(".subscriptions.load(Ordering::Acquire) < 3", tests)

    def test_contract_is_wired_into_release_build(self):
        workflow = read(ROOT / ".github/workflows/build-release.yml")
        self.assertIn("python3 scripts/ci/check-worker-quota.py", workflow)


if __name__ == "__main__":
    unittest.main(verbosity=2)
