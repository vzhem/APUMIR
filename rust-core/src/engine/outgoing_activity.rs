//! Bounded outgoing-activity piggyback gate for idle network minimization.
//!
//! When the device is idle (no genuine user-initiated outgoing correspondence),
//! background discovery, STUN refreshes, mDNS re-browsing, personal presence
//! fan-out, and auxiliary gossip remain dormant so the radio and CPU can sleep.
//!
//! As soon as the user sends a correspondence message, retries an outgoing
//! message, sends a file chunk, or explicitly triggers manual discovery, an
//! active piggyback window of [`PIGGYBACK_WINDOW_MS`] (15 seconds) opens and
//! wakes sleeping tasks immediately so auxiliary exchanges ride the already-hot
//! radio tail.

use std::sync::atomic::{AtomicI64, AtomicU64, Ordering};
use std::time::Duration;
use tokio::sync::Notify;

/// Process-wide radio & wakeup counters emitted into logcat (`APU_POWER: ...`)
/// so the «Логи» report attributes energy/radio cost without changing `lib.udl`.
pub struct NativePowerCounters {
    pub piggyback_windows: AtomicU64,
    pub stun_probes: AtomicU64,
    pub mdns_scans: AtomicU64,
    pub mdns_publishes: AtomicU64,
    pub pex_rounds: AtomicU64,
    pub direct_presence_rounds: AtomicU64,
    pub mqtt_presence_publishes: AtomicU64,
    pub mqtt_gossip_publishes: AtomicU64,
    pub mqtt_relay_publishes: AtomicU64,
    pub mqtt_inbound_events: AtomicU64,
    /// Входящие кадры ИМЕННО с нашего моста (WSS через Cloudflare).
    pub mqtt_inbound_relay: AtomicU64,
    /// Входящие кадры с ПУБЛИЧНОГО брокера (emqx.io и подобные).
    pub mqtt_inbound_public: AtomicU64,
    /// Сколько входящих кадров отброшено как точный дубль второго брокера.
    pub mqtt_inbound_duplicates: AtomicU64,
    pub quic_connects_out: AtomicU64,
    pub quic_accepts_in: AtomicU64,
    pub quic_frames_out: AtomicU64,
    pub quic_frames_in: AtomicU64,
    pub quic_idle_closed: AtomicU64,
    // Расширенная телеметрия отказов (диаг 2026-12-26, пп. F): причины, по
    // которым прямой путь не состоялся, — иначе «не соединяется напрямую»
    // виден только по хвосту журнала.
    /// Заявка не дождалась дорожки в бюджете вызывающего (lane занят/очередь).
    pub quic_fail_queue: AtomicU64,
    /// Адрес был, соединение открыть не удалось (таймаут/отказ обоих стеков).
    pub quic_fail_connect: AtomicU64,
    /// Нет ни живого соединения, ни адреса для нового.
    pub quic_fail_no_route: AtomicU64,
    /// Соединение было, запись стрима не уложилась в STREAM_TIMEOUT.
    pub quic_fail_stream_timeout: AtomicU64,
    /// Соединение было, запись стрима оборвалась иначе.
    pub quic_fail_stream: AtomicU64,
    /// Публичный адрес телефона реально менялся за запуск (STUN/отражение).
    pub public_addr_changes: AtomicU64,
    /// Принятые объявления presence текущей версии (события, не узлы).
    pub presence_current_version: AtomicU64,
    /// Принятые объявления presence старшей/прошлой версии в допуске.
    pub presence_old_version: AtomicU64,
    /// Объявления presence слишком старой версии, отброшены фильтром.
    pub presence_rejected_version: AtomicU64,
    /// Перезапуски MQTT-сессии по причинам (кумулятивно за процесс).
    pub mqtt_restart_stalled: AtomicU64,
    pub mqtt_restart_channel_closed: AtomicU64,
    pub mqtt_restart_task_finished: AtomicU64,
    pub mqtt_restart_probe_stopped: AtomicU64,
    /// Осознанные пересоздания: смена брокера в настройках / rebuild пути.
    pub mqtt_restart_planned: AtomicU64,
    /// Сколько мс прошло от старта цикла сессии до ПЕРВОЙ готовой сессии
    /// (-1 — ещё не была готова). Это длительность жёлтой плашки
    /// «Подключение...» при входе — мерится, а не гадается (диаг 2026-12-26).
    pub mqtt_first_ready_ms: AtomicI64,
    /// Всего ConnAck обоих брокеров с запуска движка: каждое внутреннее
    /// переподключение rumqttc даёт ConnAck без рестарта сессии — флап
    /// связи виден только здесь.
    pub mqtt_connacks: AtomicU64,
    /// Раундов PEX, в которых пробы по публичным адресам были подавлены
    /// из-за признаков мёртвого UDP (нет STUN и нет ни одного подключения).
    pub pex_public_suppressed_rounds: AtomicU64,
    /// Сколько записей relay-очереди восстановлено из durable при старте
    /// и сколько это заняло (опросный снимок `sess=`).
    pub queue_restore_count: AtomicU64,
    pub queue_restore_ms: AtomicU64,
    /// Часть queue_restore_ms: purge протухших записей при старте (диаг J:
    /// restore 10513 мс против обычных ~1200 — без разделения не видно, что именно тормозило).
    pub queue_restore_purge_ms: AtomicU64,
    /// Сколько раз ConnAck НЕ сбросил лестницу реконнекта из-за короткой
    /// предыдущей сессии (флап-демпфирование сработало, диаг J).
    pub mqtt_flap_damps: AtomicU64,
    // Причины провала STUN-кругов (2026-12-27, @server7: STUN ни разу не
    // ответил, а почему — из отчёта видно не было). Различают «нет DNS»,
    // «UDP наружу мёртв» (таймауты), «ответ пришёл, но битый» и отказ send.
    pub stun_fail_resolve: AtomicU64,
    pub stun_fail_timeout: AtomicU64,
    pub stun_fail_bad_response: AtomicU64,
    pub stun_fail_send: AtomicU64,
    /// QUIC-подключений, умерших именно таймаутом CONNECT_TIMEOUT (из них
    /// цели молчали: нет маршрута/неверный порт/NAT) — часть `quic_fail_connect`.
    pub quic_fail_connect_timeout: AtomicU64,
}

impl NativePowerCounters {
    pub const fn new() -> Self {
        Self {
            piggyback_windows: AtomicU64::new(0),
            stun_probes: AtomicU64::new(0),
            mdns_scans: AtomicU64::new(0),
            mdns_publishes: AtomicU64::new(0),
            pex_rounds: AtomicU64::new(0),
            direct_presence_rounds: AtomicU64::new(0),
            mqtt_presence_publishes: AtomicU64::new(0),
            mqtt_gossip_publishes: AtomicU64::new(0),
            mqtt_relay_publishes: AtomicU64::new(0),
            mqtt_inbound_events: AtomicU64::new(0),
            mqtt_inbound_relay: AtomicU64::new(0),
            mqtt_inbound_public: AtomicU64::new(0),
            mqtt_inbound_duplicates: AtomicU64::new(0),
            quic_connects_out: AtomicU64::new(0),
            quic_accepts_in: AtomicU64::new(0),
            quic_frames_out: AtomicU64::new(0),
            quic_frames_in: AtomicU64::new(0),
            quic_idle_closed: AtomicU64::new(0),
            quic_fail_queue: AtomicU64::new(0),
            quic_fail_connect: AtomicU64::new(0),
            quic_fail_no_route: AtomicU64::new(0),
            quic_fail_stream_timeout: AtomicU64::new(0),
            quic_fail_stream: AtomicU64::new(0),
            public_addr_changes: AtomicU64::new(0),
            presence_current_version: AtomicU64::new(0),
            presence_old_version: AtomicU64::new(0),
            presence_rejected_version: AtomicU64::new(0),
            mqtt_restart_stalled: AtomicU64::new(0),
            mqtt_restart_channel_closed: AtomicU64::new(0),
            mqtt_restart_task_finished: AtomicU64::new(0),
            mqtt_restart_probe_stopped: AtomicU64::new(0),
            mqtt_restart_planned: AtomicU64::new(0),
            mqtt_first_ready_ms: AtomicI64::new(-1),
            mqtt_connacks: AtomicU64::new(0),
            pex_public_suppressed_rounds: AtomicU64::new(0),
            queue_restore_count: AtomicU64::new(0),
            queue_restore_ms: AtomicU64::new(0),
            queue_restore_purge_ms: AtomicU64::new(0),
            mqtt_flap_damps: AtomicU64::new(0),
            stun_fail_resolve: AtomicU64::new(0),
            stun_fail_timeout: AtomicU64::new(0),
            stun_fail_bad_response: AtomicU64::new(0),
            stun_fail_send: AtomicU64::new(0),
            quic_fail_connect_timeout: AtomicU64::new(0),
        }
    }

    pub fn summary_line(&self, active_window: bool) -> String {
        format!(
            "APU_POWER: window_active={} windows={} stun={} mdns_scan={} mdns_pub={} pex={} ppres={} mqtt_pres={} mqtt_gossip={} mqtt_relay_out={} mqtt_in={} mqtt_in_relay={} mqtt_in_public={} mqtt_in_dup={} quic_conn_out={} quic_conn_in={} quic_out={} quic_in={} quic_idle_closed={}",
            active_window,
            self.piggyback_windows.load(Ordering::Relaxed),
            self.stun_probes.load(Ordering::Relaxed),
            self.mdns_scans.load(Ordering::Relaxed),
            self.mdns_publishes.load(Ordering::Relaxed),
            self.pex_rounds.load(Ordering::Relaxed),
            self.direct_presence_rounds.load(Ordering::Relaxed),
            self.mqtt_presence_publishes.load(Ordering::Relaxed),
            self.mqtt_gossip_publishes.load(Ordering::Relaxed),
            self.mqtt_relay_publishes.load(Ordering::Relaxed),
            self.mqtt_inbound_events.load(Ordering::Relaxed),
            self.mqtt_inbound_relay.load(Ordering::Relaxed),
            self.mqtt_inbound_public.load(Ordering::Relaxed),
            self.mqtt_inbound_duplicates.load(Ordering::Relaxed),
            self.quic_connects_out.load(Ordering::Relaxed),
            self.quic_accepts_in.load(Ordering::Relaxed),
            self.quic_frames_out.load(Ordering::Relaxed),
            self.quic_frames_in.load(Ordering::Relaxed),
            self.quic_idle_closed.load(Ordering::Relaxed),
        )
    }
}

pub static POWER_COUNTERS: NativePowerCounters = NativePowerCounters::new();

/// Duration of the outgoing piggyback window after a genuine user send (15 s).
pub const PIGGYBACK_WINDOW_MS: i64 = 15_000;

/// Quiet STUN refresh interval when completely idle (30 minutes).
pub const IDLE_STUN_REFRESH_SECS: u64 = 30 * 60;

/// Minimum STUN age before refreshing inside an outgoing piggyback window (2 minutes).
/// Через сколько миллисекунд отражение STUN считается устаревшим и его нужно
/// обновить внутри окна исходящей отправки.
///
/// Было 2 минуты. Отчёт CUBOT KINGKONG 9 (2026-11-24 23:39, 5 ч 13 мин, на
/// зарядке): `stun=349`, `mdns_scan=720`, `pex=384`, `ppres=290` — то есть
/// телефон будил радио примерно каждые 10 секунд, а публичный адрес за сессию
/// не менялся ни разу (все раунды вернули тот же ответ). Смена сети по-прежнему
/// обновляет отражение немедленно (`note_network_reset`), поэтому редкий
/// плановый опрос ничего не теряет: пять минут — это всё ещё много чаще, чем
/// меняется NAT-привязка.
pub const PIGGYBACK_STUN_MIN_AGE_MS: i64 = 5 * 60 * 1_000;

/// Quiet mDNS browse/re-publish interval when completely idle (20 minutes).
pub const IDLE_MDNS_REFRESH_SECS: u64 = 20 * 60;

/// Auxiliary/service `chat_id` scopes that carry metadata, directory sync, or
/// transport signals rather than user-initiated correspondence.
const AUXILIARY_CHAT_SCOPES: &[&str] = &[
    "nicknames",
    "avatars",
    "birthdays",
    "emoji-status",
    "capabilities",
    "whois",
    "direct",
    "pairing",
    "addrbook-backup",
    "stickers",
    "gifs",
    "heart-game",
    "peer-rank",
];

/// Returns `true` when an outgoing `send_message_inner` call represents genuine
/// user correspondence (including sealed `APU1|` / `APUS1|` envelopes) rather
/// than an auxiliary/ephemeral/control frame.
pub fn is_user_correspondence_send(
    message_id: &str,
    chat_id: &str,
    payload: &[u8],
) -> bool {
    let trimmed = chat_id.trim();
    if trimmed.is_empty()
        || AUXILIARY_CHAT_SCOPES.contains(&trimmed)
        || message_id.starts_with("peer-rank:")
        || message_id.starts_with("push1-")
        || message_id.starts_with("fh")
        // Фоновые «тихие» кадры: видеоаватары, гифки/стикеры, видео-кружки
        // собеседника, отклики, отметки о прочтении. Всё это летит и тогда,
        // когда человек ничего не отправлял, и открывать по ним 15-секундное
        // окно радио/STUN/mDNS/PEX — значит держать телефон на связи без
        // единой человеческой отправки. Отчёт `сервер7` (2026-11-21): 40 окон
        // отправки при 0 сообщениях в чате.
        // Проверяем ОБА поля: id кадра начинается с того же префикса
        // (`avatar-video-announce:<uuid>`), а `chat_id` здесь — узел собеседника
        // (`pk_…`). Раньше смотрели только на `chat_id` и фоновое объявление
        // всё равно открывало окно.
        || message_id.starts_with("avatar-video-announce:")
        || message_id.starts_with("avatar-video-ready:")
        || chat_id.starts_with("avatar-video-announce:")
        || chat_id.starts_with("avatar-video-ready:")
    {
        return false;
    }
    // Явная подсказка Android в транспортном ID (`eph1-…`) означает служебный
    // кадр: `message_kind` уже говорит об этом, но проверяем ещё раз до разбора
    // тела — тело может быть запечатано как обычная переписка.
    crate::network::relay_queue::message_kind(message_id, trimmed, payload)
        == crate::network::relay_queue::RelayPayloadKind::Correspondence
}

/// Открывает ли ВЫЗОВ замок «человек что-то отправил», а не сама полезность кадра.
///
/// User-initiated retry (`refresh_retention`) historically opened the gate
/// unconditionally. That was wrong for background callers: Android's outbox
/// pump, deletion/custody repair and control-message retries all call
/// `retryMessage`, and each such call bought a 15-second radio window plus a
/// blocking helper attempt — while no person had typed anything. The frame
/// itself decides now; the retry flag only keeps its real meaning (refresh the
/// absolute relay retention).
pub fn is_user_activity_send(
    message_id: &str,
    chat_id: &str,
    payload: &[u8],
) -> bool {
    is_user_correspondence_send(message_id, chat_id, payload)
}

#[derive(Debug, Default)]
pub struct OutgoingActivityGate {
    window_until_ms: AtomicI64,
    last_stun_ok_ms: AtomicI64,
    network_generation: AtomicU64,
    network_notify: Notify,
    notify: Notify,
}

impl OutgoingActivityGate {
    pub fn new() -> Self {
        Self {
            window_until_ms: AtomicI64::new(0),
            last_stun_ok_ms: AtomicI64::new(0),
            network_generation: AtomicU64::new(0),
            network_notify: Notify::new(),
            notify: Notify::new(),
        }
    }

    /// Open or extend the 15-second outgoing piggyback window and wake all
    /// dormant background tasks waiting on [`Self::sleep_or_wake`].
    pub fn note_user_outgoing(&self, now_ms: i64) {
        let next_until = now_ms.saturating_add(PIGGYBACK_WINDOW_MS);
        let mut prev = self.window_until_ms.load(Ordering::Relaxed);
        while next_until > prev {
            match self.window_until_ms.compare_exchange_weak(
                prev,
                next_until,
                Ordering::AcqRel,
                Ordering::Acquire,
            ) {
                Ok(_) => {
                    if prev <= now_ms {
                        POWER_COUNTERS.piggyback_windows.fetch_add(1, Ordering::Relaxed);
                        tracing::info!(
                            "{}",
                            POWER_COUNTERS.summary_line(true)
                        );
                    }
                    break;
                }
                Err(actual) => prev = actual,
            }
        }
        self.notify.notify_waiters();
    }

    /// Wake sleeping tasks on real network change without claiming a user send,
    /// resetting the cached STUN freshness timestamp so STUN re-probes once.
    pub fn note_network_reset(&self) {
        self.last_stun_ok_ms.store(0, Ordering::Release);
        self.network_generation.fetch_add(1, Ordering::AcqRel);
        self.network_notify.notify_waiters();
        self.notify.notify_waiters();
    }

    /// Whether we are currently inside the 15-second outgoing piggyback window.
    pub fn is_active(&self, now_ms: i64) -> bool {
        self.window_until_ms.load(Ordering::Acquire) > now_ms
    }

    /// Remaining milliseconds in the current piggyback window, or `0` if idle.
    pub fn remaining_ms(&self, now_ms: i64) -> u64 {
        let until = self.window_until_ms.load(Ordering::Acquire);
        if until > now_ms {
            (until - now_ms) as u64
        } else {
            0
        }
    }

    /// Record a successful STUN reflection timestamp.
    pub fn note_stun_reflected(&self, now_ms: i64) {
        self.last_stun_ok_ms.store(now_ms, Ordering::Release);
    }

    /// Момент последнего успешного STUN (0 — ещё ни разу в этой сети).
    pub fn last_stun_ok_ms(&self) -> i64 {
        self.last_stun_ok_ms.load(Ordering::Acquire)
    }

    /// Whether STUN has never succeeded in this network epoch or is stale enough
    /// (`>= PIGGYBACK_STUN_MIN_AGE_MS`) to warrant a refresh inside an outgoing
/// piggyback window.
    pub fn stun_needs_piggyback_refresh(&self, now_ms: i64) -> bool {
        let last = self.last_stun_ok_ms.load(Ordering::Acquire);
        last <= 0 || now_ms.saturating_sub(last) >= PIGGYBACK_STUN_MIN_AGE_MS
    }

    /// Через сколько миллисекунд снимок STUN станет устаревшим.
    ///
    /// `0` — уже устарел (или не было ни одного ответа): тогда ждать нечего.
    /// Нужно, чтобы вне окна переписки цикл STUN спал до истечения свежести, а
    /// не опрашивал сервер просто потому, что окно закрылось.
    pub fn stun_refresh_due_in_ms(&self, now_ms: i64) -> u64 {
        let last = self.last_stun_ok_ms.load(Ordering::Acquire);
        if last <= 0 {
            return 0;
        }
        let age = now_ms.saturating_sub(last).max(0);
        if age >= PIGGYBACK_STUN_MIN_AGE_MS {
            0
        } else {
            (PIGGYBACK_STUN_MIN_AGE_MS - age) as u64
        }
    }

    /// Snapshot before a STUN attempt, so a network reset during that attempt
    /// can bypass the failure backoff without being lost.
    pub fn network_generation(&self) -> u64 {
        self.network_generation.load(Ordering::Acquire)
    }

    /// Failed STUN must not be retried on every ordinary outbox send. Only a
    /// network change bypasses its backoff. Register before checking the epoch
    /// to avoid losing a reset between the check and sleeping.
    pub async fn sleep_stun_failure_backoff(&self, duration: Duration, generation: u64) {
        let notified = self.network_notify.notified();
        tokio::pin!(notified);
        notified.as_mut().enable();
        if self.network_generation() != generation { return; }
        tokio::select! {
            _ = tokio::time::sleep(duration) => {},
            _ = &mut notified => {},
        }
    }

    /// Sleep up to `duration`, returning early (`true`) if outgoing activity or
    /// a network reset wakes the gate.
    pub async fn sleep_or_wake(&self, duration: Duration) -> bool {
        let notified = self.notify.notified();
        tokio::select! {
            _ = tokio::time::sleep(duration) => false,
            _ = notified => true,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sealed_apu1_chat_envelope_is_user_correspondence_while_service_frames_are_not() {
        assert!(is_user_correspondence_send(
            "msg-1",
            "chat-alice",
            b"APU1|sealed-ciphertext",
        ));
        assert!(is_user_correspondence_send(
            "msg-2",
            "group-123",
            b"APUS1|sealed-sender-ciphertext",
        ));
        assert!(!is_user_correspondence_send(
            "nick-1",
            "nicknames",
            b"APU1|sealed-nick",
        ));
        assert!(!is_user_correspondence_send(
            "av-1",
            "avatars",
            b"APU1|sealed-avatar",
        ));
        assert!(!is_user_correspondence_send(
            "bday-1",
            "birthdays",
            b"APU1|sealed-bday",
        ));
        assert!(!is_user_correspondence_send(
            "typing-1",
            "chat-alice",
            b"APUTYP1|1",
        ));
        assert!(!is_user_correspondence_send(
            "ppres-1",
            "direct",
            b"ppres|pk_a|Alice|1.2.3.4:7777|1|1000",
        ));
        assert!(!is_user_correspondence_send(
            "heart-1",
            "chat-alice",
            b"APUTYP1|APUGAME1|score|42",
        ));
        assert!(!is_user_correspondence_send(
            "push1-epoch-pk_a",
            "chat-alice",
            b"APU1|sealed-push-epoch",
        ));
        assert!(!is_user_correspondence_send(
            "eph1-00000000-0000-4000-8000-000000000001",
            "chat-alice",
            b"APU1|sealed-heart-or-story",
        ));
        assert!(!is_user_correspondence_send(
            "peer-rank:00000000-0000-4000-8000-000000000002",
            "chat-alice",
            b"APU1|sealed-rank-broadcast",
        ));
        // Фоновые кадры видеоаватара: собеседник их не ждёт как переписку, и
        // человек в этот момент ничего не отправлял (отчёт сервер7: 40 окон
        // отправки при 0 сообщениях в чате).
        assert!(!is_user_correspondence_send(
            "avatar-video-announce:00000000-0000-4000-8000-000000000003",
            "pk_alice",
            b"APUGRP1|avv1|an|pk_alice||0|1|1700000000000",
        ));
        assert!(!is_user_correspondence_send(
            "avatar-video-ready:00000000-0000-4000-8000-000000000004",
            "pk_alice",
            b"APUGRP1|avv1|rd|pk_alice|deadbeef",
        ));
    }

    #[test]
    fn a_background_retry_does_not_open_the_radio_window_by_itself() {
        // Фоновые досылки (насос очереди, удаление, сверка кастодии) зовут
        // retryMessage: сам факт повтора больше не открывает окно — его
        // открывает только настоящая переписка.
        assert!(!is_user_activity_send(
            "eph1-00000000-0000-4000-8000-000000000005",
            "chat-alice",
            b"APU1|sealed-control",
        ));
        assert!(is_user_activity_send("msg-1", "chat-alice", b"APU1|sealed-chat"));
    }

    #[test]
    fn piggyback_window_opens_for_15_seconds_and_monotonic_extends() {
        let gate = OutgoingActivityGate::new();
        assert!(!gate.is_active(1_000));
        assert_eq!(gate.remaining_ms(1_000), 0);

        gate.note_user_outgoing(1_000);
        assert!(gate.is_active(1_000));
        assert!(gate.is_active(15_999));
        assert!(!gate.is_active(16_000));
        assert_eq!(gate.remaining_ms(6_000), 10_000);

        // Earlier timestamp never shrinks an open window.
        gate.note_user_outgoing(500);
        assert!(gate.is_active(15_999));
    }

    #[tokio::test]
    async fn sleep_or_wake_returns_immediately_when_user_outgoing_fires() {
        let gate = std::sync::Arc::new(OutgoingActivityGate::new());
        let gate_waiter = std::sync::Arc::clone(&gate);
        let waiter = tokio::spawn(async move {
            gate_waiter.sleep_or_wake(Duration::from_secs(60)).await
        });
        tokio::task::yield_now().await;
        gate.note_user_outgoing(10_000);
        let woken = tokio::time::timeout(Duration::from_secs(2), waiter)
            .await
            .expect("must wake promptly")
            .expect("task must succeed");
        assert!(woken);
    }

    #[tokio::test(start_paused = true)]
    async fn stun_failure_backoff_ignores_sends_but_network_change_interrupts() {
        let gate = std::sync::Arc::new(OutgoingActivityGate::new());
        let snapshot = gate.network_generation();
        let waiter_gate = gate.clone();
        let waiter = tokio::spawn(async move {
            waiter_gate.sleep_stun_failure_backoff(Duration::from_secs(600), snapshot).await;
        });
        tokio::task::yield_now().await;
        gate.note_user_outgoing(10_000);
        tokio::task::yield_now().await;
        assert!(!waiter.is_finished(), "background send must not cancel STUN backoff");
        gate.note_network_reset();
        waiter.await.expect("network reset wakes STUN backoff");
        // Reset during the probe, before the wait is registered, must also wake.
        gate.sleep_stun_failure_backoff(Duration::from_secs(600), snapshot).await;
    }

    #[tokio::test(start_paused = true)]
    async fn stun_failure_backoff_expires_without_network_change() {
        let gate = std::sync::Arc::new(OutgoingActivityGate::new());
        let generation = gate.network_generation();
        let other = gate.clone();
        let waiter = tokio::spawn(async move {
            other.sleep_stun_failure_backoff(Duration::from_secs(600), generation).await;
        });
        tokio::task::yield_now().await;
        tokio::time::advance(Duration::from_secs(599)).await;
        assert!(!waiter.is_finished());
        tokio::time::advance(Duration::from_secs(1)).await;
        waiter.await.expect("backoff must expire");
    }

    #[test]
    fn stun_piggyback_refresh_respects_freshness_window_and_network_reset() {
        let gate = OutgoingActivityGate::new();
        assert!(gate.stun_needs_piggyback_refresh(100_000));
        gate.note_stun_reflected(100_000);
        // Минута — ещё свежо: плановый опрос не нужен (см. константу: 5 минут).
        assert!(!gate.stun_needs_piggyback_refresh(100_000 + 60_000));
        assert!(!gate.stun_needs_piggyback_refresh(100_000 + PIGGYBACK_STUN_MIN_AGE_MS / 2));
        assert!(gate.stun_needs_piggyback_refresh(100_000 + PIGGYBACK_STUN_MIN_AGE_MS));
        gate.note_stun_reflected(300_000);
        assert!(!gate.stun_needs_piggyback_refresh(310_000));
        gate.note_network_reset();
        assert!(gate.stun_needs_piggyback_refresh(310_000));
    }

    /// Свежий снимок не надо перепроверять из-за закрытия окна.
    ///
    /// Отчёт CUBOT KINGKONG 9 (2026-11-25 03:15): 10 окон за 5 минут и 9
    /// STUN-запросов — по одному на каждое закрытие окна, при неизменном
    /// публичном адресе. Ожидание считается до истечения свежести.
    #[test]
    fn stun_refresh_due_follows_snapshot_age() {
        let gate = OutgoingActivityGate::new();
        assert_eq!(gate.stun_refresh_due_in_ms(1_000), 0, "без ответа ждать нечего");
        gate.note_stun_reflected(1_000);
        assert_eq!(gate.stun_refresh_due_in_ms(1_000), PIGGYBACK_STUN_MIN_AGE_MS as u64);
        assert_eq!(
            gate.stun_refresh_due_in_ms(1_000 + PIGGYBACK_STUN_MIN_AGE_MS / 2),
            (PIGGYBACK_STUN_MIN_AGE_MS / 2) as u64,
        );
        assert_eq!(
            gate.stun_refresh_due_in_ms(1_000 + PIGGYBACK_STUN_MIN_AGE_MS),
            0,
            "устарел — опрос нужен сразу",
        );
        assert_eq!(
            gate.stun_refresh_due_in_ms(1_000 + PIGGYBACK_STUN_MIN_AGE_MS + 60_000),
            0,
        );
    }
}
