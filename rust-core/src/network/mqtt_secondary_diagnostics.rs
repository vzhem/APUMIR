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

static STATE: AtomicU8 = AtomicU8::new(UNKNOWN);
static TRANSPORT: AtomicU8 = AtomicU8::new(TRANSPORT_UNKNOWN);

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
}

pub(crate) fn connected() {
    set(CONNECTED);
}

pub(crate) fn ready() {
    set(READY);
}

pub(crate) fn backoff() {
    set(BACKOFF);
}

pub(crate) fn stopped() {
    set(STOPPED);
}

pub(crate) fn starting() {
    set(STARTING);
}

fn set(state: u8) {
    STATE.store(state, Ordering::Release);
}

/// Stable, address-free status string for `core_build_info` / apu-diag.
pub(crate) fn summary() -> String {
    #[cfg(not(feature = "mqtt-dual-broker"))]
    return "mqtt_secondary=not_built".to_string();

    #[cfg(feature = "mqtt-dual-broker")]
    render(TRANSPORT.load(Ordering::Acquire), STATE.load(Ordering::Acquire))
}

#[cfg(feature = "mqtt-dual-broker")]
fn render(transport_code: u8, state_code: u8) -> String {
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
    format!("mqtt_secondary={transport}/{state}")
}

#[cfg(all(test, feature = "mqtt-dual-broker"))]
mod tests {
    use super::*;

    #[test]
    fn summary_reports_transport_and_current_lifecycle_without_addresses() {
        assert_eq!(render(TRANSPORT_WSS, STARTING), "mqtt_secondary=wss/starting");
        assert_eq!(render(TRANSPORT_WSS, CONNECTED), "mqtt_secondary=wss/connected");
        assert_eq!(render(TRANSPORT_WSS, READY), "mqtt_secondary=wss/ready");
        assert_eq!(render(TRANSPORT_WSS, BACKOFF), "mqtt_secondary=wss/backoff");
        assert_eq!(render(TRANSPORT_WSS, STOPPED), "mqtt_secondary=wss/stopped");
    }

    #[test]
    fn duplicate_endpoint_is_not_reported_as_a_live_second_connection() {
        assert_eq!(render(TRANSPORT_WSS, DUPLICATE), "mqtt_secondary=wss/same_as_primary");
    }

    #[test]
    fn custom_and_public_tcp_are_distinguished_without_exposing_hosts() {
        assert_eq!(render(TRANSPORT_PUBLIC_TCP, STARTING), "mqtt_secondary=public_tcp/starting");
        assert_eq!(render(TRANSPORT_CUSTOM_TCP, STARTING), "mqtt_secondary=custom_tcp/starting");
    }
}
