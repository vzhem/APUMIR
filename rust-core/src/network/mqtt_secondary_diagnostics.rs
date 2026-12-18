//! Privacy-safe snapshot of the active secondary MQTT path.
//!
//! The primary link alone cannot establish whether two peers share an endpoint:
//! ordinary APU builds may keep WSS as a secondary while TCP is the primary.
//! Export only the transport class and lifecycle state, never a hostname, peer,
//! topic, or message identifier.

use std::sync::atomic::{AtomicU8, Ordering};

const UNKNOWN: u8 = 0;
const STARTING: u8 = 1;
const CONNECTED: u8 = 2;
const READY: u8 = 3;
const BACKOFF: u8 = 4;
const DUPLICATE: u8 = 5;
const STOPPED: u8 = 6;

const TRANSPORT_UNKNOWN: u8 = 0;
const TRANSPORT_WSS: u8 = 1;
const TRANSPORT_PUBLIC_TCP: u8 = 2;
const TRANSPORT_CUSTOM_TCP: u8 = 3;

/// Причина, по которой резерв не жив. Один адрес-независимый код, а не текст
/// ошибки: в строку состояния не должен попасть ни адрес, ни текст исключения.
const REASON_NONE: u8 = 0;
const REASON_NETWORK: u8 = 1;
const REASON_BRIDGE: u8 = 2;
const REASON_CHANNEL: u8 = 3;
const REASON_DUPLICATE: u8 = 4;
const REASON_STOPPED: u8 = 5;

static STATE: AtomicU8 = AtomicU8::new(UNKNOWN);
static TRANSPORT: AtomicU8 = AtomicU8::new(TRANSPORT_UNKNOWN);
static REASON: AtomicU8 = AtomicU8::new(REASON_NONE);

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Transport {
    Wss,
    PublicTcp,
    CustomTcp,
}

/// Record the secondary's selected path when a transport instance is created.
pub(crate) fn configure(transport: Transport, duplicate_of_primary: bool) {
    let transport = match transport {
        Transport::Wss => TRANSPORT_WSS,
        Transport::PublicTcp => TRANSPORT_PUBLIC_TCP,
        Transport::CustomTcp => TRANSPORT_CUSTOM_TCP,
    };
    TRANSPORT.store(transport, Ordering::Release);
    STATE.store(
        if duplicate_of_primary { DUPLICATE } else { STARTING },
        Ordering::Release,
    );
    set_reason(if duplicate_of_primary { REASON_DUPLICATE } else { REASON_NONE });
}

pub(crate) fn connected() {
    set(CONNECTED);
    set_reason(REASON_NONE);
}

pub(crate) fn ready() {
    set(READY);
    set_reason(REASON_NONE);
}

pub(crate) fn backoff() {
    set(BACKOFF);
}

pub(crate) fn stopped() {
    set(STOPPED);
    set_reason(REASON_STOPPED);
}

pub(crate) fn starting() {
    set(STARTING);
}

/// Резерв не поднялся из-за сети (нет ответа, обрыв, таймаут).
pub(crate) fn reason_network() {
    set_reason(REASON_NETWORK);
}

/// Резерву отказал сам мост (HTTP 4xx/5xx на рукопожатии): это не сеть телефона.
pub(crate) fn reason_bridge() {
    set_reason(REASON_BRIDGE);
}

/// Резерв закрыт, потому что канал уведомлений ядра закрылся.
pub(crate) fn reason_channel() {
    set_reason(REASON_CHANNEL);
}

fn set(state: u8) {
    STATE.store(state, Ordering::Release);
}

fn set_reason(reason: u8) {
    REASON.store(reason, Ordering::Release);
}

/// Stable, address-free status string for `core_build_info` / apu-diag.
pub(crate) fn summary() -> String {
    #[cfg(not(feature = "mqtt-dual-broker"))]
    return "mqtt_secondary=not_built".to_string();

    #[cfg(feature = "mqtt-dual-broker")]
    render(
        TRANSPORT.load(Ordering::Acquire),
        STATE.load(Ordering::Acquire),
        REASON.load(Ordering::Acquire),
    )
}

#[cfg(feature = "mqtt-dual-broker")]
fn render(transport_code: u8, state_code: u8, reason_code: u8) -> String {
    let transport = match transport_code {
        TRANSPORT_WSS => "wss",
        TRANSPORT_PUBLIC_TCP => "public_tcp",
        TRANSPORT_CUSTOM_TCP => "custom_tcp",
        _ => "unknown",
    };
    let state = match state_code {
        STARTING => "starting",
        CONNECTED => "connected",
        READY => "ready",
        BACKOFF => "backoff",
        DUPLICATE => "same_as_primary",
        STOPPED => "stopped",
        _ => "unknown",
    };
    // Причина — только фиксированным кодом и только когда она есть: у живого
    // резерва (`ready`/`connected`) она пустая, а у `starting` — это причина
    // последнего отказа, иначе отчёт снова показал бы «starting» без объяснения
    // (отчёт `server67`, 2026-12-18: `wss/starting` не говорил, почему резерв не
    // поднялся).
    let reason = match reason_code {
        REASON_NETWORK => " reason=network",
        REASON_BRIDGE => " reason=bridge_unavailable",
        REASON_CHANNEL => " reason=channel_closed",
        REASON_DUPLICATE => " reason=duplicate",
        REASON_STOPPED => " reason=stopped",
        _ => "",
    };
    format!("mqtt_secondary={transport}/{state}{reason}")
}

#[cfg(all(test, feature = "mqtt-dual-broker"))]
mod tests {
    use super::*;

    #[test]
    fn summary_reports_transport_and_current_lifecycle_without_addresses() {
        assert_eq!(render(TRANSPORT_WSS, STARTING, REASON_NONE), "mqtt_secondary=wss/starting");
        assert_eq!(render(TRANSPORT_WSS, CONNECTED, REASON_NONE), "mqtt_secondary=wss/connected");
        assert_eq!(render(TRANSPORT_WSS, READY, REASON_NONE), "mqtt_secondary=wss/ready");
        assert_eq!(render(TRANSPORT_WSS, BACKOFF, REASON_NONE), "mqtt_secondary=wss/backoff");
        assert_eq!(render(TRANSPORT_WSS, STOPPED, REASON_NONE), "mqtt_secondary=wss/stopped");
    }

    #[test]
    fn duplicate_endpoint_is_not_reported_as_a_live_second_connection() {
        assert_eq!(render(TRANSPORT_WSS, DUPLICATE, REASON_DUPLICATE), "mqtt_secondary=wss/same_as_primary reason=duplicate");
    }

    #[test]
    fn custom_and_public_tcp_are_distinguished_without_exposing_hosts() {
        assert_eq!(render(TRANSPORT_PUBLIC_TCP, STARTING, REASON_NONE), "mqtt_secondary=public_tcp/starting");
        assert_eq!(render(TRANSPORT_CUSTOM_TCP, STARTING, REASON_NONE), "mqtt_secondary=custom_tcp/starting");
    }

    /// Причина обязана доживать до отчёта: без неё `wss/starting` и
    /// `wss/backoff` снова перестанут объяснять, почему резерв не поднялся.
    #[test]
    fn reason_travels_with_the_state_and_a_live_reserve_has_none() {
        assert_eq!(render(TRANSPORT_WSS, BACKOFF, REASON_NETWORK), "mqtt_secondary=wss/backoff reason=network");
        assert_eq!(render(TRANSPORT_WSS, STARTING, REASON_BRIDGE), "mqtt_secondary=wss/starting reason=bridge_unavailable");
        assert_eq!(render(TRANSPORT_WSS, STOPPED, REASON_CHANNEL), "mqtt_secondary=wss/stopped reason=channel_closed");
        assert_eq!(render(TRANSPORT_WSS, READY, REASON_NETWORK), "mqtt_secondary=wss/ready reason=network");
    }
}
