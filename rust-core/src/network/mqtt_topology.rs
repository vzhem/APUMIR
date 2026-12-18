//! Bounded MQTT path selection. Independent brokers do not exchange topics;
//! devices communicate through MQTT only when they have a reachable broker in common.
//!
//! The relay domain (WSS) and the shared public broker are the two endpoints the
//! whole swarm can hold: the relay is our own Durable Object MQTT broker on
//! TLS-443 (`tools/worker/p2p_relay_worker.js`), and old builds reach it too;
//! the shared public broker is the one every public path picks first. Public TCP
//! brokers are independent and never forward topics between each other, so an
//! ordinary phone keeps BOTH common endpoints: whichever of them it chose as
//! primary, the other one is its reserve. A phone whose relay path is dead still
//! meets the swarm on the shared public broker, and a phone whose public path is
//! dead still meets it on the relay. Custom, proxied and pairing sessions keep
//! the old distinct public TCP reserve, because their primary is not an ordinary
//! public path and neither common endpoint is their denominator with the swarm.

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum SecondaryPath {
    Wss,
    PublicTcp,
}

/// Двигает публичного брокера `shared` в начало списка кандидатов в основной
/// канал. Основной по-прежнему выбираем из публичных, когда relay-домен не
/// ответил: emqx стабильно отвечает и его знают старые сборки.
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
/// Обычная сессия держит ОБА общих брокера роя — relay и shared public, —
/// поэтому резерв всегда является тем из них, который не стал основным каналом.
/// Публичные брокеры независимы и топики между ними не пересылаются, поэтому
/// «резерв всегда relay» не спасал бы пару, где relay не проходит у одного из
/// телефона: отчёты `apu-diag/phone-1…4` (v11.74.598) показали ровно это —
/// server7 только на relay, server67 только на `broker.emqx.io` (резерв relay
/// завис в `starting`), и 80 сообщений ждали получателя 6 дней 23 часа.
///
/// Свой брокер, SOCKS5-прокси и парные сессии сохраняют прежний отдельный
/// публичный TCP-резерв: их основной путь не является обычным публичным, и
/// общий знаменатель с роем у них другой.
pub(crate) fn secondary_path(
    primary_wss: bool,
    has_custom: bool,
    has_proxy: bool,
    ephemeral: bool,
) -> SecondaryPath {
    if has_custom || has_proxy || ephemeral {
        SecondaryPath::PublicTcp
    } else if primary_wss {
        SecondaryPath::PublicTcp
    } else {
        SecondaryPath::Wss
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
    fn relay_primary_gets_the_shared_public_reserve() {
        // Основной канал — relay: резерв обязан быть общим публичным брокером.
        // Иначе телефон остаётся только на relay и не пересекается с тем, у кого
        // relay не проходит (отчёты phone-1…4: server7 только relay против
        // server67 только emqx — 80 сообщений ждали 6 дней 23 часа).
        assert_eq!(secondary_path(true, false, false, false), SecondaryPath::PublicTcp);
    }

    #[test]
    fn custom_proxy_and_ephemeral_settings_keep_the_old_tcp_order_and_secondary() {
        for (custom, proxy, ephemeral) in [(true, false, false), (false, true, false), (false, false, true)] {
            let mut list = candidates();
            prefer_shared_public(&mut list, ("shared", 1883), custom, proxy, ephemeral);
            assert_eq!(list, candidates());
            assert_eq!(secondary_path(false, custom, proxy, ephemeral), SecondaryPath::PublicTcp);
            assert_eq!(secondary_path(true, custom, proxy, ephemeral), SecondaryPath::PublicTcp);
        }
    }

    #[test]
    fn ordinary_sessions_hold_both_common_brokers() {
        // Ключевой инвариант: как бы ни выбрался основной канал, обычная сессия
        // держит и relay, и shared public. Значит любые две обычные сессии
        // пересекаются хотя бы на одном из них, если каждый телефон дотягивается
        // хотя бы до одного.
        for primary_wss in [false, true] {
            let secondary = secondary_path(primary_wss, false, false, false);
            let holds_relay = primary_wss || secondary == SecondaryPath::Wss;
            let holds_public = !primary_wss || secondary == SecondaryPath::PublicTcp;
            assert!(holds_relay, "primary_wss={primary_wss}: relay не удержан");
            assert!(holds_public, "primary_wss={primary_wss}: публичный не удержан");
        }
        // Пользовательский брокер и прокси остаются на публичном TCP-резерве:
        // их общий знаменатель с обычным телефоном — emqx.
        assert_eq!(secondary_path(false, true, false, false), SecondaryPath::PublicTcp);
        assert_eq!(secondary_path(false, false, true, false), SecondaryPath::PublicTcp);
    }
}
