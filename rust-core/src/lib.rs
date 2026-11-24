// Р Р°Р·СЂРµС€Р°РµРј clippy РїСЂРµРґСѓРїСЂРµР¶РґРµРЅРёРµ РІ СЃРіРµРЅРµСЂРёСЂРѕРІР°РЅРЅРѕРј UniFFI РєРѕРґРµ
#![allow(clippy::empty_line_after_doc_comments)]
//! # P2P Messenger Core
//! РЇРґСЂРѕ P2P-РјРµСЃСЃРµРЅРґР¶РµСЂР° РЅР° Rust.

uniffi::include_scaffolding!("lib");

// в”Ђв”Ђ РџРѕРґРєР»СЋС‡С‘РЅРЅС‹Рµ РјРѕРґСѓР»Рё в”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђв”Ђ
pub mod config;
pub mod crypto;
pub mod engine;
pub mod ffi;
pub mod logging;
pub mod network;
pub mod protocol;
pub mod storage;
pub mod sync;
pub mod resilience;
mod push_ffi;
pub use push_ffi::{derive_push_wake_material, sign_push_mailbox_access, sign_push_wake_registration};

use engine::core::{EngineConfig, P2PCore};
use engine::events::CoreEvent;
use storage::models::{Chat, Message};

pub use config::defaults::APP_VERSION;
pub use config::defaults::PROTOCOL_VERSION;

// ============================================================
// FFI Types (СЃРѕРѕС‚РІРµС‚СЃС‚РІСѓСЋС‚ UDL)
// ============================================================

/// РЎРѕРѕР±С‰РµРЅРёРµ РґР»СЏ Kotlin
pub struct MessageFfi {
    pub id: String,
    pub chat_id: String,
    pub sender_id: String,
    pub text: String,
    pub status: String,
    pub created_at: i64,
    pub is_deleted: bool,
}

/// Р§Р°С‚ РґР»СЏ Kotlin
pub struct ChatFfi {
    pub id: String,
    pub kind: String,
    pub title: Option<String>,
    pub last_message_at: i64,
    pub unread_count: i64,
}

/// РЎРѕР±С‹С‚РёРµ РґР»СЏ Kotlin
pub struct FileTransferManifestFfi {
    pub manifest_bytes: Vec<u8>,
    pub transfer_id_hex: String,
    pub sender_node_id: String,
    pub recipient_node_id: String,
    pub display_name: String,
    pub media_type: String,
    pub file_size: u64,
    pub chunk_size: u32,
    pub chunk_count: u64,
    pub file_sha256_hex: String,
    pub created_at_ms: i64,
    pub expires_at_ms: i64,
}

pub struct CoreEventFfi {
    pub event_type: String,
    pub node_id: Option<String>,
    pub peer_id: Option<String>,
    pub display_name: Option<String>,
    pub message_id: Option<String>,
    pub chat_id: Option<String>,
    pub sender_id: Option<String>,
    pub text: Option<String>,
    pub status: Option<String>,
    pub timestamp: Option<i64>,
    pub is_local: Option<bool>,
    // K3: бинарный кусок файла (event_type = "file_chunk_received").
    // Отправителя в APUF-кадре нет: получатель сверяет transfer_id со
    // своей передачей, подлинность байтов проверяет AES-GCM тег куска.
    pub transfer_id: Option<String>,
    pub chunk_index: Option<i64>,
    pub chunk_offset: Option<u32>,
    pub ciphertext_chunk_len: Option<u32>,
    pub payload: Option<Vec<u8>>,
}

/// РЎС‚Р°С‚СѓСЃ СЃРѕРѕР±С‰РµРЅРёСЏ РґР»СЏ Kotlin
pub enum MessageStatusFfi {
    Pending,
    Sent,
    Delivered,
    Read,
    Failed,
}

// ============================================================
// P2PCoreHandle вЂ” UniFFI РѕР±СЉРµРєС‚
// ============================================================

pub struct P2PCoreHandle {
    // Shared operations may wait on network IO concurrently. Lifecycle, network-policy
    // and mutable configuration remain exclusive so no send outlives a stop/restart.
    inner: std::sync::RwLock<P2PCore>,
    send_gates: crate::engine::send_gates::MessageSendGates,
    /// Общая шина событий: ожидание на ней не держит замок `inner`.
    events: std::sync::Arc<crate::engine::events::EventBus>,
}

impl P2PCoreHandle {
    fn from_core(core: P2PCore) -> Self {
        let events = core.events_handle();
        Self {
            inner: std::sync::RwLock::new(core),
            send_gates: Default::default(),
            events,
        }
    }

    fn new(display_name: String) -> Self {
        let config = EngineConfig::new(display_name);
        Self::from_core(P2PCore::new(config))
    }

    /// Спать до события или таймаута; возвращает число событий в очереди.
    /// Вызывается из Kotlin вместо опроса раз в 250 мс.
    pub fn await_events(&self, timeout_ms: u64) -> u64 {
        self.events
            .wait_for_events(std::time::Duration::from_millis(timeout_ms.min(60_000)))
            as u64
    }

    pub fn start(&self) -> bool {
        self.inner.write().unwrap().start()
    }

    pub fn stop(&self) {
        self.inner.write().unwrap().stop()
    }

    pub fn is_running(&self) -> bool {
        self.inner.read().unwrap().is_running()
    }

    /// Параллельный QUIC-поток: прямая отправка БЕЗ relay queue.
    pub fn send_direct_payload(&self, recipient_id: String, payload: String) -> bool {
        self.inner.read().unwrap().send_direct_payload(recipient_id, payload)
    }

    /// P3: one pairing packet to one device of the account (by device key id).
    pub fn send_pairing_payload(
        &self,
        recipient_node_id: String,
        target_device_id: Vec<u8>,
        payload: String,
    ) -> bool {
        let Ok(id) = pairing_device_id(&target_device_id) else {
            return false;
        };
        self.inner
            .read()
            .unwrap()
            .send_pairing_payload(recipient_node_id, bytes_to_hex(&id), payload)
    }

    /// P3: publish a short-code pairing rendezvous offer. The core validates the code and
    /// publishes the payload on a retained, time-bounded-by-the-application topic.
    pub fn publish_pairing_code(&self, code: String, payload: String) -> bool {
        self.inner.read().unwrap().publish_pairing_code(code, payload)
    }

    /// P3: keep a bounded WSS listener alive while SwarmFirst has paused the normal MQTT
    /// session, so entering a code still finds the retained offer.
    pub fn listen_pairing_code(&self, code: String) -> bool {
        self.inner.read().unwrap().listen_pairing_code(code)
    }

    /// K3: бинарный кусок файла по прямому QUIC-каналу (APUF-кадр).
    /// `true` = получатель подтвердил приём стрима; `false` = не удалось —
    /// вызывающий ждёт следующего цикла (передача не прерывается).
    pub fn send_file_chunk(
        &self,
        recipient_id: String,
        transfer_id_hex: String,
        chunk_index: i64,
        chunk_offset: u32,
        ciphertext_chunk_len: u32,
        ciphertext_range: Vec<u8>,
    ) -> bool {
        if chunk_index < 0 {
            return false;
        }
        self.inner
            .read()
            .unwrap()
            .send_file_chunk(
                recipient_id,
                transfer_id_hex,
                chunk_index as u64,
                chunk_offset,
                ciphertext_chunk_len,
                ciphertext_range,
            )
    }

    /// Online transit only. Does not change disk custody or own send/receive admission.
    pub fn configure_online_helper(&self, enabled: bool, max_routes: u32, max_bytes_per_minute: u32, max_relays_per_minute: u32) -> bool {
        self.inner.read().unwrap().configure_online_helper(enabled, max_routes, max_bytes_per_minute, max_relays_per_minute)
    }

    /// K5-1: разрешить ядру держать чужие сообщения для тех, кто не в сети.
    ///
    /// Выключено по умолчанию. Включённое - телефон держит копии сообщений
    /// «своих» (контакты, участники групп) и отдаёт их, когда получатель
    /// появится в сети, даже если брокер недоступен.
    pub fn set_custody_enabled(&self, enabled: bool) -> bool {
        self.inner.write().unwrap().set_custody_enabled(enabled)
    }

    /// K5-2: разрешение на файловую кастодию и файл склада.
    ///
    /// Выключено по умолчанию (как и кастодия сообщений K5-1). Включённое:
    /// телефон держит зашифрованные куски файлов «своих» (контакты, участники
    /// групп) и отдаёт их, когда получатель появится в сети, а автору
    /// отвечает подписанной квитанцией. Пустой `db_path` - склад только в
    /// памяти. Файл базы создаётся при первой надобности, поэтому выключенная
    /// кастодия ничего на диск не пишет.
    pub fn set_file_custody_enabled(&self, enabled: bool, db_path: String) -> bool {
        self.inner
            .write()
            .unwrap()
            .set_file_custody_enabled(enabled, db_path)
    }

    /// K5-2: сколько места занимают чужие куски файлов (для настроек).
    pub fn file_custody_usage_bytes(&self) -> u64 {
        self.inner.read().unwrap().file_custody_usage_bytes()
    }

    /// K5-2: отдать кусок файла соседям на хранение.
    ///
    /// Кусок тот же, что уходит прямым каналом (`send_file_chunk`): байты уже
    /// зашифрованы ключом файла, ядро их не читает. `false` = предложение не
    /// принято (кастодия выключена, нет личности подписи, кусок не прошёл
    /// проверку): вызывающему не нужно ждать - путь через брокер и прямой
    /// канал остаётся прежним.
    pub fn offer_file_chunk_for_custody(
        &self,
        recipient_id: String,
        transfer_id_hex: String,
        chunk_index: i64,
        chunk_offset: u32,
        ciphertext_chunk_len: u32,
        ciphertext_range: Vec<u8>,
    ) -> bool {
        if chunk_index < 0 {
            return false;
        }
        self.inner.read().unwrap().offer_file_chunk_for_custody(
            recipient_id,
            transfer_id_hex,
            chunk_index as u64,
            chunk_offset,
            ciphertext_chunk_len,
            ciphertext_range,
        )
    }

    /// K4-3: свой MQTT-брокер (например, сервер владельца) из настроек.
    /// Вызывать до `start()`: адрес читается, когда поднимается MQTT-сессия.
    /// Если брокер не ответит в пределах строгого таймаута, ядро само уйдёт
    /// на публичные. Пустая строка возвращает обычное поведение.
    pub fn set_own_broker(&self, host_port: String) -> bool {
        self.inner.write().unwrap().set_own_broker(host_port)
    }

    /// Отвечает ли брокер по этому адресу прямо сейчас (кнопка «Проверить»).
    /// `false` — адрес не разобран, порт закрыт или это не MQTT-брокер.
    /// Блокирующая: в приложении вызывается из фоновой нитки.
    pub fn probe_own_broker(&self, host_port: String) -> bool {
        self.inner.read().unwrap().probe_broker_address(host_port)
    }

    /// K4-1: «свои» для presence (контакты и участники моих групп).
    /// Их ядро обслуживает лично, а в общий топик пишет редкий маяк.
    pub fn set_presence_audience(&self, ids: Vec<String>) -> u32 {
        self.inner.read().unwrap().set_presence_audience(ids)
    }

    pub fn import_address_book_json(&self, json: String) -> i32 {
        self.inner.read().unwrap().import_address_book_json(&json)
    }

    pub fn node_id(&self) -> Option<String> {
        self.inner.read().unwrap().node_id()
    }

    pub fn public_key(&self) -> Option<String> {
        self.inner.read().unwrap().public_key()
    }

    pub fn observed_public_ip(&self) -> Option<String> {
        self.inner.read().unwrap().observed_public_ip()
    }

    pub fn network_status(&self) -> String {
        self.inner.read().unwrap().network_status()
    }

    /// Диагностика прямого канала (стек, внешний адрес, нужен ли обходной
    /// путь). Машинная строка `DIRECT: …`; слова для человека собирает
    /// приложение, см. `DirectChannelText.kt`.
    pub fn direct_channel_status(&self) -> String {
        self.inner.read().unwrap().direct_channel_status()
    }

    /// Настройки пути доставки: «только через relay» и «экономия трафика на
    /// мобильной». Применяются сразу, без перезапуска службы. `metered`
    /// присылает приложение (оно знает про мобильную сеть и «Экономию
    /// трафика» системы), потому что ядро этого не видит.
    pub fn set_network_path_policy(&self, relay_only: bool, save_traffic: bool, metered: bool) {
        self.inner
            .write()
            .unwrap()
            .set_network_path_policy(relay_only, save_traffic, metered)
    }

    /// Брать ли ЧУЖИЕ сообщения на хранение и пересылку прямо сейчас.
    ///
    /// Решает приложение: оно знает про зарядку и тариф, ядро — нет. `false`
    /// закрывает посредничество (чужая копия не попадает ни на диск, ни в
    /// очередь), но не трогает свою переписку: её дорога не меняется.
    pub fn set_foreign_transit_allowed(&self, allowed: bool) {
        self.inner
            .read()
            .unwrap()
            .set_foreign_transit_allowed(allowed)
    }

    /// Разрешён ли приём чужих сообщений сейчас (для диагностики).
    pub fn foreign_transit_allowed(&self) -> bool {
        self.inner.read().unwrap().foreign_transit_allowed()
    }

    /// Действует ли сейчас запрет прямого канала (для диагностики).
    pub fn direct_channel_blocked(&self) -> bool {
        self.inner.read().unwrap().network_path_suppresses_direct()
    }

    /// Kill-switch IPv6 из настроек: `false` — только IPv4. Флаг общий для
    /// процесса (см. `network::dual_stack::set_ipv6_enabled`), поэтому
    /// достаточно выставить его один раз при старте службы и при
    /// переключении; он действует на следующие привязки сокетов и на выбор
    /// адресов.
    pub fn set_ipv6_enabled(&self, enabled: bool) {
        crate::network::dual_stack::set_ipv6_enabled(enabled)
    }

    pub fn connected_peers(&self) -> u64 {
        self.inner.read().unwrap().connected_peers() as u64
    }

    pub fn has_live_swarm_peer(&self) -> bool {
        self.inner.read().unwrap().has_live_swarm_peer()
    }

    pub fn live_swarm_peer_ids(&self) -> Vec<String> {
        self.inner.read().unwrap().live_swarm_peer_ids()
    }

    pub fn external_transport_allowed(&self) -> bool {
        self.inner.read().unwrap().external_transport_allowed()
    }

    pub fn trigger_gossip_discovery(&self) -> bool {
        self.inner.read().unwrap().trigger_gossip_discovery()
    }

    pub fn on_foreground_recovery(&self) -> bool {
        self.inner.read().unwrap().on_foreground_recovery()
    }

    pub fn on_network_available(&self) {
        self.inner.write().unwrap().on_network_available()
    }

    pub fn on_network_lost(&self) {
        self.inner.write().unwrap().on_network_lost()
    }

    pub fn send_message(
        &self,
        message_id: String,
        chat_id: String,
        recipient_id: String,
        text: String,
    ) -> bool {
        // Join the current lifecycle before waiting on an identical message's
        // attempt. A stop/restart must wait for callers already admitted here.
        let core = self.inner.read().unwrap();
        let gate = self.send_gates.for_message(&message_id);
        let _message_attempt = gate.lock().unwrap();
        core.send_message(message_id, chat_id, recipient_id, text)
    }

    pub fn retry_message(
        &self,
        message_id: String,
        chat_id: String,
        recipient_id: String,
        text: String,
    ) -> bool {
        let core = self.inner.read().unwrap();
        let gate = self.send_gates.for_message(&message_id);
        let _message_attempt = gate.lock().unwrap();
        core.retry_message(message_id, chat_id, recipient_id, text)
    }

    pub fn own_relay_message_ids(&self) -> Vec<String> {
        self.inner.read().unwrap().own_relay_message_ids()
    }

    pub fn confirm_message_delivered(&self, message_id: String) -> bool {
        // Serialize with already admitted attempts for this message. Room has
        // committed the ACK before this call; this only frees our relay copy.
        let core = self.inner.read().unwrap();
        let gate = self.send_gates.for_message(&message_id);
        let _message_attempt = gate.lock().unwrap();
        core.confirm_message_delivered(&message_id)
    }

    pub fn receive_message(
        &self,
        message_id: String,
        chat_id: String,
        sender_id: String,
        encrypted_text: String,
        timestamp: i64,
    ) {
        self.inner.read().unwrap().receive_message(
            message_id,
            chat_id,
            sender_id,
            encrypted_text,
            timestamp,
        )
    }

    pub fn mark_message_read(&self, message_id: String) -> bool {
        self.inner.read().unwrap().mark_message_read(&message_id)
    }

    pub fn create_chat(&self, chat_id: String) -> bool {
        self.inner.read().unwrap().create_chat(chat_id)
    }

    pub fn add_contact(&self, user_id: String, display_name: String) -> bool {
        self.inner
            .read()
            .unwrap()
            .add_contact(user_id, display_name)
    }


    pub fn generate_invite(&self) -> String {
        self.inner.read().unwrap().generate_invite()
    }

    pub fn connect_via_invite(&self, link: String) -> bool {
        self.inner.write().unwrap().connect_via_invite(link)
    }
    pub fn send_message_mqtt(&self, to_node_id: String, payload: String) -> bool {
        self.inner.read().unwrap().send_message_mqtt(&to_node_id, &payload)
    }
    pub fn get_chats(&self) -> Vec<ChatFfi> {
        self.inner
            .read()
            .unwrap()
            .get_chats()
            .into_iter()
            .map(chat_to_ffi)
            .collect()
    }

    pub fn get_messages(&self, chat_id: String, limit: u64) -> Vec<MessageFfi> {
        self.inner
            .read()
            .unwrap()
            .get_messages(&chat_id, limit as usize)
            .into_iter()
            .map(message_to_ffi)
            .collect()
    }

    pub fn poll_event(&self) -> Option<CoreEventFfi> {
        self.events.poll().map(event_to_ffi)
    }

    pub fn drain_events(&self) -> Vec<CoreEventFfi> {
        self.events.drain().into_iter().map(event_to_ffi).collect()
    }

    pub fn pending_events(&self) -> u64 {
        self.events.len() as u64
    }

    pub fn await_main_event(&self, timeout_ms: u64) -> bool {
        self.events.wait_for_lane(
            crate::engine::events::EventLane::Main,
            std::time::Duration::from_millis(timeout_ms.min(60_000)),
        )
    }

    pub fn poll_main_event(&self, prefer_interactive: bool) -> Option<CoreEventFfi> {
        self.events.poll_lane(crate::engine::events::EventLane::Main, prefer_interactive).map(event_to_ffi)
    }

    pub fn await_file_event(&self, timeout_ms: u64) -> bool {
        self.events.wait_for_lane(
            crate::engine::events::EventLane::File,
            std::time::Duration::from_millis(timeout_ms.min(60_000)),
        )
    }

    pub fn poll_file_event(&self) -> Option<CoreEventFfi> {
        self.events.poll_lane(crate::engine::events::EventLane::File, false).map(event_to_ffi)
    }

    pub fn relay_custody_mode(&self) -> String {
        self.inner.read().unwrap().relay_custody_mode()
    }

    pub fn relay_quarantine_count(&self) -> u64 {
        self.inner.read().unwrap().relay_quarantine_count()
    }
}

// ============================================================
// Namespace functions
// ============================================================

pub fn initialize_core() -> Result<String, CoreError> {
    logging::init_logger();
    tracing::info!(
        version = APP_VERSION,
        protocol = PROTOCOL_VERSION,
        "P2P Core РёРЅРёС†РёР°Р»РёР·РёСЂРѕРІР°РЅ"
    );
    Ok(format!(
        "P2P Core v{} Р·Р°РїСѓС‰РµРЅ. РџСЂРѕС‚РѕРєРѕР» v{}",
        APP_VERSION, PROTOCOL_VERSION
    ))
}

pub fn get_version() -> String {
    format!("P2P Core v{}", APP_VERSION)
}

/// Сборка ядра для экрана «О приложении»: версия крейта, тег APU (CI задаёт
/// `GITHUB_REF_NAME` на время сборки; вне CI - «local»), набор брокеров.
/// Никаких секретов и адресов здесь быть не должно - строка видна всем.
pub fn core_build_info() -> String {
    let tag = option_env!("GITHUB_REF_NAME").unwrap_or("local");
    let brokers = if cfg!(feature = "mqtt-dual-broker") { "2 брокера" } else { "1 брокер" };
    // Хвост « · MQTT: …» - живая диагностика линка (режим, ConnAck, ошибка).
    // Строку читает человек в настройках своего телефона: секретов нет.
    format!(
        "p2p_core {} · сборка {} · {}{}",
        APP_VERSION,
        tag,
        brokers,
        crate::network::mqtt_transport::mqtt_link_summary()
    )
}

pub fn get_protocol_version() -> u8 {
    PROTOCOL_VERSION
}

pub fn create_engine(display_name: String) -> std::sync::Arc<P2PCoreHandle> {
    std::sync::Arc::new(P2PCoreHandle::new(display_name))
}

pub fn create_engine_with_keys(
    display_name: String,
    public_key: String,
    private_key: String,
) -> std::sync::Arc<P2PCoreHandle> {
    let config = EngineConfig::new(display_name)
        .with_keys(public_key, private_key);
    std::sync::Arc::new(P2PCoreHandle::from_core(P2PCore::new(config)))
}

/// M8-C slice 3: engine с durable encrypted relay custody. Пустые строки ключей
/// означают «сгенерировать новые»; пустой путь запрещён (иначе durable-режим
/// был бы тихо не тем, что заявлено).
pub fn create_engine_durable(
    display_name: String,
    public_key: String,
    private_key: String,
    relay_db_path: String,
) -> std::sync::Arc<P2PCoreHandle> {
    let mut config = EngineConfig::new(display_name).with_relay_db(relay_db_path);
    if !public_key.is_empty() && !private_key.is_empty() {
        config = config.with_keys(public_key, private_key);
    }
    std::sync::Arc::new(P2PCoreHandle::from_core(P2PCore::new(config)))
}

/// M8-C slice 3: установить at-rest ключ из Android Keystore моста.
/// Вызывается ДО start(); 32 байта unwrap-нутого master secret, иначе
/// CryptoError и прежняя установка сохраняется. Материал на диск не пишется.
pub fn install_relay_at_rest_key(
    key_id: u16,
    key_material: Vec<u8>,
) -> Result<(), CoreError> {
    storage::relay_at_rest::install_device_key_source(key_id, &key_material).map_err(|e| {
        CoreError::CryptoError {
            detail: e.to_string(),
        }
    })
}

/// R0.5/S3: install a real Ed25519 signing sidecar before engine start.
/// Invalid material never replaces a previously installed identity.
pub fn install_identity_signing_seed(
    format_version: u8,
    legacy_routing_node_id: String,
    mut seed: Vec<u8>,
) -> Result<(), CoreError> {
    let result = crypto::signing_identity::install_signing_identity(
        format_version,
        legacy_routing_node_id,
        &seed,
    )
    .map(|_| ())
    .map_err(|error| CoreError::CryptoError {
        detail: error.to_string(),
    });
    seed.fill(0);
    result
}

pub fn clear_identity_signing_seed() {
    crypto::signing_identity::clear_signing_identity();
}

/// «Любая сеть»: направить все MQTT-соединения к брокерам через SOCKS5-прокси
/// (лучший из пула, выбранный автопилотом). Применяется при следующем создании
/// MQTT-сессии (локальный мост). Некорректные аргументы молча игнорируются —
/// прежний прокси сохраняется; вызывающая сторона валидирует прокси healthcheck'ом.
pub fn set_mqtt_socks5_proxy(host: String, port: u16, username: String, password: String) {
    let clean_host = host
        .trim()
        .trim_start_matches('[')
        .trim_end_matches(']')
        .to_string();
    let host_ok = !clean_host.is_empty()
        && clean_host.len() <= 253
        && !clean_host.contains(|c: char| c.is_whitespace())
        && !clean_host.contains('|');
    if !host_ok || port == 0 {
        return;
    }
    let next = network::socks5::Socks5ProxyConfig {
        host: clean_host,
        port,
        username,
        password,
    };
    let changed = network::socks5::mqtt_socks5_proxy_config().as_ref() != Some(&next);
    network::socks5::set_mqtt_socks5_proxy_config(next);
    if changed {
        network::mqtt_transport::note_broker_settings_changed();
    }
}

/// «Любая сеть»: убрать SOCKS5-прокси — MQTT снова ходит напрямую.
pub fn clear_mqtt_socks5_proxy() {
    let had_proxy = network::socks5::mqtt_socks5_proxy_config().is_some();
    network::socks5::clear_mqtt_socks5_proxy_config();
    if had_proxy {
        network::mqtt_transport::note_broker_settings_changed();
    }
}

pub fn identity_signing_mode() -> String {
    crypto::signing_identity::signing_identity_mode().to_string()
}

pub fn identity_signing_public_key_hex() -> String {
    crypto::signing_identity::installed_signing_identity()
        .map(|identity| {
            identity
                .public_key()
                .iter()
                .map(|byte| format!("{byte:02x}"))
                .collect()
        })
        .unwrap_or_default()
}

pub fn identity_signing_key_id() -> String {
    crypto::signing_identity::installed_signing_identity()
        .map(|identity| identity.key_id().to_string())
        .unwrap_or_default()
}

pub fn create_identity_signing_binding(created_at_ms: i64) -> Result<Vec<u8>, CoreError> {
    crypto::signing_identity::create_installed_identity_binding(created_at_ms).map_err(|error| {
        CoreError::CryptoError {
            detail: error.to_string(),
        }
    })
}

pub fn verify_identity_signing_binding(binding: Vec<u8>) -> bool {
    crypto::signing_identity::verify_identity_binding(&binding)
}

pub fn identity_signing_binding_matches_installed(binding: Vec<u8>) -> bool {
    crypto::signing_identity::identity_binding_matches_installed(&binding)
}

/// P2: the primary device issues a certificate for another device key (device_id is 16 bytes).
/// Requires the installed account signing identity; the account key never leaves Rust.
pub fn create_device_certificate(
    device_id: Vec<u8>,
    device_public_key: Vec<u8>,
    created_at_ms: i64,
) -> Result<Vec<u8>, CoreError> {
    let id: [u8; 16] = device_id.as_slice().try_into().map_err(|_| CoreError::CryptoError {
        detail: "device id must be 16 bytes".to_string(),
    })?;
    let identity = crypto::signing_identity::installed_signing_identity().ok_or_else(|| {
        CoreError::CryptoError {
            detail: "no installed account signing identity".to_string(),
        }
    })?;
    identity
        .issue_device_certificate(id, &device_public_key, created_at_ms)
        .and_then(|cert| cert.to_bytes())
        .map_err(|error| CoreError::CryptoError {
            detail: error.to_string(),
        })
}

/// P3: result of the primary device's answer to a pairing request.
pub struct PrimaryPairingAnswer {
    pub answer: Vec<u8>,
    pub sas: String,
    pub device_id: Vec<u8>,
}

/// P3: encrypted certificate grant for the new device, plus the certificate kept locally.
pub struct PrimaryPairingGrant {
    pub grant: Vec<u8>,
    pub certificate: Vec<u8>,
}

/// P3: the joiner's first step. `sas` is set when the scanned offer carried the whole
/// handshake (format v2): the code is known at scan time, before any packet is delivered.
pub struct JoinerPairingStart {
    pub request: Vec<u8>,
    pub sas: Option<String>,
}

fn pairing_error(error: crypto::device_pairing::PairingError) -> CoreError {
    CoreError::CryptoError {
        detail: error.to_string(),
    }
}

fn pairing_device_id(bytes: &[u8]) -> Result<[u8; 16], CoreError> {
    bytes.try_into().map_err(|_| CoreError::CryptoError {
        detail: "device id must be 16 bytes".to_string(),
    })
}

fn installed_account_identity() -> Result<std::sync::Arc<crypto::signing_identity::InstalledSigningIdentity>, CoreError> {
    crypto::signing_identity::installed_signing_identity().ok_or_else(|| CoreError::CryptoError {
        detail: "no installed account signing identity".to_string(),
    })
}

fn bytes_to_hex(bytes: &[u8]) -> String {
    bytes.iter().map(|byte| format!("{byte:02x}")).collect()
}

/// P3: the device key id of this installation (16 bytes). Set once at startup; not secret.
pub fn set_local_device_id(device_id: Vec<u8>) {
    match pairing_device_id(&device_id) {
        Ok(id) => network::device_endpoints::set_local_device_id_hex(Some(bytes_to_hex(&id))),
        Err(_) => network::device_endpoints::set_local_device_id_hex(None),
    }
}

/// P3 primary: open a pairing offer (QR payload). Requires the installed account identity and
/// the local device id (set_local_device_id), which the offer names as the request target.
pub fn create_pairing_offer(now_ms: i64) -> Result<Vec<u8>, CoreError> {
    let identity = installed_account_identity()?;
    let local = network::device_endpoints::local_device_id_hex().ok_or_else(|| {
        CoreError::CryptoError {
            detail: "local device id is not set".to_string(),
        }
    })?;
    let device_id = pairing_device_id(&hex_to_bytes(&local)?)?;
    crypto::device_pairing::open_pairing_offer(
        identity.legacy_routing_node_id(),
        identity.public_key(),
        &device_id,
        now_ms,
        &network::device_endpoints::local_contact_hints(),
    )
    .map_err(pairing_error)
}

/// P3 new device: the primary device id named in a scanned offer.
pub fn pairing_offer_primary_device_id(offer: Vec<u8>) -> Result<Vec<u8>, CoreError> {
    crypto::device_pairing::offer_primary_device_id(&offer)
        .map(|id| id.to_vec())
        .map_err(pairing_error)
}

/// P3: contact hints from a scanned offer (socket addresses as text). Empty for v1 offers.
/// The scanning device dials these directly instead of waiting for LAN discovery.
pub fn pairing_offer_contact_hints(offer: Vec<u8>) -> Result<Vec<String>, CoreError> {
    crypto::device_pairing::offer_contact_hints(&offer).map_err(pairing_error)
}

/// P3: remember a direct LAN/public endpoint for one device of the account (from QR hints),
/// so pairing packets to that device go straight to it.
pub fn record_pairing_endpoint(device_id: Vec<u8>, address: String) -> bool {
    let Ok(id) = pairing_device_id(&device_id) else {
        return false;
    };
    let Ok(addr) = address.trim().parse::<std::net::SocketAddr>() else {
        return false;
    };
    network::device_endpoints::record_device_endpoint(&bytes_to_hex(&id), addr);
    true
}

fn hex_to_bytes(hex: &str) -> Result<Vec<u8>, CoreError> {
    if hex.len() % 2 != 0 {
        return Err(CoreError::CryptoError {
            detail: "bad hex".to_string(),
        });
    }
    (0..hex.len())
        .step_by(2)
        .map(|i| {
            u8::from_str_radix(&hex[i..i + 2], 16).map_err(|_| CoreError::CryptoError {
                detail: "bad hex".to_string(),
            })
        })
        .collect()
}

pub fn close_pairing_offer() {
    crypto::device_pairing::close_pairing_offer();
}

/// P3 primary: verify a request from a new device and return the answer and the code to show.
pub fn primary_handle_pairing_request(
    request: Vec<u8>,
    now_ms: i64,
) -> Result<PrimaryPairingAnswer, CoreError> {
    let answer =
        crypto::device_pairing::primary_handle_request(&request, now_ms).map_err(pairing_error)?;
    Ok(PrimaryPairingAnswer {
        answer: answer.answer,
        sas: answer.sas,
        device_id: answer.device_id.to_vec(),
    })
}

/// P3 primary: the user confirmed the code on this device. Issues the certificate and grant.
pub fn primary_confirm_pairing(
    device_id: Vec<u8>,
    now_ms: i64,
) -> Result<PrimaryPairingGrant, CoreError> {
    let id = pairing_device_id(&device_id)?;
    let identity = installed_account_identity()?;
    let granted = crypto::device_pairing::primary_confirm(&id, identity.account_key_pair(), now_ms)
        .map_err(pairing_error)?;
    let certificate = granted.certificate.to_bytes().map_err(|error| CoreError::CryptoError {
        detail: error.to_string(),
    })?;
    Ok(PrimaryPairingGrant {
        grant: granted.grant,
        certificate,
    })
}

/// P3 new device: start from a scanned offer. Returns the request to deliver to the account.
pub fn joiner_start_pairing(
    offer: Vec<u8>,
    device_id: Vec<u8>,
    device_public_key: Vec<u8>,
    now_ms: i64,
) -> Result<JoinerPairingStart, CoreError> {
    let id = pairing_device_id(&device_id)?;
    let started = crypto::device_pairing::joiner_start(&offer, &id, &device_public_key, now_ms)
        .map_err(pairing_error)?;
    Ok(JoinerPairingStart {
        request: started.request,
        sas: started.sas,
    })
}

/// P3 new device: verify the primary's answer. Returns the six-digit code to show.
pub fn joiner_handle_pairing_answer(answer: Vec<u8>, now_ms: i64) -> Result<String, CoreError> {
    crypto::device_pairing::joiner_handle_answer(&answer, now_ms).map_err(pairing_error)
}

/// P3 new device: the user confirmed the code. Returns the verified device certificate bytes.
pub fn joiner_accept_pairing_grant(grant: Vec<u8>, now_ms: i64) -> Result<Vec<u8>, CoreError> {
    crypto::device_pairing::joiner_accept_grant(&grant, now_ms).map_err(pairing_error)
}

pub fn joiner_cancel_pairing() {
    crypto::device_pairing::joiner_cancel();
}

/// P3: after the grant, seal the sync bootstrap text (mirror room token) for the paired
/// device. Empty on failure (no completed pairing for that device).
pub fn primary_seal_pairing_sync(device_id: Vec<u8>, text: String) -> Vec<u8> {
    let Ok(id) = pairing_device_id(&device_id) else {
        return Vec::new();
    };
    crypto::device_pairing::primary_seal_sync(&id, &text).unwrap_or_default()
}

/// P3: open a sync bootstrap packet from the granting device. Empty on failure.
pub fn joiner_open_pairing_sync(packet: Vec<u8>) -> String {
    crypto::device_pairing::joiner_open_sync(&packet).unwrap_or_default()
}

/// P2: public key of a device key seed. The seed is zeroed before returning.
pub fn device_public_key_from_seed(mut seed: Vec<u8>) -> Result<Vec<u8>, CoreError> {
    let result = crypto::device_certificate::device_public_key_from_seed(&seed).map_err(|error| {
        CoreError::CryptoError {
            detail: error.to_string(),
        }
    });
    seed.fill(0);
    result
}

/// P2/P4: receiver-side check of a device certificate against the pinned account key.
pub fn verify_device_certificate_bytes(cert: Vec<u8>, pinned_account_public_key: Vec<u8>) -> bool {
    crypto::device_certificate::DeviceCertificateV1::from_bytes(&cert)
        .map(|parsed| {
            crypto::device_certificate::verify_device_certificate(&parsed, &pinned_account_public_key)
                .is_ok()
        })
        .unwrap_or(false)
}

pub fn create_referral_invite_token(
    identity_binding: Vec<u8>,
    created_at_ms: i64,
    expires_at_ms: i64,
) -> Result<Vec<u8>, CoreError> {
    crypto::signing_identity::create_installed_referral_token(
        &identity_binding,
        created_at_ms,
        expires_at_ms,
    )
    .map_err(|error| CoreError::CryptoError {
        detail: error.to_string(),
    })
}

pub fn verify_referral_invite_token(token: Vec<u8>, now_ms: i64) -> bool {
    crypto::signing_identity::verify_identity_bound_referral_token(&token, now_ms)
}

pub fn verified_referral_inviter_node_id(
    token: Vec<u8>,
    now_ms: i64,
) -> Result<String, CoreError> {
    crypto::signing_identity::verified_referral_inviter_node_id(&token, now_ms).map_err(|error| {
        CoreError::CryptoError {
            detail: error.to_string(),
        }
    })
}

/// F0 on-device acceptance diagnostic. It exercises the production manifest
/// validation and XChaCha20-Poly1305 chunk path without accepting or returning
/// user/key material. Functional file APIs come only with the streaming owner.
pub fn create_file_exchange_binding(
    identity_binding: Vec<u8>,
    mut x25519_secret: Vec<u8>,
    created_at_ms: i64,
) -> Result<Vec<u8>, CoreError> {
    let result = crypto::signing_identity::create_installed_file_exchange_binding(
        &identity_binding,
        &x25519_secret,
        created_at_ms,
    )
    .map_err(|error| CoreError::CryptoError {
        detail: error.to_string(),
    });
    x25519_secret.fill(0);
    result
}

pub fn verify_file_exchange_binding(binding: Vec<u8>) -> bool {
    crypto::signing_identity::verify_file_exchange_binding(&binding)
}

pub fn file_exchange_binding_node_id(binding: Vec<u8>) -> Result<String, CoreError> {
    crypto::signing_identity::file_exchange_binding_node_id(&binding).map_err(|error| {
        CoreError::CryptoError {
            detail: error.to_string(),
        }
    })
}

pub fn file_exchange_binding_public_key(binding: Vec<u8>) -> Result<Vec<u8>, CoreError> {
    crypto::signing_identity::file_exchange_binding_public_key(&binding).map_err(|error| {
        CoreError::CryptoError {
            detail: error.to_string(),
        }
    })
}

pub fn create_file_key_envelope(
    sender_exchange_binding: Vec<u8>,
    recipient_exchange_binding: Vec<u8>,
    mut sender_x25519_secret: Vec<u8>,
    manifest: Vec<u8>,
    mut file_key: Vec<u8>,
) -> Result<Vec<u8>, CoreError> {
    let result = crypto::file_key_envelope::create_file_key_envelope(
        &sender_exchange_binding,
        &recipient_exchange_binding,
        &sender_x25519_secret,
        &manifest,
        &file_key,
    )
    .map_err(|error| CoreError::CryptoError { detail: error.to_string() });
    sender_x25519_secret.fill(0);
    file_key.fill(0);
    result
}

pub fn open_file_key_envelope(
    envelope: Vec<u8>,
    recipient_exchange_binding: Vec<u8>,
    mut recipient_x25519_secret: Vec<u8>,
    manifest: Vec<u8>,
) -> Result<Vec<u8>, CoreError> {
    let result = crypto::file_key_envelope::open_file_key_envelope(
        &envelope,
        &recipient_exchange_binding,
        &recipient_x25519_secret,
        &manifest,
    )
    .map_err(|error| CoreError::CryptoError { detail: error.to_string() });
    recipient_x25519_secret.fill(0);
    result
}

pub fn file_transfer_crypto_self_test() -> bool {
    use crypto::file_transfer::{
        decrypt_file_chunk_v1, encrypt_file_chunk_v1, expected_chunk_count,
        FileTransferManifestV1, CURRENT_FILE_TRANSFER_VERSION, DEFAULT_FILE_CHUNK_BYTES,
    };

    let file_size = u64::from(DEFAULT_FILE_CHUNK_BYTES) * 2;
    let manifest = FileTransferManifestV1 {
        wire_version: CURRENT_FILE_TRANSFER_VERSION,
        transfer_id: [0x61; 16],
        sender_node_id: "pk_0123456789abcdef0123456789abcdef".to_string(),
        recipient_node_id: "pk_fedcba9876543210fedcba9876543210".to_string(),
        display_name: "diagnostic.bin".to_string(),
        media_type: "application/octet-stream".to_string(),
        file_size,
        chunk_size: DEFAULT_FILE_CHUNK_BYTES,
        chunk_count: expected_chunk_count(file_size, DEFAULT_FILE_CHUNK_BYTES),
        file_sha256: [0x62; 32],
        created_at_ms: 1_800_000_000_000,
        expires_at_ms: 1_800_086_400_000,
    };
    let key = [0x63; 32];
    let plaintext = vec![0x64; DEFAULT_FILE_CHUNK_BYTES as usize];
    let Ok(ciphertext) = encrypt_file_chunk_v1(&manifest, &key, 0, &plaintext) else {
        return false;
    };
    if decrypt_file_chunk_v1(&manifest, &key, 0, &ciphertext).ok().as_deref()
        != Some(plaintext.as_slice())
    {
        return false;
    }
    let mut tampered = ciphertext.clone();
    tampered[0] ^= 1;
    if decrypt_file_chunk_v1(&manifest, &key, 0, &tampered).is_ok() {
        return false;
    }
    if decrypt_file_chunk_v1(&manifest, &key, 1, &ciphertext).is_ok() {
        return false;
    }
    let mut changed_manifest = manifest;
    changed_manifest.display_name = "changed.bin".to_string();
    decrypt_file_chunk_v1(&changed_manifest, &key, 0, &ciphertext).is_err()
}

pub fn create_file_transfer_manifest(
    sender_node_id: String,
    recipient_node_id: String,
    display_name: String,
    media_type: String,
    file_size: u64,
    file_sha256: Vec<u8>,
    created_at_ms: i64,
    expires_at_ms: i64,
) -> Result<FileTransferManifestFfi, CoreError> {
    use crypto::file_transfer::{
        expected_chunk_count, FileTransferManifestV1, CURRENT_FILE_TRANSFER_VERSION,
        DEFAULT_FILE_CHUNK_BYTES, FILE_HASH_BYTES, FILE_TRANSFER_ID_BYTES,
    };
    use rand::{rngs::OsRng, RngCore};

    if file_sha256.len() != FILE_HASH_BYTES {
        return Err(CoreError::CryptoError {
            detail: "file SHA-256 must be exactly 32 bytes".to_string(),
        });
    }
    let mut transfer_id = [0u8; FILE_TRANSFER_ID_BYTES];
    let mut rng = OsRng;
    while transfer_id.iter().all(|byte| *byte == 0) {
        rng.fill_bytes(&mut transfer_id);
    }
    let manifest = FileTransferManifestV1 {
        wire_version: CURRENT_FILE_TRANSFER_VERSION,
        transfer_id,
        sender_node_id,
        recipient_node_id,
        display_name,
        media_type,
        file_size,
        chunk_size: DEFAULT_FILE_CHUNK_BYTES,
        chunk_count: expected_chunk_count(file_size, DEFAULT_FILE_CHUNK_BYTES),
        file_sha256: file_sha256
            .try_into()
            .map_err(|_| CoreError::CryptoError {
                detail: "file SHA-256 must be exactly 32 bytes".to_string(),
            })?,
        created_at_ms,
        expires_at_ms,
    };
    file_manifest_to_ffi(manifest)
}

/// K2 (v11.70.25): манифест файла ГРУППЫ - один на всех участников. Вместо
/// адреса получателя в нём метка группы (`grp_<id>`, см.
/// `file_transfer::is_group_scope`), поэтому ключ файла и куски у всех сидов
/// одинаковые: проситель качает разные куски у разных участников и сливает их
/// в один файл. Ключ файла каждому получателю заворачивается отдельно обычным
/// `create_file_key_envelope` с байтами этого манифеста.
pub fn create_group_file_manifest(
    sender_node_id: String,
    group_scope: String,
    display_name: String,
    media_type: String,
    file_size: u64,
    file_sha256: Vec<u8>,
    created_at_ms: i64,
    expires_at_ms: i64,
) -> Result<FileTransferManifestFfi, CoreError> {
    use crypto::file_transfer::{
        expected_chunk_count, FileTransferManifestV1, DEFAULT_FILE_CHUNK_BYTES, FILE_HASH_BYTES,
        FILE_TRANSFER_ID_BYTES, FILE_TRANSFER_VERSION_V3_GROUP,
    };
    use rand::{rngs::OsRng, RngCore};

    if file_sha256.len() != FILE_HASH_BYTES {
        return Err(CoreError::CryptoError {
            detail: "file SHA-256 must be exactly 32 bytes".to_string(),
        });
    }
    let mut transfer_id = [0u8; FILE_TRANSFER_ID_BYTES];
    let mut rng = OsRng;
    while transfer_id.iter().all(|byte| *byte == 0) {
        rng.fill_bytes(&mut transfer_id);
    }
    let manifest = FileTransferManifestV1 {
        wire_version: FILE_TRANSFER_VERSION_V3_GROUP,
        transfer_id,
        sender_node_id,
        recipient_node_id: group_scope,
        display_name,
        media_type,
        file_size,
        chunk_size: DEFAULT_FILE_CHUNK_BYTES,
        chunk_count: expected_chunk_count(file_size, DEFAULT_FILE_CHUNK_BYTES),
        file_sha256: file_sha256
            .try_into()
            .map_err(|_| CoreError::CryptoError {
                detail: "file SHA-256 must be exactly 32 bytes".to_string(),
            })?,
        created_at_ms,
        expires_at_ms,
    };
    file_manifest_to_ffi(manifest)
}

pub fn parse_file_transfer_manifest(
    manifest_bytes: Vec<u8>,
) -> Result<FileTransferManifestFfi, CoreError> {
    let manifest = crypto::file_transfer::FileTransferManifestV1::from_canonical_bytes(
        &manifest_bytes,
    )
    .map_err(file_transfer_error)?;
    file_manifest_to_ffi(manifest)
}

pub fn encrypt_file_transfer_chunk(
    manifest_bytes: Vec<u8>,
    mut file_key: Vec<u8>,
    chunk_index: u64,
    mut plaintext: Vec<u8>,
) -> Result<Vec<u8>, CoreError> {
    let result = crypto::file_transfer::FileTransferManifestV1::from_canonical_bytes(&manifest_bytes)
        .map_err(file_transfer_error)
        .and_then(|manifest| {
            crypto::file_transfer::encrypt_file_chunk_v1(
                &manifest,
                &file_key,
                chunk_index,
                &plaintext,
            )
            .map_err(file_transfer_error)
        });
    file_key.fill(0);
    plaintext.fill(0);
    result
}

pub fn decrypt_file_transfer_chunk(
    manifest_bytes: Vec<u8>,
    mut file_key: Vec<u8>,
    chunk_index: u64,
    ciphertext: Vec<u8>,
) -> Result<Vec<u8>, CoreError> {
    let result = crypto::file_transfer::FileTransferManifestV1::from_canonical_bytes(&manifest_bytes)
        .map_err(file_transfer_error)
        .and_then(|manifest| {
            crypto::file_transfer::decrypt_file_chunk_v1(
                &manifest,
                &file_key,
                chunk_index,
                &ciphertext,
            )
            .map_err(file_transfer_error)
        });
    file_key.fill(0);
    result
}

fn file_manifest_to_ffi(
    manifest: crypto::file_transfer::FileTransferManifestV1,
) -> Result<FileTransferManifestFfi, CoreError> {
    let manifest_bytes = manifest.canonical_bytes().map_err(file_transfer_error)?;
    Ok(FileTransferManifestFfi {
        manifest_bytes,
        transfer_id_hex: manifest
            .transfer_id
            .iter()
            .map(|byte| format!("{byte:02x}"))
            .collect(),
        sender_node_id: manifest.sender_node_id,
        recipient_node_id: manifest.recipient_node_id,
        display_name: manifest.display_name,
        media_type: manifest.media_type,
        file_size: manifest.file_size,
        chunk_size: manifest.chunk_size,
        chunk_count: manifest.chunk_count,
        file_sha256_hex: manifest
            .file_sha256
            .iter()
            .map(|byte| format!("{byte:02x}"))
            .collect(),
        created_at_ms: manifest.created_at_ms,
        expires_at_ms: manifest.expires_at_ms,
    })
}

fn file_transfer_error(error: crypto::file_transfer::FileTransferError) -> CoreError {
    CoreError::CryptoError {
        detail: error.to_string(),
    }
}

/// M8-C slice 3: убрать at-rest ключ (будущий logout/wipe; действует на
/// следующий запуск движка — работающий движок держит свой снимок).
pub fn clear_relay_at_rest_key() {
    storage::relay_at_rest::clear_device_key_source();
}

/// M8-C slice 3: key_id установленного ключа или -1 (диагностика/acceptance;
/// материал не раскрывается).
pub fn relay_at_rest_key_id() -> i64 {
    storage::relay_at_rest::installed_key_id()
        .map(|id| id as i64)
        .unwrap_or(-1)
}
// ============================================================
// Conversion helpers
// ============================================================

fn message_to_ffi(m: Message) -> MessageFfi {
    MessageFfi {
        id: m.id,
        chat_id: m.chat_id,
        sender_id: m.sender_id,
        text: m.content.as_text().unwrap_or("").to_string(),
        status: m.status.as_str().to_string(),
        created_at: m.created_at,
        is_deleted: m.is_deleted,
    }
}

fn chat_to_ffi(c: Chat) -> ChatFfi {
    ChatFfi {
        id: c.id,
        kind: c.kind.as_str().to_string(),
        title: c.title,
        last_message_at: c.last_message_at,
        unread_count: c.unread_count,
    }
}

fn event_to_ffi(e: CoreEvent) -> CoreEventFfi {
    let mut ffi = CoreEventFfi {
        event_type: e.event_type().to_string(),
        node_id: None,
        peer_id: None,
        display_name: None,
        message_id: None,
        chat_id: None,
        sender_id: None,
        text: None,
        status: None,
        timestamp: None,
        is_local: None,
        transfer_id: None,
        chunk_index: None,
        chunk_offset: None,
        ciphertext_chunk_len: None,
        payload: None,
    };

    match e {
        CoreEvent::EngineStarted { node_id } => {
            ffi.node_id = Some(node_id);
        }
        CoreEvent::EngineStopped => {}
        CoreEvent::NetworkStatusChanged { status } => {
            ffi.status = Some(status);
        }
        CoreEvent::PeerDiscovered {
            peer_id,
            display_name,
            is_local,
            observed_at_ms,
        } => {
            ffi.peer_id = Some(peer_id);
            ffi.display_name = Some(display_name);
            ffi.is_local = Some(is_local);
            ffi.timestamp = Some(observed_at_ms);
        }
        CoreEvent::PeerLost { peer_id } => {
            ffi.peer_id = Some(peer_id);
        }
        CoreEvent::MessageReceived {
            message_id,
            chat_id,
            sender_id,
            text,
            timestamp,
        } => {
            ffi.message_id = Some(message_id);
            ffi.chat_id = Some(chat_id);
            ffi.sender_id = Some(sender_id);
            ffi.text = Some(text);
            ffi.timestamp = Some(timestamp);
        }
        CoreEvent::FileChunkReceived {
            transfer_id,
            chunk_index,
            chunk_offset,
            ciphertext_chunk_len,
            ciphertext,
        } => {
            ffi.transfer_id = Some(transfer_id);
            ffi.chunk_index = Some(chunk_index as i64);
            ffi.chunk_offset = Some(chunk_offset);
            ffi.ciphertext_chunk_len = Some(ciphertext_chunk_len);
            ffi.payload = Some(ciphertext);
        }
        CoreEvent::MessageStatusChanged { message_id, status } => {
            ffi.message_id = Some(message_id);
            ffi.status = Some(status);
        }
        CoreEvent::MessageDelivered { message_id } => {
            ffi.message_id = Some(message_id);
        }
        CoreEvent::Error { code, message } => {
            ffi.status = Some(code);
            ffi.text = Some(message);
        }
        CoreEvent::KeysGenerated { public_key } => {
            ffi.node_id = Some(public_key);
        }
    }

    ffi
}

// ============================================================
// Error type
// ============================================================

#[derive(Debug, thiserror::Error)]
pub enum CoreError {
    #[error("РћС€РёР±РєР° РёРЅРёС†РёР°Р»РёР·Р°С†РёРё: {detail}")]
    InitError { detail: String },
    #[error("РћС€РёР±РєР° СЃРµС‚Рё: {detail}")]
    NetworkError { detail: String },
    #[error("РћС€РёР±РєР° РєСЂРёРїС‚РѕРіСЂР°С„РёРё: {detail}")]
    CryptoError { detail: String },
    #[error("РћС€РёР±РєР° Р±Р°Р·С‹ РґР°РЅРЅС‹С…: {detail}")]
    DatabaseError { detail: String },
    #[error("РќРµРёР·РІРµСЃС‚РЅР°СЏ РѕС€РёР±РєР°: {detail}")]
    Unknown { detail: String },
}

// ============================================================
// Tests
// ============================================================

#[cfg(test)]
#[path = "engine/handle_tests.rs"]
mod handle_tests;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn presence_ffi_keeps_original_observation_timestamp() {
        let event = event_to_ffi(CoreEvent::PeerDiscovered {
            peer_id: "pk_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa".into(),
            display_name: "Alice".into(),
            is_local: false,
            observed_at_ms: 1_234_567,
        });
        assert_eq!(event.event_type, "peer_discovered");
        assert_eq!(event.timestamp, Some(1_234_567));
    }

    #[test]
    fn file_transfer_functional_ffi_round_trip() {
        let manifest = create_file_transfer_manifest(
            "pk_0123456789abcdef0123456789abcdef".to_string(),
            "pk_fedcba9876543210fedcba9876543210".to_string(),
            "small.bin".to_string(),
            "application/octet-stream".to_string(),
            5,
            vec![0x11; 32],
            1_800_000_000_000,
            1_800_086_400_000,
        )
        .unwrap();
        let parsed = parse_file_transfer_manifest(manifest.manifest_bytes.clone()).unwrap();
        assert_eq!(parsed.transfer_id_hex, manifest.transfer_id_hex);
        assert_eq!(parsed.file_size, 5);
        let key = vec![0x22; 32];
        let ciphertext = encrypt_file_transfer_chunk(
            manifest.manifest_bytes.clone(),
            key.clone(),
            0,
            b"hello".to_vec(),
        )
        .unwrap();
        assert_eq!(
            decrypt_file_transfer_chunk(manifest.manifest_bytes, key, 0, ciphertext).unwrap(),
            b"hello"
        );
    }

    /// K2: групповой манифест разбирается тем же `parse_file_transfer_manifest`,
    /// куски двух «сидов» с одним ключом совпадают, а метка узла вместо
    /// группы (и наоборот) отвергается.
    #[test]
    fn group_file_manifest_ffi_round_trip() {
        let manifest = create_group_file_manifest(
            "pk_0123456789abcdef0123456789abcdef".to_string(),
            "grp_9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d".to_string(),
            "shared.bin".to_string(),
            "application/octet-stream".to_string(),
            7,
            vec![0x11; 32],
            1_800_000_000_000,
            1_800_086_400_000,
        )
        .unwrap();
        let parsed = parse_file_transfer_manifest(manifest.manifest_bytes.clone()).unwrap();
        assert_eq!(parsed.recipient_node_id, "grp_9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d");
        assert_eq!(parsed.transfer_id_hex, manifest.transfer_id_hex);
        let key = vec![0x22; 32];
        let seed_a = encrypt_file_transfer_chunk(manifest.manifest_bytes.clone(), key.clone(), 0, b"seven!!".to_vec()).unwrap();
        let seed_b = encrypt_file_transfer_chunk(parsed.manifest_bytes.clone(), key.clone(), 0, b"seven!!".to_vec()).unwrap();
        assert_eq!(seed_a, seed_b);
        assert_eq!(
            decrypt_file_transfer_chunk(manifest.manifest_bytes, key, 0, seed_a).unwrap(),
            b"seven!!"
        );
        assert!(create_group_file_manifest(
            "pk_0123456789abcdef0123456789abcdef".to_string(),
            "pk_fedcba9876543210fedcba9876543210".to_string(),
            "shared.bin".to_string(),
            "application/octet-stream".to_string(),
            7,
            vec![0x11; 32],
            1_800_000_000_000,
            1_800_086_400_000,
        )
        .is_err());
        assert!(create_file_transfer_manifest(
            "pk_0123456789abcdef0123456789abcdef".to_string(),
            "grp_g1".to_string(),
            "shared.bin".to_string(),
            "application/octet-stream".to_string(),
            7,
            vec![0x11; 32],
            1_800_000_000_000,
            1_800_086_400_000,
        )
        .is_err());
    }

    #[test]
    fn test_get_version() {
        assert!(get_version().contains("0.1.0"));
    }

    #[test]
    fn test_get_protocol_version() {
        assert_eq!(get_protocol_version(), 1);
    }

    #[test]
    fn test_initialize_core() {
        assert!(initialize_core().is_ok());
    }

    #[test]
    fn test_create_engine() {
        let handle = create_engine("TestUser".into());
        assert!(!handle.is_running());
    }

    #[test]
    fn test_engine_start_stop() {
        let handle = create_engine("TestUser".into());
        assert!(handle.start());
        assert!(handle.is_running());
        handle.stop();
        assert!(!handle.is_running());
    }

    #[test]
    fn test_engine_node_id() {
        let handle = create_engine("Alice".into());
        handle.start();
        assert!(handle.node_id().is_some());
    }

    #[test]
    fn test_engine_create_chat_and_queue_offline() {
        let handle = create_engine("Bob".into());
        handle.start();
        handle.create_chat("c1".into());
        let sent_directly =
            handle.send_message("m1".into(), "c1".into(), "peer1".into(), "Hello".into());
        assert!(!sent_directly);
        let events = handle.drain_events();
        assert!(events.iter().any(|event| {
            event.event_type == "message_status_changed"
                && event.message_id.as_deref() == Some("m1")
                && event.status.as_deref() == Some("queued_offline")
        }));
    }

    #[test]
    fn test_engine_drain_events() {
        let handle = create_engine("Eve".into());
        handle.start();
        let events = handle.drain_events();
        assert!(!events.is_empty());
        let types: Vec<&str> = events.iter().map(|e| e.event_type.as_str()).collect();
        assert!(types.contains(&"engine_started"));
    }
}
