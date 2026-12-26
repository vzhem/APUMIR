//! Monotonic periodic MQTT maintenance independent of the number of messages.

use std::time::{Duration, Instant};

const PRESENCE_INTERVAL: Duration = Duration::from_secs(60);
const GOSSIP_INTERVAL: Duration = Duration::from_secs(300);

/// Пауза между кругами переоффера своего недоставленного, в секундах.
///
/// Отчёт CUBOT KINGKONG 9 (2026-11-23, 3 ч 23 мин): `MQTT REQUEST TIMEOUT ...
/// after 5000 ms` шёл потоком, канал не разгребается (`channel full (eventloop
/// not draining)`), а круг из 32 записей шёл каждые 10 секунд — каждая запись
/// стоила до 5 секунд ожидания на телефоне, который и без того держал ядро.
/// Пока канал стоит, пауза удваивается до пяти минут; первая же удачная
/// публикация (или появление собеседника в presence) возвращает 10 секунд.
/// Сообщения при этом не теряются: они лежат в durable-очереди до квитанции.
#[must_use]
pub(super) fn own_reoffer_interval_secs(fail_streak: u32) -> u64 {
    match fail_streak {
        0 => 10,
        1 => 20,
        2 => 40,
        3 => 80,
        4 => 160,
        _ => 300,
    }
}

/// Пауза между повторами ОДНОГО своего недоставленного сообщения, в секундах.
///
/// Владелец 2026-12-22: «уменьшение количества запросов только сделает лучше
/// тем, что не будет очередей». Раньше после пятой попытки повтор шёл каждые
/// полчаса до конца недельного TTL: триста сообщений живого собеседника без
/// приложения кормили очередь сотнями публикаций в сутки, а старейшее своё
/// висело «5 дней 19 часов» в очереди. Пока собеседник молчит, повторы
/// разбавляются (полчаса → час → шесть часов). Ничего не теряется: доставка
/// всё равно случается по presence и из durable-копии, а в очереди сообщение
/// лежит до квитанции независимо от частоты напоминаний.
#[must_use]
pub(super) fn own_republish_delay_secs(attempts: u32) -> u64 {
    match attempts {
        0 => 0,
        1 => 30,
        2 => 60,
        3 => 120,
        4 => 300,
        5..=9 => 1_800,
        10..=23 => 3_600,
        _ => 21_600,
    }
}

/// Лестница пауз между gossip-публикациями ОДНОЙ И ТОЙ ЖЕ копии.
///
/// Владелец 2026-12-23: «Ты говоришь пересылка была больше 10 тысяч сообщений
/// за короткое время — это случайно не одни и те же сообщения крутятся по
/// кругу? Нужно проверить нет ли схемы умножения одних и тех же сообщений».
/// Схема нашлась: сводка каждого пира отвечает, чего у пира НЕТ прямо сейчас
/// (доставленное пир удаляет), и gossip-круг перепубликовывал ту же копию
/// снова — до 32 раз в полминуты, неделями, пока запись живёт в очереди.
/// Копия на проводе видна ВСЕМ подписчикам темы сразу, поэтому повтор — это
/// ремонт (пропустили эфир, опоздали в рой), а не ответ каждому пиру:
/// первый gossip-кадр копии свободен (не хуже прежнего), дальше — паузы
/// 30 мин → 1 ч → 2 ч → 6 ч (потолок — как у своих повторов).
#[must_use]
pub(super) fn mesh_republish_delay_secs(attempts: u32) -> u64 {
    match attempts {
        0 => 0,
        1 => 1_800,
        2 => 3_600,
        3 => 7_200,
        _ => 21_600,
    }
}

pub(super) struct MqttCadence {
    last_presence: Instant,
    last_gossip: Instant,
}

impl MqttCadence {
    pub(super) fn new(now: Instant) -> Self {
        Self { last_presence: now, last_gossip: now }
    }

    /// A reconnected session announces immediately; restart its minute timer.
    pub(super) fn reset_presence(&mut self, now: Instant) { self.last_presence = now; }

    pub(super) fn take_presence(&mut self, now: Instant) -> bool {
        if now.saturating_duration_since(self.last_presence) < PRESENCE_INTERVAL { return false; }
        self.last_presence = now;
        true
    }

    /// Called during the presence turn. Missed periods are skipped, not replayed.
    pub(super) fn take_gossip(&mut self, now: Instant) -> bool {
        if now.saturating_duration_since(self.last_gossip) < GOSSIP_INTERVAL { return false; }
        self.last_gossip = now;
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_burst_of_wakes_never_accelerates_presence_or_gossip() {
        let start = Instant::now();
        let mut cadence = MqttCadence::new(start);
        for _ in 0..10_000 {
            assert!(!cadence.take_presence(start + Duration::from_secs(59)));
            assert!(!cadence.take_gossip(start + Duration::from_secs(59)));
        }
        assert!(cadence.take_presence(start + PRESENCE_INTERVAL));
        assert!(!cadence.take_presence(start + PRESENCE_INTERVAL));
        assert!(!cadence.take_gossip(start + Duration::from_secs(299)));
        assert!(cadence.take_gossip(start + GOSSIP_INTERVAL));
        assert!(!cadence.take_gossip(start + GOSSIP_INTERVAL));
    }

    #[test]
    fn stale_own_messages_republish_rarely_so_queues_do_not_pile_up() {
        // Владелец 2026-12-22: меньше запросов — меньше очередей. Ранняя
        // стадия остаётся резвой (юзер ничего не замечает), а давний
        // офлайн-пир не кормит очередь повторами каждые полчаса до конца TTL.
        assert_eq!(own_republish_delay_secs(0), 0);
        assert_eq!(own_republish_delay_secs(1), 30);
        assert_eq!(own_republish_delay_secs(2), 60);
        assert_eq!(own_republish_delay_secs(3), 120);
        assert_eq!(own_republish_delay_secs(4), 300);
        assert_eq!(own_republish_delay_secs(5), 1_800);
        assert_eq!(own_republish_delay_secs(9), 1_800);
        assert_eq!(own_republish_delay_secs(10), 3_600);
        assert_eq!(own_republish_delay_secs(23), 3_600);
        assert_eq!(own_republish_delay_secs(24), 21_600);
        assert_eq!(own_republish_delay_secs(u32::MAX), 21_600);
        let mut previous = 0;
        for attempts in 0..512 {
            let delay = own_republish_delay_secs(attempts);
            assert!(delay >= previous, "пауза не должна убывать: {attempts}");
            assert!(
                delay <= 21_600,
                "пауза не должна превышать потолок: {attempts}"
            );
            previous = delay;
        }
    }

    #[test]
    fn gossip_republish_of_the_same_copy_spaced_so_no_multiplication() {
        // Владелец 2026-12-23: «Нужно проверить нет ли схемы умножения одних
        // и тех же сообщений». Схема была: сводка пира без копии каждый раунд
        // перепубликовывала ту же копию. Теперь повтор идёт по паузам: первый
        // кадр свободен (не хуже прежнего), дальше — 30 мин → 1 ч → 2 ч → 6 ч.
        assert_eq!(mesh_republish_delay_secs(0), 0);
        assert_eq!(mesh_republish_delay_secs(1), 1_800);
        assert_eq!(mesh_republish_delay_secs(2), 3_600);
        assert_eq!(mesh_republish_delay_secs(3), 7_200);
        assert_eq!(mesh_republish_delay_secs(4), 21_600);
        assert_eq!(mesh_republish_delay_secs(u32::MAX), 21_600);
        let mut previous = 0;
        for attempts in 0..512 {
            let delay = mesh_republish_delay_secs(attempts);
            assert!(delay >= previous, "пауза не должна убывать: {attempts}");
            assert!(
                delay <= 21_600,
                "пауза не должна превышать потолок: {attempts}"
            );
            previous = delay;
        }
        // За сутки копия уходит в эфир единицами раз, а не десятками.
        let pushes_per_day = 24 * 3_600 / mesh_republish_delay_secs(1);
        assert!(
            pushes_per_day <= 48,
            "повтор одной копии в сутки должен быть редким: {pushes_per_day}"
        );
    }

    #[test]
    fn own_reoffer_backoff_doubles_while_the_channel_is_stuck() {
        // Стоящий канал не должен штурмоваться каждые 10 секунд: каждая
        // попытка публикации ждёт до 5 секунд (отчёт CUBOT KINGKONG 9).
        assert_eq!(own_reoffer_interval_secs(0), 10);
        assert_eq!(own_reoffer_interval_secs(1), 20);
        assert_eq!(own_reoffer_interval_secs(2), 40);
        assert_eq!(own_reoffer_interval_secs(3), 80);
        assert_eq!(own_reoffer_interval_secs(4), 160);
        // Дальше — потолок: недоставленное лежит в durable-очереди, presence
        // сбрасывает счётчик и доставляет сразу.
        assert_eq!(own_reoffer_interval_secs(5), 300);
        assert_eq!(own_reoffer_interval_secs(u32::MAX), 300);
        let mut previous = 0;
        for streak in 0..64 {
            let interval = own_reoffer_interval_secs(streak);
            assert!(interval >= previous, "пауза не должна убывать: {streak}");
            assert!(interval <= 300, "пауза не должна превышать потолок: {streak}");
            previous = interval;
        }
    }

    #[test]
    fn late_wakes_skip_missed_periods_and_restart_resets_only_presence() {
        let start = Instant::now();
        let mut cadence = MqttCadence::new(start);
        let late = start + Duration::from_secs(1_000);
        assert!(cadence.take_presence(late));
        assert!(cadence.take_gossip(late));
        assert!(!cadence.take_presence(late));
        assert!(!cadence.take_gossip(late));
        cadence.reset_presence(late + Duration::from_secs(30));
        assert!(!cadence.take_presence(late + Duration::from_secs(89)));
        assert!(cadence.take_presence(late + Duration::from_secs(90)));
        assert!(cadence.take_gossip(late + GOSSIP_INTERVAL));
    }
}
