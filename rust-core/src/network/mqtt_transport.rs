//! # MQTT Transport — децентрализованный bootstrap + presence + relay

use std::collections::VecDeque;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::Arc;
use std::sync::Mutex as StdMutex;
use std::time::{Duration, Instant};

use rumqttc::{AsyncClient, Event, EventLoop, LastWill, MqttOptions, Packet, QoS};
use tokio::sync::{mpsc, oneshot, Mutex, OwnedSemaphorePermit};

#[path = "mqtt_connection.rs"]
mod mqtt_connection;
#[path = "mqtt_initial.rs"]
mod mqtt_initial;
#[path = "mqtt_live.rs"]
mod mqtt_live;
#[path = "mqtt_reconnect.rs"]
mod mqtt_reconnect;
use mqtt_connection::BrokerConnection;

use crate::network::mqtt_backpressure::{await_mqtt_request, MqttRequestError};
use crate::network::multi_broker::{probe_broker, MultiBroker};
#[cfg(feature = "mqtt-dual-broker")]
use crate::network::mqtt_dedup::MqttDuplicateFilter;
#[cfg(feature = "mqtt-dual-broker")]
use crate::network::mqtt_fanout::{
    MqttBrokerId, MqttBrokerSet, MqttFanoutOutcome, RetainedBrokerTargetLedger,
};
#[cfg(feature = "mqtt-dual-broker")]
use crate::network::mqtt_topology::{
    prefer_shared_public, secondary_is_duplicate, secondary_path, SecondaryPath,
};
use crate::network::mqtt_liveness::{
    assess_mqtt_liveness, mqtt_restart_reason, MqttLivenessAssessment, MqttLivenessProbe,
    MqttRestartReason,
};
use crate::network::mqtt_overflow::{
    classify_mqtt_ingress, mqtt_ingress_disposition, should_log_best_effort_drop,
    should_log_bounded_counter, LossIntolerantInbox, MqttIngressDisposition,
    MQTT_LOSS_INTOLERANT_INBOX_CAPACITY, MQTT_LOSS_INTOLERANT_RESERVE,
};

pub const MQTT_BROKERS: &[(&str, u16)] = &[
    ("broker.hivemq.com", 1883),
    ("broker.emqx.io", 1883),
];

/// Предел пакета MQTT, который наш клиент пускает на вход и на выход.
///
/// Почему это не «значение по умолчанию». У rumqttc 0.25.1
/// `MqttOptions::new` ставит `max_incoming_packet_size` и
/// `max_outgoing_packet_size` в 10 240 байт, и НИ ОДНА из наших опций их не
/// переопределяла. Проверка ЧИСТО КЛИЕНТСКАЯ: пакет больше предела не уходит в
/// сеть вовсе и возвращается ошибкой «Cannot send packet of size 'N'. It's
/// greater than the broker's maximum packet size of: '10240'» — на брокере он
/// не был ни разу, поэтому в отчёте владельца (2026-10-15) это и выглядело
/// отказом emqx. На приёме тот же предел рвёт соединение
/// (`PayloadSizeLimitExceeded`), когда собеседник присылает больше.
///
/// Наши же законные пакеты в этот предел не влезали: кусок истории до 16 КиБ
/// (`StoryStore.encodePackets`) после `SealedWire` и повторного base64 в
/// relay-конверте даёт на проводе до ~30 КБ; то же и групповой пакет с фото.
/// Поэтому пакеты историй и «ждали получателя» вечно, а не уходили.
///
/// 64 КиБ выбраны так, чтобы совпасть с пределом самой очереди пересылки
/// (`MAX_MESH_RELAY_ENVELOPE_BYTES`): что очередь пообещала принять и хранить,
/// то транспорт обязан суметь отдать. Всё, что строим мы сами, укладывается в
/// этот предел с двойным запасом (история ~30 КБ, кусок файла 4 КиБ -> ~7 КБ),
/// а сверх него в сеть не уйдёт ничего: размер проверяется здесь до отправки.
pub(crate) const MAX_MQTT_PACKET_BYTES: usize = 64 * 1024;

/// Размер PUBLISH-пакета на проводе так, как его считает rumqttc
/// (`Publish::size()` = байт заголовка + длина remaining + префикс темы + тема +
/// тело). Именно это число сравнивается с `max_outgoing_packet_size`, поэтому
/// проверяем до сети ровно его, а не длину тела.
fn publish_packet_size(topic: &str, payload_len: usize) -> usize {
    let remaining = 2usize
        .saturating_add(topic.len())
        .saturating_add(payload_len);
    let mut size = 1usize.saturating_add(remaining);
    let mut rest = remaining;
    loop {
        size = size.saturating_add(1);
        if rest < 128 {
            break;
        }
        rest /= 128;
    }
    size
}

/// Пакет больше нашего предела — отказываем ДО сети и говорим об этом своими
/// словами: у rumqttc тот же отказ называется «broker's maximum packet size», и
/// такое сообщение снова уводило бы разбор в сторону брокера.
fn publish_fits_our_limit(operation: &str, topic: &str, payload_len: usize) -> bool {
    let size = publish_packet_size(topic, payload_len);
    if size <= MAX_MQTT_PACKET_BYTES {
        return true;
    }
    tracing::warn!(
        "MQTT: {operation} not sent: packet {size} bytes exceeds our own limit {} (payload={payload_len} topic_len={})",
        MAX_MQTT_PACKET_BYTES,
        topic.len()
    );
    false
}

// ── Диагностика MQTT-линка (видна в Настройках → «О приложении») ─────────
// Глобальный статус последнего/текущего брокерного подключения: что выбрано
// (tcp / wss-мост), когда был последний ConnAck, какая ошибка была последней.
// Никаких секретов: показывается человеку на его же телефоне.

struct MqttLinkStatus {
    mode: StdMutex<String>,
    mode_at_ms: AtomicU64,
    last_connack_ms: AtomicU64,
    last_error: StdMutex<String>,
    last_error_ms: AtomicU64,
}

static MQTT_LINK: MqttLinkStatus = MqttLinkStatus {
    mode: StdMutex::new(String::new()),
    mode_at_ms: AtomicU64::new(0),
    last_connack_ms: AtomicU64::new(0),
    last_error: StdMutex::new(String::new()),
    last_error_ms: AtomicU64::new(0),
};

fn unix_ms() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn mqtt_link_set_mode(mode: String) {
    if let Ok(mut slot) = MQTT_LINK.mode.lock() {
        *slot = mode;
    }
    MQTT_LINK.mode_at_ms.store(unix_ms(), Ordering::Relaxed);
}

fn mqtt_link_mark_connack() {
    MQTT_LINK.last_connack_ms.store(unix_ms(), Ordering::Relaxed);
}

fn mqtt_link_set_error(error: String) {
    if let Ok(mut slot) = MQTT_LINK.last_error.lock() {
        *slot = error;
    }
    MQTT_LINK.last_error_ms.store(unix_ms(), Ordering::Relaxed);
}

/// Ошибка вторичного канала: в строке состояния её видно только тогда, когда
/// основной канал действительно не работает.
///
/// Отчёт с телефона 2026-11-21 (пять устройств, `v11.74.558`): у всех пяти в
/// «Логах» стояло «Брокер: на связи, подтверждена 8 с назад; 14 с назад была
/// ошибка: вторичный: Websocket: HTTP error: 500 Internal Server Error».
/// Основной канал был жив всё это время: ошибку записал вторичный, а снимать её
/// было некому — ConnAck основного не трогал чужую запись. Человек читал это как
/// «связь сломана» и шёл пересоздавать ключи.
fn mqtt_link_error_is_secondary(error: &str) -> bool {
    error.starts_with("вторичный:")
}

/// Основной брокер подтвердил связь: запись вторичного канала больше не
/// описывает состояние связи и снимается. Чужая ошибка (основная) остаётся.
fn mqtt_link_clear_secondary_error() {
    if let Ok(mut slot) = MQTT_LINK.last_error.lock() {
        if mqtt_link_error_is_secondary(&slot) {
            slot.clear();
            MQTT_LINK.last_error_ms.store(0, Ordering::Relaxed);
        }
    }
}

/// Похоже ли падение вторичного канала на отказ САМОГО моста, а не сети.
///
/// HTTP 5xx на рукопожатии WebSocket означает, что до сервера мы дошли, а он
/// отказал: `wss://p2p-relay.apuchat.workers.dev/mqtt` вернул 500 (Durable
/// Object не поднялся, лимит SQLite свободного тарифа, деплой). Такую поломку
/// переподключением не лечат: в отчёте `сервер7` за 1 ч 45 мин вторичный
/// канал долбил сломанный Worker каждые 30 с (и каждый `wake_reconnect` от
/// смены сети будил его раньше срока) — это десятки лишних TLS-рукопожатий и
/// пробуждений радио на ровном месте.
fn secondary_error_is_server_failure(error: &str) -> bool {
    error.contains("HTTP error: 5")
        || error.contains("HTTP error: 4")
        || error.contains("server_unavailable")
}

/// Потолок паузы вторичного канала при отказе самого моста.
///
/// 10 минут: пока Worker болен, второй канал бесполезен, а основного хватает.
/// Если владелец передеплоит Worker, телефон вернётся к мосту сам — минуты
/// ожидания для резервного канала приемлемы, секунды штурма — нет.
const MQTT_SECONDARY_SERVER_FAILURE_BACKOFF_MAX_SECS: u64 = 600;

/// Сколько раз подряд резервный канал получил отказ самого моста (HTTP 4xx/5xx
/// на рукопожатии). Счётчик только для журнала: строку о таком отказе пишем
/// первый раз и дальше степенями двойки, а не на каждой попытке.
static MQTT_SECONDARY_SERVER_FAILURES: AtomicU64 = AtomicU64::new(0);

/// Сколько успешных постановок в очередь уже напечатано (см. `MQTT FANOUT QUEUED`).
static MQTT_FANOUT_LOGGED: AtomicU64 = AtomicU64::new(0);

/// Сколько отказов постановки в очередь уже напечатано (см. `MQTT FANOUT DEGRADED`).
///
/// Отчёт CUBOT KINGKONG 9 (2026-11-23): пока канал стоял, журнал забивался
/// сотнями строк `MQTT FANOUT DEGRADED` и `MQTT REQUEST TIMEOUT`; каждая строка
/// — работа и I/O на телефоне, который в этот момент и без того держал ядро.
/// Печатаем первый отказ и дальше степени двойки, итог — в самой строке.
static MQTT_FANOUT_FAILURES: AtomicU64 = AtomicU64::new(0);

/// Сколько отказов/таймаутов запроса уже напечатано (`MQTT REQUEST TIMEOUT/ERROR`).
static MQTT_REQUEST_FAIL_LOGGED: AtomicU64 = AtomicU64::new(0);

/// Сколько таймаутов резервного канала уже напечатано
/// (`MQTT SECONDARY REQUEST TIMEOUT`).
static MQTT_SECONDARY_TIMEOUT_LOGGED: AtomicU64 = AtomicU64::new(0);

/// Сколько пауз вторичного канала уже напечатано (см. `MQTT SECONDARY STATUS`).
static MQTT_SECONDARY_BACKOFF_LOGGED: AtomicU64 = AtomicU64::new(0);

/// Сколько дубликатов сброшено, потому что вторичный EventLoop не забирает
/// запросы из канала (см. `MQTT SECONDARY LAGGING`). Счётчик монотонный: итог
/// виден в каждой печатаемой строке, отдельного поля в диагностике не требует.
static MQTT_SECONDARY_LAG_DROPS: AtomicU64 = AtomicU64::new(0);

/// Сколько входящих публикаций за процесс пишем в logcat подробно, прежде чем
/// перейти на степени двойки. Строка на каждый кадр превращала «Логи» в
/// 91 852 строки за полтора часа и заметно грела процессор.
const MQTT_IN_LOG_FIRST: u64 = 64;
static MQTT_IN_LOGGED: AtomicU64 = AtomicU64::new(0);

/// Тела входящих публикаций в logcat: по умолчанию выключены (это шифротекст).
/// Владелец или разработчик включает их на время разбора, а не всегда.
static MQTT_LOG_PAYLOADS: AtomicBool = AtomicBool::new(false);

/// Включить/выключить печать тел входящих MQTT-публикаций в logcat.
///
/// По умолчанию выключено: в отчёте «Логи» тела и так скрыты, а печать
/// шифротекста на каждый кадр стоит процессорного времени (см. `MQTT IN`).
pub fn set_mqtt_payload_logging(enabled: bool) {
    MQTT_LOG_PAYLOADS.store(enabled, Ordering::Relaxed);
    tracing::info!("MQTT: payload logging {}", if enabled { "on" } else { "off" });
}

/// Следующая пауза вторичного канала.
///
/// Отказ моста растёт быстрее и до большего потолка, чем сетевая ошибка: у
/// Worker нет причин «отойти» через полминуты, а у мобильной сети — есть.
fn next_secondary_backoff(current_secs: u64, server_failure: bool) -> u64 {
    let base = next_reconnect_backoff(current_secs);
    if !server_failure {
        return base;
    }
    base.saturating_mul(2)
        .clamp(2, MQTT_SECONDARY_SERVER_FAILURE_BACKOFF_MAX_SECS)
}

/// Память о том, что прямой TCP в этой сети режется (рукопожатие проходит,
/// а данные умирают): следующий выбор брокера начинается сразу с WSS-моста.
/// Ставится автоматически серией ошибок подряд, снимается после получаса
/// стабильной работы моста - тогда пробуем прямой путь снова.
static MQTT_PREFER_WSS: AtomicBool = AtomicBool::new(false);
/// Работает ли текущая сессия через WSS-мост (для цикла eventloop).
static MQTT_WSS_ACTIVE: AtomicBool = AtomicBool::new(false);
/// Подряд идущие ошибки poll: 4 на TCP = «путь режется, переходим на мост»,
/// 6 на WSS = «и мост не идёт, возвращаемся к прямому» (сеть могла смениться).
static MQTT_POLL_ERROR_STREAK: AtomicU64 = AtomicU64::new(0);
/// Когда WSS-сессия стала стабильной (первое Ok после последней ошибки).
static MQTT_WSS_STABLE_SINCE_MS: AtomicU64 = AtomicU64::new(0);
/// Когда наш брокер на relay-домене последний раз не ответил на ConnAck
/// (0 = не отказывал никогда). После отказа идём на публичных, потом снова
/// пробуем наш (worker мог обновиться/ожить).
static MQTT_OWN_FAILED_AT_MS: AtomicU64 = AtomicU64::new(0);
/// Текущая стартовая попытка - на нашего брокера (для отката при таймауте).
static MQTT_CHOSEN_OWN: AtomicBool = AtomicBool::new(false);
/// Как долго после отказа нашего брокера ждать перед новой попыткой.
/// Раньше было 60 минут: если владелец передеплоил воркер, телефон ещё час
/// сидел на публичных брокерах. 15 минут - цена одной неудачной стартовой
/// попытки (до 20 с), зато мост возвращается в строй быстро.
const MQTT_OWN_RETRY_AFTER_MS: u64 = 15 * 60 * 1000;
const MQTT_START_CONNACK_TIMEOUT: Duration = Duration::from_secs(20);
const MQTT_FAILOVER_TCP_ERRORS: u64 = 4;
const MQTT_FAILOVER_WSS_ERRORS: u64 = 6;
/// Сколько стабильной работы моста считать доказательством, что сеть в порядке.
///
/// Было 5 минут (до этого — 30). Отчёт владельца с телефона 2026-11-18 показал
/// цену: за 3 ч 24 мин `connacks=96` — сессия переподнималась примерно раз в две
/// минуты, а сразу за «FAILOVER REVIEW … запрошен переход с моста» шли
/// «REQUEST TIMEOUT … 5000 ms» и «FANOUT DEGRADED» каждые пять секунд, пока
/// новый путь не устоится. В том же отчёте `core_wake_acquisitions=10258` и
/// около 50 минут удержания wakelock ядра. Возвращаем исходные полчаса: рабочую
/// сессию не бросаем ради проверки, которая доказывает только открытый порт.
const MQTT_WSS_REVIEW_AFTER_MS: u64 = 30 * 60 * 1000;
/// Как часто на стабильном мосте пробуем прямой TCP (CONACK-проба).
/// Ответил - сеть стала нормальной, возвращаемся; нет - сидим на мосте.
/// Минута была слишком частой: каждая проба — отдельное рукопожатие к порту,
/// который в тарифицируемой сети часто режется.
const MQTT_DIRECT_PROBE_EVERY_MS: u64 = 10 * 60 * 1000;
static MQTT_LAST_DIRECT_PROBE_MS: AtomicU64 = AtomicU64::new(0);
/// Сколько раз ПОДРЯД прямой брокер ответил, прежде чем уходить с моста.
///
/// Ответ на CONACK доказывает только то, что порт открыт, а не то, что через
/// него проходит публикация. Уходим после двух удачных проверок подряд (при
/// пробе раз в 10 минут — не раньше чем через 10 минут и не позже 20), а
/// неудача счёт сбрасывает.
static MQTT_DIRECT_PROBE_STREAK: AtomicU32 = AtomicU32::new(0);
const MQTT_DIRECT_PROBE_STREAK_REQUIRED: u32 = 2;

/// Короткий хвост для core_build_info: « · MQTT: … » или пусто, если движок
/// ещё не выбирал брокера. Строку читает человек на экране настроек.
pub fn mqtt_link_summary() -> String {
    let mode = MQTT_LINK
        .mode
        .lock()
        .map(|slot| slot.clone())
        .unwrap_or_default();
    if mode.is_empty() {
        return String::new();
    }
    let now = unix_ms();
    let mut out = format!(" · MQTT: {}", mode);
    let last_ok = MQTT_LINK.last_connack_ms.load(Ordering::Relaxed);
    if last_ok > 0 {
        out += &format!(", ConnAck {} с назад", (now.saturating_sub(last_ok)) / 1000);
    } else {
        out += ", ConnAck ещё не было";
    }
    let error = MQTT_LINK
        .last_error
        .lock()
        .map(|slot| slot.clone())
        .unwrap_or_default();
    if !error.is_empty() {
        let error_at = MQTT_LINK.last_error_ms.load(Ordering::Relaxed);
        let short: String = error.chars().take(110).collect();
        out += &format!(
            ", ошибка {} с назад: {}",
            (now.saturating_sub(error_at)) / 1000,
            short
        );
    }
    out += &format!(" · {}", crate::network::mqtt_secondary_diagnostics::summary());
    out
}

/// A generation is observed independently by each broker reconnect loop.
static RECONNECT_WAKE: mqtt_reconnect::ReconnectWake = mqtt_reconnect::ReconnectWake::new();

/// Поколение настроек брокера. Меняется, когда человек вписал (или убрал)
/// СВОЙ брокер в настройках: список брокеров читается при создании сессии, и
/// без этого сигнала новый адрес подействовал бы только после перезапуска
/// приложения. Сессия сравнивает поколение со своим и просит пересоздание
/// через тот же путь, что и «зависшая» сессия (`restart_reason`).
static BROKER_SETTINGS_GENERATION: AtomicU64 = AtomicU64::new(1);

/// Подписываться ли на ВСЕ темы брокера (`p2pm2/#`).
///
/// Владелец 2026-12-25: «проверь логи… не остались ли у нас места где
/// зацикливаются запросы или идут лишним… кто ест запросы впустую и делает
/// большие очереди ненужные». Место нашлось здесь.
///
/// Подписка `p2pm2/#` означает, что брокер присылает телефону КАЖДУЮ
/// публикацию КАЖДОГО узла сети — и всё это идёт через наш Cloudflare
/// Worker (мост WSS). Телефон при этом почти всё тут же выбрасывает: чужие
/// сообщения он имеет право брать на хранение ТОЛЬКО при включённом «Я
/// сервер» (`set_foreign_transit_allowed`, по умолчанию выключен), и в
/// журнале это видно строкой `MESH transit: foreign custody paused, record
/// not taken`. То есть весь чужой поток приходил и выбрасывался — чистый
/// расход дневного лимита Cloudflare.
///
/// Пока посредничество выключено, телефону нужны только ЕГО темы: личные
/// сообщения (`p2pm2/msg/<свой id>`), присутствие соседей, gossip и
/// сопряжение. Личное, ACK, подсказка адреса `ppres` и просьба о нашей
/// identity приходят именно в нашу тему — их доставка не страдает. Чужие
/// копии мы и так не храним и не пересылаем.
static RELAY_WILDCARD_ALLOWED: AtomicBool = AtomicBool::new(false);

/// Включить или выключить широкую подписку (`p2pm2/#`). Ставит ядро, когда
/// человек переключает «Я сервер»; применяется к текущей сессии сразу, без
/// переподключения (`MqttTransport::apply_subscription_scope`).
pub fn set_relay_wildcard_allowed(allowed: bool) {
    RELAY_WILDCARD_ALLOWED.store(allowed, Ordering::Release);
}

/// Читает текущее желаемое состояние широкой подписки.
#[must_use]
pub fn relay_wildcard_allowed() -> bool {
    RELAY_WILDCARD_ALLOWED.load(Ordering::Acquire)
}

/// Темы, на которые подписывается эта сессия.
///
/// `relay_wildcard = true` (включено «Я сервер») — прежний `p2pm2/#`: телефон
/// берёт чужое на хранение и пересылает. `false` — только свои темы, потому
/// что чужое всё равно не принимается (см. [RELAY_WILDCARD_ALLOWED]).
#[must_use]
pub(crate) fn subscription_topics(node_id: &str, relay_wildcard: bool) -> Vec<String> {
    if relay_wildcard {
        return vec!["p2pm2/#".to_string()];
    }
    // ВАЖНО (исправлено 2026-12-25, сразу после v11.74.622): в v11.74.622
    // список был из пяти тем, и в нём НЕ было темы квитанций. Авторитетная
    // сохранённая квитанция о доставке публикуется в `p2pm2/msg/<свой
    // id>/receipt/<sha256(msg_id)>`, а MQTT сопоставляет темы ПО УРОВНЯМ:
    // подписка `p2pm2/msg/<id>` НЕ получает `p2pm2/msg/<id>/receipt/...`.
    // Телефон без «Я сервер» переставал получать свои квитанции, а
    // сохранённые квитанции копились на брокере навсегда. Поэтому здесь
    // `p2pm2/msg/{node_id}/receipt/+` — это ОТДЕЛЬНАЯ тема, а не часть
    // личной. Держать её обязан контракт check-worker-quota.py.
    vec![
        format!("p2pm2/msg/{node_id}"),
        format!("p2pm2/msg/{node_id}/receipt/+"),
        "p2pm2/presence/+".to_string(),
        "p2pm2/gossip/broadcast".to_string(),
        "p2pm2/pair/+".to_string(),
        format!("p2pm2/ping/{node_id}"),
    ]
}

/// Текущее поколение настроек брокера.
pub fn broker_settings_generation() -> u64 {
    BROKER_SETTINGS_GENERATION.load(Ordering::Acquire)
}

/// Отметить, что настройки брокера изменились.
///
/// Следующая итерация сессии увидит расхождение поколений, закроет текущую
/// сессию и поднимется заново — уже по новому адресу, без перезапуска службы
/// и без потери очереди (очередь живёт выше транспорта).
pub fn note_broker_settings_changed() {
    BROKER_SETTINGS_GENERATION.fetch_add(1, Ordering::AcqRel);
    wake_reconnect();
}

/// Разбудить цикл переподключения: сеть могла появиться раньше, чем кончилась
/// пауза. Безопасно звать сколько угодно раз.
pub fn wake_reconnect() {
    RECONNECT_WAKE.signal();
}

/// Следующая пауза переподключения по единой политике (`network::timing`).
fn next_reconnect_backoff(current_secs: u64) -> u64 {
    use crate::network::timing::BackoffPolicy;
    // `current_secs` — уже действующая пауза (1, 2, 4, …). Политика берёт
    // номер попытки, поэтому переводим секунды обратно в номер степени.
    let attempt = match current_secs {
        0 | 1 => 0,
        value => (u64::BITS - value.leading_zeros()).saturating_sub(1),
    };
    BackoffPolicy::RECONNECT
        .delay(attempt.saturating_add(1))
        .as_secs()
        .clamp(1, MQTT_RECONNECT_BACKOFF_MAX_SECS)
}

/// Демпфирование флапа сессии: лестницу реконнекта сбрасывает только сессия,
/// прожившая не меньше минуты. Иначе VPN/мост, рвущийся каждые ~40 с
/// (server7, v11.74.633: 10 ConnAck за 6 минут), даёт вечный цикл
/// «ConnAck → abort → 1 с», а каждая такая сессия — залп retained-пере-доставки.
fn settled_backoff(current_secs: u64, connected_at: Option<Instant>) -> u64 {
    match connected_at {
        Some(at) if at.elapsed() < Duration::from_secs(60) => current_secs.max(1),
        _ => 1,
    }
}

const MQTT_EVENT_BUFFER: usize = 256;
const MQTT_CLIENT_REQUEST_BUFFER: usize = 100;
const MQTT_RECONNECT_BACKOFF_MAX_SECS: u64 = 30;
#[cfg(feature = "mqtt-dual-broker")]
const SECONDARY_BROKER_HOST: &str = "broker.emqx.io";
#[cfg(feature = "mqtt-dual-broker")]
const SECONDARY_BROKER_PORT: u16 = 1883;

/// WSS broker on the relay domain. It is an independent MQTT broker, not a
/// bridge to the public TCP brokers. A common reachable broker is required
/// on both devices; TLS-443 does not guarantee access through every network.
// Адрес для MqttOptions при WSS-транспорте - ПОЛНЫЙ URL: rumqttc сам
// достаёт из него домен и порт (split_url), путь остаётся на мосту.
const WSS_BRIDGE_URL: &str = "wss://p2p-relay.apuchat.workers.dev/mqtt";
const WSS_BRIDGE_PORT: u16 = 443;
/// Таймаут рукопожатия с WSS-мостом для rumqttc (`NetworkOptions::
/// connection_timeout`). По умолчанию там 5 с - это TCP+TLS+WebSocket+CONNECT
/// +CONNACK через мобильную сеть, и на медленном канале телефон сдавался ровно
/// перед ответом моста (в отчёте - "MQTT error: Network timeout; retrying in
/// 1s (streak N)"). 10 с мосту хватает, а молчащий мост всё равно отсекается
/// раньше 20-секундного окна ядра (MQTT_START_CONNACK_TIMEOUT).
const WSS_BRIDGE_CONNECT_TIMEOUT_SECS: u64 = 10;
const MQTT_REQUEST_ENQUEUE_TIMEOUT: Duration = Duration::from_secs(5);
const MQTT_LIVENESS_WATCHDOG_INTERVAL: Duration = Duration::from_secs(45);
const MQTT_LIVENESS_STALL_AFTER: Duration = Duration::from_secs(90);
/// Сколько цикл MQTT ждёт свободного места в loss-intolerant очереди, прежде
/// чем продолжить поллинг без резерва. Меньше порога «застоя» (90 с), чтобы
/// ожидание не выглядело как мёртвый цикл, и больше 6 с пробы брокера, чтобы
/// не срабатывать на нормальной короткой задержке разбора.
const MQTT_LOSS_INTOLERANT_RESERVE_WAIT: Duration = Duration::from_secs(30);
const MQTT_LIVENESS_WARNING_REPEAT: Duration = Duration::from_secs(60);
const MQTT_LIVENESS_HEARTBEAT_INTERVAL: Duration = Duration::from_secs(120);
const MAX_MESH_TOPIC_SEGMENT_BYTES: usize = 128;
const MAX_MESH_MESSAGE_ID_BYTES: usize = 256;

#[derive(Debug)]
enum MqttNotification {
    Message(MqttEvent),
    ConnectionAcknowledged(u64),
    #[cfg(feature = "mqtt-dual-broker")]
    SecondaryConnectionAcknowledged(u64),
}

pub(crate) type MqttLossIntolerantInbox = LossIntolerantInbox<MqttEvent>;

pub(crate) struct MqttSharedRuntimeState {
    loss_intolerant_inbox: Arc<MqttLossIntolerantInbox>,
    #[cfg(feature = "mqtt-dual-broker")]
    duplicate_filter: StdMutex<MqttDuplicateFilter>,
    #[cfg(feature = "mqtt-dual-broker")]
    duplicate_drops: AtomicU64,
    #[cfg(feature = "mqtt-dual-broker")]
    retained_targets: StdMutex<RetainedBrokerTargetLedger>,
}

impl MqttSharedRuntimeState {
    pub(crate) fn new(loss_intolerant_capacity: usize) -> Self {
        Self {
            loss_intolerant_inbox: Arc::new(MqttLossIntolerantInbox::new(
                loss_intolerant_capacity,
            )),
            #[cfg(feature = "mqtt-dual-broker")]
            duplicate_filter: StdMutex::new(MqttDuplicateFilter::new()),
            #[cfg(feature = "mqtt-dual-broker")]
            duplicate_drops: AtomicU64::new(0),
            #[cfg(feature = "mqtt-dual-broker")]
            retained_targets: StdMutex::new(RetainedBrokerTargetLedger::new()),
        }
    }

    #[cfg(feature = "mqtt-dual-broker")]
    fn should_accept(&self, topic: &str, payload: &[u8]) -> bool {
        let mut filter = self
            .duplicate_filter
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        filter.should_accept(topic, payload, Instant::now())
    }

    #[cfg(feature = "mqtt-dual-broker")]
    fn mark_duplicate_drop(&self) -> u64 {
        let mut current = self.duplicate_drops.load(Ordering::Relaxed);
        loop {
            if current == u64::MAX {
                return current;
            }
            match self.duplicate_drops.compare_exchange_weak(
                current,
                current + 1,
                Ordering::Relaxed,
                Ordering::Relaxed,
            ) {
                Ok(_) => return current + 1,
                Err(observed) => current = observed,
            }
        }
    }
}

#[derive(Debug, Clone)]
pub struct PeerInfo {
    pub node_id: String,
    pub display_name: String,
    pub public_addr: Option<String>,
    pub is_relay: bool,
    pub rating: f32,
    pub last_seen: i64,
}

fn mesh_receipt_key(msg_id: &str) -> Result<String, String> {
    if msg_id.is_empty() || msg_id.len() > MAX_MESH_MESSAGE_ID_BYTES {
        return Err("invalid receipt message id length".to_string());
    }
    use sha2::{Digest, Sha256};
    let digest = Sha256::digest(msg_id.as_bytes());
    Ok(digest.iter().map(|byte| format!("{byte:02x}")).collect())
}

fn mesh_receipt_topic(origin_node_id: &str, msg_id: &str) -> Result<String, String> {
    let safe_origin = !origin_node_id.is_empty()
        && origin_node_id.len() <= MAX_MESH_TOPIC_SEGMENT_BYTES
        && origin_node_id
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || byte == b'_' || byte == b'-');
    if !safe_origin {
        return Err("invalid receipt origin topic segment".to_string());
    }
    // Фиксированный SHA-256 suffix не позволяет msg_id с '/', '+' или '#'
    // создавать произвольные MQTT topics.
    let receipt_key = mesh_receipt_key(msg_id)?;
    Ok(format!(
        "p2pm2/msg/{}/receipt/{}",
        origin_node_id, receipt_key
    ))
}

/// Non-retained cleanup fanout для online custody nodes. Origin всё равно
/// получает authoritative retained receipt через [mesh_receipt_topic].
fn mesh_cleanup_receipt_topic(msg_id: &str) -> Result<String, String> {
    Ok(format!("p2pm2/receipt/cleanup/{}", mesh_receipt_key(msg_id)?))
}

#[cfg(feature = "mqtt-dual-broker")]
#[derive(Clone)]
struct CachedPresence {
    payload: String,
    display_name: String,
    sent_at_ms: i64,
}

#[cfg(feature = "mqtt-dual-broker")]
impl CachedPresence {
    fn replay_at(&self, node_id: &str, now_ms: i64) -> Option<String> {
        if now_ms <= 0 { return None; }
        if crate::network::presence_scope::is_live_observation(self.sent_at_ms, now_ms) {
            Some(self.payload.clone())
        } else {
            // Reconnection proves this local process is alive, but an old
            // public address is not a fresh observation. Publish without one.
            Some(presence_payload(node_id, &self.display_name, None, false, now_ms))
        }
    }
}

fn presence_payload(
    node_id: &str, display_name: &str, public_addr: Option<&str>, is_relay: bool, now_ms: i64,
) -> String {
    format!("{}|{}|{}|{}|{}|{}", node_id, display_name, public_addr.unwrap_or(""),
        if is_relay { "relay" } else { "client" },
        crate::config::defaults::PRESENCE_VERSION, now_ms)
}

pub struct MqttTransport {
    client: AsyncClient,
    eventloop: Option<EventLoop>,
    event_tx: Option<mpsc::Sender<MqttNotification>>,
    event_rx: mpsc::Receiver<MqttNotification>,
    initial_messages: VecDeque<MqttEvent>,
    shared_state: Arc<MqttSharedRuntimeState>,
    eventloop_task: Option<tokio::task::JoinHandle<()>>,
    eventloop_watchdog_task: Option<tokio::task::JoinHandle<()>>,
    liveness: Arc<MqttLivenessProbe>,
    shutdown_requested: Arc<AtomicBool>,
    notification_channel_closed: bool,
    primary_connection: Arc<BrokerConnection>,
    #[cfg(feature = "mqtt-dual-broker")]
    primary_rebuild_requested: Arc<AtomicBool>,
    #[cfg(feature = "mqtt-dual-broker")]
    secondary_client: AsyncClient,
    /// Вторичный брокер — тот же адрес, что и основной.
    ///
    /// Отчёт CUBOT KINGKONG 9 (2026-11-25 13:42, v11.74.571): основной шёл
    /// через мост нашего relay-домена, а вторая сессия поднималась на ТОТ ЖЕ
    /// `wss://p2p-relay.apuchat.workers.dev/mqtt:443` с пометкой
    /// `mode=dual_publish max_fanout=2`. Два клиента с разными client id на
    /// одном брокере — это две подписки на `p2pm2/#`, то есть КАЖДЫЙ входящий
    /// кадр приходил дважды (27 344 входящих за 67 минут на телефоне, где
    /// переписки не было), и каждая публикация уходила двумя копиями. Такой
    /// «резерв» ничего не добавляет к достижимости: брокер один и тот же.
    /// При совпадении адресов сессия остаётся в резерве и не публикует,
    /// не подписывается и не считается живым путём.
    #[cfg(feature = "mqtt-dual-broker")]
    secondary_duplicates_primary: bool,
    #[cfg(feature = "mqtt-dual-broker")]
    secondary_eventloop: Option<EventLoop>,
    #[cfg(feature = "mqtt-dual-broker")]
    secondary_eventloop_task: Option<tokio::task::JoinHandle<()>>,
    #[cfg(feature = "mqtt-dual-broker")]
    secondary_liveness: Arc<MqttLivenessProbe>,
    #[cfg(feature = "mqtt-dual-broker")]
    secondary_connection: Arc<BrokerConnection>,
    #[cfg(feature = "mqtt-dual-broker")]
    last_presence: StdMutex<Option<CachedPresence>>,
    /// Поколение настроек брокера, с которым эта сессия создана (см.
    /// `BROKER_SETTINGS_GENERATION`).
    broker_generation: u64,
    /// Ephemeral pairing sessions must not clear or publish the persistent presence topic.
    ephemeral: bool,
    node_id: String,
    peers: Arc<Mutex<Vec<PeerInfo>>>,
    relay_nodes: Arc<Mutex<Vec<PeerInfo>>>,
}

async fn forward_incoming_publish(
    broker_id: &'static str,
    topic: String,
    payload: &[u8],
    inbox_permit: Option<OwnedSemaphorePermit>,
    event_tx: &mpsc::Sender<MqttNotification>,
    shared_state: &MqttSharedRuntimeState,
    liveness: &MqttLivenessProbe,
) -> Result<(), &'static str> {
    liveness.mark_incoming_publish();

    // Замер по брокерам (владелец 2026-12-25: «сначала чтобы у нас были
    // отчёты и данные чтобы было видно где поправлять»). Считаем, сколько
    // входящих кадров пришло с нашего моста (через Cloudflare) и сколько — с
    // публичного брокера: без этой цифры нельзя решать, можно ли публичный
    // брокер сделать аварийным и не получать с него постоянный поток.
    match broker_id {
        "secondary" => crate::engine::outgoing_activity::POWER_COUNTERS
            .mqtt_inbound_public
            .fetch_add(1, Ordering::Relaxed),
        _ => crate::engine::outgoing_activity::POWER_COUNTERS
            .mqtt_inbound_relay
            .fetch_add(1, Ordering::Relaxed),
    };

    #[cfg(feature = "mqtt-dual-broker")]
    if !shared_state.should_accept(&topic, payload) {
        crate::engine::outgoing_activity::POWER_COUNTERS
            .mqtt_inbound_duplicates
            .fetch_add(1, Ordering::Relaxed);
        let total = shared_state.mark_duplicate_drop();
        if should_log_bounded_counter(total) {
            tracing::info!(
                "MQTT CROSS-BROKER DUPLICATE DROPPED: broker={} mqtt_cross_broker_duplicate_dropped={}",
                broker_id,
                total
            );
        }
        return Ok(());
    }

    // Тело входящей публикации — шифротекст, а печать его на КАЖДЫЙ кадр стоила
    // процессору больше, чем сам кадр: отчёт `сервер7` (2026-11-21) показал
    // `MQTT_входящие=91 852` за 1 ч 45 мин при `CPU 135 %`. Строка с топиком и
    // длиной остаётся (по ней «Логи» считают входящие), но пишется не на каждый
    // кадр: первые [MQTT_IN_LOG_FIRST] и дальше степени двойки. Тело — только по
    // явному запросу отладки ([set_mqtt_payload_logging]).
    let seen = MQTT_IN_LOGGED.fetch_add(1, Ordering::Relaxed) + 1;
    let log_this = seen <= MQTT_IN_LOG_FIRST || seen.is_power_of_two();
    if log_this {
        tracing::info!(
            "MQTT IN: broker={} topic={} payload_len={} total={}",
            broker_id,
            topic,
            payload.len(),
            seen
        );
        if MQTT_LOG_PAYLOADS.load(Ordering::Relaxed) {
            tracing::info!(
                "MQTT IN BODY: broker={} topic={} payload={:?}",
                broker_id,
                topic,
                String::from_utf8_lossy(payload)
                    .chars()
                    .take(200)
                    .collect::<String>()
            );
        }
    }
    let ingress_kind = classify_mqtt_ingress(&topic, payload);
    let remaining_capacity = event_tx.capacity();
    if mqtt_ingress_disposition(
        ingress_kind,
        remaining_capacity,
        MQTT_LOSS_INTOLERANT_RESERVE,
    ) == MqttIngressDisposition::DropBestEffort
    {
        let total_drops = liveness.mark_best_effort_drop();
        if should_log_best_effort_drop(total_drops) {
            tracing::warn!(
                "MQTT OVERFLOW DROP: broker={} kind={} total={} remaining_capacity={} reserve={}",
                broker_id,
                ingress_kind.as_str(),
                total_drops,
                remaining_capacity,
                MQTT_LOSS_INTOLERANT_RESERVE
            );
        }
        return Ok(());
    }

    let event = MqttEvent {
        topic,
        payload: String::from_utf8_lossy(payload).to_string(),
    };
    liveness.mark_forwarding();
    if ingress_kind.is_best_effort() {
        match event_tx.try_send(MqttNotification::Message(event)) {
            Ok(()) => liveness.mark_notification_forwarded(),
            Err(tokio::sync::mpsc::error::TrySendError::Full(_)) => {
                let remaining_capacity = event_tx.capacity();
                let total_drops = liveness.mark_best_effort_drop();
                if should_log_best_effort_drop(total_drops) {
                    tracing::warn!(
                        "MQTT OVERFLOW DROP: broker={} kind={} total={} remaining_capacity={} reserve={}",
                        broker_id,
                        ingress_kind.as_str(),
                        total_drops,
                        remaining_capacity,
                        MQTT_LOSS_INTOLERANT_RESERVE
                    );
                }
            }
            Err(tokio::sync::mpsc::error::TrySendError::Closed(_)) => {
                return Err("core notification channel closed while forwarding publish");
            }
        }
    } else {
        let pending = match inbox_permit {
            Some(permit) => shared_state
                .loss_intolerant_inbox
                .push_reserved(event, permit),
            None => shared_state
                .loss_intolerant_inbox
                .push_owned_bounded(event)
                .await,
        };
        liveness.mark_loss_intolerant_buffered(pending);
        if pending > shared_state.loss_intolerant_inbox.capacity() {
            tracing::error!(
                "MQTT LOSS-INTOLERANT INBOX INVARIANT: broker={} pending={} capacity={}; event retained",
                broker_id,
                pending,
                shared_state.loss_intolerant_inbox.capacity()
            );
        }
    }
    Ok(())
}

/// TLS-конфигурация для WSS-моста: публичные корневые сертификаты Mozilla
/// (webpki-roots), провайдер aws-lc-rs — тот же, что у остального стека.
/// `None` — конфиг не собрался (страховка: остаётся прежний прямой TCP).
fn wss_bridge_transport() -> Option<rumqttc::Transport> {
    let mut roots = rustls::RootCertStore::empty();
    roots.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
    let config = rustls::ClientConfig::builder_with_provider(
        std::sync::Arc::new(rustls::crypto::aws_lc_rs::default_provider()),
    )
    .with_safe_default_protocol_versions()
    .ok()?
    .with_root_certificates(roots)
    .with_no_client_auth();
    Some(rumqttc::Transport::Wss(rumqttc::TlsConfiguration::Rustls(
        std::sync::Arc::new(config),
    )))
}

/// Сетевые настройки для сессии через WSS-мост (см.
/// WSS_BRIDGE_CONNECT_TIMEOUT_SECS). Для прямого TCP оставляем дефолт rumqttc:
/// мёртвый брокер там виден за 5 с, и это удобно.
fn wss_bridge_network_options() -> rumqttc::NetworkOptions {
    let mut network = mqtt_network_options();
    network.set_connection_timeout(WSS_BRIDGE_CONNECT_TIMEOUT_SECS);
    network
}

/// Общие сетевые настройки всех MQTT-сессий. Алгоритм Нейгла выключен:
/// кадры переписки маленькие, и ждать ACK перед следующим нельзя.
fn mqtt_network_options() -> rumqttc::NetworkOptions {
    let mut network = rumqttc::NetworkOptions::new();
    network.set_tcp_nodelay(true);
    network
}

/// Человеческая расшифровка ошибки MQTT для лога: сухая английская строка
/// rumqttc («Network timeout») ничего не говорит тому, кто читает отчёт.
/// Пустая строка - ошибка незнакомая, лог остаётся как был.
fn mqtt_error_hint(error: &rumqttc::ConnectionError) -> &'static str {
    use rumqttc::ConnectionError as Mqtt;
    match error {
        Mqtt::NetworkTimeout => {
            " - брокер молчит: рукопожатие не уложилось в отведённое время"
        }
        Mqtt::FlushTimeout => " - брокер перестал принимать данные (сеть режет поток)",
        Mqtt::ConnectionRefused(_) => " - брокер отклонил подключение",
        Mqtt::RequestsDone => " - очередь запросов к брокеру закрыта",
        Mqtt::NotConnAck(_) => " - брокер ответил не ConnAck",
        Mqtt::MqttState(_) => " - сбой внутреннего состояния MQTT-сессии",
        Mqtt::Io(_) => " - сеть оборвала соединение с брокером",
        Mqtt::Tls(_) => " - TLS-рукопожатие с брокером не прошло",
        Mqtt::Websocket(_) => " - WebSocket моста закрылся",
        Mqtt::WsConnect(_) => " - не собрался WebSocket-запрос к мосту",
        Mqtt::ResponseValidation(_) => {
            " - мост ответил без субпротокола mqtt (в воркере нет моста)"
        }
        Mqtt::InvalidUrl(_) => " - не разобран адрес моста",
        _ => "",
    }
}

/// «Любая сеть»: если через FFI установлен SOCKS5-прокси, поднимаем ЛОКАЛЬНЫЙ мост
/// (127.0.0.1:0): брокерские подключения движка приходят в мост, а мост качает байты
/// через SOCKS5-туннель к реальному брокеру. Работает с любой версией rumqttc
/// (кастомного коннектора в 0.25.1 нет), MQTT-протокол не меняется. При сбое туннеля
/// конкретное подключение падает и rumqttc переподключается заново — автопилот на
/// Kotlin за это время успевает сменить прокси.
async fn socks5_bridge_endpoint(target_host: &str, target_port: u16) -> Option<(String, u16)> {
    let proxy = crate::network::socks5::mqtt_socks5_proxy_config()?;
    let listener = match tokio::net::TcpListener::bind(("127.0.0.1", 0)).await {
        Ok(listener) => listener,
        Err(error) => {
            tracing::warn!("MQTT: cannot bind SOCKS5 bridge: {error}");
            return None;
        }
    };
    let port = listener.local_addr().ok()?.port();
    tracing::info!(
        "MQTT: SOCKS5 bridge 127.0.0.1:{port} -> {}:{} via {}:{}",
        target_host,
        target_port,
        proxy.host,
        proxy.port
    );
    let bridge_host = target_host.to_string();
    tokio::spawn(async move {
        let mut served: u32 = 0;
        while served < 10_000 {
            let (inbound, _) = match listener.accept().await {
                Ok(pair) => pair,
                Err(error) => {
                    tracing::warn!("MQTT: SOCKS5 bridge accept stopped: {error}");
                    break;
                }
            };
            served += 1;
            let proxy = proxy.clone();
            let host = bridge_host.clone();
            tokio::spawn(async move {
                match crate::network::socks5::connect_through(&proxy, host.clone(), target_port).await {
                    Ok(mut upstream) => {
                        let mut inbound = inbound;
                        if let Err(error) = tokio::io::copy_bidirectional(&mut inbound, &mut upstream).await {
                            tracing::debug!("MQTT: SOCKS5 bridge session ended: {error}");
                        }
                    }
                    Err(error) => {
                        tracing::warn!("MQTT: SOCKS5 tunnel to {host} failed: {error}");
                    }
                }
            });
        }
    });
    Some(("127.0.0.1".to_string(), port))
}

impl MqttTransport {
    pub async fn connect(node_id: &str, display_name: &str) -> Result<Self, String> {
        Self::connect_with_own_broker(node_id, display_name, None).await
    }

    /// Подключение со своим брокером из настроек (K4-3).
    ///
    /// Свой брокер (например, сервер владельца) идёт первым, но перед этим
    /// проверяется строгим таймаутом: не ответил - сразу уходим на публичные,
    /// не подвешивая запуск. Публичные остаются запасным путём, как раньше.
    pub async fn connect_with_own_broker(
        node_id: &str,
        display_name: &str,
        own_broker: Option<(String, u16)>,
    ) -> Result<Self, String> {
        let shared_state = Arc::new(MqttSharedRuntimeState::new(
            MQTT_LOSS_INTOLERANT_INBOX_CAPACITY,
        ));
        Self::connect_with_shared_state(node_id, display_name, shared_state, own_broker).await
    }

    pub(crate) async fn connect_with_shared_state(
        node_id: &str,
        display_name: &str,
        shared_state: Arc<MqttSharedRuntimeState>,
        own_broker: Option<(String, u16)>,
    ) -> Result<Self, String> {
        Self::connect_with_shared_state_and_client_id(
            node_id,
            display_name,
            shared_state,
            own_broker,
            None,
            false,
        )
        .await
    }

    /// Pairing's short-lived publisher must not reuse the persistent session's MQTT client ID:
    /// MQTT brokers disconnect the older connection when the same ID connects again. Pairing also
    /// sets `prefer_wss`, because it must work before the long-lived session has detected a TCP
    /// block and flipped the process-wide failover flag.
    pub(crate) async fn connect_with_shared_state_and_client_id(
        node_id: &str,
        _display_name: &str,
        shared_state: Arc<MqttSharedRuntimeState>,
        own_broker: Option<(String, u16)>,
        client_id_override: Option<String>,
        prefer_wss: bool,
    ) -> Result<Self, String> {
        let ephemeral_client_id = client_id_override.is_some();
        let client_id = client_id_override
            .unwrap_or_else(|| format!("p2pm_{}", &node_id[..16.min(node_id.len())]));
        let brokers = MultiBroker::with_own(own_broker);
        // K4-3: перебираем кандидатов (свой брокер первым) и берём первого,
        // кто отвечает в пределах строгого таймаута. Если не ответил никто,
        // оставляем публичного по умолчанию: переподключение - дело rumqttc,
        // и повторять перебор на каждом круге не нужно.
        // Проверяем, что список брокеров не пуст (сами значения больше не
        // нужны: дефолтной TCP-целью при полном молчании стал WSS-мост).
        MQTT_BROKERS
            .first()
            .copied()
            .ok_or_else(|| "No MQTT brokers configured".to_string())?;
        let mut chosen: Option<(String, u16)> = None;
        let forced_wss = prefer_wss || MQTT_PREFER_WSS.load(Ordering::Relaxed);
        let failed_at = MQTT_OWN_FAILED_AT_MS.load(Ordering::Relaxed);
        let own_allowed = failed_at == 0
            || unix_ms().saturating_sub(failed_at) >= MQTT_OWN_RETRY_AFTER_MS;
        let own_is_first = brokers.own().is_some();
        // Наш брокер (тот же relay-домен, единый рой) - первый выбор без
        // TCP-проб; публичные перебираем, только если он в часе отказа.
        // Исключение: если пользователь явно задал прокси (SOCKS5 / IPv6),
        // пробуем брокеров через этот прокси, чтобы связь шла через него.
        let has_proxy = crate::network::socks5::mqtt_socks5_proxy_config().is_some();
        // Принудительный WSS не должен ГЛУШИТЬ перебор: на первом старте он
        // ведёт сразу на мост (экономия 3 × BROKER_PROBE_TIMEOUT), а после
        // отказа своего брокера публичные обязаны снова стать кандидатами.
        let skip_probes = ((forced_wss && failed_at == 0) || own_allowed) && !has_proxy;
        if !skip_probes {
        #[allow(unused_mut)]
        let mut candidates = brokers.candidates();
        #[cfg(feature = "mqtt-dual-broker")]
        prefer_shared_public(
            &mut candidates, (SECONDARY_BROKER_HOST, SECONDARY_BROKER_PORT),
            own_is_first, has_proxy, ephemeral_client_id,
        );
        for (index, (host, port)) in candidates.into_iter().enumerate() {
            // Пробуем своего брокера и не больше двух публичных: каждый
            // молчащий адрес - это ещё BROKER_PROBE_TIMEOUT ожидания на старте.
            if index >= 3 {
                break;
            }
            let is_own = own_is_first && index == 0;
            if probe_broker(&host, port).await {
                if is_own {
                    tracing::info!("MQTT OWN BROKER: основной брокер {}:{}", host, port);
                }
                chosen = Some((host, port));
                break;
            }
            if is_own {
                brokers.mark_own_failed();
            }
        }
        }
        // If no TCP candidate answered, use the independent WSS broker.
        // Unlike a forwarding bridge, it cannot exchange MQTT topics with
        // the public brokers; both devices need at least one common endpoint.
        let mut wss_bridge = false;
        let (chosen_host, chosen_port) = match chosen {
            Some(pair) => pair,
            None => {
                wss_bridge = true;
                (WSS_BRIDGE_URL.to_string(), WSS_BRIDGE_PORT)
            }
        };
        let (broker_host, broker_port) = (chosen_host.as_str(), chosen_port);
        let (host, port) = if wss_bridge {
            // SOCKS5-туннель и WSS-мост - два разных обхода; в WSS-ветке
            // локальный мост не нужен.
            (broker_host.to_string(), broker_port)
        } else {
            socks5_bridge_endpoint(broker_host, broker_port)
                .await
                .unwrap_or((broker_host.to_string(), broker_port))
        };
        MQTT_POLL_ERROR_STREAK.store(0, Ordering::Relaxed);
        MQTT_WSS_STABLE_SINCE_MS.store(0, Ordering::Relaxed);
        MQTT_WSS_ACTIVE.store(wss_bridge, Ordering::Relaxed);
        // WSS-мост — ЭТО всегда наш relay-домен (другого WSS-адреса у клиента нет),
        // поэтому таймаут его рукопожатия обязан считаться отказом своего брокера.
        //
        // Отчёт Samsung SM-G9980 (2026-12-05, 6 ч 31 мин): с 21:03:35 до 21:08:21
        // шли 65 попыток подряд `MQTT SESSION RESTART FAILED ... attempt=59..65`,
        // каждая — `initial ConnAck/subscription timed out` на
        // `wss://p2p-relay.apuchat.workers.dev/mqtt`. Спас только публичный
        // broker.emqx.io при 65-й попытке. Причина: `forced_wss` (сеть режет
        // прямой TCP) давал `using_own=false`, а `skip_probes` при включённом
        // `MQTT_PREFER_WSS` и `own_allowed` оставался true — публичные брокеры
        // не перебирались вообще. Вернуться же на публичных можно было не
        // раньше MQTT_OWN_RETRY_AFTER_MS (15 мин) после отказа, а отказ моста
        // в этом режиме не записывался никогда.
        MQTT_CHOSEN_OWN.store(wss_bridge, Ordering::Relaxed);
        mqtt_link_set_mode(if wss_bridge {
            // Всегда наш relay-домен, различается только ПРИЧИНА перехода.
            if forced_wss {
                "наш брокер на relay-домене (сеть режет прямой TCP - переход)".to_string()
            } else {
                "наш брокер на relay-домене (прямые брокеры не ответили)".to_string()
            }
        } else if host == "127.0.0.1" {
            format!("tcp {}:{} через SOCKS5-мост", broker_host, broker_port)
        } else {
            format!("tcp {}:{}", host, port)
        });

        // Creating AsyncClient only creates a bounded local request channel; real readiness still
        // requires ConnAck followed by a queued wildcard subscription request.
        tracing::info!(
            "MQTT: initializing primary session {}:{}{}",
            host,
            port,
            if host == "127.0.0.1" { " (via SOCKS5 bridge)" } else { "" }
        );
        let mut opts = MqttOptions::new(&client_id, &host, port);
        if wss_bridge {
            match wss_bridge_transport() {
                Some(transport) => {
                    opts.set_transport(transport);
                    tracing::info!("MQTT: restricted network, primary via WSS bridge {}:{}", host, port);
                }
                None => tracing::warn!("MQTT: WSS bridge chosen but TLS setup failed; plain TCP as before"),
            }
        }
        // KeepAlive — это ПУСТЫЕ кадры: PINGREQ каждые keep_alive секунд и
        // PINGRESP в ответ, оба идут через наш Cloudflare Worker (мост WSS) и
        // не несут ни байта пользы. При 60 с это 2 880 пустых кадров в сутки
        // с каждого телефона (владелец 2026-12-25: «ест запросы впустую»).
        // Мост на Durable Object переживает сон клиента (WebSocket Hibernation)
        // и сам по себе сокеты по простою не рвёт, а живость соединения и так
        // сторожит свой watchdog (45 с проверка, 90 с застой). 180 с — втрое
        // меньше пустых кадров; смерть клиента брокер заметит через 270 с, и
        // это не страшно: соседи снимают «в сети» молчанием за 200 с.
        opts.set_keep_alive(Duration::from_secs(180));
        opts.set_clean_session(true);
        // Свой предел вместо умолчания rumqttc в 10 240 байт (см.
        // MAX_MQTT_PACKET_BYTES): иначе наши же пакеты историй не уходят, а
        // входящие рвут соединение.
        opts.set_max_packet_size(MAX_MQTT_PACKET_BYTES, MAX_MQTT_PACKET_BYTES);
        // Last Will: брокер сам сотрёт retained presence, когда телефон пропадёт
        // без корректного отключения (закрыли приложение, сел аккумулятор,
        // упала сеть). Без этого каждая переустановка оставляла вечную запись
        // "я онлайн", и список пиров рос мёртвыми копиями одного телефона.
        if !ephemeral_client_id {
            opts.set_last_will(LastWill::new(
                format!("p2pm2/presence/{}", node_id),
                Vec::new(),
                QoS::AtLeastOnce,
                true,
            ));
        }

        let (client, mut eventloop) = AsyncClient::new(opts, MQTT_CLIENT_REQUEST_BUFFER);
        eventloop.set_network_options(if wss_bridge {
            wss_bridge_network_options()
        } else {
            mqtt_network_options()
        });
        let (event_tx, event_rx) = mpsc::channel(MQTT_EVENT_BUFFER);
        let liveness = Arc::new(MqttLivenessProbe::new());
        liveness.set_loss_intolerant_pending(shared_state.loss_intolerant_inbox.len());

        #[cfg(feature = "mqtt-dual-broker")]
        let (
            secondary_client,
            secondary_eventloop,
            secondary_liveness,
            secondary_connection,
            secondary_duplicates_primary,
        ) = {
            let suffix = &node_id[..16.min(node_id.len())];
            let secondary_client_id = if ephemeral_client_id {
                client_id.clone()
            } else {
                format!("p2pm_emqx_{suffix}")
            };
            // Обычная сессия держит ОБА общих брокера роя: relay и shared
            // public. Резерв — тот из них, который не стал основным каналом.
            // Свой брокер, прокси и парные сессии сохраняют прежний отдельный
            // публичный TCP-резерв.
            let secondary_wss = secondary_path(
                wss_bridge, own_is_first, has_proxy, ephemeral_client_id,
            ) == SecondaryPath::Wss;
            let (secondary_host, secondary_port) = if secondary_wss {
                (WSS_BRIDGE_URL.to_string(), WSS_BRIDGE_PORT)
            } else {
                socks5_bridge_endpoint(SECONDARY_BROKER_HOST, SECONDARY_BROKER_PORT)
                    .await
                    .unwrap_or((
                        SECONDARY_BROKER_HOST.to_string(),
                        SECONDARY_BROKER_PORT,
                    ))
            };
            // Тот же адрес, что у основного канала, — не резерв, а дубль.
            let secondary_duplicates_primary =
                secondary_is_duplicate(broker_host, broker_port, &secondary_host, secondary_port);
            crate::network::mqtt_secondary_diagnostics::configure(
                if secondary_wss {
                    crate::network::mqtt_secondary_diagnostics::Transport::Wss
                } else if own_is_first {
                    crate::network::mqtt_secondary_diagnostics::Transport::CustomTcp
                } else {
                    crate::network::mqtt_secondary_diagnostics::Transport::PublicTcp
                },
                secondary_duplicates_primary,
            );
            let mut secondary_options =
                MqttOptions::new(secondary_client_id, &secondary_host, secondary_port);
            if secondary_wss {
                match wss_bridge_transport() {
                    Some(transport) => {
                        secondary_options.set_transport(transport);
                        tracing::info!("MQTT: secondary via WSS broker {}:{}", secondary_host, secondary_port);
                    }
                    None => tracing::warn!("MQTT: secondary WSS chosen but TLS setup failed"),
                }
            }
            // Тот же довод, что и у primary: пустые кадры через мост.
            secondary_options.set_keep_alive(Duration::from_secs(180));
            secondary_options.set_clean_session(true);
            secondary_options.set_max_packet_size(MAX_MQTT_PACKET_BYTES, MAX_MQTT_PACKET_BYTES);
            if !ephemeral_client_id {
                secondary_options.set_last_will(LastWill::new(
                    format!("p2pm2/presence/{}", node_id),
                    Vec::new(),
                    QoS::AtLeastOnce,
                    true,
                ));
            }
            let (secondary_client, mut secondary_eventloop) =
                AsyncClient::new(secondary_options, MQTT_CLIENT_REQUEST_BUFFER);
            secondary_eventloop.set_network_options(if secondary_wss {
                wss_bridge_network_options()
            } else {
                mqtt_network_options()
            });
            if secondary_duplicates_primary {
                tracing::info!(
                    "MQTT SECONDARY STATUS: broker=secondary transport={} state=standby mode=single_publish reason=duplicate_endpoint",
                    if secondary_wss { "wss" } else { "public_tcp" }
                );
            } else {
                tracing::info!(
                    "MQTT SECONDARY STATUS: broker=secondary transport={} state=starting mode=dual_publish max_fanout=2",
                    if secondary_wss { "wss" } else { "public_tcp" }
                );
            }
            (
                secondary_client,
                secondary_eventloop,
                Arc::new(MqttLivenessProbe::new()),
                Arc::new(BrokerConnection::new()),
                secondary_duplicates_primary,
            )
        };

        tracing::info!("MQTT: primary session created; awaiting broker ConnAck");
        Ok(Self {
            client,
            eventloop: Some(eventloop),
            event_tx: Some(event_tx),
            event_rx,
            initial_messages: VecDeque::new(),
            shared_state,
            eventloop_task: None,
            eventloop_watchdog_task: None,
            liveness,
            broker_generation: broker_settings_generation(),
            shutdown_requested: Arc::new(AtomicBool::new(false)),
            notification_channel_closed: false,
            primary_connection: Arc::new(BrokerConnection::new()),
            #[cfg(feature = "mqtt-dual-broker")]
            primary_rebuild_requested: Arc::new(AtomicBool::new(false)),
            #[cfg(feature = "mqtt-dual-broker")]
            secondary_client,
            #[cfg(feature = "mqtt-dual-broker")]
            secondary_duplicates_primary,
            // Дубль того же адреса не подключается: держать вторую сессию
            // «на всякий случай» значит платить рукопожатием и keep-alive
            // каждые 60 с за канал, который ничего не добавляет.
            #[cfg(feature = "mqtt-dual-broker")]
            secondary_eventloop: if secondary_duplicates_primary {
                None
            } else {
                Some(secondary_eventloop)
            },
            #[cfg(feature = "mqtt-dual-broker")]
            secondary_eventloop_task: None,
            #[cfg(feature = "mqtt-dual-broker")]
            secondary_liveness,
            #[cfg(feature = "mqtt-dual-broker")]
            secondary_connection,
            #[cfg(feature = "mqtt-dual-broker")]
            last_presence: StdMutex::new(None),
            ephemeral: ephemeral_client_id,
            node_id: node_id.to_string(),
            peers: Arc::new(Mutex::new(Vec::new())),
            relay_nodes: Arc::new(Mutex::new(Vec::new())),
        })
    }

    #[cfg(not(feature = "mqtt-dual-broker"))]
    async fn enqueue_publish(
        &self,
        operation: &'static str,
        topic: &str,
        qos: QoS,
        retain: bool,
        payload: Vec<u8>,
    ) -> Result<(), String> {
        if !publish_fits_our_limit(operation, topic, payload.len()) {
            return Err(format!(
                "packet exceeds our own MQTT limit of {} bytes",
                MAX_MQTT_PACKET_BYTES
            ));
        }
        let result = await_mqtt_request(
            operation,
            MQTT_REQUEST_ENQUEUE_TIMEOUT,
            self.client.publish(topic, qos, retain, payload),
        )
        .await;
        self.record_request_result(&result);
        result.map_err(|error| error.to_string())
    }

    /// Публикация служебного потока без 5-секундного ожидания: кадр отдаётся
    /// в канал событий мгновенно либо честно отбрасывается, если канал полон.
    /// Повтор накроет; человеку этот кадр не показывают. Личное и тревога так
    /// не шлются — они уходят обычным [`Self::enqueue_publish`] и ждут ответа.
    #[cfg(not(feature = "mqtt-dual-broker"))]
    async fn enqueue_publish_bulk(
        &self,
        operation: &'static str,
        topic: &str,
        qos: QoS,
        retain: bool,
        payload: Vec<u8>,
    ) -> Result<(), String> {
        if !publish_fits_our_limit(operation, topic, payload.len()) {
            return Err(format!(
                "packet exceeds our own MQTT limit of {} bytes",
                MAX_MQTT_PACKET_BYTES
            ));
        }
        self.client
            .try_publish(topic, qos, retain, payload)
            .map_err(|_| format!("{operation} MQTT channel is full; bulk frame dropped"))
    }

    #[cfg(feature = "mqtt-dual-broker")]
    async fn enqueue_publish(
        &self,
        operation: &'static str,
        topic: &str,
        qos: QoS,
        retain: bool,
        payload: Vec<u8>,
    ) -> Result<(), String> {
        self.enqueue_publish_to_targets(
            operation,
            topic,
            qos,
            retain,
            payload,
            self.active_brokers(),
            false,
            false,
        )
        .await
        .map(|_| ())
    }

    /// Публикация служебного потока без 5-секундного ожидания (двойной брокер).
    /// Обе ноги идут через `try_publish`: ни одна не ждёт освобождения канала.
    #[cfg(feature = "mqtt-dual-broker")]
    async fn enqueue_publish_bulk(
        &self,
        operation: &'static str,
        topic: &str,
        qos: QoS,
        retain: bool,
        payload: Vec<u8>,
    ) -> Result<(), String> {
        self.enqueue_publish_to_targets(
            operation,
            topic,
            qos,
            retain,
            payload,
            self.active_brokers(),
            false,
            true,
        )
        .await
        .map(|_| ())
    }

    #[cfg(feature = "mqtt-dual-broker")]
    fn primary_active(&self) -> bool {
        self.primary_connection.is_ready()
            && self.eventloop_task.as_ref().map(|task| !task.is_finished()).unwrap_or(false)
    }

    #[cfg(feature = "mqtt-dual-broker")]
    fn secondary_active(&self) -> bool {
        !self.secondary_duplicates_primary
            && self.secondary_connection.is_ready()
            && self.secondary_eventloop_task.as_ref().map(|task| !task.is_finished()).unwrap_or(false)
    }

    #[cfg(feature = "mqtt-dual-broker")]
    fn active_brokers(&self) -> MqttBrokerSet {
        MqttBrokerSet::from_active_sessions(self.primary_active(), self.secondary_active())
    }

    #[cfg(feature = "mqtt-dual-broker")]
    async fn enqueue_publish_to_targets(
        &self,
        operation: &'static str,
        topic: &str,
        qos: QoS,
        retain: bool,
        payload: Vec<u8>,
        targets: MqttBrokerSet,
        allow_inactive_targets: bool,
        bulk: bool,
    ) -> Result<MqttFanoutOutcome, String> {
        if !publish_fits_our_limit(operation, topic, payload.len()) {
            return Err(format!(
                "packet exceeds our own MQTT limit of {} bytes",
                MAX_MQTT_PACKET_BYTES
            ));
        }
        let primary_requested = targets.contains(MqttBrokerId::Primary);
        let secondary_requested = targets.contains(MqttBrokerId::Secondary);
        let secondary_available = self.secondary_active();

        // Independent request queues: let both brokers use the same time
        // window instead of making the secondary wait for a stalled primary.
        // Still collect both outcomes; enqueue success is not delivery, and
        // dropping a pending future after the first success would lose fanout.
        let (primary_payload, secondary_payload) = match (primary_requested, secondary_requested) {
            (true, true) => (Some(payload.clone()), Some(payload)),
            (true, false) => (Some(payload), None),
            (false, true) => (None, Some(payload)),
            (false, false) => (None, None),
        };
        let (primary_result, secondary_result) = tokio::join!(
            async {
                let payload = primary_payload?;
                if bulk {
                    // Служебный поток не ждёт 5-секундное окно запроса: кадр
                    // уходит сразу или дропается без ступора — повтор накроет.
                    // Нога вторичного брокера и так всегда через try_publish,
                    // так что обе ноги bulk-пути не ждут. Личное сюда не
                    // попадает: оно идёт обычным путём и ждёт подтверждения.
                    Some(
                        self.client
                            .try_publish(topic, qos, retain, payload)
                            .map_err(|_| MqttRequestError::ChannelFull { operation }),
                    )
                } else {
                    Some(await_mqtt_request(
                        operation,
                        MQTT_REQUEST_ENQUEUE_TIMEOUT,
                        self.client.publish(topic, qos, retain, payload),
                    ).await)
                }
            },
            async {
                let payload = secondary_payload?;
                // Дубль того же брокера не публикует: две копии кадра не
                // помогают доставке, но удваивают трафик и квитанции
                // (отчёт 2026-11-25 13:42).
                if self.secondary_duplicates_primary {
                    return None;
                }
                if !secondary_available && !allow_inactive_targets {
                    return None;
                }
                // Non-blocking on purpose: the secondary carries a duplicate,
                // and a wedged secondary EventLoop (rumqttc select() gate
                // closed on 100 unacked QoS1 publishes or a stuck pkid
                // collision — v561 morning report, every publish waited the
                // full 5 s) must not stall the relay pump. `publish()` would
                // wait for channel space; `try_publish()` drops the duplicate
                // instantly with the same delivery outcome (a timed-out
                // request never entered the channel either) while the primary
                // carries on. rumqttc 0.25 wraps the refusal without its
                // kind, but with a live task (checked above) and our
                // constant-format topics any refusal is effectively a full
                // channel. The primary below keeps the blocking wait: it is
                // the delivery path, and dropping there would lose messages.
                Some(
                    self.secondary_client
                        .try_publish(topic, qos, retain, payload)
                        .map_err(|_| MqttRequestError::ChannelFull { operation }),
                )
            },
        );

        let mut queued = MqttBrokerSet::EMPTY;
        let mut failures = Vec::with_capacity(2);
        if let Some(result) = primary_result {
            self.record_request_result(&result);
            match result {
                Ok(()) => queued = queued.union(MqttBrokerSet::PRIMARY),
                Err(error) => failures.push(format!("primary={error}")),
            }
        }
        if let Some(result) = secondary_result {
            self.record_secondary_request_result(&result);
            match result {
                Ok(()) => queued = queued.union(MqttBrokerSet::SECONDARY),
                Err(error) => failures.push(format!("secondary={error}")),
            }
        } else if secondary_requested {
            failures.push("secondary=not_ready".to_string());
        }

        let outcome = MqttFanoutOutcome::new(targets, queued);
        if !outcome.queued_any() {
            return Err(format!(
                "MQTT fanout request failed operation={} targets={} failures={}",
                operation,
                targets.len(),
                failures.join(",")
            ));
        }
        if !outcome.all_attempted_queued() {
            let seen = MQTT_FANOUT_FAILURES.fetch_add(1, Ordering::Relaxed) + 1;
            if should_log_bounded_counter(seen) {
                tracing::warn!(
                    "MQTT FANOUT DEGRADED: operation={} attempted={} queued={} failures={} total={}",
                    operation,
                    outcome.attempted.len(),
                    outcome.queued.len(),
                    failures.join(","),
                    seen
                );
            }
        } else {
            // Успешная постановка в очередь — самый частый случай (18 282
            // пересылки за 1 ч 45 мин в отчёте `сервер7`, 2026-11-21), и она
            // не сообщает ничего, кроме «канал работает». Пишем первую и
            // дальше степени двойки; отказы и деградация — всегда.
            let seen = MQTT_FANOUT_LOGGED.fetch_add(1, Ordering::Relaxed) + 1;
            if should_log_bounded_counter(seen) {
                tracing::info!(
                    "MQTT FANOUT QUEUED: operation={} brokers={} max_fanout=2 total={}",
                    operation,
                    outcome.queued.len(),
                    seen
                );
            }
        }
        Ok(outcome)
    }

    /// Подписаться на темы этой сессии: широкий `p2pm2/#` при включённом
    /// «Я сервер», иначе — только свои (см. [subscription_topics]).
    async fn subscribe_primary_topics(&self) -> Result<(), String> {
        let topics = subscription_topics(&self.node_id, relay_wildcard_allowed());
        let wide = topics.len() == 1;
        let operation = if wide {
            "primary wildcard subscribe"
        } else {
            "primary scoped subscribe"
        };
        for topic in &topics {
            self.enqueue_subscribe(operation, topic, QoS::AtLeastOnce).await?;
        }
        tracing::info!(
            "MQTT: подписка {} ({} тем){}",
            if wide { "на все темы p2pm2/#" } else { "только на свои темы" },
            topics.len(),
            if wide { ": чужие сообщения берём на хранение" } else { ": чужое не приходит и не тратит лимит" }
        );
        Ok(())
    }

    /// Переключить охват подписки на живой сессии.
    ///
    /// Нужно, когда человек включает или выключает «Я сервер»: включать
    /// широкую подписку надо сразу, иначе телефон, ставший посредником, не
    /// увидит чужие сообщения до переподключения брокера. Обратный переход
    /// важнее для лимита: подписка на `p2pm2/#` снимается, и чужой поток
    /// перестаёт приходить через наш Worker.
    pub async fn apply_subscription_scope(&self, relay_wildcard: bool) -> Result<(), String> {
        let wanted = subscription_topics(&self.node_id, relay_wildcard);
        let unwanted = subscription_topics(&self.node_id, !relay_wildcard);
        for topic in &unwanted {
            if wanted.contains(topic) {
                continue;
            }
            if let Err(error) = await_mqtt_request(
                "unsubscribe",
                MQTT_REQUEST_ENQUEUE_TIMEOUT,
                self.client.unsubscribe(topic.clone()),
            )
            .await
            {
                tracing::warn!("MQTT: unsubscribe {} failed: {}", topic, error);
            }
        }
        for topic in &wanted {
            self.enqueue_subscribe("rescope subscribe", topic, QoS::AtLeastOnce).await?;
        }
        tracing::info!(
            "MQTT: охват подписки изменён на {}",
            if relay_wildcard { "все темы p2pm2/# (включено «Я сервер»)" } else { "только свои темы («Я сервер» выключен)" }
        );
        Ok(())
    }

    async fn enqueue_subscribe(
        &self,
        operation: &'static str,
        topic: &str,
        qos: QoS,
    ) -> Result<(), String> {
        let result = await_mqtt_request(
            operation,
            MQTT_REQUEST_ENQUEUE_TIMEOUT,
            self.client.subscribe(topic, qos),
        )
        .await;
        self.record_request_result(&result);
        result.map_err(|error| error.to_string())
    }

    fn record_request_result<T>(&self, result: &Result<T, MqttRequestError>) {
        if let Err(error) = result {
            if error.is_timeout() {
                self.liveness.mark_request_timeout();
            } else {
                self.liveness.mark_request_error();
            }
            // Счётчик отказов живёт в liveness, поэтому частота строки ни на что
            // не влияет: подробный журнал — первый отказ и степени двойки.
            let seen = MQTT_REQUEST_FAIL_LOGGED.fetch_add(1, Ordering::Relaxed) + 1;
            if should_log_bounded_counter(seen) {
                if error.is_timeout() {
                    tracing::warn!("MQTT REQUEST TIMEOUT: {} total={}", error, seen);
                } else {
                    tracing::warn!("MQTT REQUEST ERROR: {} total={}", error, seen);
                }
            }
        }
    }

    #[cfg(feature = "mqtt-dual-broker")]
    async fn enqueue_secondary_subscribe(&self) -> Result<(), String> {
        if self.secondary_duplicates_primary {
            return Ok(());
        }
        let mut outcome: Result<(), String> = Ok(());
        for topic in subscription_topics(&self.node_id, relay_wildcard_allowed()) {
            let result = await_mqtt_request(
                "secondary subscribe",
                MQTT_REQUEST_ENQUEUE_TIMEOUT,
                self.secondary_client.subscribe(topic.clone(), QoS::AtLeastOnce),
            )
            .await;
            self.record_secondary_request_result(&result);
            if let Err(error) = result {
                outcome = Err(error.to_string());
                break;
            }
        }
        outcome
    }

    /// A broker can become ready after the initial announcement or reconnect
    /// independently. Preserve a fresh observation's time; if it is old,
    /// announce the connected process without re-advertising its old address.
    #[cfg(feature = "mqtt-dual-broker")]
    async fn refresh_presence(&self, target: MqttBrokerSet) {
        let cached = self.last_presence.lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner()).clone();
        let Some(cached) = cached else { return; };
        let Some(payload) = cached.replay_at(&self.node_id, crate::storage::models::now_ms()) else { return; };
        let topic = format!("p2pm2/presence/{}", self.node_id);
        if let Err(error) = self.enqueue_publish_to_targets(
            "presence reconnect refresh", &topic, QoS::AtLeastOnce, true,
            payload.into_bytes(), target, false, false,
        ).await {
            tracing::warn!("MQTT: presence reconnect refresh request failed: {}", error);
        }
    }

    #[cfg(feature = "mqtt-dual-broker")]
    fn record_secondary_request_result<T>(&self, result: &Result<T, MqttRequestError>) {
        if let Err(error) = result {
            if error.is_timeout() {
                self.secondary_liveness.mark_request_timeout();
                let seen = MQTT_SECONDARY_TIMEOUT_LOGGED.fetch_add(1, Ordering::Relaxed) + 1;
                if should_log_bounded_counter(seen) {
                    tracing::warn!(
                        "MQTT SECONDARY REQUEST TIMEOUT: broker=secondary {} total={}",
                        error,
                        seen
                    );
                }
            } else if error.is_channel_full() {
                // Dropped duplicate on a lagging secondary: expected during an
                // inflight wedge, so the warn is bounded to the first and the
                // powers of two — a line per publish would be the same storm
                // the timeouts were. The error counter still moves, so a wedge
                // reads as errors>0 with timeouts=0 in the liveness snapshot.
                let total = MQTT_SECONDARY_LAG_DROPS.fetch_add(1, Ordering::Relaxed) + 1;
                self.secondary_liveness.mark_request_error();
                if should_log_bounded_counter(total) {
                    tracing::warn!(
                        "MQTT SECONDARY LAGGING: broker=secondary {} total_dropped={}",
                        error,
                        total
                    );
                }
            } else {
                self.secondary_liveness.mark_request_error();
                tracing::warn!("MQTT SECONDARY REQUEST ERROR: broker=secondary {}", error);
            }
        }
    }

    pub async fn publish_presence(
        &self, display_name: &str, public_addr: Option<&str>, is_relay: bool,
    ) -> Result<(), String> {
        // Поля 5 и 6 добавлены поверх старого формата, поэтому прежние сборки
        // читают первые четыре и не ломаются. Версия позволяет отбрасывать
        // сведения от слишком старых узлов, отметка времени - протухшие
        // объявления, которые брокер хранит вечно.
        let sent_at_ms = crate::storage::models::now_ms();
        let payload = presence_payload(
            &self.node_id, display_name, public_addr, is_relay, sent_at_ms,
        );
        #[cfg(feature = "mqtt-dual-broker")]
        if !self.ephemeral {
            *self.last_presence.lock().unwrap_or_else(|poisoned| poisoned.into_inner()) =
                Some(CachedPresence { payload: payload.clone(), display_name: display_name.to_string(), sent_at_ms });
        }
        let topic = format!("p2pm2/presence/{}", self.node_id);
        self.enqueue_publish(
            "presence publish",
            &topic,
            QoS::AtLeastOnce,
            true,
            payload.into_bytes(),
        )
        .await
    }

    pub async fn subscribe(&mut self) -> Result<(), String> {
        // EventLoop должен поллиться непрерывно. Старый timeout(1s) отменял
        // eventloop.poll() именно в момент reconnect-backoff, поэтому после возврата
        // сети клиент больше не подключался. Отдельная задача не отменяет poll;
        // основной цикл получает refreshable события через bounded channel, а delivery-bearing
        // события — через отдельный core-owned bounded inbox.
        let mut eventloop = self
            .eventloop
            .take()
            .ok_or_else(|| "MQTT event loop already started".to_string())?;
        let event_tx = self
            .event_tx
            .take()
            .ok_or_else(|| "MQTT event channel unavailable".to_string())?;
        let (eventloop_exit_tx, mut eventloop_exit_rx) = oneshot::channel::<String>();
        let eventloop_liveness = Arc::clone(&self.liveness);
        let eventloop_shared_state = Arc::clone(&self.shared_state);
        let eventloop_primary_connection = Arc::clone(&self.primary_connection);
        #[cfg(feature = "mqtt-dual-broker")]
        let eventloop_rebuild_requested = Arc::clone(&self.primary_rebuild_requested);
        let watchdog_liveness = Arc::clone(&self.liveness);
        let watchdog_shutdown_requested = Arc::clone(&self.shutdown_requested);

        #[cfg(feature = "mqtt-dual-broker")]
        let secondary_event_tx = event_tx.clone();
        #[cfg(feature = "mqtt-dual-broker")]
        let secondary_shared_state = Arc::clone(&self.shared_state);
        #[cfg(feature = "mqtt-dual-broker")]
        let secondary_liveness = Arc::clone(&self.secondary_liveness);
        #[cfg(feature = "mqtt-dual-broker")]
        let secondary_connection = Arc::clone(&self.secondary_connection);
        #[cfg(feature = "mqtt-dual-broker")]
        let eventloop_primary_for_secondary = Arc::clone(&self.primary_connection);
        // Второй цикл поднимается только для НАСТОЯЩЕГО резерва. Когда адрес
        // совпадает с основным (`secondary_duplicates_primary`), eventloop не
        // создаётся вовсе: иначе та же `p2pm2/presence` с тем же LWT жила бы
        // во второй сессии, и её обрыв гасил бы retained-присутствие живой
        // основной (см. `MQTT SECONDARY STATUS: state=standby`).
        #[cfg(feature = "mqtt-dual-broker")]
        if let Some(mut secondary_eventloop) = self.secondary_eventloop.take() {
            self.secondary_eventloop_task = Some(tokio::spawn(async move {
                let mut reconnect_backoff_secs = 1u64;
                let mut connected_at: Option<Instant> = None;
                let mut reconnect_generation = RECONNECT_WAKE.generation();
                let mut has_connected_once = false;
                loop {
                    let inbox_permit = if has_connected_once {
                        let waited = secondary_shared_state.loss_intolerant_inbox.is_full();
                        if waited {
                            let pending = secondary_shared_state.loss_intolerant_inbox.len();
                            let total_waits =
                                secondary_liveness.mark_loss_intolerant_backpressure();
                            if should_log_bounded_counter(total_waits) {
                                tracing::warn!(
                                    "MQTT SECONDARY BACKPRESSURE: broker=secondary total={} pending={} capacity={}",
                                    total_waits,
                                    pending,
                                    secondary_shared_state.loss_intolerant_inbox.capacity()
                                );
                            }
                        }
                        let permit = secondary_shared_state
                            .loss_intolerant_inbox
                            .reserve_owned()
                            .await;
                        if waited {
                            secondary_liveness.mark_loss_intolerant_capacity_available();
                        }
                        Some(permit)
                    } else {
                        None
                    };

                    secondary_liveness.mark_poll_started();
                    let poll_result = secondary_eventloop.poll().await;
                    secondary_liveness.mark_poll_completed();
                    match poll_result {
                        Ok(Event::Incoming(Packet::Publish(publish))) => {
                            reconnect_backoff_secs = settled_backoff(reconnect_backoff_secs, connected_at);
                            let topic = publish.topic;
                            let payload = publish.payload;
                            if let Err(reason) = forward_incoming_publish(
                                "secondary",
                                topic,
                                payload.as_ref(),
                                inbox_permit,
                                &secondary_event_tx,
                                &secondary_shared_state,
                                &secondary_liveness,
                            )
                            .await
                            {
                                secondary_connection.disconnected();
                                crate::network::mqtt_secondary_diagnostics::stopped();
                                tracing::error!(
                                    "MQTT SECONDARY STATUS: broker=secondary state=stopped reason={}",
                                    reason
                                );
                                break;
                            }
                        }
                        Ok(Event::Incoming(Packet::ConnAck(_))) => {
                            crate::engine::outgoing_activity::POWER_COUNTERS
                                .mqtt_connacks
                                .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                            reconnect_backoff_secs = settled_backoff(reconnect_backoff_secs, connected_at);
                            if reconnect_backoff_secs > 1 {
                                crate::engine::outgoing_activity::POWER_COUNTERS
                                    .mqtt_flap_damps
                                    .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                            }
                            connected_at = Some(Instant::now());
                            has_connected_once = true;
                            let connection_token = secondary_connection.connected();
                            crate::network::mqtt_secondary_diagnostics::connected();
                            secondary_liveness.mark_connack();
                            mqtt_link_mark_connack();
                            secondary_liveness.mark_forwarding();
                            if secondary_event_tx
                                .send(MqttNotification::SecondaryConnectionAcknowledged(connection_token))
                                .await
                                .is_err()
                            {
                                crate::network::mqtt_secondary_diagnostics::reason_channel();
                                crate::network::mqtt_secondary_diagnostics::stopped();
                                tracing::error!(
                                    "MQTT SECONDARY STATUS: broker=secondary state=stopped reason=notification_channel_closed"
                                );
                                break;
                            }
                            secondary_liveness.mark_notification_forwarded();
                            let snapshot = secondary_liveness.snapshot();
                            tracing::info!(
                                "MQTT SECONDARY STATUS: broker=secondary state=connected connacks={} polls={}/{} poll_errors={} mode=dual_publish max_fanout=2",
                                snapshot.connacks,
                                snapshot.polls_completed,
                                snapshot.polls_started,
                                snapshot.poll_errors
                            );
                        }
                        Ok(_) => {
                            reconnect_backoff_secs = settled_backoff(reconnect_backoff_secs, connected_at);
                        }
                        Err(error) => {
                            secondary_connection.disconnected();
                            crate::network::mqtt_secondary_diagnostics::backoff();
                            // Не затираем последнюю ошибку основного брокера, если основной
                            // канал сейчас жив: вторичный TCP (1883) на мобильной сети часто
                            // режется оператором, и эта помеха не должна выглядеть в настройках
                            // как отказ основного соединения.
                            //
                            // Отказ самого моста (HTTP 500/4xx на рукопожатии) — другое
                            // дело: он означает, что резервного канала сейчас не будет
                            // вообще. Об этом стоит сказать один раз в журнал, но не в
                            // строку состояния связи: основной канал в это время работает,
                            // и человек не должен читать «ошибка» рядом с «на связи».
                            let server_failure = secondary_error_is_server_failure(&error.to_string());
                            // Причина в строку состояния — фиксированным кодом, без
                            // адреса и текста ошибки. Отчёту `server67` (2026-12-18)
                            // не было видно, почему резерв висел в `starting`; теперь
                            // `wss/backoff reason=network` это объясняет.
                            if server_failure {
                                crate::network::mqtt_secondary_diagnostics::reason_bridge();
                            } else {
                                crate::network::mqtt_secondary_diagnostics::reason_network();
                            }
                            if !eventloop_primary_for_secondary.is_ready() {
                                mqtt_link_set_error(format!("вторичный: {}", error));
                            } else if server_failure {
                                let total = MQTT_SECONDARY_SERVER_FAILURES
                                    .fetch_add(1, Ordering::Relaxed)
                                    + 1;
                                if should_log_bounded_counter(total) {
                                    tracing::warn!(
                                        "MQTT SECONDARY STATUS: broker=secondary state=backoff reason=bridge_unavailable total={} primary=ready (основной канал работает; резервный вернётся сам)",
                                        total
                                    );
                                }
                            }
                            secondary_liveness.mark_poll_error();
                            secondary_liveness.mark_backoff();
                            let retry_in = next_secondary_backoff(
                                reconnect_backoff_secs,
                                server_failure,
                            );
                            // Строка на каждую попытку — это тот же шум, что и
                            // `MQTT IN` на каждый кадр: в отчётах четырёх
                            // телефонов (2026-11-21) она шла каждые 30 секунд
                            // часами. Пишем первую, степени двойки и каждую смену
                            // характера ошибки (сеть ↔ отказ моста).
                            let backoff_seen = MQTT_SECONDARY_BACKOFF_LOGGED
                                .fetch_add(1, Ordering::Relaxed)
                                + 1;
                            if should_log_bounded_counter(backoff_seen) {
                                tracing::warn!(
                                    "MQTT SECONDARY STATUS: broker=secondary state=backoff retry_in={}s total={} error={}",
                                    retry_in,
                                    backoff_seen,
                                    error
                                );
                            }
                            RECONNECT_WAKE.wait(retry_in, &mut reconnect_generation).await;
                            crate::network::mqtt_secondary_diagnostics::starting();
                            // Сетевые ошибки идут обычной лестницей (1, 2, 4 … 30 с),
                            // отказ моста сразу начинается с удвоенной и растёт до
                            // MQTT_SECONDARY_SERVER_FAILURE_BACKOFF_MAX_SECS: штурм
                            // сломанного Worker каждые 30 с — лишние рукопожатия и
                            // пробуждения радио без единого шанса на успех.
                            reconnect_backoff_secs = if server_failure {
                                retry_in
                            } else {
                                next_reconnect_backoff(reconnect_backoff_secs)
                            };
                        }
                    }
                }
                secondary_connection.disconnected();
                crate::network::mqtt_secondary_diagnostics::stopped();
                secondary_liveness.mark_stopped();
            }));
        }

        self.eventloop_task = Some(tokio::spawn(async move {
            let mut reconnect_backoff_secs = 1u64;
            let mut connected_at: Option<Instant> = None;
            let mut reconnect_generation = RECONNECT_WAKE.generation();
            let mut has_connected_once = false;
            let exit_reason = loop {
                // Стабильный мост - сеть могла смениться (Wi-Fi). Раз в десять
                // минут пробуем прямой TCP настоящим рукопожатием: ответил
                // дважды подряд - возвращаемся (это же снимает «расщепление
                // роя», когда мостовые и прямые телефоны на разных брокерах).
                if MQTT_WSS_ACTIVE.load(Ordering::Relaxed)
                    && MQTT_PREFER_WSS.load(Ordering::Relaxed)
                {
                    let now_ms = unix_ms();
                    let due = now_ms.saturating_sub(
                        MQTT_LAST_DIRECT_PROBE_MS.load(Ordering::Relaxed),
                    ) >= MQTT_DIRECT_PROBE_EVERY_MS;
                    if due {
                        MQTT_LAST_DIRECT_PROBE_MS.store(now_ms, Ordering::Relaxed);
                        if let Some((probe_host, probe_port)) = MQTT_BROKERS.first().copied() {
                            let answered = crate::network::multi_broker::probe_broker(
                                probe_host,
                                probe_port,
                            )
                            .await;
                            let streak = if answered {
                                MQTT_DIRECT_PROBE_STREAK.fetch_add(1, Ordering::Relaxed) + 1
                            } else {
                                MQTT_DIRECT_PROBE_STREAK.store(0, Ordering::Relaxed);
                                0
                            };
                            if answered && streak >= MQTT_DIRECT_PROBE_STREAK_REQUIRED {
                                MQTT_DIRECT_PROBE_STREAK.store(0, Ordering::Relaxed);
                                MQTT_PREFER_WSS.store(false, Ordering::Relaxed);
                                MQTT_WSS_STABLE_SINCE_MS.store(0, Ordering::Relaxed);
                                tracing::info!(
                                    "MQTT FAILOVER REVIEW: прямой {}:{} отвечает на CONNACK - запрошен переход с моста",
                                    probe_host,
                                    probe_port
                                );
                                // With two brokers, don't kill a functioning path just
                                // to change modes. Retry the current primary, and only
                                // rebuild the session if no broker remains usable.
                                #[cfg(feature = "mqtt-dual-broker")]
                                eventloop_rebuild_requested.store(true, Ordering::Release);
                                #[cfg(not(feature = "mqtt-dual-broker"))]
                                break "direct TCP answering again after WSS failover; retrying direct"
                                    .to_string();
                            }
                        }
                    }
                    let stable_since = MQTT_WSS_STABLE_SINCE_MS.load(Ordering::Relaxed);
                    if stable_since > 0
                        && now_ms.saturating_sub(stable_since) >= MQTT_WSS_REVIEW_AFTER_MS
                    {
                        MQTT_WSS_STABLE_SINCE_MS.store(0, Ordering::Relaxed);
                        MQTT_PREFER_WSS.store(false, Ordering::Relaxed);
                        tracing::info!(
                            "MQTT FAILOVER REVIEW: wss стабилен {} мин - запрошен переход на прямой TCP",
                            MQTT_WSS_REVIEW_AFTER_MS / 60000
                        );
                        #[cfg(feature = "mqtt-dual-broker")]
                        eventloop_rebuild_requested.store(true, Ordering::Release);
                        #[cfg(not(feature = "mqtt-dual-broker"))]
                        break "WSS stable for review interval; retrying direct TCP".to_string();
                    }
                }
                // The first ConnAck remains pollable even with inherited pending events. After it,
                // reserve one core-owned slot before each poll. A critical packet transfers that
                // permit into the queue; all other packet types release it at the end of the arm.
                let inbox_permit = if has_connected_once {
                    let waited = eventloop_shared_state.loss_intolerant_inbox.is_full();
                    if waited {
                        let pending = eventloop_shared_state.loss_intolerant_inbox.len();
                        let total_waits = eventloop_liveness.mark_loss_intolerant_backpressure();
                        if should_log_bounded_counter(total_waits) {
                            tracing::warn!(
                                "MQTT LOSS-INTOLERANT BACKPRESSURE: total={} pending={} capacity={}",
                                total_waits,
                                pending,
                                eventloop_shared_state.loss_intolerant_inbox.capacity()
                            );
                        }
                    }
                    // Ожидание свободного места НЕ должно быть невидимым и
                    // бесконечным. Отчёт 2026-12-06 11:57 (Samsung): цикл
                    // простоял в фазе Idle 685071 мс (11.4 мин), после чего
                    // ядро перезапустило сессию по eventloop_stalled. Здесь
                    // нет ни одного другого `await` без таймаута: `poll()`
                    // ограничен keepalive, проба брокера — 6 с. Значит стояли
                    // именно в reserve_owned(), пока ядро не разобрало
                    // очередь (оно в этот момент обрабатывало сообщение).
                    //
                    // Таймаут делает ожидание видимым: фаза переходит в
                    // LossIntolerantBackpressure, сторож видит возраст фазы,
                    // а по истечении цикла мы просто не берём permit и идём
                    // поллить без него — потерять кадр это не может, потому
                    // что без permit критический пакет не переносится в
                    // очередь (см. push_reserved/push_owned_bounded).
                    let permit = match tokio::time::timeout(
                        MQTT_LOSS_INTOLERANT_RESERVE_WAIT,
                        eventloop_shared_state.loss_intolerant_inbox.reserve_owned(),
                    )
                    .await
                    {
                        Ok(permit) => Some(permit),
                        Err(_) => {
                            let total = eventloop_liveness.mark_loss_intolerant_reserve_timeout();
                            if should_log_bounded_counter(total) {
                                tracing::warn!(
                                    "MQTT LOSS-INTOLERANT RESERVE TIMEOUT: total={} pending={} capacity={}; polling without permit",
                                    total,
                                    eventloop_shared_state.loss_intolerant_inbox.len(),
                                    eventloop_shared_state.loss_intolerant_inbox.capacity()
                                );
                            }
                            None
                        }
                    };
                    if waited {
                        eventloop_liveness.mark_loss_intolerant_capacity_available();
                    }
                    // `None` значит «места нет дольше бюджета»: poll() всё
                    // равно нужен, иначе цикл не увидит пинги и разрыв. Тип
                    // `Option<OwnedPermit>` сохранён — пустой permit не
                    // подделывается.
                    permit
                } else {
                    None
                };

                eventloop_liveness.mark_poll_started();
                let poll_result = eventloop.poll().await;
                eventloop_liveness.mark_poll_completed();

                match poll_result {
                    Ok(Event::Incoming(Packet::Publish(publish))) => {
                        reconnect_backoff_secs = settled_backoff(reconnect_backoff_secs, connected_at);
                        MQTT_POLL_ERROR_STREAK.store(0, Ordering::Relaxed);
                        if MQTT_WSS_ACTIVE.load(Ordering::Relaxed) {
                            let _ = MQTT_WSS_STABLE_SINCE_MS.compare_exchange(
                                0,
                                unix_ms(),
                                Ordering::Relaxed,
                                Ordering::Relaxed,
                            );
                        }
                        let topic = publish.topic;
                        let payload = publish.payload;
                        if let Err(reason) = forward_incoming_publish(
                            "primary",
                            topic,
                            payload.as_ref(),
                            inbox_permit,
                            &event_tx,
                            &eventloop_shared_state,
                            &eventloop_liveness,
                        )
                        .await
                        {
                            break reason.to_string();
                        }
                    }
                    Ok(Event::Incoming(Packet::ConnAck(_))) => {
                        crate::engine::outgoing_activity::POWER_COUNTERS
                            .mqtt_connacks
                            .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                        reconnect_backoff_secs = settled_backoff(reconnect_backoff_secs, connected_at);
                        if reconnect_backoff_secs > 1 {
                            crate::engine::outgoing_activity::POWER_COUNTERS
                                .mqtt_flap_damps
                                .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                        }
                        connected_at = Some(Instant::now());
                        MQTT_POLL_ERROR_STREAK.store(0, Ordering::Relaxed);
                        if MQTT_WSS_ACTIVE.load(Ordering::Relaxed) {
                            let _ = MQTT_WSS_STABLE_SINCE_MS.compare_exchange(
                                0,
                                unix_ms(),
                                Ordering::Relaxed,
                                Ordering::Relaxed,
                            );
                        }
                        let connection_token = eventloop_primary_connection.connected();
                        #[cfg(feature = "mqtt-dual-broker")]
                        if eventloop_rebuild_requested.swap(false, Ordering::AcqRel) {
                            // The existing primary path recovered before a full
                            // rebuild. Keep its actual mode as the preference.
                            MQTT_PREFER_WSS.store(MQTT_WSS_ACTIVE.load(Ordering::Relaxed), Ordering::Relaxed);
                        }
                        eventloop_liveness.mark_connack();
                        mqtt_link_mark_connack();
                        // Ошибка вторичного канала не описывает связь, пока
                        // основной жив: снимаем её здесь, иначе одна неудача
                        // резервного моста висит в «Логах» часами.
                        mqtt_link_clear_secondary_error();
                        eventloop_liveness.mark_forwarding();
                        if event_tx
                            .send(MqttNotification::ConnectionAcknowledged(connection_token))
                            .await
                            .is_err()
                        {
                            break "core notification channel closed while forwarding ConnAck"
                                .to_string();
                        }
                        eventloop_liveness.mark_notification_forwarded();
                        has_connected_once = true;
                    }
                    Ok(_) => {
                        reconnect_backoff_secs = settled_backoff(reconnect_backoff_secs, connected_at);
                        MQTT_POLL_ERROR_STREAK.store(0, Ordering::Relaxed);
                        if MQTT_WSS_ACTIVE.load(Ordering::Relaxed) {
                            let _ = MQTT_WSS_STABLE_SINCE_MS.compare_exchange(
                                0,
                                unix_ms(),
                                Ordering::Relaxed,
                                Ordering::Relaxed,
                            );
                        }
                    }
                    Err(e) => {
                        eventloop_primary_connection.disconnected();
                        eventloop_liveness.mark_poll_error();
                        eventloop_liveness.mark_backoff();
                        mqtt_link_set_error(e.to_string());
                        // Фейловер tcp <-> wss: серия ошибок подряд означает,
                        // что сеть режет выбранный путь (рукопожатие при этом
                        // может проходить - так делают белые списки/DPI).
                        let streak = MQTT_POLL_ERROR_STREAK.fetch_add(1, Ordering::Relaxed) + 1;
                        let wss_now = MQTT_WSS_ACTIVE.load(Ordering::Relaxed);
                        if !wss_now && streak >= MQTT_FAILOVER_TCP_ERRORS &&
                            (cfg!(feature = "mqtt-dual-broker") || !MQTT_PREFER_WSS.load(Ordering::Relaxed)) {
                            MQTT_PREFER_WSS.store(true, Ordering::Relaxed);
                            mqtt_link_set_mode(
                                "wss-мост relay-домена (сеть режет прямой TCP - переход)".to_string(),
                            );
                            tracing::error!(
                                "MQTT FAILOVER: {} ошибок poll подряд на прямом TCP - запрошен переход на wss-мост",
                                streak
                            );
                            #[cfg(feature = "mqtt-dual-broker")]
                            eventloop_rebuild_requested.store(true, Ordering::Release);
                            #[cfg(not(feature = "mqtt-dual-broker"))]
                            break "TCP path cut by network (consecutive poll errors); failing over to WSS bridge".to_string();
                        }
                        if wss_now && streak >= MQTT_FAILOVER_WSS_ERRORS {
                            MQTT_PREFER_WSS.store(false, Ordering::Relaxed);
                            MQTT_WSS_STABLE_SINCE_MS.store(0, Ordering::Relaxed);
                            tracing::error!(
                                "MQTT FAILOVER: {} ошибок poll подряд на WSS-мосте - запрошен переход на прямой TCP",
                                streak
                            );
                            #[cfg(feature = "mqtt-dual-broker")]
                            eventloop_rebuild_requested.store(true, Ordering::Release);
                            #[cfg(not(feature = "mqtt-dual-broker"))]
                            break "WSS bridge path failing (consecutive poll errors); retrying direct TCP".to_string();
                        }
                        tracing::warn!(
                            "MQTT error: {}{}; retrying in {}s (streak {})",
                            e,
                            mqtt_error_hint(&e),
                            reconnect_backoff_secs,
                            streak
                        );
                        RECONNECT_WAKE.wait(reconnect_backoff_secs, &mut reconnect_generation).await;
                        reconnect_backoff_secs = next_reconnect_backoff(reconnect_backoff_secs);
                    }
                }
            };

            eventloop_primary_connection.disconnected();
            eventloop_liveness.mark_stopped();
            tracing::error!("MQTT: event loop stopped: {}", exit_reason);
            let _ = eventloop_exit_tx.send(exit_reason);
        }));

        self.eventloop_watchdog_task = Some(tokio::spawn(async move {
            let mut ticker = tokio::time::interval(MQTT_LIVENESS_WATCHDOG_INTERVAL);
            ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
            ticker.tick().await;

            let mut last_heartbeat = Instant::now();
            let mut last_stall_warning: Option<Instant> = None;

            loop {
                tokio::select! {
                    exit_result = &mut eventloop_exit_rx => {
                        let snapshot = watchdog_liveness.snapshot();
                        match exit_result {
                            Ok(reason) => tracing::error!(
                                "MQTT LIVENESS: EventLoop task exited: reason={} phase={} polls={}/{} incoming={} connacks={} forwarded={} best_effort_drops={} loss_intolerant_buffered={} loss_intolerant_pending={} loss_intolerant_backpressure={} poll_errors={} request_timeouts={} request_errors={}",
                                reason,
                                snapshot.phase.as_str(),
                                snapshot.polls_completed,
                                snapshot.polls_started,
                                snapshot.incoming_publishes,
                                snapshot.connacks,
                                snapshot.notifications_forwarded,
                                snapshot.best_effort_drops,
                                snapshot.loss_intolerant_buffered,
                                snapshot.loss_intolerant_pending,
                                snapshot.loss_intolerant_backpressure,
                                snapshot.poll_errors,
                                snapshot.request_timeouts,
                                snapshot.request_errors
                            ),
                            Err(_) if watchdog_shutdown_requested.load(Ordering::Acquire) => {
                                tracing::info!("MQTT LIVENESS: EventLoop task closed during requested shutdown")
                            }
                            Err(_) => tracing::error!(
                                "MQTT LIVENESS: EventLoop task ended without completion signal; possible panic/abort; phase={} phase_age_ms={} progress_age_ms={} polls={}/{} incoming={} connacks={} forwarded={} best_effort_drops={} loss_intolerant_buffered={} loss_intolerant_pending={} loss_intolerant_backpressure={} poll_errors={} request_timeouts={} request_errors={}",
                                snapshot.phase.as_str(),
                                snapshot.phase_age_ms(),
                                snapshot.progress_age_ms(),
                                snapshot.polls_completed,
                                snapshot.polls_started,
                                snapshot.incoming_publishes,
                                snapshot.connacks,
                                snapshot.notifications_forwarded,
                                snapshot.best_effort_drops,
                                snapshot.loss_intolerant_buffered,
                                snapshot.loss_intolerant_pending,
                                snapshot.loss_intolerant_backpressure,
                                snapshot.poll_errors,
                                snapshot.request_timeouts,
                                snapshot.request_errors
                            ),
                        }
                        break;
                    }
                    _ = ticker.tick() => {
                        let snapshot = watchdog_liveness.snapshot();
                        match assess_mqtt_liveness(snapshot, MQTT_LIVENESS_STALL_AFTER) {
                            MqttLivenessAssessment::Healthy => {
                                last_stall_warning = None;
                            }
                            MqttLivenessAssessment::Stalled { phase, stalled_for_ms } => {
                                let should_warn = last_stall_warning
                                    .map(|last| last.elapsed() >= MQTT_LIVENESS_WARNING_REPEAT)
                                    .unwrap_or(true);
                                if should_warn {
                                    tracing::warn!(
                                        "MQTT LIVENESS STALLED: phase={} phase_age_ms={} progress_age_ms={} polls={}/{} incoming={} connacks={} forwarded={} best_effort_drops={} loss_intolerant_buffered={} loss_intolerant_pending={} loss_intolerant_backpressure={} poll_errors={} request_timeouts={} request_errors={}",
                                        phase.as_str(),
                                        stalled_for_ms,
                                        snapshot.progress_age_ms(),
                                        snapshot.polls_completed,
                                        snapshot.polls_started,
                                        snapshot.incoming_publishes,
                                        snapshot.connacks,
                                        snapshot.notifications_forwarded,
                                        snapshot.best_effort_drops,
                                        snapshot.loss_intolerant_buffered,
                                        snapshot.loss_intolerant_pending,
                                        snapshot.loss_intolerant_backpressure,
                                        snapshot.poll_errors,
                                        snapshot.request_timeouts,
                                        snapshot.request_errors
                                    );
                                    last_stall_warning = Some(Instant::now());
                                }
                            }
                            MqttLivenessAssessment::Stopped => {
                                tracing::error!(
                                    "MQTT LIVENESS: probe reports stopped before task completion signal"
                                );
                            }
                        }

                        if last_heartbeat.elapsed() >= MQTT_LIVENESS_HEARTBEAT_INTERVAL {
                            tracing::info!(
                                "MQTT LIVENESS HEARTBEAT: phase={} phase_age_ms={} progress_age_ms={} polls={}/{} incoming={} connacks={} forwarded={} best_effort_drops={} loss_intolerant_buffered={} loss_intolerant_pending={} loss_intolerant_backpressure={} poll_errors={} request_timeouts={} request_errors={}",
                                snapshot.phase.as_str(),
                                snapshot.phase_age_ms(),
                                snapshot.progress_age_ms(),
                                snapshot.polls_completed,
                                snapshot.polls_started,
                                snapshot.incoming_publishes,
                                snapshot.connacks,
                                snapshot.notifications_forwarded,
                                snapshot.best_effort_drops,
                                snapshot.loss_intolerant_buffered,
                                snapshot.loss_intolerant_pending,
                                snapshot.loss_intolerant_backpressure,
                                snapshot.poll_errors,
                                snapshot.request_timeouts,
                                snapshot.request_errors
                            );
                            last_heartbeat = Instant::now();
                        }
                    }
                }
            }
        }));

        tracing::info!("MQTT: event loops started; awaiting any subscribed broker");
        self.await_initial_subscription().await?;

        // Clear any old retained presence before run_mqtt_transport publishes the
        // current presence. Ephemeral pairing sessions must not touch that topic: their
        // temporary connection is not the device's persistent presence.
        if !self.ephemeral {
            let topic = format!("p2pm2/presence/{}", self.node_id);
            if let Err(error) = self
                .enqueue_publish(
                    "retained presence clear",
                    &topic,
                    QoS::AtLeastOnce,
                    true,
                    Vec::new(),
                )
                .await
            {
                tracing::warn!("MQTT: retained presence clear request failed: {}", error);
            }
        }

        Ok(())
    }

    /// M3(c.2-r2): receipt получает отдельный retained topic, поэтому обычный ACK
    /// или gossip-summary больше не может перезаписать его до возвращения origin.
    pub async fn send_mesh_receipt(
        &self,
        origin_node_id: &str,
        msg_id: &str,
        payload: &str,
    ) -> Result<(), String> {
        let topic = mesh_receipt_topic(origin_node_id, msg_id)?;
        #[cfg(feature = "mqtt-dual-broker")]
        {
            let outcome = self
                .enqueue_publish_to_targets(
                    "mesh receipt publish",
                    &topic,
                    QoS::AtLeastOnce,
                    true,
                    payload.as_bytes().to_vec(),
                    self.active_brokers(),
                    false,
                    false,
                )
                .await?;
            let mut ledger = self
                .shared_state
                .retained_targets
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            ledger.record(msg_id, outcome.queued);
            return Ok(());
        }
        #[cfg(not(feature = "mqtt-dual-broker"))]
        {
            self.enqueue_publish(
                "mesh receipt publish",
                &topic,
                QoS::AtLeastOnce,
                true,
                payload.as_bytes().to_vec(),
            )
            .await
        }
    }

    /// Online relay nodes тоже должны удалить custody сразу после доставки.
    /// Cleanup fanout non-retained: не создаёт вечный retained мусор; offline
    /// relay в худшем случае удалит запись по исходному TTL.
    pub async fn send_mesh_cleanup_receipt(
        &self,
        msg_id: &str,
        payload: &str,
    ) -> Result<(), String> {
        let topic = mesh_cleanup_receipt_topic(msg_id)?;
        #[cfg(feature = "mqtt-dual-broker")]
        {
            self.enqueue_publish_to_targets(
                "mesh cleanup receipt publish",
                &topic,
                QoS::AtLeastOnce,
                false,
                payload.as_bytes().to_vec(),
                self.active_brokers(),
                false,
                false,
            )
            .await?;
            return Ok(());
        }
        #[cfg(not(feature = "mqtt-dual-broker"))]
        {
            self.enqueue_publish(
                "mesh cleanup receipt publish",
                &topic,
                QoS::AtLeastOnce,
                false,
                payload.as_bytes().to_vec(),
            )
            .await
        }
    }

    /// Только локальный origin имеет право очистить свой retained receipt.
    pub fn is_own_mesh_receipt_topic(&self, topic: &str, msg_id: &str) -> bool {
        mesh_receipt_topic(&self.node_id, msg_id)
            .map(|expected| expected == topic)
            .unwrap_or(false)
    }

    /// Совпадает ли входящий cleanup-topic с точным SHA-256 ключом `msg_id`.
    pub fn is_mesh_cleanup_receipt_topic(topic: &str, msg_id: &str) -> bool {
        mesh_cleanup_receipt_topic(msg_id)
            .map(|expected| expected == topic)
            .unwrap_or(false)
    }

    pub async fn clear_own_mesh_receipt(&self, msg_id: &str) -> Result<(), String> {
        let topic = mesh_receipt_topic(&self.node_id, msg_id)?;
        #[cfg(feature = "mqtt-dual-broker")]
        {
            let recorded_targets = {
                let ledger = self
                    .shared_state
                    .retained_targets
                    .lock()
                    .unwrap_or_else(|poisoned| poisoned.into_inner());
                ledger.targets(msg_id)
            };
            // The publishing phone's active-broker mask is not carried in the legacy-compatible
            // receipt envelope. Clearing the exact configured pair is a safe bounded superset and
            // prevents an offline secondary retained copy from surviving a primary-only cleanup.
            let targets = recorded_targets
                .union(MqttBrokerSet::PRIMARY)
                .union(MqttBrokerSet::SECONDARY);
            {
                let mut ledger = self
                    .shared_state
                    .retained_targets
                    .lock()
                    .unwrap_or_else(|poisoned| poisoned.into_inner());
                ledger.record(msg_id, targets);
            }
            let outcome = self
                .enqueue_publish_to_targets(
                    "mesh receipt clear",
                    &topic,
                    QoS::AtLeastOnce,
                    true,
                    Vec::new(),
                    targets,
                    true,
                    false,
                )
                .await?;
            if outcome.all_attempted_queued() {
                let mut ledger = self
                    .shared_state
                    .retained_targets
                    .lock()
                    .unwrap_or_else(|poisoned| poisoned.into_inner());
                ledger.remove(msg_id);
                return Ok(());
            }
            return Err(format!(
                "MQTT retained receipt clear pending: attempted={} queued={}",
                outcome.attempted.len(),
                outcome.queued.len()
            ));
        }
        #[cfg(not(feature = "mqtt-dual-broker"))]
        {
            self.enqueue_publish(
                "mesh receipt clear",
                &topic,
                QoS::AtLeastOnce,
                true,
                Vec::new(),
            )
            .await
        }
    }

    /// Publish one bounded control topic through the WSS/SOCKS-aware session.
    pub async fn publish_topic(
        &self,
        operation: &'static str,
        topic: &str,
        payload: &[u8],
        retain: bool,
    ) -> Result<(), String> {
        self.enqueue_publish(
            operation,
            topic,
            QoS::AtLeastOnce,
            retain,
            payload.to_vec(),
        )
        .await
    }

    /// M3(c.2-r3): relay, пересылаемый уже появившемуся recipient, должен быть live-only.
    /// Retained relay переживал receipt cleanup и повторно доставлялся после reconnect.
    pub async fn send_mesh_relay(&self, to_node_id: &str, payload: &str) -> Result<(), String> {
        let topic = format!("p2pm2/msg/{}", to_node_id);
        self.enqueue_publish(
            "mesh relay publish",
            &topic,
            QoS::AtLeastOnce,
            false,
            payload.as_bytes().to_vec(),
        )
        .await
    }

    /// Bulk-версия пересылки: QoS0 и без ожидания — для служебного потока
    /// (чужие gossip-копии, пробы, анонсы, повторы устаревшего). Так повторная
    /// раздача чужих копий не занимает ворота неподтверждённых публикаций и не
    /// задерживает личные сообщения (владелец 2026-12-23: «Нужно чтобы личные
    /// чаты отправлялись и принимались как самые главные»). Доставку несёт
    /// очередь отправителя, а не брокер: сессия эфемерная
    /// (`set_clean_session(true)`), QoS1 здесь всё равно ничего не хранит и
    /// только ест окно в 100 неподтверждённых публикаций. Личное и тревога
    /// идут обычным [`Self::send_mesh_relay`] (QoS1, подтверждение брокера).
    pub async fn send_mesh_relay_bulk(&self, to_node_id: &str, payload: &str) -> Result<(), String> {
        let topic = format!("p2pm2/msg/{}", to_node_id);
        self.enqueue_publish_bulk(
            "mesh relay bulk publish",
            &topic,
            QoS::AtMostOnce,
            false,
            payload.as_bytes().to_vec(),
        )
        .await
    }

    pub async fn send_message(&self, to_node_id: &str, payload: &str) -> Result<(), String> {
        let topic = format!("p2pm2/msg/{}", to_node_id);
        self.enqueue_publish(
            "message publish",
            &topic,
            QoS::AtLeastOnce,
            true,
            payload.as_bytes().to_vec(),
        )
        .await
    }

    /// GOSSIP: Broadcast known peers to all subscribers via p2pm2/gossip/broadcast
    pub async fn publish_gossip(&self, payload: &str) -> Result<(), String> {
        self.enqueue_publish(
            "gossip publish",
            "p2pm2/gossip/broadcast",
            QoS::AtLeastOnce,
            false,
            payload.as_bytes().to_vec(),
        )
        .await
    }

    pub async fn register_as_relay(&self, public_addr: &str) -> Result<(), String> {
        let payload = format!("{}|{}", self.node_id, public_addr);
        self.enqueue_publish(
            "relay registration publish",
            "p2pm2/relay/register",
            QoS::AtLeastOnce,
            true,
            payload.into_bytes(),
        )
        .await
    }

    pub fn restart_reason(&self) -> Option<MqttRestartReason> {
        if self.shutdown_requested.load(Ordering::Acquire) {
            return None;
        }
        // Свой брокер поменяли в настройках: сессия создана со старым адресом,
        // её надо поднять заново. Это не сбой — причина отдельная, чтобы в
        // журнале было видно, почему сессия пересоздалась.
        if self.broker_generation != broker_settings_generation() {
            return Some(MqttRestartReason::BrokerChanged);
        }

        let eventloop_task_finished = self
            .eventloop_task
            .as_ref()
            .map(|task| task.is_finished())
            .unwrap_or(true);
        let reason = mqtt_restart_reason(
            self.notification_channel_closed,
            eventloop_task_finished,
            self.liveness.snapshot(),
            MQTT_LIVENESS_STALL_AFTER,
        );
        // A primary failure must not destroy a healthy secondary. Broker
        // changes and a closed shared notification channel still require a
        // full replacement; primary recovery resumes if the secondary fails.
        #[cfg(feature = "mqtt-dual-broker")]
        if matches!(reason, Some(MqttRestartReason::EventLoopTaskFinished |
            MqttRestartReason::Stalled { .. } | MqttRestartReason::ProbeStopped)) &&
            self.has_healthy_secondary()
        {
            return None;
        }
        #[cfg(feature = "mqtt-dual-broker")]
        if reason.is_none() && self.primary_rebuild_requested.load(Ordering::Acquire)
            && !self.primary_connection.is_ready()
            && !self.has_healthy_secondary()
        {
            return Some(MqttRestartReason::PrimaryPathRebuild);
        }
        reason
    }

    pub async fn poll_event(&mut self) -> Option<MqttEvent> {
        match self.poll_event_or(std::future::pending::<()>()).await {
            MqttPoll::Event(event) => event,
            MqttPoll::Wake(()) => unreachable!("pending future never resolves"),
        }
    }

    /// Wait for an inbox event, ordinary notification or a caller-supplied command.
    /// The select is limited to cancellation-safe receives. Once a ConnAck has
    /// been taken, its subscription is finished below before returning; a later
    /// command cannot cancel that control notification halfway through.
    pub(crate) async fn poll_event_or<T>(
        &mut self,
        wake: impl std::future::Future<Output = T>,
    ) -> MqttPoll<T> {
        let inbox = Arc::clone(&self.shared_state.loss_intolerant_inbox);
        if let Some((event, remaining)) = inbox.pop() {
            self.liveness.mark_loss_intolerant_drained(remaining);
            return MqttPoll::Event(Some(event));
        }
        if let Some(event) = self.initial_messages.pop_front() {
            return MqttPoll::Event(Some(event));
        }

        let notification = match super::mqtt_wait::wait(
            &inbox, &mut self.event_rx, wake, Duration::from_secs(1),
        ).await {
            super::mqtt_wait::MqttWait::Delivery(event, remaining) => {
                self.liveness.mark_loss_intolerant_drained(remaining);
                return MqttPoll::Event(Some(event));
            }
            super::mqtt_wait::MqttWait::Notification(notification) => notification,
            super::mqtt_wait::MqttWait::Wake(output) => return MqttPoll::Wake(output),
            super::mqtt_wait::MqttWait::Timeout | super::mqtt_wait::MqttWait::Spurious => {
                return MqttPoll::Event(None);
            }
        };

        let event = match notification {
            Some(MqttNotification::Message(event)) => Some(event),
            Some(MqttNotification::ConnectionAcknowledged(token)) => {
                // ConnAck can be queued before a disconnect or replacement.
                if self.primary_connection.is_current(token) {
                    match self.subscribe_primary_topics().await {
                        Ok(()) if self.primary_connection.mark_ready(token) => {
                            mqtt_initial::primary_connack_seen();
                            #[cfg(feature = "mqtt-dual-broker")]
                            self.refresh_presence(MqttBrokerSet::PRIMARY).await;
                            tracing::info!("MQTT: primary subscription requested (node={})", self.node_id);
                        }
                        Ok(()) => tracing::info!("MQTT: ignored stale primary subscription"),
                        Err(error) => tracing::warn!("MQTT: primary subscription request failed: {}", error),
                    }
                }
                None
            }
            #[cfg(feature = "mqtt-dual-broker")]
            Some(MqttNotification::SecondaryConnectionAcknowledged(token)) => {
                // Дубль того же адреса резервом не считается: подписка на
                // `p2pm2/#` второй раз приносила бы каждый кадр дважды.
                if !self.secondary_duplicates_primary && self.secondary_connection.is_current(token) {
                    match self.enqueue_secondary_subscribe().await {
                        Ok(()) if self.secondary_connection.mark_ready(token) => {
                            crate::network::mqtt_secondary_diagnostics::ready();
                            tracing::info!("MQTT SECONDARY READY: ConnAck and subscription request queued");
                            self.refresh_presence(MqttBrokerSet::SECONDARY).await;
                        }
                        Ok(()) => tracing::info!("MQTT: ignored stale secondary subscription"),
                        Err(error) => tracing::warn!("MQTT: secondary subscription request failed: {}", error),
                    }
                }
                None
            }
            None => {
                if !self.notification_channel_closed {
                    tracing::error!("MQTT LIVENESS: core notification channel closed");
                    self.notification_channel_closed = true;
                }
                None
            }
        };
        MqttPoll::Event(event)
    }

    pub fn peers(&self) -> Arc<Mutex<Vec<PeerInfo>>> { Arc::clone(&self.peers) }
    pub fn relay_nodes(&self) -> Arc<Mutex<Vec<PeerInfo>>> { Arc::clone(&self.relay_nodes) }
}

impl Drop for MqttTransport {
    fn drop(&mut self) {
        // Stop diagnostics first so a normal transport shutdown is not reported as a panic/abort.
        self.shutdown_requested.store(true, Ordering::Release);
        if let Some(task) = self.eventloop_watchdog_task.take() {
            task.abort();
        }
        if let Some(task) = self.eventloop_task.take() {
            task.abort();
        }
        self.primary_connection.disconnected();
        #[cfg(feature = "mqtt-dual-broker")]
        {
            self.secondary_connection.disconnected();
            crate::network::mqtt_secondary_diagnostics::stopped();
            if let Some(task) = self.secondary_eventloop_task.take() {
                task.abort();
            }
        }
    }
}

/// An ordinary transport result or the caller's independently queued command.
pub(crate) enum MqttPoll<T> {
    Event(Option<MqttEvent>),
    Wake(T),
}

#[derive(Debug)]
pub struct MqttEvent {
    pub topic: String,
    pub payload: String,
}

#[cfg(all(test, feature = "mqtt-dual-broker"))]
#[path = "mqtt_transport_local_tests.rs"]
mod local_tests;

#[cfg(test)]
#[path = "mqtt_transport_tests.rs"]
mod tests;
