use std::collections::{HashMap, HashSet, VecDeque};
use std::net::SocketAddr;
use std::sync::{Arc, Mutex};

use crate::crypto::keys::ED25519_PUBLIC_KEY_SIZE;
use crate::ffi::crypto_ffi::CryptoManager;
use crate::ffi::network_ffi::{NetworkManagerFfi, NetworkStatus, PeerInfo};
use crate::ffi::storage_ffi::StorageManagerFfi;
use crate::storage::models::MessageStatus;

use super::events::{CoreEvent, EventBus};

/// Сколько входящих сообщений переписки и квитанций уже напечатано.
///
/// Строка в logcat на каждый кадр превращала журнал в десятки тысяч записей за
/// сессию (отчёт `сервер7` 2026-11-21: 91 852 входящих MQTT-кадра за 1 ч 45 мин
/// при 25 086 событиях ядра на экран). Числа счётчиков диагностики от этого не
/// меняются — молчит только журнал.
static MQTT_MSG_IN_LOGGED: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
static MQTT_PRESENCE_LOGGED: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
/// Отказы relay-очереди «чужие переполнены»: пишем первый и степени двойки.
static MESH_RELAY_REFUSED: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);

/// Сколько своих кадров уже поставлено в пересылку (см. `MESH origin`).
static MESH_ORIGIN_QUEUED: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);

/// The legacy MQTT ACK carries only a message ID; the broker event does not
/// include an authenticated publisher identity. It must never authorize local
/// delivery state or relay-custody cleanup.
fn is_unauthenticated_legacy_mqtt_ack(payload: &str) -> bool {
    payload.starts_with("ack|")
}
use crate::network::direct_transport::{
    BoundFrameFactory, BoundFrameHandler, BoundFrameResult, DirectTransport, FileSessionHandler,
};
use crate::network::file_session::{FileSessionPeer};
use crate::network::file_session_ingress::FileSessionIngressStore;
use crate::network::file_session_owner::{FileSessionOwner, FileSessionOwnerConfig, FileSessionTarget};
use crate::network::file_session_receiver::InboundFileSessionServer;
use crate::network::peer_assistance::{self, PeerAssistance, AssistOperation};
use crate::network::peer_exchange::{
    Candidate as DiscoveryCandidate, PeerExchange, is_public_endpoint, valid_node_id,
    MAX_PARALLEL_EXCHANGES,
};
use crate::network::file_wire::{FileChunkDataV1, FileFrameV1, FILE_WIRE_MAGIC};
use crate::network::router::Router;
use crate::network::dht::{RoutingTable, DhtNodeInfo};
use crate::network::relay::RelayManager;
use crate::network::presence::PresenceManager;
use crate::network::presence_observation::{self, PresenceObservation, PresenceOutcome};
use crate::network::presence_scope::{
    parse_direct_presence, PresenceMode, PresenceScope,
    BEACON_INTERVAL_MS, DIRECT_PRESENCE_PREFIX, MAX_OWN_PER_ROUND,
};
use crate::network::custody_relay::{
    ack_payload, deliver_payload, delivered_message, drop_payload, held_from_envelope,
    offer_payload, parse_ack, parse_drop, parse_envelope_frame, CustodyAck, CustodyHold,
    CustodyOffers, CUSTODY_ACK_PREFIX, CUSTODY_DELIVER_PREFIX, CUSTODY_DROP_PREFIX,
    CUSTODY_OFFER_PREFIX,
};
use crate::network::file_custody::{FileCustodyError, FileCustodyPeer, FileCustodyPolicy, FileCustodyStore};
use crate::network::file_custody_relay::{
    ack_payload as file_ack_payload, custody_origin_node_id as file_custody_origin_node_id,
    deliver_payload as file_deliver_payload, drop_payload as file_drop_payload,
    parse_ack_frame as parse_file_ack_frame,
    parse_deliver_frame as parse_file_deliver_frame, parse_drop_frame as parse_file_drop_frame,
    parse_offer_frame as parse_file_offer_frame, FileCustodyAck, FileCustodyHold,
    FileCustodyOffers, FileCustodyUnit, FILE_CUSTODY_ACK_PREFIX, FILE_CUSTODY_DELIVER_PREFIX,
    FILE_CUSTODY_DROP_PREFIX, FILE_CUSTODY_OFFER_PREFIX, MAX_FILE_CUSTODY_DELIVERIES_PER_TICK,
    MAX_FILE_CUSTODY_HELD_BYTES, MAX_FILE_CUSTODY_HELD_UNITS,
};
use crate::network::address_lookup::{
    parse_query, parse_reply, query_payload, reply_payload, reply_payload_multi, sort_closer,
    AddressLookup,
    LOOKUP_QUERY_PREFIX, LOOKUP_REPLY_PREFIX, MAX_ASK_PEERS, MAX_CLOSER_NODES,
};
use crate::network::message_queue::MessageQueue;
use crate::network::offline_send::prepare_offline_relay;
use crate::network::relay_queue::{
    RelayMessage, RelayQueue, RelayQueueError, DEFAULT_RELAY_TTL, MAX_MESH_RELAY_ENVELOPE_BYTES,
    MAX_OWN_TOTAL, MAX_TOTAL,
};
use crate::network::wire::MeshEnvelope;
use crate::storage::relay_at_rest::{self as at_rest, RelayAtRestKeySource};
use crate::storage::relay_store::RelayStore;
use crate::network::adaptive_polling::AdaptivePolling;
use crate::network::swarm_first::SwarmFirstPolicy;
use crate::resilience::AddressBook;

#[path = "broker_settings.rs"]
mod broker_settings;
#[path = "foreground_recovery.rs"]
mod foreground_recovery;

const MQTT_OUTBOUND_COMMAND_CAPACITY: usize = 256;

/// Idle slice of the discovery worker: `swarm_first.report()` refreshes the
/// live-peer sample (TTL `DIRECT_SAMPLE_TTL_MS`) at the top of every loop, so
/// the sleep must stay well under the TTL — otherwise an idle phone reports
/// zero live swarm peers to Android backup/seeder/mirror fanout (audit 2026-12-26).
const DISCOVERY_IDLE_REPORT_SECS: u64 = 5;

/// Give a newly discovered *own* public endpoint to directly authenticated
/// neighbours. No third-party/MQTT address hint is ever promoted into this path.
struct OwnAddressGossip {
    identity: Arc<crate::crypto::signing_identity::InstalledSigningIdentity>,
    transport: DirectTransport,
    directory: Arc<PeerExchange>,
    book: Arc<AddressBook>,
}

/// `ciphertext_chunk_len` is an existing stable FFI argument. The high bit is not a length; it is
/// set only after the v2 FCAP exchange confirmed that both apps support the authenticated F4 direct
/// session. Rust strips it before constructing any APUF frame, so N-1 fallback always sees the real
/// ciphertext length.
const FILE_SESSION_V1_PREFERRED_FLAG: u32 = 1 << 31;

/// K5-2: сколько чужого держим по времени. Совпадает с политикой склада по
/// умолчанию (неделя): дольше держать кусок зашифрованного файла смысла нет -
/// отправитель за это время либо доставит его, либо начнёт заново.
const MAX_FILE_CUSTODY_TTL_MS: i64 = 24 * 60 * 60 * 1_000;

#[derive(Debug)]
enum MqttOutboundCommand {
    MeshRelay {
        recipient: String,
        envelope: String,
        message_id: String,
        legacy_redelivery: bool,
    },
    /// Подтверждение доставки автору сообщения.
    ///
    /// Раньше ACK уходил через `send_message_mqtt`, а тот поднимает ОТДЕЛЬНОЕ
    /// одноразовое соединение с брокером: на мобильном интернете оно часто не
    /// успевало установиться, и вторая галочка не появлялась. Постоянное
    /// соединение уже открыто - публикуем через него.
    DeliveryAck {
        recipient: String,
        message_id: String,
        room_committed: bool,
    },
    /// Немедленно объявить себя и запросить presence остальных (кнопка
    /// «Собрать данные об абонентах»). Обычный цикл делает это раз в минуту.
    AnnounceNow,
    /// Automatic foreground recovery: obey beacon budget, do not claim an old address is fresh.
    AnnounceAfterIdle,
}

// ═══════════════════════════════════════════════════════════════════
// M8-B/D/C: durable encrypted relay custody helpers
// ═══════════════════════════════════════════════════════════════════

/// M8-C slice 3: relay custody bundle — зашифрованное хранилище + источник
/// device-ключа. Все записи пишутся/читаются только через encrypted API
/// (`store_encrypted` / `load_*_encrypted` / `remove_encrypted*` /
/// `purge_expired_encrypted`). Общие tombstone-таблицы (ненуждающиеся в
/// шифровании пары msg_id+время) остаются открытыми по дизайну.
pub(crate) struct RelayCustody {
    pub store: RelayStore,
    pub keys: Arc<dyn RelayAtRestKeySource>,
    /// true = зашифрованный durable-файл на диске; false = RAM-only degrade
    /// (честно логируется; custody не переживает restart — как v11.16.16).
    pub durable: bool,
}

/// Открыть relay custody. Правила M8-C:
/// - Ключ установлен (Keystore-мост) + путь задан → зашифрованный durable-файл.
/// - Ключ установлен, пути нет (тесты/дефолт) → in-memory, тот же encrypted API.
/// - Ключа нет → честный RAM-only с эфемерным ключом: durable-файл без ключа
///   сознательно НЕ создаётся (незашифрованная durable-запись запрещена, а
///   «durable, зашифрованное одноразовым ключом» было бы ложной семантикой).
/// - Ошибка открытия файла → in-memory с тем же ключом (RAM-only, warn).
fn open_relay_custody(db_path: Option<&str>) -> RelayCustody {
    match (db_path, at_rest::installed_key_source()) {
        (Some(path), Some(keys)) => {
            // `EngineConfig.relay_db_path` is an exact file path supplied by the
            // Android host. Do not append another suffix: backup exclusions and
            // recovery tooling must refer to the file that is actually opened.
            let relay_path = path.to_owned();
            match RelayStore::open(&relay_path) {
                Ok(store) => {
                    tracing::info!(
                        "MESH durable: encrypted relay store opened at {} (key_id={})",
                        relay_path,
                        keys.key_id()
                    );
                    RelayCustody {
                        store,
                        keys,
                        durable: true,
                    }
                }
                Err(e) => {
                    tracing::warn!(
                        "MESH durable: cannot open relay store at {} ({}); relay custody is RAM-only this session",
                        relay_path,
                        e
                    );
                    RelayCustody {
                        store: RelayStore::open_in_memory()
                            .expect("in-memory relay store must open"),
                        keys,
                        durable: false,
                    }
                }
            }
        }
        (None, Some(keys)) => {
            tracing::info!("MESH durable: no db path; encrypted relay custody is in-memory");
            RelayCustody {
                store: RelayStore::open_in_memory().expect("in-memory relay store must open"),
                keys,
                durable: false,
            }
        }
        (path_opt, None) => {
            if path_opt.is_some() {
                // Keystore недоступен / ключ ещё не установлен. НЕ создаём
                // durable-файл: честный RAM-only вместо незашифрованного диска.
                tracing::warn!(
                    "MESH durable: at-rest key unavailable (Keystore); relay custody is RAM-only this session (durable custody honestly disabled, no plaintext file written)"
                );
            }
            RelayCustody {
                store: RelayStore::open_in_memory().expect("in-memory relay store must open"),
                keys: at_rest::ephemeral_key_source(),
                durable: false,
            }
        }
    }
}

/// Восстановить RAM RelayQueue из durable-хранилища при старте (M8-D),
/// записи дешифруются at-rest конвертом (M8-C).
///
/// - Сначала удаляются истёкшие записи (БЕЗ доставки в UI), включая истёкший
///   карантин.
/// - Затем загружаются не-истёкшие (bounded, `MAX_TOTAL`): decrypt →
///   deserialize → `validate_durable`. Нерасшифровываемые/невалидные строки
///   уходят в quarantine атомарно (не молча, не в UI) и логируются.
/// - TTL НЕ продлевается: записи восстанавливаются с исходным абсолютным
///   `expires_at_ms`; дедуп/hop сохраняются самим содержимым записи.
///
/// Ошибки не роняют движок: восстановление best-effort, логируется.
fn restore_relay_custody(
    relay_queue: Option<&Arc<RelayQueue>>,
    relay_custody: Option<&Arc<RelayCustody>>,
    own_origin: &str,
) {
    let (queue, custody) = match (relay_queue, relay_custody) {
        (Some(q), Some(s)) => (q, s),
        _ => return,
    };

    let now_ms = crate::network::relay_queue::utc_now_ms();
    let restore_started = std::time::Instant::now();
    let purge_started = std::time::Instant::now();

    match custody.store.purge_expired_encrypted(now_ms) {
        Ok((0, 0)) => {}
        Ok((records, quarantined)) => tracing::info!(
            "MESH durable: purged {} expired relay record(s) (+{} quarantined) at startup",
            records,
            quarantined
        ),
        Err(e) => tracing::warn!("MESH durable: purge_expired failed at startup: {}", e),
    }
    let purge_ms = purge_started.elapsed().as_millis();

    // Лимит загрузки = чужой предел + свой резерв: своя переписка не должна
    // упираться в чужой лимит и при восстановлении тоже (владелец, 2026-10-07).
    match custody
        .store
        .load_unexpired_encrypted(&*custody.keys, now_ms, MAX_TOTAL + MAX_OWN_TOTAL)
    {
        Ok(outcome) => {
            if outcome.quarantined > 0 {
                // Честная потеря: расшифровать нельзя (data clear / другой ключ /
                // повреждение). Строки не загружаются и не удаляются молча — они
                // в quarantine-таблице для диагностики; UI их не видит.
                tracing::warn!(
                    "MESH durable: {} relay record(s) quarantined at startup (undecryptable/invalid; custody honestly lost for them)",
                    outcome.quarantined
                );
            }
            let total = outcome.records.len();
            // Свои записи — первыми (стабильная сортировка сохраняет порядок
            // загрузки внутри каждой группы). Лимит загрузки берёт записи по
            // возрастанию срока, и при переполнении хранилища чужие записи,
            // истекающие раньше, вытесняли нашу переписку из восстановления:
            // рамка RAM конечна, а своя переписка дороже чужой транзитной.
            let mut records = outcome.records;
            if !own_origin.is_empty() {
                let own = own_origin.to_string();
                records.sort_by_key(|r| r.origin_sender != own);
            }
            let mut restored = 0usize;
            let mut own_restored = 0usize;
            let mut recipient_full = 0usize;
            let mut queue_full = 0usize;
            let mut own_full = 0usize;
            let mut transient_dropped = 0usize;
            let mut stale_own_skipped = 0usize;
            // Удаления из durable-стора копим и сносим ОДНОЙ транзакцией в
            // конце восстановления (2026-12-27): поштучный remove_encrypted
            // на каждую служебную/склеенную запись — это fsync на запись, и
            // на телефоне-сервере с тысячами служебных записей старт ждал
            // диск секундами. Отложенное удаление безопасно: краш посередине
            // лишь вернёт записи на следующее восстановление, где их снова
            // уберут тем же путём.
            let mut store_deletes: Vec<String> = Vec::new();
            // Чужие записи восстанавливаются ПАЧКОЙ (restore_foreign_bulk):
            // поштучный enqueue_first делал два полных скана HashMap на
            // запись — O(n²) и 8273 мс на 8327 чужих (@server7, v11.74.640).
            // Семантика пачки та же (освобождает только просроченное, лимит
            // на получателя строг, переполнение одного не обрывает остальных).
            // Свои по-прежнему идут поштучно: их мало, и им нужна склейка.
            let mut foreign_records = Vec::new();
            for record in records {
                // Старые служебные записи, в том числе запечатанные файловые
                // фрагменты с `frag-` ID и scope `direct`, переживали неделю.
                // При восстановлении убираем только распознанные служебные
                // пакеты; пользовательскую переписку не трогаем.
                if crate::network::relay_queue::message_kind(
                    &record.msg_id,
                    &record.chat_scope,
                    &record.e2e_payload,
                ).is_transient() {
                    store_deletes.push(record.msg_id.clone());
                    transient_dropped += 1;
                    continue;
                }
                // Владелец 2026-11-15: «нужно сделать так чтобы эти очереди не
                // пладились и не копились». Своя запись, которой на складе
                // больше окна восстановления (два часа, см.
                // `MAX_OWN_RESTORE_AGE`), в RAM не грузится: её строка в
                // телефоне почти наверняка уже закрыта, а грузить её значит
                // занимать резерв переписки записью, которую никто не ждёт, и
                // расшифровывать её на каждом старте. На диске она остаётся и
                // снимается обычным абсолютным TTL; если телефон всё ещё хочет
                // её отправить, досылка заново поставит её в RAM через
                // `enqueue_own`.
                if !own_origin.is_empty()
                    && record.origin_sender == own_origin
                    && !crate::network::relay_queue::own_restore_admitted_kind(
                        record.created_at_ms,
                        now_ms,
                        &record.msg_id,
                        &record.e2e_payload,
                    )
                {
                    stale_own_skipped += 1;
                    continue;
                }
                // Владелец 2026-10-07: свои и чужие живут в разных запасах.
                // Своя переписка (origin — наш узел) восстанавливается через
                // enqueue_own_returning_coalesced: чужой лимит ей не указ и
                // нужна склейка повторов. Чужая — пачкой (см. выше), строго и
                // без вытеснения недоставленного, как раньше поштучный
                // enqueue_first; переполнение у одного получателя не
                // обрывает восстановление остальных (прежний break отменял
                // восстановление всем, кто шёл дальше по списку).
                let is_own = !own_origin.is_empty() && record.origin_sender == own_origin;
                if !is_own {
                    foreign_records.push(record);
                    continue;
                }
                match queue.enqueue_own_returning_coalesced(record) {
                    Ok((inserted, stale)) => {
                        store_deletes.extend(stale);
                        if inserted {
                            restored += 1;
                            own_restored += 1;
                        }
                    }
                    Err(RelayQueueError::RecipientQueueFull { .. }) => recipient_full += 1,
                    Err(RelayQueueError::GlobalQueueFull { .. }) => queue_full += 1,
                    Err(RelayQueueError::OwnQueueFull { .. }) => own_full += 1,
                }
            }
            let bulk = queue.restore_foreign_bulk(foreign_records);
            restored += bulk.restored;
            recipient_full += bulk.recipient_full;
            queue_full += bulk.queue_full;
            if !store_deletes.is_empty() {
                if let Err(e) = custody.store.remove_encrypted_many(&store_deletes) {
                    tracing::warn!(
                        "MESH durable: batch remove of {} stale record(s) failed at startup: {}",
                        store_deletes.len(),
                        e
                    );
                }
            }
            // Always emit a startup snapshot, including zero. Diagnostics use it to
            // distinguish this core lifetime from older counters still in logcat.
            tracing::info!(
                "MESH durable: restored {}/{} relay record(s) after startup (своих {}, чужих {}, own_capacity_evictions={})",
                restored,
                total,
                own_restored,
                restored - own_restored,
                queue.stats().own_capacity_evictions
            );
            {
                // Доля purge в общем restore: отчёт v11.74.633 дал restore
                // 10513 мс при обычных ~1200 — без разделения purge/load
                // непонятно, что именно затормозило (WAL-recovery против
                // расшифровки записей).
                tracing::info!(
                    "MESH durable restore timings: purge={}ms total={}ms records={}",
                    purge_ms,
                    restore_started.elapsed().as_millis(),
                    restored
                );
                let counters = &super::outgoing_activity::POWER_COUNTERS;
                counters.queue_restore_count.store(restored as u64, std::sync::atomic::Ordering::Relaxed);
                counters.queue_restore_ms.store(
                    restore_started.elapsed().as_millis() as u64,
                    std::sync::atomic::Ordering::Relaxed,
                );
                counters.queue_restore_purge_ms.store(
                    purge_ms as u64,
                    std::sync::atomic::Ordering::Relaxed,
                );
            }
            if transient_dropped > 0 {
                // Отдельной строкой: это не «потеря», а уборка служебного хлама,
                // накопленного прошлыми сборками (сигналы и пакеты передачи
                // лежали в хранилище неделю).
                tracing::info!(
                    "MESH durable: убрано {} служебных записей (сигналы/пакеты передачи) — их место не занимает переписку",
                    transient_dropped
                );
            }
            if stale_own_skipped > 0 {
                // Владелец 2026-11-15: «своё ждёт получателя=1000» при шести
                // ожидающих в телефоне. Это и были они — записи, чья строка
                // давно закрыта. Числом в отчёте: сколько резерв переписки не
                // занял мусором на этом старте.
                tracing::info!(
                    "MESH durable: пропущено {} своих записей старше суток — их строки в телефоне закрыты, резерв переписки занят свежим",
                    stale_own_skipped
                );
            }
            if recipient_full > 0 || queue_full > 0 || own_full > 0 {
                tracing::warn!(
                    "MESH durable: kept {} record(s) in durable store (чужая очередь получателя полна: {}, чужая очередь целиком полна: {}, свой запас полон: {}); лежат зашифрованными и вернутся при следующем старте",
                    recipient_full + queue_full + own_full,
                    recipient_full,
                    queue_full,
                    own_full
                );
            }
        }
        Err(e) => tracing::warn!("MESH durable: startup load failed: {}", e),
    }
}

fn remember_bounded_id(
    entries: &mut HashSet<String>,
    order: &mut VecDeque<String>,
    id: &str,
    capacity: usize,
) {
    if capacity == 0 || entries.contains(id) {
        return;
    }
    while order.len() >= capacity {
        if let Some(oldest) = order.pop_front() {
            entries.remove(&oldest);
        }
    }
    let owned = id.to_string();
    entries.insert(owned.clone());
    order.push_back(owned);
}

/// Задача 86: минимальный интервал повтора подсказки адреса (`ppres`)
/// одному и тому же получателю с тем же адресом. Раньше подсказка уходила
/// на КАЖДУЮ исходящую отправку и на каждый повтор уже удержанного
/// сообщения: получатель по 21 разу за две минуты писал «fresh personal
/// presence» и перекладывал неизменный адрес (сервер7, 2026-12-31).
/// Свежий адрес важнее интервала: при смене адреса подсказка уходит сразу.
const PPRES_REPEAT_MIN_INTERVAL_MS: i64 = 300_000;
const PPRES_LAST_SENT_CAPACITY: usize = 1024;

fn ppres_hint_due(
    last: &Mutex<HashMap<String, (String, i64)>>,
    recipient: &str,
    addr: &str,
    now_ms: i64,
) -> bool {
    let map = last.lock().unwrap();
    map.get(recipient)
        .map(|(prev_addr, prev_at)| {
            prev_addr != addr || now_ms.saturating_sub(*prev_at) >= PPRES_REPEAT_MIN_INTERVAL_MS
        })
        .unwrap_or(true)
}

fn note_ppres_hint_sent(
    last: &Mutex<HashMap<String, (String, i64)>>,
    recipient: &str,
    addr: &str,
    now_ms: i64,
) {
    let mut map = last.lock().unwrap();
    if map.len() >= PPRES_LAST_SENT_CAPACITY && !map.contains_key(recipient) {
        map.clear();
    }
    map.insert(recipient.to_string(), (addr.to_string(), now_ms));
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum EngineState {
    Uninitialized,
    Starting,
    Running,
    Stopped,
    Failed(String),
}

impl EngineState {
    pub fn is_running(&self) -> bool {
        matches!(self, EngineState::Running)
    }

    pub fn as_str(&self) -> &'static str {
        match self {
            EngineState::Uninitialized => "uninitialized",
            EngineState::Starting => "starting",
            EngineState::Running => "running",
            EngineState::Stopped => "stopped",
            EngineState::Failed(_) => "failed",
        }
    }
}

impl std::fmt::Display for EngineState {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}", self.as_str())
    }
}

#[derive(Debug, Clone)]
pub struct EngineConfig {
    pub db_path: Option<String>,
    /// M8-C slice 3: отдельный путь для durable encrypted relay custody.
    /// Намеренно НЕ переиспользует `db_path` основного storage: legacy-поведение
    /// основного хранилища (in-memory) не меняется, а relay custody получает
    /// собственный SQLite-файл (`<relay_db_path>` на диске, encrypted schema v2).
    pub relay_db_path: Option<String>,
    pub display_name: String,
    pub existing_public_key: Option<String>,
    pub existing_private_key: Option<String>,
    pub event_bus_size: usize,
    pub quic_port: u16,
    /// K4-3: свой MQTT-брокер из настроек (`host:port` или `mqtt://host:port`).
    /// Идёт первым, публичные - запасной путь. `None` - поведение прежнее.
    pub own_broker: Option<String>,
}

impl Default for EngineConfig {
    fn default() -> Self {
        Self {
            db_path: None,
            relay_db_path: None,
            display_name: "Anonymous".into(),
            existing_public_key: None,
            existing_private_key: None,
            event_bus_size: 1000,
            quic_port: 7777,
            own_broker: None,
        }
    }
}

impl EngineConfig {
    pub fn new(display_name: String) -> Self {
        Self {
            display_name,
            // K4-3: на телефоне адрес приходит из приложения (мост), на
            // компьютере и в тестах удобно задать переменной окружения.
            own_broker: std::env::var("APU_MQTT_BROKER").ok(),
            ..Default::default()
        }
    }


    pub fn with_db(mut self, path: String) -> Self {
        self.db_path = Some(path);
        self
    }

    pub fn with_relay_db(mut self, path: String) -> Self {
        self.relay_db_path = Some(path);
        self
    }

    pub fn with_keys(mut self, public_key: String, private_key: String) -> Self {
        self.existing_public_key = Some(public_key);
        self.existing_private_key = Some(private_key);
        self
    }
}

/// K5-2: всё, что нужно файловой кастодии в движке.
///
/// Владение разделено так: `hold` - то, что нам предложили и мы держим
/// (сколько, кому и что отдать), `offers` - то, что мы сами пристраиваем
/// соседям, `store` - постоянный склад с подписанными квитанциями
/// (`network::file_custody`), `db_path` - файл склада, `enabled` - согласие
/// владельца.
///
/// Склад открывается лениво, при первом использовании: пока владелец не
/// разрешил кастодию, файл базы не создаётся вообще.
struct FileCustodyHub {
    hold: FileCustodyHold,
    offers: FileCustodyOffers,
    store: Mutex<Option<Arc<FileCustodyStore>>>,
    db_path: Mutex<Option<String>>,
    enabled: std::sync::atomic::AtomicBool,
}

impl FileCustodyHub {
    fn new() -> Self {
        Self {
            hold: FileCustodyHold::new(),
            offers: FileCustodyOffers::new(),
            store: Mutex::new(None),
            db_path: Mutex::new(None),
            enabled: std::sync::atomic::AtomicBool::new(false),
        }
    }

    fn is_enabled(&self) -> bool {
        self.enabled.load(std::sync::atomic::Ordering::Relaxed)
    }

    /// Разрешение владельца и путь склада. Вызывается до `start()`; пустой
    /// путь - хранилище только в памяти (переживёт до перезапуска).
    fn enable(&self, enabled: bool, db_path: String) -> bool {
        *self.db_path.lock().unwrap() = if db_path.trim().is_empty() {
            None
        } else {
            Some(db_path.trim().to_owned())
        };
        self.enabled
            .store(enabled, std::sync::atomic::Ordering::Relaxed);
        enabled
    }

    /// Склад, открывая его при первой надобности.
    fn store(&self) -> Option<Arc<FileCustodyStore>> {
        if let Some(store) = self.store.lock().unwrap().clone() {
            return Some(store);
        }
        // Режим `ContactsOnly`: кладём только от «своих», а кого считать
        // своим, решает движок (см. `PresenceScope`). Остальные пределы
        // склада - по умолчанию.
        let policy = FileCustodyPolicy {
            mode: crate::network::file_custody::FileCustodyMode::ContactsOnly,
            ..Default::default()
        };
        let path = self.db_path.lock().unwrap().clone();
        let opened = match path {
            Some(path) => FileCustodyStore::open(path, policy),
            None => FileCustodyStore::open_in_memory(policy),
        };
        match opened {
            Ok(store) => {
                let store = Arc::new(store);
                *self.store.lock().unwrap() = Some(Arc::clone(&store));
                Some(store)
            }
            Err(error) => {
                tracing::warn!("FILE CUSTODY K5: cannot open the store: {}", error);
                None
            }
        }
    }

    /// Уже открытый склад (без создания файла базы).
    fn existing_store(&self) -> Option<Arc<FileCustodyStore>> {
        self.store.lock().unwrap().clone()
    }

    /// Сколько места занимает чужое (для настроек приложения).
    fn usage_bytes(&self) -> u64 {
        self.existing_store()
            .and_then(|store| store.usage_bytes().ok())
            .unwrap_or(0)
    }
}

pub struct P2PCore {
    state: EngineState,
    config: EngineConfig,
    crypto: Arc<CryptoManager>,
    network: Arc<NetworkManagerFfi>,
    storage: Arc<StorageManagerFfi>,
    events: Arc<EventBus>,
    runtime: Option<tokio::runtime::Runtime>,
    peer_addrs: Arc<Mutex<HashMap<String, SocketAddr>>>,
    public_addr: Arc<Mutex<Option<SocketAddr>>>,
    /// Внешний адрес ВТОРОГО стека (часть 4: «оба стека в каталоге адресов»).
    ///
    /// `public_addr` держит лучший известный адрес (IPv6, если он работает),
    /// а здесь лежит другой стек — обычно IPv4. Две подписанные аренды одного
    /// узла каталог уже умеет хранить (`MAX_PER_NODE_ADDRESSES`), поэтому
    /// формат `AddressClaims` менять не пришлось; presence по-прежнему несёт
    /// один адрес (у брокера один топик и один адрес в строке), второй уезжает
    /// в подписанный каталог и в DHT-ответ.
    public_addr_alt: Arc<Mutex<Option<SocketAddr>>>,
    /// K1: один QUIC-endpoint на движок (пул соединений, keep-alive, STUN
    /// с порта 7777). `None` до `start()` и после `stop()`.
    direct: Arc<Mutex<Option<DirectTransport>>>,
    /// Свой MQTT-брокер в виде, который читает живая сессия.
    ///
    /// Список брокеров читается при создании сессии, поэтому одной строки в
    /// конфиге мало: чтобы новый адрес подействовал без перезапуска
    /// приложения, сессия должна увидеть его из общего места. `set_own_broker`
    /// пишет и в конфиг (для следующего старта), и сюда (для текущей сессии).
    own_broker_shared: Arc<Mutex<Option<(String, u16)>>>,
    /// Настройка «только через relay» с учётом экономии трафика на мобильной
    /// (`set_network_path_policy`). `true` — прямой канал не используется.
    network_path_relay_only: Arc<std::sync::atomic::AtomicBool>,
    /// Брать ли ЧУЖИЕ сообщения на хранение и пересылку прямо сейчас
    /// (`set_foreign_transit_allowed`). `false` — телефон остаётся связным для
    /// своей переписки, но не работает посредником для остальных.
    foreign_transit_allowed: Arc<std::sync::atomic::AtomicBool>,
    /// F4 sender owns a separate reusable endpoint so legacy direct transport keeps its exact
    /// listener/pool semantics. It is present only with a real signing sidecar and durable ingress.
    file_session_owner: Option<Arc<FileSessionOwner>>,
    /// Receiver durable-before-ACK store, retained so committed ciphertext can be replayed into the
    /// normal Android file receiver after a process restart.
    file_session_ingress: Option<Arc<FileSessionIngressStore>>,
    router: Option<Arc<Router>>,
    dht: Option<Arc<Mutex<RoutingTable>>>,
    relay: Option<Arc<RelayManager>>,
    presence: Option<Arc<PresenceManager>>,
    /// K4: «свои» (контакты, участники групп, переписка) и расписание
    /// presence: редкий маяк в общий топик вместо объявления всем каждую
    /// минуту, личный presence «своим» — прямо по QUIC.
    presence_scope: Arc<PresenceScope>,
    /// K4: сигнал потоку личного presence остановиться (`stop()`).
    presence_task_stop: Arc<std::sync::atomic::AtomicBool>,
    /// Задача владельца 2026-09-18: поменялся СОБСТВЕННЫЙ адрес (STUN:
    /// перезагрузка, смена сети, новый NAT). STUN ставит флаг; личная
    /// рассылка подхватывает его в ближайшем ограниченном круге.
    own_addr_changed: Arc<std::sync::atomic::AtomicBool>,
    /// K4-2: поиск адреса по nodeId без брокера (DHT наружу): очередь
    /// ответов и расписание вопросов, см. `network::address_lookup`.
    address_lookup: Arc<AddressLookup>,
    /// Азбука адресов (docs/ADDRESS_BOOK.md): постоянный файл
    /// `apu_peer_addresses.json` рядом с relay-базой. `None`-путь у
    /// движка без durability — тогда азбука в памяти и не пишется.
    address_book: Arc<AddressBook>,
    /// Direct, signed address exchange and persistent reachability/TOFU history.
    peer_exchange: Arc<PeerExchange>,
    /// External transport stays idle while a signed and connected neighbour is alive.
    swarm_first: Arc<SwarmFirstPolicy>,
    /// Bounded ~15 s outgoing-activity piggyback gate so idle loops sleep quietly
    /// until genuine user correspondence is sent.
    pub(super) outgoing_activity: Arc<super::outgoing_activity::OutgoingActivityGate>,
    peer_assistance: Arc<PeerAssistance>,
    /// K5-1: копии чужих сообщений, которые держим мы, пока получатель не
    /// появится (см. `network::custody_relay`).
    custody_hold: Arc<CustodyHold>,
    /// K5-1: наши сообщения, которым ищем хранителей-соседей.
    custody_offers: Arc<CustodyOffers>,
    /// K5-1: владелец разрешил держать чужое (по умолчанию нет: телефон
    /// не занимает место чужими файлами и сообщениями без согласия).
    custody_enabled: Arc<std::sync::atomic::AtomicBool>,
    /// K5-2: файловая кастодия - куски файлов у соседей с подписанными
    /// квитанциями (см. `network::file_custody_relay` и `network::file_custody`).
    file_custody: Arc<FileCustodyHub>,
    message_queue: Option<Arc<MessageQueue>>,
    relay_queue: Option<Arc<RelayQueue>>,
    relay_custody: Option<Arc<RelayCustody>>,
    mqtt_outbound_tx: Option<tokio::sync::mpsc::Sender<MqttOutboundCommand>>,
    adaptive_polling: Arc<Mutex<AdaptivePolling>>,
    /// Задача 86: последняя подсказка адреса (`ppres`) по получателю —
    /// (адрес, когда ушла). Без этого журнала подсказка с неизменным
    /// адресом уходила на каждый повтор сообщения.
    ppres_last_sent: Mutex<HashMap<String, (String, i64)>>,
    node_id_str: Option<String>,
}

impl P2PCore {
    pub fn new(config: EngineConfig) -> Self {
        Self::new_with_events(config, Arc::new(EventBus::with_defaults()))
    }

    /// Сборка с общей шиной: FFI-рукоятка ждёт события на ней, не удерживая
    /// замок самого движка (иначе ожидание блокировало бы отправку).
    pub fn new_with_events(config: EngineConfig, events: Arc<EventBus>) -> Self {
        // Файл азбуки живёт рядом с relay-базой (тот же app-private каталог,
        // что Android передаёт в `create_engine_durable`). Без базы —
        // память, save отключён. Путь считаем ДО литерала: `config`
        // переезжает в структуру.
        let address_book_path = config
            .relay_db_path
            .as_ref()
            .and_then(|p| std::path::Path::new(p).parent().map(|d| d.to_path_buf()))
            .map(|d| d.join("apu_peer_addresses.json"));
        let peer_exchange_path = address_book_path.as_ref()
            .and_then(|p| p.parent().map(|dir| dir.join("apu_peer_directory.json")));
        Self {
            state: EngineState::Uninitialized,
            config,
            crypto: Arc::new(CryptoManager::new()),
            network: Arc::new(NetworkManagerFfi::new()),
            storage: Arc::new(StorageManagerFfi::new()),
            events,
            runtime: None,
            peer_addrs: Arc::new(Mutex::new(HashMap::new())),
            own_broker_shared: Arc::new(Mutex::new(None)),
            network_path_relay_only: Arc::new(std::sync::atomic::AtomicBool::new(false)),
            // Владелец 2026-11-25: чужое берём только при включённом «Я сервер».
            // До первого применения политики флаг значит «не берём»: иначе
            // телефон успевает принять чужой кадр и положить его в очередь.
            foreign_transit_allowed: Arc::new(std::sync::atomic::AtomicBool::new(false)),
            public_addr: Arc::new(Mutex::new(None)),
            public_addr_alt: Arc::new(Mutex::new(None)),
            direct: Arc::new(Mutex::new(None)),
            file_session_owner: None,
            file_session_ingress: None,
            router: None,
            dht: None,
            relay: None,
            presence: None,
            presence_scope: Arc::new(PresenceScope::new()),
            presence_task_stop: Arc::new(std::sync::atomic::AtomicBool::new(false)),
            own_addr_changed: Arc::new(std::sync::atomic::AtomicBool::new(false)),
            address_lookup: Arc::new(AddressLookup::new()),
            address_book: Arc::new(AddressBook::open(address_book_path)),
            peer_exchange: Arc::new(PeerExchange::open(peer_exchange_path)),
            swarm_first: Arc::new(SwarmFirstPolicy::new(crate::storage::models::now_ms())),
            outgoing_activity: Arc::new(super::outgoing_activity::OutgoingActivityGate::new()),
            peer_assistance: Arc::new(PeerAssistance::new()),
            custody_hold: Arc::new(CustodyHold::new()),
            custody_offers: Arc::new(CustodyOffers::new()),
            custody_enabled: Arc::new(std::sync::atomic::AtomicBool::new(false)),
            file_custody: Arc::new(FileCustodyHub::new()),
            message_queue: None,
            relay_queue: None,
            relay_custody: None,
            mqtt_outbound_tx: None,
            adaptive_polling: Arc::new(Mutex::new(AdaptivePolling::with_defaults())),
            ppres_last_sent: Mutex::new(HashMap::new()),
            node_id_str: None,
        }
    }

    pub fn with_defaults() -> Self {
        Self::new(EngineConfig::default())
    }

    pub fn state(&self) -> &EngineState {
        &self.state
    }

    pub fn is_running(&self) -> bool {
        self.state.is_running()
    }

    pub fn start(&mut self) -> bool {
        if self.state.is_running() {
            return true;
        }

        self.state = EngineState::Starting;

        let storage_result = match &self.config.db_path {
            Some(path) => self.storage.init(path),
            None => self.storage.init_in_memory(),
        };

        if !storage_result.is_ok() {
            self.state = EngineState::Failed("Storage init failed".into());
            self.events.emit(CoreEvent::Error {
                code: "STORAGE_INIT".into(),
                message: "Failed to initialize storage".into(),
            });
            return false;
        }

        let node_id = match (
            &self.config.existing_public_key,
            &self.config.existing_private_key,
        ) {
            (Some(pk), Some(sk)) => {
                if self.crypto.load_keys(pk.clone(), sk.clone()) {
                    pk.clone()
                } else {
                    self.crypto.generate_keys()
                }
            }
            _ => self.crypto.generate_keys(),
        };

        self.events.emit(CoreEvent::KeysGenerated {
            public_key: node_id.clone(),
        });

        self.node_id_str = Some(node_id.clone());
        self.peer_exchange.reset_session();
        self.swarm_first.reset(crate::storage::models::now_ms());

        // Азбука адресов: загруженные при открытии записи сразу
        // становятся известными адресами. Дальше личное presence
        // (K4-1, «свои» засеивает Kotlin) стучит им в первую же минуту,
        // а онлайн-ответившие возвращают СВЕЖИЕ адреса — файл
        // обновляется (docs/ADDRESS_BOOK.md).
        {
            let seeded = self.address_book.seed_addrs();
            if !seeded.is_empty() {
                let n = seeded.len();
                self.peer_addrs.lock().unwrap().extend(seeded);
                tracing::info!("ADDRESS BOOK: seeded {} address(es) into peer_addrs", n);
            }
        }

        // Initialize network stack modules
        {
            use sha2::{Sha256, Digest};
            let mut hasher = Sha256::new();
            hasher.update(node_id.as_bytes());
            let hash = hasher.finalize();
            let mut nid = [0u8; 32];
            nid.copy_from_slice(&hash);
            self.router = Some(Arc::new(Router::new(nid)));
            self.dht = Some(Arc::new(Mutex::new(RoutingTable::new(nid))));
            self.relay = Some(Arc::new(RelayManager::new(nid)));
            self.presence = Some(Arc::new(PresenceManager::new(nid)));
            self.message_queue = Some(Arc::new(MessageQueue::new()));
            self.relay_queue = Some(Arc::new(RelayQueue::new()));
            // M8-C: custody всегда encrypted; durable — только если Keystore-мост
            // установил ключ И задан relay_db_path (см. open_relay_custody).
            self.relay_custody = Some(Arc::new(open_relay_custody(
                self.config.relay_db_path.as_deref(),
            )));
            let _ = 0; // modules initialized
        }
        tracing::info!("Network stack initialized: Router+DHT+Relay+Presence+Queue+RelayQueue+RelayStore");

        // M8-B/D/C: durable encrypted relay custody. Восстанавливаем RAM
        // RelayQueue из RelayStore после process death/reboot: берём только
        // не-истёкшие расшифрованные записи (bounded), истёкшие удаляем БЕЗ
        // доставки в UI, нерасшифровываемые — в quarantine. Абсолютный
        // expires_at_ms при этом НЕ продлевается — дедлайн сохраняется как был.
        // Отчёт владельца 2026-12-25 (10:49, CUBOT KINGKONG 9): `starting_engine`
        // занял 9514 мс, в предыдущем отчёте — 9502 мс. Почти одинаково, и это
        // похоже на постоянное ожидание, а не на объём работы, но по коду
        // виновника не назвать: под `start()` живут и восстановление склада
        // (в том отчёте 8068 записей, из них 7591 чужих), и запуск сети.
        // Поэтому печатаем раскладку по шагам — она попадёт в следующий отчёт.
        let startup_at = std::time::Instant::now();
        restore_relay_custody(
            self.relay_queue.as_ref(),
            self.relay_custody.as_ref(),
            &node_id,
        );
        let restore_ms = startup_at.elapsed().as_millis();

        let _ = self
            .storage
            .save_user(node_id.clone(), self.config.display_name.clone(), true);
        let save_user_ms = startup_at.elapsed().as_millis() - restore_ms;

        let network_at = std::time::Instant::now();
        if !self.network.start(node_id.clone()) {
            self.state = EngineState::Failed("Network init failed".into());
            self.events.emit(CoreEvent::Error {
                code: "NETWORK_INIT".into(),
                message: "Failed to initialize network".into(),
            });
            return false;
        }

        let network_ms = network_at.elapsed().as_millis();
        let runtime_at = std::time::Instant::now();
        self.start_async_runtime(node_id.clone());
        let runtime_ms = runtime_at.elapsed().as_millis();
        tracing::info!(
            "ENGINE START BREAKDOWN: restore={}ms save_user={}ms network={}ms runtime={}ms total={}ms",
            restore_ms,
            save_user_ms,
            network_ms,
            runtime_ms,
            startup_at.elapsed().as_millis()
        );
        self.replay_file_session_ingress();

        // K4: отдельный поток личного presence «своим». Поток, а не задача
        // tokio: отправка идёт блокирующим вызовом транспорта (до 10 с на
        // узел), и она не должна ни держать замок `self.direct`, ни занимать
        // рабочий поток runtime. Каждый запуск получает свой флаг остановки,
        // поэтому поток предыдущего запуска не может «ожить» при рестарте.
        self.spawn_own_presence_task(node_id.clone());

        self.state = EngineState::Running;
        self.events.emit(CoreEvent::EngineStarted {
            node_id: node_id.clone(),
        });

        true
    }

    fn start_async_runtime(&mut self, node_id: String) {
        let events_arc = Arc::clone(&self.events);
        let network_arc = Arc::clone(&self.network);
        let peer_addrs_arc = Arc::clone(&self.peer_addrs);
        let public_addr_arc = Arc::clone(&self.public_addr);
        let public_addr_alt_arc = Arc::clone(&self.public_addr_alt);
        let dht2 = self.dht.clone();
        let queue2 = self.message_queue.clone();
        let relay_queue2 = self.relay_queue.clone();
        let relay_custody2 = self.relay_custody.clone();
        let display_name = self.config.display_name.clone();
        let quic_port = self.config.quic_port;

        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build();

        match rt {
            Err(e) => {
                tracing::error!("Failed to create tokio runtime: {}", e);
            }
            Ok(runtime) => {
                // Independent of MQTT, gossip and the diagnostic screen.
                if let Some(custody) = relay_custody2.clone() {
                    let maintenance_queue = relay_queue2.clone();
                    let maintenance_epoch = custody.store.maintenance_epoch();
                    runtime.spawn(async move {
                        tokio::time::sleep(std::time::Duration::from_secs(5)).await;
                        loop {
                            if let Some(ref queue) = maintenance_queue { queue.cleanup_expired(); }
                            let store = custody.clone();
                            let outcome = tokio::task::spawn_blocking(move || store.store.maintenance_for_epoch(crate::network::relay_queue::utc_now_ms(), maintenance_epoch)).await;
                            match outcome {
                                Ok(Ok((expired, quarantine, tombstones, compacted))) => tracing::info!(
                                    "MESH maintenance: expired={} quarantine={} tombstones={} compacted={}", expired, quarantine, tombstones, compacted),
                                _ => tracing::warn!("MESH maintenance: deferred or interrupted; live data preserved"),
                            }
                            tokio::time::sleep(std::time::Duration::from_secs(300)).await;
                        }
                    });
                }

                let (mqtt_outbound_tx, mqtt_outbound_rx) =
                    tokio::sync::mpsc::channel(MQTT_OUTBOUND_COMMAND_CAPACITY);
                self.mqtt_outbound_tx = Some(mqtt_outbound_tx);

                let events_quic = Arc::clone(&events_arc);
                let network_quic = Arc::clone(&network_arc);
                let direct_slot = Arc::clone(&self.direct);
                let public_addr_stun = Arc::clone(&public_addr_arc);
                let public_addr_alt_stun = Arc::clone(&public_addr_alt_arc);
                let own_addr_changed_stun = Arc::clone(&self.own_addr_changed);
                // K4-2: приёмнику кадров нужны таблица адресов, расписание
                // поиска и свой публичный адрес (ответ «это я»).
                let peer_addrs_quic = Arc::clone(&peer_addrs_arc);
                let address_lookup_quic = Arc::clone(&self.address_lookup);
                // Азбука адресов: узнали адрес — записали (docs/ADDRESS_BOOK.md).
                let address_book_quic = Arc::clone(&self.address_book);
                let public_addr_quic = Arc::clone(&public_addr_arc);
                // K5-1: приёмнику кадров нужны хранилище копий, очередь
                // предложений и разрешение владельца на кастодию.
                let custody_hold_quic = Arc::clone(&self.custody_hold);
                let custody_offers_quic = Arc::clone(&self.custody_offers);
                let custody_enabled_quic = Arc::clone(&self.custody_enabled);
                // K5-2: файловая кастодия разбирает свои кадры отдельным
                // обработчиком (см. `handle_file_custody_frame`).
                let file_custody_quic = Arc::clone(&self.file_custody);
                let file_custody_scope_quic = Arc::clone(&self.presence_scope);

                let events_mdns = Arc::clone(&events_arc);
                let network_mdns = Arc::clone(&network_arc);
                let peer_addrs_mdns = Arc::clone(&peer_addrs_arc);
                let node_id_mdns = node_id.clone();
                let display_mdns = display_name.clone();
                let direct_mdns = Arc::clone(&self.direct);
                let public_addr_mdns = Arc::clone(&public_addr_arc);
                let address_book_mdns = Arc::clone(&self.address_book);

                let events_tcp = Arc::clone(&events_arc);
                let network_tcp = Arc::clone(&network_arc);

                // K1: общий QUIC-endpoint поднимаем СИНХРОННО внутри runtime,
                // чтобы к моменту возврата из start() рукоятка уже лежала в
                // self.direct и первая же отправка шла через пул.
                //
                // Входящие кадры разбирает тот же код, что и раньше
                // (handle_direct_frame); по возвращённому отправителю
                // транспорт усыновляет входящее соединение.
                let on_frame: crate::network::direct_transport::FrameHandler =
                    Arc::new(move |payload: Vec<u8>| {
                        // K5-2: кадры файловой кастодии (`fcust|…`) - сюда.
                        if payload.starts_with(FILE_CUSTODY_OFFER_PREFIX.as_bytes())
                            || payload.starts_with(FILE_CUSTODY_ACK_PREFIX.as_bytes())
                            || payload.starts_with(FILE_CUSTODY_DELIVER_PREFIX.as_bytes())
                            || payload.starts_with(FILE_CUSTODY_DROP_PREFIX.as_bytes())
                        {
                            return Self::handle_file_custody_frame(
                                &events_quic,
                                &network_quic,
                                &file_custody_scope_quic,
                                &file_custody_quic,
                                payload,
                            );
                        }
                        let our_addr = *public_addr_quic.lock().unwrap();
                        let custody_enabled = custody_enabled_quic
                            .load(std::sync::atomic::Ordering::Relaxed);
                        Self::handle_direct_frame(
                            &events_quic,
                            &network_quic,
                            &peer_addrs_quic,
                            &address_lookup_quic,
                            &custody_hold_quic,
                            &custody_offers_quic,
                            custody_enabled,
                            our_addr,
                            &address_book_quic,
                            payload,
                        )
                    });
                // Азбука адресов (docs/ADDRESS_BOOK.md): входящее
                // соединение = самый свежий адрес пира; записываем и в
                // память (peer_addrs), и в файл.
                let peer_addrs_inbound = Arc::clone(&peer_addrs_arc);
                let address_book_inbound = Arc::clone(&self.address_book);
                let on_inbound = Arc::new(move |sender: &str, addr: SocketAddr| {
                    presence_observation::remember_route(
                        &peer_addrs_inbound, &address_book_inbound, sender, addr,
                        crate::storage::models::now_ms(),
                    );
                });
                let discovery_identity = crate::crypto::signing_identity::installed_signing_identity()
                    .filter(|identity| identity.legacy_routing_node_id() == node_id);

                // F4 is deliberately unavailable when identity or durable storage is unavailable:
                // an in-memory callback must never answer a C1 durable range ACK. The existing F3
                // binary/text routes remain the compatibility fallback in that honest state.
                let mut on_file_session: Option<FileSessionHandler> = None;
                if let (Some(identity), Some(relay_path)) = (
                    discovery_identity.as_ref(),
                    self.config.relay_db_path.as_deref(),
                ) {
                    let ingress_path = std::path::Path::new(relay_path)
                        .with_file_name("apu_f4_file_session_ingress.sqlite");
                    match FileSessionIngressStore::open(&ingress_path) {
                        Ok(ingress) => {
                            let local_identity = Arc::clone(identity);
                            let handle = runtime.handle().clone();
                            let owner = std::thread::scope(|scope| {
                                scope
                                    .spawn(move || {
                                        handle.block_on(async move {
                                            FileSessionOwner::new(
                                                SocketAddr::from(([0, 0, 0, 0], 0)),
                                                local_identity,
                                                FileSessionOwnerConfig::default(),
                                            )
                                            .map(Arc::new)
                                        })
                                    })
                                    .join()
                                    .unwrap_or_else(|_| Err(crate::network::file_session_owner::FileSessionOwnerError::InvalidConfig("F4 owner startup thread panicked")))
                            });
                            match owner {
                                Ok(owner) => {
                                    let server = Arc::new(InboundFileSessionServer::new(
                                        Arc::clone(identity),
                                        Arc::clone(&self.peer_exchange),
                                        Arc::clone(&ingress),
                                        Arc::clone(&events_arc),
                                    ));
                                    let handler_server = Arc::clone(&server);
                                    on_file_session = Some(Arc::new(move |connection| {
                                        let server = Arc::clone(&handler_server);
                                        Box::pin(async move {
                                            server.handle_connection(connection).await;
                                        })
                                    }));
                                    self.file_session_owner = Some(owner);
                                    self.file_session_ingress = Some(ingress);
                                    tracing::info!(
                                        "F4: authenticated direct file sessions enabled with durable ingress {}",
                                        ingress_path.display()
                                    );
                                }
                                Err(error) => tracing::warn!(
                                    "F4: sender owner unavailable; retaining legacy file path: {}",
                                    error
                                ),
                            }
                        }
                        Err(error) => tracing::warn!(
                            "F4: durable ingress unavailable; retaining legacy file path: {}",
                            error
                        ),
                    }
                } else {
                    tracing::info!(
                        "F4: direct file sessions disabled (missing signing sidecar or durable app-private path)"
                    );
                }

                let on_exchange: Option<BoundFrameHandler> = discovery_identity.as_ref().map(|identity| {
                    let identity = Arc::clone(identity);
                    let directory = Arc::clone(&self.peer_exchange);
                    let addrs = Arc::clone(&peer_addrs_arc);
                    let book = Arc::clone(&self.address_book);
                    let own_scope = Arc::clone(&self.presence_scope);
                    let own_addr = Arc::clone(&public_addr_arc);
                    let network = Arc::clone(&network_arc);
                    let events = Arc::clone(&events_arc);
                    let assistance = Arc::clone(&self.peer_assistance);
                    let transport_slot = Arc::clone(&self.direct);
                    let lookup = Arc::clone(&self.address_lookup);
                    let hold = Arc::clone(&self.custody_hold);
                    let offers = Arc::clone(&self.custody_offers);
                    let custody_enabled = Arc::clone(&self.custody_enabled);
                    Arc::new(move |bytes: &[u8], binding: [u8; 32], remote: SocketAddr| {
                        let now = crate::storage::models::now_ms();
                        let public = *own_addr.lock().unwrap();
                        if bytes.starts_with(peer_assistance::ASSIST_MAGIC) {
                            let Some(effect) = assistance.handle(&identity, &directory, bytes, binding, remote, now) else {
                                return BoundFrameResult::default();
                            };
                            if let Some(payload) = effect.delivery {
                                // Inner sender/signature and file geometry were checked before
                                // decrypting/dispatch. Never treat the helper as the message author.
                                Self::handle_direct_frame(&events, &network, &addrs, &lookup, &hold, &offers,
                                    custody_enabled.load(std::sync::atomic::Ordering::Relaxed), public, &book, payload);
                            }
                            if let Some(transport) = transport_slot.lock().unwrap().clone() {
                                for (peer, operation) in effect.outbound {
                                    Self::spawn_assist_send(transport.clone(), Arc::clone(&identity), peer, operation);
                                }
                                if let Some((peer, endpoint)) = effect.probe {
                                    if let Some(request) = directory.probe(&identity, public, &peer.claims.node_id, endpoint, now) {
                                        Self::spawn_exchange_send(transport, Arc::clone(&identity), Arc::clone(&directory), Arc::clone(&book), request);
                                    }
                                }
                            }
                            return BoundFrameResult { sender: effect.sender, response: None };
                        }
                        let Some(effect) = directory.handle(&identity, bytes, binding, remote, public, now) else {
                            return BoundFrameResult::default();
                        };
                        // Third-party leases are only address hints. Serialize route
                        // decisions with the book so a delayed signed lease cannot
                        // overwrite a newer direct or broker observation in memory.
                        {
                            let mut addresses = addrs.lock().unwrap();
                            let observations = book.observations();
                            for (id, addr, observed_at) in effect.candidates {
                                if id == identity.legacy_routing_node_id() { continue; }
                                let current = addresses.get(&id).copied();
                                let learned_at = observations.get(&id).map(|(_, at)| *at).unwrap_or(0);
                                if current.is_none() || directory.needs_lookup(&id, current, learned_at, now) {
                                    presence_observation::remember_locked(&mut addresses, &book, &id, addr, observed_at);
                                    let public = format!("{}_public", id);
                                    presence_observation::remember_locked(&mut addresses, &book, &public, addr, observed_at);
                                } else if let Some(current) = current {
                                    // Preserve the working primary; remember a second stack only as an alternative.
                                    let public = format!("{}_public", id);
                                    if current.is_ipv6() != addr.is_ipv6() && !addresses.contains_key(&public) {
                                        presence_observation::remember_locked(&mut addresses, &book, &public, addr, observed_at);
                                    }
                                }
                            }
                            // The directly signed session is a fresh observation, not a forwarded hint.
                            presence_observation::remember_locked(&mut addresses, &book, &effect.sender_id, effect.sender_endpoint, now);
                            if is_public_endpoint(effect.sender_endpoint) {
                                let public = format!("{}_public", effect.sender_id);
                                presence_observation::remember_locked(&mut addresses, &book, &public, effect.sender_endpoint, now);
                            }
                        }
                        if own_scope.is_own(&effect.sender_id) {
                            if let Some(owner_key) = directory.pinned_key(&effect.sender_id) {
                                // The response is tied to the direct TLS session AND signed by
                                // this pinned owner. Forwarded leases never touch private history.
                                book.note_verified(&effect.sender_id, effect.sender_endpoint, owner_key, now);
                            }
                        }
                        let known = network.peers().into_iter().find(|p| p.peer_id == effect.sender_id);
                        let mut info = known.unwrap_or_else(|| PeerInfo::new(effect.sender_id.clone(), "Абонент".into()));
                        info.is_direct = true;
                        network.add_peer(info);
                        network.touch_peer(&effect.sender_id);
                        network.set_status(NetworkStatus::Connected);
                        // Each session-bound, owner-signed exchange is a new
                        // observation, not just the first insert into the map.
                        events.emit(CoreEvent::PeerDiscovered {
                            peer_id: effect.sender_id.clone(), display_name: "Абонент".into(),
                            is_local: !is_public_endpoint(effect.sender_endpoint), observed_at_ms: now,
                        });
                        BoundFrameResult { sender: Some(effect.sender_id), response: effect.response }
                    }) as BoundFrameHandler
                });
                let handle = runtime.handle().clone();
                // Отдельный поток: block_on запрещён изнутри другого runtime
                // (тесты), а из потока Kotlin - можно; так работает везде.
                let transport = std::thread::scope(|scope| {
                    scope
                        .spawn(move || {
                            handle.block_on(Self::open_direct_transport(
                                quic_port,
                                on_frame,
                                Some(on_inbound),
                                on_exchange,
                                on_file_session,
                            ))
                        })
                        .join()
                        .unwrap_or(None)
                });

                // Порт, который объявляем соседям по Wi-Fi: обычно 7777, но
                // если он занят (быстрый перезапуск) - тот, что достался.
                let advertised_port = transport
                    .as_ref()
                    .map(|(t, _)| t.local_addr().port())
                    .unwrap_or(quic_port);

                match transport {
                    Some((transport, side)) => {
                        // Настройка «только через relay» должна действовать и
                        // на только что поднятый endpoint: иначе после
                        // перезапуска службы прямой канал молча вернулся бы.
                        transport.set_relay_only(
                            self.network_path_relay_only
                                .load(std::sync::atomic::Ordering::Acquire),
                        );
                        *direct_slot.lock().unwrap() = Some(transport.clone());
                        let own_address_gossip = discovery_identity.as_ref().map(|identity| OwnAddressGossip {
                            identity: Arc::clone(identity),
                            transport: transport.clone(),
                            directory: Arc::clone(&self.peer_exchange),
                            book: Arc::clone(&self.address_book),
                        });
                        if let Some(identity) = discovery_identity {
                            runtime.spawn(Self::run_peer_exchange(
                                identity, transport, Arc::clone(&self.peer_exchange),
                                Arc::clone(&self.presence_scope), Arc::clone(&self.address_book), Arc::clone(&self.peer_assistance),
                                Arc::clone(&peer_addrs_arc), Arc::clone(&public_addr_arc),
                                Arc::clone(&public_addr_alt_arc),
                                Arc::clone(&self.address_lookup), node_id.clone(),
                                Arc::clone(&self.swarm_first),
                                Arc::clone(&self.outgoing_activity),
                            ));
                        } else {
                            tracing::info!("PEER EXCHANGE: no real signing sidecar; legacy discovery retained");
                        }
                        // STUN с того же сокета: отражённый адрес = адрес,
                        // на котором мы реально слушаем.
                        let policy_stun = Arc::clone(&self.swarm_first);
                        let activity_stun = Arc::clone(&self.outgoing_activity);
                        runtime.spawn(async move {
                            Self::run_stun_discovery(
                                public_addr_stun,
                                Arc::clone(&public_addr_alt_stun),
                                own_addr_changed_stun,
                                Some(side),
                                own_address_gossip,
                                policy_stun,
                                activity_stun,
                            )
                            .await;
                        });
                    }
                    None => {
                        // Endpoint не поднялся: прямой путь недоступен,
                        // остаются брокер и relay. STUN - по-старому, с
                        // временного сокета, чтобы presence всё же нёс адрес.
                        let policy_stun = Arc::clone(&self.swarm_first);
                        let activity_stun = Arc::clone(&self.outgoing_activity);
                        runtime.spawn(async move {
                            Self::run_stun_discovery(
                                public_addr_stun,
                                public_addr_alt_stun,
                                own_addr_changed_stun,
                                None,
                                None,
                                policy_stun,
                                activity_stun,
                            )
                            .await;
                        });
                    }
                }

                runtime.spawn(async move {
                    Self::run_tcp_listener(events_tcp, network_tcp, 7778).await;
                });

                // MQTT transport (internet fallback) вЂ” separate thread (EventLoop not Send)
                let events_mqtt = Arc::clone(&events_arc);
                let network_mqtt = Arc::clone(&network_arc);
                let peer_addrs_mqtt = Arc::clone(&peer_addrs_arc);
                let node_id_mqtt = node_id.clone();
                let display_mqtt = display_name.clone();
                let public_addr_mqtt = Arc::clone(&public_addr_arc);
                let queue_mqtt = queue2.clone();
                let relay_queue_mqtt = relay_queue2.clone();
                let relay_custody_mqtt = relay_custody2.clone();
                // K4: тому же циклу нужен список «своих» и расписание маяка.
                let presence_scope_mqtt = Arc::clone(&self.presence_scope);
                // Азбука адресов: публичный адрес из брокер-presence — тоже наш.
                let address_book_mqtt = Arc::clone(&self.address_book);
                // Обмен подписанной identity через брокер: единственный канал,
                // который живёт под VPN, когда STUN/прямые пути мертвы.
                let directory_mqtt = Arc::clone(&self.peer_exchange);
                // K4-3: свой брокер из настроек (если задан) - первым.
                // Своё значение — если оно задано (и из конфига на старте, и
                // из настроек уже во время работы): сессия читает общий слот.
                {
                    let mut slot = self.own_broker_shared.lock().unwrap();
                    if slot.is_none() {
                        *slot = self.own_broker_endpoint();
                    }
                }
                let own_broker_mqtt = Arc::clone(&self.own_broker_shared);
                let policy_mqtt = Arc::clone(&self.swarm_first);
                let activity_mqtt = Arc::clone(&self.outgoing_activity);
                let custody_hold_mqtt = Arc::clone(&self.custody_hold);
                // Посредничество для чужих сообщений решается приложением
                // (зарядка + Wi-Fi): цикл MQTT читает флаг на каждом чужом кадре.
                let foreign_transit_mqtt = Arc::clone(&self.foreign_transit_allowed);
                let activity_mdns = Arc::clone(&self.outgoing_activity);
                std::thread::spawn(move || {
                    let rt = tokio::runtime::Builder::new_current_thread()
                        .enable_all()
                        .build()
                        .unwrap();
                    rt.block_on(async move {
                        Self::run_mqtt_transport(
                            events_mqtt,
                            network_mqtt,
                            peer_addrs_mqtt,
                            node_id_mqtt,
                            display_mqtt,
                            public_addr_mqtt,
                            queue_mqtt,
                            relay_queue_mqtt,
                            relay_custody_mqtt,
                            presence_scope_mqtt,
                            own_broker_mqtt,
                            address_book_mqtt,
                            directory_mqtt,
                            mqtt_outbound_rx,
                            policy_mqtt,
                            activity_mqtt,
                            custody_hold_mqtt,
                            foreign_transit_mqtt,
                        ).await;
                    });
                });

                runtime.spawn(async move {
                    Self::run_mdns_discovery(
                        events_mdns,
                        network_mdns,
                        peer_addrs_mdns,
                        node_id_mdns,
                        display_mdns,
                        advertised_port,
                        dht2,
                        queue2,
                        direct_mdns,
                        public_addr_mdns,
                        address_book_mdns,
                        activity_mdns,
                    ).await;
                });


                self.runtime = Some(runtime);
                tracing::info!("Async runtime started (mDNS + QUIC)");
            }
        }
    }

    /// Поднять общий QUIC-endpoint: порт `quic_port` (несколько попыток -
    /// после быстрого перезапуска старый сокет освобождается не мгновенно),
    /// иначе любой свободный порт: соседям по Wi-Fi он уйдёт через mDNS, а
    /// всем остальным - через STUN с этого же сокета.
    async fn open_direct_transport(
        quic_port: u16,
        on_frame: crate::network::direct_transport::FrameHandler,
        on_inbound: Option<crate::network::direct_transport::InboundHandler>,
        on_exchange: Option<BoundFrameHandler>,
        on_file_session: Option<FileSessionHandler>,
    ) -> Option<(DirectTransport, crate::network::quic_client::UdpSideChannel)> {
        // Dual-stack: привязка к `[::]` (внутри `QuicClient` сокет получает
        // `only_v6 = false`, то есть принимает и IPv4). Если IPv6 на устройстве
        // нет, `dual_stack::bind_udp_dual` откатывается на `0.0.0.0` — прежнее
        // поведение для IPv4-only телефонов сохраняется.
        let mut last_error = String::new();
        for attempt in 0..6u32 {
            let port = if attempt < 5 { quic_port } else { 0 };
            match DirectTransport::start_with_handlers(
                crate::network::dual_stack::any_v6(port),
                Arc::clone(&on_frame),
                on_inbound.clone(),
                on_exchange.clone(),
                on_file_session.clone(),
            ) {
                Ok((transport, side)) => {
                    if port == 0 {
                        tracing::warn!(
                            "DIRECT: port {} busy ({}), using {}",
                            quic_port,
                            last_error,
                            transport.local_addr()
                        );
                    } else {
                        tracing::info!("DIRECT: shared QUIC endpoint on {}", transport.local_addr());
                    }
                    return Some((transport, side));
                }
                Err(e) => {
                    last_error = e;
                    tokio::time::sleep(std::time::Duration::from_millis(200)).await;
                }
            }
        }
        tracing::error!("DIRECT: shared QUIC endpoint failed: {}", last_error);
        None
    }

    /// Разбор одного входящего кадра прямого канала (QUIC).
    ///
    /// Возвращает идентификатор отправителя (`pk_…`), если кадр принят -
    /// по нему `DirectTransport` усыновляет входящее соединение, чтобы наш
    /// ответ ушёл по уже пробитому пути.
    #[allow(clippy::too_many_arguments)]
    /// K5-2: кадры файловой кастодии (`fcust|…`).
    ///
    /// Четыре роли, как и у сообщений в K5-1: нам предлагают подержать кусок,
    /// нам отвечают на наше предложение, нам отдают кусок, который держал
    /// сосед, и нам говорят, что копия больше не нужна. Разбор вынесен в
    /// отдельную функцию: у файловой кастодии свои проверки (размер, срок,
    /// «свои»), а общий обработчик кадров остаётся прежним.
    ///
    /// Возвращаем то же, что и общий обработчик: узел, чьё входящее
    /// соединение стоит усыновить (`None` - нечего).
    fn handle_file_custody_frame(
        events: &EventBus,
        network: &NetworkManagerFfi,
        scope: &PresenceScope,
        hub: &Arc<FileCustodyHub>,
        payload: Vec<u8>,
    ) -> Option<String> {
        let our_id = network.local_node_id().unwrap_or_default();
        let decoded = String::from_utf8_lossy(&payload);

        // Нам предлагают подержать кусок чужого файла.
        if let Some(unit) = parse_file_offer_frame(&decoded) {
            // Своё же предложение обратно не берём: мы и есть автор.
            if unit.origin_node_id == our_id || unit.recipient_node_id == our_id {
                return None;
            }
            let now = crate::storage::models::now_ms();
            if unit.expires_at_ms <= now {
                tracing::debug!("FILE CUSTODY K5: offer {} is already expired", unit.unit_id);
                return None;
            }
            // Держим только «своим» (контакты, участники групп) и только по
            // разрешению владельца; срок не длиннее недели, место ограничено.
            let ack = if !hub.is_enabled() || !scope.is_own(&unit.origin_node_id) {
                FileCustodyAck::Refused
            } else if unit.expires_at_ms - now > MAX_FILE_CUSTODY_TTL_MS {
                FileCustodyAck::Refused
            } else if hub.hold.held_len() >= MAX_FILE_CUSTODY_HELD_UNITS
                || hub.hold.held_bytes().saturating_add(unit.frame.len())
                    > MAX_FILE_CUSTODY_HELD_BYTES
            {
                FileCustodyAck::Full
            } else {
                FileCustodyAck::Stored
            };

            let (ack, receipt) = if ack == FileCustodyAck::Stored {
                match Self::store_offered_unit(hub, &unit, now) {
                    (FileCustodyAck::Stored, receipt) => {
                        if !hub.hold.hold(unit.clone()) {
                            tracing::warn!(
                                "FILE CUSTODY K5: {} stored but not indexed for delivery",
                                unit.unit_id
                            );
                        }
                        (FileCustodyAck::Stored, receipt)
                    }
                    (other, _) => (other, None),
                }
            } else {
                (ack, None)
            };

            tracing::info!(
                "FILE CUSTODY K5: offer {} for {} from {} -> {}",
                unit.unit_id,
                unit.recipient_node_id,
                unit.origin_node_id,
                ack.as_str()
            );
            // Ответ шлёт поток presence: приёмник кадров не блокируем.
            hub.hold.queue_outbound(
                &unit.origin_node_id,
                file_ack_payload(&unit.unit_id, ack, receipt.as_deref()),
            );
            return Some(unit.origin_node_id);
        }

        // Нам отвечают на наше предложение.
        if let Some((unit_id, ack, receipt)) = parse_file_ack_frame(&decoded) {
            let enough = hub.offers.note_ack(&unit_id, ack, receipt);
            tracing::info!(
                "FILE CUSTODY K5: answer for {} -> {} (copies enough: {})",
                unit_id,
                ack.as_str(),
                enough
            );
            return None;
        }

        // Сосед отдаёт кусок, который держал для нас.
        if let Some((origin, recipient, unit_id, chunk)) =
            parse_file_deliver_frame(&decoded)
        {
            if recipient != our_id {
                return None;
            }
            // Двое соседей могли принести один и тот же кусок: второй раз
            // показывать его приложению не нужно. Соединение всё равно
            // усыновляем - сосед нам ещё пригодится.
            if hub.hold.note_delivered(&unit_id) {
                tracing::info!("FILE CUSTODY K5: delivered {} from {}", unit_id, origin);
                events.emit(CoreEvent::FileChunkReceived {
                    transfer_id: bytes_to_hex(&chunk.transfer_id),
                    chunk_index: chunk.chunk_index,
                    chunk_offset: chunk.chunk_offset,
                    ciphertext_chunk_len: chunk.ciphertext_chunk_len,
                    ciphertext: chunk.ciphertext,
                });
            }
            return Some(origin);
        }

        // Копия больше не нужна: её отдали получателю.
        if let Some(unit_id) = parse_file_drop_frame(&decoded) {
            let stopped = hub.offers.remove(&unit_id);
            let dropped = hub.hold.remove(&unit_id);
            tracing::info!(
                "FILE CUSTODY K5: {} delivered elsewhere (stopped offering: {}, dropped local copy: {})",
                unit_id,
                stopped,
                dropped
            );
            return None;
        }

        None
    }

    /// Положить предложенный кусок на склад и получить подписанную квитанцию.
    ///
    /// Квитанция подписывается установленной личностью устройства - той же,
    /// что подписывает направленные приглашения. Без неё брать кусок нельзя:
    /// автор просил именно доказательство хранения, а не «ладно».
    fn store_offered_unit(
        hub: &Arc<FileCustodyHub>,
        unit: &FileCustodyUnit,
        now_ms: i64,
    ) -> (FileCustodyAck, Option<Vec<u8>>) {
        let Some(store) = hub.store() else {
            return (FileCustodyAck::Refused, None);
        };
        let Some(signer) = crate::crypto::signing_identity::installed_signing_identity() else {
            tracing::info!("FILE CUSTODY K5: no signing identity installed, refusing to store");
            return (FileCustodyAck::Refused, None);
        };
        let custodian_node_id = format!("pk_{}", signer.key_id());
        // Квитанция требует, чтобы автор, хранитель и получатель были разными.
        if custodian_node_id == unit.origin_node_id || custodian_node_id == unit.recipient_node_id {
            return (FileCustodyAck::Refused, None);
        }
        let chunk = match FileFrameV1::decode(&unit.frame) {
            Ok(FileFrameV1::ChunkData(chunk)) => chunk,
            _ => return (FileCustodyAck::Refused, None),
        };
        // На складе автор значится под своей личностью кастодии: квитанция
        // связывает имя и ключ попарно (`pk_` + sha256 ключа), а сетевое имя
        // автора к подписи отношения не имеет.
        let origin = FileCustodyPeer {
            node_id: file_custody_origin_node_id(&unit.origin_custody_public_key),
            ed25519_public_key: unit.origin_custody_public_key,
        };
        match store.store_range_with_signed_receipt(
            &origin,
            true,
            &unit.recipient_node_id,
            &chunk,
            now_ms,
            unit.expires_at_ms,
            &custodian_node_id,
            &*signer,
        ) {
            Ok(outcome) => match outcome.receipt().encode() {
                Ok(receipt) => {
                    tracing::info!(
                        "FILE CUSTODY K5: stored {} for {} from {}",
                        unit.unit_id,
                        unit.recipient_node_id,
                        unit.origin_node_id
                    );
                    (FileCustodyAck::Stored, Some(receipt))
                }
                Err(error) => {
                    tracing::warn!(
                        "FILE CUSTODY K5: receipt for {} cannot be encoded: {}",
                        unit.unit_id,
                        error
                    );
                    (FileCustodyAck::Refused, None)
                }
            },
            Err(error) => {
                let ack = match error {
                    FileCustodyError::GlobalQuotaExceeded
                    | FileCustodyError::OriginQuotaExceeded
                    | FileCustodyError::TransferLimitExceeded
                    | FileCustodyError::RangeLimitExceeded
                    | FileCustodyError::RateLimitExceeded
                    | FileCustodyError::DiskFull => FileCustodyAck::Full,
                    _ => FileCustodyAck::Refused,
                };
                tracing::info!("FILE CUSTODY K5: cannot store {}: {}", unit.unit_id, error);
                (ack, None)
            }
        }
    }

    fn handle_direct_frame(
        events: &EventBus,
        network: &NetworkManagerFfi,
        peer_addrs: &Arc<Mutex<HashMap<String, SocketAddr>>>,
        lookup: &Arc<AddressLookup>,
        hold: &Arc<CustodyHold>,
        offers: &Arc<CustodyOffers>,
        custody_enabled: bool,
        our_addr: Option<SocketAddr>,
        address_book: &Arc<AddressBook>,
        payload: Vec<u8>,
    ) -> Option<String> {
        // K4-1: личный presence «своим» (см. `network::presence_scope`).
        // Кадр - текстовая строка «ppres|…», первое поле не `pk_…`, поэтому
        // старые сборки молча отбрасывают его тем же стражем, что и любой
        // чужой кадр: правило N ↔ N-1 не нарушено, старый отправитель идёт в
        // общий топик, как раньше.
        if payload.starts_with(DIRECT_PRESENCE_PREFIX.as_bytes()) {
            let decoded = String::from_utf8_lossy(&payload);
            match parse_direct_presence(&decoded) {
                Some(presence) => {
                    // Версия формата и срок годности - та же арифметика, что и
                    // в обработчике presence из брокера: старое не берём.
                    if presence.version.saturating_add(crate::config::defaults::PRESENCE_VERSION_TOLERANCE)
                        <= crate::config::defaults::PRESENCE_VERSION
                    {
                        crate::engine::outgoing_activity::POWER_COUNTERS
                            .presence_rejected_version
                            .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                        tracing::info!(
                            "PRESENCE K4: ignored personal presence from {} - version {} is too old",
                            presence.node_id,
                            presence.version
                        );
                        return None;
                    }
                    if presence.version == crate::config::defaults::PRESENCE_VERSION {
                        crate::engine::outgoing_activity::POWER_COUNTERS
                            .presence_current_version
                            .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                    } else {
                        crate::engine::outgoing_activity::POWER_COUNTERS
                            .presence_old_version
                            .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                    }
                    if network.local_node_id().as_deref() == Some(presence.node_id.as_str()) {
                        return None;
                    }
                    let outcome = presence_observation::observe(
                        events, network, peer_addrs, address_book,
                        PresenceObservation {
                            peer_id: &presence.node_id, display_name: &presence.display_name,
                            addr: presence.addr, sent_at_ms: presence.sent_at_ms, is_local: false,
                        },
                        crate::storage::models::now_ms(), false,
                    );
                    // Only a fresh frame can mark the peer online or adopt its
                    // inbound connection. Personal presence is still legacy,
                    // unsigned self-assertion, not a verified PEX identity.
                    return if outcome == PresenceOutcome::Live { Some(presence.node_id) } else { None };
                }
                None => {
                    tracing::debug!("QUIC: malformed personal presence frame dropped");
                    return None;
                }
            }
        }

        // K4-2: вопрос «где узел …?» - поиск адреса напрямую, без брокера
        // (см. `network::address_lookup`). Отвечаем адресом цели, если знаем
        // его, и всегда - кольцом ближайших по XOR-расстоянию узлов, чтобы
        // спрашивающий мог продолжить поиск сам.
        if payload.starts_with(LOOKUP_QUERY_PREFIX.as_bytes()) {
            let decoded = String::from_utf8_lossy(&payload);
            let Some(query) = parse_query(&decoded) else {
                tracing::debug!("QUIC: malformed address query dropped");
                return None;
            };
            let Some(our_id) = network.local_node_id() else {
                return None;
            };
            if query.target_id == our_id {
                // Спрашивают про нас: отвечаем своим публичным адресом, если
                // STUN его уже нашёл. Кольцо соседей тут не нужно.
                if let Some(own) = our_addr {
                    lookup.queue_reply(
                        &query.from_id,
                        reply_payload(&our_id, &query.target_id, Some(own), &[]),
                    );
                }
                return Some(query.from_id);
            }
            // Часть 4: у цели может быть два известных адреса — по одному на
            // стек (основной ключ и `_public`, куда попадает второй стек из
            // каталога, mDNS и presence). Отдаём оба в одном ответе.
            let answer: Vec<SocketAddr> = {
                let addrs = peer_addrs.lock().unwrap();
                let mut found: Vec<SocketAddr> = Vec::new();
                if let Some(addr) = addrs.get(&query.target_id) {
                    found.push(*addr);
                }
                if let Some(addr) = addrs.get(&format!("{}_public", query.target_id)) {
                    found.push(*addr);
                }
                found
            };
            // Кандидатов собираем обычным циклом: с цепочками итераторов тут
            // легко промахнуться типом (`&&String` против `String`), а собрать
            // надо ровно `Vec<(String, SocketAddr)>`.
            let mut candidates: Vec<(String, SocketAddr)> = Vec::new();
            {
                let addrs = peer_addrs.lock().unwrap();
                for (node_id, node_addr) in addrs.iter() {
                    if !node_id.starts_with("pk_") {
                        continue;
                    }
                    if node_id == &query.from_id || node_id == &query.target_id {
                        continue;
                    }
                    candidates.push((node_id.clone(), *node_addr));
                }
            }
            let closer: Vec<(String, SocketAddr)> = sort_closer(&query.target_id, candidates)
                .into_iter()
                .take(MAX_CLOSER_NODES)
                .collect();
            tracing::info!(
                "DHT K4: query from {} about {} - {} address(es), {} closer node(s)",
                query.from_id,
                query.target_id,
                answer.len(),
                closer.len()
            );
            lookup.queue_reply(
                &query.from_id,
                reply_payload_multi(&our_id, &query.target_id, answer, &closer),
            );
            // Отправителя возвращаем: транспорт усыновит входящее соединение,
            // и ответ уйдёт по нему даже за строгим NAT.
            return Some(query.from_id);
        }

        // K4-2: ответ на наш вопрос - запоминаем адреса. Своих адресов не
        // перетираем: присутствие узла и mDNS авторитетнее чужого ответа
        // (иначе один вредный узел мог бы увести наши отправки в сторону).
        if payload.starts_with(LOOKUP_REPLY_PREFIX.as_bytes()) {
            let decoded = String::from_utf8_lossy(&payload);
            let Some(reply) = parse_reply(&decoded) else {
                tracing::debug!("QUIC: malformed address reply dropped");
                return None;
            };
            let mut recorded = 0usize;
            {
                let mut addrs = peer_addrs.lock().unwrap();
                if let Some(target_addr) = reply.addr {
                    if reply.target_id != reply.from_id && (!addrs.contains_key(&reply.target_id)
                        || lookup.may_refresh_from(&reply.target_id, &reply.from_id, crate::storage::models::now_ms())) {
                        if presence_observation::remember_locked(
                            &mut addrs, address_book, &reply.target_id, target_addr,
                            crate::storage::models::now_ms(),
                        ) { recorded += 1; }
                    }
                }
                for (node_id, node_addr) in reply.closer.iter() {
                    if node_id == &reply.from_id {
                        continue;
                    }
                    // Часть 4: адрес самой цели во второй раз — это её второй
                    // стек. Храним под ключом `_public` (так же, как public
                    // адрес из presence): основной путь не перетираем, а
                    // каталог/PEX пробуют запасной, если первый не ответил.
                    let key = if node_id == &reply.target_id {
                        format!("{}_public", node_id)
                    } else {
                        node_id.clone()
                    };
                    if addrs.contains_key(&key) {
                        continue;
                    }
                    if presence_observation::remember_locked(
                        &mut addrs, address_book, &key, *node_addr,
                        crate::storage::models::now_ms(),
                    ) { recorded += 1; }
                }
            }
            if recorded > 0 { lookup.forget(&reply.target_id); }
            network.touch_peer(&reply.from_id);
            if recorded > 0 {
                tracing::info!(
                    "DHT K4: {} answered about {}, remembered {} address(es)",
                    reply.from_id,
                    reply.target_id,
                    recorded
                );
            } else {
                tracing::info!(
                    "DHT K4: {} does not know {}, asking the next peer",
                    reply.from_id,
                    reply.target_id
                );
            }
            return Some(reply.from_id);
        }

        // K5-1: кастодия у соседей (см. `network::custody_relay`). Здесь три
        // роли: нам предлагают подержать чужое сообщение, нам отвечают на
        // наше предложение и нам отдают копию, которую держал сосед.
        if payload.starts_with(CUSTODY_OFFER_PREFIX.as_bytes()) {
            let decoded = String::from_utf8_lossy(&payload);
            let Some(held) = parse_envelope_frame(
                &decoded,
                CUSTODY_OFFER_PREFIX,
                crate::storage::models::now_ms(),
            ) else {
                tracing::debug!("CUSTODY: malformed offer frame dropped");
                return None;
            };
            // Своё же сообщение обратно не берём: мы его и отправили.
            if Some(held.origin.as_str()) == network.local_node_id().as_deref() {
                return None;
            }
            // Нам предлагают то, что адресовано нам самим - это не кастодия,
            // а доставка: показываем сообщение и подтверждаем.
            if held.recipient == network.local_node_id().unwrap_or_default() {
                if hold.note_delivered(&held.msg_id) {
                    if let Some((msg_id, origin, chat_scope, text)) =
                        delivered_message(&held.envelope)
                    {
                        events.emit(CoreEvent::MessageReceived {
                            message_id: msg_id,
                            chat_id: chat_scope,
                            sender_id: origin,
                            text,
                            timestamp: crate::storage::models::now_ms(),
                        });
                    }
                }
                return Some(held.origin);
            }
            let decision = hold.hold(held.clone(), custody_enabled);
            tracing::info!(
                "CUSTODY K5: offer {} for {} from {} -> {}",
                held.msg_id,
                held.recipient,
                held.origin,
                decision.as_str()
            );
            // Ответ шлём отправителю: он должен знать, сколько копий взяли.
            // Отправляет его поток presence - приёмник кадров не блокируется.
            if decision == CustodyAck::Accepted {
                hold.queue_outbound(&held.origin, ack_payload(&held.msg_id, decision));
            } else {
                hold.queue_outbound(&held.origin, ack_payload(&held.msg_id, decision));
            }
            return Some(held.origin);
        }

        if payload.starts_with(CUSTODY_ACK_PREFIX.as_bytes()) {
            let decoded = String::from_utf8_lossy(&payload);
            if let Some((msg_id, ack)) = parse_ack(&decoded) {
                let enough = offers.note_ack(&msg_id, ack);
                tracing::info!(
                    "CUSTODY K5: answer for {} -> {} (copies enough: {})",
                    msg_id,
                    ack.as_str(),
                    enough
                );
            } else {
                tracing::debug!("CUSTODY: malformed ack frame dropped");
            }
            return None;
        }

        if payload.starts_with(CUSTODY_DELIVER_PREFIX.as_bytes()) {
            let decoded = String::from_utf8_lossy(&payload);
            let Some(held) = parse_envelope_frame(
                &decoded,
                CUSTODY_DELIVER_PREFIX,
                crate::storage::models::now_ms(),
            ) else {
                tracing::debug!("CUSTODY: malformed delivery frame dropped");
                return None;
            };
            // Доставка только для нас; чужие копии не принимаем.
            if held.recipient != network.local_node_id().unwrap_or_default() {
                return None;
            }
            // Двое соседей могли принести одно и то же сообщение: второе
            // показывать не нужно, но соединение всё равно усыновляем.
            if hold.note_delivered(&held.msg_id) {
                if let Some((msg_id, origin, chat_scope, text)) = delivered_message(&held.envelope) {
                    tracing::info!("CUSTODY K5: delivered {} from {} via peer", msg_id, origin);
                    events.emit(CoreEvent::MessageReceived {
                        message_id: msg_id,
                        chat_id: chat_scope,
                        sender_id: origin,
                        text,
                        timestamp: crate::storage::models::now_ms(),
                    });
                }
            }
            return Some(held.origin);
        }

        if payload.starts_with(CUSTODY_DROP_PREFIX.as_bytes()) {
            let decoded = String::from_utf8_lossy(&payload);
            match parse_drop(&decoded) {
                Some(msg_id) => {
                    let removed = hold.remove(&msg_id);
                    offers.remove(&msg_id);
                    tracing::info!(
                        "CUSTODY K5: {} reported delivered, our copy removed: {}",
                        msg_id,
                        removed
                    );
                }
                None => tracing::debug!("CUSTODY: malformed drop frame dropped"),
            }
            return None;
        }

        // K3: бинарный кадр файла (магик APUF, `file_wire`). В кадре нет
        // отправителя — получатель определяет его по transferId и
        // направлению своей передачи, а подлинность байтов гарантирует
        // AES-GCM тег целого куска (подложный кадр не расшифруется).
        // Усыновлять соединение по такому кадру нечего: возвращаем None.
        // Телефоны до K3 этот магик не знают: кадр не проходит проверку
        // конверта ниже (первое поле не `pk_…`) и молча отбрасывается.
        if payload.len() >= 12 && payload[..4] == FILE_WIRE_MAGIC[..] {
            match FileFrameV1::decode(&payload) {
                Ok(FileFrameV1::ChunkData(chunk)) => {
                    events.emit(CoreEvent::FileChunkReceived {
                        transfer_id: bytes_to_hex(&chunk.transfer_id),
                        chunk_index: chunk.chunk_index,
                        chunk_offset: chunk.chunk_offset,
                        ciphertext_chunk_len: chunk.ciphertext_chunk_len,
                        ciphertext: chunk.ciphertext,
                    });
                    return None;
                }
                Ok(FileFrameV1::Capabilities(capabilities)) => {
                    // Кадры возможностей пока никто не шлёт по этому каналу
                    // (переговоры в ядре ещё не задействованы) — принимаем
                    // тихо, чтобы будущая версия не роняла приём.
                    tracing::debug!(
                        "QUIC: file capabilities frame (max payload {} bytes) accepted",
                        capabilities.max_frame_payload_bytes
                    );
                    return None;
                }
                Err(e) => {
                    tracing::warn!("QUIC: invalid APUF frame ({} bytes): {}", payload.len(), e);
                    return None;
                }
            }
        }

        let decoded = String::from_utf8_lossy(&payload);
        let parts: Vec<&str> = decoded.splitn(4, '|').collect();

        // Отправитель обязан быть узлом (pk_…): строка без
        // конверта (голый APUCALL1|ab|…) иначе разбиралась как
        // сообщение от узла «APUCALL1», и телефон заводил
        // контакт-призрак. Тот же страж - на TCP и MQTT.
        if parts.len() == 4 && parts[0].starts_with("pk_") {
            let sender_id = parts[0].to_string();
            let message_id = parts[1].to_string();
            let chat_id = parts[2].to_string();
            let text = parts[3].to_string();

            tracing::info!(
                "QUIC: received message from {} in chat {} ({} bytes)",
                sender_id,
                chat_id,
                text.len()
            );

            network.add_peer(PeerInfo::new(sender_id.clone(), "Unknown".into()));
            network.touch_peer(&sender_id);
            network.set_status(NetworkStatus::Connected);

            events.emit(CoreEvent::MessageReceived {
                message_id,
                chat_id,
                sender_id: sender_id.clone(),
                text,
                timestamp: crate::storage::models::now_ms(),
            });
            // Он только что написал по своему живому соединению: отметка
            // «в сети» обязана появиться, даже если presence-кадр не дошёл.
            presence_observation::note_live_sender(
                &events, &network, &sender_id, "", crate::storage::models::now_ms(),
            );
            Some(sender_id)
        } else {
            tracing::warn!("QUIC: invalid payload format ({} bytes)", payload.len());
            None
        }
    }

    #[allow(clippy::too_many_arguments)]
    async fn run_mdns_discovery(
        events: Arc<EventBus>,
        network: Arc<NetworkManagerFfi>,
        peer_addrs: Arc<Mutex<HashMap<String, SocketAddr>>>,
        node_id: String,
        display_name: String,
        port: u16,
        dht: Option<Arc<Mutex<RoutingTable>>>,
        dht_queue: Option<Arc<crate::network::message_queue::MessageQueue>>,
        direct: Arc<Mutex<Option<DirectTransport>>>,
        public_addr: Arc<Mutex<Option<SocketAddr>>>,
        address_book: Arc<AddressBook>,
        outgoing_activity: Arc<super::outgoing_activity::OutgoingActivityGate>,
    ) {
        use crate::network::mdns::MdnsService;
        use std::time::Duration;
        // Device key id of this installation (P3): published so that devices of one account
        // can be told apart on the LAN. None until the app sets it.
        let local_device = crate::network::device_endpoints::local_device_id_hex();
        // Порог повторного обхода LAN внутри окна переписки. Полный обход —
        // пять секунд мультикаста; новый телефон появляется реже.
        const MDNS_WINDOW_MIN_RESCAN: Duration = Duration::from_secs(120);

        let mdns = match MdnsService::new() {
            Ok(m) => m,
            Err(e) => {
                tracing::error!("mDNS init failed: {}", e);
                return;
            }
        };

        // Внешний адрес для TXT-записи mDNS берём из общего STUN (K1: он
        // спрашивается с QUIC-сокета, см. run_stun_discovery). Раньше здесь
        // был отдельный запрос с временного сокета - его адрес был бесполезен.
        // Даём STUN несколько секунд на первый ответ.
        let public_addr_str = {
            let mut waited = 0u32;
            loop {
                let current = public_addr.lock().unwrap().map(|a| a.to_string());
                if current.is_some() || waited >= 6 {
                    break current;
                }
                tokio::time::sleep(Duration::from_secs(1)).await;
                waited += 1;
            }
        };
        if let Some(ref a) = public_addr_str {
            tracing::info!("mDNS: external addr for TXT = {}", a);
        }

        if let Err(e) = mdns.publish_self_device(&node_id, port, &display_name, 1, public_addr_str.as_deref(), local_device.as_deref()).await {
            tracing::warn!("mDNS publish failed: {}", e);
        } else {
            super::outgoing_activity::POWER_COUNTERS
                .mdns_publishes
                .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            tracing::info!("mDNS: published self as {} port {}", display_name, port);
        }

        // Bounded re-publish: the one-shot announcement dies when the phone switches
        // networks (Wi-Fi/hotspot/mobile), leaving it invisible to LAN peers. Refresh the
        // service so LAN-direct delivery keeps working after network changes.
        let mut last_publish = std::time::Instant::now();
        // Последний опубликованный внешний адрес: перепубликация нужна по
        // существу только тогда, когда он сменился.
        let mut published_addr = public_addr_str.clone();
        // Время последнего полного обхода LAN внутри окна переписки.
        let mut last_scan: Option<std::time::Instant> = None;
        loop {
            // Адрес перечитываем каждый круг: он же нужен и для QR-подсказок.
            let current_addr = public_addr.lock().unwrap().map(|a| a.to_string());
            // Каждую минуту перепубликовывать нечего: в отчёте 2026-11-25 03:15
            // адрес не менялся ни разу, а публикаций было 5 за 5 минут.
            // Публикуем сразу, если адрес сменился (сеть), и планово — не чаще
            // тихого интервала.
            let addr_changed = current_addr != published_addr;
            if addr_changed
                || last_publish.elapsed() >= Duration::from_secs(super::outgoing_activity::IDLE_MDNS_REFRESH_SECS)
            {
                let _ = mdns.unpublish().await;
                match mdns
                    .publish_self_device(&node_id, port, &display_name, 1, current_addr.as_deref(), local_device.as_deref())
                    .await
                {
                    Ok(()) => {
                        super::outgoing_activity::POWER_COUNTERS
                            .mdns_publishes
                            .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                        tracing::info!("mDNS: re-published self as {} port {}", display_name, port)
                    }
                    Err(e) => tracing::warn!("mDNS re-publish failed: {}", e),
                }
                published_addr = current_addr;
                last_publish = std::time::Instant::now();
            }
            // QR-подсказки: свои адреса (LAN + публичный) для офферов пэйринга,
            // чтобы сканирующий телефон шёл сразу к нам, а не ждал обнаружения.
            {
                // Свои адреса (LAN + публичный) в формате `SocketAddr`: IPv6
                // впереди IPv4, без link-local. Раньше фильтр `is_ipv4()`
                // выбрасывал IPv6 из QR, и в сети только-v6 сканирующий телефон
                // не получал ни одного рабочего адреса.
                let mut hints = crate::network::dual_stack::contact_hints(port, 4);
                if let Some(public) = public_addr.lock().unwrap().map(|a| a.to_string()) {
                    if !hints.contains(&public) {
                        hints.push(public);
                    }
                }
                crate::network::device_endpoints::set_local_contact_hints(hints);
            }
            // Полный обход LAN стоит пяти секунд мультикаста. В отчёте
            // 2026-11-25 03:15 их было 13 за 5 минут: каждое окно переписки
            // будило цикл, а цикл сразу начинал обход. Новый телефон на LAN
            // появляется не чаще, чем раз в пару минут, поэтому внутри окна
            // держим этот порог (вне окна — прежние 20 минут).
            if let Some(last) = last_scan {
                let remaining = MDNS_WINDOW_MIN_RESCAN.saturating_sub(last.elapsed());
                if !remaining.is_zero() {
                    // Ждём остаток порога, но не дольше 30 с: закрытие окна
                    // должно возвращать цикл к тихому шагу, а не к получасовому.
                    outgoing_activity
                        .sleep_or_wake(remaining.min(Duration::from_secs(30)))
                        .await;
                    continue;
                }
            }
            last_scan = Some(std::time::Instant::now());
            super::outgoing_activity::POWER_COUNTERS
                .mdns_scans
                .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            match mdns.discover(Duration::from_secs(5)).await {
                Err(e) => tracing::warn!("mDNS discover error: {}", e),
                Ok(nodes) => {
                    for node in nodes {
                        // Devices of this account share our node_id: remember their LAN
                        // endpoint by device id, never as the node route.
                        if let Some(ref dev) = node.device_id_hex {
                            if !crate::network::device_endpoints::is_local_device(dev) {
                                crate::network::device_endpoints::record_device_endpoint(dev, node.address);
                            }
                        }
                        if let Some(ref nid) = node.node_id_hex {
                            if nid == &node_id {
                                continue;
                            }
                        }

                        let peer_id = node.node_id_hex.clone().unwrap_or(node.full_name.clone());
                        let peer_name = node.name.clone();
                        let peer_addr = node.address;

                        tracing::info!("mDNS: discovered peer {} at {}", peer_id, peer_addr);

                        presence_observation::remember_route(
                            &peer_addrs, &address_book, &peer_id, peer_addr,
                            crate::storage::models::now_ms(),
                        );
                        // Второй стек узла: mDNS принёс больше одного адреса
                        // (AAAA и A). Транспорт пробует их, если основной не
                        // ответил, — см. `DirectTransport::set_alternatives`.
                        if !node.alt_addresses.is_empty() {
                            if let Ok(slot) = direct.lock() {
                                if let Some(transport) = slot.as_ref() {
                                    transport.set_alternatives(&peer_id, node.alt_addresses.clone());
                                }
                            }
                        }

                        // Update DHT routing table
                        if let Some(ref dht_table) = dht {
                            use sha2::{Sha256, Digest};
                            let mut h = Sha256::new();
                            h.update(peer_id.as_bytes());
                            let hash = h.finalize();
                            let mut nid = [0u8; 32];
                            nid.copy_from_slice(&hash);
                            dht_table.lock().unwrap().add_or_update(DhtNodeInfo {
                                node_id: nid,
                                address: peer_addr.to_string(),
                            });
                        }
                        // Retry queued messages for this peer
                        if let Some(ref queue) = dht_queue {
                            use sha2::{Sha256, Digest};
                            let mut rh = Sha256::new();
                            rh.update(peer_id.as_bytes());
                            let rhash = rh.finalize();
                            let mut rid = [0u8; 32];
                            rid.copy_from_slice(&rhash);
                            let queue2 = Arc::clone(queue);
                            let peer_addr2 = peer_addr;
                            let direct_retry = Arc::clone(&direct);
                            let peer_id_retry = peer_id.clone();
                            tokio::spawn(async move {
                                let msgs = queue2.dequeue_for(&rid).await;
                                if !msgs.is_empty() {
                                    tracing::info!("Retrying {} queued messages for peer", msgs.len());
                                    for msg in msgs {
                                        let payload = String::from_utf8_lossy(&msg.payload).to_string();
                                        // K1: через общий endpoint и пул, а не
                                        // новый сокет на каждое сообщение.
                                        let transport = direct_retry.lock().unwrap().clone();
                                        match transport {
                                            Some(t) => {
                                                if t.send(&peer_id_retry, Some(peer_addr2), payload.into_bytes()).await {
                                                    tracing::info!("Queued message delivered to peer");
                                                }
                                            }
                                            None => tracing::warn!(
                                                "Queued message not delivered: direct transport is down"
                                            ),
                                        }
                                    }
                                }
                            });
                        }
                        // Also register under mDNS full name (old chats may use it as contactId)
                        if node.node_id_hex.is_some() {
                            presence_observation::remember_route(
                                &peer_addrs, &address_book, &node.full_name, peer_addr,
                                crate::storage::models::now_ms(),
                            );
                        }

                        network.add_peer(PeerInfo::new(peer_id.clone(), peer_name.clone()));
                        // Метка времени обязательна: уборка мёртвых узлов
                        // ориентируется на неё, а mDNS-соседи присылают
                        // presence не всегда.
                        network.touch_peer(&peer_id);

                        // Save public address for internet connectivity
                        if let Some(ref pa) = node.public_addr {
                            if let Ok(pub_addr) = pa.parse::<SocketAddr>() {
                                let key = format!("{}_public", peer_id);
                                presence_observation::remember_route(
                                    &peer_addrs, &address_book, &key, pub_addr,
                                    crate::storage::models::now_ms(),
                                );
                                tracing::info!("mDNS: public addr for {} = {}", peer_id, pub_addr);
                            }
                        }
                        network.set_status(NetworkStatus::Connected);

                        events.emit(CoreEvent::PeerDiscovered {
                            peer_id: peer_id.clone(),
                            display_name: peer_name,
                            is_local: true,
                            observed_at_ms: crate::storage::models::now_ms(),
                        });
                    }
                }
            }

            // В покое не будим Wi-Fi multicast радио каждые 30 секунд:
            // после стартового обхода спим до реальной отправки или смены сети,
            // а в активном окне переписки держим быстрый 30-секундный шаг.
            let sleep_secs = if outgoing_activity.is_active(crate::storage::models::now_ms()) {
                30
            } else {
                super::outgoing_activity::IDLE_MDNS_REFRESH_SECS
            };
            outgoing_activity.sleep_or_wake(Duration::from_secs(sleep_secs)).await;
        }
    }

    async fn run_tcp_listener(
        events: Arc<EventBus>,
        _network: Arc<NetworkManagerFfi>,
        port: u16,
    ) {
        // Dual-stack с откатом на IPv4: в сети только-v6 слушатель истории на
        // `0.0.0.0` был недостижим для соседей.
        let listener = match crate::network::dual_stack::bind_tcp_dual(port).await {
            Ok(l) => {
                tracing::info!("TCP listener started on {:?}", l.local_addr());
                l
            }
            Err(e) => {
                tracing::error!("TCP bind failed: {}", e);
                return;
            }
        };

        Self::run_tcp_connections(events, listener).await;
    }

    // Kept separate from binding so the real accept/read/emit path is testable
    // on an ephemeral loopback port, without racing to reserve a port first.
    async fn run_tcp_connections(events: Arc<EventBus>, listener: tokio::net::TcpListener) {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        loop {
            match listener.accept().await {
                Ok((mut stream, peer)) => {
                    tracing::info!("TCP incoming from {}", peer);
                    let ev = Arc::clone(&events);
                    tokio::spawn(async move {
                        let mut buf = vec![0u8; 65536];
                        loop {
                            match stream.read(&mut buf).await {
                                Ok(0) => break,
                                Ok(n) => {
                                    let text = String::from_utf8_lossy(&buf[..n]).to_string();
                                    // Do not slice UTF-8 at a byte boundary or log message contents.
                                    tracing::debug!("TCP received {} bytes", n);
                                    let parts: Vec<&str> = text.splitn(4, '|').collect();
                                    // Страж отправителя - см. QUIC-приёмник выше.
                                    if parts.len() == 4 && parts[0].starts_with("pk_") {
                                        let ts = crate::storage::models::now_ms();
                                        ev.emit(CoreEvent::MessageReceived {
                                            message_id: parts[1].to_string(),
                                            chat_id: parts[2].to_string(),
                                            sender_id: parts[0].to_string(),
                                            text: parts[3].to_string(),
                                            timestamp: ts,
                                        });
                                    }
                                    let _ = stream.write_all(b"ACK").await;
                                }
                                Err(_) => break,
                            }
                        }
                    });
                }
                Err(e) => tracing::warn!("TCP accept error: {}", e),
            }
        }
    }
    async fn connect_ready_mqtt_session(
        node_id: &str,
        display_name: &str,
        shared_state: Arc<crate::network::mqtt_transport::MqttSharedRuntimeState>,
        own_broker: Option<(String, u16)>,
    ) -> Result<crate::network::mqtt_transport::MqttTransport, String> {
        Self::connect_ready_mqtt_session_with_client_id(
            node_id,
            display_name,
            shared_state,
            own_broker,
            None,
            false,
        )
        .await
    }

    async fn connect_ready_mqtt_session_with_client_id(
        node_id: &str,
        display_name: &str,
        shared_state: Arc<crate::network::mqtt_transport::MqttSharedRuntimeState>,
        own_broker: Option<(String, u16)>,
        client_id: Option<String>,
        prefer_wss: bool,
    ) -> Result<crate::network::mqtt_transport::MqttTransport, String> {
        use crate::network::mqtt_transport::MqttTransport;

        const MQTT_SESSION_READY_TIMEOUT: std::time::Duration =
            std::time::Duration::from_secs(45);

        let mut transport = MqttTransport::connect_with_shared_state_and_client_id(
            node_id,
            display_name,
            shared_state,
            own_broker,
            client_id,
            prefer_wss,
        )
        .await?;
        match tokio::time::timeout(MQTT_SESSION_READY_TIMEOUT, transport.subscribe()).await {
            Ok(Ok(())) => Ok(transport),
            Ok(Err(error)) => Err(error),
            Err(_) => Err(format!(
                "MQTT session did not reach ConnAck/subscription request within {}s",
                MQTT_SESSION_READY_TIMEOUT.as_secs()
            )),
        }
    }

    async fn announce_mqtt_session(
        transport: &crate::network::mqtt_transport::MqttTransport,
        display_name: &str,
        addr_str: Option<&str>,
        is_relay: bool,
        generation: u64,
    ) {
        match transport
            .publish_presence(display_name, addr_str, is_relay)
            .await
        {
            Ok(_) => tracing::info!(
                "MQTT SESSION: presence request queued after ConnAck generation={}",
                generation
            ),
            Err(error) => tracing::warn!(
                "MQTT SESSION: presence request failed generation={}: {}",
                generation,
                error
            ),
        }

        if is_relay {
            if let Some(addr) = addr_str {
                match transport.register_as_relay(addr).await {
                    Ok(_) => tracing::info!(
                        "MQTT SESSION: relay registration request queued generation={} addr={}",
                        generation,
                        addr
                    ),
                    Err(error) => tracing::warn!(
                        "MQTT SESSION: relay registration request failed generation={} addr={}: {}",
                        generation,
                        addr,
                        error
                    ),
                }
            }
        }
    }

    fn spawn_assist_send(transport: DirectTransport, identity: Arc<crate::crypto::signing_identity::InstalledSigningIdentity>,
        peer: String, operation: AssistOperation) {
        tokio::spawn(async move {
            // Helper service is peer-to-peer only: no arbitrary host dial and no recursive relay.
            if !transport.has_connection(&peer).await { return; }
            let destination = peer.clone();
            let factory: BoundFrameFactory = Arc::new(move |binding, _| peer_assistance::encode(
                &identity, &destination, operation.clone(), binding, crate::storage::models::now_ms()));
            let _ = transport.send_bound(&peer, None, factory).await;
        });
    }

    /// An address already being tried by the ordinary directory is not an
    /// idle-history alternative. No history entry ever becomes a gossip record.
    fn idle_history_candidate(
        book: &AddressBook, pins: &HashMap<String, [u8; 32]>,
        addresses: &HashMap<String, SocketAddr>, now: i64,
    ) -> Option<(String, SocketAddr)> {
        book.verified_candidates(pins, now).into_iter().find(|record| {
            addresses.get(&record.id).copied() != Some(record.addr)
                && addresses.get(&format!("{}_public", record.id)).copied() != Some(record.addr)
        }).map(|record| (record.id, record.addr))
    }

    fn spawn_exchange_send(transport: DirectTransport, identity: Arc<crate::crypto::signing_identity::InstalledSigningIdentity>,
        directory: Arc<PeerExchange>, book: Arc<AddressBook>,
        request: crate::network::peer_exchange::PreparedExchange) {
        tokio::spawn(async move {
            let directory_for_frame = Arc::clone(&directory);
            let request_for_frame = request.clone();
            let factory: BoundFrameFactory = Arc::new(move |binding, remote| {
                if !directory_for_frame.bind_request(&request_for_frame, binding, remote) { return None; }
                request_for_frame.encode(&identity, binding)
            });
            let sent = transport.send_bound(&request.peer_id, Some(request.endpoint), factory).await;
            let now = crate::storage::models::now_ms();
            directory.mark_send_result(&request.peer_id, request.endpoint, sent, now);
            if !sent && directory.authenticated_peer(&request.peer_id, now).is_none() {
                book.note_failed(&request.peer_id, request.endpoint, now);
            }
        });
    }

    /// Direct bootstrap is independent of the broker and the blocking presence/custody thread.
    /// At most two exchanges are in flight, with a six-request/minute ceiling in PeerExchange.
    #[allow(clippy::too_many_arguments)]
    async fn run_peer_exchange(
        identity: Arc<crate::crypto::signing_identity::InstalledSigningIdentity>,
        transport: DirectTransport, directory: Arc<PeerExchange>, scope: Arc<PresenceScope>,
        book: Arc<AddressBook>, assistance: Arc<PeerAssistance>, addrs: Arc<Mutex<HashMap<String, SocketAddr>>>,
        public_addr: Arc<Mutex<Option<SocketAddr>>>, public_addr_alt: Arc<Mutex<Option<SocketAddr>>>,
        lookup: Arc<AddressLookup>, our_id: String,
        swarm_first: Arc<SwarmFirstPolicy>,
        outgoing_activity: Arc<super::outgoing_activity::OutgoingActivityGate>,
    ) {
        let mut generation = 0;
        let mut audience_generation = 0;
        let started_ms = crate::storage::models::now_ms();
        let startup_bootstrap_until = started_ms.saturating_add(25_000);
        let mut legacy_at = started_ms.saturating_add(20_000);
        // Let ordinary fresh-address discovery run first. This does not wake the
        // phone solely to scan: the task exists only while the engine is active.
        let mut history_at = started_ms.saturating_add(60_000);
        let mut public_suppressed_until_ms: i64 = 0;
        loop {
            let now = crate::storage::models::now_ms();
            // Sample reachability even on a quiet tick: a directory entry or
            // broker presence alone must NEVER suppress external fallback.
            let helpers = directory.helpers(now);
            let ids: Vec<&str> = helpers.iter()
                .map(|helper| helper.identity.claims.node_id.as_str()).collect();
            swarm_first.report(now, transport.authenticated_connection_ids(&ids).await);
            let updated = book.generation();
            if updated != generation { generation = updated; directory.wake(); }
            let updated_audience = scope.generation();
            if updated_audience != audience_generation { audience_generation = updated_audience; directory.wake(); }
            directory.flush(false, now);
            let active_window = now < startup_bootstrap_until || outgoing_activity.is_active(now);
            if !active_window {
                // Quiet idle: do not probe contacts or dial PEX until a real
                // outgoing send wakes the gate. Sleep in short slices anyway:
                // swarm_first.report() above refreshes the live-peer sample
                // (TTL 15 s) that Android reads via liveSwarmPeerIds() for
                // backup/seeder/mirror fanout — a 60 s sleep starved it and
                // idle phones reported zero live peers (network audit 2026-12-26).
                outgoing_activity
                    .sleep_or_wake(std::time::Duration::from_secs(DISCOVERY_IDLE_REPORT_SECS))
                    .await;
                continue;
            }
            if !directory.due(now) && now < legacy_at && now < history_at {
                tokio::time::sleep(std::time::Duration::from_secs(5)).await;
                continue;
            }
            let observations = book.observations();
            let addresses = addrs.lock().unwrap().clone();
            let wanted: Vec<String> = scope.all_own().into_iter().filter(|id| {
                let addr = addresses.get(id).copied().or_else(|| addresses.get(&format!("{}_public", id)).copied());
                let learned = observations.get(id).or_else(|| observations.get(&format!("{}_public", id)))
                    .map(|(_, at)| *at).unwrap_or(0);
                directory.needs_lookup(id, addr, learned, now)
            }).collect();
            // Мёртвый UDP (VPN/строгий NAT): STUN ни разу не ответил, а PEX всё
            // равно долбит публичные адреса таймаутами по 4 с (server7
            // 2026-12-26, v11.74.635: отказов подключения 266, STUN не ответил
            // ни разу, подавлено раундов 0). Раньше критерием было «ни одного
            // успешного соединения за запуск» — но несколько случайных успехов
            // (17 при 266 отказах) навсегда отключали подавление. Критерий
            // теперь по доле: отказов не меньше четырёх на каждое успешное
            // соединение плюс запас 12. Публичные пробы подавляем на 10 минут;
            // LAN/private не трогаем. По истечении срока — один тестовый раунд,
            // потом подавление продлевается, пока мёртво.
            let counters = &super::outgoing_activity::POWER_COUNTERS;
            let quic_connects = counters
                .quic_connects_out
                .load(std::sync::atomic::Ordering::Relaxed);
            let quic_fails = counters
                .quic_fail_connect
                .load(std::sync::atomic::Ordering::Relaxed);
            let udp_dead = outgoing_activity.last_stun_ok_ms() <= 0
                && quic_fails >= 12
                && quic_fails >= quic_connects.saturating_mul(4).saturating_add(12);
            let suppress_public = if !udp_dead {
                public_suppressed_until_ms = 0;
                false
            } else if now < public_suppressed_until_ms {
                true
            } else if public_suppressed_until_ms != 0 {
                public_suppressed_until_ms = now.saturating_add(600_000);
                tracing::info!("PEX: public-endpoint retest round after suppression window");
                false
            } else {
                public_suppressed_until_ms = now.saturating_add(600_000);
                tracing::info!("PEX: public endpoints unreachable (no STUN success, no connects); suppressing public probes for 10 min");
                true
            };
            if suppress_public {
                counters.pex_public_suppressed_rounds.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            }
            if directory.due(now) {
                let mut candidates: Vec<DiscoveryCandidate> = addresses.iter().filter_map(|(key, addr)| {
                    let id = key.strip_suffix("_public").unwrap_or(key);
                    if !valid_node_id(id) || id == our_id { return None; }
                    Some(DiscoveryCandidate { node_id: id.to_string(), endpoint: *addr,
                        learned_at_ms: observations.get(key).map(|(_, at)| *at).unwrap_or(0), live_connection: false })
                }).collect();
                candidates.sort_by_key(|c| directory.priority(c, now));
                if suppress_public {
                    candidates.retain(|c| !is_public_endpoint(c.endpoint));
                }
                // Pooled connections cost no network request to check. Limit the local checks too.
                for candidate in candidates.iter_mut().take(32) {
                    candidate.live_connection = transport.has_connection(&candidate.node_id).await;
                }
                // Часть 4: в каталог уезжают ОБА своих адреса — по одному на
                // стек. Пир пробует тот, что у него достижим; старый телефон
                // просто видит вторую обычную аренду и ничего не ломает.
                let own_addrs: Vec<SocketAddr> = {
                    let primary = *public_addr.lock().unwrap();
                    let alt = *public_addr_alt.lock().unwrap();
                    primary.into_iter().chain(alt).collect()
                };
                for request in directory.plan_multi(&identity, own_addrs, candidates, &wanted, now) {
                    super::outgoing_activity::POWER_COUNTERS
                        .pex_rounds
                        .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                    Self::spawn_exchange_send(transport.clone(), Arc::clone(&identity), Arc::clone(&directory), Arc::clone(&book), request);
                }
            }
            // Only if no recently authenticated helper AND no live route to a contact:
            // test one formerly verified address that is NOT the current candidate.
            // Never flood 50 contacts, scan private LANs, or forward old IPs to others.
            if now >= history_at {
                history_at = now.saturating_add(60_000);
                if directory.helpers(now).is_empty() && !transport.has_any_connection().await {
                    let own = scope.all_own();
                    if !own.is_empty() {
                        let pins: HashMap<String, [u8; 32]> = own.iter().filter_map(|id|
                            directory.pinned_key(id).map(|key| (id.clone(), key))).collect();
                        if let Some((id, endpoint)) = Self::idle_history_candidate(&book, &pins, &addresses, now) {
                            if !(suppress_public && is_public_endpoint(endpoint))
                                && book.claim_history_probe(&id, endpoint, now) {
                                history_at = now.saturating_add(crate::resilience::address_book::HISTORY_PROBE_INTERVAL_MS);
                                let own_addr = *public_addr.lock().unwrap();
                                if let Some(request) = directory.probe(&identity, own_addr, &id, endpoint, now) {
                                    tracing::debug!("PEX: one idle historical endpoint probe for {}", id);
                                    Self::spawn_exchange_send(transport.clone(), Arc::clone(&identity), Arc::clone(&directory), Arc::clone(&book), request);
                                }
                            }
                        }
                    }
                }
            }
            // Every enrolled node is an automatic coordinator; ask a small existing
            // neighbourhood to introduce both parties, using its observed endpoints.
            for target in wanted.iter().take(2) {
                if let Some(operation) = assistance.connect_request(target, now) {
                    for helper in directory.helpers(now).into_iter().filter(|h| h.identity.claims.node_id != *target).take(2) {
                        Self::spawn_assist_send(transport.clone(), Arc::clone(&identity), helper.identity.claims.node_id, operation.clone());
                    }
                }
            }
            // Old phones ignore APUX1. Keep their original DHT protocol, but only one target
            // per minute / up to three neighbours, and never block the discovery worker on dial.
            if now >= legacy_at {
                legacy_at = now.saturating_add(60_000);
                for (peer, addr, bytes) in Self::plan_address_queries(
                    &scope, &lookup, &addrs, &directory, &our_id, now, &wanted, suppress_public,
                ) {
                    let transport = transport.clone();
                    tokio::spawn(async move { let _ = transport.send(&peer, Some(addr), bytes).await; });
                }
            }
            tokio::time::sleep(std::time::Duration::from_secs(5)).await;
        }
    }

    /// Legacy lookup remains compatible with N-1, but must not choose arbitrary HashMap entries.
    /// Public/recently verified neighbours rank first; batch PEX is preferred on upgraded peers.
    fn plan_address_queries(
        _scope: &Arc<PresenceScope>, lookup: &Arc<AddressLookup>,
        peer_addrs: &Arc<Mutex<HashMap<String, SocketAddr>>>, directory: &Arc<PeerExchange>,
        our_id: &str, now_ms: i64, missing: &[String], suppress_public: bool,
    ) -> Vec<(String, SocketAddr, Vec<u8>)> {
        if missing.is_empty() { return Vec::new(); }
        let mut ask_peers: Vec<DiscoveryCandidate> = peer_addrs.lock().unwrap().iter()
            .filter(|(id, _)| valid_node_id(id) && id.as_str() != our_id)
            .map(|(id, addr)| DiscoveryCandidate { node_id: id.clone(), endpoint: *addr,
                learned_at_ms: 0, live_connection: false }).collect();
        ask_peers.sort_by_key(|candidate| directory.priority(candidate, now_ms));
        if suppress_public {
            ask_peers.retain(|c| !is_public_endpoint(c.endpoint));
        }
        ask_peers.truncate(MAX_ASK_PEERS);
        if ask_peers.is_empty() { return Vec::new(); }
        let Some(target_id) = missing.iter().find(|id| lookup.should_ask(id, now_ms)) else { return Vec::new(); };
        lookup.mark_asked(target_id, now_ms);
        if peer_addrs.lock().unwrap().contains_key(target_id) {
            lookup.request_refresh_from(target_id, ask_peers.iter().map(|p| p.node_id.clone()).collect(), now_ms);
        }
        ask_peers.into_iter().map(|peer| (peer.node_id, peer.endpoint,
            query_payload(our_id, target_id).into_bytes())).collect()
    }

    /// K4: независимая ограниченная рассылка присутствия и старый поток
    /// ответов поиска/кастодии. Оба работают и без MQTT.
    fn spawn_own_presence_task(&mut self, node_id: String) {
        const OWN_PRESENCE_TICK_SECS: u64 = 5;
        // Сколько тиков между вопросами про адреса (12 * 5 с = минута).
        const OWN_LOOKUP_TICKS: u64 = 12;
        // Сколько готовых ответов поиска отправляем за один тик.
        const OWN_REPLIES_PER_TICK: usize = 8;
        let mut ticks: u64 = 0;

        let stop = Arc::new(std::sync::atomic::AtomicBool::new(false));
        self.presence_task_stop = Arc::clone(&stop);
        if let Some(runtime) = self.runtime.as_ref() {
            crate::network::presence_dispatch::PresenceDispatcher::spawn_periodic(
                runtime.handle().clone(), Arc::clone(&stop), Arc::clone(&self.presence_scope),
                Arc::clone(&self.direct), Arc::clone(&self.peer_addrs), Arc::clone(&self.public_addr),
                Arc::clone(&self.own_addr_changed), node_id.clone(), self.config.display_name.clone(),
                Arc::clone(&self.outgoing_activity),
            );
        }

        let scope = Arc::clone(&self.presence_scope);
        let lookup = Arc::clone(&self.address_lookup);
        let directory = Arc::clone(&self.peer_exchange);
        let address_book = Arc::clone(&self.address_book);
        let outgoing_activity = Arc::clone(&self.outgoing_activity);
        let modern_discovery = crate::crypto::signing_identity::installed_signing_identity()
            .map(|identity| identity.legacy_routing_node_id() == node_id).unwrap_or(false);
        let hold = Arc::clone(&self.custody_hold);
        let offers = Arc::clone(&self.custody_offers);
        // K5-2: файловая кастодия - тот же поток отдаёт куски получателям и
        // предлагает свои куски соседям.
        let file_custody = Arc::clone(&self.file_custody);
        let direct = Arc::clone(&self.direct);
        let peer_addrs = Arc::clone(&self.peer_addrs);
        let spawned = std::thread::Builder::new()
            .name("apu-own-presence".into())
            .spawn(move || loop {
                std::thread::sleep(std::time::Duration::from_secs(OWN_PRESENCE_TICK_SECS));
                if stop.load(std::sync::atomic::Ordering::Relaxed) {
                    break;
                }
                ticks = ticks.wrapping_add(1);
                // Рукоятку берём копией и замок сразу отпускаем: иначе
                // блокирующая отправка (до 10 с на узел) держала бы `stop()`
                // и FFI-вызовы отправки.
                let transport = direct.lock().unwrap().clone();
                let Some(transport) = transport else {
                    continue;
                };
                let now_ms = crate::storage::models::now_ms();

                // Таймерный сброс APU_POWER (диаг 2026-12-26, п. D): раз в
                // минуту, чтобы сводка была в журнале и в коротких сессиях,
                // даже если MQTT-цикл не дошёл до своей минутной сводки.
                if ticks % 12 == 0 {
                    tracing::info!(
                        "{}",
                        super::outgoing_activity::POWER_COUNTERS
                            .summary_line(outgoing_activity.is_active(now_ms))
                    );
                }

                // K4-2: ответы на чужие вопросы «где узел …?» уходят всегда,
                // в том числе в маленькой сети: адрес находится без брокера.
                // Кладёт их в очередь приёмник кадров, отправляет - этот поток.
                let mut replies_sent = 0usize;
                for (peer_id, reply) in lookup.take_replies(OWN_REPLIES_PER_TICK) {
                    let addr = {
                        let addrs = peer_addrs.lock().unwrap();
                        addrs.get(&peer_id).copied()
                    };
                    if transport.send_blocking(&peer_id, addr, reply) {
                        replies_sent += 1;
                    }
                }
                if replies_sent > 0 {
                    tracing::info!("DHT K4: {} address answer(s) sent", replies_sent);
                }

                // Раз в минуту смотрим, у кого из «своих» адреса нет, и
                // спрашиваем соседей напрямую - без брокера. В покое не стучим
                // соседям без причины: только в окне отправки.
                if !modern_discovery
                    && ticks % OWN_LOOKUP_TICKS == 0
                    && outgoing_activity.is_active(now_ms)
                {
                    let candidates = scope.next_lookup_batch(MAX_OWN_PER_ROUND);
                    let observed = address_book.observations();
                    let missing: Vec<String> = {
                        let addrs = peer_addrs.lock().unwrap();
                        candidates
                            .into_iter()
                            .filter(|peer_id| {
                                let addr = addrs.get(peer_id).copied()
                                    .or_else(|| addrs.get(&format!("{}_public", peer_id)).copied());
                                let at = observed.get(peer_id).map(|(_, at)| *at).unwrap_or(0);
                                directory.needs_lookup(peer_id, addr, at, now_ms)
                            })
                            .collect()
                    };
                    for (peer_id, peer_addr, payload) in Self::plan_address_queries(
                        &scope,
                        &lookup,
                        &peer_addrs,
                        &directory,
                        &node_id,
                        now_ms,
                        &missing,
                        false,
                    ) {
                        let _ = transport.send_blocking(&peer_id, Some(peer_addr), payload);
                    }
                }

                // K5-1: кастодия у соседей (см. `network::custody_relay`).
                // Сначала уходит то, что хранитель должен ответить (ack) и
                // отдать (deliver): кадры готовит приёмник, отправляет этот
                // поток - блокирующая отправка не должна занимать runtime.
                for (peer_id, frame) in hold.take_outbound(OWN_REPLIES_PER_TICK) {
                    let addr = {
                        let addrs = peer_addrs.lock().unwrap();
                        addrs.get(&peer_id).copied()
                    };
                    let _ = transport.send_blocking(&peer_id, addr, frame);
                }
                hold.purge_expired(now_ms);
                offers.purge_expired(now_ms);

                // QUIC stream admission is not a Room commit. Keep the bounded
                // copy until a drop hint or TTL, retrying with backoff.
                let mut offered_items = 0usize;
                for recipient in hold.recipients() {
                    let addr = {
                        let addrs = peer_addrs.lock().unwrap();
                        addrs.get(&recipient).copied()
                    };
                    let Some(addr) = addr else {
                        continue;
                    };
                    for item in hold.take_due_for_recipient(&recipient, 8) {
                        if transport.send_blocking(
                            &recipient,
                            Some(addr),
                            deliver_payload(&item.envelope).into_bytes(),
                        ) {
                            offered_items += 1;
                        }
                    }
                }
                if offered_items > 0 {
                    tracing::info!(
                        "CUSTODY K5: {} held message(s) offered on a stream; awaiting app delivery",
                        offered_items
                    );
                }

                // Раз в минуту предлагаем свои офлайн-сообщения соседям:
                // спрашиваем только «своих» (контакты, участники групп) и не
                // больше двух копий на сообщение.
                if ticks % OWN_LOOKUP_TICKS == 0 && offers.pending_len() > 0 {
                    let candidates: Vec<String> = {
                        let addrs = peer_addrs.lock().unwrap();
                        let mut list: Vec<String> = Vec::new();
                        for (peer_id, _) in addrs.iter() {
                            if list.len() >= MAX_ASK_PEERS {
                                break;
                            }
                            if !peer_id.starts_with("pk_") || !scope.is_own(peer_id) {
                                continue;
                            }
                            list.push(peer_id.clone());
                        }
                        list
                    };
                    if !candidates.is_empty() {
                        for (msg_id, envelope, peer) in offers.next_offers(&candidates) {
                            let addr = {
                                let addrs = peer_addrs.lock().unwrap();
                                addrs.get(&peer).copied()
                            };
                            let sent = transport.send_blocking(
                                &peer,
                                addr,
                                offer_payload(&envelope).into_bytes(),
                            );
                            if !sent { offers.note_send_failed(&msg_id, &peer); }
                            tracing::info!(
                                "CUSTODY K5: offer {} to {} sent: {}",
                                msg_id,
                                peer,
                                sent
                            );
                        }
                    }
                }

                // K5-2: файловая кастодия. Порядок тот же, что у сообщений:
                // сначала ответы (квитанции и отказы), потом куски тем, кто
                // появился в сети, потом свои предложения соседям.
                for (peer_id, frame) in file_custody.hold.take_outbound(OWN_REPLIES_PER_TICK) {
                    let addr = {
                        let addrs = peer_addrs.lock().unwrap();
                        addrs.get(&peer_id).copied()
                    };
                    let _ = transport.send_blocking(&peer_id, addr, frame);
                }
                file_custody.hold.purge_expired(now_ms);
                file_custody.offers.purge_expired(now_ms);
                // Просроченное на складе убираем раз в минуту: место на
                // телефоне не должно зарастать чужими кусками.
                if ticks % OWN_LOOKUP_TICKS == 0 {
                    if let Some(store) = file_custody.existing_store() {
                        match store.purge_expired(now_ms) {
                            Ok((ranges, tombstones)) if ranges > 0 || tombstones > 0 => {
                                tracing::info!(
                                    "FILE CUSTODY K5: purged {} expired range(s), {} tombstone(s)",
                                    ranges,
                                    tombstones
                                );
                            }
                            Ok(_) => {}
                            Err(error) => tracing::warn!(
                                "FILE CUSTODY K5: purge failed: {}",
                                error
                            ),
                        }
                    }
                }

                // Куски, которые держим, отдаём тем получателям, кто сейчас в
                // сети. Убираем копию только после успешной отправки.
                let mut delivered_units = 0usize;
                for recipient in file_custody.hold.recipients() {
                    let addr = {
                        let addrs = peer_addrs.lock().unwrap();
                        addrs.get(&recipient).copied()
                    };
                    let Some(addr) = addr else {
                        continue;
                    };
                    for unit in file_custody
                        .hold
                        .pending_for_recipient(&recipient, MAX_FILE_CUSTODY_DELIVERIES_PER_TICK)
                    {
                        let payload = file_deliver_payload(
                            &unit.origin_node_id,
                            &unit.recipient_node_id,
                            &unit.unit_id,
                            &unit.frame,
                        );
                        if transport.send_blocking(&recipient, Some(addr), payload.into_bytes()) {
                            delivered_units += 1;
                            file_custody.hold.remove(&unit.unit_id);
                            if unit.origin_node_id.starts_with("pk_") {
                                file_custody
                                    .hold
                                    .queue_outbound(
                                        &unit.origin_node_id,
                                        file_drop_payload(&unit.unit_id),
                                    );
                            }
                        }
                    }
                }
                if delivered_units > 0 {
                    tracing::info!(
                        "FILE CUSTODY K5: {} held file range(s) delivered to their recipients",
                        delivered_units
                    );
                }

                // Свои куски предлагаем «своим» соседям, пока не наберём
                // двух хранителей. По одному предложению за круг: куски
                // тяжёлые, гнать их пачкой нельзя.
                if file_custody.offers.pending_len() > 0
                    && ticks % OWN_LOOKUP_TICKS == 0
                {
                    let candidates: Vec<String> = {
                        let addrs = peer_addrs.lock().unwrap();
                        let mut list: Vec<String> = Vec::new();
                        for (peer_id, _) in addrs.iter() {
                            if list.len() >= MAX_ASK_PEERS {
                                break;
                            }
                            if !peer_id.starts_with("pk_") || !scope.is_own(peer_id) {
                                continue;
                            }
                            list.push(peer_id.clone());
                        }
                        list
                    };
                    if !candidates.is_empty() {
                        for (unit_id, peer, payload) in
                            file_custody.offers.next_offers(&candidates)
                        {
                            let addr = {
                                let addrs = peer_addrs.lock().unwrap();
                                addrs.get(&peer).copied()
                            };
                            let sent =
                                transport.send_blocking(&peer, addr, payload.into_bytes());
                            tracing::info!(
                                "FILE CUSTODY K5: offer {} to {} sent: {}",
                                unit_id,
                                peer,
                                sent
                            );
                        }
                    }
                }

            });
        if let Err(error) = spawned {
            tracing::warn!("PRESENCE K4: own presence thread not started: {}", error);
        }
    }

    /// Rebuild only non-expired ciphertext, with a rounded-down remaining TTL.
    /// Never turn a short-lived call signal into a fresh long-lived record.
    fn own_fallback_wire(msg: &RelayMessage, now_ms: i64) -> Option<String> {
        if msg.is_expired_at(now_ms) { return None; }
        let ttl_secs = msg.remaining_ttl_secs_at(now_ms);
        if ttl_secs == 0 { return None; }
        let wire = crate::network::wire::build_relay(
            &msg.msg_id, &msg.recipient, &msg.origin_sender, &msg.chat_scope,
            ttl_secs, msg.hop_count, &msg.e2e_payload,
        );
        (wire.len() <= MAX_MESH_RELAY_ENVELOPE_BYTES).then_some(wire)
    }

    /// N-1-compatible direct-format retry of a retained own ciphertext. It is
    /// live-only, and expiry/metadata are checked again when the command drains.
    fn own_legacy_retry_wire(msg: &RelayMessage, now_ms: i64) -> Option<String> {
        if msg.is_expired_at(now_ms) || msg.remaining_ttl_secs_at(now_ms) == 0
            || !msg.origin_sender.starts_with("pk_")
            || !crate::network::relay_queue::valid_metadata_atom(&msg.msg_id, crate::network::relay_queue::MAX_MESSAGE_ID_BYTES)
            || !crate::network::relay_queue::valid_metadata_atom(&msg.chat_scope, crate::network::relay_queue::MAX_CHAT_SCOPE_BYTES)
        { return None; }
        let text = std::str::from_utf8(&msg.e2e_payload).ok()?;
        let wire = format!("{}|{}|{}|{}", msg.origin_sender, msg.msg_id, msg.chat_scope, text);
        (wire.len() <= MAX_MESH_RELAY_ENVELOPE_BYTES).then_some(wire)
    }

    /// Bounded recovery for origin messages retained while MQTT was asleep.
    /// Rebuild the existing N-1 envelope with the REMAINING absolute TTL;
    /// resumption must never silently extend a message's lifetime.
    fn pending_own_fallback(
        queue: &RelayQueue, own_id: &str, cursor: usize, now_ms: i64,
    ) -> (Vec<(String, String, String)>, usize) {
        // Окно — только свои записи. Раньше 16 кандидатов брались из общей
        // очереди и чужие отбрасывались уже после выборки: при трёх тысячах
        // чужих своё почти не попадало в окно, и старейшее своё висело в
        // очереди десятками минут (владелец 2026-11-17: «то стабильно, то не
        // пробиться»). Порядок внутри своих — по важности, а не по карте.
        const BATCH: usize = 32;
        let (candidates, next) = queue.own_pending_page(cursor, BATCH);
        let pending = candidates.into_iter().filter_map(|msg| {
            if msg.origin_sender != own_id {
                return None;
            }
            let wire = Self::own_fallback_wire(&msg, now_ms)?;
            Some((msg.msg_id, msg.recipient, wire))
        }).collect();
        (pending, next)
    }

    /// Convert a retained six-digit rendezvous publish into the same core event used by the
    /// normal MQTT session. Cryptographic QR validation remains in Android/Rust pairing code;
    /// this helper only validates the bounded wire envelope before handing it to the controller.
    fn pairing_rendezvous_event(
        topic: &str,
        payload: &str,
    ) -> Option<CoreEvent> {
        if !topic.starts_with("p2pm2/pair/") {
            return None;
        }
        let code = topic.trim_start_matches("p2pm2/pair/");
        let parts: Vec<&str> = payload.splitn(4, '|').collect();
        if code.len() != 6
            || !code.bytes().all(|byte| byte.is_ascii_digit())
            || parts.len() != 4
            || parts[0] != "APUPAIRCODE1"
            || !parts[1].starts_with("pk_")
            || parts[2] != code
            || !parts[3].starts_with("apupair:")
            || parts[3].len() > 8 * 1024
        {
            return None;
        }
        tracing::info!(
            "PAIRING rendezvous accepted topic_suffix_len={} offer_bytes={}",
            code.len(),
            parts[3].len()
        );
        Some(CoreEvent::MessageReceived {
            message_id: format!("pair-code-{}", uuid::Uuid::new_v4()),
            chat_id: "pairing-code".to_string(),
            sender_id: parts[1].to_string(),
            text: format!("APUPAIRCODE1:{}:{}", code, parts[3]),
            timestamp: crate::storage::models::now_ms(),
        })
    }

    /// Do not open even a broker-selection TCP probe during direct discovery.
    /// The receiver closes when P2PCore::stop drops its only sender, so a
    /// sleeping fallback thread does not outlive an engine restart.
    async fn await_transport_fallback(
        policy: &SwarmFirstPolicy,
        outbound: &tokio::sync::mpsc::Receiver<MqttOutboundCommand>,
    ) -> bool {
        loop {
            if outbound.is_closed() { return false; }
            if policy.transport_fallback_allowed(crate::storage::models::now_ms()) { return true; }
            tokio::time::sleep(std::time::Duration::from_secs(1)).await;
        }
    }

    #[allow(clippy::too_many_arguments)]
    async fn run_mqtt_transport(
        events: Arc<EventBus>,
        network: Arc<NetworkManagerFfi>,
        peer_addrs: Arc<Mutex<HashMap<String, SocketAddr>>>,
        node_id: String,
        display_name: String,
        public_addr: Arc<Mutex<Option<SocketAddr>>>,
        queue: Option<Arc<MessageQueue>>,
        relay_queue: Option<Arc<RelayQueue>>,
        relay_custody: Option<Arc<RelayCustody>>,
        presence_scope: Arc<PresenceScope>,
        own_broker: Arc<Mutex<Option<(String, u16)>>>,
        address_book: Arc<AddressBook>,
        directory: Arc<PeerExchange>,
        mut outbound_rx: tokio::sync::mpsc::Receiver<MqttOutboundCommand>,
        policy: Arc<SwarmFirstPolicy>,
        outgoing_activity: Arc<super::outgoing_activity::OutgoingActivityGate>,
        custody_hold: Arc<CustodyHold>,
        foreign_transit_allowed: Arc<std::sync::atomic::AtomicBool>,
    ) {
        use crate::network::mqtt_liveness::next_mqtt_restart_backoff_secs;
        use crate::network::mqtt_overflow::MQTT_LOSS_INTOLERANT_INBOX_CAPACITY;
        use crate::network::mqtt_transport::MqttSharedRuntimeState;

        const MQTT_SESSION_RESTART_BACKOFF_MAX_SECS: u64 = 30;

        #[cfg(all(
            feature = "mqtt-secondary-observe",
            not(feature = "mqtt-dual-broker")
        ))]
        let _secondary_observer = {
            // Observe-only probes are not part of message delivery. A second
            // unconditional broker connection would violate swarm-first even
            // while the primary session was paused; do not spawn it.
            tracing::info!("MQTT SECONDARY SUPERVISOR: observe-only connection disabled by swarm-first policy");
        };

        // Core owns the critical inbox and, under r4.4, duplicate/retained-target state across
        // every primary transport replacement. Accepted delivery events and the 30-second
        // cross-broker dedup window therefore survive a generation restart.
        let mqtt_shared_state = Arc::new(MqttSharedRuntimeState::new(
            MQTT_LOSS_INTOLERANT_INBOX_CAPACITY,
        ));

        // Быстрая сессия при входе (2026-12-26, server7: «долго висит
        // табличка Подключение...»): сессия брокера поднимается сразу, и
        // жёлтая плашка гаснет за секунды. Swarm-окно по-прежнему гейтит
        // ТРАФИК (presence-публикации, STUN, исходящие через брокер), но не
        // само подключение: раньше телефон честно показывал «Подключение...»
        // минимум 23 с на каждый вход — хотя после окна сессия всё равно
        // поднималась, и экономии в этом не было.
        if outbound_rx.is_closed() { return; }
        let session_loop_started_ms = crate::storage::models::now_ms();

        let addr_str = {
            let pa = public_addr.lock().unwrap();
            pa.map(|a| a.to_string())
        };
        let is_relay = addr_str.is_some();
        // Охват подписки выбирается ДО первого подключения: пока «Я сервер»
        // выключен (по умолчанию), телефон подписывается только на свои темы и
        // чужой поток через наш Worker не приходит вовсе. См.
        // `mqtt_transport::subscription_topics`.
        let mut applied_relay_wildcard =
            foreign_transit_allowed.load(std::sync::atomic::Ordering::Acquire);
        crate::network::mqtt_transport::set_relay_wildcard_allowed(applied_relay_wildcard);
        let mut session_generation = 1u64;
        let mut session_restart_backoff_secs = 1u64;
        let mut session_start_attempt = 1u64;

        let mut transport = loop {
            if outbound_rx.is_closed() { return; }
            match Self::connect_ready_mqtt_session(
                &node_id,
                &display_name,
                Arc::clone(&mqtt_shared_state),
                own_broker.lock().unwrap().clone(),
            )
            .await {
                Ok(transport) => {
                    tracing::info!(
                        "MQTT SESSION READY: generation={} attempt={} ConnAck=true subscription_request=true",
                        session_generation,
                        session_start_attempt
                    );
                    {
                        // Длительность жёлтой плашки при входе — факт ядра
                        // (опросный токен sess=), а не догадка по logcat.
                        let counters = &super::outgoing_activity::POWER_COUNTERS;
                        let ready_after = crate::storage::models::now_ms()
                            .saturating_sub(session_loop_started_ms)
                            .max(0);
                        let _ = counters.mqtt_first_ready_ms.compare_exchange(
                            -1, ready_after,
                            std::sync::atomic::Ordering::Relaxed,
                            std::sync::atomic::Ordering::Relaxed,
                        );
                    }
                    // Честное состояние связи для интерфейса. До этой правки
                    // «подключено» ставил только прямой подписанный сосед или
                    // чужой presence - и телефон, который прекрасно принимал
                    // письма через relay, сутками показывал «Подключение…»
                    // (жалоба владельца 2026-10-28). Сессия брокера с ConnAck -
                    // это рабочая связь; когда появится прямой сосед, статус
                    // поднимется до Connected сам.
                    // Прямой сосед - по-прежнему лучший из известных путей:
                    // его статус не понижаем, пока он держится.
                    if network.status_str() != "connected" {
                        network.set_status(NetworkStatus::Relayed);
                        events.emit(CoreEvent::NetworkStatusChanged {
                            status: "relayed".into(),
                        });
                    }
                    break transport;
                }
                Err(error) => {
                    // Сессия не поднялась: «связи нет» - честнее, чем оставить
                    // на экране «через ретранслятор» от прежней сессии.
                    if network.status_str() != "connecting"
                        && network.status_str() != "connected"
                    {
                        network.set_status(NetworkStatus::Connecting);
                        events.emit(CoreEvent::NetworkStatusChanged {
                            status: "connecting".into(),
                        });
                    }
                    tracing::warn!(
                        "MQTT SESSION START FAILED: generation={} attempt={} error={}; retrying_in={}s",
                        session_generation,
                        session_start_attempt,
                        error,
                        session_restart_backoff_secs
                    );
                    tokio::time::sleep(std::time::Duration::from_secs(
                        session_restart_backoff_secs,
                    ))
                    .await;
                    session_restart_backoff_secs = next_mqtt_restart_backoff_secs(
                        session_restart_backoff_secs,
                        MQTT_SESSION_RESTART_BACKOFF_MAX_SECS,
                    );
                    session_start_attempt = session_start_attempt.saturating_add(1);
                }
            }
        };

        session_restart_backoff_secs = 1;
        // Сессия поднялась быстро и могла не дождаться конца swarm-окна:
        // анонс в этом поколении ещё не выполнен — голова цикла сделает его
        // ровно один раз, когда окно закроется.
        let mut announced_in_generation = false;
        if policy.transport_fallback_allowed(crate::storage::models::now_ms()) {
            Self::announce_mqtt_session(
                &transport, &display_name, addr_str.as_deref(), is_relay, session_generation,
            ).await;
            announced_in_generation = true;
        }

        // Message and command bursts must not accelerate public presence or
        // gossip. Timers are monotonic, rather than counting loop iterations.
        let mut cadence = super::mqtt_cadence::MqttCadence::new(std::time::Instant::now());
        // A command selected while waiting is handled at the next bounded drain.
        let mut pending_outbound: Option<MqttOutboundCommand> = None;
        // === GOSSIP PROTOCOL: peer exchange state ===
        // Значение: имя, когда видели, подтверждён ли узел ЛИЧНО.
        // «Лично» = его собственный presence, mDNS или входящее соединение.
        // Узлы, о которых мы знаем только с чужих слов, помечены false и
        // дальше не пересказываются - иначе список ходит по кругу.
        let mut known_peers: std::collections::HashMap<String, (String, std::time::Instant, bool)> = std::collections::HashMap::new();
        let mut seen_gossip: std::collections::VecDeque<String> = std::collections::VecDeque::new();
        const MAX_GOSSIP_CACHE: usize = 500;
        /// Узел считается исчезнувшим, если не присылал presence столько секунд.
        /// Presence уходит раз в минуту, поэтому три пропуска подряд - потеря.
        const PEER_STALE_SECS: u64 = 200;
        /// Срок для узлов, о которых известно только с чужих слов.
        /// Короче обычного: такие записи никто не подтверждает, и без
        /// отдельного срока они висели бы вровень с живыми телефонами.
        const HEARSAY_STALE_SECS: u64 = 90;
        // Узлы, чей адрес пришёл из MQTT presence: только их адреса подлежат
        // уборке. Адреса от mDNS живут по своим правилам.
        let mut seen_via_presence: std::collections::HashSet<String> =
            std::collections::HashSet::new();
        // Когда последний раз видели собственное объявление, вернувшееся из
        // брокера. Пустое значение означает, что нас в общем списке нет.
        let mut self_presence_seen_at: Option<std::time::Instant> = None;

        // Mesh gossip budgets: прототип не должен превращать тысячи presence-событий
        // в безлимитную рассылку. Полная пагинация/Bloom summaries будет в hardening.
        const MAX_MESH_SUMMARY_ITEMS: usize = 256;
        const MAX_MESH_SUMMARY_BYTES: usize = 64 * 1024;
        const MESH_SUMMARY_COOLDOWN_SECS: u64 = 60;
        const MESH_SUMMARY_WINDOW_SECS: u64 = 30;
        const MAX_MESH_SUMMARIES_PER_WINDOW: usize = 8;
        let mut last_mesh_summary_sent: std::collections::HashMap<String, std::time::Instant> =
            std::collections::HashMap::new();
        let mut mesh_summary_window_started = std::time::Instant::now();
        let mut mesh_summaries_sent_in_window: usize = 0;

        // M3(c.2) medium-mode relay budgets. Остаток остаётся в RelayQueue до
        // следующего раунда; hard safety (dedup/TTL/hops/queue caps) не отключается.
        const MAX_MESH_RELAYS_PER_ROUND: usize = 16;
        const MAX_MESH_RELAY_CANDIDATES_PER_ROUND: usize = 64;
        const MAX_MESH_RELAY_BYTES_PER_ROUND: usize = 256 * 1024;
        // MAX_MESH_RELAY_ENVELOPE_BYTES импортирован из relay_queue (общий
        // bounded-лимит mesh-метаданных, M8-A).
        const MESH_RELAY_WINDOW_SECS: u64 = 30;
        const MAX_MESH_RELAYS_PER_WINDOW: usize = 32;
        const MAX_MESH_RELAY_BYTES_PER_WINDOW: usize = 512 * 1024;
        // Как часто живой presence получателя может начинать лестницу повторов
        // своего заново (см. сброс ниже). Все объявляют себя раз в минуту, а
        // `p2pm2/#` приносит presence каждого: без этого ограничителя повторы
        // шли непрерывно и брокер получал тысячи кадров в час на ровном месте.
        const PRESENCE_REOFFER_MIN_INTERVAL_SECS: u64 = 120;
        let mut mesh_relay_window_started = std::time::Instant::now();
        let mut mesh_relays_sent_in_window: usize = 0;
        let mut mesh_relay_bytes_sent_in_window: usize = 0;
        let mut mesh_relay_cursor: usize = 0;
        // Память повторных gossip-публикаций: msg_id -> (когда пытались,
        // сколько попыток). Владелец 2026-12-23: «нужно проверить нет ли
        // схемы умножения одних и тех же сообщений». Схема была здесь:
        // сводка пира отвечает, чего у пира НЕТ прямо сейчас (доставленное
        // пир удаляет), и каждый раунд перепубликовывал ту же копию снова —
        // до 32 раз в полминуты, неделями, пока запись живёт в очереди.
        let mut mesh_republish_state: std::collections::HashMap<String, (std::time::Instant, u32)> =
            std::collections::HashMap::new();

/// Сколько чужих сообщений не взято на хранение, потому что телефон сейчас
/// не на зарядке или в мобильной сети (`set_foreign_transit_allowed`).
///
/// Счётчик только для журнала: первый случай и дальше степени двойки, чтобы
/// «телефон перестал быть посредником» читалось одной строкой, а не потоком.
static FOREIGN_TRANSIT_SKIPPED: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);

        // M3(c.2-r3): bounded tombstones не дают позднему/повторному relay
        // снова попасть в очередь после receipt cleanup или повторно появиться в UI.
        const MAX_SEEN_MESH_RELAY_IDS: usize = 10_000;
        const MAX_DELIVERED_MESH_RELAY_IDS: usize = 4_096;
        let mut seen_mesh_relay_ids: HashSet<String> = HashSet::new();
        let mut seen_mesh_relay_order: VecDeque<String> = VecDeque::new();
        let mut local_mesh_deliveries = super::mesh_delivery::LocalMeshDeliveries::new(MAX_DELIVERED_MESH_RELAY_IDS);
        // Messages retained while the broker was asleep are reoffered only
        // after fallback resumes, with per-message backoff inside each MQTT generation.
        let mut published_own_in_generation: HashMap<String, (std::time::Instant, u32)> =
            HashMap::new();
        // Когда мы последний раз сбрасывали лестницу повторов по живому presence
        // для этого получателя (см. ниже). Без этого ограничителя каждый чужой
        // presence начинал повторы заново и брокер получал тысячи кадров в час.
        let mut last_presence_own_reset: HashMap<String, std::time::Instant> = HashMap::new();
        let mut own_reoffer_cursor = 0usize;
        let mut last_own_reoffer_at = std::time::Instant::now()
            .checked_sub(std::time::Duration::from_secs(60))
            .unwrap_or_else(std::time::Instant::now);
        // Сколько кругов переоффера подряд закончились отказом публикации.
        // Отчёт CUBOT KINGKONG 9 (2026-11-23, 3 ч 23 мин): `MQTT REQUEST TIMEOUT`
        // шёл потоком («after 5000 ms»), `MQTT FANOUT DEGRADED`, канал не
        // разгребался, а круг из 32 записей продолжал долбить его каждые 10 с —
        // каждая попытка стоила до 5 секунд ожидания. Пока канал стоит, пауза
        // между кругами удваивается; сбрасывается первой удачной публикацией.
        let mut own_reoffer_fail_streak: u32 = 0;

        // M8-D: после restart восстанавливаем durable tombstones в RAM seen-set,
        // чтобы уже доставленные/очищенные relay ID не были повторно поставлены
        // в очередь или показаны в UI из retained/поздних конвертов.
        // (Tombstones — открытые пары msg_id+время, общие для V1/V2 по дизайну.)
        if let Some(ref custody) = relay_custody {
            match custody.store.load_tombstone_ids(MAX_SEEN_MESH_RELAY_IDS) {
                Ok(ids) => {
                    let restored = ids.len();
                    for id in ids {
                        remember_bounded_id(
                            &mut seen_mesh_relay_ids,
                            &mut seen_mesh_relay_order,
                            &id,
                            MAX_SEEN_MESH_RELAY_IDS,
                        );
                    }
                    if restored > 0 {
                        tracing::info!(
                            "MESH durable: restored {} tombstone(s) into seen set",
                            restored
                        );
                    }
                }
                Err(e) => tracing::warn!("MESH durable: tombstone restore failed: {}", e),
            }
        }

        loop {
            if outbound_rx.is_closed() { drop(transport); return; }
            // Человек переключил «Я сервер» — меняем охват подписки сразу, не
            // дожидаясь переподключения брокера. Включение открывает приём
            // чужих копий (иначе посредник их просто не увидит), выключение
            // снимает `p2pm2/#` и вместе с ним — весь чужой поток, который
            // телефон всё равно выбрасывал.
            let wanted_relay_wildcard =
                foreign_transit_allowed.load(std::sync::atomic::Ordering::Acquire);
            if wanted_relay_wildcard != applied_relay_wildcard {
                crate::network::mqtt_transport::set_relay_wildcard_allowed(wanted_relay_wildcard);
                match transport.apply_subscription_scope(wanted_relay_wildcard).await {
                    Ok(()) => applied_relay_wildcard = wanted_relay_wildcard,
                    Err(error) => tracing::warn!(
                        "MQTT: не удалось сменить охват подписки (остаётся прежний): {}",
                        error
                    ),
                }
            }
            if !announced_in_generation
                && policy.transport_fallback_allowed(crate::storage::models::now_ms())
            {
                let addr_now = {
                    let pa = public_addr.lock().unwrap();
                    pa.map(|a| a.to_string())
                };
                Self::announce_mqtt_session(
                    &transport, &display_name, addr_now.as_deref(), addr_now.is_some(), session_generation,
                ).await;
                announced_in_generation = true;
            }
            if announced_in_generation
                && !policy.transport_fallback_allowed(crate::storage::models::now_ms())
            {
                // A network reset or the bounded direct-search window is active.
                // Dropping MqttTransport aborts both broker eventloops and
                // closes the subscriptions, not just publishes; it is resumed
                // after the bounded window, regardless of live direct peers.
                // Начальное окно до первого анонса свежую сессию НЕ сбрасывает
                // (быстрая сессия 2026-12-26): иначе поднятая за секунды сессия
                // тут же рвалась бы из-за того же окна, от которого ушли.
                drop(transport);
                tracing::info!("MQTT: direct-search window active; external session paused briefly");
                session_generation = session_generation.saturating_add(1);
                session_restart_backoff_secs = 1;
                let mut attempt = 1u64;
                transport = loop {
                    if !Self::await_transport_fallback(&policy, &outbound_rx).await { return; }
                    match Self::connect_ready_mqtt_session(
                        &node_id, &display_name, Arc::clone(&mqtt_shared_state), own_broker.lock().unwrap().clone(),
                    ).await {
                        Ok(session) => break session,
                        Err(error) => {
                            tracing::warn!("MQTT: fallback resume attempt {} failed: {}", attempt, error);
                            tokio::time::sleep(std::time::Duration::from_secs(session_restart_backoff_secs)).await;
                            session_restart_backoff_secs = next_mqtt_restart_backoff_secs(
                                session_restart_backoff_secs, MQTT_SESSION_RESTART_BACKOFF_MAX_SECS,
                            );
                            attempt = attempt.saturating_add(1);
                        }
                    }
                };
                session_restart_backoff_secs = 1;
                cadence.reset_presence(std::time::Instant::now());
                published_own_in_generation.clear();
                own_reoffer_cursor = 0;
                own_reoffer_fail_streak = 0;
                last_own_reoffer_at = std::time::Instant::now()
                    .checked_sub(std::time::Duration::from_secs(60))
                    .unwrap_or_else(std::time::Instant::now);
                if policy.transport_fallback_allowed(crate::storage::models::now_ms()) {
                    let addr = public_addr.lock().unwrap().map(|a| a.to_string());
                    Self::announce_mqtt_session(
                        &transport, &display_name, addr.as_deref(), addr.is_some(), session_generation,
                    ).await;
                    announced_in_generation = true;
                }
                continue;
            }
            // M3(d): drain a bounded number of origin send commands into the already-running
            // persistent transport. `try_send` on the producer side never claims SENT; local
            // RelayQueue ownership remains the durability/retry source until a receipt arrives.
            for _ in 0..32 {
                let command = match pending_outbound.take() {
                    Some(command) => Ok(command),
                    None => outbound_rx.try_recv(),
                };
                // The policy can change while draining. Preserve a taken ACK
                // across the paused generation rather than publishing early or
                // losing an unrepeatable command.
                if !policy.transport_fallback_allowed(crate::storage::models::now_ms()) {
                    if let Ok(command) = command { pending_outbound = Some(command); }
                    break;
                }
                match command {
                    Ok(MqttOutboundCommand::MeshRelay {
                        recipient, envelope, message_id, legacy_redelivery,
                    }) => {
                        // The just-taken command was checked against the
                        // fallback policy above. Dropping it on a second check
                        // here would lose it when that policy changes.
                        // Commands can sit behind direct search or a paused
                        // session. Never publish their stale relative TTL.
                        let retained = relay_queue.as_ref()
                            .and_then(|q| q.own_message(&message_id))
                            .filter(|m| m.origin_sender == node_id && m.recipient == recipient);
                        let refreshed = retained.as_ref()
                            .and_then(|m| Self::own_fallback_wire(m, crate::storage::models::now_ms()));
                        let wire = refreshed.or_else(|| {
                            // Кадры, которых нет в очереди по определению:
                            // подсказка адреса (ppres) и просьба прислать
                            // подписанную identity (pidreq). Оба — разовые и
                            // не являются сообщениями переписки.
                            (message_id.starts_with("ppres-") || message_id.starts_with("pidreq-"))
                                .then_some(envelope)
                        });
                        let Some(wire) = wire else { continue; };
                        // Владелец 2026-12-23: «Нужно чтобы личные чаты
                        // отправлялись и принимались как самые главные».
                        // Личное и тревога уходят QoS1 и ждут ответа брокера —
                        // их доставку ждёт человек. Весь служебный поток
                        // (пробуждение, пробы, повторы устаревшего, кадры вне
                        // очереди) идёт QoS0 без ожидания: он не должен занимать
                        // ворота неподтверждённых публикаций и заставлять личное
                        // ждать своей очереди по пять секунд за кадр.
                        let class = relay_queue
                            .as_ref()
                            .and_then(|q| q.class_of_message(&message_id));
                        let bulk_publish = !matches!(
                            class,
                            Some(crate::network::traffic_priority::TrafficClass::Personal)
                                | Some(crate::network::traffic_priority::TrafficClass::Alert)
                        );
                        let publish_result = if bulk_publish {
                            transport.send_mesh_relay_bulk(&recipient, &wire).await
                        } else {
                            transport.send_mesh_relay(&recipient, &wire).await
                        };
                        match publish_result {
                            Ok(()) => {
                                super::outgoing_activity::POWER_COUNTERS
                                    .mqtt_relay_publishes
                                    .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                                if published_own_in_generation.len() >= 4_096 {
                                    published_own_in_generation.clear();
                                }
                                let next_attempts = published_own_in_generation
                                    .get(&message_id)
                                    .map_or(1, |(_, attempts)| attempts.saturating_add(1));
                                published_own_in_generation.insert(
                                    message_id.clone(),
                                    (std::time::Instant::now(), next_attempts),
                                );
                                // Успешная постановка — самый частый случай и не
                                // сообщает ничего, кроме «канал работает». В отчёте
                                // `сервер7` (2026-11-21) таких строк были тысячи.
                                let origin_seen = MESH_ORIGIN_QUEUED
                                    .fetch_add(1, std::sync::atomic::Ordering::Relaxed)
                                    + 1;
                                if crate::network::mqtt_overflow::should_log_bounded_counter(origin_seen) {
                                    tracing::info!(
                                        "MESH origin: relay publish request queued {} for {} total={}",
                                        message_id, recipient, origin_seen
                                    );
                                }
                            }
                            Err(error) => tracing::warn!(
                                "MESH origin: relay publish request failed {} for {}: {}; retained locally",
                                message_id, recipient, error
                            ),
                        }
                        // N-1's mesh dedup can suppress a repeated relay event
                        // indefinitely, including after an app ACK was lost.
                        // The old direct-format packet reaches its Room dedup
                        // and makes it send that ACK again. Only use the same
                        // retained ciphertext, on an existing retry, live-only.
                        if legacy_redelivery {
                            if let Some(raw) = retained.as_ref().and_then(|m| Self::own_legacy_retry_wire(m, crate::storage::models::now_ms())) {
                                // Дубль для старых версий — служебный поток:
                                // QoS0, без ожидания (см. комментарий выше).
                                if let Err(error) = transport.send_mesh_relay_bulk(&recipient, &raw).await {
                                    tracing::warn!("MESH origin: compatible retry publish failed: {}", error);
                                }
                            }
                        }
                    },
                    Ok(MqttOutboundCommand::DeliveryAck {
                        recipient,
                        message_id,
                        room_committed,
                    }) => {
                        let payload = format!("ack|{}", message_id);
                        // send_mesh_relay, а НЕ send_message: второй публикует
                        // с retain=true, и брокер хранил бы подтверждение вечно,
                        // отдавая его каждому новому подписчику. Для разового
                        // ACK это мусор, который к тому же оживал после
                        // переустановки.
                        match transport.send_mesh_relay(&recipient, &payload).await {
                            Ok(()) => tracing::info!(
                                "ACK: delivery ack queued for {} to {}",
                                message_id,
                                recipient
                            ),
                            Err(error) => tracing::warn!(
                                "ACK: delivery ack failed for {} to {}: {}",
                                message_id,
                                recipient,
                                error
                            ),
                        }
                        // Only an explicit Android handling ACK can cause a
                        // legacy mesh receipt. The sender and recipient must
                        // match the mesh event observed by this session; an ACK
                        // for a direct-only message needs no mesh cleanup.
                        if room_committed && local_mesh_deliveries.knows_sender(&message_id, &recipient)
                            && crate::network::relay_queue::valid_metadata_atom(&message_id, crate::network::relay_queue::MAX_MESSAGE_ID_BYTES)
                        {
                            let now = std::time::SystemTime::now()
                                .duration_since(std::time::UNIX_EPOCH).unwrap_or_default();
                            let receipt = crate::network::wire::build_receipt(&message_id, &node_id, now.as_secs());
                            match transport.send_mesh_receipt(&recipient, &message_id, &receipt).await {
                                Ok(()) => {
                                    tracing::info!("MESH receipt: {} sent automatically to unique origin topic after app ACK", message_id);
                                    if let Err(error) = transport.send_mesh_cleanup_receipt(&message_id, &receipt).await {
                                        tracing::warn!("MESH receipt: cleanup fanout failed: {}", error);
                                    }
                                }
                                Err(error) => tracing::warn!("MESH receipt: origin publish failed: {}", error),
                            }
                        }
                    }
                    Ok(command @ (MqttOutboundCommand::AnnounceNow | MqttOutboundCommand::AnnounceAfterIdle)) => {
                        let resume = matches!(command, MqttOutboundCommand::AnnounceAfterIdle);
                        if resume && !foreground_recovery::allow_resume_beacon(
                            known_peers.len(), &presence_scope, crate::storage::models::now_ms(),
                        ) { continue; }
                        let current_addr = if resume { None } else {
                            let pa = public_addr.lock().unwrap();
                            pa.map(|a| a.to_string())
                        };
                        let current_is_relay = current_addr.is_some();
                        match transport
                            .publish_presence(
                                &display_name,
                                current_addr.as_deref(),
                                current_is_relay,
                            )
                            .await
                        {
                            Ok(()) => tracing::info!(
                                "MQTT: manual presence announce queued (addr={:?})",
                                current_addr
                            ),
                            Err(error) => tracing::warn!(
                                "MQTT: manual presence announce failed: {}",
                                error
                            ),
                        }
                    }
                    Err(tokio::sync::mpsc::error::TryRecvError::Empty) => break,
                    Err(tokio::sync::mpsc::error::TryRecvError::Disconnected) => break,
                }
            }

            // Владелец 2026-10-29: раньше пере-предложение шло раз в минуту и
            // только для сообщений, ещё НИ РАЗУ не опубликованных в этой сессии.
            // Отсюда «отправил, а у друга нет»: публикация случилась, пока
            // получатель был офлайн без постоянной сессии, и повторить её было
            // некому. Теперь своё недоставленное (оно лежит в очереди до
            // получения квитанции) предлагается снова каждые полминуты —
            // так же настойчиво, как рой пересылает смену аватарки.
            // Владелец 2026-11-17: «нужно чтобы push работал всегда и в первой
            // очереди». Своё недоставленное предлагается каждые 10 секунд
            // страницей из 32 записей: раньше было 30 и окно делили чужие, из-за
            // чего своя очередь из сотни записей не разбиралась часами.
            let own_reoffer_interval_secs =
                super::mqtt_cadence::own_reoffer_interval_secs(own_reoffer_fail_streak);
            if last_own_reoffer_at.elapsed()
                >= std::time::Duration::from_secs(own_reoffer_interval_secs)
            {
                last_own_reoffer_at = std::time::Instant::now();
                if let Some(q) = relay_queue.as_ref() {
                    let (owned, next) = Self::pending_own_fallback(
                        q, &node_id, own_reoffer_cursor, crate::storage::models::now_ms(),
                    );
                    own_reoffer_cursor = next;
                    for (message_id, recipient, envelope) in owned {
                        if !policy.transport_fallback_allowed(crate::storage::models::now_ms()) { break; }
                        if !q.contains(&message_id) {
                            published_own_in_generation.remove(&message_id);
                            continue;
                        }
                        // Не дублируем один и тот же собственный конверт каждые 10 секунд
                        // вхолостую, когда собеседник спит: первый повтор через 30 с, дальше
                        // ступенями до получаса (при его появлении в presence таймер для него
                        // сбрасывается и доставка уходит сразу).
                        //
                        // Почему ступени уходят так далеко. Отчёт `сервер7` (2026-11-21):
                        // `MQTT_пересылка_исх=18 282`, `MQTT_входящие=91 852` и `CPU 135 %`
                        // за 1 ч 45 мин, при этом своя очередь стояла на 367 записях, которых
                        // никто не ждал (старейшее-своё 1 ч 45 мин, подтверждено 2). Каждая
                        // такая запись — это кадр, который уходит в тему `p2pm2/msg/<получатель>`
                        // и приходит ВСЕМ подписчикам `p2pm2/#`. Пока телефон спит, повтор
                        // раз в 5 минут бесполезен: получатель либо появится в presence (и
                        // таймер сбросится), либо не появится вовсе. Полчаса держат живой
                        // доставку (presence и так будит её сразу), но убирают холостой
                        // штурм брокера.
                        if let Some((last_sent, attempts)) = published_own_in_generation.get(&message_id) {
                            // Пауза растёт с числом безответных повторов
                            // (30 сек → 30 мин → час → 6 часов): давний
                            // офлайн-пир не должен кормить очередь публикациями
                            // каждые полчаса до конца TTL — владелец 2026-12-22,
                            // «меньше запросов — меньше очередей».
                            let min_delay_secs =
                                super::mqtt_cadence::own_republish_delay_secs(*attempts);
                            if last_sent.elapsed() < std::time::Duration::from_secs(min_delay_secs) {
                                continue;
                            }
                        }
                        // Повтор своего идёт тем же QoS-разделением, что и
                        // первая отправка: личное и тревога — QoS1 с ответом
                        // брокера, служебный поток — QoS0 без ожидания
                        // (владелец 2026-12-23: «личные чаты … как самые главные»).
                        let class = q.class_of_message(&message_id);
                        let bulk_publish = !matches!(
                            class,
                            Some(crate::network::traffic_priority::TrafficClass::Personal)
                                | Some(crate::network::traffic_priority::TrafficClass::Alert)
                        );
                        let published = if bulk_publish {
                            transport
                                .send_mesh_relay_bulk(&recipient, &envelope)
                                .await
                                .is_ok()
                        } else {
                            transport
                                .send_mesh_relay(&recipient, &envelope)
                                .await
                                .is_ok()
                        };
                        if !published {
                            // Первый же отказ публикации означает, что упрётся и
                            // следующая запись: канал один на всех. Круг заканчиваем,
                            // а паузу до следующего удваиваем — сообщения лежат в
                            // durable-очереди и уйдут при presence или оживлении канала.
                            own_reoffer_fail_streak = own_reoffer_fail_streak.saturating_add(1);
                            break;
                        }
                        own_reoffer_fail_streak = 0;
                        {
                            super::outgoing_activity::POWER_COUNTERS
                                .mqtt_relay_publishes
                                .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                            if published_own_in_generation.len() >= 4_096 { published_own_in_generation.clear(); }
                            let next_attempts = published_own_in_generation
                                .get(&message_id)
                                .map_or(1, |(_, attempts)| attempts.saturating_add(1));
                            published_own_in_generation
                                .insert(message_id, (std::time::Instant::now(), next_attempts));
                        }
                    }
                }
            }

            let polled_event = match transport.poll_event_or(outbound_rx.recv()).await {
                crate::network::mqtt_transport::MqttPoll::Event(event) => {
                    if event.is_some() {
                        super::outgoing_activity::POWER_COUNTERS
                            .mqtt_inbound_events
                            .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                    }
                    event
                }
                crate::network::mqtt_transport::MqttPoll::Wake(Some(command)) => {
                    pending_outbound = Some(command);
                    None
                }
                crate::network::mqtt_transport::MqttPoll::Wake(None) => return,
            };

            // Never discard an event already handed to core. If a terminal/stalled condition is
            // observed together with one final event, process it now and restart next iteration.
            if polled_event.is_none() {
                if let Some(reason) = transport.restart_reason() {
                    // Кумулятивный разбор перезапусков по причинам (диаг
                    // 2026-12-26, п. F): «сессия падает» без причины не лечится.
                    {
                        use crate::network::mqtt_liveness::MqttRestartReason as R;
                        let counters = &super::outgoing_activity::POWER_COUNTERS;
                        let slot = match reason {
                            R::Stalled { .. } => &counters.mqtt_restart_stalled,
                            R::NotificationChannelClosed => &counters.mqtt_restart_channel_closed,
                            R::EventLoopTaskFinished => &counters.mqtt_restart_task_finished,
                            R::ProbeStopped => &counters.mqtt_restart_probe_stopped,
                            R::BrokerChanged | R::PrimaryPathRebuild => &counters.mqtt_restart_planned,
                        };
                        slot.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                    }
                    let previous_generation = session_generation;
                    let next_generation = session_generation.saturating_add(1);
                    tracing::error!(
                        "MQTT SESSION RESTART REQUIRED: generation={} reason={} detail={:?}",
                        previous_generation,
                        reason.as_str(),
                        reason
                    );

                    drop(transport);
                    let mut recovery_attempt = 1u64;
                    transport = loop {
                        let retry_delay_secs = session_restart_backoff_secs;
                        tracing::warn!(
                            "MQTT SESSION RESTART SCHEDULED: from_generation={} to_generation={} attempt={} delay={}s",
                            previous_generation,
                            next_generation,
                            recovery_attempt,
                            retry_delay_secs
                        );
                        tokio::time::sleep(std::time::Duration::from_secs(retry_delay_secs)).await;
                        if outbound_rx.is_closed() { return; }

                        match Self::connect_ready_mqtt_session(
                            &node_id,
                            &display_name,
                            Arc::clone(&mqtt_shared_state),
                            own_broker.lock().unwrap().clone(),
                        )
                        .await {
                            Ok(recovered_transport) => break recovered_transport,
                            Err(error) => {
                                session_restart_backoff_secs = next_mqtt_restart_backoff_secs(
                                    session_restart_backoff_secs,
                                    MQTT_SESSION_RESTART_BACKOFF_MAX_SECS,
                                );
                                tracing::warn!(
                                    "MQTT SESSION RESTART FAILED: target_generation={} attempt={} error={}; next_retry_in={}s",
                                    next_generation,
                                    recovery_attempt,
                                    error,
                                    session_restart_backoff_secs
                                );
                                recovery_attempt = recovery_attempt.saturating_add(1);
                            }
                        }
                    };

                    session_generation = next_generation;
                    session_restart_backoff_secs = 1;
                    cadence.reset_presence(std::time::Instant::now());
                    published_own_in_generation.clear();
                    own_reoffer_cursor = 0;
                    own_reoffer_fail_streak = 0;
                    last_own_reoffer_at = std::time::Instant::now()
                        .checked_sub(std::time::Duration::from_secs(60))
                        .unwrap_or_else(std::time::Instant::now);
                    // Анонс сделает голова цикла, когда swarm-окно закрыто:
                    // восстановление сессии окно больше не ждёт (2026-12-26).
                    announced_in_generation = false;
                    tracing::info!(
                        "MQTT SESSION RECOVERED: generation={} ConnAck=true subscription_request=true",
                        session_generation
                    );
                    continue;
                }
            }

            if let Some(evt) = polled_event {
                if evt.topic.starts_with("p2pm2/ping/") {
                    // Heartbeat ping РѕС‚ peer
                    let peer_id = evt.topic.trim_start_matches("p2pm2/ping/");
                    if peer_id != node_id {
                        tracing::trace!("Ping from {}", peer_id);
                    }
                } else if evt.topic.starts_with("p2pm2/presence/") {
                    if evt.payload.is_empty() { continue; }  // Skip empty (retained clear)
                    let parts: Vec<&str> = evt.payload.split('|').collect();
                    // A shared announcement must at least name the owner of
                    // its topic. Legacy MQTT itself remains unsigned.
                    if evt.topic.strip_prefix("p2pm2/presence/") != parts.first().copied() {
                        continue;
                    }

                    // Своё же объявление, вернувшееся из брокера: ставим метку
                    // «я был в сети с этим адресом». По ней видно, что наша
                    // запись свежая, и её не нужно чистить вместе с чужими.
                    if parts.len() >= 4 && parts[0] == node_id {
                        self_presence_seen_at = Some(std::time::Instant::now());
                        let own_addr = parts[2].trim();
                        if !own_addr.is_empty() {
                            tracing::info!("PRESENCE: self online, addr {}", own_addr);
                        }
                        continue;
                    }

                    if parts.len() >= 4 && parts[0] != node_id {
                        let peer_id = parts[0];
                        let display_name = parts[1];

                        // Фильтр устаревших сведений. Брокер хранит последнее
                        // объявление вечно, поэтому без этих двух проверок в
                        // списке копились телефоны, которых давно нет.
                        let peer_presence_version: u32 = parts
                            .get(4)
                            .and_then(|v| v.trim().parse().ok())
                            .unwrap_or(1);
                        if peer_presence_version.saturating_add(crate::config::defaults::PRESENCE_VERSION_TOLERANCE)
                            <= crate::config::defaults::PRESENCE_VERSION
                        {
                            crate::engine::outgoing_activity::POWER_COUNTERS
                                .presence_rejected_version
                                .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                            tracing::info!(
                                "PRESENCE: ignored {} - version {} is too old (ours {})",
                                peer_id,
                                peer_presence_version,
                                crate::config::defaults::PRESENCE_VERSION
                            );
                            continue;
                        }
                        if peer_presence_version == crate::config::defaults::PRESENCE_VERSION {
                            crate::engine::outgoing_activity::POWER_COUNTERS
                                .presence_current_version
                                .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                        } else {
                            crate::engine::outgoing_activity::POWER_COUNTERS
                                .presence_old_version
                                .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                        }
                        // Объявление без даты - из старой сборки. Проверить
                        // его свежесть нечем, а именно такие записи и копились
                        // у брокера годами. В список попадают только те, кто
                        // прислал дату и она не протухла.
                        let sent_at = match parts
                            .get(5)
                            .and_then(|v| v.trim().parse::<i64>().ok())
                        {
                            Some(value) => value,
                            None => {
                                tracing::info!(
                                    "PRESENCE: ignored {} - announcement has no date",
                                    peer_id
                                );
                                continue;
                            }
                        };
                        let now_ms = crate::storage::models::now_ms();
                        let peer_public_addr = parts[2].trim();
                        let addr = if peer_public_addr.is_empty() { None } else {
                            match peer_public_addr.parse::<SocketAddr>() {
                                Ok(addr) => Some(addr),
                                Err(e) => {
                                    tracing::warn!("MQTT: bad public addr '{}' for {}: {}", peer_public_addr, peer_id, e);
                                    None
                                }
                            }
                        };
                        let outcome = presence_observation::observe(
                            &events, &network, &peer_addrs, &address_book,
                            PresenceObservation { peer_id, display_name, addr, sent_at_ms: sent_at, is_local: false },
                            now_ms, presence_scope.is_own(peer_id),
                        );
                        // A retained frame older than the online window can be
                        // an address candidate for an own contact, but must not
                        // trigger delivery, gossip or an online indicator.
                        if outcome != PresenceOutcome::Live { continue; }
                        seen_via_presence.insert(peer_id.to_string());
                        // Присутствие в маленькой сети переспрашивается постоянно:
                        // «свежий сосед» на каждый круг — это шум, а не событие.
                        // Первые [PRESENCE_LOG_FIRST] и дальше степени двойки.
                        let presence_seen = MQTT_PRESENCE_LOGGED
                            .fetch_add(1, std::sync::atomic::Ordering::Relaxed)
                            + 1;
                        if presence_seen <= 32 || presence_seen.is_power_of_two() {
                            tracing::info!(
                                "MQTT: fresh peer presence: {} ({}) total={}",
                                display_name,
                                peer_id,
                                presence_seen
                            );
                        }
                        // Узел только что объявился и слушает брокера. В покое не
                        // рассылаем запросы identity на каждый чужой presence:
                        // запрашиваем только в окне исходящей отправки (либо сама
                        // отправка запросит через send_with_helper).
                        if presence_scope.is_own(peer_id) && outgoing_activity.is_active(now_ms) {
                            if let Some(ask) = Self::identity_request_due(
                                directory.as_ref(), &node_id, peer_id, now_ms,
                            ) {
                                if let Err(error) =
                                    transport.send_mesh_relay_bulk(peer_id, &ask).await
                                {
                                    tracing::warn!(
                                        "IDENTITY: broker request to {} failed: {}",
                                        peer_id,
                                        error
                                    );
                                }
                            }
                        }
                        
                        // PEER ONLINE: РґРѕСЃС‚Р°РІРёС‚СЊ РЅР°РєРѕРїР»РµРЅРЅС‹Рµ СЃРѕРѕР±С‰РµРЅРёСЏ
                        if let Some(ref q) = queue {
                            use sha2::{Sha256, Digest};
                            
                            let mut rh = Sha256::new();
                            rh.update(peer_id.as_bytes());
                            let rh_result = rh.finalize();
                            let mut rid = [0u8; 32];
                            rid.copy_from_slice(&rh_result);
                            
                            let messages = q.dequeue_for(&rid).await;
                            if !messages.is_empty() {
                                tracing::info!("вњ“ Peer {} online, delivering {} msgs", 
                                    peer_id, messages.len());
                                
                                for msg in messages {
                                    if let Ok(payload) = String::from_utf8(msg.payload) {
                                        match transport.send_message(peer_id, &payload).await {
                                            Ok(_) => tracing::info!("  вњ“ Delivered to {}", peer_id),
                                            Err(e) => tracing::warn!("  вњ— Failed: {}", e),
                                        }
                                    }
                                }
                            }
                        }

                        // Собеседник только что объявился живым в брокере — сбрасываем
                        // паузу пере-предложения наших конвертов для него, чтобы на
                        // ближайшем цикле он получил их сразу, не дожидаясь шага лестницы.
                        //
                        // Сброс — не чаще [PRESENCE_REOFFER_MIN_INTERVAL_SECS] на
                        // получателя. Presence приходит на каждое объявление, а объявляют
                        // все: в отчёте `сервер7` (2026-11-21) сброс срабатывал на каждый
                        // чужой presence, из-за чего лестница повторов начиналась заново
                        // по многу раз в минуту и `MQTT_пересылка_исх` дошла до 18 282
                        // при 0 отправленных человеком сообщениях. Первый сброс после
                        // тишины по-прежнему мгновенный: живой собеседник получает своё
                        // сразу, а не через полчаса.
                        if let Some(ref q) = relay_queue {
                            let now_instant = std::time::Instant::now();
                            let may_reset = last_presence_own_reset
                                .get(peer_id)
                                .map(|at| {
                                    at.elapsed().as_secs()
                                        >= PRESENCE_REOFFER_MIN_INTERVAL_SECS
                                })
                                .unwrap_or(true);
                            let peer_own = if may_reset { q.for_recipient(peer_id) } else { Vec::new() };
                            if peer_own.iter().any(|m| m.origin_sender == node_id) {
                                for m in peer_own {
                                    if m.origin_sender == node_id {
                                        published_own_in_generation.remove(&m.msg_id);
                                    }
                                }
                                if last_presence_own_reset.len() >= 512 {
                                    last_presence_own_reset.clear();
                                }
                                last_presence_own_reset.insert(peer_id.to_string(), now_instant);
                                // Собеседник появился — канал, скорее всего, живой:
                                // снимаем накопленную паузу и пробуем сразу.
                                own_reoffer_fail_streak = 0;
                                last_own_reoffer_at = now_instant
                                    .checked_sub(std::time::Duration::from_secs(60))
                                    .unwrap_or(now_instant);
                            }
                        }

                        // M3(c.1): отправляем peer сводку RelayQueue только если в очереди
                        // действительно есть что синхронизировать или открыто окно отправки.
                        // Пустую сводку ("gossip_summary|0") на каждый чужой presence в покое не шлём.
                        if let Some(ref q) = relay_queue.as_ref().filter(|q| q.total_count() > 0 || outgoing_activity.is_active(now_ms)) {
                            let now = std::time::Instant::now();
                            if mesh_summary_window_started.elapsed().as_secs()
                                >= MESH_SUMMARY_WINDOW_SECS
                            {
                                mesh_summary_window_started = now;
                                mesh_summaries_sent_in_window = 0;
                                last_mesh_summary_sent.retain(|_, sent_at| {
                                    sent_at.elapsed().as_secs()
                                        < MESH_SUMMARY_COOLDOWN_SECS * 10
                                });
                            }

                            let cooldown_ready = last_mesh_summary_sent
                                .get(peer_id)
                                .map(|sent_at| {
                                    sent_at.elapsed().as_secs()
                                        >= MESH_SUMMARY_COOLDOWN_SECS
                                })
                                .unwrap_or(true);

                            if cooldown_ready
                                && mesh_summaries_sent_in_window
                                    < MAX_MESH_SUMMARIES_PER_WINDOW
                            {
                                let digest = q.digest();
                                if digest.is_empty() && !outgoing_activity.is_active(now_ms) {
                                    last_mesh_summary_sent.insert(peer_id.to_string(), now);
                                } else {
                                    let bounded_digest = if digest.len() > MAX_MESH_SUMMARY_ITEMS {
                                        tracing::debug!(
                                            "MESH gossip: summary for {} truncated from {} to {} items",
                                            peer_id,
                                            digest.len(),
                                            MAX_MESH_SUMMARY_ITEMS
                                        );
                                        &digest[..MAX_MESH_SUMMARY_ITEMS]
                                    } else {
                                        digest.as_slice()
                                    };
                                    let summary =
                                        crate::network::wire::build_gossip_summary(bounded_digest);
                                    if summary.len() > MAX_MESH_SUMMARY_BYTES {
                                        tracing::warn!(
                                            "MESH gossip: summary for {} is {} bytes (limit {}), skipped",
                                            peer_id,
                                            summary.len(),
                                            MAX_MESH_SUMMARY_BYTES
                                        );
                                        last_mesh_summary_sent.insert(peer_id.to_string(), now);
                                    } else {
                                        // Live-only: сводка — эфемерная подсказка
                                        // синхронизации. Retained-вариант хранил её
                                        // на теме получателя на обоих брокерах и
                                        // отдавал устаревшей при позднем подключении
                                        // (аудит сети 2026-12-26).
                                        match transport.send_message_live(peer_id, &summary).await {
                                            Ok(_) => {
                                                mesh_summaries_sent_in_window += 1;
                                                last_mesh_summary_sent
                                                    .insert(peer_id.to_string(), now);
                                                tracing::info!(
                                                    "MESH gossip: sent summary with {} items to {}",
                                                    bounded_digest.len(),
                                                    peer_id
                                                );
                                            }
                                            Err(e) => tracing::warn!(
                                                "MESH gossip: failed to send summary to {}: {}",
                                                peer_id,
                                                e
                                            ),
                                        }
                                    }
                                }
                            }
                        }
                        
                        // Retained frames keep their original age in gossip too.
                        let age = now_ms.saturating_sub(sent_at).max(0) as u64;
                        let observed = std::time::Instant::now()
                            .checked_sub(std::time::Duration::from_millis(age))
                            .unwrap_or_else(std::time::Instant::now);
                        match known_peers.get_mut(peer_id) {
                            Some(entry) if !entry.2 || observed > entry.1 => {
                                *entry = (display_name.to_string(), observed, true);
                            }
                            Some(_) => {}
                            None => { known_peers.insert(peer_id.to_string(), (display_name.to_string(), observed, true)); }
                        }
                    }
                } else if evt.topic.starts_with("p2pm2/gossip/broadcast") {
                    // === GOSSIP: receive peer list from other nodes ===
                    if evt.payload.is_empty() { continue; }
                    let parts: Vec<&str> = evt.payload.split('|').collect();
                    if parts.len() < 3 || parts[0] != "gossip" { continue; }
                    let sender = parts[1];
                    let msg_uuid = parts[2];
                    if sender == node_id { continue; }
                    // Список от слишком старой сборки не берём: там нет
                    // проверки свежести, поэтому он полон призраков.
                    let sender_version: u32 = msg_uuid
                        .rsplit_once('v')
                        .and_then(|(_, v)| v.parse().ok())
                        .unwrap_or(1);
                    if sender_version + crate::config::defaults::PRESENCE_VERSION_TOLERANCE
                        <= crate::config::defaults::PRESENCE_VERSION
                    {
                        crate::engine::outgoing_activity::POWER_COUNTERS
                            .presence_rejected_version
                            .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                        tracing::info!(
                            "Gossip: ignored list from {} - version {} is too old",
                            sender,
                            sender_version
                        );
                        continue;
                    }
                    if seen_gossip.contains(&msg_uuid.to_string()) { continue; }
                    
                    seen_gossip.push_back(msg_uuid.to_string());
                    while seen_gossip.len() > MAX_GOSSIP_CACHE {
                        seen_gossip.pop_front();
                    }
                    
                    let mut i = 3;
                    while i + 1 < parts.len() {
                        let peer_id = parts[i];
                        let peer_name = parts[i + 1];
                        i += 2;
                        if peer_id == node_id { continue; }
                        if !known_peers.contains_key(peer_id) {
                            known_peers.insert(peer_id.to_string(), (peer_name.to_string(), std::time::Instant::now(), false));
                            tracing::info!("Gossip: learned about peer {} ({})", peer_name, peer_id);
                            // Third-party gossip is a discovery hint, not an
                            // observation of this peer and never an online event.
                        }
                        // Слух НЕ продлевает жизнь узла. Раньше здесь
                        // обновлялось время последней встречи, и мёртвые узлы
                        // становились бессмертными: телефоны пересказывали
                        // друг другу один и тот же устаревший список, взаимно
                        // подтверждая давно удалённые установки. Живым узел
                        // делает только его собственный presence.
                    }
                } else if evt.topic.starts_with("p2pm2/pair/") {
                    // P3 short-code rendezvous. Same-account devices intentionally share the
                    // routing node id, so do not apply the usual self-node drop here; Android
                    // filters the event by the code currently entered. The exact topic and
                    // bounded APUPAIRCODE1 envelope are checked before the event is emitted.
                    if let Some(event) = Self::pairing_rendezvous_event(&evt.topic, &evt.payload) {
                        events.emit(event);
                    } else {
                        tracing::warn!("PAIRING rendezvous rejected malformed offer envelope");
                    }
                } else if evt.topic.starts_with("p2pm2/receipt/cleanup/") {
                    // Non-retained fanout от получателя после подтверждённой записи:
                    // ретрансляторы сразу освобождают ЧУЖУЮ копию и ставят tombstone,
                    // не дожидаясь семисуточного TTL. Свои копии этим сигналом не трогаем.
                    match crate::network::wire::parse(&evt.payload) {
                        Some(MeshEnvelope::Receipt { msg_id, recipient, .. }) => {
                            if !msg_id.is_empty()
                                && !recipient.is_empty()
                                && crate::network::mqtt_transport::MqttTransport::is_mesh_cleanup_receipt_topic(
                                    &evt.topic, &msg_id,
                                )
                            {
                                remember_bounded_id(
                                    &mut seen_mesh_relay_ids,
                                    &mut seen_mesh_relay_order,
                                    &msg_id,
                                    MAX_SEEN_MESH_RELAY_IDS,
                                );
                                let relay_purged = super::mesh_cleanup::cleanup_foreign_on_receipt(
                                    relay_queue.as_deref(),
                                    relay_custody.as_deref(),
                                    &node_id,
                                    &msg_id,
                                    &recipient,
                                );
                                let k5_purged =
                                    custody_hold.remove_matching_recipient(&msg_id, &recipient);
                                if relay_purged || k5_purged {
                                    tracing::info!(
                                        "MESH receipt: purged foreign custody {} after recipient cleanup",
                                        msg_id
                                    );
                                }
                            }
                        }
                        _ => tracing::trace!("MESH cleanup receipt: malformed envelope dropped"),
                    }
                } else if evt.topic.starts_with("p2pm2/msg/") {
                    // Legacy `ack|<messageId>` has no sender identity or signature.
                    // The default public MQTT brokers are configured without
                    // per-user credentials; any client able to publish to this
                    // topic can forge an ACK. Checking that the topic names us
                    // does not authenticate the publisher. An
                    // attacker could mark an outgoing row DELIVERED and cause its
                    // own relay copy to be released. Fail closed until a
                    // sender-authenticated ACK protocol is available. Keep the
                    // separate relay-envelope handling below unchanged.
                    if is_unauthenticated_legacy_mqtt_ack(&evt.payload) {
                        tracing::debug!("MQTT: unauthenticated legacy delivery ACK ignored");
                    } else if evt.payload.starts_with("relay|") {
                        // M3(a): relay-конверт. Gossip будет добавлен отдельным шагом
                        // после сборки и телефонного теста receipt-cleanup.
                        match crate::network::wire::parse(&evt.payload) {
                            Some(MeshEnvelope::Relay {
                                msg_id,
                                recipient,
                                origin,
                                chat_scope,
                                ttl_secs,
                                hop,
                                e2e_payload,
                            }) => {
                                if msg_id.is_empty() || recipient.is_empty() || origin.is_empty() {
                                    tracing::warn!("MESH relay: missing required metadata, dropped");
                                } else if recipient == node_id {
                                    // A queued EventBus event is NOT a committed Room row. Do not
                                    // send a receipt or tombstone here. The Android handler sends
                                    // its app ACK only after handling the event; that ACK now also
                                    // drives legacy mesh receipt/cleanup. A failed handler or lost
                                    // process can therefore receive the same ID again.
                                    match String::from_utf8(e2e_payload) {
                                        Ok(text) => match local_mesh_deliveries.admit(&msg_id, &origin, std::time::Instant::now()) {
                                            super::mesh_delivery::Admission::Dispatch => {
                                                events.emit(CoreEvent::MessageReceived {
                                                    message_id: msg_id,
                                                    chat_id: chat_scope,
                                                    sender_id: origin,
                                                    text,
                                                    timestamp: crate::storage::models::now_ms(),
                                                });
                                            }
                                            super::mesh_delivery::Admission::Suppress => {
                                                tracing::trace!("MESH relay: local duplicate burst suppressed");
                                            }
                                            super::mesh_delivery::Admission::ConflictingOrigin => {
                                                tracing::warn!("MESH relay: conflicting origin for local message, dropped");
                                            }
                                        },
                                        Err(_) => tracing::warn!("MESH relay: invalid UTF-8 payload, dropped"),
                                    }
                                } else if let Some(ref q) = relay_queue {
                                    // КРИТИЧНО: contains ОБЯЗАТЕЛЕН перед каждым enqueue.
                                    // Без этого self-receive MQTT создаёт бесконечную петлю/шторм.
                                    if q.contains(&msg_id) {
                                        remember_bounded_id(
                                            &mut seen_mesh_relay_ids,
                                            &mut seen_mesh_relay_order,
                                            &msg_id,
                                            MAX_SEEN_MESH_RELAY_IDS,
                                        );
                                        tracing::trace!("MESH relay: duplicate {} ignored", msg_id);
                                    } else if seen_mesh_relay_ids.contains(&msg_id) {
                                        tracing::info!(
                                            "MESH relay: previously seen {} ignored after cleanup",
                                            msg_id
                                        );
                                    } else if ttl_secs == 0 {
                                        tracing::warn!("MESH relay: {} has expired TTL, dropped", msg_id);
                                    } else {
                                        // Ограничиваем входной TTL текущим максимумом очереди:
                                        // это защищает от переполнения/слишком долгого хранения.
                                        let bounded_ttl_secs =
                                            ttl_secs.min(DEFAULT_RELAY_TTL.as_secs());
                                        let mut message = RelayMessage::with_ttl(
                                            msg_id.clone(),
                                            recipient.clone(),
                                            origin,
                                            chat_scope,
                                            e2e_payload,
                                            std::time::Duration::from_secs(bounded_ttl_secs),
                                        );
                                        let kind = crate::network::relay_queue::message_kind(&message.msg_id, &message.chat_scope, &message.e2e_payload);
                                        if kind.is_transient() && message.origin_sender != node_id {
                                            // Чужие мимолётные сигналы и файловые пакеты (`eph1-`,
                                            // `ppres-`, `apu-file1|`) ретрансляторами НЕ копим и не
                                            // рассылаем дальше через gossip: брокер уже доставляет
                                            // их адресату напрямую по подписке `p2pm2/#`, а чужое
                                            // удержание забивало RelayQueue тысячами кадров.
                                            remember_bounded_id(
                                                &mut seen_mesh_relay_ids,
                                                &mut seen_mesh_relay_order,
                                                &msg_id,
                                                MAX_SEEN_MESH_RELAY_IDS,
                                            );
                                        } else {
                                        let cap = match kind {
                                            crate::network::relay_queue::RelayPayloadKind::ServiceSignal => Some(crate::network::relay_queue::TRANSIENT_SIGNAL_TTL),
                                            crate::network::relay_queue::RelayPayloadKind::FilePacket => Some(crate::network::relay_queue::FILE_PACKET_TTL),
                                            _ => None,
                                        };
                                        if let Some(ttl) = cap { message.expires_at_ms = message.expires_at_ms.min(message.created_at_ms.saturating_add(crate::network::relay_queue::ttl_to_ms(ttl))); }
                                        message.hop_count = hop;

                                        match message.next_hop() {
                                            Some(next_hop_message) => {
                                                let stored_hop = next_hop_message.hop_count;
                                                // Владелец 2026-10-07: своя переписка и чужая
                                                // пересылка — разные запасы. Своё (origin — наш
                                                // узел: наше сообщение вернулось из меша) занимает
                                                // свой запас и не может быть отказано чужой
                                                // очередью. Сравниваем с `node_id` по копии внутри
                                                // сообщения: `origin` к этому месту уже перемещён в
                                                // RelayMessage выше.
                                                let is_own_origin = next_hop_message.origin_sender == node_id;
                                                // Tombstone ставим до enqueue attempt: переполненный
                                                // телефон не должен бесконечно разбирать один spam ID.
                                                remember_bounded_id(
                                                    &mut seen_mesh_relay_ids,
                                                    &mut seen_mesh_relay_order,
                                                    &msg_id,
                                                    MAX_SEEN_MESH_RELAY_IDS,
                                                );

                                                // M8-B/C: durable custody persist-ится ДО enqueue
                                                // (зашифрованным конвертом). Если store отклоняет
                                                // (tombstone/валидация/IO/at-rest) — в RAM не ставим:
                                                // custody не подтверждена durable.
                                                // Посредничество можно закрыть целиком
                                                // (`set_foreign_transit_allowed`): чужая
                                                // копия тогда не попадает ни на диск, ни в
                                                // очередь, то есть и пересылаться не будет.
                                                // Своё (origin — наш узел) идёт прежней
                                                // дорогой: доставка своей переписки не
                                                // зависит от того, работает ли телефон
                                                // посредником.
                                                let transit_allowed = is_own_origin
                                                    || foreign_transit_allowed
                                                        .load(std::sync::atomic::Ordering::Acquire);
                                                if !transit_allowed {
                                                    let seen = FOREIGN_TRANSIT_SKIPPED
                                                        .fetch_add(1, std::sync::atomic::Ordering::Relaxed)
                                                        + 1;
                                                    if crate::network::mqtt_overflow::should_log_bounded_counter(seen) {
                                                        tracing::info!(
                                                            "MESH transit: foreign custody paused, record not taken total={}",
                                                            seen
                                                        );
                                                    }
                                                }
                                                let durable_admitted = if !transit_allowed {
                                                    false
                                                } else {
                                                    match relay_custody.as_ref() {
                                                        Some(custody) => {
                                                            let now_durable =
                                                                crate::network::relay_queue::utc_now_ms();
                                                            if crate::network::relay_queue::message_kind(&next_hop_message.msg_id, &next_hop_message.chat_scope, &next_hop_message.e2e_payload).is_transient() {
                                                                true
                                                            } else if custody
                                                                .store
                                                                .has_tombstone(&next_hop_message.msg_id)
                                                                .unwrap_or(false)
                                                            {
                                                                tracing::info!(
                                                                    "MESH relay: {} already tombstoned, not stored",
                                                                    msg_id
                                                                );
                                                                false
                                                            } else {
                                                                // All NEW inbound copies use admission control:
                                                                // claimed origin alone cannot bypass a disk budget.
                                                                // Existing own IDs pass first-wins dedup; local
                                                                // outgoing sends retain their protected store path.
                                                                match custody.store.store_foreign_encrypted(&*custody.keys, &next_hop_message, now_durable) {
                                                                    Ok(_) => true,
                                                                    Err(e) => {
                                                                        tracing::warn!(
                                                                            "MESH relay: durable store failed for {}: {}",
                                                                            msg_id,
                                                                            e
                                                                        );
                                                                        false
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    None => true, // RAM-only режим: legacy поведение
                                                    }
                                                };

                                                if durable_admitted {
                                                    let (stored, coalesced_ids) = if is_own_origin {
                                                        match q.enqueue_own_returning_coalesced(next_hop_message) {
                                                            Ok((inserted, stale)) => (Ok(inserted), stale),
                                                            Err(e) => (Err(e), Vec::new()),
                                                        }
                                                    } else {
                                                        (q.enqueue(next_hop_message), Vec::new())
                                                    };
                                                    if !coalesced_ids.is_empty() {
                                                        if let Some(custody) = relay_custody.as_ref() {
                                                            for stale_id in &coalesced_ids {
                                                                let _ = custody.store.remove_encrypted(stale_id);
                                                            }
                                                        }
                                                    }
                                                    match stored {
                                                        Ok(true) => tracing::info!(
                                                            "MESH relay: stored {} for {} at hop {} ({})",
                                                            msg_id,
                                                            recipient,
                                                            stored_hop,
                                                            if is_own_origin { "своё" } else { "чужое" }
                                                        ),
                                                        Ok(false) => tracing::trace!(
                                                            "MESH relay: {} not stored (duplicate/hop limit)",
                                                            msg_id
                                                        ),
                                                        Err(e) => {
                                                            // Переполнение чужой очереди приходит пачкой
                                                            // (по кадру на запись), а причина у всех
                                                            // одна. В отчёте `сервер1` (2026-11-21)
                                                            // таких предупреждений было 6 подряд за
                                                            // 20 мс — и каждое со строкой на диск.
                                                            let refused = MESH_RELAY_REFUSED
                                                                .fetch_add(1, std::sync::atomic::Ordering::Relaxed)
                                                                + 1;
                                                            if crate::network::mqtt_overflow
                                                                ::should_log_bounded_counter(refused)
                                                            {
                                                                tracing::warn!(
                                                                    "MESH relay: failed to store {}: {} (всего отказов {})",
                                                                    msg_id,
                                                                    e,
                                                                    refused
                                                                );
                                                            }
                                                            // Диск и RAM — одна и та же custody, и
                                                            // раньше они расходились. Копия для
                                                            // чужого получателя писалась на диск
                                                            // ДО решения RAM-очереди, поэтому её
                                                            // отказ (предел на получателя либо
                                                            // общий) оставлял запись в складе
                                                            // навсегда: снять её мог только
                                                            // абсолютный TTL через неделю. За
                                                            // неделю такие записи набирались
                                                            // десятками тысяч — в отчёте с
                                                            // телефона 17099 записей при 9
                                                            // получателях, хотя RAM-очередь
                                                            // держала 3621 и новых копий никто
                                                            // не ждал. Склад рос без предела,
                                                            // а каждая запись ещё и расшифровывалась
                                                            // на старте.
                                                            // Своё так не чистится: отказ своего
                                                            // запаса означает «место переписки
                                                            // занято», и durable-копия остаётся
                                                            // единственной (владелец 2026-10-07:
                                                            // «своя переписка идёт первой»).
                                                            if !is_own_origin {
                                                                if let Some(custody) =
                                                                    relay_custody.as_ref()
                                                                {
                                                                    match custody.store.remove_encrypted(&msg_id) {
                                                                        Ok(true) => tracing::info!(
                                                                            "MESH relay: released the durable copy of {} the RAM queue refused",
                                                                            msg_id
                                                                        ),
                                                                        Ok(false) => {}
                                                                        Err(error) => tracing::warn!(
                                                                            "MESH relay: durable release failed for {}: {}",
                                                                            msg_id,
                                                                            error
                                                                        ),
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                            None => tracing::warn!(
                                                "MESH relay: {} reached hop limit, dropped",
                                                msg_id
                                            ),
                                        }
                                        }
                                    }
                                } else {
                                    tracing::warn!("MESH relay: queue unavailable, dropped {}", msg_id);
                                }
                            }
                            _ => tracing::warn!("MESH relay: malformed envelope dropped"),
                        }
                    } else if evt.payload.starts_with("receipt|") {
                        // N-1 recipients may emit this before the event reaches
                        // Room. Never mark delivered or remove any relay copy on
                        // this legacy signal. Clear only our exact retained
                        // topic to avoid permanent broker litter; retries wait
                        // for the independent app ACK.
                        match crate::network::wire::parse(&evt.payload) {
                            Some(MeshEnvelope::Receipt { msg_id, recipient, .. }) => {
                                if !msg_id.is_empty() && !recipient.is_empty()
                                    && transport.is_own_mesh_receipt_topic(&evt.topic, &msg_id)
                                {
                                    if let Err(error) = transport.clear_own_mesh_receipt(&msg_id).await {
                                        tracing::warn!("MESH receipt: retained topic cleanup failed: {}", error);
                                    }
                                }
                            }
                            _ => tracing::warn!("MESH receipt: malformed envelope dropped"),
                        }
                    } else if evt.payload == "gsumm" || evt.payload.starts_with("gsumm|") {
                        // M3(c.1): все MQTT-узлы видят topic из-за p2pm2/#, но summary
                        // принимает только peer, которому адресован p2pm2/msg/<node_id>.
                        let topic_target = evt
                            .topic
                            .strip_prefix("p2pm2/msg/")
                            .unwrap_or("");
                        if topic_target == node_id {
                            if evt.payload.len() > MAX_MESH_SUMMARY_BYTES {
                                tracing::warn!(
                                    "MESH gossip: incoming summary is {} bytes (limit {}), dropped",
                                    evt.payload.len(),
                                    MAX_MESH_SUMMARY_BYTES
                                );
                            } else {
                                match crate::network::wire::parse(&evt.payload) {
                                    Some(MeshEnvelope::GossipSummary { items }) => {
                                        if items.len() > MAX_MESH_SUMMARY_ITEMS {
                                            tracing::warn!(
                                                "MESH gossip: incoming summary has {} items (limit {}), dropped",
                                                items.len(),
                                                MAX_MESH_SUMMARY_ITEMS
                                            );
                                        } else {
                                            tracing::info!(
                                                "MESH gossip: received summary with {} items",
                                                items.len()
                                            );

                                            // M3(c.2): peer прислал свою сводку. Отправляем
                                            // только то, чего в ней нет, с medium-mode budgets.
                                            if let Some(ref q) = relay_queue {
                                                let expired = q.cleanup_expired();
                                                if expired > 0 {
                                                    tracing::info!(
                                                        "MESH gossip: removed {} expired relay(s)",
                                                        expired
                                                    );
                                                }

                                                // M8-B/C: durable-слой тоже чистим по абсолютному
                                                // expiry (без доставки в UI); истёкший карантин
                                                // тоже удаляется.
                                                if let Some(ref custody) = relay_custody {
                                                    let now_durable =
                                                        crate::network::relay_queue::utc_now_ms();
                                                    match custody.store.purge_expired_encrypted(now_durable) {
                                                        Ok((0, 0)) => {}
                                                        Ok((purged, purged_quarantine)) => tracing::info!(
                                                            "MESH gossip: purged {} expired durable relay(s) (+{} quarantined)",
                                                            purged,
                                                            purged_quarantine
                                                        ),
                                                        Err(e) => tracing::warn!(
                                                            "MESH gossip: durable purge failed: {}",
                                                            e
                                                        ),
                                                    }
                                                }

                                                let (candidates, total_missing) = q
                                                    .gossip_candidates(
                                                        &items,
                                                        mesh_relay_cursor,
                                                        MAX_MESH_RELAY_CANDIDATES_PER_ROUND,
                                                    );

                                                if total_missing > 0 {
                                                    if mesh_relay_window_started
                                                        .elapsed()
                                                        .as_secs()
                                                        >= MESH_RELAY_WINDOW_SECS
                                                    {
                                                        mesh_relay_window_started =
                                                            std::time::Instant::now();
                                                        mesh_relays_sent_in_window = 0;
                                                        mesh_relay_bytes_sent_in_window = 0;
                                                    }

                                                    let mut examined = 0usize;
                                                    let mut sent = 0usize;
                                                    let mut sent_bytes = 0usize;

                                                    for message in &candidates {
                                                        if sent >= MAX_MESH_RELAYS_PER_ROUND
                                                            || mesh_relays_sent_in_window
                                                                >= MAX_MESH_RELAYS_PER_WINDOW
                                                        {
                                                            break;
                                                        }

                                                        examined += 1;

                                                        let ttl_secs = message
                                                            .remaining_ttl_secs();
                                                        if ttl_secs == 0
                                                            || message.hops_exceeded()
                                                        {
                                                            continue;
                                                        }

                                                        // Повтор ОДНОЙ и той же
                                                        // копии — по лестнице пауз
                                                        // `mesh_republish_delay_secs`:
                                                        // первый кадр свободен,
                                                        // дальше 30 мин → 1 ч →
                                                        // 2 ч → 6 ч. Копия на
                                                        // проводе видна всем
                                                        // подписчикам темы сразу —
                                                        // перепубликация каждому
                                                        // пиру без копии и была
                                                        // умножением.
                                                        if let Some((last_at, attempts)) =
                                                            mesh_republish_state.get(&message.msg_id).copied()
                                                        {
                                                            if last_at.elapsed().as_secs()
                                                                < super::mqtt_cadence::mesh_republish_delay_secs(attempts)
                                                            {
                                                                continue;
                                                            }
                                                        }

                                                        let relay =
                                                            crate::network::wire::build_relay(
                                                                &message.msg_id,
                                                                &message.recipient,
                                                                &message.origin_sender,
                                                                &message.chat_scope,
                                                                ttl_secs,
                                                                message.hop_count,
                                                                &message.e2e_payload,
                                                            );
                                                        let relay_bytes = relay.len();
                                                        if relay_bytes
                                                            > MAX_MESH_RELAY_ENVELOPE_BYTES
                                                        {
                                                            tracing::warn!(
                                                                "MESH gossip: relay {} is {} bytes (limit {}), skipped",
                                                                message.msg_id,
                                                                relay_bytes,
                                                                MAX_MESH_RELAY_ENVELOPE_BYTES
                                                            );
                                                            continue;
                                                        }
                                                        if sent_bytes.saturating_add(relay_bytes)
                                                            > MAX_MESH_RELAY_BYTES_PER_ROUND
                                                            || mesh_relay_bytes_sent_in_window
                                                                .saturating_add(relay_bytes)
                                                                > MAX_MESH_RELAY_BYTES_PER_WINDOW
                                                        {
                                                            break;
                                                        }

                                                        // Учёт попытки ДО
                                                        // отправки: и удачная, и
                                                        // провальная попытка
                                                        // продвигает паузу —
                                                        // стоящий канал не
                                                        // штурмуется кругами.
                                                        if mesh_republish_state.len() >= 8_192 {
                                                            mesh_republish_state.clear();
                                                        }
                                                        let push_state = mesh_republish_state
                                                            .entry(message.msg_id.clone())
                                                            .or_insert((std::time::Instant::now(), 0));
                                                        push_state.0 = std::time::Instant::now();
                                                        push_state.1 = push_state.1.saturating_add(1);
                                                        // Чужая пересылка —
                                                        // служебный поток: QoS0
                                                        // без ожидания, чтобы
                                                        // раздача копий не
                                                        // закрывала ворота
                                                        // личным сообщениям.
                                                        match transport
                                                            .send_mesh_relay_bulk(
                                                                &message.recipient,
                                                                &relay,
                                                            )
                                                            .await
                                                        {
                                                            Ok(_) => {
                                                                sent += 1;
                                                                sent_bytes += relay_bytes;
                                                                mesh_relays_sent_in_window += 1;
                                                                mesh_relay_bytes_sent_in_window +=
                                                                    relay_bytes;
                                                                tracing::trace!(
                                                                    "MESH gossip: resent {} for {}",
                                                                    message.msg_id,
                                                                    message.recipient
                                                                );
                                                            }
                                                            Err(e) => tracing::warn!(
                                                                "MESH gossip: failed to resend {}: {}",
                                                                message.msg_id,
                                                                e
                                                            ),
                                                        }
                                                    }

                                                    if examined > 0 {
                                                        mesh_relay_cursor = mesh_relay_cursor
                                                            .wrapping_add(examined)
                                                            % total_missing;
                                                    }
                                                    if sent > 0 {
                                                        tracing::info!(
                                                            "MESH gossip: resent {} relay(s), {} bytes ({} missing)",
                                                            sent,
                                                            sent_bytes,
                                                            total_missing
                                                        );
                                                    } else {
                                                        tracing::trace!(
                                                            "MESH gossip: no relay sent ({} missing, budget/limits)",
                                                            total_missing
                                                        );
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    _ => tracing::warn!(
                                        "MESH gossip: malformed summary dropped"
                                    ),
                                }
                            }
                        }
                    } else if evt.payload.starts_with(
                        crate::network::identity_exchange::IDENTITY_RESPONSE_TAG,
                    ) {
                        // Ответ на брокерный запрос identity (владелец 2026-11-19).
                        // Под VPN STUN/прямые пути мертвы, и подписанная identity
                        // раньше не доходила никаким путём: помощная доставка
                        // отвечала `route_unavailable reason=recipient_identity`.
                        // Кадр принимаем только из СВОЕЙ темы и только если
                        // подпись настоящая; тело сообщения и так запечатано
                        // end-to-end выше по стеку, поэтому identity здесь не
                        // секрет, а адрес доставки.
                        let addressed_to_us =
                            evt.topic.trim_start_matches("p2pm2/msg/") == node_id;
                        if addressed_to_us {
                            if let Some((nonce, identity)) =
                                crate::network::identity_exchange::parse_response(&evt.payload)
                            {
                                let now = crate::storage::models::now_ms();
                                let peer = identity.claims.node_id.clone();
                                if peer == node_id {
                                    // Своя же identity, отражённая брокером.
                                } else if !directory.identity_reply_expected(&peer, &nonce, now) {
                                    // Ответ не на наш свежий запрос: возможно,
                                    // это старая копия или чужая инъекция.
                                    // Молча отбрасываем — метка ожидания живёт
                                    // своим сроком.
                                    tracing::info!(
                                        "IDENTITY: broker response for {} ignored (unexpected nonce)",
                                        peer
                                    );
                                } else {
                                    let accepted = directory.accept_identity_hint(&identity, now);
                                    if accepted {
                                        directory.note_identity_answered(&peer);
                                        tracing::info!(
                                            "IDENTITY: broker response accepted for {} (helper route ready)",
                                            peer
                                        );
                                    } else {
                                        tracing::info!(
                                            "IDENTITY: broker response rejected for {}",
                                            peer
                                        );
                                    }
                                }
                            }
                        }
                    } else if evt.payload.starts_with(
                        crate::network::identity_exchange::IDENTITY_REQUEST_TAG,
                    ) {
                        // Просят НАШУ identity. Отвечаем своей же подписью —
                        // той, что и так раздаём прямым соседям.
                        //
                        // Просьба публикуется в тему ТОГО, у кого просят
                        // (`send_mesh_relay_bulk(собеседник, ask)`, см.
                        // `queue_identity_broker_request`): значит «просят нас»
                        // — это когда тема наша. Раньше условие стояло
                        // обратным (`requester != node_id`), и получалось
                        // наоборот: на адресную просьбу в нашей теме мы молчали,
                        // зато на чужие просьбы в чужих темах отвечали своей
                        // подписью всем подряд. При подписке `p2pm2/#` такую
                        // просьбу слышал КАЖДЫЙ телефон сети, и каждый слал
                        // ответ — одна просьба превращалась в N больших кадров
                        // (владелец 2026-12-25: «не остались ли места, где
                        // зацикливаются запросы или идут лишним… ест запросы
                        // впустую»).
                        if crate::network::identity_exchange::request_addressed_to_us(
                            &evt.topic, &node_id,
                        ) {
                            if let Some((asker, nonce)) =
                                crate::network::identity_exchange::parse_request(&evt.payload)
                            {
                                // Себе не отвечаем: это наша же просьба,
                                // вернувшаяся из брокера.
                                if asker != node_id {
                                    if let Some(signing) =
                                        crate::crypto::signing_identity::installed_signing_identity()
                                            .filter(|i| Some(i.legacy_routing_node_id()) == Some(node_id.as_str()))
                                    {
                                        let now = crate::storage::models::now_ms();
                                        if let Some(signed) =
                                            crate::network::peer_assistance::HelperIdentity::create(&signing, now)
                                        {
                                            if let Some(reply) =
                                                crate::network::identity_exchange::response_payload(&nonce, &signed)
                                            {
                                                // Ответ уходит в тему ПРОСЯЩЕГО: он назвал себя
                                                // в кадре, а подделать нашу подпись чужим именем
                                                // нельзя — в ответе едет настоящая HelperIdentity.
                                                // Не retained: разовый ответ, а не объявление.
                                                // Служебный кадр: QoS0 без ожидания.
                                                match transport.send_mesh_relay_bulk(&asker, &reply).await {
                                                    Ok(()) => tracing::info!(
                                                        "IDENTITY: broker response sent to {}",
                                                        asker
                                                    ),
                                                    Err(error) => tracing::warn!(
                                                        "IDENTITY: broker response to {} failed: {}",
                                                        asker,
                                                        error
                                                    ),
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else if evt.payload.starts_with(
                        crate::network::presence_scope::DIRECT_PRESENCE_PREFIX,
                    ) {
                        // Адрес в конверте (владелец, 2026-09-19): отправитель,
                        // у которого не вышел прямой путь, прикладывает к
                        // сообщению личный presence со своим свежим адресом.
                        // Записываем адрес сразу - ответ уходит без поиска.
                        // Старые сборки такой кадр молча пропускают (не
                        // четыре поля с pk_ первым), N-1 не страдает.
                        if let Some(presence) =
                            crate::network::presence_scope::parse_direct_presence(&evt.payload)
                        {
                            if evt.topic.trim_start_matches("p2pm2/msg/") == node_id
                                && presence.node_id != node_id
                                && presence.version.saturating_add(crate::config::defaults::PRESENCE_VERSION_TOLERANCE)
                                    > crate::config::defaults::PRESENCE_VERSION
                            {
                                let outcome = presence_observation::observe(
                                    &events, &network, &peer_addrs, &address_book,
                                    PresenceObservation {
                                        peer_id: &presence.node_id, display_name: &presence.display_name,
                                        addr: presence.addr, sent_at_ms: presence.sent_at_ms, is_local: false,
                                    },
                                    crate::storage::models::now_ms(), presence_scope.is_own(&presence.node_id),
                                );
                                if outcome == PresenceOutcome::Live {
                                    tracing::info!("PRESENCE K4-MQTT: fresh personal presence from {}", presence.node_id);
                                }
                            }
                        }
                    } else {
                        // Формат тела: senderId|messageId|chatId|text - ровно то,
                        // что строит отправитель (см. send_message/legacy_payload).
                        //
                        // Раньше здесь ждали ПЯТОЕ поле recipientId, которого никто
                        // никогда не слал. Из-за splitn(5) четвёртым полем
                        // становился кусок самого текста: у HELLO это был
                        // "apu-file-hello1", у запечатанного конверта - "APUSEAL1".
                        // Сравнение с node_id проваливалось, и сообщение молча
                        // отбрасывалось. Прямой путь по Wi-Fi разбирает splitn(4)
                        // и потому работал - отсюда "по Wi-Fi есть, через интернет нет".
                        //
                        // Кому адресовано, берём из темы p2pm2/msg/<получатель>:
                        // подписка идёт на p2pm2/#, то есть чужие сообщения тоже
                        // приходят, и проверка адресата обязательна.
                        let recipient_id = evt.topic.trim_start_matches("p2pm2/msg/");
                        let parts: Vec<&str> = evt.payload.splitn(4, '|').collect();
                        // Same-account devices intentionally share the routing node id. Pairing
                        // packets therefore must be handled before the ordinary self-message
                        // suppression; the Rust pairing MAC/AEAD still authenticates the exact
                        // target device and rejects spoofed APUPAIR payloads.
                        if parts.len() == 4
                            && parts[0].starts_with("pk_")
                            && parts[2] == "pairing"
                            && parts[3].starts_with("APUPAIR:")
                            && recipient_id == node_id
                        {
                            tracing::info!("PAIRING payload received via MQTT");
                            events.emit(CoreEvent::MessageReceived {
                                message_id: parts[1].to_string(),
                                chat_id: "pairing".to_string(),
                                sender_id: parts[0].to_string(),
                                text: parts[3].to_string(),
                                timestamp: crate::storage::models::now_ms(),
                            });
                            tracing::info!("PAIRING payload emitted to EventBus");
                        } else if parts.len() == 4 && parts[0] != node_id && parts[0].starts_with("pk_") {  // Skip own messages
                            let sender_id = parts[0];
                            let message_id = parts[1];
                            let chat_id = parts[2];
                            let text = parts[3];

                            // Получаем и показываем только адресованные этому телефону сообщения.
                            if recipient_id == node_id {
                                let msg_seen = MQTT_MSG_IN_LOGGED
                                    .fetch_add(1, std::sync::atomic::Ordering::Relaxed)
                                    + 1;
                                let log_msg =
                                    crate::network::mqtt_overflow::should_log_bounded_counter(msg_seen);
                                if log_msg {
                                    tracing::info!(
                                        "MQTT: message from {} to me total={}",
                                        sender_id,
                                        msg_seen
                                    );
                                }
                                // K4-1: тот, кто нам пишет, - «свой»: дальше
                                // presence ему уйдёт лично, а не через общий
                                // топик (в маленькой сети это ничего не меняет).
                                presence_scope.add_own(sender_id, Some(node_id.as_str()));
                                let ts = std::time::SystemTime::now()
                                    .duration_since(std::time::UNIX_EPOCH)
                                    .unwrap_or_default()
                                    .as_millis() as i64;
                                events.emit(CoreEvent::MessageReceived {
                                    message_id: message_id.to_string(),
                                    chat_id: chat_id.to_string(),
                                    sender_id: sender_id.to_string(),
                                    text: text.to_string(),
                                    timestamp: ts,
                                });
                                // Публикация в нашу тему приходит прямо сейчас,
                                // а не из чужой пересылки: отправитель жив.
                                // Раньше here ставилась только «своим», и друг,
                                // написавший через брокер, выглядел «не в сети»
                                // (владелец 2026-11-17).
                                presence_observation::note_live_sender(&events, &network, sender_id, "", ts);
                                // Он точно жив и слушает брокера — самый надёжный
                                // момент, чтобы попросить его подписанную identity.
                                // Без неё наш ответ ему уйдёт только прямым путём,
                                // которого под VPN нет.
                                if let Some(ask) = Self::identity_request_due(
                                    directory.as_ref(), &node_id, sender_id, ts,
                                ) {
                                    // Разовый кадр, а не объявление: retained не нужен.
                                    // Служебный кадр: QoS0 без ожидания.
                                    match transport.send_mesh_relay_bulk(sender_id, &ask).await {
                                        Ok(()) => tracing::info!(
                                            "IDENTITY: broker request sent to {}",
                                            sender_id
                                        ),
                                        Err(error) => tracing::warn!(
                                            "IDENTITY: broker request to {} failed: {}",
                                            sender_id, error
                                        ),
                                    }
                                }
                                if log_msg {
                                    tracing::info!("MQTT: MessageReceived EMITTED to EventBus");
                                }
                            }
                        }
                    }
                }
            }
            if cadence.take_presence(std::time::Instant::now()) {

                // Релейная очередь: убираем просроченное не только на чужой
                // сводке (gossip), но и по минутному таймеру. Иначе истёкшие
                // записи продолжали занимать лимит получателя (500) и место в
                // общей очереди: получателю переставали приниматься новые
                // сообщения («relay-очередь получателя переполнена»), хотя в
                // очереди лежал уже никому не нужный хлам с истёкшим TTL.
                if let Some(ref q) = relay_queue {
                    let expired = q.cleanup_expired();
                    if expired > 0 {
                        tracing::info!(
                            "MESH queue: removed {} expired relay(s) on the minute tick, {} left",
                            expired,
                            q.total_count()
                        );
                    }
                    // Владелец 2026-10-07: «нужно разделить свои и чужие». Одно
                    // общее число ничего не говорило о своей переписке — теперь
                    // это видно и в журнале процесса, и в отчёте «Логи».
                    let stats = q.stats();
                    if stats.total > 0 || stats.own_capacity_evictions > 0 {
                        // владелец 2026-10-15: «своих=1000» само по себе не
                        // отвечает, СТОИТ очередь или течёт. Печатаем предел
                        // своего резерва (видно «предел достигнут») и возраст
                        // старейшей своей переписки: свежий хвост минут против
                        // застрявшего хвоста суток — разные диагнозы.
                        // Владелец 2026-11-17: «кто первый, кто потом». Одного
                        // числа «своих» мало: надо видеть, сколько из них —
                        // пробуждение, личное, тревога и прочее.
                        let classes = q.counts_by_class();
                        let class_text: String = classes
                            .iter()
                            .filter(|(_, count)| *count > 0)
                            .map(|(class, count)| format!("{} {}", class.as_str(), count))
                            .collect::<Vec<_>>()
                            .join(", ");
                        match stats.own_oldest_age_ms {
                            Some(age_ms) => tracing::info!(
                                "Relay-очередь: своих={} сигналов={} чужих={} всего={} получателей={} снято-по-ACK={} склеено={} вытеснено-своих={} предел-своих={} старейшее-своё={} по-важности=[{}] отброшено-своих={} отброшено-чужих={}",
                                stats.own,
                                stats.own_transients,
                                stats.foreign,
                                stats.total,
                                stats.recipients,
                                q.delivered_removed(),
                                q.own_coalesced(),
                                stats.own_capacity_evictions,
                                stats.own_limit,
                                age_ms / 1000,
                                class_text,
                                stats.dropped_full_own,
                                stats.dropped_full_foreign
                            ),
                            None => tracing::info!(
                                "Relay-очередь: своих={} сигналов={} чужих={} всего={} получателей={} снято-по-ACK={} склеено={} вытеснено-своих={} предел-своих={} старейшее-своё=нет по-важности=[{}] отброшено-своих={} отброшено-чужих={}",
                                stats.own,
                                stats.own_transients,
                                stats.foreign,
                                stats.total,
                                stats.recipients,
                                q.delivered_removed(),
                                q.own_coalesced(),
                                stats.own_capacity_evictions,
                                stats.own_limit,
                                class_text,
                                stats.dropped_full_own,
                                stats.dropped_full_foreign
                            ),
                        }
                    }
                }

                // Уборка мёртвых узлов. Presence приходит раз в минуту;
                // всё, о чём не слышали PEER_STALE_SECS, считаем исчезнувшим.
                // Без этого список рос копиями одной и той же трубки (каждая
                // переустановка = новый node_id) и мешал выбирать живого
                // получателя для файлов.
                let stale_cutoff = std::time::Duration::from_secs(PEER_STALE_SECS);
                let hearsay_cutoff = std::time::Duration::from_secs(HEARSAY_STALE_SECS);
                let before = known_peers.len();
                // Кого подтвердили лично - живёт полный срок. О ком знаем
                // только с чужих слов - вылетает быстрее: такие записи и есть
                // главный источник мусора в списке. Понадобится - узел сам
                // объявится, когда снова окажется в сети.
                known_peers.retain(|_, (_, seen_at, confirmed)| {
                    let limit = if *confirmed { stale_cutoff } else { hearsay_cutoff };
                    seen_at.elapsed() < limit
                });
                let removed = before.saturating_sub(known_peers.len());

                // Общий список чистим по возрасту записи, а не по списку из
                // MQTT: соседей по Wi-Fi добавляет mDNS, и они бы вылетали на
                // каждом круге уборки.
                let dropped_from_network =
                    network.drop_peers_older_than((PEER_STALE_SECS * 1000) as i64);
                if removed > 0 || dropped_from_network > 0 {
                    tracing::info!(
                        "PEERS: dropped {} stale presence entries (network list -{}), {} alive",
                        removed,
                        dropped_from_network,
                        known_peers.len()
                    );
                    let alive: std::collections::HashSet<&str> =
                        known_peers.keys().map(|k| k.as_str()).collect();
                    let mut addrs = peer_addrs.lock().unwrap();
                    addrs.retain(|key, _| {
                        let base = key.strip_suffix("_public").unwrap_or(key.as_str());
                        // Адреса из mDNS не трогаем: их владельцы могут не
                        // присылать presence, оставаясь достижимыми по Wi-Fi.
                        alive.contains(base) || presence_scope.is_own(base) || !seen_via_presence.contains(base)
                    });
                    // Keep contact routes as candidates for reconnection, but
                    // discard tracking for expired strangers to bound growth.
                    seen_via_presence.retain(|id| alive.contains(id.as_str()) || presence_scope.is_own(id));
                }
                // Адрес перечитываем каждый раз. Раньше он брался один раз при
                // старте - через 3 секунды после запуска, когда STUN обычно ещё
                // не ответил. Телефон навсегда объявлял себя без адреса, и
                // остальные не могли к нему подключиться напрямую.
                let current_addr = {
                    let pa = public_addr.lock().unwrap();
                    pa.map(|a| a.to_string())
                };
                let current_is_relay = current_addr.is_some();

                // K4-1: в большой сети объявление в общий топик перестаёт быть
                // ежеминутным и становится редким маяком. Он остаётся retained,
                // поэтому новый узел, подписавшись, сразу получает последний
                // адрес - дожидаться конца окна не нужно. В маленькой сети
                // (режим Broadcast) поведение прежнее, до K4.
                let presence_mode = PresenceMode::for_peers(known_peers.len());
                let now_ms = crate::storage::models::now_ms();
                // Своё объявление «свежее», если оно вернулось из брокера не
                // позже срока протухания. В режиме маяка срок другой: между
                // объявлениями проходит BEACON_INTERVAL_MS, и старый порог
                // (три пропуска по минуте) давал бы вечное предупреждение.
                let self_presence_fresh = match self_presence_seen_at {
                    Some(seen_at) => {
                        seen_at.elapsed().as_secs() <= PEER_STALE_SECS
                            || (presence_mode == PresenceMode::Scoped
                                && seen_at.elapsed().as_millis() as i64
                                    <= BEACON_INTERVAL_MS + 60_000)
                    }
                    None => false,
                };
                let publish_shared = match presence_mode {
                    PresenceMode::Broadcast => true,
                    // Маяк по расписанию; если нас в общем списке нет вовсе -
                    // публикуем сразу, не дожидаясь конца окна.
                    PresenceMode::Scoped => {
                        presence_scope.beacon_due(now_ms) || !self_presence_fresh
                    }
                };
                if publish_shared {
                    // Отметку маяка ставим ТОЛЬКО после успешной публикации.
                    // Владелец 2026-11-18 (CUBOT KINGKONG 9): «сейчас в сети:
                    // 0 из 0» при живом брокере и восьми известных соседях, а
                    // в журнале каждую минуту — «presence publish request
                    // channel timed out». Отметка стояла ДО отправки, поэтому
                    // таймаут съедал целый интервал: следующий маяк ждал 10
                    // минут, тогда как окно «в сети» у соседей — 200 с. Нас
                    // просто не было в общем списке, и всех снимало молчанием.
                    let published = match transport
                        .publish_presence(&display_name, current_addr.as_deref(), current_is_relay)
                        .await
                    {
                        Ok(()) => {
                            super::outgoing_activity::POWER_COUNTERS
                                .mqtt_presence_publishes
                                .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                            true
                        }
                        Err(e) => {
                            tracing::warn!("MQTT: periodic presence request failed: {}", e);
                            false
                        }
                    };
                    if published && presence_mode == PresenceMode::Scoped {
                        presence_scope.mark_beacon(now_ms);
                    }
                    if presence_mode == PresenceMode::Scoped {
                        if published {
                            tracing::info!(
                                "PRESENCE K4: shared beacon published (scoped mode, {} known peer(s), own={}, next in {} min)",
                                known_peers.len(),
                                presence_scope.own_len(),
                                BEACON_INTERVAL_MS / 60_000
                            );
                        } else {
                            // Не врём в журнале: провал виден как провал, и
                            // повторим на следующем минутном тике.
                            tracing::warn!(
                                "PRESENCE K4: shared beacon NOT published, retrying on the next minute tick"
                            );
                        }
                    }
                }
                // Себя в общем списке тоже отмечаем. Если наше объявление не
                // возвращается из брокера дольше срока протухания, значит нас
                // для сети нет - пишем в лог, чтобы это было видно в отчёте.
                if self_presence_fresh {
                    tracing::info!(
                        "PRESENCE: self is listed online, addr {}",
                        current_addr.as_deref().unwrap_or("unknown")
                    );
                } else {
                    tracing::warn!(
                        "PRESENCE: self is missing from the shared list, re-announcing"
                    );
                }
                tracing::info!(
                    "{}",
                    super::outgoing_activity::POWER_COUNTERS
                        .summary_line(outgoing_activity.is_active(now_ms))
                );
                // === GOSSIP: broadcast known peers to the network ===
                // В покое слухи о третьих лицах в общий эфир не рассылаем:
                // только в окне исходящей отправки.
                if !outgoing_activity.is_active(now_ms)
                    || !cadence.take_gossip(std::time::Instant::now())
                {
                    continue;
                }
                if !known_peers.is_empty() {
                    let ts = std::time::SystemTime::now()
                        .duration_since(std::time::UNIX_EPOCH)
                        .unwrap_or_default()
                        .as_millis();
                    let prefix = &node_id[..std::cmp::min(8, node_id.len())];
                    let msg_uuid = format!("{}-{}", ts, prefix);
                    let mut gossip_parts: Vec<String> = vec![
                        "gossip".to_string(),
                        node_id.clone(),
                        // Версию приписываем к идентификатору пакета: старые
                        // сборки читают его как непрозрачную строку, а новые
                        // видят, насколько свеж источник списка.
                        format!(
                            "{}v{}",
                            msg_uuid,
                            crate::config::defaults::PRESENCE_VERSION
                        ),
                    ];
                    // Пересказываем ТОЛЬКО тех, кого подтвердили лично. Иначе
                    // список ходит по кругу: телефон A узнаёт призрака от B,
                    // у B запись протухает и он узнаёт её обратно от A. Именно
                    // так число «подключённых» гуляло между телефонами.
                    let mut count = 0usize;
                    for (pid, (pname, _, confirmed)) in known_peers.iter() {
                        if !*confirmed { continue; }
                        if count >= 30 { break; }
                        gossip_parts.push(pid.clone());
                        gossip_parts.push(pname.clone());
                        count += 1;
                    }
                    if count == 0 { continue; }
                    let gossip_payload = gossip_parts.join("|");
                    match transport.publish_gossip(&gossip_payload).await {
                        Ok(_) => {
                            super::outgoing_activity::POWER_COUNTERS
                                .mqtt_gossip_publishes
                                .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                            tracing::info!("Gossip: broadcasted {} known peers", count)
                        }
                        Err(e) => tracing::info!("Gossip: broadcast failed: {}", e),
                    }
                }
            }
        }
    }
    /// Both a direct signed reflector and (only in fallback) STUN can teach
    /// us our OWN routable candidate. Send just the owner's signed lease;
    /// peers must still probe it before calling the owner reachable.
    fn note_own_public_endpoint(
        addr: SocketAddr, source: &str,
        public_addr: &Arc<Mutex<Option<SocketAddr>>>,
        public_addr_alt: &Arc<Mutex<Option<SocketAddr>>>,
        addr_changed_flag: &Arc<std::sync::atomic::AtomicBool>,
        gossip: Option<&OwnAddressGossip>,
    ) {
        if !is_public_endpoint(addr) { return; }
        let addr = crate::network::dual_stack::canonical(addr);
        let changed = {
            let mut primary = public_addr.lock().unwrap();
            let mut alt = public_addr_alt.lock().unwrap();
            let previous = *primary;
            let mut changed = false;
            if addr.is_ipv6() {
                if previous.map(|p| p.is_ipv6()).unwrap_or(false) {
                    // IPv6-путь уже главный: обновляем его.
                    if previous != Some(addr) { *primary = Some(addr); changed = true; }
                } else {
                    // Раньше главным был IPv4 (или адреса не было): IPv4
                    // переезжает в запасной слот, IPv6 становится главным.
                    if let Some(previous) = previous.filter(|p| p.is_ipv4() && *p != addr) {
                        *alt = Some(previous);
                    }
                    if previous != Some(addr) { *primary = Some(addr); changed = true; }
                }
            } else if previous.map(|p| p.is_ipv4()).unwrap_or(true) {
                if previous != Some(addr) { *primary = Some(addr); changed = true; }
            } else if *alt != Some(addr) {
                // Главный адрес — IPv6: IPv4-отражение живёт в запасном слоте.
                *alt = Some(addr); changed = true;
            }
            changed
        };
        if !changed { return; }
        crate::engine::outgoing_activity::POWER_COUNTERS
            .public_addr_changes
            .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        addr_changed_flag.store(true, std::sync::atomic::Ordering::Relaxed);
        tracing::info!("{}: my external address changed = {} — personal presence to own", source, addr);
        if let Some(gossip) = gossip {
            let now = crate::storage::models::now_ms();
            gossip.directory.prioritize_own_address(now);
            let mut offered = 0;
            for helper in gossip.directory.helpers(now).into_iter()
                .filter(|peer| is_public_endpoint(peer.endpoint)) {
                if offered >= MAX_PARALLEL_EXCHANGES { break; }
                if let Some(request) = gossip.directory.probe(
                    &gossip.identity, Some(addr), &helper.identity.claims.node_id, helper.endpoint, now,
                ) {
                    offered += 1;
                    Self::spawn_exchange_send(
                        gossip.transport.clone(), Arc::clone(&gossip.identity),
                        Arc::clone(&gossip.directory), Arc::clone(&gossip.book), request,
                    );
                }
            }
            if offered > 0 {
                tracing::info!("PEX: fresh signed own candidate offered to {} neighbours", offered);
            }
        }
    }

    async fn run_stun_discovery(
        public_addr: Arc<Mutex<Option<SocketAddr>>>,
        public_addr_alt: Arc<Mutex<Option<SocketAddr>>>,
        addr_changed_flag: Arc<std::sync::atomic::AtomicBool>,
        mut side: Option<crate::network::quic_client::UdpSideChannel>,
        gossip: Option<OwnAddressGossip>,
        policy: Arc<SwarmFirstPolicy>,
        outgoing_activity: Arc<super::outgoing_activity::OutgoingActivityGate>,
    ) {
        use crate::network::direct_transport::stun_via_side_channel;
        use crate::network::ice::{StunClient, DEFAULT_STUN_SERVERS, STUN_TIMEOUT};

        // Запрос уходит с общего QUIC-сокета (порт 7777), поэтому отражённый
        // адрес — тот, на котором мы реально слушаем. В покое не шлём STUN
        // каждую минуту (экономим радио и батарею): опрашиваем при старте,
        // при смене сети и в окне исходящей отправки, если снимок старше 2 мин.
        let mut backoff_secs = 15u64;
        // Prefer the recently working IPv4 path for a few refreshes, then
        // re-probe in normal order. IPv6 stays a fallback on every probe.
        let mut prefer_ipv4_until: Option<tokio::time::Instant> = None;
        loop {
            let now = crate::storage::models::now_ms();
            if !policy.transport_fallback_allowed(now) {
                // The peer's *signed, bound* response already reports which
                // endpoint saw our QUIC socket. Do not contact STUN while
                // that neighbour is still alive. No peer? The initial direct
                // search gets 20 seconds before the first external probe.
                if policy.has_live_peer(now) {
                    if let Some(gossip) = gossip.as_ref() {
                        if let Some(addr) = gossip.directory.observed_own_addr(now) {
                            Self::note_own_public_endpoint(addr, "PEX reflector", &public_addr,
                                &public_addr_alt, &addr_changed_flag, Some(gossip));
                        }
                    }
                }
                outgoing_activity.sleep_or_wake(std::time::Duration::from_secs(5)).await;
                continue;
            }
            // Свежий снимок не перепроверяем ни в окне, ни после его закрытия.
            // Отчёт CUBOT KINGKONG 9 (2026-11-25 03:15, 5 мин 12 с): окон 10,
            // STUN 9 — ровно по одному на закрытие окна, при неизменном
            // публичном адресе. Старое условие требовало живости окна, поэтому
            // «окно закрылось» равнялось «пора спрашивать сервер». Теперь ждём
            // истечения свежести снимка (`PIGGYBACK_STUN_MIN_AGE_MS`), а смена
            // сети по-прежнему обнуляет метку и пускает опрос сразу.
            if !outgoing_activity.stun_needs_piggyback_refresh(now) {
                let wait_ms = if outgoing_activity.is_active(now) {
                    outgoing_activity.remaining_ms(now).max(1_000)
                } else {
                    // Вне окна спим до истечения свежести; живое окно или смена
                    // сети разбудят ожидание раньше.
                    outgoing_activity.stun_refresh_due_in_ms(now).max(1_000)
                };
                outgoing_activity
                    .sleep_or_wake(std::time::Duration::from_millis(wait_ms))
                    .await;
                continue;
            }
            let probe_network_generation = outgoing_activity.network_generation();
            tracing::info!("STUN: fallback external address discovery...");
            super::outgoing_activity::POWER_COUNTERS
                .stun_probes
                .fetch_add(1, std::sync::atomic::Ordering::Relaxed);

            let prefer_ipv4 = prefer_ipv4_until
                .map(|until| tokio::time::Instant::now() < until)
                .unwrap_or(false);
            let result: Option<SocketAddr> = match side.as_mut() {
                Some(channel) => {
                    stun_via_side_channel(channel, DEFAULT_STUN_SERVERS, STUN_TIMEOUT, prefer_ipv4).await
                }
                None => tokio::task::spawn_blocking(|| {
                    StunClient::get_external_address_from_any(DEFAULT_STUN_SERVERS).ok()
                })
                .await
                .ok()
                .flatten(),
            };

            match result {
                Some(addr) => {
                    if addr.is_ipv6() {
                        prefer_ipv4_until = None;
                    } else if !prefer_ipv4 {
                        prefer_ipv4_until = Some(tokio::time::Instant::now() + std::time::Duration::from_secs(300));
                    }
                    // If direct discovery succeeded during the STUN transaction,
                    // do not promote this late external reply over its reflection.
                    if policy.transport_fallback_allowed(crate::storage::models::now_ms()) {
                        Self::note_own_public_endpoint(addr, "STUN", &public_addr,
                            &public_addr_alt, &addr_changed_flag, gossip.as_ref());
                    }
                    // Второй стек: если отражение пришло по IPv6, спрашиваем
                    // ещё и IPv4-отражение — иначе в каталоге у нас будет один
                    // стек, и IPv4-only пир нас за NAT не найдёт. Стоит одного
                    // лишнего запроса и только в сети, где IPv6 работает.
                    if addr.is_ipv6() {
                        if let Some(channel) = side.as_mut() {
                            if let Some(v4) = crate::network::direct_transport::stun_via_side_channel_family(
                                channel, DEFAULT_STUN_SERVERS, STUN_TIMEOUT, Some(false),
                            ).await {
                                Self::note_own_public_endpoint(v4, "STUN(IPv4)", &public_addr,
                                    &public_addr_alt, &addr_changed_flag, gossip.as_ref());
                            }
                        }
                    }
                    outgoing_activity.note_stun_reflected(crate::storage::models::now_ms());
                    // В покое спим 30 минут (или до отправки сообщения / смены сети),
                    // не будя радио ежеминутными STUN-датаграммами.
                    backoff_secs = super::outgoing_activity::IDLE_STUN_REFRESH_SECS;
                }
                None => {
                    // Отчёт 2026-11-25 13:42: при обрыве сети STUN уходил в
                    // круг «5 серверов не разрешились — all servers failed»
                    // каждые две минуты (19 кругов за сессию), хотя причина
                    // одна — нет DNS. Потолок паузы поднят до 10 минут:
                    // только смена сети прерывает backoff: окно отправки не
                    // доказывает, что UDP восстановился. Это защищает от
                    // частых фоновых повторов очереди.
                    tracing::warn!("STUN: all servers failed");
                    backoff_secs = std::cmp::min(backoff_secs.saturating_mul(2), 600);
                }
            }

            if result.is_none() {
                // A flood of outbox retries is not evidence that UDP recovered.
                // Honor failure backoff even when sends reopen the radio window;
                // a real network reset still interrupts it, including during STUN.
                outgoing_activity.sleep_stun_failure_backoff(
                    std::time::Duration::from_secs(backoff_secs), probe_network_generation,
                ).await;
            } else {
                outgoing_activity.sleep_or_wake(std::time::Duration::from_secs(backoff_secs)).await;
            }
        }
    }
    /// Send message via MQTT (internet fallback)
    ///
    /// ACK доставки («ack|<id>») уходит через ПОСТОЯННОЕ соединение, а не
    /// через разовое подключение ниже: на мобильном интернете оно часто не
    /// успевало установиться, и вторая галочка не появлялась. Новую функцию
    /// FFI для этого не завести - привязки лежат в репозитории готовыми и
    /// сборкой не перегенерируются, поэтому развилка сделана здесь.
    pub fn send_message_mqtt(&self, to_node_id: &str, payload: &str) -> bool {
        // K4-1: получатель групповой рассылки - тоже «свой» (участник моей
        // группы или контакт): ему адресованный presence, а не общий эфир.
        self.presence_scope
            .add_own(to_node_id, self.node_id_str.as_deref());
        // Queue app ACKs even during the bounded direct-search window. The
        // persistent session drains them only when fallback is allowed, so
        // this does not open an external connection early or discard the ACK.
        let ack = payload.strip_prefix("ack-room|").map(|id| (id, true))
            .or_else(|| payload.strip_prefix("ack|").map(|id| (id, false)));
        if let Some((message_id, room_committed)) = ack {
            let message_id = message_id.trim();
            if !crate::network::relay_queue::valid_metadata_atom(message_id, crate::network::relay_queue::MAX_MESSAGE_ID_BYTES) {
                return false;
            }
            if let Some(sender) = self.mqtt_outbound_tx.as_ref() {
                if sender.try_send(MqttOutboundCommand::DeliveryAck {
                    recipient: to_node_id.to_string(),
                    message_id: message_id.to_string(),
                    room_committed,
                }).is_ok() {
                    return true;
                }
                tracing::warn!("ACK: persistent queue unavailable, considering one-shot publish");
            }
        }
        if !self.external_transport_allowed() {
            self.peer_exchange.wake();
            tracing::debug!("MQTT one-shot: deferred while the bounded direct-search window is active");
            return false;
        }
        // The internal marker never goes on the wire, including fallback.
        match ack {
            Some((message_id, _)) => self.send_message_mqtt_oneshot(to_node_id, &format!("ack|{}", message_id.trim())),
            None => self.send_message_mqtt_oneshot(to_node_id, payload),
        }
    }

    fn send_message_mqtt_oneshot(&self, to_node_id: &str, payload: &str) -> bool {
        let topic = format!("p2pm2/msg/{}", to_node_id);
        self.send_mqtt_topic_oneshot(&topic, payload, false)
    }

    /// Publish one bounded control payload without the normal swarm-first gate.
    ///
    /// This deliberately creates a short-lived *normal* MQTT session rather than using a raw
    /// rumqttc TCP socket. The normal session selects the WSS relay or SOCKS5 bridge when the
    /// phone's network blocks broker TCP/1883; the old raw path therefore reported success only
    /// on unrestricted networks and left the six-digit screen waiting forever on mobile Wi-Fi.
    fn send_mqtt_topic_oneshot(&self, topic: &str, payload: &str, retain: bool) -> bool {
        let Some(node_id) = self.node_id_str.clone() else {
            tracing::warn!("MQTT control one-shot refused: node id unavailable");
            return false;
        };
        let display_name = self.config.display_name.clone();
        let own_broker = self.own_broker_endpoint();
        let rt = match tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
        {
            Ok(runtime) => runtime,
            Err(error) => {
                tracing::warn!("MQTT control one-shot runtime failed: {}", error);
                return false;
            }
        };
        // Use a distinct client ID: reusing the persistent ID would make the broker kick the
        // normal inbound MQTT session off the account while this one-shot publish is connecting.
        let nonce = uuid::Uuid::new_v4().simple().to_string();
        let client_id = format!(
            "p2pm_snd_{}_{}",
            &node_id[..8.min(node_id.len())],
            &nonce[..5]
        );
        let topic = topic.to_string();
        let payload = payload.as_bytes().to_vec();
        let result = rt.block_on(async {
            let shared_state = Arc::new(
                crate::network::mqtt_transport::MqttSharedRuntimeState::new(
                    crate::network::mqtt_overflow::MQTT_LOSS_INTOLERANT_INBOX_CAPACITY,
                ),
            );
            let transport = Self::connect_ready_mqtt_session_with_client_id(
                &node_id,
                &display_name,
                shared_state,
                own_broker,
                Some(client_id),
                true,
            )
            .await?;
            transport
                .publish_topic("control one-shot publish", &topic, &payload, retain)
                .await?;
            // AsyncClient::publish queues into the event loop. Give the WSS/TCP event loop a
            // bounded flush window before dropping this temporary session.
            tokio::time::sleep(std::time::Duration::from_millis(750)).await;
            Ok::<(), String>(())
        });
        match result {
            Ok(()) => {
                tracing::info!(
                    "MQTT: WSS-aware one-shot publish queued topic={} retain={}",
                    topic,
                    retain
                );
                true
            }
            Err(error) => {
                tracing::warn!(
                    "MQTT: WSS-aware one-shot publish failed topic={} retain={}: {}",
                    topic,
                    retain,
                    error
                );
                false
            }
        }
    }
    /// Generate invite link with our public address
    pub fn generate_invite(&self) -> String {
        let node_id = match &self.node_id_str {
            Some(id) => id.clone(),
            None => return String::new(),
        };
        let public_addr = self.public_addr.lock().unwrap();
        match (*public_addr).or_else(|| self.peer_exchange.observed_own_addr(crate::storage::models::now_ms())) {
            // K1: адрес из STUN спрошен с самого QUIC-сокета, значит порт в
            // нём - настоящее внешнее отображение нашего QUIC. Раньше сюда
            // подставлялся TCP 7778 при IP от чужого сокета.
            Some(addr) => format!("p2pm://connect?node={}&addr={}", node_id, addr),
            None => format!("p2pm://connect?node={}", node_id),
        }
    }

    /// Connect to a remote peer via invite link
    pub fn connect_via_invite(&mut self, link: String) -> bool {
        let link = link.trim().to_string();
        if !link.starts_with("p2pm://connect?") {
            tracing::warn!("Invalid invite link");
            return false;
        }
        let params = &link["p2pm://connect?".len()..];
        let mut node_id_opt: Option<String> = None;
        let mut addr_opt: Option<SocketAddr> = None;
        for param in params.split('&') {
            if let Some(val) = param.strip_prefix("node=") {
                node_id_opt = Some(val.to_string());
            } else if let Some(val) = param.strip_prefix("addr=") {
                addr_opt = val.parse::<SocketAddr>().ok();
            }
        }
        let node_id = match node_id_opt {
            Some(id) => id,
            None => return false,
        };
        let addr = match addr_opt {
            Some(a) => a,
            None => return false,
        };
        presence_observation::remember_route(
            &self.peer_addrs, &self.address_book, &node_id, addr,
            crate::storage::models::now_ms(),
        );
        tracing::info!("Invite: added peer {} at {}", node_id, addr);
        // An invite contains only an address hint: it does not prove that
        // the peer is reachable or online. A real observation will emit later.
        true
    }
    fn replay_file_session_ingress(&self) {
        let Some(ingress) = self.file_session_ingress.as_ref() else {
            return;
        };
        match ingress.pending_ranges(crate::storage::models::now_ms()) {
            Ok(ranges) => {
                let count = ranges.len();
                for chunk in ranges {
                    self.events.emit(CoreEvent::FileChunkReceived {
                        transfer_id: bytes_to_hex(&chunk.transfer_id),
                        chunk_index: chunk.chunk_index,
                        chunk_offset: chunk.chunk_offset,
                        ciphertext_chunk_len: chunk.ciphertext_chunk_len,
                        ciphertext: chunk.ciphertext,
                    });
                }
                if count > 0 {
                    tracing::info!(
                        "F4: replayed {} durable ciphertext range(s) into the Android receiver",
                        count
                    );
                }
            }
            Err(error) => tracing::warn!(
                "F4: cannot replay durable file ingress; entries remain retained: {}",
                error
            ),
        }
    }

    pub fn stop(&mut self) {
        if let Some(ref custody) = self.relay_custody { custody.store.interrupt_for_shutdown(); }
        self.network.stop();
        self.mqtt_outbound_tx = None;
        // K4: гасим поток личного presence (он проснётся не позже чем через
        // шаг сна и увидит флаг).
        self.presence_task_stop
            .store(true, std::sync::atomic::Ordering::Relaxed);
        // F4 owns a separate outbound endpoint; close it before stopping the runtime so no file
        // session can outlive its ingress/replay state across an engine restart.
        if let Some(owner) = self.file_session_owner.take() {
            if let Some(runtime) = self.runtime.as_ref() {
                let handle = runtime.handle().clone();
                let _ = std::thread::scope(|scope| {
                    scope
                        .spawn(|| handle.block_on(owner.shutdown()))
                        .join()
                });
            }
        }
        self.file_session_ingress = None;
        // K1: закрываем общий endpoint до остановки runtime, чтобы порт 7777
        // освободился сразу и повторный start() смог его занять.
        if let Some(transport) = self.direct.lock().unwrap().take() {
            transport.shutdown();
        }
        if let Some(rt) = self.runtime.take() {
            rt.shutdown_background();
        }
        // Азбука адресов: последние адреса дожили до конца — сохраняем
        // (docs/ADDRESS_BOOK.md). В памяти без файла — молча проходим.
        self.address_book.flush();
        self.peer_exchange.flush(true, crate::storage::models::now_ms());
        self.state = EngineState::Stopped;
        self.events.emit(CoreEvent::EngineStopped);
        self.events.wake_waiters();
    }

    pub fn node_id(&self) -> Option<String> {
        self.crypto.node_id()
    }

    pub fn public_key(&self) -> Option<String> {
        self.crypto.public_key()
    }

    /// Own public IP, reflected by a signed direct peer if available; only
    /// otherwise by the external STUN fallback. Never export peer addresses.
    pub fn observed_public_ip(&self) -> Option<String> {
        let now = crate::storage::models::now_ms();
        let reflected = self.peer_exchange.observed_own_addr(now);
        reflected.or_else(|| *self.public_addr.lock().unwrap())
            .map(|addr| addr.ip().to_string())
    }

    pub fn on_network_available(&self) {
        self.swarm_first.reset(crate::storage::models::now_ms());
        self.peer_exchange.reset_session();
        self.invalidate_own_addresses();
        self.outgoing_activity.note_network_reset();
        // Часть 2 задачи IPv6: смена сети (Wi-Fi → LTE, VPN, авиарежим).
        // Старые прямые соединения открыты с прежнего адреса источника и по
        // прежнему маршруту — закрываем пул, иначе каждая отправка упирается
        // в таймаут мёртвого соединения. Очередь сообщений живёт выше
        // транспорта и не теряется: недосланное повторится (Room + relay).
        if let Ok(slot) = self.direct.lock() {
            if let Some(transport) = slot.as_ref() {
                transport.network_changed();
            }
        }
        // Брокер сам переподключается с паузой до 30 с; при смене сети ждать
        // нечего — будим сразу.
        crate::network::mqtt_transport::wake_reconnect();
        // Свой внешний адрес мог измениться: presence должен разослать новый.
        self.own_addr_changed
            .store(true, std::sync::atomic::Ordering::Release);
        // Не понижаем рабочую связь до «подключаемся»: сеть может «появиться»
        // повторно (переключение Wi-Fi/мобильной), пока сессия брокера или
        // прямой сосед живы. Раньше здесь статус ставился безусловно, и после
        // такого события телефон до следующего переподключения показывал
        // бесконечное «Подключение…», хотя письма ходили.
        if !self.network.status().is_online() {
            self.network.set_status(NetworkStatus::Connecting);
            self.events.emit(CoreEvent::NetworkStatusChanged {
                status: "connecting".into(),
            });
        }
    }

    pub fn on_network_lost(&self) {
        self.swarm_first.reset(crate::storage::models::now_ms());
        self.peer_exchange.reset_session();
        self.invalidate_own_addresses();
        self.network.set_status(NetworkStatus::Offline);
        self.events.emit(CoreEvent::NetworkStatusChanged {
            status: "offline".into(),
        });
    }

    pub fn network_status(&self) -> String {
        self.network.status_str()
    }

    /// Настройки пути доставки (часть 2 задачи IPv6).
    ///
    /// `relay_only` — «только через relay»: прямой канал не используется ни на
    /// отправку, ни на приём. Нужен в сетях, где прямой UDP запрещён или
    /// нежелателен (корпоративный Wi-Fi, строгий firewall, чужой роутер).
    ///
    /// `save_traffic` — «экономия трафика»: на мобильной сети (`metered`)
    /// прямой канал не поднимается, пока он не нужен: сообщения идут через
    /// брокер, а канал открывается только если брокер недоступен. Это не
    /// «выключить прямой канал вообще» — на Wi-Fi поведение прежнее.
    ///
    /// Применяется сразу и к уже поднятому endpoint'у: сокет остаётся, но
    /// кадры в него не уходят, а входящие соединения закрываются.
    pub fn set_network_path_policy(&self, relay_only: bool, save_traffic: bool, metered: bool) {
        let suppress = relay_only || (save_traffic && metered);
        self.network_path_relay_only
            .store(suppress, std::sync::atomic::Ordering::Release);
        if let Ok(slot) = self.direct.lock() {
            if let Some(transport) = slot.as_ref() {
                transport.set_relay_only(suppress);
            }
        }
        tracing::info!(
            relay_only,
            save_traffic,
            metered,
            suppress_direct = suppress,
            "NETWORK PATH: policy applied"
        );
    }

    /// Братьли ЧУЖИЕ сообщения на хранение и пересылку прямо сейчас.
    ///
    /// Владелец 2026-11-24 («Экономный» по умолчанию на слабых телефонах):
    /// чужие сообщения берём только когда телефон на зарядке и в сети Wi-Fi.
    /// Отчёт CUBOT KINGKONG 9 (2026-11-23, 3 ч 23 мин, переписки ноль): чужих
    /// 4 433 записи на 12 получателей и ядро, занятое круглосуточно. Флаг
    /// закрывает именно ПОСРЕДНИЧЕСТВО: своя переписка (origin — наш узел) и
    /// своя очередь на него не опираются, поэтому доставка своих сообщений
    /// не меняется ни на кадр.
    pub fn set_foreign_transit_allowed(&self, allowed: bool) {
        self.foreign_transit_allowed
            .store(allowed, std::sync::atomic::Ordering::Release);
        tracing::info!(allowed, "MESH transit: foreign custody policy applied");
    }

    /// Разрешён ли сейчас приём чужих сообщений (для диагностики и тестов).
    pub fn foreign_transit_allowed(&self) -> bool {
        self.foreign_transit_allowed
            .load(std::sync::atomic::Ordering::Acquire)
    }

    /// Действует ли сейчас «только через relay» (с учётом экономии трафика).
    pub fn network_path_suppresses_direct(&self) -> bool {
        self.network_path_relay_only
            .load(std::sync::atomic::Ordering::Acquire)
    }

    /// Диагностика прямого канала для карточки «Сеть сообщений».
    ///
    /// Формат машинный и короткий (`DIRECT: bind=… public=… relay=…`), слова
    /// для человека собирает приложение (`DirectChannelText.kt`): так текст
    /// интерфейса остаётся в ресурсах и проверяется JVM-тестом, а не живёт
    /// строкой в ядре. Секретов и адресов пиров здесь нет.
    ///
    /// `bind` — на каком стеке поднят общий QUIC-сокет: на dual-stack это
    /// `ipv6` (`[::]`, принимает и IPv4), на телефоне без IPv6 — `ipv4`.
    /// `public` — внешний адрес, который мы знаем (STUN или отражение от
    /// соседа), тоже по стеку. `relay` — нужен ли сейчас обходной путь:
    /// `not-needed`, если есть живой подписанный прямой сосед, иначе
    /// `fallback`.
    pub fn direct_channel_status(&self) -> String {
        let bind = self
            .direct
            .lock()
            .ok()
            .and_then(|slot| slot.as_ref().map(|transport| transport.local_addr()));
        let bind_stack = match bind {
            Some(addr) if addr.is_ipv6() => "ipv6",
            Some(_) => "ipv4",
            None => "down",
        };
        let now = crate::storage::models::now_ms();
        let public = self
            .peer_exchange
            .observed_own_addr(now)
            .or(*self.public_addr.lock().unwrap());
        let public_stack = match public {
            Some(addr) if addr.is_ipv6() => "ipv6",
            Some(_) => "ipv4",
            None => "none",
        };
        let local_has_ipv6 = crate::network::dual_stack::local_shareable_ips()
            .iter()
            .any(|ip| ip.is_ipv6());
        let relay = if self.state.is_running() && self.swarm_first.has_live_peer(now) {
            "not-needed"
        } else {
            "fallback"
        };
        // Kill-switch IPv6: без этого поля карточка не отличит «в сети нет
        // IPv6» от «IPv6 выключен в настройках» — а это разные советы человеку.
        let ipv6_switch = if crate::network::dual_stack::ipv6_enabled() { "on" } else { "off" };
        // Диагностический хвост для отчёта «Логи» (аудит логов 2026-12-26,
        // пп. A/B/D): глубина relay-очереди, кумулятивные отбросы по лимитам,
        // разбивка своих по классам и счётчики радио. Карточка лишние токены
        // игнорирует; очередь читает только диагностика. Очереди нет (движок
        // не поднят) — токенов нет, и Kotlin честно падает обратно на logcat.
        // relayq=свои,сигналы,чужие,всего,получатели,вытеснения,предел,старейшее-с;
        // clsp/clsw/clsa/clsg — личное/пробуждение/тревога/прочее;
        // pwr — счётчики APU_POWER в том же порядке, что summary_line.
        let queue_facts = self.relay_queue.as_ref().map(|q| {
            let s = q.stats();
            let by_class = q.counts_by_class();
            let (own_at_limit, foreign_at_limit) = q.recipients_at_limit();
            format!(
                " relayq={},{},{},{},{},{},{},{} dropf={} dropo={} dropp={} dropw={} rlim={} clsp={} clsw={} clsa={} clsg={}",
                s.own,
                s.own_transients,
                s.foreign,
                s.total,
                s.recipients,
                s.own_capacity_evictions,
                s.own_limit,
                s.own_oldest_age_ms.map_or(-1, |ms| ms / 1000),
                s.dropped_full_foreign,
                s.dropped_full_own,
                q.dropped_personal(),
                q.dropped_wake(),
                format_args!("{},{}", own_at_limit, foreign_at_limit),
                by_class[0].1,
                by_class[1].1,
                by_class[2].1,
                by_class[3].1,
            )
        }).unwrap_or_default();
        let p = &super::outgoing_activity::POWER_COUNTERS;
        let power_facts = format!(
            " pwr={},{},{},{},{},{},{},{},{},{},{},{},{},{},{},{},{},{}",
            p.piggyback_windows.load(std::sync::atomic::Ordering::Relaxed),
            p.stun_probes.load(std::sync::atomic::Ordering::Relaxed),
            p.mdns_scans.load(std::sync::atomic::Ordering::Relaxed),
            p.mdns_publishes.load(std::sync::atomic::Ordering::Relaxed),
            p.pex_rounds.load(std::sync::atomic::Ordering::Relaxed),
            p.direct_presence_rounds.load(std::sync::atomic::Ordering::Relaxed),
            p.mqtt_presence_publishes.load(std::sync::atomic::Ordering::Relaxed),
            p.mqtt_gossip_publishes.load(std::sync::atomic::Ordering::Relaxed),
            p.mqtt_relay_publishes.load(std::sync::atomic::Ordering::Relaxed),
            p.mqtt_inbound_events.load(std::sync::atomic::Ordering::Relaxed),
            p.mqtt_inbound_relay.load(std::sync::atomic::Ordering::Relaxed),
            p.mqtt_inbound_public.load(std::sync::atomic::Ordering::Relaxed),
            p.mqtt_inbound_duplicates.load(std::sync::atomic::Ordering::Relaxed),
            p.quic_connects_out.load(std::sync::atomic::Ordering::Relaxed),
            p.quic_accepts_in.load(std::sync::atomic::Ordering::Relaxed),
            p.quic_frames_out.load(std::sync::atomic::Ordering::Relaxed),
            p.quic_frames_in.load(std::sync::atomic::Ordering::Relaxed),
            p.quic_idle_closed.load(std::sync::atomic::Ordering::Relaxed),
        );
        // Расширенный хвост (диаг 2026-12-26, пп. F): причины отказов
        // прямого пути, исходы PEX, транзит помощника, перезапуски MQTT,
        // версии presence, смены публичного адреса, свежесть STUN.
        let load = |c: &std::sync::atomic::AtomicU64| c.load(std::sync::atomic::Ordering::Relaxed);
        let (pex_delivered, pex_verified, pex_failed, pex_records, pex_identities, pex_pending) =
            self.peer_exchange.snapshot_diagnostics();
        let (transit_ok, transit_declined, transit_live) = self.peer_assistance.transit_diagnostics();
        let stun_last_ok = self.outgoing_activity.last_stun_ok_ms();
        let stun_age_secs: i64 = if stun_last_ok <= 0 {
            -1
        } else {
            (now.saturating_sub(stun_last_ok) / 1000).max(0)
        };
        let stun_due_secs = (self.outgoing_activity.stun_refresh_due_in_ms(now) / 1000) as i64;
        let extended_facts = format!(
            " qfail={},{},{},{},{} pexd={},{},{} pexs={},{},{} tr={},{},{} mr={},{},{},{},{} pv={},{},{} pubchg={} stunage={} stundue={}",
            load(&p.quic_fail_queue),
            load(&p.quic_fail_connect),
            load(&p.quic_fail_no_route),
            load(&p.quic_fail_stream_timeout),
            load(&p.quic_fail_stream),
            pex_delivered,
            pex_verified,
            pex_failed,
            pex_records,
            pex_identities,
            pex_pending,
            transit_ok,
            transit_declined,
            transit_live,
            load(&p.mqtt_restart_stalled),
            load(&p.mqtt_restart_channel_closed),
            load(&p.mqtt_restart_task_finished),
            load(&p.mqtt_restart_probe_stopped),
            load(&p.mqtt_restart_planned),
            load(&p.presence_current_version),
            load(&p.presence_old_version),
            load(&p.presence_rejected_version),
            load(&p.public_addr_changes),
            stun_age_secs,
            stun_due_secs,
        );
        // Сессия/старт (диаг 2026-12-26): время до первой готовности сессии
        // (длительность плашки «Подключение...»), всего ConnAck обоих
        // брокеров (флап без рестартов), остаток swarm-окна, подавленные
        // раунды PEX по публичным адресам, восстановление очереди при старте.
        let sess_facts = format!(
            " sess={},{},{},{},{},{},{},{}",
            p.mqtt_first_ready_ms.load(std::sync::atomic::Ordering::Relaxed),
            load(&p.mqtt_connacks),
            self.swarm_first.fallback_remaining_ms(now) / 1000,
            load(&p.pex_public_suppressed_rounds),
            load(&p.queue_restore_count),
            load(&p.queue_restore_ms),
            load(&p.queue_restore_purge_ms),
            load(&p.mqtt_flap_damps),
        );
        // Причины провала STUN и таймауты QUIC-подключений (2026-12-27,
        // @server7): «STUN не ответил ни разу» без причины не чинится —
        // DNS, мёртвый UDP наружу или битый ответ теперь видны по отдельности.
        let stunf_facts = format!(
            " stunf={},{},{},{} qcto={}",
            load(&p.stun_fail_resolve),
            load(&p.stun_fail_timeout),
            load(&p.stun_fail_bad_response),
            load(&p.stun_fail_send),
            load(&p.quic_fail_connect_timeout),
        );
        format!(
            "DIRECT: bind={} public={} lan_v6={} relay={} ipv6={}{}{}{}{}{}",
            bind_stack,
            public_stack,
            if local_has_ipv6 { "yes" } else { "no" },
            relay,
            ipv6_switch,
            queue_facts,
            power_facts,
            extended_facts,
            sess_facts,
            stunf_facts,
        )
    }

    /// M8-C: честный режим relay custody для диагностики/acceptance.
    /// "durable-encrypted" — зашифрованный durable-файл; "ram-only" — честный
    /// degrade (Keystore недоступен или путь не задан); "disabled" — движок
    /// ещё не стартовал.
    pub fn relay_custody_mode(&self) -> String {
        match &self.relay_custody {
            Some(custody) if custody.durable => "durable-encrypted".into(),
            Some(_) => "ram-only".into(),
            None => "disabled".into(),
        }
    }

    /// M8-C: число записей в relay-карантине (нерасшифровываемые/невалидные).
    /// Это диагностика честной потери custody, НЕ UI-доставка.
    pub fn relay_quarantine_count(&self) -> u64 {
        match &self.relay_custody {
            Some(custody) => custody.store.quarantine_count().unwrap_or(0) as u64,
            None => 0,
        }
    }

    pub fn connected_peers(&self) -> usize {
        self.network.peer_count()
    }

    /// Only a signed APUX1 session on an open direct QUIC connection counts.
    /// `connected_peers` includes broker presence and must not gate egress.
    pub fn has_live_swarm_peer(&self) -> bool {
        self.state.is_running() && self.swarm_first.has_live_peer(crate::storage::models::now_ms())
    }

    pub fn live_swarm_peer_ids(&self) -> Vec<String> {
        if !self.state.is_running() { return Vec::new(); }
        self.swarm_first.live_peer_ids(crate::storage::models::now_ms())
    }

    /// False only during the bounded initial direct-search window. After it,
    /// direct QUIC remains an optimization while Android's automatic external
    /// transports and MQTT/WSS fallback stay available in parallel.
    pub fn external_transport_allowed(&self) -> bool {
        self.state.is_running() && self.swarm_first.transport_fallback_allowed(crate::storage::models::now_ms())
    }

    /// Принудительно объявить себя и запросить присутствие остальных.
    /// Кнопка «Собрать данные об абонентах» раньше была заглушкой: она писала
    /// строку в лог и возвращала true, ничего не отправляя.
    pub fn trigger_gossip_discovery(&self) -> bool {
        // Не открываем окно исходящей переписки (`note_user_outgoing`): этот метод
        // вызывается и автоматическим фоновым возвратом сети (`NetworkMonitor`,
        // `PushCoreWake`), где ложное окно будило бы STUN/PEX/mDNS без письма от человека.
        self.schedule_discovery(MqttOutboundCommand::AnnounceNow)
    }

    /// Параллельный QUIC-поток для файлов: отправка НАПРЯМУЮ получателю по QUIC,
    /// БЕЗ relay queue (файловые ACKи уже есть на прикладном уровне — message-level
    /// durability не нужен и только забивает очередь для текстовых сообщений).
    /// Возвращает true если QUIC-доставка удалась; false = получатель недоступен
    /// напрямую (вызывающий может использовать fallback через sendMessage).
    pub fn send_direct_payload(
        &self,
        recipient_id: String,
        payload: String,
    ) -> bool {
        if !self.state.is_running() {
            return false;
        }
        let sender_id = match self.node_id() {
            Some(id) => id,
            None => return false,
        };
        let addr_opt = {
            let addrs = self.peer_addrs.lock().unwrap();
            addrs
                .get(&recipient_id)
                .copied()
                .or_else(|| addrs.get(&format!("{}_public", recipient_id)).copied())
        };
        // Формат должен совпадать с sendMessage: sender|msgId|chatId|text
        // Получатель парсит 4 части и routes по text (файловый хендлер смотрит на префикс apu-file1)
        let msg_id = uuid::Uuid::new_v4().to_string();
        let wire_payload = format!("{}|{}|direct|{}", sender_id, msg_id, payload);
        tracing::debug!(
            "FILE STREAM: direct QUIC to {} ({} bytes)",
            recipient_id,
            wire_payload.len()
        );
        // K1: адрес может быть неизвестен - тогда сработает только живое
        // соединение из пула (узел сам дозвонился до нас).
        self.send_via_quic(&recipient_id, addr_opt, wire_payload, false)
    }

    /// P3 pairing: deliver one packet to one exact device of an account. The LAN endpoint is
    /// taken by device id when known, otherwise the account route is used. The packet is not
    /// sealed here: pairing messages carry their own MAC and AEAD (crypto::device_pairing).
    pub fn send_pairing_payload(
        &self,
        recipient_node_id: String,
        target_device_id_hex: String,
        payload: String,
    ) -> bool {
        if !self.state.is_running() {
            return false;
        }
        let Some(sender_id) = self.node_id() else {
            return false;
        };
        let addr = crate::network::device_endpoints::device_endpoint(&target_device_id_hex).or_else(|| {
            self.peer_addrs
                .lock()
                .unwrap()
                .get(&recipient_node_id)
                .copied()
        });
        // Шлём ОБОИМИ путями сразу: прямой QUIC может «успешно» уйти в закрытый
        // NAT-адрес из подсказок, и раньше на этом всё заканчивалось - брокерная
        // (роевая) доставка даже не пробовалась, а второй телефон молча ждал.
        // Дубли безвредны: запрос заменяет свою же сессию, ответ проверяется по
        // MAC, грант после успеха игнорируется состоянием получателя.
        let mut delivered = false;
        let mut direct_sent = false;
        if addr.is_some() {
            let msg_id = uuid::Uuid::new_v4().to_string();
            let wire_payload = format!("{}|{}|direct|{}", sender_id, msg_id, payload);
            if self.send_via_quic(&target_device_id_hex, addr, wire_payload, false) {
                delivered = true;
                direct_sent = true;
            }
        }
        // Remote devices: use the short-lived MQTT publisher directly. Pairing must not wait
        // for the normal swarm-first gate: during the first discovery window that gate is
        // deliberately closed, which used to turn a perfectly valid request into the visible
        // "request not delivered" error. The MQTT message still uses the normal authenticated
        // sender|message_id|chat|payload envelope; without that envelope the generic MQTT
        // receiver correctly rejects raw APUPAIR text before Android can run its Rust checks.
        let mqtt_msg_id = uuid::Uuid::new_v4().to_string();
        let mqtt_payload = format!("{}|{}|pairing|{}", sender_id, mqtt_msg_id, payload);
        let mqtt_sent = self.send_message_mqtt_oneshot(&recipient_node_id, &mqtt_payload);
        if mqtt_sent {
            delivered = true;
        }
        tracing::info!(
            "PAIRING payload delivery direct={} mqtt={} payload_bytes={}",
            direct_sent,
            mqtt_sent,
            payload.len()
        );
        delivered
    }

    /// P3: publish the QR offer under a short human-entered rendezvous code. The topic is
    /// retained so a second phone may enter the code before its MQTT session is ready; the
    /// Android controller filters the offer by the code the user entered and still runs the
    /// normal QR/request/SAS/grant protocol afterwards.
    pub fn publish_pairing_code(&self, code: String, payload: String) -> bool {
        if code.len() != 6 || !code.bytes().all(|byte| byte.is_ascii_digit()) {
            tracing::warn!("PAIRING rendezvous publish refused: invalid code");
            return false;
        }
        if payload.len() > crate::network::mqtt_transport::MAX_MQTT_PACKET_BYTES {
            tracing::warn!("PAIRING rendezvous publish refused: payload too large");
            return false;
        }
        let topic = format!("p2pm2/pair/{}", code);
        let sent = self.send_mqtt_topic_oneshot(&topic, &payload, true);
        tracing::info!(
            "PAIRING rendezvous publish result={} retain=true payload_bytes={}",
            sent,
            payload.len()
        );
        sent
    }

    /// Pairing must still receive a retained offer while SwarmFirstPolicy has paused the normal
    /// MQTT session because a direct peer is alive. Open a bounded WSS-only listener for the
    /// entered code; it emits the same validated core event as the persistent session and then
    /// closes after the first valid offer or the 15-minute rendezvous TTL.
    pub fn listen_pairing_code(&self, code: String) -> bool {
        if code.len() != 6 || !code.bytes().all(|byte| byte.is_ascii_digit()) {
            tracing::warn!("PAIRING rendezvous listener refused: invalid code");
            return false;
        }
        if self.runtime.is_none() {
            tracing::warn!("PAIRING rendezvous listener refused: runtime unavailable");
            return false;
        }
        let Some(node_id) = self.node_id_str.clone() else {
            tracing::warn!("PAIRING rendezvous listener refused: node id unavailable");
            return false;
        };
        let events = Arc::clone(&self.events);
        let display_name = self.config.display_name.clone();
        let own_broker = self.own_broker_endpoint();
        let topic = format!("p2pm2/pair/{code}");
        let nonce = uuid::Uuid::new_v4().simple().to_string();
        let client_id = format!(
            "p2pm_lst_{}_{}",
            &node_id[..8.min(node_id.len())],
            &nonce[..5]
        );
        // rumqttc::EventLoop is intentionally !Sync; keep this bounded listener on its own
        // current-thread runtime, just like the normal MQTT owner thread.
        std::thread::spawn(move || {
            let runtime = match tokio::runtime::Builder::new_current_thread()
                .enable_all()
                .build()
            {
                Ok(runtime) => runtime,
                Err(error) => {
                    tracing::warn!("PAIRING rendezvous listener runtime failed: {}", error);
                    return;
                }
            };
            runtime.block_on(async move {
            let shared_state = Arc::new(
                crate::network::mqtt_transport::MqttSharedRuntimeState::new(
                    crate::network::mqtt_overflow::MQTT_LOSS_INTOLERANT_INBOX_CAPACITY,
                ),
            );
            let mut transport = match Self::connect_ready_mqtt_session_with_client_id(
                &node_id,
                &display_name,
                shared_state,
                own_broker,
                Some(client_id),
                true,
            )
            .await
            {
                Ok(transport) => transport,
                Err(error) => {
                    tracing::warn!(
                        "PAIRING rendezvous listener failed before subscribe: {}",
                        error
                    );
                    return;
                }
            };
            tracing::info!(
                "PAIRING rendezvous listener ready topic_code_len={} ttl_secs=900",
                code.len()
            );
            let deadline = tokio::time::Instant::now() + std::time::Duration::from_secs(15 * 60);
            loop {
                if tokio::time::Instant::now() >= deadline {
                    tracing::info!("PAIRING rendezvous listener expired without offer");
                    break;
                }
                if let Some(event) = transport.poll_event().await {
                    if event.topic == topic {
                        if let Some(core_event) = Self::pairing_rendezvous_event(
                            &event.topic,
                            &event.payload,
                        ) {
                            events.emit(core_event);
                            tracing::info!("PAIRING rendezvous listener received valid offer");
                            break;
                        }
                        tracing::warn!("PAIRING rendezvous listener rejected malformed offer");
                    }
                }
                if transport.restart_reason().is_some() {
                    tracing::warn!("PAIRING rendezvous listener stopped: MQTT event loop unhealthy");
                    break;
                }
            }
            });
        });
        true
    }

    /// K3: бинарный кусок файла по прямому QUIC-каналу.
    ///
    /// `ciphertext_range` — диапазон внутри ЦЕЛОГО зашифрованного куска
    /// (от `chunk_offset` длиной `ciphertext_range.len()`, весь кусок =
    /// `ciphertext_chunk_len` байт). Ядро собирает из аргументов APUF-кадр
    /// `FileFrameV1::ChunkData` (`file_wire`) и уезжает им одним стримом с
    /// приоритетом данных. `true` = получатель подтвердил приём стрима;
    /// `false` = отправитель недоступен напрямую (вызывающий оставляет
    /// передачу ждать следующего цикла).
    pub fn send_file_chunk(
        &self,
        recipient_id: String,
        transfer_id_hex: String,
        chunk_index: u64,
        chunk_offset: u32,
        ciphertext_chunk_len: u32,
        ciphertext_range: Vec<u8>,
    ) -> bool {
        if !self.state.is_running() {
            return false;
        }
        // Куски файла — это передача, а не отправка человеком сообщения: они
        // идут и в фоне (раздача APK, само-семя, видеоаватар, кастодия), и
        // открывать по каждому 15-секундное окно радио (STUN, mDNS, PEX,
        // прямой пульс) значит держать телефон на связи без единого действия
        // человека. Отчёт `сервер7` (2026-11-21): 40 окон при 0 сообщениях.
        // Живой прямой канал сам по себе не нуждается в окне — оно будит
        // спящие вспомогательные задачи, а не передачу.
        let prefer_authenticated_session =
            ciphertext_chunk_len & FILE_SESSION_V1_PREFERRED_FLAG != 0;
        let ciphertext_chunk_len = ciphertext_chunk_len & !FILE_SESSION_V1_PREFERRED_FLAG;
        let Some(transfer_id) = hex_to_transfer_id(&transfer_id_hex) else {
            tracing::warn!("FILE CHUNK: bad transfer id '{}'", transfer_id_hex);
            return false;
        };
        let file_frame = FileFrameV1::ChunkData(FileChunkDataV1 {
            transfer_id,
            chunk_index,
            chunk_offset,
            ciphertext_chunk_len,
            ciphertext: ciphertext_range,
        });
        let addr_opt = {
            let addrs = self.peer_addrs.lock().unwrap();
            addrs
                .get(&recipient_id)
                .copied()
                .or_else(|| addrs.get(&format!("{}_public", recipient_id)).copied())
        };

        // F4 is opt-in only after the recipient's v2 FCAP. Any unavailable identity/pin/ingress or
        // transport failure returns to the existing N-1-compatible F3 APUF path with the real
        // length (the preference bit is never placed on the wire).
        if prefer_authenticated_session
            && self.send_file_via_authenticated_session(&recipient_id, addr_opt, &file_frame)
        {
            return true;
        }

        let frame = match file_frame.encode() {
            Ok(frame) => frame,
            Err(e) => {
                tracing::warn!("FILE CHUNK: frame build failed for {}: {}", transfer_id_hex, e);
                return false;
            }
        };
        tracing::info!(
            "FILE CHUNK: F3 APUF fallback {} bytes (chunk {} offset {} of {}) to {}",
            frame.len(),
            chunk_index,
            chunk_offset,
            ciphertext_chunk_len,
            recipient_id
        );
        // K1: адрес может быть неизвестен - тогда сработает только живое
        // соединение из пула (узел сам дозвонился до нас).
        self.send_file_via_quic(&recipient_id, addr_opt, frame)
    }

    pub fn send_message(
        &self,
        message_id: String,
        chat_id: String,
        recipient_id: String,
        text: String,
    ) -> bool {
        self.send_message_inner(message_id, chat_id, recipient_id, text, false)
    }

    /// Пользовательский повтор исходящего сообщения. В отличие от фоновой
    /// идемпотентной досылки, обновляет абсолютный срок relay-хранения.
    pub fn retry_message(
        &self,
        message_id: String,
        chat_id: String,
        recipient_id: String,
        text: String,
    ) -> bool {
        self.send_message_inner(message_id, chat_id, recipient_id, text, true)
    }

    fn send_message_inner(
        &self,
        message_id: String,
        chat_id: String,
        recipient_id: String,
        text: String,
        refresh_retention: bool,
    ) -> bool {
        if !self.state.is_running() {
            return false;
        }

        let sender_id = match self.node_id() {
            Some(id) => id,
            None => return false,
        };

        // K4-1: с кем есть переписка - тот «свой»: ему presence уйдёт лично,
        // а не через общий топик. Так список «своих» наполняется сам, даже
        // если приложение ещё не передало контакты отдельным вызовом.
        self.presence_scope
            .add_own(&recipient_id, self.node_id_str.as_deref());

        let payload_kind = crate::network::relay_queue::message_kind(
            &message_id,
            &chat_id,
            text.as_bytes(),
        );
        // Владелец 2026-11-21 (отчёт `сервер7` на 558): 40 окон отправки при
        // НУЛЕ сообщений в чате. Фоновые досылки вызывают `retryMessage` (насос
        // очереди, удаление, сверка кастодии, служебные кадры), и каждый такой
        // повтор открывал окно радио на 15 с и держал помощника до 9.5 с. Окно
        // открывает только та отправка, которая действительно является
        // перепиской; `refresh_retention` остаётся тем, чем и был, — продлением
        // абсолютного срока relay-копии.
        let is_user_correspondence = super::outgoing_activity::is_user_activity_send(
            &message_id,
            &chat_id,
            text.as_bytes(),
        );
        if is_user_correspondence {
            self.outgoing_activity
                .note_user_outgoing(crate::storage::models::now_ms());
            self.peer_exchange.wake();
        }

        if !payload_kind.is_transient() {
            let _ = self.storage.save_message(
                message_id.clone(),
                chat_id.clone(),
                sender_id.clone(),
                text.clone(),
            );
        }

        let addr_opt = {
            let addrs = self.peer_addrs.lock().unwrap();
            addrs
                .get(&recipient_id)
                .copied()
                .or_else(|| addrs.get(&format!("{}_public", recipient_id)).copied())
        };

        // K1: без известного адреса прямой путь всё ещё возможен - по
        // живому соединению из пула (узел сам дозвонился до нас; для узла
        // за симметричным NAT это единственный прямой путь).
        // Помощника (`ONLINE_HELPER`, до 9.5 с блокировки) привлекаем только для
        // пользовательской переписки: служебные и мимолётные кадры не должны
        // держать радио и потоки десятками секунд при офлайн-собеседнике.
        //
        // Владелец 2026-12-23: «отправленное в 7:39 зависло в статусе
        // отправки» + входящее шло 7 минут. Повтор УЖЕ удержанного сообщения
        // не должен блокироваться на помощнике: копия и так лежит в
        // durable-очереди и досылается собственным кругом, а 9.5 с ожидания на
        // каждом повторе выедали бюджет насоса очереди (4 попытки × 9.5 с =
        // полминуты на круг) и задерживали остальные строки. Помощник остаётся
        // для ПЕРВОЙ отправки - там он даёт мгновенную доставку напрямую.
        let retained_in_queue = self
            .relay_queue
            .as_ref()
            .map(|queue| queue.contains(&message_id))
            .unwrap_or(false);
        let direct_send_ok = {
            let payload = format!("{}|{}|{}|{}", sender_id, message_id, chat_id, text);
            tracing::info!("send_via_quic: to {}", recipient_id);
            self.send_via_quic(
                &recipient_id,
                addr_opt,
                payload,
                is_user_correspondence && !retained_in_queue,
            )
        };

        // Владелец 2026-11-15: «если я общаюсь в чате на прямую и сообщение
        // сразу доходит, то оно не должно больше никому слаться для резервных
        // копий — оно сразу доставилось и задача выполнилась».
        //
        // Прямой успех ЗАВЕРШАЕТ обязательство, а не начинает его. Раньше
        // условие содержало `&& !refresh_retention`, поэтому пользовательский
        // повтор при УСПЕШНОЙ прямой отправке нарочно оставлял копию в
        // relay-очереди — и она предлагалась соседям и брокеру каждые
        // полминуты, хотя получатель уже всё получил. А обычная прямая
        // отправка не снимала удержание вовсе: сообщение, которое сначала
        // легло в очередь (прямого пути не было), а потом ушло напрямую при
        // автоматической досылке, продолжало жить резервной копией. Снятие
        // звал только `confirm_message_delivered`, а его Android вызывает
        // исключительно по квитанции доставки — прямой успех до него не доходил.
        if direct_send_ok {
            self.release_delivered(&message_id);
            if !payload_kind.is_transient() {
                let _ = self
                    .storage
                    .update_message_status(&message_id, MessageStatus::Sent);
            }
            self.events.emit(CoreEvent::MessageStatusChanged {
                message_id,
                status: "sent".into(),
            });
            return true;
        }

        // M3(d): no direct address. Прямой успех сюда не доходит — он
        // завершается выше, снимая удержание. Keep the existing N-1-compatible
        // relay encoding, own the origin copy in RelayQueue first, and only then
        // offer one bounded command to the persistent MQTT session. This is
        // QUEUED_OFFLINE, never a SENT claim.
        let prepared = match prepare_offline_relay(
            &message_id,
            &recipient_id,
            &sender_id,
            &chat_id,
            text.as_bytes(),
        ) {
            Ok(prepared) => prepared,
            Err(error) => {
                tracing::warn!(
                    "MESH origin: rejected offline relay {} for {}: {}",
                    message_id,
                    recipient_id,
                    error
                );
                if !payload_kind.is_transient() {
                    let _ = self
                        .storage
                        .update_message_status(&message_id, MessageStatus::Pending);
                }
                self.events.emit(CoreEvent::MessageStatusChanged {
                    message_id,
                    status: "pending".into(),
                });
                return false;
            }
        };

        // Владелец 2026-10-29: повтор уже удержанного сообщения был пустой
        // операцией (duplicate -> relay_inserted=false -> ни брокеру, ни соседям
        // ничего не предлагалось). Автоматическая досылка звала send_message и
        // получала false, не делая ничего, а доставку двигал только собственный
        // медленный круг ядра. Смена аватарки такого не знала: она уходит новой
        // публикацией на каждый чих и потому видна сразу.
        let mut already_retained = false;
        let relay_inserted = match self.relay_queue.as_ref() {
            Some(queue) if refresh_retention && !queue.can_refresh_own(&prepared.message) => {
                tracing::warn!(
                    "MESH origin: explicit retry refused because {} is held as a foreign relay",
                    message_id
                );
                false
            }
            Some(queue) if queue.contains(&message_id) && !refresh_retention => {
                tracing::info!(
                    "MESH origin: offline relay {} already retained for {} — offering again",
                    message_id,
                    recipient_id
                );
                already_retained = true;
                false
            }
            Some(queue) => {
                // M8-B/C: durable encrypted custody собственного offline relay
                // persist-ится ДО enqueue. Если store недоступен/отклоняет —
                // честно не заявляем локальное retention (Outbox/Room retry при
                // этом сохраняются).
                let durable_admitted = if payload_kind.is_transient() {
                    // На диск не пишем: сигнал живёт минуты (см. TTL выше), а
                    // RAM-копии достаточно, чтобы предложить его брокеру.
                    tracing::debug!(
                        "MESH origin: {} — служебное ({}), durable-хранилище не занимаем",
                        message_id,
                        payload_kind.as_str()
                    );
                    true
                } else {
                    match self.relay_custody.as_ref() {
                        Some(custody) => {
                            let now_durable = crate::network::relay_queue::utc_now_ms();
                            let stored = if refresh_retention {
                                custody.store.refresh_encrypted(
                                    &*custody.keys,
                                    &prepared.message,
                                    now_durable,
                                )
                            } else {
                                custody.store.store_encrypted(
                                    &*custody.keys,
                                    &prepared.message,
                                    now_durable,
                                )
                            };
                            match stored {
                                Ok(_) => true,
                                Err(e) => {
                                    tracing::warn!(
                                        "MESH origin: durable store failed for {}: {}",
                                        message_id,
                                        e
                                    );
                                    false
                                }
                            }
                        }
                        None => true, // RAM-only режим: legacy поведение
                    }
                };

                if !durable_admitted {
                    false
                } else {
                    // Владелец 2026-10-07: это СВОЁ сообщение — своя переписка.
                    // enqueue_own не подчиняется чужим лимитам: переполненная
                    // пересылка для других узлов не может отказать абоненту.
                    let enqueued = if refresh_retention {
                        queue.refresh_own_returning_coalesced(prepared.message)
                    } else {
                        queue.enqueue_own_returning_coalesced(prepared.message)
                    };
                    match enqueued {
                        Ok((inserted, coalesced_ids)) => {
                            if !coalesced_ids.is_empty() {
                                if let Some(custody) = self.relay_custody.as_ref() {
                                    for stale_id in &coalesced_ids {
                                        let _ = custody.store.remove_encrypted(stale_id);
                                    }
                                }
                                for stale_id in &coalesced_ids {
                                    let peers = self.custody_offers.take_offered_peers(stale_id);
                                    self.custody_offers.remove(stale_id);
                                    for peer in &peers {
                                        let _ = self
                                            .custody_hold
                                            .queue_outbound(peer, drop_payload(stale_id));
                                    }
                                }
                            }
                            if inserted {
                                tracing::info!(
                                    "MESH origin: retained offline relay {} for {} at hop 0 (своё)",
                                    message_id,
                                    recipient_id
                                );
                                // K5-1: переписку предлагаем соседям по прямому каналу
                                // (мимолётные сигналы и файловые пакеты хранителям не сдаём).
                                if !payload_kind.is_transient() {
                                    if let Some(held) = held_from_envelope(
                                        &prepared.envelope,
                                        crate::storage::models::now_ms(),
                                    ) {
                                        if self.custody_offers.enqueue(held) {
                                            tracing::info!(
                                                "CUSTODY K5: {} queued for neighbour custody",
                                                message_id
                                            );
                                        }
                                    }
                                }
                                true
                            } else {
                                if !payload_kind.is_transient() {
                                    if let Some(custody) = self.relay_custody.as_ref() {
                                        let _ = custody.store.remove_encrypted(&message_id);
                                    }
                                }
                                tracing::info!(
                                    "MESH origin: offline relay {} not inserted (duplicate/hop limit)",
                                    message_id
                                );
                                false
                            }
                        }
                        Err(error) => {
                            if !payload_kind.is_transient() {
                                if let Some(custody) = self.relay_custody.as_ref() {
                                    let _ = custody.store.remove_encrypted(&message_id);
                                }
                            }
                            // Отказ здесь означал бы «своё сообщение не удержано»
                            // — противоречие правилу «свои всегда первостепенны».
                            // Практически недостижимо (свой запас 1000 на узел),
                            // поэтому пишем отдельно и заметно.
                            tracing::warn!(
                                "MESH origin: СВОЁ сообщение не удержано {} для {}: {}",
                                message_id,
                                recipient_id,
                                error
                            );
                            false
                        }
                    }
                }
            }
            None => {
                tracing::warn!(
                    "MESH origin: relay queue unavailable for offline message {}",
                    message_id
                );
                false
            }
        };

        if relay_inserted {
            // Preserve the legacy same-LAN retry queue during rollout. It is populated only once,
            // after RelayQueue dedup admitted this msg_id, so Kotlin retries do not multiply it.
            // Transient service/file frames are excluded so they do not bloat legacy RAM/MQTT.
            if !payload_kind.is_transient() {
                if let (Some(queue), Some(rt)) = (&self.message_queue, &self.runtime) {
                    use sha2::{Digest, Sha256};
                    let mut recipient_hasher = Sha256::new();
                    recipient_hasher.update(recipient_id.as_bytes());
                    let recipient_hash = recipient_hasher.finalize();
                    let mut recipient_key = [0u8; 32];
                    recipient_key.copy_from_slice(&recipient_hash);

                    let mut message_hasher = Sha256::new();
                    message_hasher.update(message_id.as_bytes());
                    let message_hash = message_hasher.finalize();
                    let mut message_key = [0u8; 16];
                    message_key.copy_from_slice(&message_hash[..16]);

                    let legacy_payload =
                        format!("{}|{}|{}|{}", sender_id, message_id, chat_id, text);
                    let queued = crate::network::message_queue::QueuedMessage::new(
                        message_key,
                        recipient_key,
                        legacy_payload.into_bytes(),
                    );
                    let queue = Arc::clone(queue);
                    let enqueue_result = rt.block_on(async move {
                        if refresh_retention {
                            while queue.remove_message(&recipient_key, &message_key).await {}
                        }
                        queue.enqueue(queued).await
                    });
                    if let Err(error) = enqueue_result {
                        tracing::warn!(
                            "MESH origin: legacy retry queue rejected {}: {}",
                            message_id,
                            error
                        );
                    }
                }
            }

            if !self.external_transport_allowed() {
                // The bounded direct-search window is still active. The
                // ciphertext is retained in RelayQueue/RelayStore and the
                // persistent MQTT/WSS session will receive the command as soon
                // as that window ends, even if another direct peer is alive.
                self.peer_exchange.wake();
                tracing::info!("MESH origin: kept {} in local custody; external publish deferred during direct search", message_id);
            } else {
                match self.mqtt_outbound_tx.as_ref() {
                    Some(sender) => match sender.try_send(MqttOutboundCommand::MeshRelay {
                        recipient: recipient_id.clone(),
                        // clone: конверт нужен и повторной досылке ниже.
                        envelope: prepared.envelope.clone(),
                        message_id: message_id.clone(),
                        legacy_redelivery: false,
                    }) {
                        Ok(()) => tracing::info!(
                            "MESH origin: offline relay command accepted {} for {}",
                            message_id, recipient_id
                        ),
                        Err(tokio::sync::mpsc::error::TrySendError::Full(_)) => tracing::warn!(
                            "MESH origin: outbound command queue full for {}; retained locally",
                            message_id
                        ),
                        Err(tokio::sync::mpsc::error::TrySendError::Closed(_)) => tracing::warn!(
                            "MESH origin: outbound command queue closed for {}; retained locally",
                            message_id
                        ),
                    },
                    None => tracing::warn!(
                        "MESH origin: MQTT outbound channel unavailable for {}; retained locally",
                        message_id
                    ),
                }
            }
        }

        if already_retained {
            // Своё сообщение, которое уже лежит в очереди, обязано быть
            // предложено снова: иначе повтор ничего не делает. Досылка
            // идемпотентна по message_id (на приёме durable tombstone), поэтому
            // повторная публикация не даёт дублей в переписке.
            self.peer_exchange.wake();
            if self.external_transport_allowed() {
                match self.mqtt_outbound_tx.as_ref() {
                    Some(sender) => {
                        let offered = sender
                            .try_send(MqttOutboundCommand::MeshRelay {
                                recipient: recipient_id.clone(),
                                envelope: prepared.envelope.clone(),
                                message_id: message_id.clone(),
                                legacy_redelivery: true,
                            })
                            .is_ok();
                        tracing::info!(
                            "MESH origin: re-offered retained {} for {} queued={}",
                            message_id,
                            recipient_id,
                            offered
                        );
                    }
                    None => tracing::warn!(
                        "MESH origin: re-offer skipped for {}: outbound channel unavailable",
                        message_id
                    ),
                }
            }
        }

        // Адрес в конверте (владелец, 2026-09-19): прямой путь не вышел -
        // расскажем получателю свой свежий адрес тем же брокерным путём,
        // что и само сообщение. Получатель (новая сборка) запишет адрес
        // сразу и ответит напрямую; старые сборки кадр молча пропустят.
        // Только для пользовательской переписки, чтобы фоновые служебные
        // сигналы не удваивали публикацию дополнительным `ppres-` кадром.
        if is_user_correspondence {
            let my_addr = *self.public_addr.lock().unwrap();
            let addr_text = my_addr.map(|a| a.to_string()).unwrap_or_default();
            let now_ms = crate::storage::models::now_ms();
            // Задача 86: тот же адрес тому же получателю повторялся на
            // каждый повтор сообщения — получатель видел поток «свежих»
            // подсказок про уже известное и нестарое. Порог: сменился
            // адрес или прошло 5 минут — подсказка уходит снова.
            if ppres_hint_due(&self.ppres_last_sent, &recipient_id, &addr_text, now_ms) {
                let ppres = crate::network::presence_scope::direct_presence_payload(
                    &sender_id,
                    &self.config.display_name,
                    my_addr.map(|a| a.to_string()).as_deref(),
                    my_addr.is_some(),
                    now_ms,
                );
                if let Some(outbound) = self
                    .mqtt_outbound_tx
                    .as_ref()
                    .filter(|_| self.external_transport_allowed())
                {
                    let queued = outbound
                        .try_send(MqttOutboundCommand::MeshRelay {
                            recipient: recipient_id.clone(),
                            envelope: ppres,
                            message_id: format!("ppres-{}", message_id),
                            legacy_redelivery: false,
                        })
                        .is_ok();
                    if queued {
                        note_ppres_hint_sent(
                            &self.ppres_last_sent,
                            &recipient_id,
                            &addr_text,
                            now_ms,
                        );
                    }
                    tracing::info!(
                        "MESH origin: address-in-envelope ppres to {} queued={}",
                        recipient_id,
                        queued
                    );
                }
            }
        }

        let final_status = if direct_send_ok {
            MessageStatus::Sent
        } else {
            MessageStatus::Pending
        };
        if !payload_kind.is_transient() {
            let _ = self
                .storage
                .update_message_status(&message_id, final_status);
        }
        self.events.emit(CoreEvent::MessageStatusChanged {
            message_id,
            status: if direct_send_ok { "sent" } else { "queued_offline" }.into(),
        });
        direct_send_ok
    }
    /// Bounded snapshot for reconciling a Room ACK committed before a crash.
    /// Only IDs of this origin's current in-memory relay entries are returned.
    pub fn own_relay_message_ids(&self) -> Vec<String> {
        self.relay_queue.as_ref().map_or_else(Vec::new, |q| q.own_message_ids())
    }

    /// Снять все резервные обязательства по доставленному сообщению.
    ///
    /// Один и тот же выход для двух путей: прямая отправка, которая только
    /// что подтвердила приём стрима, и квитанция доставки от приложения.
    /// Раньше их было два разных: прямой успех не снимал ничего, поэтому
    /// доставленная строка продолжала предлагаться соседям «на всякий случай»
    /// (владелец 2026-11-15).
    ///
    /// Снимается и память, и durable-копия, и предложения держателям K5: без
    /// последнего «резерв» живёт у соседа до истечения срока, хотя доставка
    /// закрыта.
    fn release_delivered(&self, message_id: &str) -> bool {
        let Some(node_id) = self.node_id() else { return false; };
        let removed = super::mesh_cleanup::confirmed_local(
            self.relay_queue.as_deref(), self.relay_custody.as_deref(), &node_id, message_id,
        );
        // K5 holders may have accepted a transport stream without the app
        // storing it. Drop hints are sent only after delivery is settled.
        let peers = self.custody_offers.take_offered_peers(message_id);
        self.custody_offers.remove(message_id);
        for peer in &peers {
            if !self.custody_hold.queue_outbound(peer, drop_payload(message_id)) {
                tracing::warn!("CUSTODY K5: drop hint queue full; held copy expires normally");
            }
        }
        removed || !peers.is_empty()
    }

    /// Android calls this only after its outgoing delivery status is committed.
    /// Legacy mesh receipts alone never enter this cleanup path.
    pub fn confirm_message_delivered(&self, message_id: &str) -> bool {
        self.release_delivered(message_id)
    }

    /// Прямая отправка через общий QUIC-endpoint (K1).
    ///
    /// До v11.70.24 здесь на КАЖДОЕ сообщение создавался новый endpoint
    /// (новый сокет + сертификат + рукопожатие TLS) и вызывающий поток ждал
    /// до 10 с под `block_on`. Теперь кадр уходит в `DirectTransport`:
    /// соединение берётся из пула (или открывается один раз и живёт с
    /// keep-alive), а поток ждёт ответ не дольше `DIRECT_SEND_BUDGET`.
    ///
    /// `true` = получатель подтвердил приём стрима (семантика прежняя).
    fn send_via_quic(
        &self,
        peer_id: &str,
        addr: Option<SocketAddr>,
        payload: String,
        allow_online_helper: bool,
    ) -> bool {
        let transport = self.direct.lock().unwrap().clone();
        let Some(transport) = transport else {
            tracing::warn!("QUIC send to {} skipped: direct transport is down", peer_id);
            return false;
        };
        tracing::info!("QUIC send start to {} at {:?} ({} bytes)", peer_id, addr, payload.len());
        let bytes = payload.into_bytes();
        let sent = transport.send_blocking(peer_id, addr, bytes.clone());
        if sent { return true; }
        self.peer_exchange.note_route_failure(peer_id, addr, crate::storage::models::now_ms());
        if !allow_online_helper {
            return false;
        }
        self.send_with_helper(&transport, peer_id, &bytes, true)
    }

    /// F4: an exporter-bound C1 session is used only for a v2-capable contact whose exact
    /// Ed25519 key is already pinned by direct signed peer exchange. This method deliberately has
    /// no helper/relay fallback: returning false lets the caller take the established F3 path.
    fn send_file_via_authenticated_session(
        &self,
        peer_id: &str,
        addr: Option<SocketAddr>,
        frame: &FileFrameV1,
    ) -> bool {
        let (Some(owner), Some(remote_address), Some(runtime)) = (
            self.file_session_owner.as_ref(),
            addr,
            self.runtime.as_ref(),
        ) else {
            tracing::info!("F4: sender prerequisites unavailable; using F3 fallback");
            return false;
        };
        let Some(ed25519_public_key) = self.peer_exchange.pinned_key(peer_id) else {
            tracing::info!("F4: no pinned direct identity for {}; using F3 fallback", peer_id);
            return false;
        };
        let target = match FileSessionTarget::new(
            FileSessionPeer {
                node_id: peer_id.to_owned(),
                ed25519_public_key,
            },
            remote_address,
        ) {
            Ok(target) => target,
            Err(error) => {
                tracing::info!("F4: invalid target for {}; using F3 fallback: {}", peer_id, error);
                return false;
            }
        };
        let owner = Arc::clone(owner);
        let handle = runtime.handle().clone();
        let now_ms = crate::storage::models::now_ms();
        let result = std::thread::scope(|scope| {
            scope
                .spawn(|| handle.block_on(owner.send_chunk(&target, frame, now_ms)))
                .join()
        });
        match result {
            Ok(Ok(())) => {
                tracing::info!("F4: durable authenticated range ACKed by {}", peer_id);
                true
            }
            Ok(Err(error)) => {
                // A refusal can mean N-1 or a stale direct capability. Do not poison address
                // reachability here: the F3 fallback below remains valid for that same address.
                tracing::info!("F4: session to {} unavailable; using F3 fallback: {}", peer_id, error);
                false
            }
            Err(_) => {
                tracing::warn!("F4: sender worker panicked; using F3 fallback");
                false
            }
        }
    }

    /// K3: бинарный кадр файла уходит стримом с приоритетом данных.
    fn send_file_via_quic(
        &self,
        peer_id: &str,
        addr: Option<SocketAddr>,
        frame: Vec<u8>,
    ) -> bool {
        let transport = self.direct.lock().unwrap().clone();
        let Some(transport) = transport else {
            tracing::warn!("FILE CHUNK to {} skipped: direct transport is down", peer_id);
            return false;
        };
        let sent = transport.send_file_blocking(peer_id, addr, frame.clone());
        if sent { return true; }
        self.peer_exchange.note_route_failure(peer_id, addr, crate::storage::models::now_ms());
        self.send_with_helper(&transport, peer_id, &frame, false)
    }

    /// Попросить у получателя его подписанную identity брокером.
    ///
    /// Зачем отдельный путь. Помощная доставка требует
    /// `directory.helper_identity(&recipient)` — подписанные claims с
    /// неистёкшей арендой. До этого они приходили только прямым подписанным
    /// обменом (QUIC) или чужим `Introduction`. Под VPN STUN/UDP мертвы, MQTT
    /// жив — и без этого запроса узел навсегда остаётся с
    /// `route_unavailable reason=recipient_identity`, а своя очередь стоит.
    ///
    /// `true` = запрос только что поставлен в очередь. Остальные исходы
    /// (`identity уже есть`, `недавно спрашивали`, `нет канала`) дают `false`:
    /// вызывающий не должен на них рассчитывать.
    fn request_recipient_identity(&self, recipient: &str, diagnostics: bool) -> bool {
        let Some(outbound) = self
            .mqtt_outbound_tx
            .as_ref()
            .filter(|_| self.external_transport_allowed())
        else {
            if diagnostics {
                tracing::info!("IDENTITY: broker request skipped for {}: no channel", recipient);
            }
            return false;
        };
        let Some(own_id) = self.node_id_str.as_deref() else {
            return false;
        };
        let now = crate::storage::models::now_ms();
        let Some(payload) = Self::identity_request_due(self.peer_exchange.as_ref(), own_id, recipient, now)
        else {
            if diagnostics {
                tracing::info!("IDENTITY: broker request not needed yet for {}", recipient);
            }
            return false;
        };
        // Тот же MeshRelay, что носит ppres: кадр публикуется в тему
        // получателя, а не остаётся в нашей. Префикс `pidreq-` пропускает его
        // мимо очереди пересылки (см. отбор в обработчике MeshRelay).
        let queued = outbound
            .try_send(MqttOutboundCommand::MeshRelay {
                recipient: recipient.to_string(),
                envelope: payload,
                message_id: format!("pidreq-{}", recipient),
                legacy_redelivery: false,
            })
            .is_ok();
        if diagnostics {
            tracing::info!("IDENTITY: broker request for {} queued={}", recipient, queued);
        }
        queued
    }

    /// Пора ли просить identity этого узла — и с каким телом.
    ///
    /// `None` означает «не надо»: identity уже есть и жива, или запрос ушёл
    /// меньше [`crate::network::peer_exchange::IDENTITY_ASK_INTERVAL_MS`] назад
    /// и мы ждём ответа. `Some(payload)` — запрос можно отправлять прямо сейчас;
    /// ожидание с выданным nonce уже отмечено, так что следующий вызов молчит,
    /// а ответ без этого nonce принят не будет.
    #[must_use]
    fn identity_request_due(
        directory: &PeerExchange,
        own_id: &str,
        recipient: &str,
        now: i64,
    ) -> Option<String> {
        if !directory.needs_identity(recipient, now) {
            return None;
        }
        let nonce = crate::network::identity_exchange::new_nonce();
        if !directory.note_identity_asked(recipient, &nonce, now) {
            return None;
        }
        Some(crate::network::identity_exchange::request_payload(own_id, &nonce))
    }

    /// Online transit does not enable disk custody. True means the RECIPIENT signed
    /// acceptance after end-to-end decryption, not that an intermediate stream was written.
    fn send_with_helper(
        &self,
        transport: &DirectTransport,
        recipient: &str,
        bytes: &[u8],
        diagnostics: bool,
    ) -> bool {
        use crate::network::helper_delivery::{
            hedged_delivery_observed, ReserveTrigger, HELPER_DELIVERY_BUDGET, HELPER_HEDGE_DELAY,
        };

        // Detailed events are deliberately limited to ordinary messages. File chunks can be
        // frequent; their established transfer diagnostics remain the source of truth.
        if diagnostics {
            tracing::info!("ONLINE_HELPER event=attempt_started cause=direct_send_failed");
        }
        let Some(runtime) = self.runtime.as_ref() else {
            if diagnostics {
                tracing::info!("ONLINE_HELPER event=route_unavailable reason=runtime");
            }
            return false;
        };
        let Some(identity) = crate::crypto::signing_identity::installed_signing_identity()
            .filter(|i| Some(i.legacy_routing_node_id()) == self.node_id_str.as_deref())
        else {
            if diagnostics {
                tracing::info!("ONLINE_HELPER event=route_unavailable reason=identity");
            }
            return false;
        };
        // Получателю нужна его подписанная identity, а прямых путей под VPN нет.
        // Просим её брокером ЗАРАНЕЕ, до сборки пакета: ответ придёт следующим
        // кадром (и тогда следующая попытка отправит сообщение), а не в этой.
        // Если запрос уже ушёл и ответа ещё нет, повторять подготовку незачем:
        // отчёт CUBOT KINGKONG 9 (2026-11-25 03:15) — 4 попытки за 5 минут с
        // шагом 20-42 с, каждая перебирала 32 помощника, проверяла их живые
        // соединения и слала пробы двум из них, а кончалась
        // `route_unavailable reason=recipient_identity` за 0 мс и 0 ног.
        {
            let now = crate::storage::models::now_ms();
            if self.peer_exchange.identity_ask_pending(recipient, now) {
                if diagnostics {
                    tracing::info!("ONLINE_HELPER event=attempt_skipped reason=identity_pending");
                }
                return false;
            }
        }
        self.request_recipient_identity(recipient, diagnostics);
        let transport = transport.clone();
        let directory = Arc::clone(&self.peer_exchange);
        let assistance = Arc::clone(&self.peer_assistance);
        let recipient = recipient.to_string();
        let bytes = bytes.to_vec();
        let (tx, rx) = std::sync::mpsc::sync_channel(1);
        let started_at = std::time::Instant::now();
        // The FFI caller waits outside the runtime. Both helper legs run on the
        // existing runtime, never in newly-created blocking worker threads.
        let task = runtime.spawn(async move {
            // Keep admission outside the timed future so its deadline can record a
            // conservative route observation before the guard releases the attempt.
            let mut pending_guard = None;
            let mut attempt_id = None;
            let result = tokio::time::timeout(HELPER_DELIVERY_BUDGET, async {
                let now = crate::storage::models::now_ms();
                let mut helpers = Vec::new();
                // A fresh directory lease is not proof that the connection is still alive.
                // Search a bounded neighbourhood before choosing two pooled-only routes.
                // Кандидаты в помощники: подписанные identity из каталога.
                //
                // Раньше здесь стоял фильтр `transport.has_connection(&peer)` —
                // «помогать может только тот, с кем УЖЕ открыт прямой канал».
                // Под NAT (отчёт Samsung SM-G9980, 2026-12-05: `подтверждённых
                // прямых соседей 0` при живом брокере) такого канала нет ни с
                // кем, поэтому фильтр отбрасывал ВСЕХ: `candidates selected=0` →
                // `no_candidates` → `not_prepared`, четыре раза за сессию.
                // При этом `DirectTransport::send_bound` принимает `addr:
                // Option<SocketAddr>` и сам открывает канал, когда адрес известен,
                // так что требование «сначала соединение» было искусственным.
                //
                // Риск ограничен: нога всё равно проверяет ответ подписью
                // получателя, а `helpers()` отдаёт проверенных соседей первыми.
                for helper in directory.helpers(now).into_iter().filter(|h|
                    h.identity.claims.node_id != recipient && h.identity.claims.node_id != identity.legacy_routing_node_id()
                ).take(32) {
                    let peer = helper.identity.claims.node_id;
                    // Уже открытый канал — лучший случай; подсказка из брокера
                    // без адреса — тоже кандидат, иначе под NAT очередь стоит.
                    let reachable = transport.has_connection(&peer).await
                        || helper.endpoint.port() != 0;
                    if reachable {
                        helpers.push(peer);
                    }
                }
                assistance.order_helpers(&recipient, &mut helpers);
                helpers.truncate(2);
                if diagnostics {
                    tracing::info!("ONLINE_HELPER event=candidates selected={}", helpers.len());
                }
                if helpers.is_empty() {
                    if diagnostics {
                        tracing::info!("ONLINE_HELPER event=no_candidates");
                    }
                    directory.wake();
                    return false;
                }
                // Introduce both endpoints even when we already know the recipient key.
                // This probes in the background without replaying the in-flight payload.
                // Existing per-target cooldown and authenticated probe budgets still apply.
                if let Some(operation) = assistance.connect_request(&recipient, now) {
                    for peer in &helpers {
                        Self::spawn_assist_send(transport.clone(), Arc::clone(&identity), peer.clone(), operation.clone());
                    }
                }
                let Some(target) = directory.helper_identity(&recipient, now) else {
                    if diagnostics {
                        tracing::info!("ONLINE_HELPER event=route_unavailable reason=recipient_identity");
                    }
                    directory.wake();
                    return false;
                };
                let Some((operation, receipt, packet_id)) = assistance.prepare_relay(&identity, &target, &bytes, now) else {
                    if diagnostics {
                        tracing::info!("ONLINE_HELPER event=relay_packet_rejected");
                    }
                    return false;
                };
                pending_guard = Some(assistance.pending_guard(packet_id));
                attempt_id = Some(packet_id);
                hedged_delivery_observed(
                    helpers.len(),
                    receipt,
                    |leg| {
                        let peer = helpers[leg].clone();
                        let destination = peer.clone();
                        let operation = operation.clone();
                        let identity = Arc::clone(&identity);
                        let transport = transport.clone();
                        let assistance = Arc::clone(&assistance);
                        async move {
                            if diagnostics {
                                tracing::info!("ONLINE_HELPER event=leg_started slot={}", leg + 1);
                            }
                            let declined = assistance.leg_started(packet_id, &peer, (leg + 1) as u8);
                            let factory: BoundFrameFactory = Arc::new(move |binding, _| peer_assistance::encode(
                                &identity, &destination, operation.clone(), binding, crate::storage::models::now_ms()));
                            // None forbids new arbitrary dials: only the existing peer channel.
                            let written = transport.send_bound(&peer, None, factory).await;
                            assistance.leg_written(packet_id, &peer, written);
                            if diagnostics {
                                tracing::info!(
                                    "ONLINE_HELPER event=leg_write slot={} result={}",
                                    leg + 1,
                                    if written { "success" } else { "failed" },
                                );
                            }
                            if !written { return false; }
                            // A signed refusal makes this leg fail now, so the reserve starts immediately.
                            // Without refusal/receipt this stays pending until the shared deadline.
                            match declined {
                                Some(declined) => match declined.await {
                                    Ok(()) => false,
                                    Err(_) => std::future::pending::<bool>().await,
                                },
                                None => true,
                            }
                        }
                    },
                    HELPER_HEDGE_DELAY,
                    HELPER_DELIVERY_BUDGET,
                    |trigger| {
                        if diagnostics {
                            let trigger = match trigger {
                                ReserveTrigger::PrimaryFailed => "primary_failed",
                                ReserveTrigger::HedgeDelayElapsed => "hedge_delay",
                            };
                            tracing::info!("ONLINE_HELPER event=reserve_started trigger={}", trigger);
                        }
                    },
                ).await
            }).await.unwrap_or(false);
            if diagnostics {
                let outcome = if result {
                    "receipt_verified"
                } else if attempt_id.is_some() {
                    "no_receipt"
                } else {
                    "not_prepared"
                };
                tracing::info!(
                    "ONLINE_HELPER event=attempt_result outcome={} elapsed_ms={}",
                    outcome,
                    started_at.elapsed().as_millis(),
                );
            }
            if !result {
                if let Some(id) = attempt_id { assistance.finish_timeout(id); }
            }
            drop(pending_guard);
            let _ = tx.try_send(result);
        });
        match rx.recv_timeout(crate::network::direct_transport::DIRECT_SEND_BUDGET) {
            Ok(accepted) => accepted,
            Err(_) => {
                task.abort();
                if diagnostics {
                    tracing::info!(
                        "ONLINE_HELPER event=attempt_result outcome=local_wait_timeout elapsed_ms={}",
                        started_at.elapsed().as_millis(),
                    );
                }
                false
            }
        }
    }

    pub fn receive_message(
        &self,
        message_id: String,
        chat_id: String,
        sender_id: String,
        encrypted_text: String,
        timestamp: i64,
    ) {
        let text = match self.crypto.decrypt(&encrypted_text, &sender_id) {
            Some(bytes) => String::from_utf8(bytes).unwrap_or(encrypted_text.clone()),
            None => encrypted_text,
        };

        let _ = self.storage.save_message(
            message_id.clone(),
            chat_id.clone(),
            sender_id.clone(),
            text.clone(),
        );

        self.events.emit(CoreEvent::MessageReceived {
            message_id,
            chat_id,
            sender_id,
            text,
            timestamp,
        });
    }

    pub fn mark_message_read(&self, message_id: &str) -> bool {
        let result = self
            .storage
            .update_message_status(message_id, MessageStatus::Read);

        if result.is_ok() {
            self.events.emit(CoreEvent::MessageStatusChanged {
                message_id: message_id.to_string(),
                status: "read".into(),
            });
        }

        result.is_ok()
    }

    pub fn poll_event(&self) -> Option<CoreEvent> {
        self.events.poll()
    }

    pub fn events_handle(&self) -> Arc<EventBus> {
        Arc::clone(&self.events)
    }

    pub fn drain_events(&self) -> Vec<CoreEvent> {
        let evts = self.events.drain();
        if !evts.is_empty() {
            tracing::info!("drain_events: {} events: {:?}", evts.len(),
                evts.iter().map(|e| e.event_type()).collect::<Vec<_>>());
        }
        evts
    }

    pub fn pending_events(&self) -> usize {
        self.events.len()
    }

    pub fn get_chats(&self) -> Vec<crate::storage::models::Chat> {
        self.storage.get_all_chats()
    }

    pub fn get_messages(
        &self,
        chat_id: &str,
        limit: usize,
    ) -> Vec<crate::storage::models::Message> {
        self.storage.get_messages(chat_id, limit)
    }

    pub fn create_chat(&self, chat_id: String) -> bool {
        self.storage.create_direct_chat(chat_id).is_ok()
    }

    pub fn add_contact(&self, user_id: String, display_name: String) -> bool {
        self.storage.save_user(user_id, display_name, false).is_ok()
    }

    /// Independent owner policy for new online transit; existing routes can drain.
    pub fn configure_online_helper(&self, enabled: bool, routes: u32, bytes: u32, relays: u32) -> bool {
        self.peer_assistance.set_policy(enabled, routes, bytes, relays);
        true
    }

    /// K4-1: «свои» для presence - контакты и участники моих групп.
    ///
    /// Их ядро знает и обслуживает лично (прямой канал), а в общий топик
    /// брокера пишет только редкий маяк, когда узлов в сети много. В
    /// маленькой сети список ни на что не влияет: рассылка идёт как раньше.
    /// Возвращает, сколько узлов принято (себя и пустые строки отбрасываем).
    /// K5-1: разрешить или запретить держать чужие сообщения.
    ///
    /// По умолчанию кастодия выключена: телефон не занимает место чужими
    /// сообщениями без согласия владельца. Включённая кастодия означает, что
    /// мы держим копии для «своих» (контакты, участники групп) и отдаём их,
    /// когда получатель появится в сети.
    pub fn set_custody_enabled(&mut self, enabled: bool) -> bool {
        self.custody_enabled
            .store(enabled, std::sync::atomic::Ordering::Relaxed);
        tracing::info!(
            "CUSTODY K5: neighbour custody {}",
            if enabled { "enabled" } else { "disabled" }
        );
        enabled
    }

    /// K5-2: разрешение владельца на файловую кастодию и файл склада.
    ///
    /// Как и у сообщений (K5-1), по умолчанию выключено: телефон не занимает
    /// место чужими кусками файлов без согласия владельца. Включённая
    /// кастодия означает, что мы держим зашифрованные куски файлов «своих» и
    /// отдаём их, когда получатель появится в сети, а автору отвечаем
    /// подписанной квитанцией. Пустой путь - склад только в памяти.
    ///
    /// Вызывать можно до и после `start()`: склад открывается при первой
    /// надобности, поэтому выключенная кастодия не создаёт файл базы вовсе.
    pub fn set_file_custody_enabled(&mut self, enabled: bool, db_path: String) -> bool {
        let accepted = self.file_custody.enable(enabled, db_path);
        tracing::info!(
            "FILE CUSTODY K5: file custody {}",
            if enabled { "enabled" } else { "disabled" }
        );
        accepted
    }

    /// K5-2: сколько места занимает чужое (для настроек приложения).
    pub fn file_custody_usage_bytes(&self) -> u64 {
        self.file_custody.usage_bytes()
    }

    /// K5-2: отдать кусок файла соседям на хранение.
    ///
    /// Кусок - тот же, что уходит прямым каналом (`send_file_chunk`): байты
    /// уже зашифрованы ключом файла, ядро их не читает и ключей не видит.
    /// `false` = предложение не принято (кастодия выключена, нет установленной
    /// личности подписи или кусок не прошёл проверку формы) - вызывающему не
    /// нужно ждать доставки.
    #[allow(clippy::too_many_arguments)]
    pub fn offer_file_chunk_for_custody(
        &self,
        recipient_id: String,
        transfer_id_hex: String,
        chunk_index: u64,
        chunk_offset: u32,
        ciphertext_chunk_len: u32,
        ciphertext: Vec<u8>,
    ) -> bool {
        if !self.file_custody.is_enabled() {
            tracing::info!("FILE CUSTODY K5: custody is off, chunk not offered");
            return false;
        }
        let Some(our_id) = self.node_id_str.clone() else {
            tracing::warn!("FILE CUSTODY K5: engine is not started, chunk not offered");
            return false;
        };
        // Куски подписываются личностью устройства (той же, что подписывает
        // направленные приглашения): без неё квитанции не будет, а брать
        // кусок без квитанции никто не станет.
        let Some(signer) = crate::crypto::signing_identity::installed_signing_identity() else {
            tracing::info!("FILE CUSTODY K5: no signing identity, chunk not offered");
            return false;
        };
        let custody_key: [u8; ED25519_PUBLIC_KEY_SIZE] = match signer.public_key().try_into() {
            Ok(key) => key,
            Err(_) => return false,
        };
        let Some(transfer_id) = hex_to_transfer_id(&transfer_id_hex) else {
            return false;
        };
        let frame = match FileFrameV1::ChunkData(FileChunkDataV1 {
            transfer_id,
            chunk_index,
            chunk_offset,
            ciphertext_chunk_len,
            ciphertext,
        })
        .encode()
        {
            Ok(frame) => frame,
            Err(error) => {
                tracing::warn!("FILE CUSTODY K5: chunk for {} is invalid: {}", recipient_id, error);
                return false;
            }
        };
        let expires_at_ms = crate::storage::models::now_ms() + MAX_FILE_CUSTODY_TTL_MS;
        let Some(unit) = FileCustodyUnit::from_parts(
            &our_id,
            custody_key,
            &recipient_id,
            expires_at_ms,
            frame,
        ) else {
            tracing::warn!(
                "FILE CUSTODY K5: chunk for {} did not pass the frame check",
                recipient_id
            );
            return false;
        };
        let queued = self.file_custody.offers.enqueue(unit.clone());
        tracing::info!(
            "FILE CUSTODY K5: chunk {} for {} queued for neighbour custody: {}",
            unit.unit_id,
            unit.recipient_node_id,
            queued
        );
        queued
    }

    /// K4-3: свой MQTT-брокер из настроек приложения.
    ///
    /// Встраивать можно до `start()`: адрес читается, когда поднимается
    /// MQTT-сессия. `true` - адрес принят (`host:port`, можно с `mqtt://`).
    pub fn set_own_broker(&mut self, text: String) -> bool {
        self.set_own_broker_with(text, crate::network::mqtt_transport::note_broker_settings_changed)
    }

    /// Проверить, отвечает ли брокер по этому адресу СЕЙЧАС.
    ///
    /// Нужно кнопке «Проверить» в настройках: человек вписывает свой сервер и
    /// до сохранения видит, что там действительно MQTT (а не опечатка или
    /// закрытый порт). Проверка идёт тем же кодом, что и выбор брокера при
    /// старте (`multi_broker::probe_broker`), поэтому «проверка прошла» и
    /// «брокер будет выбран» — одно и то же условие.
    ///
    /// Блокирующая: вызывать из фоновой нитки (в приложении это IO-диспетчер).
    pub fn probe_broker_address(&self, text: String) -> bool {
        let Some((host, port)) =
            crate::network::multi_broker::parse_broker_endpoint(&text)
        else {
            return false;
        };
        let runtime = match tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
        {
            Ok(runtime) => runtime,
            Err(error) => {
                tracing::warn!("MQTT OWN BROKER: probe runtime failed: {}", error);
                return false;
            }
        };
        runtime.block_on(crate::network::multi_broker::probe_broker(&host, port))
    }

    /// Свой брокер, разобранный в `(host, port)`.
    fn own_broker_endpoint(&self) -> Option<(String, u16)> {
        self.config
            .own_broker
            .as_deref()
            .and_then(crate::network::multi_broker::parse_broker_endpoint)
    }

    /// Merge a retrieved, owner-decrypted address book atomically into the
    /// running core's memory and on-disk state. Hints are NOT availability.
    pub fn import_address_book_json(&self, json: &str) -> i32 {
        if !self.is_running() { return -1; }
        match self.address_book.merge_backup_json(json) {
            Ok(added) => {
                let count = added.len() as i32;
                let mut peers = self.peer_addrs.lock().unwrap();
                for (id, addr) in added { peers.entry(id).or_insert(addr); }
                drop(peers);
                if count > 0 { self.peer_exchange.wake(); }
                count
            }
            Err(e) => {
                tracing::warn!("ADDRESS BOOK: rejected restored snapshot: {}", e);
                -1
            }
        }
    }

    pub fn set_presence_audience(&self, ids: Vec<String>) -> u32 {
        let (count, changed) = self.presence_scope.set_own_with_change(ids, self.node_id_str.as_deref());
        if changed { self.peer_exchange.wake(); }
        tracing::info!("PRESENCE K4: audience set, {} own peer(s), changed={}", count, changed);
        count as u32
    }
}

// ═══════════════════════════════════════════════════════════════════
// K3: hex-помощники APUF-кадров (крейт hex в зависимостях нет)
// ═══════════════════════════════════════════════════════════════════

/// 16 байт идентификатора передачи из строки 32 знака lowercase hex.
fn hex_to_transfer_id(hex: &str) -> Option<[u8; 16]> {
    if hex.len() != 32 {
        return None;
    }
    let mut out = [0u8; 16];
    for (slot, pair) in out.iter_mut().zip(hex.as_bytes().chunks(2)) {
        *slot = u8::from_str_radix(
            std::str::from_utf8(pair).ok()?,
            16,
        )
        .ok()?;
    }
    Some(out)
}

/// Байты как строка lowercase hex (идентификатор передачи в событии).
fn bytes_to_hex(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0f) as usize] as char);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    // Кадр предложения строит автор - в движке он нужен только тестам.
    use crate::network::file_custody_relay::offer_payload as file_offer_payload;

    #[test]
    fn legacy_mqtt_ack_is_identified_as_unauthenticated_control_data() {
        assert!(is_unauthenticated_legacy_mqtt_ack("ack|known-outgoing-id"));
        assert!(is_unauthenticated_legacy_mqtt_ack("ack|"));
        assert!(!is_unauthenticated_legacy_mqtt_ack("relay|not-an-ack"));
        assert!(!is_unauthenticated_legacy_mqtt_ack("ack-room|known-outgoing-id"));
    }

    fn make_engine() -> P2PCore {
        P2PCore::with_defaults()
    }

    fn make_running_engine() -> P2PCore {
        let mut e = make_engine();
        e.start();
        e
    }

    #[tokio::test]
    async fn tcp_delivery_emits_a_real_millisecond_timestamp() {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        use tokio::time::{timeout, Duration};

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        let events = Arc::new(EventBus::with_defaults());
        let server = tokio::spawn(P2PCore::run_tcp_connections(Arc::clone(&events), listener));
        let before = crate::storage::models::now_ms();
        let mut client = timeout(Duration::from_secs(5), tokio::net::TcpStream::connect(address))
            .await.unwrap().unwrap();
        client.write_all(b"pk_friend|tcp-test|chat|hello").await.unwrap();
        let mut ack = [0u8; 3];
        timeout(Duration::from_secs(5), client.read_exact(&mut ack)).await.unwrap().unwrap();
        let after = crate::storage::models::now_ms();
        assert_eq!(&ack, b"ACK");
        match events.poll().expect("listener must emit the message before ACK") {
            CoreEvent::MessageReceived { message_id, chat_id, sender_id, text, timestamp } => {
                assert_eq!((message_id.as_str(), chat_id.as_str(), sender_id.as_str(), text.as_str()),
                    ("tcp-test", "chat", "pk_friend", "hello"));
                assert!(timestamp >= before && timestamp <= after,
                    "TCP timestamp must be local epoch milliseconds: {timestamp}, expected {before}..={after}");
            }
            other => panic!("expected TCP message, got {other:?}"),
        }
        server.abort();
    }

    #[test]
    fn discovery_idle_sleep_stays_under_live_sample_ttl() {
        // Idle slices must refresh swarm_first.report() faster than the live
        // sample expires, or liveSwarmPeerIds() reads empty in idle and
        // Android backup/seeder/mirror fanout loses its direct targets
        // (network audit 2026-12-26: sleep was 60 s vs TTL 15 s).
        assert!(
            DISCOVERY_IDLE_REPORT_SECS * 1_000
                < crate::network::swarm_first::DIRECT_SAMPLE_TTL_MS as u64,
            "idle discovery sleep must stay under the live-sample TTL"
        );
    }

    #[test]
    fn paused_mqtt_reoffers_only_own_unexpired_ciphertext_with_remaining_ttl() {
        let now = crate::network::relay_queue::utc_now_ms();
        let queue = RelayQueue::new();
        let own = RelayMessage::new_at_ms(now - 3_000,
            "own-1".into(), "pk_b".into(), "pk_a".into(), "chat".into(), b"sealed".to_vec());
        let expiry = own.expires_at_ms;
        assert!(queue.enqueue_own(own).unwrap());
        assert!(queue.enqueue(RelayMessage::new_at_ms(now,
            "foreign-1".into(), "pk_c".into(), "pk_other".into(), "chat".into(), b"opaque".to_vec())).unwrap());
        let (ready, _) = P2PCore::pending_own_fallback(&queue, "pk_a", 0, now + 6_000);
        assert_eq!(ready.len(), 1);
        assert_eq!(ready[0].0, "own-1");
        match crate::network::wire::parse(&ready[0].2).unwrap() {
            MeshEnvelope::Relay { ttl_secs, e2e_payload, .. } => {
                assert_eq!(ttl_secs, ((expiry - now - 6_000) / 1_000) as u64);
                assert_eq!(e2e_payload, b"sealed");
            }
            other => panic!("expected existing relay wire, got {other:?}"),
        }
        assert!(P2PCore::pending_own_fallback(&queue, "pk_a", 0, expiry).0.is_empty());
        assert!(P2PCore::pending_own_fallback(&queue, "pk_other", 0, now).0.is_empty());
    }

    #[test]
    fn legacy_redelivery_uses_the_same_ciphertext_and_never_extends_expiry() {
        let now = crate::network::relay_queue::utc_now_ms();
        let mut msg = RelayMessage::new_at_ms(now, "id".into(), "pk_b".into(), "pk_a".into(), "chat".into(), b"APUSEAL1|cipher".to_vec());
        let wire = P2PCore::own_legacy_retry_wire(&msg, now).unwrap();
        assert_eq!(wire, "pk_a|id|chat|APUSEAL1|cipher");
        assert!(P2PCore::own_legacy_retry_wire(&msg, msg.expires_at_ms).is_none());
        msg.chat_scope = "bad|scope".into();
        assert!(P2PCore::own_legacy_retry_wire(&msg, now).is_none());
        msg.chat_scope = "chat".into();
        msg.e2e_payload = vec![0xff];
        assert!(P2PCore::own_legacy_retry_wire(&msg, now).is_none());
    }

    #[test]
    fn bounded_id_cache_evicts_oldest() {
        let mut entries = HashSet::new();
        let mut order = VecDeque::new();
        remember_bounded_id(&mut entries, &mut order, "m1", 2);
        remember_bounded_id(&mut entries, &mut order, "m2", 2);
        remember_bounded_id(&mut entries, &mut order, "m3", 2);

        assert!(!entries.contains("m1"));
        assert!(entries.contains("m2"));
        assert!(entries.contains("m3"));
        assert_eq!(order.len(), 2);
    }

    #[test]
    fn ppres_hint_repeats_only_after_interval_or_address_change() {
        let last: Mutex<HashMap<String, (String, i64)>> = Mutex::new(HashMap::new());
        let t0 = 1_730_000_000_000;
        // Первый раз подсказка нужна всегда.
        assert!(ppres_hint_due(&last, "pk_peer", "1.2.3.4:7777", t0));
        note_ppres_hint_sent(&last, "pk_peer", "1.2.3.4:7777", t0);
        // Тот же адрес через 5 секунд (повтор сообщения) — уже есть у получателя.
        assert!(!ppres_hint_due(&last, "pk_peer", "1.2.3.4:7777", t0 + 5_000));
        // Час спустя подсказка снова уместна.
        assert!(ppres_hint_due(&last, "pk_peer", "1.2.3.4:7777", t0 + 3_600_000));
        // Новый адрес — сразу, интервал не ждём.
        note_ppres_hint_sent(&last, "pk_peer", "1.2.3.4:7777", t0 + 3_600_000);
        assert!(ppres_hint_due(&last, "pk_peer", "5.6.7.8:7777", t0 + 3_605_000));
        // Другому получателю подсказка положена независимо.
        assert!(ppres_hint_due(&last, "pk_other", "1.2.3.4:7777", t0 + 3_605_000));
    }

    #[test]
    fn direct_personal_presence_emits_each_fresh_observation_but_not_stale_or_future() {
        let events = EventBus::with_defaults();
        let network = NetworkManagerFfi::new();
        let peer_addrs = Arc::new(Mutex::new(HashMap::new()));
        let lookup = Arc::new(AddressLookup::new());
        let hold = Arc::new(CustodyHold::new());
        let offers = Arc::new(CustodyOffers::new());
        let book = Arc::new(AddressBook::open(None));
        let peer = "pk_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        let now = crate::storage::models::now_ms();
        let receive = |at| P2PCore::handle_direct_frame(
            &events, &network, &peer_addrs, &lookup, &hold, &offers, false, None, &book,
            crate::network::presence_scope::direct_presence_payload(peer, "Alice", Some("8.8.8.8:7777"), true, at).into_bytes(),
        );
        assert_eq!(receive(now), Some(peer.to_string()));
        assert!(matches!(events.poll(), Some(CoreEvent::PeerDiscovered { observed_at_ms, .. }) if observed_at_ms == now));
        assert_eq!(receive(now), Some(peer.to_string()));
        assert!(matches!(events.poll(), Some(CoreEvent::PeerDiscovered { .. })));
        assert_eq!(receive(now - crate::network::presence_scope::LIVE_PRESENCE_TTL_MS - 1), None);
        assert_eq!(receive(now + crate::network::presence_scope::MAX_FUTURE_SKEW_MS + 10_000), None);
        assert!(events.is_empty());
    }

    #[test]
    fn invite_is_only_an_address_hint_not_online_presence() {
        let mut core = P2PCore::new(EngineConfig::default());
        let peer = "pk_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        assert!(core.connect_via_invite(format!("p2pm://connect?node={peer}&addr=8.8.8.8:7777")));
        assert!(core.events.is_empty());
        assert!(core.peer_addrs.lock().unwrap().contains_key(peer));
    }

    // --- K3: APUF-кадры и hex-помощники ---

    #[test]
    fn hex_transfer_id_round_trip() {
        let hex = "0123456789abcdef0123456789abcdef";
        let id = hex_to_transfer_id(hex).unwrap();
        assert_eq!(id[0], 0x01);
        assert_eq!(id[15], 0xef);
        assert_eq!(bytes_to_hex(&id), hex);
    }

    #[test]
    fn hex_transfer_id_rejects_bad_input() {
        assert!(hex_to_transfer_id("").is_none());
        assert!(hex_to_transfer_id("0123").is_none());
        assert!(hex_to_transfer_id("zz23456789abcdef0123456789abcdef").is_none());
        assert!(hex_to_transfer_id("0123456789abcdef0123456789abcde").is_none());
    }

    #[test]
    fn direct_frame_accepts_apuf_chunk_as_event() {
        let events = EventBus::with_defaults();
        let network = NetworkManagerFfi::new();
        // Длина шифртекста обязана лежать в протокольных границах
        // (минимум = тег AES-GCM + 1 байт): слишком короткий кусок не
        // кодируется, и в событие ему попадать неоткуда.
        let ciphertext_expected = vec![1u8; 32];
        let frame = FileFrameV1::ChunkData(FileChunkDataV1 {
            transfer_id: [0x42; 16],
            chunk_index: 7,
            chunk_offset: 0,
            ciphertext_chunk_len: ciphertext_expected.len() as u32,
            ciphertext: ciphertext_expected.clone(),
        })
        .encode()
        .unwrap();
        assert!(frame.starts_with(FILE_WIRE_MAGIC.as_slice()));

        let peer_addrs = Arc::new(Mutex::new(HashMap::new()));
        let lookup = Arc::new(AddressLookup::new());
        let hold = Arc::new(CustodyHold::new());
        let offers = Arc::new(CustodyOffers::new());
        let adopted = P2PCore::handle_direct_frame(
            &events, &network, &peer_addrs, &lookup, &hold, &offers, false, None,
            &Arc::new(crate::resilience::AddressBook::open(None)), frame,
        );
        assert!(adopted.is_none(), "в кадре нет отправителя - усыновления нет");

        let event = events.drain().into_iter().next().unwrap();
        match event {
            CoreEvent::FileChunkReceived {
                transfer_id,
                chunk_index,
                chunk_offset,
                ciphertext_chunk_len,
                ciphertext,
            } => {
                assert_eq!(transfer_id, "42424242424242424242424242424242");
                assert_eq!(chunk_index, 7);
                assert_eq!(chunk_offset, 0);
                assert_eq!(ciphertext_chunk_len, 32);
                assert_eq!(ciphertext, ciphertext_expected);
            }
            other => panic!("ожидается file_chunk_received, пришло {:?}", other),
        }
    }

    #[test]
    fn direct_frame_rejects_truncated_apuf_without_event() {
        let events = EventBus::with_defaults();
        let network = NetworkManagerFfi::new();
        let frame = FileFrameV1::ChunkData(FileChunkDataV1 {
            transfer_id: [0x42; 16],
            chunk_index: 0,
            chunk_offset: 0,
            ciphertext_chunk_len: 32,
            ciphertext: vec![1u8; 32],
        })
        .encode()
        .unwrap();
        // Магик на месте, длина обрублена.
        let broken = frame[..frame.len() - 3].to_vec();
        let peer_addrs = Arc::new(Mutex::new(HashMap::new()));
        let lookup = Arc::new(AddressLookup::new());
        let hold = Arc::new(CustodyHold::new());
        let offers = Arc::new(CustodyOffers::new());
        assert!(P2PCore::handle_direct_frame(
            &events, &network, &peer_addrs, &lookup, &hold, &offers, false, None,
            &Arc::new(crate::resilience::AddressBook::open(None)), broken
        )
        .is_none());
        assert!(events.is_empty());
    }

    #[test]
    fn direct_frame_keeps_legacy_text_envelope() {
        let events = EventBus::with_defaults();
        let network = NetworkManagerFfi::new();
        let peer_addrs = Arc::new(Mutex::new(HashMap::new()));
        let lookup = Arc::new(AddressLookup::new());
        let hold = Arc::new(CustodyHold::new());
        let offers = Arc::new(CustodyOffers::new());
        let adopted = P2PCore::handle_direct_frame(
            &events,
            &network,
            &peer_addrs,
            &lookup,
            &hold,
            &offers,
            false,
            None,
            &Arc::new(crate::resilience::AddressBook::open(None)),
            // Русский текст - обычной строкой: в байтовом литерале Rust
            // (b"...") не-ASCII символы запрещены, и это ломало сборку
            // тестов (нашла проверка компиляции на pull request).
            "pk_2222222222222222222222222222222222222222222222222222222222222222|mid|chat|привет"
                .as_bytes()
                .to_vec(),
        );
        assert_eq!(adopted.as_deref(), Some("pk_2222222222222222222222222222222222222222222222222222222222222222"));
        // Два события: само сообщение и «отправитель в сети». Живой кадр —
        // достаточное свидетельство присутствия (v11.74.534): иначе друг,
        // написавший через брокер, оставался «не в сети».
        assert_eq!(events.len(), 2);
        let drained = events.drain();
        assert!(drained.iter().any(|event| matches!(
            event,
            CoreEvent::MessageReceived { sender_id, .. }
                if sender_id == "pk_2222222222222222222222222222222222222222222222222222222222222222"
        )));
        assert!(drained.iter().any(|event| matches!(
            event,
            CoreEvent::PeerDiscovered { peer_id, .. }
                if peer_id == "pk_2222222222222222222222222222222222222222222222222222222222222222"
        )));
    }

    /// K4-2: вопрос «где узел …?» про нас самих уходит в очередь ответов с
    /// нашим публичным адресом.
    #[test]
    fn direct_frame_answers_address_query_about_ourselves() {
        let events = EventBus::with_defaults();
        let network = NetworkManagerFfi::new();
        let our_id = "pk_1111111111111111111111111111111111111111111111111111111111111111";
        let asker = "pk_2222222222222222222222222222222222222222222222222222222222222222";
        assert!(network.start(our_id.to_string()));
        let peer_addrs = Arc::new(Mutex::new(HashMap::new()));
        let lookup = Arc::new(AddressLookup::new());
        let our_addr = "203.0.113.5:7777".parse::<SocketAddr>().unwrap();

        let hold = Arc::new(CustodyHold::new());
        let offers = Arc::new(CustodyOffers::new());
        let adopted = P2PCore::handle_direct_frame(
            &events,
            &network,
            &peer_addrs,
            &lookup,
            &hold,
            &offers,
            false,
            Some(our_addr),
            &Arc::new(crate::resilience::AddressBook::open(None)),
            query_payload(asker, our_id).into_bytes(),
        );

        assert_eq!(adopted.as_deref(), Some(asker), "ответ уйдёт по усыновлённому соединению");
        let replies = lookup.take_replies(4);
        assert_eq!(replies.len(), 1);
        assert_eq!(replies[0].0, asker);
        let parsed = parse_reply(std::str::from_utf8(&replies[0].1).unwrap())
            .expect("ответ должен разбираться");
        assert_eq!(parsed.target_id, our_id);
        assert_eq!(parsed.addr, Some(our_addr));
    }

    /// K4-2: ответ на наш вопрос запоминает адреса, но не перетирает те, что
    /// уже известны (их дали присутствие узла или mDNS).
    #[test]
    fn direct_frame_remembers_addresses_from_lookup_answer() {
        let events = EventBus::with_defaults();
        let network = NetworkManagerFfi::new();
        let responder = "pk_3333333333333333333333333333333333333333333333333333333333333333";
        let target = "pk_4444444444444444444444444444444444444444444444444444444444444444";
        let other = "pk_5555555555555555555555555555555555555555555555555555555555555555";
        let known = "pk_6666666666666666666666666666666666666666666666666666666666666666";
        let target_addr = "198.51.100.7:7777".parse::<SocketAddr>().unwrap();
        let other_addr = "198.51.100.8:7777".parse::<SocketAddr>().unwrap();
        let stale_addr = "198.51.100.9:7777".parse::<SocketAddr>().unwrap();

        let peer_addrs = Arc::new(Mutex::new(HashMap::new()));
        peer_addrs.lock().unwrap().insert(known.to_string(), stale_addr);
        let lookup = Arc::new(AddressLookup::new());
        lookup.mark_asked(target, crate::storage::models::now_ms());

        let frame = reply_payload(
            responder,
            target,
            Some(target_addr),
            &[(other.to_string(), other_addr), (known.to_string(), target_addr)],
        )
        .into_bytes();
        let hold = Arc::new(CustodyHold::new());
        let offers = Arc::new(CustodyOffers::new());
        let adopted = P2PCore::handle_direct_frame(
            &events, &network, &peer_addrs, &lookup, &hold, &offers, false, None,
            &Arc::new(crate::resilience::AddressBook::open(None)), frame,
        );

        assert_eq!(adopted.as_deref(), Some(responder));
        let addrs = peer_addrs.lock().unwrap();
        assert_eq!(addrs.get(target).copied(), Some(target_addr));
        assert_eq!(addrs.get(other).copied(), Some(other_addr));
        assert_eq!(addrs.get(known).copied(), Some(stale_addr), "известный адрес не перетираем");
        drop(addrs);
        assert!(lookup.should_ask(target, crate::storage::models::now_ms()), "расписание очищено");
    }

    /// K5-1: предложение подержать чужое сообщение принимается, копия
    /// остаётся у нас, автору уходит подтверждение.
    #[test]
    fn direct_frame_holds_offered_message() {
        let events = EventBus::with_defaults();
        let network = NetworkManagerFfi::new();
        let us = "pk_1111111111111111111111111111111111111111111111111111111111111111";
        let origin = "pk_2222222222222222222222222222222222222222222222222222222222222222";
        let recipient = "pk_3333333333333333333333333333333333333333333333333333333333333333";
        assert!(network.start(us.to_string()));
        let envelope = crate::network::wire::build_relay(
            "m1",
            recipient,
            origin,
            "chat",
            3600,
            0,
            "привет".as_bytes(),
        );

        let peer_addrs = Arc::new(Mutex::new(HashMap::new()));
        let lookup = Arc::new(AddressLookup::new());
        let hold = Arc::new(CustodyHold::new());
        let offers = Arc::new(CustodyOffers::new());
        let adopted = P2PCore::handle_direct_frame(
            &events,
            &network,
            &peer_addrs,
            &lookup,
            &hold,
            &offers,
            true,
            None,
            &Arc::new(crate::resilience::AddressBook::open(None)),
            offer_payload(&envelope).into_bytes(),
        );

        assert_eq!(adopted.as_deref(), Some(origin), "соединение усыновляем");
        assert_eq!(hold.held_len(), 1, "копия осталась у нас");
        assert!(hold.contains("m1"));
        let outbound = hold.take_outbound(4);
        assert_eq!(outbound.len(), 1);
        assert_eq!(outbound[0].0, origin);
        assert_eq!(
            String::from_utf8_lossy(&outbound[0].1),
            "cust|ack|m1|ok",
            "автору уходит подтверждение"
        );
        assert!(events.is_empty(), "получателю мы ничего не показываем");
    }

    // ── K5-2: файловая кастодия ────────────────────────────────────────────

    /// Ключ кастодии автора и кадр куска для тестов K5-2.
    fn file_custody_test_frame(seed: u8, index: u64) -> Vec<u8> {
        let ciphertext = vec![seed; 64];
        FileFrameV1::ChunkData(FileChunkDataV1 {
            transfer_id: [seed; 16],
            chunk_index: index,
            chunk_offset: 0,
            ciphertext_chunk_len: ciphertext.len() as u32,
            ciphertext,
        })
        .encode()
        .unwrap()
    }

    /// Установить личность подписи (её же зовёт приложение): имя кастодии
    /// выводится из ключа, поэтому квитанция сходится попарно.
    fn install_file_custody_identity(
        seed: u8,
    ) -> (String, [u8; ED25519_PUBLIC_KEY_SIZE]) {
        let legacy = "pk_4444444444444444444444444444444444444444444444444444444444444444";
        let identity =
            crate::crypto::signing_identity::install_signing_identity(1, legacy.to_string(), &[seed; 32])
                .unwrap();
        let key: [u8; ED25519_PUBLIC_KEY_SIZE] = identity.public_key().try_into().unwrap();
        (format!("pk_{}", identity.key_id()), key)
    }

    /// K5-2: автор предлагает кусок - хранитель кладёт его на склад и
    /// отвечает подписанной квитанцией.
    #[test]
    fn file_custody_offer_is_stored_with_signed_receipt() {
        let _guard = crate::crypto::signing_identity::signing_identity_registry_guard();
        crate::crypto::signing_identity::clear_signing_identity();

        let events = EventBus::with_defaults();
        let network = NetworkManagerFfi::new();
        let us = "pk_1111111111111111111111111111111111111111111111111111111111111111";
        let origin = "pk_2222222222222222222222222222222222222222222222222222222222222222";
        let recipient = "pk_3333333333333333333333333333333333333333333333333333333333333333";
        assert!(network.start(us.to_string()));

        let (custodian_id, custodian_key) = install_file_custody_identity(7);
        let scope = PresenceScope::new();
        assert_eq!(scope.set_own(vec![origin.to_string()], Some(us)), 1);
        let hub = Arc::new(FileCustodyHub::new());
        assert!(hub.enable(true, String::new()), "владелец разрешил кастодию");

        let custody_key = [0x5A; ED25519_PUBLIC_KEY_SIZE];
        let unit = FileCustodyUnit::from_parts(
            origin,
            custody_key,
            recipient,
            crate::storage::models::now_ms() + 3_600_000,
            file_custody_test_frame(0x11, 5),
        )
        .unwrap();

        let adopted = P2PCore::handle_file_custody_frame(
            &events,
            &network,
            &scope,
            &hub,
            file_offer_payload(&unit).into_bytes(),
        );

        assert_eq!(adopted.as_deref(), Some(origin), "соединение усыновляем");
        assert_eq!(hub.hold.held_len(), 1, "кусок остался у нас");
        assert!(hub.hold.contains(&unit.unit_id));
        assert!(hub.usage_bytes() > 0, "кусок лёг на склад");
        assert!(events.is_empty(), "получателю мы ничего не показываем");

        let outbound = hub.hold.take_outbound(4);
        assert_eq!(outbound.len(), 1);
        assert_eq!(outbound[0].0, origin, "квитанция уходит автору");
        let (acked_id, ack, receipt) =
            parse_file_ack_frame(&String::from_utf8_lossy(&outbound[0].1)).unwrap();
        assert_eq!(acked_id, unit.unit_id);
        assert_eq!(ack, FileCustodyAck::Stored);

        // Квитанция подписана нами и сходится со всеми ожиданиями получателя.
        let receipt = crate::network::file_custody_receipt::SignedFileCustodyReceiptV1::decode(
            &receipt.unwrap(),
        )
        .unwrap();
        assert_eq!(receipt.custodian_node_id, custodian_id);
        assert_eq!(receipt.origin_node_id, file_custody_origin_node_id(&custody_key));
        receipt
            .verify_active_at(
                &custodian_id,
                &custodian_key,
                &file_custody_origin_node_id(&custody_key),
                &custody_key,
                recipient,
                crate::storage::models::now_ms(),
            )
            .expect("квитанция должна проверяться");

        crate::crypto::signing_identity::clear_signing_identity();
    }

    /// K5-2: без разрешения владельца чужие куски не берём.
    #[test]
    fn file_custody_offer_is_refused_when_disabled() {
        let _guard = crate::crypto::signing_identity::signing_identity_registry_guard();
        crate::crypto::signing_identity::clear_signing_identity();

        let events = EventBus::with_defaults();
        let network = NetworkManagerFfi::new();
        let us = "pk_1111111111111111111111111111111111111111111111111111111111111111";
        let origin = "pk_2222222222222222222222222222222222222222222222222222222222222222";
        let recipient = "pk_3333333333333333333333333333333333333333333333333333333333333333";
        assert!(network.start(us.to_string()));
        install_file_custody_identity(9);
        let scope = PresenceScope::new();
        scope.set_own(vec![origin.to_string()], Some(us));
        let hub = Arc::new(FileCustodyHub::new());

        let unit = FileCustodyUnit::from_parts(
            origin,
            [0x5A; ED25519_PUBLIC_KEY_SIZE],
            recipient,
            crate::storage::models::now_ms() + 3_600_000,
            file_custody_test_frame(0x12, 1),
        )
        .unwrap();

        let _ = P2PCore::handle_file_custody_frame(
            &events,
            &network,
            &scope,
            &hub,
            file_offer_payload(&unit).into_bytes(),
        );

        assert_eq!(hub.hold.held_len(), 0, "выключенная кастодия ничего не берёт");
        let outbound = hub.hold.take_outbound(4);
        let (_, ack, receipt) =
            parse_file_ack_frame(&String::from_utf8_lossy(&outbound[0].1)).unwrap();
        assert_eq!(ack, FileCustodyAck::Refused);
        assert!(receipt.is_none(), "отказ квитанции не несёт");

        crate::crypto::signing_identity::clear_signing_identity();
    }

    /// K5-2: куски чужих (не «своих») не берём даже с разрешением.
    #[test]
    fn file_custody_offer_is_refused_for_strangers() {
        let _guard = crate::crypto::signing_identity::signing_identity_registry_guard();
        crate::crypto::signing_identity::clear_signing_identity();

        let events = EventBus::with_defaults();
        let network = NetworkManagerFfi::new();
        let us = "pk_1111111111111111111111111111111111111111111111111111111111111111";
        let origin = "pk_2222222222222222222222222222222222222222222222222222222222222222";
        let recipient = "pk_3333333333333333333333333333333333333333333333333333333333333333";
        assert!(network.start(us.to_string()));
        install_file_custody_identity(11);
        // Своих нет вовсе: автор нам никто.
        let scope = PresenceScope::new();
        let hub = Arc::new(FileCustodyHub::new());
        assert!(hub.enable(true, String::new()));

        let unit = FileCustodyUnit::from_parts(
            origin,
            [0x5A; ED25519_PUBLIC_KEY_SIZE],
            recipient,
            crate::storage::models::now_ms() + 3_600_000,
            file_custody_test_frame(0x13, 1),
        )
        .unwrap();

        let _ = P2PCore::handle_file_custody_frame(
            &events,
            &network,
            &scope,
            &hub,
            file_offer_payload(&unit).into_bytes(),
        );

        assert_eq!(hub.hold.held_len(), 0, "чужим кускам места не даём");
        let outbound = hub.hold.take_outbound(4);
        let (_, ack, _) = parse_file_ack_frame(&String::from_utf8_lossy(&outbound[0].1)).unwrap();
        assert_eq!(ack, FileCustodyAck::Refused);

        crate::crypto::signing_identity::clear_signing_identity();
    }

    /// K5-2: кусок, который держал сосед, приходит получателю тем же
    /// событием, что и кусок по прямому каналу (K3), и повторно не
    /// показывается.
    #[test]
    fn file_custody_delivery_reaches_the_recipient_once() {
        let events = EventBus::with_defaults();
        let network = NetworkManagerFfi::new();
        let us = "pk_3333333333333333333333333333333333333333333333333333333333333333";
        let origin = "pk_2222222222222222222222222222222222222222222222222222222222222222";
        let holder = "pk_5555555555555555555555555555555555555555555555555555555555555555";
        assert!(network.start(us.to_string()));

        let scope = PresenceScope::new();
        let hub = Arc::new(FileCustodyHub::new());
        let unit = FileCustodyUnit::from_parts(
            origin,
            [0x5A; ED25519_PUBLIC_KEY_SIZE],
            us,
            crate::storage::models::now_ms() + 3_600_000,
            file_custody_test_frame(0x21, 4),
        )
        .unwrap();
        let payload = file_deliver_payload(
            &unit.origin_node_id,
            &unit.recipient_node_id,
            &unit.unit_id,
            &unit.frame,
        );

        let adopted = P2PCore::handle_file_custody_frame(
            &events,
            &network,
            &scope,
            &hub,
            payload.clone().into_bytes(),
        );
        assert_eq!(adopted.as_deref(), Some(origin), "соединение соседа усыновляем");

        let delivered = events.drain();
        assert_eq!(delivered.len(), 1);
        match &delivered[0] {
            CoreEvent::FileChunkReceived {
                transfer_id,
                chunk_index,
                ciphertext,
                ..
            } => {
                assert_eq!(transfer_id, &bytes_to_hex(&[0x21u8; 16]));
                assert_eq!(*chunk_index, 4);
                assert_eq!(ciphertext.len(), 64);
            }
            other => panic!("ожидается file_chunk_received, пришло {:?}", other),
        }

        // Второй хранитель приносит тот же кусок: показывать нечего.
        let _ = P2PCore::handle_file_custody_frame(
            &events,
            &network,
            &scope,
            &hub,
            payload.into_bytes(),
        );
        assert!(events.is_empty(), "один кусок показываем один раз");
    }

    /// K5-2: подтверждения и «копия больше не нужна» на стороне автора.
    #[test]
    fn file_custody_ack_and_drop_clear_the_author_queue() {
        let events = EventBus::with_defaults();
        let network = NetworkManagerFfi::new();
        let us = "pk_2222222222222222222222222222222222222222222222222222222222222222";
        let recipient = "pk_3333333333333333333333333333333333333333333333333333333333333333";
        assert!(network.start(us.to_string()));

        let scope = PresenceScope::new();
        let hub = Arc::new(FileCustodyHub::new());
        assert!(hub.enable(true, String::new()));
        let unit = FileCustodyUnit::from_parts(
            us,
            [0x5A; ED25519_PUBLIC_KEY_SIZE],
            recipient,
            crate::storage::models::now_ms() + 3_600_000,
            file_custody_test_frame(0x31, 2),
        )
        .unwrap();
        assert!(hub.offers.enqueue(unit.clone()));
        assert_eq!(hub.offers.pending_len(), 1);

        // Первый хранитель подтвердил: копий пока мало.
        let first = file_ack_payload(&unit.unit_id, FileCustodyAck::Stored, Some(&[7u8; 200]));
        assert!(P2PCore::handle_file_custody_frame(
            &events,
            &network,
            &scope,
            &hub,
            first.into_bytes()
        )
        .is_none());
        assert_eq!(hub.offers.accepted_for(&unit.unit_id), 1);
        assert_eq!(hub.offers.receipts_for(&unit.unit_id).len(), 1);

        // Второй подтвердил: копий достаточно.
        let second = file_ack_payload(&unit.unit_id, FileCustodyAck::Stored, Some(&[8u8; 200]));
        let _ = P2PCore::handle_file_custody_frame(
            &events,
            &network,
            &scope,
            &hub,
            second.into_bytes(),
        );
        assert_eq!(hub.offers.accepted_for(&unit.unit_id), 2);
        assert_eq!(hub.offers.receipts_for(&unit.unit_id).len(), 2);

        // Кусок отдали получателю: копия больше не нужна.
        let drop = file_drop_payload(&unit.unit_id);
        let _ = P2PCore::handle_file_custody_frame(
            &events,
            &network,
            &scope,
            &hub,
            drop.into_bytes(),
        );
        assert_eq!(hub.offers.pending_len(), 0);
        assert_eq!(hub.offers.accepted_for(&unit.unit_id), 0);
    }

    /// K5-2: предложение куска без разрешения владельца не принимается, а
    /// до запуска движка - тем более (некому его отправлять).
    #[test]
    fn file_custody_offer_requires_enabled_started_engine() {
        let _guard = crate::crypto::signing_identity::signing_identity_registry_guard();
        crate::crypto::signing_identity::clear_signing_identity();

        let recipient = "pk_3333333333333333333333333333333333333333333333333333333333333333";
        let ciphertext = vec![0x44u8; 64];
        let mut engine = make_engine();
        assert!(
            !engine.offer_file_chunk_for_custody(
                recipient.to_string(),
                bytes_to_hex(&[0x44u8; 16]),
                0,
                0,
                64,
                ciphertext.clone(),
            ),
            "кастодия выключена - предложение не принимаем"
        );
        assert_eq!(engine.file_custody_usage_bytes(), 0);
        assert!(engine.set_file_custody_enabled(true, String::new()));

        install_file_custody_identity(13);
        assert!(
            !engine.offer_file_chunk_for_custody(
                recipient.to_string(),
                bytes_to_hex(&[0x44u8; 16]),
                0,
                0,
                64,
                ciphertext.clone(),
            ),
            "движок не запущен: имени узла ещё нет"
        );
        engine.start();
        assert!(
            engine.offer_file_chunk_for_custody(
                recipient.to_string(),
                bytes_to_hex(&[0x44u8; 16]),
                0,
                0,
                64,
                ciphertext,
            ),
            "запущенный движок с личностью и разрешением принимает кусок"
        );
        assert_eq!(engine.file_custody.offers.pending_len(), 1);
        engine.stop();

        crate::crypto::signing_identity::clear_signing_identity();
    }

    /// K5-1: без разрешения владельца чужие сообщения не берём.
    #[test]
    fn direct_frame_refuses_custody_when_disabled() {
        let events = EventBus::with_defaults();
        let network = NetworkManagerFfi::new();
        let us = "pk_1111111111111111111111111111111111111111111111111111111111111111";
        let origin = "pk_2222222222222222222222222222222222222222222222222222222222222222";
        let recipient = "pk_3333333333333333333333333333333333333333333333333333333333333333";
        assert!(network.start(us.to_string()));
        let envelope = crate::network::wire::build_relay(
            "m1",
            recipient,
            origin,
            "chat",
            3600,
            0,
            "привет".as_bytes(),
        );

        let peer_addrs = Arc::new(Mutex::new(HashMap::new()));
        let lookup = Arc::new(AddressLookup::new());
        let hold = Arc::new(CustodyHold::new());
        let offers = Arc::new(CustodyOffers::new());
        let _ = P2PCore::handle_direct_frame(
            &events,
            &network,
            &peer_addrs,
            &lookup,
            &hold,
            &offers,
            false,
            None,
            &Arc::new(crate::resilience::AddressBook::open(None)),
            offer_payload(&envelope).into_bytes(),
        );

        assert_eq!(hold.held_len(), 0);
        let outbound = hold.take_outbound(4);
        assert_eq!(
            String::from_utf8_lossy(&outbound[0].1),
            "cust|ack|m1|refused"
        );
    }

    /// K5-1: сосед отдаёт копию - получатель видит обычное сообщение, и
    /// только один раз, даже если копий было две.
    #[test]
    fn direct_frame_shows_delivered_message_once() {
        let events = EventBus::with_defaults();
        let network = NetworkManagerFfi::new();
        let us = "pk_1111111111111111111111111111111111111111111111111111111111111111";
        let origin = "pk_2222222222222222222222222222222222222222222222222222222222222222";
        let custodian = "pk_4444444444444444444444444444444444444444444444444444444444444444";
        assert!(network.start(us.to_string()));
        let envelope = crate::network::wire::build_relay(
            "m1",
            us,
            origin,
            "chat",
            3600,
            0,
            "привет".as_bytes(),
        );

        let peer_addrs = Arc::new(Mutex::new(HashMap::new()));
        let lookup = Arc::new(AddressLookup::new());
        let hold = Arc::new(CustodyHold::new());
        let offers = Arc::new(CustodyOffers::new());

        let adopted = P2PCore::handle_direct_frame(
            &events,
            &network,
            &peer_addrs,
            &lookup,
            &hold,
            &offers,
            false,
            None,
            &Arc::new(crate::resilience::AddressBook::open(None)),
            deliver_payload(&envelope).into_bytes(),
        );
        assert_eq!(adopted.as_deref(), Some(origin));
        assert_eq!(events.len(), 1, "сообщение показано один раз");
        match events.drain().into_iter().next().unwrap() {
            CoreEvent::MessageReceived { message_id, sender_id, text, .. } => {
                assert_eq!(message_id, "m1");
                assert_eq!(sender_id, origin);
                assert_eq!(text, "привет");
            }
            other => panic!("ожидается message_received, пришло {:?}", other),
        }

        // Вторая копия от другого хранителя: сообщение не показываем снова.
        let _ = P2PCore::handle_direct_frame(
            &events,
            &network,
            &peer_addrs,
            &lookup,
            &hold,
            &offers,
            false,
            None,
            &Arc::new(crate::resilience::AddressBook::open(None)),
            deliver_payload(&envelope).into_bytes(),
        );
        assert!(events.is_empty(), "дубль от второго хранителя подавлен");
        let _ = custodian;
    }

    /// K5-1: узнали, что получателю уже доставлено, - копию убираем.
    #[test]
    fn direct_frame_removes_copy_on_drop() {
        let events = EventBus::with_defaults();
        let network = NetworkManagerFfi::new();
        let us = "pk_1111111111111111111111111111111111111111111111111111111111111111";
        let origin = "pk_2222222222222222222222222222222222222222222222222222222222222222";
        let recipient = "pk_3333333333333333333333333333333333333333333333333333333333333333";
        assert!(network.start(us.to_string()));
        let envelope = crate::network::wire::build_relay(
            "m1",
            recipient,
            origin,
            "chat",
            3600,
            0,
            "привет".as_bytes(),
        );
        let peer_addrs = Arc::new(Mutex::new(HashMap::new()));
        let lookup = Arc::new(AddressLookup::new());
        let hold = Arc::new(CustodyHold::new());
        let offers = Arc::new(CustodyOffers::new());

        let _ = P2PCore::handle_direct_frame(
            &events,
            &network,
            &peer_addrs,
            &lookup,
            &hold,
            &offers,
            true,
            None,
            &Arc::new(crate::resilience::AddressBook::open(None)),
            offer_payload(&envelope).into_bytes(),
        );
        assert!(hold.contains("m1"));

        let _ = P2PCore::handle_direct_frame(
            &events,
            &network,
            &peer_addrs,
            &lookup,
            &hold,
            &offers,
            true,
            None,
            &Arc::new(crate::resilience::AddressBook::open(None)),
            drop_payload("m1").into_bytes(),
        );
        assert!(!hold.contains("m1"), "копия убрана");
        assert_eq!(hold.held_len(), 0);
    }

    #[test]
    fn test_initial_state() {
        let engine = make_engine();
        assert_eq!(engine.state(), &EngineState::Uninitialized);
        assert!(!engine.is_running());
    }

    #[test]
    fn test_start_success() {
        let mut engine = make_engine();
        assert!(engine.start());
        assert!(engine.is_running());
    }

    #[test]
    fn test_stop() {
        let mut engine = make_running_engine();
        engine.stop();
        assert_eq!(engine.state(), &EngineState::Stopped);
    }

    #[test]
    fn test_node_id_after_start() {
        let engine = make_running_engine();
        assert!(engine.node_id().is_some());
    }

    #[test]
    fn test_load_existing_keys() {
        let config = EngineConfig::default().with_keys("pk_test".into(), "sk_test".into());
        let mut engine = P2PCore::new(config);
        engine.start();
        assert_eq!(engine.public_key(), Some("pk_test".into()));
    }
    #[test]
    fn legacy_lookup_public_neighbours_first_and_only_one_target_per_round() {
        let directory = Arc::new(PeerExchange::open(None));
        let scope = Arc::new(PresenceScope::new());
        let lookup = Arc::new(AddressLookup::new());
        let id = |n: u8| format!("pk_{}", format!("{n:02x}").repeat(32));
        let addrs = Arc::new(Mutex::new(HashMap::from([
            (id(2), "192.168.1.2:7777".parse::<SocketAddr>().unwrap()),
            (id(3), "8.8.8.8:7777".parse::<SocketAddr>().unwrap()),
            (id(4), "1.1.1.1:7777".parse::<SocketAddr>().unwrap()),
        ])));
        let frames = P2PCore::plan_address_queries(&scope, &lookup, &addrs, &directory,
            &id(1), 1_000_000, &[id(8), id(9)], false);
        assert_eq!(frames.len(), 3, "not six requests for two missing targets");
        assert!(is_public_endpoint(frames[0].1));
        assert!(is_public_endpoint(frames[1].1));
        assert!(frames.iter().all(|(_, _, bytes)| parse_query(&String::from_utf8_lossy(bytes)).unwrap().target_id == id(8)));
    }

    #[test]
    fn actively_refreshed_legacy_target_can_replace_a_failed_saved_address() {
        let events = EventBus::with_defaults(); let network = NetworkManagerFfi::new();
        let responder = format!("pk_{}", "22".repeat(32));
        let target = format!("pk_{}", "33".repeat(32));
        let old: SocketAddr = "8.8.8.8:7777".parse().unwrap();
        let fresh: SocketAddr = "1.1.1.1:7777".parse().unwrap();
        let addrs = Arc::new(Mutex::new(HashMap::from([(target.clone(), old)])));
        let lookup = Arc::new(AddressLookup::new());
        lookup.request_refresh_from(&target, vec![responder.clone()], crate::storage::models::now_ms());
        P2PCore::handle_direct_frame(&events, &network, &addrs, &lookup,
            &Arc::new(CustodyHold::new()), &Arc::new(CustodyOffers::new()), false, None,
            &Arc::new(AddressBook::open(None)), reply_payload(&responder, &target, Some(fresh), &[]).into_bytes());
        assert_eq!(addrs.lock().unwrap().get(&target).copied(), Some(fresh));
    }

    #[test]
    fn idle_history_uses_only_pinned_alternatives_not_current_or_public_alias() {
        let book = AddressBook::open(None);
        let id = format!("pk_{}", "aa".repeat(32));
        let now = crate::storage::models::now_ms();
        let old: SocketAddr = "8.8.4.4:7777".parse().unwrap();
        let current: SocketAddr = "1.1.1.1:7777".parse().unwrap();
        let key = [2; 32];
        book.note_verified(&id, old, key, now);
        book.note_verified(&id, current, key, now);
        let pins = HashMap::from([(id.clone(), key)]);
        let mut addresses = HashMap::from([(id.clone(), current)]);
        assert_eq!(P2PCore::idle_history_candidate(&book, &pins, &addresses, now), Some((id.clone(), old)));
        addresses.insert(format!("{}_public", id), old);
        assert_eq!(P2PCore::idle_history_candidate(&book, &pins, &addresses, now), None);
        addresses.clear();
        assert_eq!(P2PCore::idle_history_candidate(&book, &HashMap::new(), &addresses, now), None);
    }

    #[test]
    fn pairing_rendezvous_requires_exact_topic_code_and_bounded_offer_envelope() {
        let payload = "APUPAIRCODE1|pk_primary|123456|apupair:opaque-qr";
        let event = P2PCore::pairing_rendezvous_event(
            "p2pm2/pair/123456",
            payload,
        );
        assert!(event.is_some());
        assert!(P2PCore::pairing_rendezvous_event(
            "p2pm2/pair/123457",
            payload,
        )
        .is_none());
        assert!(P2PCore::pairing_rendezvous_event(
            "p2pm2/pair/123456/extra",
            payload,
        )
        .is_none());
        assert!(P2PCore::pairing_rendezvous_event(
            "p2pm2/pair/123456",
            "APUPAIRCODE1|pk_primary|123456|not-an-offer",
        )
        .is_none());
    }

    #[test]
    fn foreign_transit_can_be_closed_and_reopened_without_touching_own_mail() {
        // Владелец 2026-11-25: чужие сообщения берём только при включённом
        // «Я сервер» (зарядка и Wi-Fi роль больше не включают). Флаг закрывает
        // именно посредничество; своя переписка идёт своей дорогой (проверка
        // `is_own_origin` в приёме кадра).
        let core = make_engine();
        assert!(!core.foreign_transit_allowed(), "по умолчанию посредничество выключено");
        core.set_foreign_transit_allowed(false);
        assert!(!core.foreign_transit_allowed());
        core.set_foreign_transit_allowed(true);
        assert!(core.foreign_transit_allowed());
    }

}
