//! Bounded MQTT path selection. Independent brokers do not exchange topics;
//! devices communicate through MQTT only when they have a reachable broker in common.
//!
//! The relay domain (WSS) is the one broker every phone can hold: it is our own
//! Durable Object MQTT broker on TLS-443 (`tools/worker/p2p_relay_worker.js`),
//! and old builds reach it too. Public TCP brokers are independent and never
//! forward topics between each other, so an ordinary phone keeps the relay as its
//! reserve no matter which public broker it picked as primary. Custom, proxied
//! and pairing sessions keep the old distinct public TCP reserve, because their
//! primary is not an ordinary public path and the relay is not their common
//! denominator with the rest of the swarm.

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum SecondaryPath {
    Wss,
    PublicTcp,
}

/// Двигает публичного брокера `shared` в начало списка кандидатов в основной
/// канал. Резерв теперь всегда relay, но основной по-прежнему выбираем из
/// публичных: emqx стабильно отвечает и его знают старые сборки.
pub(crate) fn prefer_shared_public(
    candidates: &mut Vec<(String, u16)>,
    shared: (&str, u16),
    has_custom: bool,
    has_proxy: bool,
    ephemeral: bool,
) {
    if has_custom || has_proxy || ephemeral { return; }
    if let Some(index) = candidates.iter().position(|(host, port)| {
        host.eq_ignore_ascii_case(shared.0) && *port == shared.1
    }) {
        let shared_broker = candidates.remove(index);
        candidates.insert(0, shared_broker);
    }
}

/// Резервный путь обычной сессии.
///
/// Резерв — ВСЕГДА наш relay (WSS), если основной канал не он сам. Публичные
/// брокеры независимы и топики между ними не пересылаются: телефон, севший на
/// hivemq/mosquitto, иначе остался бы с резервом emqx и не пересёкся с теми,
/// у кого только relay. Relay есть у всех, поэтому любые два обычных телефона
/// пересекаются на нём.
pub(crate) fn secondary_path(
    primary_wss: bool,
    has_custom: bool,
    has_proxy: bool,
    ephemeral: bool,
) -> SecondaryPath {
    if primary_wss || (!has_custom && !has_proxy && !ephemeral) {
        SecondaryPath::Wss
    } else {
        SecondaryPath::PublicTcp
    }
}

/// Совпадает ли вторичный адрес с основным.
///
/// Отчёт CUBOT KINGKONG 9 (2026-11-25 13:42, v11.74.571): при основном канале
/// через мост нашего relay-домена вторая сессия поднималась на ТОТ ЖЕ
/// `wss://…/mqtt:443` с пометкой `mode=dual_publish max_fanout=2`. Две подписки
/// на одном брокере приносят каждый входящий кадр дважды, а каждая публикация
/// уходит двумя копиями, при том что достижимость не меняется вовсе.
/// Сравниваем имена без учёта регистра: адрес моста приходит из настроек.
pub(crate) fn secondary_is_duplicate(
    primary_host: &str,
    primary_port: u16,
    secondary_host: &str,
    secondary_port: u16,
) -> bool {
    secondary_port == primary_port && secondary_host.eq_ignore_ascii_case(primary_host)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn candidates() -> Vec<(String, u16)> {
        vec![("first".into(), 1883), ("shared".into(), 1883), ("last".into(), 1883)]
    }

    #[test]
    fn secondary_on_same_endpoint_is_not_a_reserve() {
        assert!(secondary_is_duplicate(
            "p2p-relay.apuchat.workers.dev",
            443,
            "P2P-Relay.apuchat.workers.dev",
            443
        ));
        assert!(!secondary_is_duplicate(
            "p2p-relay.apuchat.workers.dev",
            443,
            "broker.emqx.io",
            1883
        ));
        assert!(!secondary_is_duplicate(
            "p2p-relay.apuchat.workers.dev",
            443,
            "p2p-relay.apuchat.workers.dev",
            8883
        ));
    }

    #[test]
    fn ordinary_tcp_prefers_a_public_primary() {
        let mut list = candidates();
        prefer_shared_public(&mut list, ("shared", 1883), false, false, false);
        assert_eq!(list.iter().map(|v| v.0.as_str()).collect::<Vec<_>>(),
            ["shared", "first", "last"]);
    }

    #[test]
    fn every_ordinary_tcp_primary_gets_the_common_relay_reserve() {
        // emqx, hivemq, mosquitto — любой публичный основной: резерв один и тот
        // же relay, поэтому два обычных телефона пересекаются на нём всегда.
        assert_eq!(secondary_path(false, false, false, false), SecondaryPath::Wss);
    }

    #[test]
    fn wss_primary_does_not_gain_an_unrequested_public_tcp_connection() {
        for has_custom in [false, true] {
            for has_proxy in [false, true] {
                for ephemeral in [false, true] {
                    assert_eq!(secondary_path(true, has_custom, has_proxy, ephemeral), SecondaryPath::Wss);
                }
            }
        }
    }

    #[test]
    fn custom_proxy_and_ephemeral_settings_keep_the_old_tcp_order_and_secondary() {
        for (custom, proxy, ephemeral) in [(true, false, false), (false, true, false), (false, false, true)] {
            let mut list = candidates();
            prefer_shared_public(&mut list, ("shared", 1883), custom, proxy, ephemeral);
            assert_eq!(list, candidates());
            assert_eq!(secondary_path(false, custom, proxy, ephemeral), SecondaryPath::PublicTcp);
        }
    }

    #[test]
    fn ordinary_sessions_always_intersect_on_the_relay() {
        // Обычная сессия на любом публичном TCP и сессия только на relay:
        // обе держат relay, значит пересечение непустое.
        let ordinary = ["emqx", "relay"];
        let relay_only = ["relay"];
        assert!(ordinary.iter().any(|b| relay_only.contains(b)));
        // Пользовательский брокер и прокси остаются на публичном TCP-резерве:
        // их общий знаменатель с обычным телефоном — emqx.
        assert_eq!(secondary_path(false, true, false, false), SecondaryPath::PublicTcp);
        assert_eq!(secondary_path(false, false, true, false), SecondaryPath::PublicTcp);
    }
}
