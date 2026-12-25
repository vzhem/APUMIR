//! # Network Module — Сетевой движок
//!
//! Отвечает за всё, что касается сети:
//!
//! - **quic_client**       — QUIC-соединения через библиотеку `quinn`
//! - **connection_pool**   — пул активных соединений (переиспользование)
//! - **direct_transport**  — один QUIC-endpoint на движок: пул + keep-alive + STUN с порта 7777 (K1)
//! - **mdns**              — обнаружение узлов в локальной сети
//! - **dht**               — Kademlia DHT (следующий этап)
//! - **ice**               — NAT Traversal (следующий этап)
//! - **relay**             — ретрансляция (следующий этап)
//! - **router**            — маршрутизация (следующий этап)
//! - **message_queue**     — store-and-forward (следующий этап)
//! - **presence**          — Gossip Protocol (следующий этап)
//! - **fallback_chain**    — каскадный поиск соединения (следующий этап)
//! - **adaptive_polling**  — экспоненциальный backoff (следующий этап)

pub mod adaptive_polling;
pub mod device_endpoints;
pub mod address_lookup;
pub mod connection_manager;
pub mod custody_relay;
pub mod connection_pool;
pub mod dht;
pub(crate) mod direct_priority;
pub mod direct_transport;
pub mod traffic_priority;
pub mod dual_stack;
pub mod fallback_chain;
pub mod file_control;
pub mod file_custody;
pub mod file_custody_receipt;
pub mod file_custody_relay;
pub mod file_custody_replication;
pub mod file_identity;
pub mod file_path;
pub mod file_session;
pub mod file_session_ingress;
pub mod file_session_owner;
pub mod file_session_receiver;
pub mod file_wire;
pub mod ice;
pub mod mdns;
pub mod message_queue;
pub(crate) mod mqtt_secondary_diagnostics;
pub mod nat_types;
pub mod offline_send;
pub mod peer_exchange;
pub mod peer_assistance;
pub mod helper_delivery;
pub mod helper_quality;
pub mod helper_policy;
pub mod presence;
pub mod presence_dispatch;
pub mod presence_observation;
pub mod presence_scope;
pub mod identity_exchange;
pub mod quic_client;
pub(crate) mod quic_stream;
pub mod relay;
pub mod relay_queue;
pub mod router;
pub mod socks5;
pub mod swarm_first;
pub mod timing;
pub mod wire;

// Реэкспорты для удобства
pub use connection_pool::{ConnectionPool, ConnectionPoolError};
pub use custody_relay::{
    ack_payload, deliver_payload, delivered_message, drop_payload, held_from_envelope,
    offer_payload, parse_ack, parse_drop, parse_envelope_frame, CustodyAck, CustodyHold,
    CustodyOffers, HeldEnvelope, CUSTODY_ACK_PREFIX, CUSTODY_DELIVER_PREFIX,
    CUSTODY_DROP_PREFIX, CUSTODY_OFFER_PREFIX,
};
pub use address_lookup::{
    parse_query, parse_reply, query_payload, reply_payload, reply_payload_multi, AddressLookup,
};
pub use dht::{bucket_index, xor_distance, Bucket, DhtNodeInfo, RoutingTable};
pub use ice::{IceError, StunClient, DEFAULT_STUN_SERVERS};
pub use mdns::{DiscoveredNode, MdnsError, MdnsService};
pub use message_queue::{
    MessageQueue, QueueError, QueuedMessage, DEFAULT_MESSAGE_TTL, MAX_RETRY_COUNT,
};
pub use presence::{GossipDecision, KnownNode, PresenceManager, DEFAULT_GOSSIP_TTL};
pub use presence_scope::{parse_direct_presence, DirectPresence, PresenceMode, PresenceScope};
pub use quic_client::{QuicClient, QuicClientError, QuicConnection};
pub use relay::{DropReason, RelayAction, RelayError, RelayManager, RelayStats};
pub use router::{RouteDecision, Router, RoutingRecord, DEFAULT_TTL};

// ═══════════════════════════════════════════════════════════════════
// ОБЩИЕ ТИПЫ
// ═══════════════════════════════════════════════════════════════════

/// Единый результат сетевых операций.
pub type NetworkResult<T> = Result<T, NetworkError>;

/// Общий тип ошибки для всего сетевого модуля.
///
/// Разные подмодули имеют свои специфические ошибки, но они все
/// могут быть преобразованы в `NetworkError` через `From`.
#[derive(Debug, thiserror::Error)]
pub enum NetworkError {
    #[error("Ошибка QUIC: {0}")]
    Quic(#[from] QuicClientError),

    #[error("Ошибка пула соединений: {0}")]
    ConnectionPool(#[from] ConnectionPoolError),

    #[error("Ошибка mDNS: {0}")]
    Mdns(#[from] MdnsError),

    #[error("Ошибка ICE/STUN: {0}")]
    Ice(#[from] IceError),

    #[error("Ошибка ретрансляции: {0}")]
    Relay(#[from] RelayError),

    #[error("Ошибка очереди сообщений: {0}")]
    Queue(#[from] QueueError),

    #[error("Ошибка ввода-вывода: {0}")]
    Io(#[from] std::io::Error),

    #[error("Таймаут операции")]
    Timeout,

    #[error("Соединение не найдено: {0}")]
    ConnectionNotFound(String),
}

pub mod mqtt_backpressure;
pub mod mqtt_dedup;
#[cfg(feature = "mqtt-dual-broker")]
pub mod mqtt_fanout;
#[cfg(feature = "mqtt-dual-broker")]
pub mod mqtt_topology;
pub mod mqtt_liveness;
pub mod mqtt_overflow;
pub(crate) mod mqtt_wait;
#[cfg(feature = "mqtt-secondary-observe")]
pub mod mqtt_secondary_observer;
pub mod mqtt_transport;
pub mod multi_broker;
