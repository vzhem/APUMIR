//! # Relay Queue — mesh store-and-forward для ЧУЖИХ сообщений
//!
//! В отличие от [`crate::network::message_queue::MessageQueue`] (который хранит СВОИ
//! исходящие сообщения), `RelayQueue` хранит сообщения, адресованные **другим** узлам,
//! чтобы переслать их дальше (mesh / эпидемически), пока получатель не появится в сети.
//!
//! Содержимое — **E2E-зашифрованный payload**; узел-relay его НЕ читает (видит только
//! `msg_id`, `recipient`, `origin_sender`, `chat_scope`, TTL, hop).
//!
//! **M8-A (durable model boundary):** временные метки записи — абсолютные UTC
//! миллисекунды от epoch (`created_at_ms` / `expires_at_ms`, `i64`), а не
//! process-local `Instant`. Дедлайн TTL фиксируется один раз при создании и НЕ
//! продлевается после restart/recovery. Запись сериализуема (`serde`) и принимает
//! только bounded/validated представление: загрузка из durable-хранилища обязана
//! проходить [`RelayMessage::from_persisted`] (валидация метаданных, timestamps,
//! expiry и hop).
//!
//! Security-оговорка: payload считается recipient-ciphertext только по построению;
//! строгий M7-acceptance ещё не завершён. Durable-слой (M8-B/C) не должен писать
//! plaintext и не должен предполагать расшифровку на relay-узле.
//!
//! См. `docs/MESH_DELIVERY.md`.

use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::Mutex;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};

use crate::network::traffic_priority::{self, TrafficClass};

// ═══════════════════════════════════════════════════════════════════
// КОНСТАНТЫ
// ═══════════════════════════════════════════════════════════════════

/// TTL релейного сообщения по умолчанию (7 дней).
pub const DEFAULT_RELAY_TTL: Duration = Duration::from_secs(7 * 24 * 3600);

/// Срок хранения ЧУЖОЙ копии на этом телефоне (задача 82, 2026-12-31):
/// чужие пересылочные копии жили те же 7 дней, что и свои, и на телефоне-
/// сервере давали очередь в тысячи записей при десятке телефонов сети:
/// каждая копия ждала получателя неделями, хотя несёт её в основном
/// очередь самого отправителя (7 дней, без изменений). Чужая копия здесь -
/// только подстраховка на живую встречу узлов, поэтому ей хватает суток:
/// дальше её держит отправитель, а не все телефоны сети разом. Свои
/// сообщения этот предел не касается.
pub const FOREIGN_RELAY_TTL_MS: i64 = 24 * 3600 * 1000;

/// Максимум хопов (пересылок) — защита от петель и бесконечного распространения.
pub const MAX_HOPS: u8 = 8;

/// Максимум ЧУЖИХ сообщений на одного получателя (защита от DoS / переполнения).
///
/// Владелец 2026-10-07: «сам абонент должен общаться без очередей, а очереди —
/// это для всех остальных; свои всегда первостепенны». Поэтому лимит считает
/// только чужой трафик: своя переписка живёт в отдельном запасе и не может
/// быть вытеснена или отклонена из-за пересылки для других узлов.
pub const MAX_PER_RECIPIENT: usize = 500;

/// Максимум ЧУЖИХ сообщений в очереди всего (защита памяти).
pub const MAX_TOTAL: usize = 10_000;

/// Максимум СВОИХ (от этого узла) сообщений на одного получателя.
///
/// Это не «лимит для абонента», а запас: пока своих меньше, отказ по лимиту
/// невозможен. Если запас всё же исчерпан (получатель не в сети очень долго),
/// вытесняется самое старое СВОЁ сообщение того же получателя — и оно остаётся
/// в durable-сторе и в очереди досылки телефона, то есть не теряется молча.
pub const MAX_OWN_PER_RECIPIENT: usize = 500;

/// Максимум СВОИХ сообщений в очереди всего — неделимый резерв этого узла.
pub const MAX_OWN_TOTAL: usize = 1_000;

/// Возраст, старше которого СВОЯ запись не возвращается из склада в RAM.
///
/// Владелец (2026-11-15): «нужно сделать так чтобы эти очереди не пладились и не
/// копились». Его отчёт показывает `своё ждёт получателя=1000` при
/// `старейшее-своё=2 дн 5 ч`, хотя в телефоне ожидает отправки шесть сообщений.
/// Расхождение объясняется восстановлением: `restore_relay_custody` грузил со
/// склада всё непросроченное, а склад держит записи неделю. Записи, чья строка
/// в телефоне уже закрыта (доставлена, прочитана, чат удалён), не снимаются
/// ничем, кроме абсолютного TTL, поэтому каждый старт возвращал в RAM тысячу
/// таких записей — и расшифровывал их все.
///
/// Пропущенная при восстановлении запись не теряется: досылка телефона идёт по
/// своим строкам (`getRetryableOutgoingMessages`), и любое сообщение, которое
/// телефон всё ещё хочет отправить, заново попадает в RAM через `enqueue_own`
/// при своей попытке. Возвращать ему нечего — значит оно и не нужно.
///
/// Окно сужено с суток до двух часов по трём отчётам 2026-11-25 10:59–11:05.
/// У CUBOT KINGKONG X при `MAX_OWN_PER_RECIPIENT = 500` в RAM поднималось 496
/// своих записей (личное 492), старейшее 23 ч 09 мин, и ни одна не получила
/// квитанции за сессию: телефон 41 минуту повторял в общий топик то, что уже
/// никто не ждёт, а сам грелся на 112,8 % ядра. Час-два — это ещё живая
/// переписка; сутки — уже склад. Кому запись нужна, тот ставит её обратно сам.
pub const MAX_OWN_RESTORE_AGE: Duration = Duration::from_secs(2 * 3600);

/// Возвращать ли СВОЮ запись этого возраста из склада в RAM при старте.
///
/// Чистое правило, чтобы его можно было проверить без базы: возраст больше
/// [`MAX_OWN_RESTORE_AGE`] — не возвращаем. Часы, ушедшие назад, дают возраст 0
/// и потому не могут случайно отбросить свежую запись.
pub fn own_restore_admitted(created_at_ms: i64, now_ms: i64) -> bool {
    now_ms.saturating_sub(created_at_ms) <= ttl_to_ms(MAX_OWN_RESTORE_AGE)
}

/// Признак кадра-адреса ящика: `push1-…` или открытый `APUTYP1|APUPUSH1|`.
pub fn is_own_address_record(msg_id: &str, payload: &[u8]) -> bool {
    msg_id.starts_with(crate::network::traffic_priority::ID_HINT_WAKE)
        || payload.starts_with(b"APUTYP1|APUPUSH1|")
}

/// Возвращать ли СВОЮ запись из склада в RAM после перезапуска.
///
/// Адрес ящика — исключение из [`MAX_OWN_RESTORE_AGE`] (два часа), и это
/// исправляет реальный изъян доставки. Запечатанный адрес и раньше лежал на
/// диске неделю, но на старте в RAM не возвращался, если ему было больше двух
/// часов. Значит телефон, чей собеседник сутки или трое был в сети без него,
/// уже не мог сам пере-предложить ему адрес: только при следующей отправке
/// человеком. В отчёте 2026-12-03 (CUBOT KINGKONG X) это и видно — регистрация
/// свежая, 10 маршрутов, прямых соседей ноль, очередь не убывает.
///
/// Окно живости адреса — недельный relay-TTL ([`DEFAULT_RELAY_TTL`]), потому что
/// ровно он добавляется ко времени записи; просроченную запись всё равно
/// вычищает `purge_expired_encrypted`. Переписка исключением не является: её
/// строка в телефоне почти всегда уже закрыта, и грузить её значит занимать
/// резерв записью, которую никто не ждёт.
pub fn own_restore_admitted_kind(
    created_at_ms: i64,
    now_ms: i64,
    msg_id: &str,
    payload: &[u8],
) -> bool {
    if is_own_address_record(msg_id, payload) {
        return now_ms.saturating_sub(created_at_ms) <= ttl_to_ms(DEFAULT_RELAY_TTL);
    }
    own_restore_admitted(created_at_ms, now_ms)
}

/// Срок жизни СИГНАЛОВ транспорта: NAT-пробивание (`APUUDP1`), локальная сеть
/// (`APULAN1`/`APULANHS1`), «печатает…» (`APUTYP1`).
///
/// Владелец 2026-10-07 прислал отчёт: «своё ждёт получателя=1000», а в журнале
/// каждые полминуты — «общий запас своих исчерпан, вытеснено самое старое
/// своё». Виноваты были сигналы: они шли тем же путём, что переписка, и лежали
/// в очереди НЕДЕЛЮ, вытесняя настоящие сообщения. Сигнал, не доставленный за
/// минуты, не нужен никому: адрес NAT за это время остыл, «печатает…» - тем
/// более (враньё через минуту читать нельзя).
pub const TRANSIENT_SIGNAL_TTL: Duration = Duration::from_secs(300);

/// Срок жизни ПАКЕТОВ файловой передачи (`apu-file1|`): они полезны, пока идёт
/// передача. Полчаса — с запасом; неделю они в очереди не живут.
pub const FILE_PACKET_TTL: Duration = Duration::from_secs(1_800);

/// Отдельный (маленький) запас для сигналов и пакетов передачи.
///
/// Такая запись не занимает место переписки: у переписки свой резерв
/// (`MAX_OWN_TOTAL`), у сигналов — этот, и вытесняются они первыми.
pub const MAX_OWN_TRANSIENT: usize = 200;

// ── Общие bounded-лимиты mesh-метаданных (M8-A) ──────────────────────
//
// Это те же лимиты, которые уже использует offline-send/wire путь
// (`network/offline_send.rs`); они вынесены сюда, чтобы durable-модель и
// wire-подготовка опирались на один источник без циклической зависимости
// модулей. Лимиты НЕ новые и НЕ меняют wire format.

/// Максимальная длина `msg_id` в байтах.
pub const MAX_MESSAGE_ID_BYTES: usize = 128;

/// Максимальная длина node ID (`recipient` / `origin_sender`) в байтах.
pub const MAX_NODE_ID_BYTES: usize = 128;

/// Максимальная длина `chat_scope` в байтах.
pub const MAX_CHAT_SCOPE_BYTES: usize = 256;

/// Максимальный размер mesh relay envelope в байтах. Payload durable-записи
/// не может превышать этот предел: в wire-конверте payload несётся base64-ом,
/// поэтому payload заведомо не больше самого конверта.
pub const MAX_MESH_RELAY_ENVELOPE_BYTES: usize = 64 * 1024;

/// Проверка строки метаданных так же, как это делает wire-путь: не пустая,
/// не длиннее `max_bytes`, без разделителя `|` (иначе запись не переживёт
/// повторную отправку через `relay|...` envelope).
pub fn valid_metadata_atom(value: &str, max_bytes: usize) -> bool {
    !value.is_empty() && value.len() <= max_bytes && !value.contains('|')
}

/// Текущее абсолютное время UTC в миллисекундах от epoch.
///
/// Не panic и никогда не отрицательное: если системные часы установлены раньше
/// 1970 epoch, возвращает `0` («clock before epoch» обрабатывается валидацией
/// ниже по потоку, а не crash). Совпадает по смыслу с epoch-ms конвенцией
/// `crate::storage::models::now_ms`, но намеренно живёт в network-модуле:
/// durable storage слой (M8-B) будет импортировать этот модуль, поэтому
/// обратная зависимость network → storage не создаётся.
pub fn utc_now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis()
        .min(i64::MAX as u128) as i64
}

/// Безопасная конверсия `Duration` → миллисекунды для TTL: очень большие
/// значения saturate в `i64::MAX` вместо переполнения/panic.
pub fn ttl_to_ms(ttl: Duration) -> i64 {
    i64::try_from(ttl.as_millis()).unwrap_or(i64::MAX)
}

// ═══════════════════════════════════════════════════════════════════
// ОШИБКИ
// ═══════════════════════════════════════════════════════════════════

#[derive(Debug, thiserror::Error, PartialEq, Eq)]
pub enum RelayQueueError {
    // Текст про переполнение сохраняет прежнюю формулировку (её читает
    // диагностика телефона и разбирают по копипасте), но теперь явно говорит:
    // отказано ЧУЖОМУ. Свои сообщения этот лимит не затрагивает вообще.
    #[error("Relay-очередь получателя переполнена (чужие, максимум {max})")]
    RecipientQueueFull { max: usize },

    #[error("Общая relay-очередь переполнена (чужие, максимум {max})")]
    GlobalQueueFull { max: usize },

    /// Исчерпан неделимый запас СВОИХ сообщений. Практически недостижим:
    /// на пути admitted своё вытесняет самое старое своё (оно остаётся в
    /// durable-сторе и в очереди досылки телефона). Вариант нужен, чтобы
    /// «не смогли принять своё» никогда не выглядело как «принято».
    #[error("Relay-очередь: запас своих сообщений исчерпан (максимум {max})")]
    OwnQueueFull { max: usize },
}

/// Исход массового восстановления чужих записей ([`RelayQueue::restore_foreign_bulk`]).
/// Переполнения считаются так же, как поштучный путь: запись НЕ потеряна —
/// она остаётся в durable-сторе и честно учтена в стартовом логе ядра.
#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub struct BulkRestoreOutcome {
    /// Поставлено в RAM-очередь.
    pub restored: usize,
    /// Отказано по лимиту на получателя.
    pub recipient_full: usize,
    /// Отказано по общему лимиту (просроченных под освобождение не нашлось).
    pub queue_full: usize,
}

/// Ошибки валидации durable relay-записи при загрузке/восстановлении (M8-B/D).
/// Загрузка обязана отклонять такие записи явно, без panic, enqueue или UI.
#[derive(Debug, thiserror::Error, PartialEq, Eq)]
pub enum RelayValidationError {
    #[error("durable relay record: пустой msg_id")]
    EmptyMessageId,

    #[error("durable relay record: msg_id длиннее {max} байт")]
    MessageIdTooLong { max: usize },

    #[error("durable relay record: пустой recipient")]
    EmptyRecipient,

    #[error("durable relay record: recipient длиннее {max} байт")]
    RecipientTooLong { max: usize },

    #[error("durable relay record: пустой origin")]
    EmptyOrigin,

    #[error("durable relay record: origin длиннее {max} байт")]
    OriginTooLong { max: usize },

    #[error("durable relay record: пустой chat scope")]
    EmptyChatScope,

    #[error("durable relay record: chat scope длиннее {max} байт")]
    ChatScopeTooLong { max: usize },

    #[error("durable relay record: поле `{field}` содержит wire-разделитель '|'")]
    MetadataContainsDelimiter { field: &'static str },

    #[error("durable relay record: пустой payload")]
    EmptyPayload,

    #[error("durable relay record: payload больше {max} байт")]
    PayloadTooLarge { max: usize },

    #[error("durable relay record: expires_at_ms раньше created_at_ms")]
    ExpiresBeforeCreated,

    #[error("durable relay record: уже истёк (expired)")]
    AlreadyExpired,

    #[error("durable relay record: исчерпан лимит хопов")]
    HopsExceeded,
}

// ═══════════════════════════════════════════════════════════════════
// RELAY MESSAGE
// ═══════════════════════════════════════════════════════════════════

/// Одно сообщение в relay-очереди (адресовано другому узлу).
///
/// **Durable-представление (M8-A):** время хранится как абсолютные UTC
/// миллисекунды от epoch (`i64`), поэтому запись сериализуема и переживает
/// process death/reboot. Дедлайн TTL задаётся один раз при создании и НЕ
/// продлевается после restart/recovery.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RelayMessage {
    /// Глобальный уникальный ID — ключ дедупликации.
    pub msg_id: String,

    /// NodeID получателя (только он расшифрует payload).
    pub recipient: String,

    /// NodeID изначального отправителя (для ACK/статуса).
    pub origin_sender: String,

    /// chat_id (1:1) ИЛИ group_id / group_id:topic (группы/каналы).
    pub chat_scope: String,

    /// E2E-зашифрованный payload — relay НЕ читает.
    pub e2e_payload: Vec<u8>,

    /// Когда сообщение создано (абсолютные UTC epoch-миллисекунды).
    pub created_at_ms: i64,

    /// Когда сообщение истекает (абсолютные UTC epoch-миллисекунды).
    /// Никогда не продлевается при восстановлении после restart.
    pub expires_at_ms: i64,

    /// Сколько пересылок уже было (защита от петель).
    pub hop_count: u8,
}

impl RelayMessage {
    /// Создать новое релейное сообщение с TTL по умолчанию и hop = 0
    /// (время — текущий UTC).
    pub fn new(
        msg_id: String,
        recipient: String,
        origin_sender: String,
        chat_scope: String,
        e2e_payload: Vec<u8>,
    ) -> Self {
        Self::new_at_ms(
            utc_now_ms(),
            msg_id,
            recipient,
            origin_sender,
            chat_scope,
            e2e_payload,
        )
    }

    /// Создать с TTL по умолчанию на фиксированных часах (детерминированные
    /// тесты; durable-загрузка с известным «сейчас»).
    pub fn new_at_ms(
        now_ms: i64,
        msg_id: String,
        recipient: String,
        origin_sender: String,
        chat_scope: String,
        e2e_payload: Vec<u8>,
    ) -> Self {
        RelayMessage {
            msg_id,
            recipient,
            origin_sender,
            chat_scope,
            e2e_payload,
            created_at_ms: now_ms,
            expires_at_ms: now_ms.saturating_add(ttl_to_ms(DEFAULT_RELAY_TTL)),
            hop_count: 0,
        }
    }

    /// Создать с кастомным TTL (время — текущий UTC).
    pub fn with_ttl(
        msg_id: String,
        recipient: String,
        origin_sender: String,
        chat_scope: String,
        e2e_payload: Vec<u8>,
        ttl: Duration,
    ) -> Self {
        Self::with_ttl_at_ms(
            utc_now_ms(),
            msg_id,
            recipient,
            origin_sender,
            chat_scope,
            e2e_payload,
            ttl,
        )
    }

    /// Создать с кастомным TTL на фиксированных часах (детерминированные
    /// тесты; durable-загрузка с известным «сейчас»).
    pub fn with_ttl_at_ms(
        now_ms: i64,
        msg_id: String,
        recipient: String,
        origin_sender: String,
        chat_scope: String,
        e2e_payload: Vec<u8>,
        ttl: Duration,
    ) -> Self {
        RelayMessage {
            msg_id,
            recipient,
            origin_sender,
            chat_scope,
            e2e_payload,
            created_at_ms: now_ms,
            expires_at_ms: now_ms.saturating_add(ttl_to_ms(ttl)),
            hop_count: 0,
        }
    }

    /// Loading-конструктор для durable-записей (M8-B читает их из SQLite):
    /// принимает десериализованную запись и «сейчас» на явных часах, отклоняет
    /// пустые/oversized метаданные, битые timestamps, уже истёкшие записи и
    /// исчерпанные хопы. Никогда не panic (в т.ч. при `now_ms == 0`).
    ///
    /// TTL при этом НЕ продлевается: `expires_at_ms` сохраняется как есть.
    pub fn from_persisted(
        record: RelayMessage,
        now_ms: i64,
    ) -> Result<RelayMessage, RelayValidationError> {
        record.validate_durable(now_ms)?;
        Ok(record)
    }

    /// Проверка durable-записи на bounded/validated представление.
    pub fn validate_durable(&self, now_ms: i64) -> Result<(), RelayValidationError> {
        // Метаданные: непустые, bounded, без wire-разделителя.
        if self.msg_id.is_empty() {
            return Err(RelayValidationError::EmptyMessageId);
        }
        if !valid_metadata_atom(&self.msg_id, MAX_MESSAGE_ID_BYTES) {
            return Err(if self.msg_id.len() > MAX_MESSAGE_ID_BYTES {
                RelayValidationError::MessageIdTooLong {
                    max: MAX_MESSAGE_ID_BYTES,
                }
            } else {
                RelayValidationError::MetadataContainsDelimiter { field: "msg_id" }
            });
        }

        if self.recipient.is_empty() {
            return Err(RelayValidationError::EmptyRecipient);
        }
        if !valid_metadata_atom(&self.recipient, MAX_NODE_ID_BYTES) {
            return Err(if self.recipient.len() > MAX_NODE_ID_BYTES {
                RelayValidationError::RecipientTooLong {
                    max: MAX_NODE_ID_BYTES,
                }
            } else {
                RelayValidationError::MetadataContainsDelimiter { field: "recipient" }
            });
        }

        if self.origin_sender.is_empty() {
            return Err(RelayValidationError::EmptyOrigin);
        }
        if !valid_metadata_atom(&self.origin_sender, MAX_NODE_ID_BYTES) {
            return Err(if self.origin_sender.len() > MAX_NODE_ID_BYTES {
                RelayValidationError::OriginTooLong {
                    max: MAX_NODE_ID_BYTES,
                }
            } else {
                RelayValidationError::MetadataContainsDelimiter {
                    field: "origin_sender",
                }
            });
        }

        if self.chat_scope.is_empty() {
            return Err(RelayValidationError::EmptyChatScope);
        }
        if !valid_metadata_atom(&self.chat_scope, MAX_CHAT_SCOPE_BYTES) {
            return Err(if self.chat_scope.len() > MAX_CHAT_SCOPE_BYTES {
                RelayValidationError::ChatScopeTooLong {
                    max: MAX_CHAT_SCOPE_BYTES,
                }
            } else {
                RelayValidationError::MetadataContainsDelimiter {
                    field: "chat_scope",
                }
            });
        }

        // Payload: непустой и не больше mesh envelope limit.
        if self.e2e_payload.is_empty() {
            return Err(RelayValidationError::EmptyPayload);
        }
        if self.e2e_payload.len() > MAX_MESH_RELAY_ENVELOPE_BYTES {
            return Err(RelayValidationError::PayloadTooLarge {
                max: MAX_MESH_RELAY_ENVELOPE_BYTES,
            });
        }

        // Timestamps: порядок и истечение. TTL никогда не продлевается здесь.
        if self.expires_at_ms < self.created_at_ms {
            return Err(RelayValidationError::ExpiresBeforeCreated);
        }
        if self.is_expired_at(now_ms) {
            return Err(RelayValidationError::AlreadyExpired);
        }

        // Хопы.
        if self.hops_exceeded() {
            return Err(RelayValidationError::HopsExceeded);
        }

        Ok(())
    }

    /// Создать копию с увеличенным hop_count (для следующей пересылки).
    /// Возвращает `None`, если хопы исчерпаны. Абсолютный `expires_at_ms`
    /// сохраняется без изменений (TTL не продлевается пересылкой).
    pub fn next_hop(&self) -> Option<RelayMessage> {
        if self.hops_exceeded() {
            return None;
        }
        let mut clone = self.clone();
        clone.hop_count += 1;
        Some(clone)
    }

    /// Просрочено ли сообщение на явных часах `now_ms` (детерминированно).
    pub fn is_expired_at(&self, now_ms: i64) -> bool {
        now_ms >= self.expires_at_ms
    }

    /// Просрочено ли сообщение (thin wrapper над системным UTC).
    pub fn is_expired(&self) -> bool {
        self.is_expired_at(utc_now_ms())
    }

    /// Оставшийся TTL в целых секундах на явных часах `now_ms` (0, если истёк).
    /// Используется wire-путём gossip: относительный `ttl_secs` в конверте.
    pub fn remaining_ttl_secs_at(&self, now_ms: i64) -> u64 {
        let remaining_ms = self.expires_at_ms.saturating_sub(now_ms).max(0);
        (remaining_ms as u64) / 1000
    }

    /// Оставшийся TTL в целых секундах (thin wrapper над системным UTC).
    pub fn remaining_ttl_secs(&self) -> u64 {
        self.remaining_ttl_secs_at(utc_now_ms())
    }

    /// Превышен ли лимит хопов.
    pub fn hops_exceeded(&self) -> bool {
        self.hop_count >= MAX_HOPS
    }
}

// ═══════════════════════════════════════════════════════════════════
// RELAY QUEUE
// ═══════════════════════════════════════════════════════════════════

/// Категория тела сообщения для очереди.
///
/// Durable-формат и wire НЕ меняются: категория считается из тела при
/// постановке и при восстановлении, живёт в RAM.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RelayPayloadKind {
    /// Настоящая переписка: текст, группы, ранги, HELLO и всё запечатанное.
    Correspondence,
    /// Сигнал транспорта: живёт минуты (см. [`TRANSIENT_SIGNAL_TTL`]).
    ServiceSignal,
    /// Пакет файловой передачи: живёт до конца передачи.
    FilePacket,
}

impl RelayPayloadKind {
    /// Короткий ли срок: такие записи не занимают резерв переписки.
    pub fn is_transient(self) -> bool {
        !matches!(self, RelayPayloadKind::Correspondence)
    }

    /// Слово для журнала и отчёта «Логи».
    pub fn as_str(self) -> &'static str {
        match self {
            RelayPayloadKind::Correspondence => "переписка",
            RelayPayloadKind::ServiceSignal => "сигнал",
            RelayPayloadKind::FilePacket => "пакет передачи",
        }
    }
}

/// Определить категорию по телу сообщения.
///
/// Сигналы и пакеты передачи идут НЕзапечатанными (секрета в них нет), поэтому
/// их начало читается как текст. Запечатанная переписка начинается со
/// служебного маркера конверта и всегда остаётся [`RelayPayloadKind::Correspondence`].
///
/// `APUTYP1|APURANK1|` — исключение: под видом «печатает…» ходит конверт
/// ранга/VIP (так его понимают и старые сборки). Это признание собеседника, а
/// не сигнал на секунду, поэтому живёт как переписка и пережидает офлайн.
pub fn payload_kind(payload: &[u8]) -> RelayPayloadKind {
    const SIGNAL_PREFIXES: [&[u8]; 3] = [b"APUUDP1|", b"APULAN1|", b"APULANHS1|"];
    if payload.starts_with(b"APUTYP1|") {
        return if payload.starts_with(b"APUTYP1|APURANK1|") {
            RelayPayloadKind::Correspondence
        } else {
            RelayPayloadKind::ServiceSignal
        };
    }
    if SIGNAL_PREFIXES.iter().any(|prefix| payload.starts_with(*prefix)) {
        return RelayPayloadKind::ServiceSignal;
    }
    if payload.starts_with(b"apu-file1|") {
        return RelayPayloadKind::FilePacket;
    }
    RelayPayloadKind::Correspondence
}

/// Файловый фрагмент из Android direct→broker fallback может быть запечатан
/// внешним APUSEAL1-конвертом. Префикс тела тогда не виден Rust-очереди.
/// ID FileTransferWire маркирует файловый пакет и в обычном chat scope;
/// ID `frag-`/`lan-`/`udp-sig-` действует только в служебном scope `direct`.
/// Остальные сообщения, в том числе переписка и HELLO, живут в резерве
/// переписки. Старые decimal и новые hash-ID фрагментов равноправны.
pub fn message_kind(message_id: &str, chat_scope: &str, payload: &[u8]) -> RelayPayloadKind {
    // Explicit pre-sealing control hint from Android; opaque ordinary UUIDs
    // remain correspondence. Never infer category from ciphertext.
    if let Some(id) = message_id.strip_prefix("eph1-") {
        if uuid::Uuid::parse_str(id).is_ok() { return RelayPayloadKind::ServiceSignal; }
    }

    // Подсказка адреса (`ppres-`) и просьба прислать identity (`pidreq-`) —
    // служебные кадры, а не переписка. Ядро оборачивает в `ppres-` КАЖДОЕ
    // исходящее (в том числе `ppres-eph1-…`, `ppres-frag-…`), поэтому без
    // этого распознавания они попадали в резерв переписки с её семисуточным
    // TTL и копились там сотнями.
    //
    // Отчёт владельца 2026-11-19 (CUBOT KINGKONG X): `своих=332`,
    // `по-важности=[пробуждение 10, личное 323, прочее 54]` — при том, что
    // переписки в сессии не было вовсе. 332 из 1000 — это уже треть резерва,
    // занятая адресами, которые живут минуты. Старейшее-своё при этом 2 ч 33
    // мин, то есть записи не залёживались бы, будь у них короткий TTL.
    //
    // Проверка по префиксу, а не по телу: тела запечатаны, и различать их
    // шифротекст нельзя (та же причина, что у `eph1-` выше).
    if message_id.starts_with("ppres-") || message_id.starts_with("pidreq-") {
        return RelayPayloadKind::ServiceSignal;
    }

    // FileTransferWire uses `f` + 32 lowercase hex bytes of transfer ID + a
    // bounded packet-kind suffix (offer/chunk/ACK/want/cancel/FCAP). Its text
    // is sealed before Rust sees it, even in a normal one-to-one chat scope.
    if let Some(rest) = message_id.strip_prefix('f') {
        if rest.len() > 32
            && rest.as_bytes()[..32].iter().all(u8::is_ascii_hexdigit)
            && matches!(rest.as_bytes()[32], b'o' | b'c' | b'a' | b'k' | b'w' | b'g' | b'x')
        {
            return RelayPayloadKind::FilePacket;
        }
    }
    if chat_scope == "direct" {
        if message_id.starts_with("frag-") {
            return RelayPayloadKind::FilePacket;
        }
        // LAN-запрос/ответ и UDP-кандидаты — тоже APUSEAL1 после Android.
        // В таком виде payload_kind не распознаёт их префиксы.
        if message_id.starts_with("lan-seek-")
            || message_id.starts_with("lan-")
            || message_id.starts_with("udp-sig-")
        {
            return RelayPayloadKind::ServiceSignal;
        }
    }
    payload_kind(payload)
}

/// Ключ склейки своего служебного кадра: у повторов одного смысла важна
/// только последняя копия.
///
/// Зачем. Владелец 2026-11-18: «у нас точно не копятся ненужные строчки
/// отправок? может есть ненужные повторы, которые должны удаляться, если
/// появился такой же сигнал?» — да, копились. Адрес побудки (эпоха) уходит
/// отдельным сообщением с НОВЫМ ID при каждом объявлении, поэтому дедупликация
/// по `msg_id` их не видит: телефон, который ни разу не подтвердил приём,
/// получает в очередь новую копию каждые пять минут — до 300 записей в сутки на
/// одного собеседника (`своё ждёт получателя=317` в отчёте 536 при трёх
/// отправленных сообщениях).
///
/// Склеиваются только кадры, у которых старая копия объективно бесполезна:
/// эпоха — это один адрес на собеседника, а не история адресов. Переписка,
/// файлы, истории и отзывы не склеиваются никогда: `None`.
///
/// Границы: ключ включает получателя и смысл, но не тело. Два разных кадра с
/// одинаковым ID-префиксом (`push1-…`) для одного получателя — это одна и та же
/// услуга, и заменять старую копию новой правильно.
pub fn coalesce_key(message: &RelayMessage) -> Option<String> {
    if message.msg_id.starts_with("push1-") {
        return Some(format!("sleep|{}", message.recipient));
    }
    None
}

/// Запись очереди: само сообщение, признак «своё» и категория тела.
///
/// Признаки живут ТОЛЬКО в RAM: durable-формат (`SensitiveRelayRecordV1`) и wire
/// не меняются, поэтому старая запись на диске читается как прежде. При
/// восстановлении после перезапуска «своё» определяется заново — по
/// `origin_sender == наш узел`, а категория — по телу и служебному ID/scope
/// (см. `engine::core::restore_relay_custody`).
struct QueueEntry {
    message: RelayMessage,
    /// true = сообщение этого узла (своя переписка). Такие записи
    /// отдаются получателю первыми и никогда не вытесняются чужими.
    own: bool,
    /// Категория тела: переписка, сигнал транспорта или пакет передачи.
    kind: RelayPayloadKind,
    /// Класс важности: личное → пробуждение и адрес → тревога → прочее → чужое
    /// (владелец 2026-12-23: «личные чаты … как самые главные»).
    ///
    /// Живёт в RAM рядом с `kind` и вычисляется заново при восстановлении: ни
    /// durable-формат, ни wire от этого не меняются.
    class: TrafficClass,
}

impl QueueEntry {
    /// Класс записи по её признакам (см. `traffic_priority`).
    fn class_of(message: &RelayMessage, own: bool, kind: RelayPayloadKind) -> TrafficClass {
        traffic_priority::class_of(own, &message.msg_id, &message.chat_scope, &message.e2e_payload, kind)
    }
}

/// Mesh store-and-forward очередь.
///
/// Два независимых запаса в одном хранилище (владелец, 2026-10-07):
/// - **свои** (`enqueue_own`) — переписка ЭТОГО узла: свой лимит на получателя и
///   свой общий резерв; отказ невозможен, при исчерпании вытесняется самое
///   старое своё (durable-копия при этом остаётся);
/// - **чужие** (`enqueue`) — пересылка для других узлов: строгие лимиты
///   `MAX_PER_RECIPIENT` / `MAX_TOTAL`, как раньше.
///
/// Свои и чужие не вытесняют друг друга и не делят лимиты: переполнение чужой
/// очереди не может ни отказать своей переписке, ни задержать её выдачу.
///
/// Ключ — `msg_id` (для дедупликации и cleanup). Поиск по получателю — линейный
/// (очередь небольшая; для больших объёмов позже добавим индекс).
pub struct RelayQueue {
    entries: Mutex<HashMap<String, QueueEntry>>,
    /// Сколько СВОИХ записей освободил прямой ACK доставки. Нужно журналу: «своих=1000» само по себе не показывает,
    /// работает ли разгрузка (владелец, 2026-10-07).
    delivered_removed: AtomicUsize,
    /// Число своих записей переписки, вытесненных из ограниченного RAM-кэша.
    /// Зашифрованная durable/outbox-копия остаётся источником восстановления.
    own_capacity_evictions: AtomicUsize,
    /// Сколько старых копий своих служебных кадров снято склейкой: на один адрес
    /// побудки или один служебный кадр нужна одна запись, а не все подряд
    /// (владелец 2026-11-18). Число в журнале — доказательство, что склейка
    /// работает, а не что очередь просто «сама рассосалась».
    own_coalesced: AtomicUsize,
    /// Кумулятивно: сколько входящих отклонено из-за полного резерва своих
    /// (`Err(OwnQueueFull)` и `Ok(false)` служебного/классового переполнения).
    /// Диагностике нужен факт ядра, а не счёт по хвосту logcat
    /// (`docs/DIAG_2026-12-26_server7_630.md`, п. B).
    dropped_full_own: AtomicU64,
    /// Кумулятивно: сколько чужих отклонено из-за лимитов получателя/общего.
    dropped_full_foreign: AtomicU64,
    /// Кумулятивно: сколько ЛИЧНЫХ своих отклонено переполнением (диаг
    /// 2026-12-26, п. F) — потеря переписки видна отдельно от служебной.
    dropped_personal: AtomicU64,
    /// Кумулятивно: сколько ПРОБУЖДЕНИЙ своих отклонено переполнением.
    dropped_wake: AtomicU64,
    max_per_recipient: usize,
    max_total: usize,
    max_own_per_recipient: usize,
    max_own_total: usize,
}

/// Сводка очереди для логов и диагностики: свои и чужие по отдельности.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RelayQueueStats {
    /// Своя переписка (без сигналов и пакетов передачи).
    pub own: usize,
    /// Своё служебное: сигналы транспорта и пакеты передачи.
    pub own_transients: usize,
    pub foreign: usize,
    pub total: usize,
    pub recipients: usize,
    /// Вытеснения своей переписки из RAM с момента запуска этого экземпляра очереди.
    pub own_capacity_evictions: usize,
    /// Предел своего резерва (MAX_OWN_TOTAL или тестовый лимит). Нужен, чтобы
    /// «своих=1000» читалось как «предел достигнут», а не как случайное число.
    pub own_limit: usize,
    /// Возраст самой старой записи своей переписки, мс (`None` — своей
    /// переписки в очереди нет). Отделяет застрявший хвост от свежего потока.
    pub own_oldest_age_ms: Option<i64>,
    /// Кумулятивно за процесс: отклонено из-за полного резерва своих.
    pub dropped_full_own: usize,
    /// Кумулятивно за процесс: отклонено из-за лимитов чужих.
    pub dropped_full_foreign: usize,
}

/// Урезать срок чужой копии: не дольше FOREIGN_RELAY_TTL_MS от создания
/// (задача 82). Записи отправителя не касаемся - у них свой TTL.
fn clamp_foreign_expiry(msg: &mut RelayMessage) {
    let cap = msg.created_at_ms.saturating_add(FOREIGN_RELAY_TTL_MS);
    if msg.expires_at_ms > cap {
        msg.expires_at_ms = cap;
    }
}

impl RelayQueue {
    /// Создать очередь с лимитами по умолчанию.
    pub fn new() -> Self {
        RelayQueue {
            entries: Mutex::new(HashMap::new()),
            delivered_removed: AtomicUsize::new(0),
            own_capacity_evictions: AtomicUsize::new(0),
            own_coalesced: AtomicUsize::new(0),
            dropped_full_own: AtomicU64::new(0),
            dropped_full_foreign: AtomicU64::new(0),
            dropped_personal: AtomicU64::new(0),
            dropped_wake: AtomicU64::new(0),
            max_per_recipient: MAX_PER_RECIPIENT,
            max_total: MAX_TOTAL,
            max_own_per_recipient: MAX_OWN_PER_RECIPIENT,
            max_own_total: MAX_OWN_TOTAL,
        }
    }

    /// Создать с кастомными лимитами (для тестов). Свой запас получает те же
    /// числа: тесты, которым нужен особый резерв, задают его
    /// [`RelayQueue::with_all_limits`].
    pub fn with_limits(max_per_recipient: usize, max_total: usize) -> Self {
        Self::with_all_limits(max_per_recipient, max_total, max_per_recipient, max_total)
    }

    /// Создать со всеми четырьмя лимитами отдельно (для тестов).
    pub fn with_all_limits(
        max_per_recipient: usize,
        max_total: usize,
        max_own_per_recipient: usize,
        max_own_total: usize,
    ) -> Self {
        RelayQueue {
            entries: Mutex::new(HashMap::new()),
            delivered_removed: AtomicUsize::new(0),
            own_capacity_evictions: AtomicUsize::new(0),
            own_coalesced: AtomicUsize::new(0),
            dropped_full_own: AtomicU64::new(0),
            dropped_full_foreign: AtomicU64::new(0),
            dropped_personal: AtomicU64::new(0),
            dropped_wake: AtomicU64::new(0),
            max_per_recipient,
            max_total,
            max_own_per_recipient,
            max_own_total,
        }
    }

    // ─── Добавление ─────────────────────────────────────────────────

    /// Поставить ЧУЖОЕ сообщение в relay-очередь (пересылка для других узлов).
    ///
    /// Возвращает:
    /// - `Ok(true)` — добавлено;
    /// - `Ok(false)` — НЕ добавлено (дубль по `msg_id` ИЛИ исчерпаны хопы) — ожидаемо;
    /// - `Err(...)` — НЕ добавлено из-за лимита (per-recipient / global).
    ///
    /// Лимиты считают только чужие записи: своя переписка этого узла живёт в
    /// отдельном запасе (см. [`RelayQueue::enqueue_own`]) и не может быть
    /// вытеснена чужой пересылкой.
    pub fn enqueue(&self, msg: RelayMessage) -> Result<bool, RelayQueueError> {
        self.enqueue_foreign(msg, false)
    }

    /// Явно повторно поставить СВОЁ сообщение в очередь, обновив его абсолютный TTL,
    /// и вернуть ID старых своих записей, снятых склейкой (чтобы вызывающий мог
    /// синхронно убрать их из durable-склада и K5-предложений).
    pub fn refresh_own_returning_coalesced(
        &self,
        msg: RelayMessage,
    ) -> Result<(bool, Vec<String>), RelayQueueError> {
        if msg.hops_exceeded() {
            return Ok((false, Vec::new()));
        }

        let msg_id = msg.msg_id.clone();
        let kind = message_kind(&msg.msg_id, &msg.chat_scope, &msg.e2e_payload);
        let class = QueueEntry::class_of(&msg, true, kind);
        let mut entries = self.entries.lock().unwrap();
        if let Some(existing) = entries.get(&msg_id) {
            if !existing.own
                || existing.message.recipient != msg.recipient
                || existing.message.origin_sender != msg.origin_sender
                || existing.message.chat_scope != msg.chat_scope
            {
                return Ok((false, Vec::new()));
            }
            let mut coalesced = Vec::new();
            if let Some(key) = coalesce_key(&msg) {
                coalesced = entries
                    .values()
                    .filter(|entry| {
                        entry.own
                            && entry.message.msg_id != msg_id
                            && coalesce_key(&entry.message).as_deref() == Some(key.as_str())
                    })
                    .map(|entry| entry.message.msg_id.clone())
                    .collect();
                for id in &coalesced {
                    entries.remove(id);
                }
                if !coalesced.is_empty() {
                    self.own_coalesced.fetch_add(coalesced.len(), Ordering::Relaxed);
                }
            }
            entries.insert(
                msg_id,
                QueueEntry {
                    message: msg,
                    own: true,
                    kind,
                    class,
                },
            );
            return Ok((true, coalesced));
        }
        drop(entries);

        // The missing-ID path keeps the same own-reserve and eviction policy as
        // a first send. A concurrent enqueue is safely handled by the normal
        // deduplication in `enqueue_own`.
        self.enqueue_own_returning_coalesced(msg)
    }

    /// Явно повторно поставить СВОЁ сообщение в очередь, обновив его абсолютный TTL.
    ///
    /// В отличие от обычного `enqueue_own`, повтор с тем же ID заменяет старую
    /// RAM-копию, если она ещё есть, и добавляет запись заново, если её уже
    /// очистил expiry sweeper. Чужие записи с тем же ID не трогаем.
    pub fn refresh_own(&self, msg: RelayMessage) -> Result<bool, RelayQueueError> {
        self.refresh_own_returning_coalesced(msg).map(|(inserted, _)| inserted)
    }

    /// Поставить СВОЁ сообщение и вернуть ID старых своих записей, снятых склейкой.
    pub fn enqueue_own_returning_coalesced(
        &self,
        msg: RelayMessage,
    ) -> Result<(bool, Vec<String>), RelayQueueError> {
        if msg.hops_exceeded() {
            return Ok((false, Vec::new()));
        }

        let mut entries = self.entries.lock().unwrap();

        // Тот же ID у служебного кадра — это ПОВТОР, и важна последняя копия:
        // «печатает…», состояние игры и анонс живут мгновением, а дедупликация
        // по ID оставляла в очереди первую копию и не давала полю обновиться.
        // Переписка так не переписывается: у неё тот же ID значит то же тело.
        // Заменяем только когда есть что заменять: новая копия отличается телом
        // или временем. Побайтовый повтор того же кадра ничего не выигрывает —
        // он и раньше считался дублем («повтор с тем же ID не занимает новый
        // слот»).
        let repeated_kind = entries
            .get(&msg.msg_id)
            .filter(|existing| {
                existing.own
                    && existing.kind.is_transient()
                    && (existing.message.e2e_payload != msg.e2e_payload
                        || existing.message.created_at_ms < msg.created_at_ms)
            })
            .map(|existing| existing.kind);
        if let Some(kind) = repeated_kind {
            let class = QueueEntry::class_of(&msg, true, kind);
            entries.insert(
                msg.msg_id.clone(),
                QueueEntry {
                    message: msg,
                    own: true,
                    kind,
                    class,
                },
            );
            return Ok((true, Vec::new()));
        }

        if entries.contains_key(&msg.msg_id) {
            return Ok((false, Vec::new())); // дедупликация
        }

        // Склейка повторов: на один адрес побудки нужна одна запись, а не все
        // объявления подряд (см. `coalesce_key`).
        let mut stale = Vec::new();
        if let Some(key) = coalesce_key(&msg) {
            stale = entries
                .values()
                .filter(|entry| {
                    entry.own && coalesce_key(&entry.message).as_deref() == Some(key.as_str())
                })
                .map(|entry| entry.message.msg_id.clone())
                .collect();
            for id in &stale {
                entries.remove(id);
            }
            if !stale.is_empty() {
                self.own_coalesced.fetch_add(stale.len(), Ordering::Relaxed);
            }
        }

        let now_ms = utc_now_ms();
        // До перемещения сообщения в запись (см. комментарий в enqueue_foreign).
        let kind = message_kind(&msg.msg_id, &msg.chat_scope, &msg.e2e_payload);
        // Класс важности считается здесь же: он решает, кто уступает место, а
        // кто нет (см. `traffic_priority`).
        let class = QueueEntry::class_of(&msg, true, kind);

        // Сначала — просроченное своё (освобождает запас без потерь).
        if self.own_count_locked(&entries) >= self.max_own_total
            || self.own_transient_count_locked(&entries) >= MAX_OWN_TRANSIENT
        {
            entries.retain(|_, e| !(e.own && e.message.is_expired_at(now_ms)));
        }

        // Запас на получателя.
        if self.max_own_per_recipient == 0 || self.max_own_total == 0 {
            self.note_own_drop(class);
            return Err(RelayQueueError::OwnQueueFull {
                max: self.max_own_total,
            });
        }

        if kind.is_transient() {
            // Сигнал или пакет передачи: у них свой маленький запас, и место
            // переписки они не занимают (владелец 2026-10-07: «своя переписка
            // идёт первой» — и уж точно не вытесняется служебным сигналом).
            if self.own_transient_count_locked(&entries) >= MAX_OWN_TRANSIENT
                && !Self::evict_oldest_own_transient(&mut entries, class)
            {
                // Уступать некому: запас служебного занят пробуждением. Тогда
                // теряется входящий служебный пакет, а не адрес собеседника.
                self.note_own_drop(class);
                return Ok((false, stale));
            }
        } else {
            // Свой запас класса: группа не может занять долю личной переписки,
            // а личная переписка — долю пробуждения (см. `traffic_priority`).
            let class_count = entries
                .values()
                .filter(|e| e.own && e.class == class)
                .count();
            if class_count >= class.own_reserve()
                && !Self::evict_oldest_own_of_class(&mut entries, class)
            {
                // Класс переполнен, вытеснять внутри него нечего: входящее не
                // принято. «Принято» не должно оказаться ложью.
                self.note_own_drop(class);
                return Ok((false, stale));
            }

            if self.own_for_locked(&entries, &msg.recipient) >= self.max_own_per_recipient
                && Self::evict_oldest_own_for(&mut entries, &msg.recipient, class)
            {
                self.own_capacity_evictions.fetch_add(1, Ordering::Relaxed);
            }

            if self.own_count_locked(&entries) >= self.max_own_total {
                // Первым делом уступает место сигнал, а не переписка.
                if let Some(victim) = Self::oldest_own_transient(&entries, class) {
                    entries.remove(&victim);
                }
            }

            if self.own_count_locked(&entries) >= self.max_own_total
                && Self::evict_oldest_own(&mut entries, class)
            {
                self.own_capacity_evictions.fetch_add(1, Ordering::Relaxed);
            }

            if self.own_count_locked(&entries) >= self.max_own_total {
                // Вытеснять нечего (вся переписка уже самая свежая) — честно
                // отказываем, чтобы «принято» не оказалось ложью.
                self.note_own_drop(class);
                return Err(RelayQueueError::OwnQueueFull {
                    max: self.max_own_total,
                });
            }
        }

        entries.insert(
            msg.msg_id.clone(),
            QueueEntry {
                message: msg,
                own: true,
                kind,
                class,
            },
        );
        Ok((true, stale))
    }

    /// Поставить СВОЁ сообщение (переписка этого узла).
    ///
    /// Отличие от [`RelayQueue::enqueue`]: свой запас (`max_own_total` /
    /// `max_own_per_recipient`) и НИКАКИХ отказов из-за чужих лимитов. Если свой
    /// запас исчерпан, вытесняется самое старое СВОЁ сообщение (для того же
    /// получателя, иначе по всей очереди): сама копия остаётся в durable-сторе и
    /// в очереди досылки телефона, поэтому это не потеря, а разгрузка RAM.
    ///
    /// `Err(OwnQueueFull)` возможен только при `max_own_total == 0` (тесты).
    pub fn enqueue_own(&self, msg: RelayMessage) -> Result<bool, RelayQueueError> {
        self.enqueue_own_returning_coalesced(msg).map(|(inserted, _)| inserted)
    }

    fn enqueue_foreign(&self, mut msg: RelayMessage, free_expired: bool) -> Result<bool, RelayQueueError> {
        if msg.hops_exceeded() {
            return Ok(false);
        }
        clamp_foreign_expiry(&mut msg);

        let mut entries = self.entries.lock().unwrap();

        if entries.contains_key(&msg.msg_id) {
            return Ok(false); // дедупликация
        }

        // Лимит на получателя — только по чужим записям.
        let per_recipient = self.foreign_for_locked(&entries, &msg.recipient);
        if per_recipient >= self.max_per_recipient {
            self.dropped_full_foreign.fetch_add(1, Ordering::Relaxed);
            return Err(RelayQueueError::RecipientQueueFull {
                max: self.max_per_recipient,
            });
        }

        // Общий лимит — тоже только по чужим.
        if self.foreign_count_locked(&entries) >= self.max_total {
            if free_expired {
                // Режим восстановления: чужое недоставленное не выбрасываем,
                // освобождаем место только у просроченного.
                let now_ms = utc_now_ms();
                entries.retain(|_, e| !(!e.own && e.message.is_expired_at(now_ms)));
            }
            if self.foreign_count_locked(&entries) >= self.max_total {
                self.dropped_full_foreign.fetch_add(1, Ordering::Relaxed);
                return Err(RelayQueueError::GlobalQueueFull {
                    max: self.max_total,
                });
            }
        }

        // Категорию считаем ДО перемещения сообщения в запись: обращение к
        // `msg` после `message: msg` — ошибка компиляции (borrow of moved value).
        let kind = message_kind(&msg.msg_id, &msg.chat_scope, &msg.e2e_payload);
        entries.insert(
            msg.msg_id.clone(),
            QueueEntry {
                message: msg,
                own: false,
                kind,
                // Чужая пересылка — всегда последний класс.
                class: TrafficClass::Foreign,
            },
        );
        Ok(true)
    }

    /// Поставить сообщение в relay-очередь при восстановлении из durable-стора
    /// (startup-restore). Отличия от [`enqueue`]:
    ///
    /// - при переполнении ОБЩЕЙ чужой очереди сначала освобождаем место, убирая
    ///   просроченные записи; не истёкшие не трогаем — чужое недоставленное
    ///   сообщение нельзя терять молча ради места;
    /// - лимит на получателя остаётся строгим: переполнение у одного
    ///   получателя не выдавливает сообщения остальных.
    ///
    /// Свои записи восстанавливаются через [`RelayQueue::enqueue_own`] — их
    /// лимиты отдельные и отказать своей переписке восстановление не может.
    pub fn enqueue_first(&self, msg: RelayMessage) -> Result<bool, RelayQueueError> {
        self.enqueue_foreign(msg, true)
    }

    /// Массовое восстановление чужих записей при старте (2026-12-27):
    /// один лок и счётчики одним проходом вместо двух полных сканов HashMap
    /// НА ЗАПИСЬ. Поштучный `enqueue_first` на очереди из 8327 чужих записей
    /// (телефон-сервер @server7, v11.74.640: restore 8273 мс) работал в
    /// O(n²) — `foreign_for_locked` + `foreign_count_locked` на каждый кадр.
    ///
    /// Семантика 1-в-1 с поштучным `enqueue_first`: дедупликация по ID,
    /// исчерпанные хопы пропускаются, лимит на получателя строг (отказ
    /// считается в `recipient_full` и в `dropped_full_foreign`), общий
    /// лимит освобождает место только у просроченных чужих (ровно один
    /// `retain` за всю партию — просроченных свежее нет, повторять нечего).
    pub fn restore_foreign_bulk(&self, records: Vec<RelayMessage>) -> BulkRestoreOutcome {
        let mut outcome = BulkRestoreOutcome::default();
        if records.is_empty() {
            return outcome;
        }
        let mut entries = self.entries.lock().unwrap();
        let mut foreign_total = 0usize;
        let mut per_recipient: HashMap<String, usize> = HashMap::new();
        for entry in entries.values() {
            if !entry.own {
                foreign_total += 1;
                *per_recipient.entry(entry.message.recipient.clone()).or_insert(0) += 1;
            }
        }
        let now_ms = utc_now_ms();
        let mut freed_expired = false;
        for mut msg in records {
            if msg.hops_exceeded() {
                continue;
            }
            if entries.contains_key(&msg.msg_id) {
                continue; // дедупликация
            }
            if per_recipient.get(&msg.recipient).copied().unwrap_or(0) >= self.max_per_recipient {
                self.dropped_full_foreign.fetch_add(1, Ordering::Relaxed);
                outcome.recipient_full += 1;
                continue;
            }
            if foreign_total >= self.max_total {
                if !freed_expired {
                    freed_expired = true;
                    let before = foreign_total;
                    entries.retain(|_, e| !(!e.own && e.message.is_expired_at(now_ms)));
                    foreign_total = entries.values().filter(|e| !e.own).count();
                    if foreign_total != before {
                        per_recipient.clear();
                        for entry in entries.values() {
                            if !entry.own {
                                *per_recipient.entry(entry.message.recipient.clone()).or_insert(0) += 1;
                            }
                        }
                    }
                }
                if foreign_total >= self.max_total {
                    self.dropped_full_foreign.fetch_add(1, Ordering::Relaxed);
                    outcome.queue_full += 1;
                    continue;
                }
            }
            clamp_foreign_expiry(&mut msg);
            // Категорию считаем до перемещения сообщения в запись.
            let kind = message_kind(&msg.msg_id, &msg.chat_scope, &msg.e2e_payload);
            *per_recipient.entry(msg.recipient.clone()).or_insert(0) += 1;
            foreign_total += 1;
            entries.insert(
                msg.msg_id.clone(),
                QueueEntry {
                    message: msg,
                    own: false,
                    kind,
                    class: TrafficClass::Foreign,
                },
            );
            outcome.restored += 1;
        }
        outcome
    }

    // ─── Вытеснение своих (только свои, чужое не трогаем) ───────────

    /// Кого можно вытеснить ради входящей записи класса `incoming`.
    ///
    /// Порядок выбора — от менее важного к более важному, и только внутри
    /// того, что вообще уступает (см. [`traffic_priority::evictable_for`]):
    /// сначала «прочее», потом тревога, потом личное. Пробуждение не
    /// уступает никому, кроме другого пробуждения.
    fn eviction_victim(
        entries: &HashMap<String, QueueEntry>,
        incoming: TrafficClass,
        recipient: Option<&str>,
        transient_only: bool,
    ) -> Option<String> {
        entries
            .iter()
            .filter(|(_, e)| e.own)
            .filter(|(_, e)| recipient.map_or(true, |r| e.message.recipient == r))
            .filter(|(_, e)| !transient_only || e.kind.is_transient())
            .filter(|(_, e)| traffic_priority::evictable_for(incoming, e.class))
            .min_by_key(|(id, e)| {
                (
                    // Сначала уступает самый неважный класс…
                    std::cmp::Reverse(e.class.rank()),
                    // …и только внутри класса — самая старая запись.
                    e.message.created_at_ms,
                    (*id).clone(),
                )
            })
            .map(|(id, _)| id.clone())
    }

    /// Убрать самое старое своё сообщение этому получателю, если оно уступает.
    fn evict_oldest_own_for(
        entries: &mut HashMap<String, QueueEntry>,
        recipient: &str,
        incoming: TrafficClass,
    ) -> bool {
        Self::eviction_victim(entries, incoming, Some(recipient), false)
            .is_some_and(|id| entries.remove(&id).is_some())
    }

    /// Самое старое СВОЁ служебное (сигнал или пакет передачи), если оно уступает.
    fn oldest_own_transient(
        entries: &HashMap<String, QueueEntry>,
        incoming: TrafficClass,
    ) -> Option<String> {
        Self::eviction_victim(entries, incoming, None, true)
    }

    /// Убрать самое старое служебное своё (сигнал или пакет передачи).
    ///
    /// Возвращает false, если уступать некому: пробуждение не вытесняется
    /// ради «печатает…» или куска файла.
    fn evict_oldest_own_transient(
        entries: &mut HashMap<String, QueueEntry>,
        incoming: TrafficClass,
    ) -> bool {
        let Some(id) = Self::oldest_own_transient(entries, incoming) else {
            return false;
        };
        let kind = entries
            .get(&id)
            .map(|e| e.kind.as_str())
            .unwrap_or("служебное");
        entries.remove(&id);
        tracing::debug!(
            "Relay-очередь: запас служебного исчерпан, вытеснено самое старое ({}) {}",
            kind,
            id
        );
        true
    }

    /// Убрать самое старое своё сообщение, которое уступает входящему.
    fn evict_oldest_own(
        entries: &mut HashMap<String, QueueEntry>,
        incoming: TrafficClass,
    ) -> bool {
        Self::eviction_victim(entries, incoming, None, false)
            .is_some_and(|id| entries.remove(&id).is_some())
    }

    /// Убрать самое старое сообщение ТОГО ЖЕ класса (свой запас класса).
    fn evict_oldest_own_of_class(
        entries: &mut HashMap<String, QueueEntry>,
        class: TrafficClass,
    ) -> bool {
        let victim = entries
            .iter()
            .filter(|(_, e)| e.own && e.class == class)
            .min_by_key(|(id, e)| (e.message.created_at_ms, (*id).clone()))
            .map(|(id, _)| id.clone());
        victim.is_some_and(|id| entries.remove(&id).is_some())
    }

    // ─── Подсчёт по запасам (внутри уже взятого лока) ────────────────

    /// Своя ПЕРЕПИСКА (сигналы и пакеты передачи сюда не входят).
    fn own_count_locked(&self, entries: &HashMap<String, QueueEntry>) -> usize {
        entries
            .values()
            .filter(|e| e.own && !e.kind.is_transient())
            .count()
    }

    /// Своё СЛУЖЕБНОЕ: сигналы транспорта и пакеты передачи.
    fn own_transient_count_locked(&self, entries: &HashMap<String, QueueEntry>) -> usize {
        entries
            .values()
            .filter(|e| e.own && e.kind.is_transient())
            .count()
    }

    fn foreign_count_locked(&self, entries: &HashMap<String, QueueEntry>) -> usize {
        entries.values().filter(|e| !e.own).count()
    }

    fn own_for_locked(&self, entries: &HashMap<String, QueueEntry>, recipient: &str) -> usize {
        entries
            .values()
            .filter(|e| e.own && !e.kind.is_transient() && e.message.recipient == recipient)
            .count()
    }

    fn foreign_for_locked(&self, entries: &HashMap<String, QueueEntry>, recipient: &str) -> usize {
        entries
            .values()
            .filter(|e| !e.own && e.message.recipient == recipient)
            .count()
    }

    // ─── Чтение ─────────────────────────────────────────────────────

    /// Есть ли уже сообщение с таким `msg_id` (дедупликация).
    pub fn contains(&self, msg_id: &str) -> bool {
        self.entries.lock().unwrap().contains_key(msg_id)
    }

    /// Правда ли, что удержанное сообщение с таким `msg_id` — СВОЁ. `None`, если
    /// такого `msg_id` в очереди нет. Нужно диагностике: по одному числу
    /// «отброшено пересылкой» нельзя понять, чью переписку задело.
    pub fn is_own(&self, msg_id: &str) -> Option<bool> {
        self.entries.lock().unwrap().get(msg_id).map(|e| e.own)
    }

    /// Snapshot of our own queued ciphertext (not a foreign relay). Used to
    /// rebuild a broker fallback with its original absolute expiry.
    pub fn own_message(&self, msg_id: &str) -> Option<RelayMessage> {
        self.entries.lock().unwrap().get(msg_id)
            .filter(|entry| entry.own).map(|entry| entry.message.clone())
    }

    /// Stable, bounded snapshot of IDs currently held on behalf of this
    /// origin. Android reconciles these with committed Room delivery statuses
    /// after a crash; ciphertext and foreign IDs never cross this API.
    pub fn own_message_ids(&self) -> Vec<String> {
        let entries = self.entries.lock().unwrap();
        let mut ids: Vec<String> = entries.values().filter(|entry| entry.own)
            .map(|entry| entry.message.msg_id.clone()).collect();
        ids.sort_unstable();
        ids
    }

    /// Можно ли заменить существующую запись этой новой копией собственного
    /// сообщения, не затронув чужой relay или другой маршрут с тем же ID.
    pub fn can_refresh_own(&self, msg: &RelayMessage) -> bool {
        self.entries
            .lock()
            .unwrap()
            .get(&msg.msg_id)
            .map(|existing| {
                existing.own
                    && existing.message.recipient == msg.recipient
                    && existing.message.origin_sender == msg.origin_sender
                    && existing.message.chat_scope == msg.chat_scope
            })
            .unwrap_or(true)
    }

    /// Все сообщения для указанного получателя (клонированные, не удаляются).
    /// Используется когда получатель появился — выдать ему всё накопленное.
    ///
    /// Свои идут ПЕРВЫМИ (владелец: «свои всегда первостепенны»), внутри
    /// группы — от старого к новому, чтобы порядок был предсказуем.
    pub fn for_recipient(&self, recipient: &str) -> Vec<RelayMessage> {
        let entries = self.entries.lock().unwrap();
        let mut picked: Vec<&QueueEntry> = entries
            .values()
            .filter(|e| e.message.recipient == recipient)
            .collect();
        picked.sort_by(|a, b| {
            b.own
                .cmp(&a.own)
                .then_with(|| a.message.created_at_ms.cmp(&b.message.created_at_ms))
                .then_with(|| a.message.msg_id.cmp(&b.message.msg_id))
        });
        picked.into_iter().map(|e| e.message.clone()).collect()
    }

    /// Ограниченный набор relay, отсутствующих в сводке peer.
    ///
    /// Сортирует только ссылки и клонирует не больше `limit` payload-ов, поэтому даже
    /// полная очередь не создаёт вторую полную копию в памяти. `cursor` обеспечивает
    /// продолжение со следующей части очереди в новом gossip-раунде.
    ///
    /// Свои сообщения всегда стоят в начале списка: раундовая выдача (16 за раз)
    /// сначала отдаёт свою переписку, и только потом чужую пересылку — иначе
    /// чужая очередь съедала бы весь бюджет раунда и своё ждало бы кругами.
    pub fn gossip_candidates(
        &self,
        peer_digest: &[(String, String)],
        cursor: usize,
        limit: usize,
    ) -> (Vec<RelayMessage>, usize) {
        let peer_items: HashSet<(&str, &str)> = peer_digest
            .iter()
            .map(|(msg_id, recipient)| (msg_id.as_str(), recipient.as_str()))
            .collect();
        let entries = self.entries.lock().unwrap();
        // Служебные сигналы и файловые пакеты (`is_transient`) в роевой обмен
        // не выходят: их отправляет сам автор напрямую или через брокера, а
        // пересказ мимолётных сигналов между ретрансляторами раздувал трафик.
        let mut missing: Vec<&QueueEntry> = entries
            .values()
            .filter(|entry| {
                !entry.kind.is_transient()
                    && !peer_items.contains(&(
                        entry.message.msg_id.as_str(),
                        entry.message.recipient.as_str(),
                    ))
            })
            .collect();
        missing.sort_by(|a, b| {
            b.own
                .cmp(&a.own)
                .then_with(|| a.message.recipient.cmp(&b.message.recipient))
                .then_with(|| a.message.msg_id.cmp(&b.message.msg_id))
        });

        let total_missing = missing.len();
        if total_missing == 0 || limit == 0 {
            return (Vec::new(), total_missing);
        }

        let start = cursor % total_missing;
        let candidates = (0..total_missing.min(limit))
            .map(|offset| missing[(start + offset) % total_missing].message.clone())
            .collect();
        (candidates, total_missing)
    }

    /// Сводка очереди: `(msg_id, recipient)` для gossip-обмена (без мимолётных сигналов).
    pub fn digest(&self) -> Vec<(String, String)> {
        self.entries
            .lock()
            .unwrap()
            .values()
            .filter(|e| !e.kind.is_transient())
            .map(|e| (e.message.msg_id.clone(), e.message.recipient.clone()))
            .collect()
    }

    // ─── Удаление (cleanup) ─────────────────────────────────────────

    /// Удалить конкретное сообщение по `msg_id` (cleanup после receipt).
    /// Возвращает `true` если найдено и удалено.
    pub fn remove(&self, msg_id: &str) -> bool {
        self.entries.lock().unwrap().remove(msg_id).is_some()
    }

    /// Удалить ЧУЖУЮ запись по `msg_id` (по сетевому сигналу очистки от получателя).
    /// Свои записи этим путём никогда не трогаем — их закрывает только наш
    /// подтверждённый ACK приложения (`remove_delivered_own`).
    pub fn remove_foreign(&self, msg_id: &str) -> bool {
        let mut entries = self.entries.lock().unwrap();
        let is_foreign = match entries.get(msg_id) {
            Some(entry) => !entry.own,
            None => return false,
        };
        if !is_foreign {
            return false;
        }
        entries.remove(msg_id).is_some()
    }

    /// Снять с удержания ПОДТВЕРЖДЁННОЕ сообщение: получатель ответил
    /// «ack|<id>» — прямое подтверждение доставки.
    ///
    /// Удаляем только своё. Чужой ретранслируемый конверт подтверждают не
    /// нам, и снимать его по чужому идентификатору нельзя — сосед потеряет
    /// пересылку. Возвращает `true`, если запись была своя и удалена.
    ///
    /// Владелец 2026-10-07 (отчёт v11.74.199): раньше снимал только receipt,
    /// а прямой MQTT-ACK лишь зажигал галочку. Каждая доставленная строка
    /// оставалась в резерве «своих» навсегда — в журнале это выглядело как
    /// «своё ждёт получателя=1000» при непрерывных «delivery ACK received».
    pub fn remove_delivered_own(&self, msg_id: &str) -> bool {
        let mut entries = self.entries.lock().unwrap();
        // «Своё?» читаем отдельным шагом: держать ссылку из `get` во время
        // `remove` нельзя — borrow checker не пропустит.
        let is_own = match entries.get(msg_id) {
            Some(entry) => entry.own,
            None => return false,
        };
        if !is_own {
            return false;
        }
        let removed = entries.remove(msg_id).is_some();
        if removed {
            self.delivered_removed.fetch_add(1, Ordering::Relaxed);
        }
        removed
    }

    /// Сколько СВОИХ записей снято с удержания прямым подтверждением
    /// доставки («ack|<id>») за время работы очереди. Mesh receipt идёт
    /// своим путём (он только наш — там снятие всегда по адресату).
    pub fn delivered_removed(&self) -> usize {
        self.delivered_removed.load(Ordering::Relaxed)
    }

    /// Сколько старых копий своих служебных кадров сняла склейка.
    pub fn own_coalesced(&self) -> usize {
        self.own_coalesced.load(Ordering::Relaxed)
    }

    /// Честный отказ своей записи: общий счётчик плюс разбивка по паре
    /// классов, которые важны владельцу, — личное и пробуждение (п. F).
    fn note_own_drop(&self, class: TrafficClass) {
        self.dropped_full_own.fetch_add(1, Ordering::Relaxed);
        match class {
            TrafficClass::Personal => {
                self.dropped_personal.fetch_add(1, Ordering::Relaxed);
            }
            TrafficClass::WakeAddress => {
                self.dropped_wake.fetch_add(1, Ordering::Relaxed);
            }
            _ => {}
        }
    }

    pub fn dropped_personal(&self) -> u64 {
        self.dropped_personal.load(Ordering::Relaxed)
    }

    pub fn dropped_wake(&self) -> u64 {
        self.dropped_wake.load(Ordering::Relaxed)
    }

    /// Кумулятивно: входящих отклонено из-за полного резерва своих.
    pub fn dropped_full_own(&self) -> u64 {
        self.dropped_full_own.load(Ordering::Relaxed)
    }

    /// Кумулятивно: чужих отклонено из-за лимитов получателя/общего.
    pub fn dropped_full_foreign(&self) -> u64 {
        self.dropped_full_foreign.load(Ordering::Relaxed)
    }

    /// Удалить все сообщения для получателя (например, после прямой доставки).
    /// Возвращает число удалённых.
    pub fn remove_for_recipient(&self, recipient: &str) -> usize {
        let mut entries = self.entries.lock().unwrap();
        let before = entries.len();
        entries.retain(|_, e| e.message.recipient != recipient);
        before - entries.len()
    }

    /// Удалить все просроченные (thin wrapper над системным UTC).
    /// Возвращает число удалённых.
    pub fn cleanup_expired(&self) -> usize {
        self.cleanup_expired_at(utc_now_ms())
    }

    /// Удалить все просроченные на явных часах `now_ms` (детерминированно;
    /// M8-D recovery будет использовать это с загруженным «сейчас»).
    /// Возвращает число удалённых.
    pub fn cleanup_expired_at(&self, now_ms: i64) -> usize {
        let mut entries = self.entries.lock().unwrap();
        let before = entries.len();
        entries.retain(|_, e| !e.message.is_expired_at(now_ms));
        before - entries.len()
    }

    // ─── Статистика ─────────────────────────────────────────────────

    /// Общее число сообщений в очереди (свои + чужие).
    pub fn total_count(&self) -> usize {
        self.entries.lock().unwrap().len()
    }

    /// Сколько СВОЕЙ ПЕРЕПИСКИ в очереди (сигналы и пакеты передачи не считаются).
    pub fn own_count(&self) -> usize {
        let entries = self.entries.lock().unwrap();
        self.own_count_locked(&entries)
    }

    /// Сколько СВОЕГО служебного (сигналы транспорта и пакеты передачи).
    pub fn own_transient_count(&self) -> usize {
        let entries = self.entries.lock().unwrap();
        self.own_transient_count_locked(&entries)
    }

    /// Сколько ЧУЖИХ сообщений в очереди.
    pub fn foreign_count(&self) -> usize {
        let entries = self.entries.lock().unwrap();
        self.foreign_count_locked(&entries)
    }

    /// Число сообщений для конкретного получателя (обе категории).
    pub fn count_for(&self, recipient: &str) -> usize {
        self.entries
            .lock()
            .unwrap()
            .values()
            .filter(|e| e.message.recipient == recipient)
            .count()
    }

    /// Число СВОИХ сообщений для конкретного получателя.
    pub fn count_own_for(&self, recipient: &str) -> usize {
        let entries = self.entries.lock().unwrap();
        self.own_for_locked(&entries, recipient)
    }

    /// Число ЧУЖИХ сообщений для конкретного получателя.
    pub fn count_foreign_for(&self, recipient: &str) -> usize {
        let entries = self.entries.lock().unwrap();
        self.foreign_for_locked(&entries, recipient)
    }

    /// Число уникальных получателей в очереди.
    pub fn recipient_count(&self) -> usize {
        let entries = self.entries.lock().unwrap();
        let mut seen: Vec<&str> = Vec::new();
        for e in entries.values() {
            if !seen.contains(&e.message.recipient.as_str()) {
                seen.push(&e.message.recipient);
            }
        }
        seen.len()
    }

    /// Сводка для логов и диагностики: свои и чужие по отдельности.
    /// Страница СВОЕГО недоставленного — без чужих в окне.
    ///
    /// Владелец 2026-11-17: «связь то стабильно, то не пробиться… очереди нужно
    /// на каждую функцию, чтобы они не спорили, кто главнее». Прежняя страница
    /// брала 16 кандидатов из ОБЩЕЙ очереди и отбрасывала чужих уже после
    /// выборки: при трёх тысячах чужих записей своё почти не попадало в окно, и
    /// старейшее своё висело в очереди десятками минут. Здесь окно — только свои
    /// записи, и первыми идут важные классы: личное, пробуждение, тревога
    /// (владелец 2026-12-23: «Нужно чтобы личные чаты отправлялись и
    /// принимались как самые главные»). Внутри класса — СВЕЖИЕ вперёд: то, что
    /// человек только что написал, уходит первой же публикацией, а давний хвост
    /// обходит кругом по курсору и под своей лестницей повторов.
    pub fn own_pending_page(&self, cursor: usize, limit: usize) -> (Vec<RelayMessage>, usize) {
        let entries = self.entries.lock().unwrap();
        let now_ms = utc_now_ms();
        let mut own: Vec<&QueueEntry> = entries
            .values()
            .filter(|e| e.own && !e.message.is_expired_at(now_ms))
            .collect();
        own.sort_by(|a, b| {
            (
                a.class.rank(),
                std::cmp::Reverse(a.message.created_at_ms),
                a.message.msg_id.as_str(),
            )
                .cmp(&(
                    b.class.rank(),
                    std::cmp::Reverse(b.message.created_at_ms),
                    b.message.msg_id.as_str(),
                ))
        });
        let total = own.len();
        if total == 0 {
            return (Vec::new(), 0);
        }
        let limit = limit.max(1);
        let start = cursor % total;
        let page: Vec<RelayMessage> = own
            .iter()
            .skip(start)
            .take(limit)
            .map(|entry| entry.message.clone())
            .collect();
        let next = (start + limit) % total;
        (page, next)
    }

    /// Получатели, упёршиеся в свой лимит (диаг 2026-12-26, п. F):
    /// сколько разных адресов имеют >= max_own_per_recipient своих записей
    /// (не transient) и сколько — >= max_per_recipient чужих. Без самих
    /// идентификаторов: только факт упора.
    pub fn recipients_at_limit(&self) -> (usize, usize) {
        let entries = self.entries.lock().unwrap();
        let mut own_counts: HashMap<&str, usize> = HashMap::new();
        let mut foreign_counts: HashMap<&str, usize> = HashMap::new();
        for entry in entries.values() {
            if entry.own {
                if !entry.kind.is_transient() {
                    *own_counts.entry(entry.message.recipient.as_str()).or_default() += 1;
                }
            } else {
                *foreign_counts.entry(entry.message.recipient.as_str()).or_default() += 1;
            }
        }
        let own_at = own_counts.values().filter(|c| **c >= self.max_own_per_recipient).count();
        let foreign_at = foreign_counts.values().filter(|c| **c >= self.max_per_recipient).count();
        (own_at, foreign_at)
    }

    /// Сколько СВОИХ записей в каждом классе важности.
    ///
    /// Нужно отчёту и журналу: «своих=181» ничего не говорит о том, есть ли
    /// среди них личная переписка или всё занято служебным. Возвращает
    /// фиксированный набор из пяти чисел в порядке важности.
    pub fn counts_by_class(&self) -> [(TrafficClass, usize); 5] {
        let entries = self.entries.lock().unwrap();
        let mut counts = [0usize; 5];
        for entry in entries.values() {
            if entry.own {
                counts[entry.class.rank() as usize] += 1;
            }
        }
        // Позиция = ранг класса: массив переупорядочивается вместе с
        // лестницей `TrafficClass` и не полагается на её старый вид.
        [
            (TrafficClass::Personal, counts[TrafficClass::Personal.rank() as usize]),
            (TrafficClass::WakeAddress, counts[TrafficClass::WakeAddress.rank() as usize]),
            (TrafficClass::Alert, counts[TrafficClass::Alert.rank() as usize]),
            (TrafficClass::GroupOther, counts[TrafficClass::GroupOther.rank() as usize]),
            (TrafficClass::Foreign, counts[TrafficClass::Foreign.rank() as usize]),
        ]
    }

    /// Класс важности своей записи — для выбора QoS публикации.
    ///
    /// Личное и тревога уходят QoS1 (их доставку ждёт человек), служебный
    /// поток и повторы — QoS0, чтобы раздача чужих копий и анонсы адресов не
    /// закрывали окно неподтверждённых публикаций (владелец 2026-12-23:
    /// «Нужно чтобы личные чаты отправлялись и принимались как самые главные»).
    pub fn class_of_message(&self, msg_id: &str) -> Option<TrafficClass> {
        let entries = self.entries.lock().unwrap();
        entries.get(msg_id).map(|entry| entry.class)
    }

    pub fn stats(&self) -> RelayQueueStats {
        let entries = self.entries.lock().unwrap();
        let own = entries
            .values()
            .filter(|e| e.own && !e.kind.is_transient())
            .count();
        let own_transients = entries
            .values()
            .filter(|e| e.own && e.kind.is_transient())
            .count();
        let total = entries.len();
        let mut seen: Vec<&str> = Vec::new();
        for e in entries.values() {
            if !seen.contains(&e.message.recipient.as_str()) {
                seen.push(&e.message.recipient);
            }
        }
        let now_ms = utc_now_ms();
        let own_oldest_age_ms = entries
            .values()
            .filter(|e| e.own && !e.kind.is_transient())
            .map(|e| now_ms.saturating_sub(e.message.created_at_ms).max(0))
            .max();
        RelayQueueStats {
            own,
            own_transients,
            foreign: total - own - own_transients,
            total,
            recipients: seen.len(),
            own_capacity_evictions: self.own_capacity_evictions.load(Ordering::Relaxed),
            own_limit: self.max_own_total,
            own_oldest_age_ms,
            dropped_full_own: self.dropped_full_own() as usize,
            dropped_full_foreign: self.dropped_full_foreign() as usize,
        }
    }
}

impl Default for RelayQueue {
    fn default() -> Self {
        Self::new()
    }
}

// ═══════════════════════════════════════════════════════════════════
// ТЕСТЫ
// ═══════════════════════════════════════════════════════════════════

#[cfg(test)]
mod tests {
    use super::*;

    fn msg(msg_id: &str, recipient: &str) -> RelayMessage {
        RelayMessage::new(
            msg_id.into(),
            recipient.into(),
            "pk_origin".into(),
            "chat-1".into(),
            vec![0xAA; 50],
        )
    }

    /// Сообщение, чей TTL уже истёк (для проверки освобождения места).
    fn expired_msg(msg_id: &str, recipient: &str) -> RelayMessage {
        RelayMessage::with_ttl_at_ms(
            utc_now_ms() - 60_000,
            msg_id.into(),
            recipient.into(),
            "pk_origin".into(),
            "chat-1".into(),
            vec![0xAA; 50],
            Duration::from_secs(30),
        )
    }

    /// Своё сообщение: свой запас на получателя, независимый от чужого.
    fn own_msg(msg_id: &str, recipient: &str) -> RelayMessage {
        msg(msg_id, recipient)
    }

    /// Служебный сигнал: тело с префиксом NAT-сигнала (идёт незапечатанным).
    fn signal_msg(msg_id: &str, recipient: &str) -> RelayMessage {
        RelayMessage::new_at_ms(
            utc_now_ms(),
            msg_id.into(),
            recipient.into(),
            "pk_origin".into(),
            "direct".into(),
            b"APUUDP1|ufseek|AAAA|body|tag".to_vec(),
        )
    }

    // ── Свои и чужие: раздельные запасы (владелец, 2026-10-07) ──────

    #[test]
    fn explicit_retry_refreshes_existing_ttl_and_reinserts_missing_message() {
        let q = RelayQueue::with_all_limits(10, 10, 10, 10);
        let mut original = own_msg("retry-me", "pk_b");
        original.created_at_ms = 1_000;
        original.expires_at_ms = 2_000;
        assert!(q.enqueue_own(original).unwrap());

        let mut automatic_duplicate = own_msg("retry-me", "pk_b");
        automatic_duplicate.created_at_ms = 2_500;
        automatic_duplicate.expires_at_ms = 9_500;
        assert!(!q.enqueue_own(automatic_duplicate).unwrap());
        assert_eq!(q.for_recipient("pk_b")[0].expires_at_ms, 2_000);

        let mut refreshed = own_msg("retry-me", "pk_b");
        refreshed.created_at_ms = 3_000;
        refreshed.expires_at_ms = 4_000;
        refreshed.e2e_payload = b"fresh sealed payload".to_vec();
        assert!(q.refresh_own(refreshed.clone()).unwrap());
        let held = q.for_recipient("pk_b");
        assert_eq!(held.len(), 1);
        assert_eq!(held[0].created_at_ms, 3_000);
        assert_eq!(held[0].expires_at_ms, 4_000);
        assert_eq!(held[0].e2e_payload, b"fresh sealed payload");

        // Receipt/expiry cleanup may already have removed the queue row. A
        // manual retry still admits the same ID as a fresh own relay.
        assert!(q.remove("retry-me"));
        assert!(q.refresh_own(refreshed).unwrap());
        assert!(q.contains("retry-me"));
        assert_eq!(q.own_count(), 1);
    }

    /// «Печатает…» — обычный служебный сигнал (класс «прочее»): уступает переписке.
    fn typing_msg(msg_id: &str, recipient: &str) -> RelayMessage {
        RelayMessage::new_at_ms(
            utc_now_ms(),
            msg_id.into(),
            recipient.into(),
            "pk_origin".into(),
            "chat-1".into(),
            b"APUTYP1|1".to_vec(),
        )
    }

    #[test]
    fn explicit_retry_never_replaces_a_foreign_message() {
        let q = RelayQueue::with_all_limits(10, 10, 10, 10);
        assert!(q.enqueue(msg("same-id", "pk_b")).unwrap());
        assert!(!q.refresh_own(own_msg("same-id", "pk_b")).unwrap());
        assert_eq!(q.is_own("same-id"), Some(false));
    }

    #[test]
    fn own_messages_never_share_the_foreign_per_recipient_limit() {
        // Чужая очередь получателя забита до отказа...
        let q = RelayQueue::with_all_limits(2, 10, 3, 10);
        assert!(q.enqueue(msg("f1", "pk_b")).unwrap());
        assert!(q.enqueue(msg("f2", "pk_b")).unwrap());
        assert!(matches!(
            q.enqueue(msg("f3", "pk_b")),
            Err(RelayQueueError::RecipientQueueFull { .. })
        ));

        // ...а своё туда же принимается: у своей переписки свой запас.
        assert!(q.enqueue_own(own_msg("o1", "pk_b")).unwrap());
        assert!(q.enqueue_own(own_msg("o2", "pk_b")).unwrap());
        assert!(q.enqueue_own(own_msg("o3", "pk_b")).unwrap());
        assert_eq!(q.count_own_for("pk_b"), 3);
        assert_eq!(q.count_foreign_for("pk_b"), 2);
        assert_eq!(q.foreign_count(), 2);
        assert_eq!(q.own_count(), 3);
    }

    #[test]
    fn own_reserve_is_separate_from_the_global_foreign_limit() {
        // Общая чужая очередь забита целиком (лимит 2), свой резерв — 5.
        let q = RelayQueue::with_all_limits(2, 2, 5, 5);
        assert!(q.enqueue(msg("f1", "pk_b")).unwrap());
        assert!(q.enqueue(msg("f2", "pk_c")).unwrap());
        assert!(matches!(
            q.enqueue(msg("f3", "pk_d")),
            Err(RelayQueueError::GlobalQueueFull { .. })
        ));

        // Своя переписка при этом принимается: она не в чужой очереди.
        for i in 0..5 {
            assert!(q.enqueue_own(own_msg(&format!("o{i}"), "pk_b")).unwrap());
        }
        assert_eq!(q.own_count(), 5);
        assert_eq!(q.foreign_count(), 2);
        // И чужое по-прежнему строго ограничено.
        assert!(matches!(
            q.enqueue(msg("f4", "pk_d")),
            Err(RelayQueueError::GlobalQueueFull { .. })
        ));
    }

    #[test]
    fn own_cap_evicts_oldest_own_not_foreign() {
        // Свой запас на получателя — 2. Чужое в очереди трогать нельзя.
        let q = RelayQueue::with_all_limits(10, 10, 2, 10);
        assert!(q.enqueue(msg("f1", "pk_b")).unwrap());
        let mut old = own_msg("o1", "pk_b");
        old.created_at_ms = 1_000;
        let mut newer = own_msg("o2", "pk_b");
        newer.created_at_ms = 2_000;
        assert!(q.enqueue_own(old).unwrap());
        assert!(q.enqueue_own(newer).unwrap());

        let mut newest = own_msg("o3", "pk_b");
        newest.created_at_ms = 3_000;
        assert!(q.enqueue_own(newest).unwrap());

        assert!(!q.contains("o1"), "вытеснено самое старое своё");
        assert!(q.contains("o2"));
        assert!(q.contains("o3"));
        assert!(q.contains("f1"), "чужое не вытесняется своим");
        assert_eq!(q.count_own_for("pk_b"), 2);
        assert_eq!(q.count_foreign_for("pk_b"), 1);
        assert_eq!(q.stats().own_capacity_evictions, 1);
    }

    #[test]
    fn own_capacity_eviction_metric_counts_global_boundaries() {
        let q = RelayQueue::with_all_limits(10, 10, 10, 2);
        assert!(q.enqueue_own(own_msg("o1", "pk_b")).unwrap());
        assert!(q.enqueue_own(own_msg("o2", "pk_c")).unwrap());
        assert!(q.enqueue_own(own_msg("o3", "pk_d")).unwrap());
        assert_eq!(q.own_count(), 2);
        assert_eq!(q.stats().own_capacity_evictions, 1);
    }

    #[test]
    fn own_delivery_comes_before_foreign() {
        let q = RelayQueue::with_all_limits(10, 10, 10, 10);
        // Чужие записи добавлены раньше и «старее».
        let mut foreign_old = msg("f_old", "pk_b");
        foreign_old.created_at_ms = 1_000;
        assert!(q.enqueue(foreign_old).unwrap());
        let mut own_new = own_msg("o_new", "pk_b");
        own_new.created_at_ms = 5_000;
        assert!(q.enqueue_own(own_new).unwrap());

        let ordered = q.for_recipient("pk_b");
        assert_eq!(ordered.len(), 2);
        assert_eq!(ordered[0].msg_id, "o_new", "своё выдаётся первым");
        assert_eq!(ordered[1].msg_id, "f_old");

        // И в gossip-выдаче своё идёт впереди чужого.
        let (candidates, total) = q.gossip_candidates(&[], 0, 1);
        assert_eq!(total, 2);
        assert_eq!(candidates.len(), 1);
        assert_eq!(candidates[0].msg_id, "o_new");
        assert_eq!(q.is_own("o_new"), Some(true));
        assert_eq!(q.is_own("f_old"), Some(false));
        assert_eq!(q.is_own("нет-такого"), None);
    }

    // ── Служебное не занимает место переписки (владелец, 2026-10-07) ──

    #[test]
    fn payload_kind_separates_signals_packets_and_correspondence() {
        assert_eq!(
            payload_kind(b"APUUDP1|ufseek|AAAA|body|tag"),
            RelayPayloadKind::ServiceSignal
        );
        assert_eq!(payload_kind(b"APUTYP1|1"), RelayPayloadKind::ServiceSignal);
        assert_eq!(
            payload_kind(b"APULAN1|req|10.0.0.2|5555"),
            RelayPayloadKind::ServiceSignal
        );
        // Ранг ходит под видом «печатает…»: это признание собеседника, а не
        // сигнал на секунду, поэтому живёт как переписка.
        assert_eq!(
            payload_kind(b"APUTYP1|APURANK1|1|pk_aaaa|3|1700000000000"),
            RelayPayloadKind::Correspondence
        );
        assert_eq!(
            payload_kind(b"apu-file1|chunk|1|0"),
            RelayPayloadKind::FilePacket
        );
        // HELLO обязан пережить офлайн собеседника: это первый обмен ключами.
        assert_eq!(
            payload_kind(b"apu-file-hello1|AAAA"),
            RelayPayloadKind::Correspondence
        );
        assert_eq!(
            payload_kind("обычный текст".as_bytes()),
            RelayPayloadKind::Correspondence
        );
        assert_eq!(payload_kind(&[0x00, 0xFF, 0x10]), RelayPayloadKind::Correspondence);
    }

    #[test]
    fn sealed_file_fragment_uses_transient_reserve_without_reclassifying_chats() {
        let sealed = b"APUSEAL1|opaque-ciphertext";
        assert_eq!(payload_kind(sealed), RelayPayloadKind::Correspondence);
        assert_eq!(
            message_kind("frag-123456789012345", "direct", sealed),
            RelayPayloadKind::FilePacket,
        );
        assert_eq!(
            message_kind("frag-123456789012345", "chat-1", sealed),
            RelayPayloadKind::Correspondence,
        );
        assert_eq!(
            message_kind("f0123456789abcdef0123456789abcdefc0f0", "chat-1", sealed),
            RelayPayloadKind::FilePacket,
        );
        assert_eq!(
            message_kind("f0123456789abcdef0123456789abcdefa3", "chat-1", sealed),
            RelayPayloadKind::FilePacket,
        );
        assert_eq!(
            message_kind("f0123456789abcdef0123456789abcdefz3", "chat-1", sealed),
            RelayPayloadKind::Correspondence,
        );
        assert_eq!(
            message_kind("fh0123456789abcdef0123456789abcdef", "chat-1", sealed),
            RelayPayloadKind::Correspondence,
        );
        assert_eq!(
            message_kind("chat-123", "direct", sealed),
            RelayPayloadKind::Correspondence,
        );
        for id in ["lan-seek-123456789012345", "lan-123456789012345", "udp-sig-123456789012345"] {
            assert_eq!(message_kind(id, "direct", sealed), RelayPayloadKind::ServiceSignal);
            assert_eq!(message_kind(id, "chat-1", sealed), RelayPayloadKind::Correspondence);
        }

        let q = RelayQueue::with_all_limits(10, 10, 10, 2);
        let file = RelayMessage::new(
            "frag-123456789012345".into(),
            "pk_b".into(),
            "pk_origin".into(),
            "direct".into(),
            sealed.to_vec(),
        );
        assert!(q.enqueue_own(file.clone()).unwrap());
        assert!(!q.enqueue_own(file.clone()).unwrap(), "повтор с тем же ID не занимает новый слот");
        assert!(q.refresh_own(file).unwrap());
        assert!(q.enqueue_own(own_msg("letter-1", "pk_b")).unwrap());
        assert_eq!(q.stats().own, 1);
        assert_eq!(q.stats().own_transients, 1);
        assert_eq!(q.stats().own_capacity_evictions, 0);
    }

    #[test]
    fn signals_never_take_the_place_of_correspondence() {
        // Резерв переписки — 2. Раньше сигналы ели именно его, и настоящие
        // сообщения вытеснялись служебным мусором.
        let q = RelayQueue::with_all_limits(10, 10, 10, 2);
        q.enqueue_own(signal_msg("s1", "pk_b")).unwrap();
        q.enqueue_own(signal_msg("s2", "pk_b")).unwrap();
        q.enqueue_own(signal_msg("s3", "pk_b")).unwrap();

        assert!(q.enqueue_own(own_msg("o1", "pk_b")).unwrap());
        assert!(q.enqueue_own(own_msg("o2", "pk_b")).unwrap());

        assert_eq!(q.own_count(), 2, "резерв переписки занят только письмами");
        assert_eq!(q.own_transient_count(), 3, "сигналы живут отдельно");
        assert_eq!(q.is_own("o1"), Some(true));
        assert_eq!(q.is_own("o2"), Some(true));
        let stats = q.stats();
        assert_eq!(stats.own, 2);
        assert_eq!(stats.own_transients, 3);
        assert_eq!(stats.total, 5);
        assert_eq!(stats.foreign, 0);
    }

    #[test]
    fn signals_have_their_own_small_reserve() {
        let q = RelayQueue::with_all_limits(10, 10, 10, 10);
        for i in 0..MAX_OWN_TRANSIENT + 3 {
            q.enqueue_own(signal_msg(&format!("s{i}"), "pk_b")).unwrap();
        }
        assert_eq!(q.own_transient_count(), MAX_OWN_TRANSIENT);
        assert_eq!(q.own_count(), 0, "переписку сигналы не трогают");
    }

    #[test]
    fn correspondence_frees_its_reserve_from_signal_first() {
        // Резерв переписки занят одним письмом, рядом лежит сигнал.
        let q = RelayQueue::with_all_limits(10, 10, 10, 1);
        q.enqueue_own(own_msg("o_old", "pk_b")).unwrap();
        q.enqueue_own(typing_msg("t1", "pk_b")).unwrap();

        assert!(q.enqueue_own(own_msg("o_new", "pk_b")).unwrap());

        assert_eq!(q.is_own("o_new"), Some(true));
        assert_eq!(q.own_transient_count(), 0, "первым уступает сигнал");
        assert_eq!(q.own_count(), 1);
    }

    #[test]
    fn a_held_address_outranks_correspondence_in_a_tight_own_budget() {
        // Тот же тесный запас, но вместо «печатает…» лежит адрес собеседника:
        // уступает письмо, а адрес остаётся — иначе разбудить некому.
        let q = RelayQueue::with_all_limits(10, 10, 10, 1);
        q.enqueue_own(own_msg("o_old", "pk_b")).unwrap();
        q.enqueue_own(signal_msg("udp-sig-1", "pk_b")).unwrap();

        assert!(q.enqueue_own(own_msg("o_new", "pk_b")).unwrap());

        assert_eq!(q.is_own("udp-sig-1"), Some(true), "адрес обязан остаться");
        assert_eq!(q.is_own("o_new"), Some(true));
        assert_eq!(q.is_own("o_old"), None, "уступает самое старое письмо");
        assert_eq!(q.own_count(), 1);
        assert_eq!(q.own_transient_count(), 1);
    }

    #[test]
    fn stats_split_own_and_foreign() {
        let q = RelayQueue::with_all_limits(5, 5, 5, 5);
        q.enqueue(msg("f1", "pk_b")).unwrap();
        q.enqueue(msg("f2", "pk_c")).unwrap();
        q.enqueue_own(own_msg("o1", "pk_b")).unwrap();

        let stats = q.stats();
        assert_eq!(stats.own, 1);
        assert_eq!(stats.foreign, 2);
        assert_eq!(stats.total, 3);
        assert_eq!(stats.recipients, 2);
    }

    #[test]
    fn stats_expose_own_limit_and_oldest_correspondence_age() {
        // Владелец 2026-10-15: «своих=1000» без предела и возраста не отвечает,
        // стоит очередь или течёт. Предел должен быть виден как есть, а возраст
        // считаться по САМОЙ СТАРОЙ своей переписке (служебное не в счёт).
        let q = RelayQueue::with_all_limits(4, 16, 3, 3);
        let now = utc_now_ms();
        let old = RelayMessage::new_at_ms(
            now - 90_000,
            "old-own".into(),
            "peer-a".into(),
            "pk_origin".into(),
            "chat-1".into(),
            vec![0xAA; 50],
        );
        q.enqueue_own(old).unwrap();
        q.enqueue_own(RelayMessage::new_at_ms(
            now - 1_000,
            "new-own".into(),
            "peer-a".into(),
            "pk_origin".into(),
            "chat-1".into(),
            vec![0xAA; 50],
        ))
        .unwrap();
        q.enqueue_own(signal_msg("sig-1", "peer-a")).unwrap();

        let stats = q.stats();
        assert_eq!(stats.own, 2);
        assert_eq!(stats.own_transients, 1);
        assert_eq!(stats.own_limit, 3);
        let age = stats.own_oldest_age_ms.expect("своя переписка есть");
        assert!(
            (age - 90_000).abs() < 5_000,
            "возраст старейшего своего: {age} мс"
        );
    }

    /// Адрес ящика переживает офлайн собеседника, а не окно переписки.
    ///
    /// Отчёт 2026-12-03: свежая регистрация, 10 маршрутов, 0 прямых соседей,
    /// очередь не убывает. Запечатанный адрес лежал на диске неделю, но на
    /// старте в RAM не возвращался старше двух часов — и телефон мог
    /// пере-предложить его только со следующей отправкой человеком.
    #[test]
    fn an_address_survives_the_restart_window_that_skips_correspondence() {
        let now = 10_000_000_000i64;
        let hours = |n: i64| n * 3_600_000;
        let address = b"APUTYP1|APUPUSH1|offer|1|aa|bb|cc";
        for age in [hours(24), hours(72), hours(24 * 6)] {
            // Переписка старше двух часов — «склад», не грузим.
            assert!(!own_restore_admitted(now - age, now));
            // Адрес — грузим: иначе собеседник не узнает эпоху.
            assert!(own_restore_admitted_kind(now - age, now, "push1-x", address));
            assert!(own_restore_admitted_kind(now - age, now, "any-id", address));
        }
        // За недельным TTL адрес бесполезен: relay-копия к тому времени истекла.
        assert!(!own_restore_admitted_kind(now - hours(24 * 8), now, "push1-x", address));
        // Часы, ушедшие назад, не отбрасывают свежий адрес.
        assert!(own_restore_admitted_kind(now + hours(48), now, "push1-x", address));
        // Обычная переписка правилом адреса не пользуется.
        assert!(!own_restore_admitted_kind(now - hours(24), now, "chat-1", b"sealed"));
        assert!(own_restore_admitted_kind(now - hours(1), now, "chat-1", b"sealed"));
    }

    #[test]
    fn stats_report_no_own_age_when_only_service_is_queued() {
        // Одна служебная запись не должна выдавать себя за переписку: без своей
        // переписки возраст — None, а не «0 секунд» (иначе отчёт показывал бы
        // свежий хвост там, где переписки нет вовсе).
        let q = RelayQueue::with_all_limits(4, 16, 3, 3);
        q.enqueue_own(signal_msg("sig-only", "peer-a")).unwrap();
        let stats = q.stats();
        assert_eq!(stats.own, 0);
        assert_eq!(stats.own_oldest_age_ms, None);
    }

    #[test]
    fn an_own_record_older_than_the_restore_window_is_not_restored_into_ram() {
        // Владелец 2026-11-15: «своё ждёт получателя=1000» при шести ожидающих
        // в телефоне. Резерв переписки занимали записи, чьи строки закрыты.
        // 2026-11-25: окно сужено до двух часов — сутки в RAM держали 496
        // записей без единой квитанции (отчёт CUBOT KINGKONG X).
        let now = 10_000_000_000i64;
        let window = crate::network::relay_queue::ttl_to_ms(MAX_OWN_RESTORE_AGE);
        // Свежая и ровно на границе — грузим: сообщение ещё ждёт получателя.
        assert!(own_restore_admitted(now, now));
        assert!(own_restore_admitted(now - window, now));
        // Старше окна — нет: телефон о такой записи ничего не просил.
        assert!(!own_restore_admitted(now - window - 1, now));
        assert!(!own_restore_admitted(now - 3 * window, now));
        // Часы, ушедшие назад, не могут отбросить свежее: возраст 0.
        assert!(own_restore_admitted(now + 5 * window, now));
    }

    #[test]
    fn a_foreign_record_is_never_released_by_a_ram_refusal() {
        // Отказ RAM-очереди по чужому пределу снимает и только что записанную
        // копию на диске: иначе склад рос неделю без предела (17099 записей в
        // отчёте владельца). Своё так не чистится — durable-копия остаётся
        // единственной, когда запас переписки полон.
        let q = RelayQueue::with_all_limits(4, 4, 4, 4);
        for i in 0..4 {
            assert!(q.enqueue(msg(&format!("foreign-{i}"), "pk_b")).unwrap());
        }
        // Предел чужого на получателя исчерпан: следующая запись не принимается.
        // Именно на этом отказе снимается и только что записанная копия на диске.
        assert!(matches!(
            q.enqueue(msg("foreign-new", "pk_b")),
            Err(RelayQueueError::RecipientQueueFull { .. })
        ));
        // Своя переписка чужим пределом не связана и по-прежнему принимается.
        assert!(q.enqueue_own(own_msg("own-1", "pk_b")).unwrap());
    }

    fn zero_own_reserve_is_an_honest_refusal() {
        // Резерв 0 — единственный случай, когда своё честно отклоняется
        // (в бою резерв 1000, значит «своё всегда первостепенно»).
        let q = RelayQueue::with_all_limits(10, 10, 0, 0);
        assert!(matches!(
            q.enqueue_own(own_msg("o1", "pk_b")),
            Err(RelayQueueError::OwnQueueFull { .. })
        ));
        assert_eq!(q.own_count(), 0);
    }

    // ── Базовые ─────────────────────────────────────────────────────

    #[test]
    fn test_new_queue_empty() {
        let q = RelayQueue::new();
        assert_eq!(q.total_count(), 0);
        assert_eq!(q.recipient_count(), 0);
        assert!(!q.contains("m1"));
    }

    #[test]
    fn test_enqueue_and_contains() {
        let q = RelayQueue::new();
        assert!(q.enqueue(msg("m1", "pk_b")).unwrap());
        assert!(q.contains("m1"));
        assert_eq!(q.total_count(), 1);
        assert_eq!(q.count_for("pk_b"), 1);
    }

    #[test]
    fn test_for_recipient_returns_only_target() {
        let q = RelayQueue::new();
        q.enqueue(msg("m1", "pk_b")).unwrap();
        q.enqueue(msg("m2", "pk_b")).unwrap();
        q.enqueue(msg("m3", "pk_c")).unwrap();

        let for_b = q.for_recipient("pk_b");
        assert_eq!(for_b.len(), 2);
        assert!(for_b.iter().all(|m| m.recipient == "pk_b"));

        let for_c = q.for_recipient("pk_c");
        assert_eq!(for_c.len(), 1);

        // for_recipient не удаляет
        assert_eq!(q.total_count(), 3);
    }

    #[test]
    fn test_gossip_candidates_are_bounded_rotating_clones() {
        let q = RelayQueue::new();
        q.enqueue(msg("m1", "pk_b")).unwrap();
        q.enqueue(msg("m2", "pk_b")).unwrap();
        q.enqueue(msg("m3", "pk_b")).unwrap();

        let peer_digest = vec![("m2".to_string(), "pk_b".to_string())];
        let (first, total) = q.gossip_candidates(&peer_digest, 0, 1);
        assert_eq!(total, 2);
        assert_eq!(first.len(), 1);
        assert_eq!(first[0].msg_id, "m1");

        let (second, total) = q.gossip_candidates(&peer_digest, 1, 1);
        assert_eq!(total, 2);
        assert_eq!(second.len(), 1);
        assert_eq!(second[0].msg_id, "m3");
        assert_eq!(q.total_count(), 3);
    }

    #[test]
    fn test_digest() {
        let q = RelayQueue::new();
        q.enqueue(msg("m1", "pk_b")).unwrap();
        q.enqueue(msg("m2", "pk_c")).unwrap();

        let mut d = q.digest();
        d.sort();
        assert_eq!(d, vec![("m1".into(), "pk_b".into()), ("m2".into(), "pk_c".into())]);
    }

    // ── Дедупликация ────────────────────────────────────────────────

    #[test]
    fn test_dedup_same_msg_id() {
        let q = RelayQueue::new();
        assert!(q.enqueue(msg("m1", "pk_b")).unwrap()); // true — добавлено
        // Тот же msg_id (даже с другим recipient) — дубликат
        let second = q.enqueue(msg("m1", "pk_x")).unwrap();
        assert!(!second); // false — НЕ добавлено
        assert_eq!(q.total_count(), 1);
        assert_eq!(q.count_for("pk_b"), 1);
        assert_eq!(q.count_for("pk_x"), 0);
    }

    // ── Удаление / cleanup ──────────────────────────────────────────

    #[test]
    fn test_remove_by_msg_id() {
        let q = RelayQueue::new();
        q.enqueue(msg("m1", "pk_b")).unwrap();
        assert!(q.remove("m1"));
        assert!(!q.contains("m1"));
        assert!(!q.remove("m1")); // повторно — false
    }

    #[test]
    fn test_remove_delivered_own_only_touches_own() {
        let q = RelayQueue::new();
        assert!(q.enqueue_own(msg("m1", "pk_b")).unwrap());
        assert!(q.enqueue(msg("m2", "pk_b")).unwrap());

        // Подтверждение доставки снимает СВОЮ переписку с удержания...
        assert!(q.remove_delivered_own("m1"));
        assert!(!q.contains("m1"));
        assert_eq!(q.own_count(), 0);

        // ...но НЕ чужую ретрансляцию: её подтверждают не нам.
        assert!(!q.remove_delivered_own("m2"));
        assert!(q.contains("m2"));

        // Повтор и незнакомый id — безопасный false, без паники.
        assert!(!q.remove_delivered_own("m1"));
        assert!(!q.remove_delivered_own("unknown"));

        // Счётчик для журнала: считает только реальные снятия «своих».
        assert_eq!(q.delivered_removed(), 1);
    }

    #[test]
    fn own_message_id_snapshot_is_sorted_and_never_exposes_foreign_entries() {
        let q = RelayQueue::new();
        assert!(q.enqueue_own(msg("z", "pk_b")).unwrap());
        assert!(q.enqueue_own(msg("a", "pk_b")).unwrap());
        assert!(q.enqueue(msg("foreign", "pk_b")).unwrap());
        assert_eq!(q.own_message_ids(), vec!["a".to_string(), "z".to_string()]);
        assert!(q.remove_delivered_own("a"));
        assert_eq!(q.own_message_ids(), vec!["z".to_string()]);
    }

    #[test]
    fn test_remove_for_recipient() {
        let q = RelayQueue::new();
        q.enqueue(msg("m1", "pk_b")).unwrap();
        q.enqueue(msg("m2", "pk_b")).unwrap();
        q.enqueue(msg("m3", "pk_c")).unwrap();

        let removed = q.remove_for_recipient("pk_b");
        assert_eq!(removed, 2);
        assert_eq!(q.count_for("pk_b"), 0);
        assert_eq!(q.count_for("pk_c"), 1);
    }

    #[test]
    fn test_cleanup_expired() {
        let q = RelayQueue::new();
        // Короткий TTL — почти сразу истекает
        let soon = RelayMessage::with_ttl(
            "m1".into(), "pk_b".into(), "pk_o".into(), "c".into(), vec![1], Duration::from_millis(1),
        );
        q.enqueue(soon).unwrap();
        q.enqueue(msg("m2", "pk_b")).unwrap(); // TTL по умолчанию — свежее
        assert_eq!(q.total_count(), 2);

        std::thread::sleep(Duration::from_millis(20));
        let removed = q.cleanup_expired();
        assert_eq!(removed, 1);
        assert_eq!(q.total_count(), 1);
        assert!(q.contains("m2"));
        assert!(!q.contains("m1"));
    }

    // ── Лимиты ──────────────────────────────────────────────────────

    #[test]
    fn test_per_recipient_limit() {
        let q = RelayQueue::with_limits(2, 100);
        q.enqueue(msg("m1", "pk_b")).unwrap();
        q.enqueue(msg("m2", "pk_b")).unwrap();
        // Третье для того же получателя — превышение per-recipient
        let res = q.enqueue(msg("m3", "pk_b"));
        assert_eq!(res, Err(RelayQueueError::RecipientQueueFull { max: 2 }));
        // Другой получатель — нормально
        assert!(q.enqueue(msg("m4", "pk_c")).unwrap());
    }

    #[test]
    fn test_global_limit() {
        let q = RelayQueue::with_limits(100, 2);
        q.enqueue(msg("m1", "pk_b")).unwrap();
        q.enqueue(msg("m2", "pk_c")).unwrap();
        // Третье — общий лимит
        let res = q.enqueue(msg("m3", "pk_d"));
        assert_eq!(res, Err(RelayQueueError::GlobalQueueFull { max: 2 }));
    }

    #[test]
    fn dropped_full_counters_are_cumulative_facts_for_diagnostics() {
        // Чужие: каждый отказ по лимиту получателя — в кумулятивный счётчик,
        // а не только в строку logcat (диаг 2026-12-26, п. B).
        let q = RelayQueue::with_limits(1, 100);
        q.enqueue(msg("m1", "pk_b")).unwrap();
        assert!(q.enqueue(msg("m2", "pk_b")).is_err());
        assert!(q.enqueue(msg("m3", "pk_b")).is_err());
        assert_eq!(q.dropped_full_foreign(), 2);
        assert_eq!(q.dropped_full_own(), 0);
        assert_eq!(q.stats().dropped_full_foreign, 2);
        assert_eq!(q.stats().dropped_full_own, 0);

        // Свои: нулевой резерв — честный Err, и он тоже посчитан.
        let q = RelayQueue::with_all_limits(10, 10, 10, 0);
        assert!(q.enqueue_own(own_msg("o1", "pk_b")).is_err());
        assert_eq!(q.dropped_full_own(), 1);
        assert_eq!(q.dropped_full_foreign(), 0);
        assert_eq!(q.stats().dropped_full_own, 1);
    }

    #[test]
    fn own_drops_split_personal_and_wake() {
        // Разбивка отказов своих по классам (диаг 2026-12-26, п. F): потерянное
        // личное и потерянное пробуждение — разные беды, видны по отдельности.
        let q = RelayQueue::with_all_limits(10, 10, 10, 0);
        assert!(q.enqueue_own(own_msg("o1", "pk_b")).is_err());
        assert!(q.enqueue_own(msg("push1-w1", "pk_b")).is_err());
        assert_eq!(q.dropped_full_own(), 2);
        assert_eq!(q.dropped_personal(), 1);
        assert_eq!(q.dropped_wake(), 1);
    }

    #[test]
    fn recipients_at_limit_counts_only_saturated() {
        let q = RelayQueue::with_all_limits(2, 100, 2, 100);
        q.enqueue(msg("f1", "pk_b")).unwrap();
        q.enqueue(msg("f2", "pk_b")).unwrap();
        q.enqueue_own(own_msg("o1", "pk_c")).unwrap();
        q.enqueue_own(own_msg("o2", "pk_c")).unwrap();
        q.enqueue_own(own_msg("o3", "pk_d")).unwrap();
        assert_eq!(q.recipients_at_limit(), (1, 1));
    }

    #[test]
    fn test_enqueue_first_frees_only_expired() {
        // Глобальный лимит занят не-истёкшими: место НЕ освобождаем (чужое
        // недоставленное сообщение не вытесняем), отдаём Err.
        let q = RelayQueue::with_limits(100, 2);
        q.enqueue(msg("m1", "pk_b")).unwrap();
        q.enqueue(msg("m2", "pk_c")).unwrap();
        let res = q.enqueue_first(msg("m3", "pk_d"));
        assert_eq!(res, Err(RelayQueueError::GlobalQueueFull { max: 2 }));
        assert_eq!(q.total_count(), 2);
        assert!(q.contains("m1") && q.contains("m2"));

        // Среди занявших место есть просроченная: её и убираем под восстановление.
        let q = RelayQueue::with_limits(100, 2);
        q.enqueue(expired_msg("old", "pk_b")).unwrap();
        q.enqueue(msg("m2", "pk_c")).unwrap();
        assert!(q.enqueue_first(msg("m3", "pk_d")).unwrap());
        assert_eq!(q.total_count(), 2);
        assert!(!q.contains("old"), "просроченную убрали");
        assert!(q.contains("m3"), "восстановленное в очереди");
    }

    #[test]
    fn test_enqueue_first_keeps_per_recipient_strict() {
        let q = RelayQueue::with_limits(1, 10);
        q.enqueue(msg("m1", "pk_b")).unwrap();
        // Переполнение у ОДНОГО получателя не выдавливает его сообщения...
        let res = q.enqueue_first(msg("m2", "pk_b"));
        assert_eq!(res, Err(RelayQueueError::RecipientQueueFull { max: 1 }));
        assert!(q.contains("m1"));
        // ...и не мешает восстановить сообщения ДРУГОГО получателя
        // (прежний break в ядре обрывал восстановление на этом месте).
        assert!(q.enqueue_first(msg("m3", "pk_c")).unwrap());
        assert_eq!(q.total_count(), 2);
    }

    #[test]
    fn test_restore_foreign_bulk_matches_sequential_enqueue_first() {
        // Массовое восстановление обязано повторять поштучный enqueue_first
        // 1-в-1 (2026-12-27): дедупликация, строгий лимит на получателя,
        // общий лимит освобождает только просроченное, счётчик отказов.
        fn seeded() -> RelayQueue {
            let q = RelayQueue::with_limits(1, 3);
            q.enqueue(expired_msg("old", "pk_b")).unwrap();
            q.enqueue(msg("m1", "pk_c")).unwrap();
            q.enqueue(msg("m2", "pk_e")).unwrap();
            q.enqueue_own(own_msg("own1", "pk_z")).unwrap();
            q
        }
        fn batch() -> Vec<RelayMessage> {
            vec![
                msg("x1", "pk_b"), // получатель полон (old ещё не освобождена)
                msg("x2", "pk_d"), // общий полон -> освобождается просроченная old
                msg("x3", "pk_f"), // общий снова полон, освобождать некого
                msg("m1", "pk_c"), // дубль по ID
                msg("x2", "pk_d"), // дубль по ID внутри партии
            ]
        }

        let sequential = seeded();
        let (mut restored, mut recipient_full, mut queue_full) = (0, 0, 0);
        for record in batch() {
            match sequential.enqueue_first(record) {
                Ok(true) => restored += 1,
                Ok(false) => {}
                Err(RelayQueueError::RecipientQueueFull { .. }) => recipient_full += 1,
                Err(RelayQueueError::GlobalQueueFull { .. }) => queue_full += 1,
                Err(RelayQueueError::OwnQueueFull { .. }) => panic!("чужое не должно упереться в свой запас"),
            }
        }

        let bulk_queue = seeded();
        let outcome = bulk_queue.restore_foreign_bulk(batch());

        assert_eq!(outcome.restored, restored);
        assert_eq!(outcome.recipient_full, recipient_full);
        assert_eq!(outcome.queue_full, queue_full);
        assert_eq!(outcome, BulkRestoreOutcome { restored: 1, recipient_full: 1, queue_full: 1 });
        assert_eq!(bulk_queue.dropped_full_foreign(), sequential.dropped_full_foreign());
        assert_eq!(bulk_queue.dropped_full_foreign(), 2);
        for id in ["m1", "m2", "x2", "own1"] {
            assert_eq!(bulk_queue.contains(id), sequential.contains(id), "расхождение по {id}");
            assert!(bulk_queue.contains(id));
        }
        for id in ["old", "x1", "x3"] {
            assert!(!bulk_queue.contains(id), "{id} не должен лежать в очереди");
        }
        assert_eq!(bulk_queue.total_count(), sequential.total_count());
    }

    // ── Хопы ────────────────────────────────────────────────────────

    #[test]
    fn test_next_hop_increments() {
        let m = msg("m1", "pk_b");
        assert_eq!(m.hop_count, 0);
        let m1 = m.next_hop().unwrap();
        assert_eq!(m1.hop_count, 1);
    }

    #[test]
    fn test_enqueue_rejects_hops_exceeded() {
        let mut m = msg("m1", "pk_b");
        m.hop_count = MAX_HOPS;
        // hop исчерпан — enqueue не добавляет (Ok(false)), next_hop — None
        assert_eq!(m.next_hop(), None);
        let q = RelayQueue::new();
        let added = q.enqueue(m).unwrap();
        assert!(!added);
        assert_eq!(q.total_count(), 0);
    }

    // ── Несколько получателей ───────────────────────────────────────

    #[test]
    fn test_multiple_recipients_independent() {
        let q = RelayQueue::new();
        for i in 1..=3 {
            q.enqueue(msg(&format!("a{i}"), "pk_a")).unwrap();
        }
        for i in 1..=2 {
            q.enqueue(msg(&format!("b{i}"), "pk_b")).unwrap();
        }
        assert_eq!(q.total_count(), 5);
        assert_eq!(q.recipient_count(), 2);
        assert_eq!(q.count_for("pk_a"), 3);
        assert_eq!(q.count_for("pk_b"), 2);
    }

    #[test]
    fn test_relay_message_creation() {
        let m = RelayMessage::new("m1".into(), "pk_b".into(), "pk_o".into(), "c".into(), vec![1, 2, 3]);
        assert_eq!(m.msg_id, "m1");
        assert_eq!(m.recipient, "pk_b");
        assert_eq!(m.origin_sender, "pk_o");
        assert_eq!(m.chat_scope, "c");
        assert_eq!(m.e2e_payload, vec![1, 2, 3]);
        assert_eq!(m.hop_count, 0);
        assert!(!m.is_expired());
        assert!(!m.hops_exceeded());
    }

    #[test]
    fn test_default_ttl_is_7_days() {
        assert_eq!(DEFAULT_RELAY_TTL.as_secs(), 7 * 24 * 3600);
    }

    // ── Durable timestamps / M8-A ──────────────────────────────────

    /// Фиксированный timestamp: поля создаются детерминированно и переживают
    /// serialize/deserialize без изменений.
    #[test]
    fn test_durable_timestamps_round_trip() {
        let now_ms = 1_700_000_000_000i64;
        let original = RelayMessage::with_ttl_at_ms(
            now_ms,
            "m1".into(),
            "pk_b".into(),
            "pk_o".into(),
            "chat-1".into(),
            vec![1, 2, 3],
            Duration::from_secs(3600),
        );
        assert_eq!(original.created_at_ms, now_ms);
        assert_eq!(original.expires_at_ms, now_ms + 3_600_000);

        let bytes = bincode::serialize(&original).expect("serialize");
        let restored: RelayMessage = bincode::deserialize(&bytes).expect("deserialize");
        assert_eq!(restored, original);

        // Loading-конструктор принимает валидную запись.
        let loaded = RelayMessage::from_persisted(restored, now_ms + 1_000).unwrap();
        assert_eq!(loaded.created_at_ms, now_ms);
        assert_eq!(loaded.expires_at_ms, now_ms + 3_600_000);
        assert_eq!(loaded.hop_count, 0);
    }

    /// TTL НЕ продлевается после serialize/deserialize («restart»): абсолютный
    /// дедлайн сохраняется, остаток только уменьшается.
    #[test]
    fn test_ttl_not_extended_after_restart_simulation() {
        let created_ms = 1_700_000_000_000i64;
        let expires = created_ms + 60_000;
        let original = RelayMessage::with_ttl_at_ms(
            created_ms,
            "m1".into(),
            "pk_b".into(),
            "pk_o".into(),
            "c".into(),
            vec![9],
            Duration::from_secs(60),
        );
        assert_eq!(original.expires_at_ms, expires);

        // «Процесс умер», время ушло вперёд, запись восстановлена из durable store.
        let wake_ms = created_ms + 30_000;
        let bytes = bincode::serialize(&original).unwrap();
        let restored: RelayMessage = bincode::deserialize(&bytes).unwrap();
        let loaded = RelayMessage::from_persisted(restored, wake_ms).unwrap();

        assert_eq!(loaded.expires_at_ms, expires); // НЕ продлён
        assert_eq!(loaded.created_at_ms, created_ms);
        assert!(!loaded.is_expired_at(expires - 1));
        assert!(loaded.is_expired_at(expires));
        assert_eq!(loaded.remaining_ttl_secs_at(wake_ms), 30);
        assert_eq!(loaded.remaining_ttl_secs_at(expires), 0);
    }

    /// Истёкшая durable-запись отклоняется loading-конструктором, а если она
    /// всё ещё в очереди — детерминированно чистится без доставки в UI.
    #[test]
    fn test_expired_persisted_record_rejected_and_cleaned() {
        let created_ms = 1_700_000_000_000i64;
        let expired = RelayMessage::with_ttl_at_ms(
            created_ms,
            "m1".into(),
            "pk_b".into(),
            "pk_o".into(),
            "c".into(),
            vec![9],
            Duration::from_millis(100),
        );
        let now_ms = created_ms + 200;

        assert_eq!(
            RelayMessage::from_persisted(expired.clone(), now_ms),
            Err(RelayValidationError::AlreadyExpired)
        );

        let q = RelayQueue::new();
        q.enqueue(expired).unwrap();
        q.enqueue(msg("m2", "pk_b")).unwrap();
        assert_eq!(q.total_count(), 2);

        assert_eq!(q.cleanup_expired_at(now_ms), 1);
        assert!(!q.contains("m1"));
        assert!(q.contains("m2"));
    }

    /// `expires_at_ms < created_at_ms` отклоняется.
    #[test]
    fn test_invalid_timestamp_order_rejected() {
        let now_ms = 1_700_000_000_000i64;
        let mut record = RelayMessage::with_ttl_at_ms(
            now_ms,
            "m1".into(),
            "pk_b".into(),
            "pk_o".into(),
            "c".into(),
            vec![1],
            Duration::from_secs(60),
        );
        record.expires_at_ms = record.created_at_ms - 1;
        assert_eq!(
            record.validate_durable(now_ms),
            Err(RelayValidationError::ExpiresBeforeCreated)
        );
        assert!(RelayMessage::from_persisted(record, now_ms).is_err());
    }

    /// `hop_count >= MAX_HOPS` отклоняется валидацией; hop ниже лимита — ок.
    #[test]
    fn test_invalid_hop_rejected_by_validation() {
        let now_ms = 1_700_000_000_000i64;
        let mut record = RelayMessage::new_at_ms(
            now_ms,
            "m1".into(),
            "pk_b".into(),
            "pk_o".into(),
            "c".into(),
            vec![1],
        );
        record.hop_count = MAX_HOPS;
        assert_eq!(
            record.validate_durable(now_ms),
            Err(RelayValidationError::HopsExceeded)
        );

        record.hop_count = MAX_HOPS - 1;
        assert!(record.validate_durable(now_ms).is_ok());
    }

    /// `next_hop` сохраняет абсолютный дедлайн (TTL не продлевается пересылкой).
    #[test]
    fn test_next_hop_preserves_absolute_expiry() {
        let now_ms = 1_700_000_000_000i64;
        let m = RelayMessage::with_ttl_at_ms(
            now_ms,
            "m1".into(),
            "pk_b".into(),
            "pk_o".into(),
            "c".into(),
            vec![1],
            Duration::from_secs(600),
        );
        let next = m.next_hop().unwrap();
        assert_eq!(next.hop_count, 1);
        assert_eq!(next.expires_at_ms, m.expires_at_ms);
        assert_eq!(next.created_at_ms, m.created_at_ms);
    }

    /// Clock-before-epoch и граничные значения не вызывают panic.
    #[test]
    fn test_clock_before_epoch_and_saturation_no_panic() {
        // Системный helper никогда не отрицательный (до epoch → 0).
        assert!(utc_now_ms() >= 0);

        // Нулевые «часы» — безопасное создание/проверка/истечение.
        let m = RelayMessage::with_ttl_at_ms(
            0,
            "m1".into(),
            "pk_b".into(),
            "pk_o".into(),
            "c".into(),
            vec![1],
            Duration::from_secs(5),
        );
        assert_eq!(m.created_at_ms, 0);
        assert_eq!(m.expires_at_ms, 5_000);
        assert!(!m.is_expired_at(0));
        assert!(m.is_expired_at(5_000));
        assert!(RelayMessage::from_persisted(m, 0).is_ok());

        // Огромный TTL saturate в i64::MAX вместо переполнения.
        let huge = RelayMessage::with_ttl_at_ms(
            0,
            "m2".into(),
            "pk_b".into(),
            "pk_o".into(),
            "c".into(),
            vec![1],
            Duration::from_secs(u64::MAX),
        );
        assert_eq!(huge.expires_at_ms, i64::MAX);
        assert!(!huge.is_expired_at(i64::MAX - 1));
    }

    /// Пустые/oversized метаданные и payload отклоняются; границы — принимаются.
    #[test]
    fn test_validation_rejects_empty_and_oversized_fields() {
        let now_ms = 1_700_000_000_000i64;
        let base = RelayMessage::new_at_ms(
            now_ms,
            "m1".into(),
            "pk_b".into(),
            "pk_o".into(),
            "c".into(),
            vec![1],
        );

        let mut r = base.clone();
        r.msg_id = String::new();
        assert_eq!(r.validate_durable(now_ms), Err(RelayValidationError::EmptyMessageId));

        let mut r = base.clone();
        r.msg_id = "x".repeat(MAX_MESSAGE_ID_BYTES + 1);
        assert_eq!(
            r.validate_durable(now_ms),
            Err(RelayValidationError::MessageIdTooLong {
                max: MAX_MESSAGE_ID_BYTES
            })
        );

        let mut r = base.clone();
        r.recipient = String::new();
        assert_eq!(r.validate_durable(now_ms), Err(RelayValidationError::EmptyRecipient));

        let mut r = base.clone();
        r.recipient = "y".repeat(MAX_NODE_ID_BYTES + 1);
        assert_eq!(
            r.validate_durable(now_ms),
            Err(RelayValidationError::RecipientTooLong {
                max: MAX_NODE_ID_BYTES
            })
        );

        let mut r = base.clone();
        r.origin_sender = String::new();
        assert_eq!(r.validate_durable(now_ms), Err(RelayValidationError::EmptyOrigin));

        let mut r = base.clone();
        r.origin_sender = "z".repeat(MAX_NODE_ID_BYTES + 1);
        assert_eq!(
            r.validate_durable(now_ms),
            Err(RelayValidationError::OriginTooLong {
                max: MAX_NODE_ID_BYTES
            })
        );

        let mut r = base.clone();
        r.chat_scope = String::new();
        assert_eq!(r.validate_durable(now_ms), Err(RelayValidationError::EmptyChatScope));

        let mut r = base.clone();
        r.chat_scope = "s".repeat(MAX_CHAT_SCOPE_BYTES + 1);
        assert_eq!(
            r.validate_durable(now_ms),
            Err(RelayValidationError::ChatScopeTooLong {
                max: MAX_CHAT_SCOPE_BYTES
            })
        );

        let mut r = base.clone();
        r.e2e_payload.clear();
        assert_eq!(r.validate_durable(now_ms), Err(RelayValidationError::EmptyPayload));

        let mut r = base.clone();
        r.e2e_payload = vec![7u8; MAX_MESH_RELAY_ENVELOPE_BYTES + 1];
        assert_eq!(
            r.validate_durable(now_ms),
            Err(RelayValidationError::PayloadTooLarge {
                max: MAX_MESH_RELAY_ENVELOPE_BYTES
            })
        );

        // Точно на границах запись принимается.
        let mut r = base;
        r.msg_id = "x".repeat(MAX_MESSAGE_ID_BYTES);
        r.e2e_payload = vec![7u8; MAX_MESH_RELAY_ENVELOPE_BYTES];
        assert!(r.validate_durable(now_ms).is_ok());
    }

    /// Wire-разделитель `|` в метаданных отклоняется (запись не переживёт
    /// повторную отправку через `relay|...` envelope).
    #[test]
    fn test_validation_rejects_wire_delimiter_in_metadata() {
        let now_ms = 1_700_000_000_000i64;
        let mut r = RelayMessage::new_at_ms(
            now_ms,
            "m1".into(),
            "pk_b".into(),
            "pk_o".into(),
            "c".into(),
            vec![1],
        );
        r.chat_scope = "chat|1".into();
        assert_eq!(
            r.validate_durable(now_ms),
            Err(RelayValidationError::MetadataContainsDelimiter {
                field: "chat_scope"
            })
        );
    }

    /// Конвертация Duration → ms безопасна и точна для типовых значений.
    #[test]
    fn test_ttl_to_ms_conversion() {
        assert_eq!(ttl_to_ms(DEFAULT_RELAY_TTL), 7 * 24 * 3600 * 1000);
        assert_eq!(ttl_to_ms(Duration::from_millis(0)), 0);
        assert_eq!(ttl_to_ms(Duration::from_millis(1)), 1);
        assert_eq!(ttl_to_ms(Duration::MAX), i64::MAX);
    }

    /// Детерминированный cleanup на фиксированных часах.
    #[test]
    fn test_cleanup_expired_at_fixed_clock() {
        let q = RelayQueue::new();
        let created = 1_000_000i64;
        q.enqueue(RelayMessage::with_ttl_at_ms(
            created,
            "m1".into(),
            "pk_b".into(),
            "o".into(),
            "c".into(),
            vec![1],
            Duration::from_millis(500),
        ))
        .unwrap();
        q.enqueue(RelayMessage::with_ttl_at_ms(
            created,
            "m2".into(),
            "pk_b".into(),
            "o".into(),
            "c".into(),
            vec![1],
            Duration::from_secs(60),
        ))
        .unwrap();

        assert_eq!(q.cleanup_expired_at(created + 499), 0);
        assert_eq!(q.cleanup_expired_at(created + 500), 1);
        assert!(!q.contains("m1"));
        assert!(q.contains("m2"));
    }
    /// Evictions count operations; the same two IDs can be evicted many times.
    #[test]
    fn repeated_reentry_evictions_do_not_count_unique_messages() {
        let q = RelayQueue::with_all_limits(10, 10, 1, 1);
        for n in 0..100 {
            assert!(q.enqueue_own(own_msg(if n % 2 == 0 { "a" } else { "b" }, "pk_b")).unwrap());
        }
        assert_eq!(q.stats().own, 1);
        assert_eq!(q.stats().own_capacity_evictions, 99);
    }

    #[test]
    fn opaque_sealed_control_without_type_hint_must_not_be_guessed_transient() {
        assert_eq!(payload_kind(b"APUTYP1|1"), RelayPayloadKind::ServiceSignal);
        // Ciphertext hides the prefix; guessing transient would delete chat data.
        assert_eq!(message_kind("ordinary-uuid", "chat-1", b"APUSL1|opaque"),
            RelayPayloadKind::Correspondence);
    }

    /// Подсказка адреса и просьба об identity — служебные кадры, а не переписка.
    ///
    /// Отчёт владельца 2026-11-19 (CUBOT KINGKONG X): `своих=332`,
    /// `по-важности=[пробуждение 10, личное 323, прочее 54]` при полном
    /// отсутствии переписки в сессии. Адрес собеседника (`ppres-…`) уходит
    /// вместе с КАЖДЫМ исходящим, и раньше попадал в резерв переписки с его
    /// семисуточным TTL. Здесь проверяются настоящие формы ID из logcat:
    /// `ppres-eph1-…`, `ppres-frag-…`, `ppres-<uuid>` и `pidreq-…`.
    #[test]
    fn presence_hint_and_identity_request_are_short_lived_signals() {
        let sealed = b"APUSEAL1|opaque-random-ciphertext";
        for id in [
            "ppres-01234567-89ab-4cde-8123-456789abcdef",
            "ppres-eph1-01234567-89ab-4cde-8123-456789abcdef",
            "ppres-frag-957796606066241",
            "ppres-lan-seek-957796606066241",
            "ppres-udp-sig-957800085011395",
            "pidreq-pk_peer",
        ] {
            assert_eq!(
                message_kind(id, "any-chat", sealed),
                RelayPayloadKind::ServiceSignal,
                "{id} должен жить минуты, а не семь суток"
            );
        }
        // Переписка при этом остаётся перепиской: обычный ID её не теряет.
        assert_eq!(
            message_kind("ordinary-uuid", "chat-1", sealed),
            RelayPayloadKind::Correspondence
        );
    }

    /// Подсказки адреса живут в запасе служебного и не занимают резерв
    /// переписки: обычные сообщения кладутся рядом и не вытесняются ими.
    ///
    /// Запас служебного ограничен (`MAX_OWN_TRANSIENT` = 200), поэтому
    /// подсказок кладём меньше предела — проверяем именно РАЗДЕЛЬНОСТЬ
    /// резервов, а не поведение переполнения (у него свой тест).
    #[test]
    fn presence_hints_do_not_take_the_correspondence_reserve() {
        let q = RelayQueue::with_all_limits(1000, 1000, 1000, 1000);
        for n in 0..150 {
            let id = format!("ppres-eph1-{n:04}-89ab-4cde-8123-456789abcdef");
            assert!(
                q.enqueue_own(RelayMessage::new(
                    id,
                    "pk_b".into(),
                    "pk_origin".into(),
                    "any-chat".into(),
                    b"APUSEAL1|opaque".to_vec(),
                ))
                .unwrap(),
                "подсказка адреса должна приниматься в запас служебного"
            );
        }
        // Настоящая переписка рядом: она идёт в свой резерв.
        for n in 0..10 {
            assert!(q
                .enqueue_own(own_msg(&format!("chat-{n}"), "pk_b"))
                .unwrap());
        }
        assert_eq!(
            q.stats().own,
            10,
            "в резерве переписки должны быть только настоящие сообщения"
        );
        assert_eq!(
            q.stats().own_transients,
            150,
            "подсказки адреса живут в запасе служебного"
        );
    }

    #[test]
    fn sealed_ephemeral_id_is_a_short_lived_signal_not_correspondence() {
        let id = "eph1-01234567-89ab-4cde-8123-456789abcdef";
        let sealed = b"APUSEAL1|opaque-random-ciphertext";
        assert_eq!(message_kind(id, "any-chat", sealed), RelayPayloadKind::ServiceSignal);
        assert_eq!(message_kind("eph1-not-a-valid-id", "any-chat", sealed), RelayPayloadKind::Correspondence);
        let q = RelayQueue::with_all_limits(10, 10, 10, 1);
        assert!(q.enqueue_own(RelayMessage::new(id.into(), "pk_b".into(), "pk_origin".into(), "any-chat".into(), sealed.to_vec())).unwrap());
        assert!(q.enqueue_own(own_msg("own-pending", "pk_b")).unwrap());
        assert_eq!(q.stats().own_transients, 1);
        assert_eq!(q.stats().own, 1);
        assert_eq!(q.stats().own_capacity_evictions, 0);
    }


    // ─── Лестница важности (владелец 2026-11-17: «кто первый, кто потом») ───

    /// Тревога в группе (SOS) и звонок.
    fn alert_msg(msg_id: &str, recipient: &str) -> RelayMessage {
        RelayMessage::new(msg_id.into(), recipient.into(), "pk_origin".into(), "group-1".into(), vec![0xAA; 40])
    }

    /// Кусок файла: служебное, живёт в запасе служебного.
    ///
    /// ID строится по формату `FileTransferWire`: `f` + ровно 32 hex-знака
    /// передачи + вид пакета. Длину нельзя набирать руками — ошибка в один
    /// символ превращает кусок файла в обычную переписку и ломает класс.
    fn file_msg(recipient: &str) -> RelayMessage {
        RelayMessage::new_at_ms(
            utc_now_ms(),
            format!("f{}o", "0".repeat(32)),
            recipient.into(),
            "pk_origin".into(),
            "chat-1".into(),
            b"sealed file chunk".to_vec(),
        )
    }

    #[test]
    fn alert_flood_never_evicts_personal_correspondence() {
        // Свой запас получателя — 2. Личное пришло первым, тревога следом:
        // уступать обязана тревога, а личное сообщение остаётся.
        let q = RelayQueue::with_all_limits(10, 10, 2, 10);
        assert!(q.enqueue_own(own_msg("personal-1", "pk_b")).unwrap());
        assert!(q.enqueue_own(alert_msg("sos1-1", "pk_b")).unwrap());
        assert!(q.enqueue_own(alert_msg("sos1-2", "pk_b")).unwrap());
        assert_eq!(q.is_own("personal-1"), Some(true), "личное вытеснено тревогой");
        assert_eq!(q.is_own("sos1-1"), None, "самая старая тревога обязана уступить");
        assert_eq!(q.is_own("sos1-2"), Some(true));
    }

    #[test]
    fn personal_never_yields_to_a_newer_alert() {
        // Обратный порядок: тревога первой, личное — важнее, поэтому встаёт
        // на место тревоги, а не отказывается.
        let q = RelayQueue::with_all_limits(10, 10, 1, 10);
        assert!(q.enqueue_own(alert_msg("sos1-1", "pk_b")).unwrap());
        assert!(q.enqueue_own(own_msg("personal-1", "pk_b")).unwrap());
        assert_eq!(q.is_own("personal-1"), Some(true));
        assert_eq!(q.is_own("sos1-1"), None);
        assert_eq!(q.own_count(), 1);
    }

    #[test]
    fn wake_signal_is_never_evicted_by_a_file_chunk() {
        // Запас служебного занят адресом/пробуждением. Куску файла места нет —
        // и он теряется сам, а адрес собеседника остаётся.
        let q = RelayQueue::with_all_limits(10, 10, 100, 10);
        for i in 0..MAX_OWN_TRANSIENT {
            assert!(q.enqueue_own(signal_msg(&format!("udp-sig-{i}"), "pk_b")).unwrap());
        }
        assert_eq!(q.own_transient_count(), MAX_OWN_TRANSIENT);
        assert!(!q.enqueue_own(file_msg("pk_b")).unwrap());
        assert_eq!(q.own_transient_count(), MAX_OWN_TRANSIENT);
        assert_eq!(q.is_own("udp-sig-0"), Some(true), "адрес вытеснен служебным пакетом");
    }

    #[test]
    fn foreign_flood_cannot_evict_any_own_class() {
        // Чужие ограничены строго и своих не трогают ни в каком классе.
        let q = RelayQueue::with_all_limits(2, 10, 10, 10);
        assert!(q.enqueue_own(own_msg("personal-1", "pk_b")).unwrap());
        assert!(q.enqueue_own(signal_msg("udp-sig-1", "pk_b")).unwrap());
        assert!(q.enqueue_own(alert_msg("sos1-1", "pk_b")).unwrap());
        for i in 0..6 {
            let _ = q.enqueue(msg(&format!("foreign-{i}"), "pk_c"));
        }
        assert_eq!(q.is_own("personal-1"), Some(true));
        assert_eq!(q.is_own("udp-sig-1"), Some(true));
        assert_eq!(q.is_own("sos1-1"), Some(true));
    }

    #[test]
    fn counts_by_class_explain_what_waits_in_the_own_reserve() {
        let q = RelayQueue::with_all_limits(10, 10, 10, 10);
        assert!(q.enqueue_own(own_msg("personal-1", "pk_b")).unwrap());
        assert!(q.enqueue_own(signal_msg("udp-sig-1", "pk_b")).unwrap());
        assert!(q.enqueue_own(alert_msg("sos1-1", "pk_b")).unwrap());
        assert!(q.enqueue_own(file_msg("pk_b")).unwrap());
        let counts: std::collections::HashMap<_, _> = q
            .counts_by_class()
            .into_iter()
            .map(|(class, count)| (class, count))
            .collect();
        assert_eq!(counts[&traffic_priority::TrafficClass::WakeAddress], 1);
        assert_eq!(counts[&traffic_priority::TrafficClass::Personal], 1);
        assert_eq!(counts[&traffic_priority::TrafficClass::Alert], 1);
        assert_eq!(counts[&traffic_priority::TrafficClass::GroupOther], 1);
        assert_eq!(counts[&traffic_priority::TrafficClass::Foreign], 0);
    }


    #[test]
    fn own_page_never_spends_its_window_on_foreign_entries() {
        // Чужих — сотни, своих — три. Окно из 2 записей обязано состоять
        // только из своих: иначе своё вытесняется из окна чужим потоком.
        let q = RelayQueue::with_all_limits(500, 10_000, 100, 1_000);
        for i in 0..300 {
            assert!(q.enqueue(msg(&format!("foreign-{i}"), "pk_far")).unwrap());
        }
        assert!(q.enqueue_own(own_msg("personal-1", "pk_b")).unwrap());
        assert!(q.enqueue_own(signal_msg("udp-sig-1", "pk_b")).unwrap());
        assert!(q.enqueue_own(alert_msg("sos1-1", "pk_b")).unwrap());

        let (page, next) = q.own_pending_page(0, 2);
        assert_eq!(page.len(), 2, "все места окна — свои");
        assert!(page.iter().all(|message| !message.msg_id.starts_with("foreign-")));
        // Первым идёт самое важное: личное (владелец 2026-12-23: «личные
        // чаты … как самые главные»), потом пробуждение, тревога — последней.
        assert_eq!(page[0].msg_id, "personal-1");
        assert_eq!(page[1].msg_id, "udp-sig-1");

        let (rest, _) = q.own_pending_page(next, 2);
        assert_eq!(rest.len(), 1, "осталась тревога");
        assert_eq!(rest[0].msg_id, "sos1-1");
    }

    /// Свежие свои идут вперёд внутри класса: «ок» и «мои видишь?» должны
    /// уходить первой же публикацией, а не вставать за дневным хвостом.
    /// (владелец 2026-12-23: личное — «как самые главные», задача про то, что
    /// новые сообщения висят часами).
    #[test]
    fn own_page_puts_fresh_own_messages_first_within_the_class() {
        let q = RelayQueue::with_all_limits(500, 10_000, 100, 1_000);
        let now = utc_now_ms();
        for (id, age_ms) in [("old-1", 3_600_000i64), ("mid-1", 60_000), ("fresh-1", 0)] {
            assert!(q
                .enqueue_own(RelayMessage::new_at_ms(
                    now - age_ms,
                    id.into(),
                    "pk_b".into(),
                    "pk_origin".into(),
                    "chat-1".into(),
                    vec![0xAA; 50],
                ))
                .unwrap());
        }
        let (page, _) = q.own_pending_page(0, 3);
        let order: Vec<&str> = page.iter().map(|m| m.msg_id.as_str()).collect();
        assert_eq!(
            order,
            vec!["fresh-1", "mid-1", "old-1"],
            "внутри класса свежие свои первыми"
        );
    }

    /// Класс записи доступен публикатору: личное и тревога — QoS1, остальной
    /// поток — QoS0.
    #[test]
    fn class_of_message_answers_for_own_records() {
        let q = RelayQueue::with_all_limits(500, 10_000, 100, 1_000);
        assert!(q.enqueue_own(own_msg("personal-1", "pk_b")).unwrap());
        assert!(q.enqueue_own(signal_msg("udp-sig-1", "pk_b")).unwrap());
        assert!(q.enqueue_own(alert_msg("sos1-1", "pk_b")).unwrap());
        assert_eq!(
            q.class_of_message("personal-1"),
            Some(traffic_priority::TrafficClass::Personal)
        );
        assert_eq!(
            q.class_of_message("udp-sig-1"),
            Some(traffic_priority::TrafficClass::WakeAddress)
        );
        assert_eq!(
            q.class_of_message("sos1-1"),
            Some(traffic_priority::TrafficClass::Alert)
        );
        assert_eq!(q.class_of_message("missing"), None);
    }

    /// Владелец 2026-11-18: «может есть ненужные повторы, которые должны
    /// удаляться, если появился такой же сигнал?» Адрес побудки уходит отдельным
    /// сообщением с новым ID при каждом объявлении, поэтому раньше копился: в
    /// отчёте 536 стояло «своё ждёт получателя=317» при трёх отправленных
    /// сообщениях. Теперь новая копия снимает старую, и на собеседника остаётся
    /// ровно одна запись.
    #[test]
    fn a_repeated_sleep_address_replaces_the_previous_copy() {
        let queue = RelayQueue::new();
        assert!(queue
            .enqueue_own(msg("push1-aaa", "pk_peer"))
            .unwrap());
        assert!(queue
            .enqueue_own(msg("push1-bbb", "pk_peer"))
            .unwrap());
        assert!(queue
            .enqueue_own(msg("push1-ccc", "pk_peer"))
            .unwrap());
        let stats = queue.stats();
        assert_eq!(stats.own, 1, "должна остаться одна запись на собеседника");
        assert_eq!(queue.own_coalesced(), 2, "две старые копии сняты склейкой");

        let left = queue.for_recipient("pk_peer");
        assert_eq!(left.len(), 1);
        assert_eq!(left[0].msg_id, "push1-ccc", "важна последняя копия");

        // Другой собеседник — своя запись: склейка через получателей не ходит.
        assert!(queue
            .enqueue_own(msg("push1-ddd", "pk_other"))
            .unwrap());
        assert_eq!(queue.stats().own, 2);
        assert_eq!(queue.own_coalesced(), 2);
    }

    /// Побайтовый повтор того же служебного кадра не занимает новый слот и не
    /// считается заменой: заменять нечего.
    #[test]
    fn an_identical_service_frame_repeat_is_still_a_duplicate() {
        let queue = RelayQueue::new();
        let frame = signal_msg("udp-sig-77", "pk_peer");
        assert!(queue.enqueue_own(frame.clone()).unwrap());
        assert!(!queue.enqueue_own(frame).unwrap());
        assert_eq!(queue.own_transient_count(), 1);
    }

    /// Переписка склейке не подлежит: два письма одному человеку — два письма.
    #[test]
    fn ordinary_correspondence_is_never_coalesced() {
        let queue = RelayQueue::new();
        assert!(queue.enqueue_own(msg("11111111-1111-1111-1111-111111111111", "pk_peer")).unwrap());
        assert!(queue.enqueue_own(msg("22222222-2222-2222-2222-222222222222", "pk_peer")).unwrap());
        assert_eq!(queue.stats().own, 2);
        assert_eq!(queue.own_coalesced(), 0);
    }

}
