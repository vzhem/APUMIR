//! # Relay Store — durable-хранилище relay custody (M8-B)
//!
//! Долговременное (SQLite) хранилище для **чужих** relay-сообщений и tombstone-ов.
//! Это та граница, которая делает mesh store-and-forward переживающим process
//! death / reboot / app update: RAM-очередь [`crate::network::relay_queue::RelayQueue`]
//! остаётся быстрой рабочей копией, а [`RelayStore`] — источником истины, который
//! восстанавливается при старте (M8-D).
//!
//! ## Архитектурные принципы (обязательные)
//!
//! - **Отдельная миграция** (`MIGRATION_RELAY_V1`): своя версия схемы, не смешивается
//!   с основной `Database` (пользовательские чаты/контакты). Relay custody — отдельная
//!   ответственность и может эволюционировать независимо.
//! - **Только sync-API.** `rusqlite::Connection` обёрнут в `Mutex` и НИКОГДА не
//!   удерживается через `.await`: все методы блокирующие, вызываются либо из
//!   sync-контекста, либо через `spawn_blocking` (см. integration в engine).
//! - **Атомарность.** Запись custody, удаление+ tombstone — в транзакциях.
//! - **Bounded load + expiry.** Загрузка при старте ограничена `limit` и возвращает
//!   только не-истёкшие записи; истёкшие/битые удаляются БЕЗ доставки в UI.
//! - **Только recipient-ciphertext.** `e2e_payload` хранится как непрозрачный BLOB.
//!   Relay-узел его не читает. M7-acceptance ещё не завершён, поэтому никакой
//!   plaintext сюда попадать не должен (см. security-оговорку в `relay_queue.rs`).
//!
//! SQL-семантика проверена прототипом `.arena/m8b/test_relay_store_sql.py`
//! (sqlite3 == движок `rusqlite bundled`). Compile/runtime — отдельный Windows gate.
//!
//! **M8-C slice 2 (schema v2):** ниже добавлены `MIGRATION_RELAY_V2` (таблицы
//! `relay_records_enc` + `relay_quarantine`) и encrypted API (`*_encrypted`):
//! чувствительная часть записи хранится одним AEAD-конвертом
//! [`crate::storage::relay_at_rest`], нечитаемые/подменённые записи атомарно
//! уходят в карантин. V1-путь сохранён без изменений; SQL v2 проверен
//! `.arena/m8c2/verify_v2_sql.py` (24/24). Подключение encrypted-пути в engine
//! произойдёт вместе с Android Keystore-мостом (следующий slice).

use std::path::Path;
use std::sync::{Arc, Mutex, atomic::{AtomicU64, Ordering}};

use rusqlite::{params, Connection, OptionalExtension, Result as SqlResult, Transaction};
use serde::{Deserialize, Serialize};

use crate::network::relay_queue::{RelayMessage, RelayValidationError};
use crate::storage::relay_at_rest::{
    build_record_aad, decrypt_record, encrypt_record, AtRestError, RelayAtRestKeySource,
};

// ═══════════════════════════════════════════════════════════════════
// MIGRATION
// ═══════════════════════════════════════════════════════════════════

/// Отдельная durable-миграция relay custody (M8-B). Независима от основной
/// `Database`-миграции и имеет собственную таблицу версии схемы.
pub const MIGRATION_RELAY_V1: &str = "
-- Релейные сообщения (чужие), единица durable custody
CREATE TABLE IF NOT EXISTS relay_messages (
    msg_id        TEXT PRIMARY KEY,
    recipient     TEXT NOT NULL,
    origin_sender TEXT NOT NULL,
    chat_scope    TEXT NOT NULL,
    e2e_payload   BLOB NOT NULL,
    created_at_ms INTEGER NOT NULL,
    expires_at_ms INTEGER NOT NULL,
    hop_count     INTEGER NOT NULL
);

-- Индекс получателя: быстрая выдача «всё для B» и per-recipient подсчёт
CREATE INDEX IF NOT EXISTS idx_relay_messages_recipient
    ON relay_messages(recipient);

-- Индекс абсолютного истечения: bounded startup load и purge по expiry
CREATE INDEX IF NOT EXISTS idx_relay_messages_expires
    ON relay_messages(expires_at_ms);

-- Tombstones: доставленные/удалённые msg_id, чтобы не принять их повторно
-- после restart (durable-аналог RAM seen-tombstones)
CREATE TABLE IF NOT EXISTS relay_tombstones (
    msg_id        TEXT PRIMARY KEY,
    removed_at_ms INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_relay_tombstones_removed
    ON relay_tombstones(removed_at_ms);

-- Версия relay-схемы
CREATE TABLE IF NOT EXISTS relay_schema_version (
    version INTEGER PRIMARY KEY
);

INSERT OR IGNORE INTO relay_schema_version (version) VALUES (1);
";

// ═══════════════════════════════════════════════════════════════════
// SQL (точная семантика проверена sqlite3-прототипом)
// ═══════════════════════════════════════════════════════════════════

const SQL_STORE: &str = "
INSERT OR IGNORE INTO relay_messages
    (msg_id, recipient, origin_sender, chat_scope, e2e_payload,
     created_at_ms, expires_at_ms, hop_count)
VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
";

const SQL_LOAD_UNEXPIRED: &str = "
SELECT msg_id, recipient, origin_sender, chat_scope, e2e_payload,
       created_at_ms, expires_at_ms, hop_count
FROM relay_messages
WHERE expires_at_ms > ?1
ORDER BY expires_at_ms ASC, msg_id ASC
LIMIT ?2
";

const SQL_LOAD_FOR_RECIPIENT: &str = "
SELECT msg_id, recipient, origin_sender, chat_scope, e2e_payload,
       created_at_ms, expires_at_ms, hop_count
FROM relay_messages
WHERE recipient = ?1 AND expires_at_ms > ?2
ORDER BY expires_at_ms ASC, msg_id ASC
LIMIT ?3
";

const SQL_REMOVE: &str = "DELETE FROM relay_messages WHERE msg_id = ?1";
const SQL_REMOVE_FOR_RECIPIENT: &str = "DELETE FROM relay_messages WHERE recipient = ?1";
const SQL_PURGE_EXPIRED: &str = "DELETE FROM relay_messages WHERE expires_at_ms <= ?1";
const SQL_COUNT: &str = "SELECT COUNT(*) FROM relay_messages";
const SQL_COUNT_FOR: &str = "SELECT COUNT(*) FROM relay_messages WHERE recipient = ?1";
const SQL_CONTAINS: &str = "SELECT COUNT(*) FROM relay_messages WHERE msg_id = ?1";

const SQL_TOMBSTONE_ADD: &str = "
INSERT OR IGNORE INTO relay_tombstones (msg_id, removed_at_ms)
VALUES (?1, ?2)
";
const SQL_TOMBSTONE_HAS: &str = "SELECT COUNT(*) FROM relay_tombstones WHERE msg_id = ?1";
const SQL_TOMBSTONE_COUNT: &str = "SELECT COUNT(*) FROM relay_tombstones";
const SQL_TOMBSTONE_IDS: &str = "
SELECT msg_id FROM relay_tombstones
ORDER BY removed_at_ms DESC
LIMIT ?1
";
const SQL_TOMBSTONE_PRUNE: &str = "
DELETE FROM relay_tombstones WHERE msg_id IN (
    SELECT msg_id FROM relay_tombstones WHERE removed_at_ms <= ?1
    ORDER BY removed_at_ms LIMIT ?2
)
";

// ═══════════════════════════════════════════════════════════════════
// M8-C slice 2: encrypted-at-rest records (schema v2) + quarantine
// ═══════════════════════════════════════════════════════════════════
//
// V2 добавляет `relay_records_enc`: чувствительная часть записи (origin,
// chat_scope, e2e_payload, created_at_ms, hop_count) сериализуется (bincode)
// и зашифровывается одним AEAD-конвертом `relay_at_rest` в колонке `envelope`.
// Открытыми остаются только `msg_id` (PK/дедуп), `recipient` и `expires_at_ms`
// (нужны для индексов/purge и входят в AAD — подмена ломает расшифровку).
// Абсолютный expiry открыт намеренно: он и так виден в wire как ttl_secs.
//
// Миграция данных V1→V2 НЕ нужна: схема V1 никогда не выходила на устройства
// (Android compile gate для M8-B/D ни разу не запускался — нет ни одного .so
// с этим кодом). Если бы V1 когда-либо была выпущена, потребовалась бы
// отдельная миграция «прочитать V1 → зашифровать → записать V2».
//
// Зашифрованный путь — отдельные *_encrypted-методы: существующее поведение
// V1 (и вся проводка engine из M8-B/D) не меняется, пока Android Keystore-мост
// не появится (отдельный slice). Tombstones — общие для V1 и V2.

/// Вторая durable-миграция relay custody (M8-C): encrypted records + quarantine.
pub const MIGRATION_RELAY_V2: &str = "
-- Зашифрованные relay-записи: envelope = AEAD(сериализованная чувствительная часть)
CREATE TABLE IF NOT EXISTS relay_records_enc (
    msg_id        TEXT PRIMARY KEY,
    recipient     TEXT NOT NULL,
    expires_at_ms INTEGER NOT NULL,
    envelope      BLOB NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_relay_records_enc_recipient
    ON relay_records_enc(recipient);

CREATE INDEX IF NOT EXISTS idx_relay_records_enc_expires
    ON relay_records_enc(expires_at_ms);

-- Карантин: записи, которые нельзя расшифровать/проверить (неизвестная версия
-- или ключ, битые байты, невалидная запись). НЕ загружаются, НЕ показываются
-- в UI, но сохраняются для честной диагностики до истечения срока.
CREATE TABLE IF NOT EXISTS relay_quarantine (
    msg_id        TEXT PRIMARY KEY,
    recipient     TEXT NOT NULL,
    expires_at_ms INTEGER NOT NULL,
    envelope      BLOB NOT NULL,
    reason        TEXT NOT NULL,
    failed_at_ms  INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_relay_quarantine_expires
    ON relay_quarantine(expires_at_ms);

INSERT OR IGNORE INTO relay_schema_version (version) VALUES (2);
";

const SQL_STORE_ENC: &str = "
INSERT OR IGNORE INTO relay_records_enc
    (msg_id, recipient, expires_at_ms, envelope)
VALUES (?1, ?2, ?3, ?4)
";

const SQL_REFRESH_ENC: &str = "
INSERT OR REPLACE INTO relay_records_enc
    (msg_id, recipient, expires_at_ms, envelope)
VALUES (?1, ?2, ?3, ?4)
";

const SQL_LOAD_UNEXPIRED_ENC: &str = "
SELECT msg_id, recipient, expires_at_ms, envelope
FROM relay_records_enc
WHERE expires_at_ms > ?1
ORDER BY expires_at_ms ASC, msg_id ASC
LIMIT ?2
";

const SQL_LOAD_FOR_RECIPIENT_ENC: &str = "
SELECT msg_id, recipient, expires_at_ms, envelope
FROM relay_records_enc
WHERE recipient = ?1 AND expires_at_ms > ?2
ORDER BY expires_at_ms ASC, msg_id ASC
LIMIT ?3
";

const SQL_REMOVE_ENC: &str = "DELETE FROM relay_records_enc WHERE msg_id = ?1";
const SQL_REMOVE_FOR_RECIPIENT_ENC: &str =
    "DELETE FROM relay_records_enc WHERE recipient = ?1";
const SQL_PURGE_EXPIRED_ENC: &str =
    "DELETE FROM relay_records_enc WHERE expires_at_ms <= ?1";
const SQL_COUNT_ENC: &str = "SELECT COUNT(*) FROM relay_records_enc";

/// Отдельный бюджет разового VACUUM-преобразования legacy-хранилища
/// (`auto_vacuum != INCREMENTAL`). Общий пятисекундный бюджет обрывает такое
/// VACUUM на телефоне, где файл давно копил переиспользуемые страницы, и
/// хранилище навсегда остаётся в обычном режиме (2026-10-15: файл 1.15 ГБ,
/// 954 МБ переиспользуемых, ни одного уплотнения). Останавливает его не время,
/// а смена поколения обслуживания: остановка ядра остаётся быстрой.
const COMPACTION_BUDGET_SECS: u64 = 120;

/// Сколько страниц двигать за ОДИН проход в incremental-режиме
/// (`auto_vacuum=INCREMENTAL`).
///
/// 1024 страницы ≈ 4 МиБ при `page_size=4096` — это укладывается в общий
/// пятисекундный бюджет обслуживания даже на слабом телефоне. Отчёт CUBOT
/// KINGKONG 9 (2026-11-23, 3 ч 23 мин): `db_bytes=143.8 МБ` при
/// `freelist_count=27 724` и `auto_vacuum=2`, то есть 113 МБ свободных страниц,
/// которые не возвращались никогда. Причина: большой шаг
/// `incremental_vacuum(16384)` не успевал за 5 секунд, обрывался
/// `progress_handler`, и SQLite откатывал перенос страниц — каждые 5 минут
/// работа заново и ноль освобождённого места. Малый шаг делает прогресс
/// монотонным: 27 724 страницы разбираются примерно за 27 проходов (~2.5 часа
/// работы в фоне), а не за «никогда».
const INCREMENTAL_VACUUM_STEP_PAGES: i64 = 1024;

/// Сколько страниц вернуть за проход: не больше свободных и не больше потолка.
#[must_use]
fn incremental_vacuum_step_pages(free_pages: i64) -> i64 {
    free_pages.clamp(0, INCREMENTAL_VACUUM_STEP_PAGES)
}

/// Сколько переиспользуемых байт делает разовое уплотнение обычного
/// (`auto_vacuum=0`) файла осмысленным. 8 МиБ — это уже видимая глазу доля
/// телефона; ждать 64 МиБ значило ждать вечно на базе в 25 МБ.
const LEGACY_RECLAIM_MIN_BYTES: u64 = 8 * 1024 * 1024;

/// Переместить строку в карантин (в той же транзакции выполняется DELETE из
/// основной таблицы). `reason` — короткий стабильный код, не пользовательские
/// данные. `INSERT OR REPLACE`: повторный quarantine того же msg_id просто
/// освежает запись.
const SQL_QUARANTINE_MOVE: &str = "
INSERT OR REPLACE INTO relay_quarantine
    (msg_id, recipient, expires_at_ms, envelope, reason, failed_at_ms)
SELECT msg_id, recipient, expires_at_ms, envelope, ?2, ?3
FROM relay_records_enc
WHERE msg_id = ?1
";

const SQL_QUARANTINE_COUNT: &str = "SELECT COUNT(*) FROM relay_quarantine";
const SQL_QUARANTINE_PURGE_EXPIRED: &str =
    "DELETE FROM relay_quarantine WHERE expires_at_ms <= ?1";
const SQL_QUARANTINE_LIST: &str = "
SELECT msg_id, reason, failed_at_ms
FROM relay_quarantine
ORDER BY failed_at_ms DESC
LIMIT ?1
";

// ═══════════════════════════════════════════════════════════════════
// ОШИБКИ
// ═══════════════════════════════════════════════════════════════════

#[derive(Debug, thiserror::Error)]
pub enum RelayStoreError {
    #[error("RelayStore SQLite: {0}")]
    Sql(#[from] rusqlite::Error),

    #[error("RelayStore запись отклонена валидацией: {0}")]
    Validation(#[from] RelayValidationError),

    #[error("RelayStore at-rest: {0}")]
    AtRest(#[from] AtRestError),

    #[error("RelayStore record encode/decode: {0}")]
    Encode(#[from] bincode::Error),

    #[error("relay foreign durable budget exhausted")]
    Capacity,

}

// ═══════════════════════════════════════════════════════════════════
// RELAY STORE
// ═══════════════════════════════════════════════════════════════════

/// Durable-хранилище relay custody. Sync-only, потокобезопасно (`Mutex`).
///
/// НЕ держать этот объект через `.await`; в async-контексте вызывать через
/// `spawn_blocking` или из выделенного sync-потока.
pub struct RelayStore {
    conn: Mutex<Connection>,
    interrupt: rusqlite::InterruptHandle,
    maintenance_epoch: Arc<AtomicU64>,
}

impl RelayStore {
    /// Открыть хранилище по пути (создаёт файл и применяет миграцию).
    pub fn open<P: AsRef<Path>>(path: P) -> Result<Self, RelayStoreError> {
        let conn = Connection::open(path)?;
        let interrupt = conn.get_interrupt_handle();
        let store = Self {
            conn: Mutex::new(conn), interrupt, maintenance_epoch: Arc::new(AtomicU64::new(0)),
        };
        store.migrate()?;
        Ok(store)
    }

    /// Открыть в памяти (для тестов).
    pub fn open_in_memory() -> Result<Self, RelayStoreError> {
        let conn = Connection::open_in_memory()?;
        let interrupt = conn.get_interrupt_handle();
        let store = Self {
            conn: Mutex::new(conn), interrupt, maintenance_epoch: Arc::new(AtomicU64::new(0)),
        };
        store.migrate()?;
        Ok(store)
    }

    fn migrate(&self) -> SqlResult<()> {
        let conn = self.conn.lock().unwrap();
        conn.busy_timeout(std::time::Duration::from_secs(5))?;
        let empty: i64 = conn.query_row("SELECT COUNT(*) FROM sqlite_master WHERE type='table'", [], |r| r.get(0))?;
        if empty == 0 { conn.execute_batch("PRAGMA auto_vacuum=INCREMENTAL;")?; }
        conn.execute_batch("PRAGMA journal_mode=WAL; PRAGMA journal_size_limit=8388608;")?;
        conn.execute_batch("PRAGMA foreign_keys=ON;")?;
        conn.execute_batch(MIGRATION_RELAY_V1)?;
        // M8-C: encrypted records + quarantine (таблицы V2; создание пустых
        // таблиц не меняет поведение V1-пути и безопасно при повторе).
        conn.execute_batch(MIGRATION_RELAY_V2)?;
        conn.execute_batch("CREATE TABLE IF NOT EXISTS relay_maintenance (id INTEGER PRIMARY KEY CHECK(id=1), last_compact_ms INTEGER NOT NULL);
            INSERT OR IGNORE INTO relay_maintenance VALUES (1,0);")?;
        Ok(())
    }

    /// Текущая версия relay-схемы.
    pub fn schema_version(&self) -> Result<i64, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        let v = conn.query_row(
            "SELECT version FROM relay_schema_version ORDER BY version DESC LIMIT 1",
            [],
            |row| row.get(0),
        )?;
        Ok(v)
    }

    // ─── Запись custody ─────────────────────────────────────────────

    /// Атомарно сохранить relay-запись (INSERT OR IGNORE по `msg_id`).
    ///
    /// Перед записью запись валидируется (`validate_durable`): в durable-слой
    /// не попадает пустой/oversized/битый/истёкший payload. Возвращает
    /// `Ok(true)` если вставлено, `Ok(false)` если `msg_id` уже был (дедуп).
    pub fn store(&self, msg: &RelayMessage, now_ms: i64) -> Result<bool, RelayStoreError> {
        msg.validate_durable(now_ms)?;
        let conn = self.conn.lock().unwrap();
        let n = conn.execute(
            SQL_STORE,
            params![
                msg.msg_id,
                msg.recipient,
                msg.origin_sender,
                msg.chat_scope,
                msg.e2e_payload,
                msg.created_at_ms,
                msg.expires_at_ms,
                msg.hop_count,
            ],
        )?;
        Ok(n > 0)
    }

    /// Есть ли запись с таким `msg_id`.
    pub fn contains(&self, msg_id: &str) -> Result<bool, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        let c: i64 = conn.query_row(SQL_CONTAINS, params![msg_id], |row| row.get(0))?;
        Ok(c > 0)
    }

    // ─── Загрузка (bounded + expiry) ────────────────────────────────

    /// Загрузить не более `limit` не-истёкших записей (по возрастанию expiry).
    ///
    /// Каждая запись дополнительно проверяется `validate_durable(now_ms)`;
    /// битые/невалидные строки удаляются из БД и НЕ возвращаются (никакой
    /// доставки в UI). Это bounded startup load для M8-D.
    pub fn load_unexpired(
        &self,
        now_ms: i64,
        limit: usize,
    ) -> Result<Vec<RelayMessage>, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        Self::load_validated(&conn, SQL_LOAD_UNEXPIRED, params![now_ms, limit as i64], now_ms)
    }

    /// Загрузить не более `limit` не-истёкших записей для конкретного получателя.
    pub fn load_for_recipient(
        &self,
        recipient: &str,
        now_ms: i64,
        limit: usize,
    ) -> Result<Vec<RelayMessage>, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        Self::load_validated(
            &conn,
            SQL_LOAD_FOR_RECIPIENT,
            params![recipient, now_ms, limit as i64],
            now_ms,
        )
    }

    fn load_validated<P: rusqlite::Params>(
        conn: &Connection,
        sql: &str,
        query_params: P,
        now_ms: i64,
    ) -> Result<Vec<RelayMessage>, RelayStoreError> {
        let mut stmt = conn.prepare(sql)?;
        let rows = stmt.query_map(query_params, row_to_relay_message)?;

        let mut out: Vec<RelayMessage> = Vec::new();
        let mut invalid_ids: Vec<String> = Vec::new();
        for r in rows {
            let record = r?;
            match record.validate_durable(now_ms) {
                Ok(()) => out.push(record),
                Err(_) => invalid_ids.push(record.msg_id.clone()),
            }
        }
        drop(stmt);

        // Битые/невалидные строки удаляем без доставки в UI.
        for id in &invalid_ids {
            conn.execute(SQL_REMOVE, params![id])?;
        }
        Ok(out)
    }

    // ─── Удаление / cleanup ─────────────────────────────────────────

    /// Удалить запись по `msg_id`. Возвращает `true`, если она существовала.
    pub fn remove(&self, msg_id: &str) -> Result<bool, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        let n = conn.execute(SQL_REMOVE, params![msg_id])?;
        Ok(n > 0)
    }

    /// Атомарно удалить запись И поставить tombstone (receipt-cleanup путь).
    /// Возвращает `true`, если relay-запись существовала.
    pub fn remove_and_tombstone(
        &self,
        msg_id: &str,
        now_ms: i64,
    ) -> Result<bool, RelayStoreError> {
        let mut conn = self.conn.lock().unwrap();
        let tx: Transaction<'_> = conn.transaction()?;
        let removed = tx.execute(SQL_REMOVE, params![msg_id])?;
        if removed > 0 { tx.execute(SQL_TOMBSTONE_ADD, params![msg_id, now_ms])?; }
        tx.commit()?;
        Ok(removed > 0)
    }

    /// Удалить все записи получателя. Возвращает число удалённых.
    pub fn remove_for_recipient(&self, recipient: &str) -> Result<usize, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        let n = conn.execute(SQL_REMOVE_FOR_RECIPIENT, params![recipient])?;
        Ok(n)
    }

    /// Удалить все истёкшие записи (БЕЗ доставки в UI). Возвращает число удалённых.
    pub fn purge_expired(&self, now_ms: i64) -> Result<usize, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        let n = conn.execute(SQL_PURGE_EXPIRED, params![now_ms])?;
        Ok(n)
    }

    // ─── Tombstones ─────────────────────────────────────────────────

    /// Записать tombstone для `msg_id` (доставлено/удалено — не принимать снова).
    pub fn record_tombstone(&self, msg_id: &str, now_ms: i64) -> Result<(), RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        conn.execute(SQL_TOMBSTONE_ADD, params![msg_id, now_ms])?;
        Ok(())
    }

    /// Есть ли tombstone для `msg_id`.
    pub fn has_tombstone(&self, msg_id: &str) -> Result<bool, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        let c: i64 = conn.query_row(SQL_TOMBSTONE_HAS, params![msg_id], |row| row.get(0))?;
        Ok(c > 0)
    }

    /// Remove only old markers, bounded by `max_delete`. Fresh replay guards
    /// are never evicted merely to meet a count cap.
    pub fn prune_tombstones(&self, cutoff_ms: i64, max_delete: usize) -> Result<usize, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        let n = conn.execute(SQL_TOMBSTONE_PRUNE, params![cutoff_ms, max_delete as i64])?;
        Ok(n)
    }

    /// Загрузить не более `limit` самых свежих tombstone `msg_id` (по убыванию
    /// `removed_at_ms`). Используется при старте (M8-D), чтобы восстановить
    /// RAM seen-set и не принять повторно уже доставленные relay.
    pub fn load_tombstone_ids(&self, limit: usize) -> Result<Vec<String>, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare(SQL_TOMBSTONE_IDS)?;
        let rows = stmt.query_map(params![limit as i64], |row| row.get::<_, String>(0))?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    // ─── M8-C slice 2: encrypted-at-rest записи (schema v2) ─────────

    /// Атомарно сохранить запись в зашифрованном виде (INSERT OR IGNORE).
    ///
    /// Порядок: `validate_durable` → сериализация чувствительной части →
    /// AEAD-шифрование текущим ключом (`current_key`) → запись. Записи,
    /// не прошедшие валидацию, НЕ шифруются и НЕ пишутся (ошибка caller'у,
    /// не quarantine: хранилище не принимает мусор на входе).
    /// Возвращает `Ok(true)` если вставлено, `Ok(false)` при дедупе.
    pub fn store_encrypted(
        &self,
        key_source: &dyn RelayAtRestKeySource,
        msg: &RelayMessage,
        now_ms: i64,
    ) -> Result<bool, RelayStoreError> {
        msg.validate_durable(now_ms)?;
        let sensitive = encode_sensitive(msg)?;
        let aad = build_record_aad(&msg.msg_id, &msg.recipient, msg.expires_at_ms);
        let key = key_source.current_key()?;
        let envelope = encrypt_record(&key, &aad, &sensitive)?;
        let conn = self.conn.lock().unwrap();
        let n = conn.execute(
            SQL_STORE_ENC,
            params![msg.msg_id, msg.recipient, msg.expires_at_ms, envelope],
        )?;
        Ok(n > 0)
    }

    /// Admission limit for NEW foreign custody; existing IDs remain first-wins.
    /// Own outbox does not use this limit. No live record is deleted for quota.
    pub fn store_foreign_encrypted(
        &self, keys: &dyn RelayAtRestKeySource, msg: &RelayMessage, now_ms: i64,
    ) -> Result<bool, RelayStoreError> {
        msg.validate_durable(now_ms)?;
        let sensitive = encode_sensitive(msg)?;
        let aad = build_record_aad(&msg.msg_id, &msg.recipient, msg.expires_at_ms);
        let envelope = encrypt_record(&keys.current_key()?, &aad, &sensitive)?;
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction()?;
        let exists: i64 = tx.query_row("SELECT COUNT(*) FROM relay_records_enc WHERE msg_id=?1", params![msg.msg_id], |r| r.get(0))?;
        if exists > 0 { return Ok(false); }
        let count: i64 = tx.query_row(SQL_COUNT_ENC, [], |r| r.get(0))?;
        let pages: i64 = tx.query_row("PRAGMA page_count", [], |r| r.get(0))?;
        let free: i64 = tx.query_row("PRAGMA freelist_count", [], |r| r.get(0))?;
        let size: i64 = tx.query_row("PRAGMA page_size", [], |r| r.get(0))?;
        if count >= 20_000 || (pages - free).saturating_mul(size).saturating_add(envelope.len() as i64) >= 256 * 1024 * 1024 {
            return Err(RelayStoreError::Capacity);
        }
        let inserted = tx.execute(SQL_STORE_ENC, params![msg.msg_id, msg.recipient, msg.expires_at_ms, envelope])?;
        tx.commit()?;
        Ok(inserted > 0)
    }

    /// Engine-owned maintenance. Serialized with writers, bounded SQL work and
    /// interruptible compaction. Never opens another DB or decrypts live data.
    pub fn automatic_maintenance(&self, now_ms: i64) -> Result<(usize, usize, usize, bool), RelayStoreError> {
        self.maintenance_for_epoch(now_ms, self.maintenance_epoch())
    }

    pub fn maintenance_epoch(&self) -> u64 { self.maintenance_epoch.load(Ordering::Acquire) }

    pub fn maintenance_for_epoch(&self, now_ms: i64, epoch: u64) -> Result<(usize, usize, usize, bool), RelayStoreError> {
        if epoch != self.maintenance_epoch() { return Ok((0,0,0,false)); }
        let conn = match self.conn.try_lock() { Ok(c) => c, Err(_) => return Ok((0,0,0,false)) };
        conn.busy_timeout(std::time::Duration::from_millis(100))?;
        let started = std::time::Instant::now();
        let generation = self.maintenance_epoch.clone();
        conn.progress_handler(10_000, Some(move || generation.load(Ordering::Acquire) != epoch || started.elapsed() > std::time::Duration::from_secs(5)));
        let result = (|| {
            let expired = conn.execute("DELETE FROM relay_records_enc WHERE msg_id IN (SELECT msg_id FROM relay_records_enc WHERE expires_at_ms<=?1 ORDER BY expires_at_ms LIMIT 5000)", params![now_ms])?
                + conn.execute("DELETE FROM relay_messages WHERE msg_id IN (SELECT msg_id FROM relay_messages WHERE expires_at_ms<=?1 ORDER BY expires_at_ms LIMIT 5000)", params![now_ms])?;
            let quarantine = conn.execute("DELETE FROM relay_quarantine WHERE msg_id IN (SELECT msg_id FROM relay_quarantine WHERE expires_at_ms<=?1 ORDER BY expires_at_ms LIMIT 5000)", params![now_ms])?;
            // Max relay TTL is seven days. Keep another full day of replay grace;
            // never cap away fresh markers just because a count was reached.
            let retention = crate::network::relay_queue::ttl_to_ms(crate::network::relay_queue::DEFAULT_RELAY_TTL).saturating_add(24 * 60 * 60 * 1000);
            let cutoff = now_ms.saturating_sub(retention);
            let tombstones = conn.execute(SQL_TOMBSTONE_PRUNE, params![cutoff, 5000])?;
            let mut compacted = false;
            if let Some(path) = conn.path().filter(|p| !p.is_empty() && *p != ":memory:") {
                let pages: i64 = conn.query_row("PRAGMA page_count", [], |r| r.get(0))?;
                let free: i64 = conn.query_row("PRAGMA freelist_count", [], |r| r.get(0))?;
                let size: i64 = conn.query_row("PRAGMA page_size", [], |r| r.get(0))?;
                let mode: i64 = conn.query_row("PRAGMA auto_vacuum", [], |r| r.get(0))?;
                let last: i64 = conn.query_row("SELECT last_compact_ms FROM relay_maintenance WHERE id=1", [], |r| r.get(0))?;
                let parent = Path::new(path).parent().unwrap_or(Path::new("."));
                let available = fs2::available_space(parent).ok();
                let live_bytes = pages.saturating_sub(free).max(0).saturating_mul(size) as u64;
                let reclaimable = free.max(0).saturating_mul(size) as u64;
                // Разовая перестройка обычного файла требует места не под весь
                // файл, а под ЖИВЫЕ записи: старый порог `db_bytes * 2 + 64 МиБ`
                // на телефоне с уже выросшим файлом не выполнялся никогда, и
                // файл только рос (см. `COMPACTION_BUDGET_SECS`).
                let need = if mode == 2 { 0 } else { live_bytes.saturating_add(64 * 1024 * 1024) };
                let enough = match available { Some(a) => a > need, None => need == 0 };
                // Порог разный у двух режимов. Для обычного файла (`mode != 2`)
                // разовая перестройка — единственный способ вернуть место, и
                // требовать под неё 64 МиБ переиспользуемых было ошибкой:
                // отчёт `сервер3` (2026-11-21) — 25.26 МБ базы, 2088 свободных
                // страниц (~8 МБ), `auto_vacuum=0`, и уплотнение не наступало
                // НИКОГДА (порог выше самого файла). Такая база возвращала
                // место только удалением приложения. Теперь конверсия идёт,
                // когда свободна хотя бы четверть страниц; занимает она сам
                // файл, то есть на телефоне это секунды. В incremental-режиме
                // (mode == 2) порог оставлен высоким: там место возвращается
                // малыми шагами и на каждом проходе (`incremental_vacuum(256)`),
                // а большой шаг нужен только когда копится действительно много.
                let worth = if mode == 2 {
                    reclaimable >= 64 * 1024 * 1024 && free >= pages / 2
                } else {
                    reclaimable >= LEGACY_RECLAIM_MIN_BYTES && free.saturating_mul(4) >= pages
                };
                let due = last == 0 || now_ms.saturating_sub(last) >= 24 * 60 * 60 * 1000;
                if mode != 2 && worth && due && enough {
                    if epoch != self.maintenance_epoch() { return Ok((expired, quarantine, tombstones, false)); }
                    // Смена поколения проверяется первой: остановка ядра
                    // отменяет перестройку так же быстро, как и раньше.
                    let rebuilding = std::time::Instant::now();
                    let rebuilding_epoch = self.maintenance_epoch.clone();
                    conn.progress_handler(10_000, Some(move || rebuilding_epoch.load(Ordering::Acquire) != epoch || rebuilding.elapsed() > std::time::Duration::from_secs(COMPACTION_BUDGET_SECS)));
                    conn.execute_batch("PRAGMA auto_vacuum=INCREMENTAL; VACUUM;")?;
                    // Отметка ставится только за то, что действительно вышло:
                    // сорванное уплотнение не имеет права покупать сутки тишины.
                    conn.execute("UPDATE relay_maintenance SET last_compact_ms=?1 WHERE id=1", params![now_ms])?;
                    compacted = true;
                } else if mode == 2 {
                    // Incremental-режим: место возвращается МАЛЫМИ шагами на
                    // каждом проходе, а не одним прыжком в 64 МиБ. Большой шаг
                    // здесь обрывался по пятисекундному бюджету и откатывался,
                    // поэтому ни суточная отметка, ни порог «стоит ли» к этому
                    // режиму не применяются: шаг дешёвый, и делать его надо
                    // каждый проход (отчёт CUBOT KINGKONG 9: 27 724 свободных
                    // страницы не возвращались никогда).
                    if free > 0 {
                        let step = incremental_vacuum_step_pages(free);
                        conn.execute_batch(&format!("PRAGMA incremental_vacuum({step});"))?;
                        let remaining: i64 = conn.query_row("PRAGMA freelist_count", [], |r| r.get(0))?;
                        compacted = remaining < free;
                    }
                } else if worth && due {
                    tracing::warn!("MESH compaction: deferred; reclaimable={} live={} available={} need={}", reclaimable, live_bytes, available.unwrap_or(0), need);
                }
                // Serialized writes, 100ms busy timeout: readers may defer a
                // checkpoint, never force their removal. SQLite owns WAL/SHM.
                conn.execute_batch("PRAGMA wal_checkpoint(TRUNCATE);")?;
            }
            Ok((expired, quarantine, tombstones, compacted))
        })();
        conn.progress_handler(0, None::<fn() -> bool>);
        // Restore ordinary writer tolerance after holding the connection alone.
        conn.busy_timeout(std::time::Duration::from_secs(5))?;
        result
    }

    /// Core stop/restart cancels blocking SQLite work before reopening the DB.
    /// Does not acquire the connection mutex or unlink anything.
    pub fn interrupt_for_shutdown(&self) {
        self.maintenance_epoch.fetch_add(1, Ordering::AcqRel);
        self.interrupt.interrupt();
    }

    /// Явно заменить/добавить зашифрованную запись при пользовательском повторе.
    ///
    /// Обычный [`store_encrypted`] остаётся first-wins, чтобы фоновые дубли не
    /// продлевали TTL. Этот путь переписывает envelope, потому что AAD включает
    /// абсолютный expiry нового повтора.
    pub fn refresh_encrypted(
        &self,
        key_source: &dyn RelayAtRestKeySource,
        msg: &RelayMessage,
        now_ms: i64,
    ) -> Result<bool, RelayStoreError> {
        msg.validate_durable(now_ms)?;
        let sensitive = encode_sensitive(msg)?;
        let aad = build_record_aad(&msg.msg_id, &msg.recipient, msg.expires_at_ms);
        let key = key_source.current_key()?;
        let envelope = encrypt_record(&key, &aad, &sensitive)?;
        let conn = self.conn.lock().unwrap();
        let n = conn.execute(
            SQL_REFRESH_ENC,
            params![msg.msg_id, msg.recipient, msg.expires_at_ms, envelope],
        )?;
        Ok(n > 0)
    }

    /// Есть ли зашифрованная запись с таким `msg_id`.
    pub fn contains_encrypted(&self, msg_id: &str) -> Result<bool, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        let c: i64 = conn.query_row(
            "SELECT COUNT(*) FROM relay_records_enc WHERE msg_id = ?1",
            params![msg_id],
            |row| row.get(0),
        )?;
        Ok(c > 0)
    }

    /// Загрузить не более `limit` не-истёкших зашифрованных записей (M8-D
    /// startup restore). Каждая: decrypt → deserialize → `validate_durable`.
    /// Отказ любой стадии = quarantine (строка перемещается в
    /// `relay_quarantine` атомарно) и НЕ возвращается. TTL не продлевается.
    pub fn load_unexpired_encrypted(
        &self,
        key_source: &dyn RelayAtRestKeySource,
        now_ms: i64,
        limit: usize,
    ) -> Result<EncryptedLoadOutcome, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        Self::load_encrypted(&conn, SQL_LOAD_UNEXPIRED_ENC, params![now_ms, limit as i64], key_source, now_ms)
    }

    /// Тот же загрузчик, но только для конкретного получателя.
    pub fn load_for_recipient_encrypted(
        &self,
        key_source: &dyn RelayAtRestKeySource,
        recipient: &str,
        now_ms: i64,
        limit: usize,
    ) -> Result<EncryptedLoadOutcome, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        Self::load_encrypted(
            &conn,
            SQL_LOAD_FOR_RECIPIENT_ENC,
            params![recipient, now_ms, limit as i64],
            key_source,
            now_ms,
        )
    }

    fn load_encrypted<P: rusqlite::Params>(
        conn: &Connection,
        sql: &str,
        query_params: P,
        key_source: &dyn RelayAtRestKeySource,
        now_ms: i64,
    ) -> Result<EncryptedLoadOutcome, RelayStoreError> {
        let mut stmt = conn.prepare(sql)?;
        let rows = stmt.query_map(query_params, |row| {
            Ok((
                row.get::<_, String>(0)?,
                row.get::<_, String>(1)?,
                row.get::<_, i64>(2)?,
                row.get::<_, Vec<u8>>(3)?,
            ))
        })?;

        let mut records: Vec<RelayMessage> = Vec::new();
        let mut bad: Vec<(String, &'static str)> = Vec::new();
        for r in rows {
            let (msg_id, recipient, expires_at_ms, envelope) = r?;
            match decrypt_and_assemble(key_source, &msg_id, &recipient, expires_at_ms, &envelope, now_ms) {
                Ok(record) => records.push(record),
                Err(reason) => bad.push((msg_id, reason)),
            }
        }
        drop(stmt);

        let mut quarantined = 0usize;
        for (msg_id, reason) in bad {
            Self::quarantine_enc_row_locked(conn, &msg_id, reason, now_ms)?;
            quarantined += 1;
        }
        Ok(EncryptedLoadOutcome { records, quarantined })
    }

    /// Удалить зашифрованную запись. `true`, если она существовала.
    pub fn remove_encrypted(&self, msg_id: &str) -> Result<bool, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        let n = conn.execute(SQL_REMOVE_ENC, params![msg_id])?;
        Ok(n > 0)
    }

    /// Атомарно удалить зашифрованную запись И поставить общий tombstone
    /// (receipt-cleanup для encrypted-пути; tombstone-таблица общая с V1).
    pub fn remove_encrypted_and_tombstone(
        &self,
        msg_id: &str,
        now_ms: i64,
    ) -> Result<bool, RelayStoreError> {
        let mut conn = self.conn.lock().unwrap();
        let tx: Transaction<'_> = conn.transaction()?;
        let removed = tx.execute(SQL_REMOVE_ENC, params![msg_id])?;
        if removed > 0 { tx.execute(SQL_TOMBSTONE_ADD, params![msg_id, now_ms])?; }
        tx.commit()?;
        Ok(removed > 0)
    }

    /// Delete only a verified locally originated record after the app has
    /// committed delivery. The origin is inside the AEAD envelope, so the
    /// ownership check and deletion share a transaction; an absent RAM entry
    /// is not evidence of ownership. On decrypt/key/validation failure the
    /// record stays in place until normal recovery or expiry.
    pub fn remove_encrypted_own(
        &self,
        keys: &dyn RelayAtRestKeySource,
        msg_id: &str,
        local_node: &str,
        now_ms: i64,
    ) -> Result<bool, RelayStoreError> {
        if msg_id.is_empty() || local_node.is_empty() { return Ok(false); }
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction()?;
        let row: Option<(String, i64, Vec<u8>)> = tx.query_row(
            "SELECT recipient, expires_at_ms, envelope FROM relay_records_enc WHERE msg_id = ?1",
            params![msg_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
        ).optional()?;
        let Some((stored_recipient, expires_at_ms, envelope)) = row else { return Ok(false); };
        let record = match decrypt_and_assemble(keys, msg_id, &stored_recipient, expires_at_ms, &envelope, now_ms) {
            Ok(record) => record,
            Err(reason) => {
                tracing::warn!("MESH receipt: encrypted ownership check deferred: {}", reason);
                return Ok(false);
            }
        };
        if record.origin_sender != local_node { return Ok(false); }
        let removed = tx.execute(SQL_REMOVE_ENC, params![msg_id])?;
        if removed > 0 { tx.execute(SQL_TOMBSTONE_ADD, params![msg_id, now_ms])?; }
        tx.commit()?;
        Ok(removed > 0)
    }

    /// Удалить ЧУЖУЮ зашифрованную запись по сетевому сигналу очистки (`p2pm2/receipt/cleanup/…`),
    /// если её `recipient` совпадает с получателем из квитанции, а `origin_sender` НЕ является
    /// нашим собственным узлом. Собственные записи этим путём никогда не трогаем.
    pub fn remove_encrypted_foreign_matching_recipient(
        &self,
        keys: &dyn RelayAtRestKeySource,
        msg_id: &str,
        expected_recipient: &str,
        local_node: &str,
        now_ms: i64,
    ) -> Result<bool, RelayStoreError> {
        if msg_id.is_empty() || expected_recipient.is_empty() || local_node.is_empty() {
            return Ok(false);
        }
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction()?;
        let row: Option<(String, i64, Vec<u8>)> = tx.query_row(
            "SELECT recipient, expires_at_ms, envelope FROM relay_records_enc WHERE msg_id = ?1",
            params![msg_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
        ).optional()?;
        let Some((stored_recipient, expires_at_ms, envelope)) = row else { return Ok(false); };
        if stored_recipient != expected_recipient {
            return Ok(false);
        }
        let record = match decrypt_and_assemble(keys, msg_id, &stored_recipient, expires_at_ms, &envelope, now_ms) {
            Ok(record) => record,
            Err(reason) => {
                tracing::warn!("MESH cleanup: encrypted foreign check deferred: {}", reason);
                return Ok(false);
            }
        };
        if record.origin_sender == local_node {
            return Ok(false);
        }
        let removed = tx.execute(SQL_REMOVE_ENC, params![msg_id])?;
        if removed > 0 {
            tx.execute(SQL_TOMBSTONE_ADD, params![msg_id, now_ms])?;
        }
        tx.commit()?;
        Ok(removed > 0)
    }

    /// Удалить все зашифрованные записи получателя. Число удалённых.
    pub fn remove_for_recipient_encrypted(&self, recipient: &str) -> Result<usize, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        let n = conn.execute(SQL_REMOVE_FOR_RECIPIENT_ENC, params![recipient])?;
        Ok(n)
    }

    /// Удалить все истёкшие зашифрованные записи; истёкшие карантинные —
    /// тоже (БЕЗ доставки в UI). Возвращает (удалено_записей, удалено_карантин).
    pub fn purge_expired_encrypted(&self, now_ms: i64) -> Result<(usize, usize), RelayStoreError> {
        // Одна транзакция на обе чистки: два autocommit = два fsync на старте.
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction()?;
        let records = tx.execute(SQL_PURGE_EXPIRED_ENC, params![now_ms])?;
        let quarantined = tx.execute(SQL_QUARANTINE_PURGE_EXPIRED, params![now_ms])?;
        tx.commit()?;
        Ok((records, quarantined))
    }

    /// Удалить много записей ОДНОЙ транзакцией (startup-restore копит
    /// служебные и склеенные записи и сносит их пачкой: поштучное удаление
    /// на телефоне-сервере — тысячи fsync подряд).
    pub fn remove_encrypted_many(&self, msg_ids: &[String]) -> Result<usize, RelayStoreError> {
        if msg_ids.is_empty() {
            return Ok(0);
        }
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction()?;
        let mut removed = 0usize;
        {
            let mut stmt = tx.prepare(SQL_REMOVE_ENC)?;
            for msg_id in msg_ids {
                removed += stmt.execute(params![msg_id])?;
            }
        }
        tx.commit()?;
        Ok(removed)
    }

    /// Переместить конкретную зашифрованную запись в карантин атомарно
    /// (для пост-обработки вне загрузчика, если поздний шаг отклонил запись).
    pub fn quarantine_encrypted(
        &self,
        msg_id: &str,
        reason: &'static str,
        failed_at_ms: i64,
    ) -> Result<(), RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        Self::quarantine_enc_row_locked(&conn, msg_id, reason, failed_at_ms)
    }

    fn quarantine_enc_row_locked(
        conn: &Connection,
        msg_id: &str,
        reason: &'static str,
        failed_at_ms: i64,
    ) -> Result<(), RelayStoreError> {
        // Одна транзакция: INSERT в карантин + DELETE из основной таблицы —
        // строка не может потеряться или остаться в обоих местах.
        let tx = conn.unchecked_transaction()?;
        tx.execute(SQL_QUARANTINE_MOVE, params![msg_id, reason, failed_at_ms])?;
        tx.execute(SQL_REMOVE_ENC, params![msg_id])?;
        tx.commit()?;
        Ok(())
    }

    /// Число записей в карантине (диагностика; запись ≠ UI-доставка).
    pub fn quarantine_count(&self) -> Result<usize, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        let c: i64 = conn.query_row(SQL_QUARANTINE_COUNT, [], |row| row.get(0))?;
        Ok(c as usize)
    }

    /// Последние карантинные записи (msg_id, reason, failed_at_ms) — для
    /// честного diagnostics/bug-report пути (без envelope/payload байтов).
    pub fn list_quarantined(
        &self,
        limit: usize,
    ) -> Result<Vec<(String, String, i64)>, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare(SQL_QUARANTINE_LIST)?;
        let rows = stmt.query_map(params![limit as i64], |row| {
            Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?, row.get::<_, i64>(2)?))
        })?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    /// Число зашифрованных relay-записей.
    pub fn count_encrypted(&self) -> Result<usize, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        let c: i64 = conn.query_row(SQL_COUNT_ENC, [], |row| row.get(0))?;
        Ok(c as usize)
    }

    // ─── Статистика ─────────────────────────────────────────────────

    /// Общее число relay-записей.
    pub fn count(&self) -> Result<usize, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        let c: i64 = conn.query_row(SQL_COUNT, [], |row| row.get(0))?;
        Ok(c as usize)
    }

    /// Число relay-записей получателя.
    pub fn count_for_recipient(&self, recipient: &str) -> Result<usize, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        let c: i64 = conn.query_row(SQL_COUNT_FOR, params![recipient], |row| row.get(0))?;
        Ok(c as usize)
    }

    /// Общее число tombstone-ов.
    pub fn tombstone_count(&self) -> Result<usize, RelayStoreError> {
        let conn = self.conn.lock().unwrap();
        let c: i64 = conn.query_row(SQL_TOMBSTONE_COUNT, [], |row| row.get(0))?;
        Ok(c as usize)
    }
}

// ═══════════════════════════════════════════════════════════════════
// HELPERS
// ═══════════════════════════════════════════════════════════════════

/// Итог загрузки зашифрованных записей: валидные записи + сколько строк
/// за время загрузки ушло в карантин (без UI и без потери молча).
#[derive(Debug, Default)]
pub struct EncryptedLoadOutcome {
    pub records: Vec<RelayMessage>,
    pub quarantined: usize,
}

/// Чувствительная часть записи (всё, кроме открытых индексных колонок).
/// Это то, что попадает ВНУТРЬ AEAD-конверта. Оформление — bincode v1;
/// эволюция этой структуры требует повышения `AT_REST_ENVELOPE_VERSION`
/// (формат конверта и формат записи версионируются вместе).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
struct SensitiveRelayRecordV1 {
    origin_sender: String,
    chat_scope: String,
    e2e_payload: Vec<u8>,
    created_at_ms: i64,
    hop_count: u8,
}

fn encode_sensitive(msg: &RelayMessage) -> Result<Vec<u8>, bincode::Error> {
    bincode::serialize(&SensitiveRelayRecordV1 {
        origin_sender: msg.origin_sender.clone(),
        chat_scope: msg.chat_scope.clone(),
        e2e_payload: msg.e2e_payload.clone(),
        created_at_ms: msg.created_at_ms,
        hop_count: msg.hop_count,
    })
}

/// Стабильные короткие коды причин карантина (НЕ пользовательские данные;
/// безопасны для diagnostics). Аутентификационный отказ намеренно один для
/// битых байтов/чужого ключа/чужого AAD — они криптографически неразличимы.
fn at_rest_reason(e: &AtRestError) -> &'static str {
    match e {
        AtRestError::UnsupportedVersion { .. } => "atrest-unsupported-version",
        AtRestError::UnknownKeyId { .. } => "atrest-unknown-key-id",
        AtRestError::KeySourceUnavailable => "atrest-key-source-unavailable",
        AtRestError::MalformedEnvelope { .. } => "atrest-malformed-envelope",
        AtRestError::PlaintextTooLarge { .. } => "atrest-plaintext-too-large",
        AtRestError::DecryptionFailed => "atrest-auth-failed",
        AtRestError::InvalidKeyMaterial { .. } => "atrest-invalid-key-material",
    }
}

const REASON_DECODE_FAILED: &str = "record-decode-failed";
const REASON_VALIDATION_FAILED: &str = "record-validation-failed";

/// Расшифровать envelope, собрать полную запись и проверить
/// `validate_durable(now_ms)`. Ошибка = код причины для quarantine.
/// Сюда входит и защита от подмены открытых колонок: `msg_id`/`recipient`/
/// `expires_at_ms` — часть AAD, поэтому их подмена даёт `atrest-auth-failed`.
fn decrypt_and_assemble(
    key_source: &dyn RelayAtRestKeySource,
    msg_id: &str,
    recipient: &str,
    expires_at_ms: i64,
    envelope: &[u8],
    now_ms: i64,
) -> Result<RelayMessage, &'static str> {
    let aad = build_record_aad(msg_id, recipient, expires_at_ms);
    let sensitive_bytes =
        decrypt_record(key_source, &aad, envelope).map_err(|e| at_rest_reason(&e))?;
    let s: SensitiveRelayRecordV1 =
        bincode::deserialize(&sensitive_bytes).map_err(|_| REASON_DECODE_FAILED)?;
    let record = RelayMessage {
        msg_id: msg_id.to_string(),
        recipient: recipient.to_string(),
        origin_sender: s.origin_sender,
        chat_scope: s.chat_scope,
        e2e_payload: s.e2e_payload,
        created_at_ms: s.created_at_ms,
        expires_at_ms,
        hop_count: s.hop_count,
    };
    record
        .validate_durable(now_ms)
        .map_err(|_| REASON_VALIDATION_FAILED)?;
    Ok(record)
}

fn row_to_relay_message(row: &rusqlite::Row) -> SqlResult<RelayMessage> {
    // hop_count храним как INTEGER; защищённо приводим к u8. Вне диапазона —
    // u8::MAX, такая запись будет отклонена validate_durable (HopsExceeded).
    let hop_i: i64 = row.get(7)?;
    let hop_count = if (0..=u8::MAX as i64).contains(&hop_i) {
        hop_i as u8
    } else {
        u8::MAX
    };

    Ok(RelayMessage {
        msg_id: row.get(0)?,
        recipient: row.get(1)?,
        origin_sender: row.get(2)?,
        chat_scope: row.get(3)?,
        e2e_payload: row.get(4)?,
        created_at_ms: row.get(5)?,
        expires_at_ms: row.get(6)?,
        hop_count,
    })
}

// ═══════════════════════════════════════════════════════════════════
// ТЕСТЫ
// ═══════════════════════════════════════════════════════════════════

#[cfg(test)]
mod tests {
    use super::*;
    use crate::network::relay_queue::MAX_HOPS;
    use crate::storage::relay_at_rest::{RelayAtRestKey, AT_REST_KEY_BYTES};
    use std::collections::HashMap;
    use std::time::Duration;

    fn store() -> RelayStore {
        RelayStore::open_in_memory().unwrap()
    }

    fn relay(msg_id: &str, recipient: &str, now_ms: i64) -> RelayMessage {
        RelayMessage::with_ttl_at_ms(
            now_ms,
            msg_id.into(),
            recipient.into(),
            "pk_origin".into(),
            "chat-1".into(),
            vec![0xAA; 32],
            Duration::from_secs(3600),
        )
    }

    // ── Схема ───────────────────────────────────────────────────────

    #[test]
    fn test_schema_version_is_2_after_m8c() {
        // M8-C: свежая БД применяет V1+V2; актуальная версия — максимальная.
        assert_eq!(store().schema_version().unwrap(), 2);
    }

    #[test]
    fn test_migration_idempotent() {
        let s = store();
        // Повторное применение миграций не ломает схему.
        {
            let conn = s.conn.lock().unwrap();
            conn.execute_batch(MIGRATION_RELAY_V1).unwrap();
            conn.execute_batch(MIGRATION_RELAY_V2).unwrap();
        }
        assert_eq!(s.schema_version().unwrap(), 2);
    }

    // ── Запись / дедуп ──────────────────────────────────────────────

    #[test]
    fn test_store_and_contains() {
        let s = store();
        let now = 1_000_000i64;
        assert!(s.store(&relay("m1", "pk_b", now), now).unwrap());
        assert!(s.contains("m1").unwrap());
        assert_eq!(s.count().unwrap(), 1);
    }

    #[test]
    fn test_store_dedup_first_wins() {
        let s = store();
        let now = 1_000_000i64;
        assert!(s.store(&relay("m1", "pk_b", now), now).unwrap());
        // Тот же msg_id, другой recipient — дубликат, игнорируется.
        assert!(!s.store(&relay("m1", "pk_x", now), now).unwrap());
        let loaded = s.load_unexpired(now, 10).unwrap();
        assert_eq!(loaded.len(), 1);
        assert_eq!(loaded[0].recipient, "pk_b");
    }

    #[test]
    fn test_store_rejects_expired() {
        let s = store();
        let created = 1_000_000i64;
        let expired = RelayMessage::with_ttl_at_ms(
            created,
            "m1".into(),
            "pk_b".into(),
            "pk_o".into(),
            "c".into(),
            vec![1],
            Duration::from_millis(10),
        );
        let later = created + 100;
        assert!(s.store(&expired, later).is_err());
        assert_eq!(s.count().unwrap(), 0);
    }

    #[test]
    fn test_store_rejects_invalid_metadata() {
        let s = store();
        let now = 1_000_000i64;
        let mut bad = relay("m1", "pk_b", now);
        bad.chat_scope = String::new();
        assert!(s.store(&bad, now).is_err());
        assert_eq!(s.count().unwrap(), 0);
    }

    #[test]
    fn test_payload_round_trip() {
        let s = store();
        let now = 1_000_000i64;
        let mut m = relay("m1", "pk_b", now);
        let binary: Vec<u8> = (0..=255u8).cycle().take(1024).collect();
        m.e2e_payload = binary.clone();
        s.store(&m, now).unwrap();
        let loaded = s.load_unexpired(now, 10).unwrap();
        assert_eq!(loaded[0].e2e_payload, binary);
    }

    // ── Загрузка (bounded + expiry) ─────────────────────────────────

    #[test]
    fn test_load_unexpired_drops_expired_and_bounds() {
        let s = store();
        let now = 1_000i64;
        // Разные expiry.
        let mut a = relay("a", "pk_b", now);
        a.expires_at_ms = 3000;
        let mut b = relay("b", "pk_b", now);
        b.expires_at_ms = 1500;
        let mut c = relay("c", "pk_c", now);
        c.expires_at_ms = 2000;
        // d создаётся раньше (created=400) и истекает в 500: валидно при
        // сохранении в now=400, но уже истекло к моменту загрузки в now=1000.
        let mut d = relay("d", "pk_c", 400);
        d.expires_at_ms = 500;

        for m in [&a, &b, &c] {
            s.store(m, now).unwrap();
        }
        s.store(&d, 400).unwrap();

        let loaded = s.load_unexpired(1000, 100).unwrap();
        let ids: Vec<&str> = loaded.iter().map(|m| m.msg_id.as_str()).collect();
        // d истёк; порядок по expiry: b(1500), c(2000), a(3000)
        assert_eq!(ids, vec!["b", "c", "a"]);

        let bounded = s.load_unexpired(1000, 2).unwrap();
        assert_eq!(bounded.len(), 2);
    }

    #[test]
    fn test_load_unexpired_at_zero_clock() {
        let s = store();
        let m = RelayMessage::with_ttl_at_ms(
            0,
            "m1".into(),
            "pk_b".into(),
            "pk_o".into(),
            "c".into(),
            vec![1],
            Duration::from_secs(100),
        );
        s.store(&m, 0).unwrap();
        let loaded = s.load_unexpired(0, 10).unwrap();
        assert_eq!(loaded.len(), 1);
    }

    #[test]
    fn test_load_for_recipient() {
        let s = store();
        let now = 1_000i64;
        s.store(&relay("m1", "pk_b", now), now).unwrap();
        s.store(&relay("m2", "pk_b", now), now).unwrap();
        s.store(&relay("m3", "pk_c", now), now).unwrap();
        let for_b = s.load_for_recipient("pk_b", now, 100).unwrap();
        assert_eq!(for_b.len(), 2);
        assert!(for_b.iter().all(|m| m.recipient == "pk_b"));
    }

    #[test]
    fn test_load_removes_corrupt_rows() {
        let s = store();
        let now = 1_000i64;
        s.store(&relay("m1", "pk_b", now), now).unwrap();
        // Имитируем «битую» строку: hop за пределами u8.
        {
            let conn = s.conn.lock().unwrap();
            conn.execute(
                "INSERT OR REPLACE INTO relay_messages
                 (msg_id, recipient, origin_sender, chat_scope, e2e_payload,
                  created_at_ms, expires_at_ms, hop_count)
                 VALUES ('corrupt','pk_b','o','c', X'00', ?1, ?2, 99999)",
                params![now, now + 1_000_000],
            )
            .unwrap();
        }
        let loaded = s.load_unexpired(now, 100).unwrap();
        assert_eq!(loaded.len(), 1);
        assert_eq!(loaded[0].msg_id, "m1");
        // Битая строка удалена из БД.
        assert_eq!(s.count().unwrap(), 1);
    }

    // ── Удаление / cleanup ──────────────────────────────────────────

    #[test]
    fn test_remove_and_tombstone() {
        let s = store();
        let now = 1_000i64;
        s.store(&relay("m1", "pk_b", now), now).unwrap();
        assert!(s.remove_and_tombstone("m1", now + 1).unwrap());
        assert!(!s.contains("m1").unwrap());
        assert!(s.has_tombstone("m1").unwrap());
        // Повторно — записи уже нет, но tombstone остаётся.
        assert!(!s.remove_and_tombstone("m1", now + 2).unwrap());
        assert!(s.has_tombstone("m1").unwrap());
    }

    #[test]
    fn test_remove_for_recipient_and_purge() {
        let s = store();
        let now = 1_000i64;
        s.store(&relay("m1", "pk_b", now), now).unwrap();
        s.store(&relay("m2", "pk_b", now), now).unwrap();
        let mut short = relay("m3", "pk_c", now);
        short.expires_at_ms = now + 5;
        s.store(&short, now).unwrap();

        assert_eq!(s.remove_for_recipient("pk_b").unwrap(), 2);
        assert_eq!(s.count().unwrap(), 1);

        let purged = s.purge_expired(now + 10).unwrap();
        assert_eq!(purged, 1);
        assert_eq!(s.count().unwrap(), 0);
    }

    // ── Tombstones ──────────────────────────────────────────────────

    #[test]
    fn test_tombstone_prune_by_age_preserves_all_fresh_markers() {
        let s = store();
        for (i, ts) in [100i64, 200, 300, 400, 500].iter().enumerate() {
            s.record_tombstone(&format!("t{}", i), *ts).unwrap();
        }
        assert_eq!(s.tombstone_count().unwrap(), 5);

        // По возрасту: удалить <= 250.
        s.prune_tombstones(250, 100).unwrap();
        assert_eq!(s.tombstone_count().unwrap(), 3);

        // A small batch limit is NOT permission to delete fresh markers.
        s.prune_tombstones(0, 2).unwrap();
        assert_eq!(s.tombstone_count().unwrap(), 3);
        assert!(s.has_tombstone("t3").unwrap());
        assert!(s.has_tombstone("t4").unwrap());
        assert!(s.has_tombstone("t2").unwrap());
    }

    #[test]
    fn test_load_tombstone_ids_newest_first_bounded() {
        let s = store();
        for (i, ts) in [100i64, 200, 300].iter().enumerate() {
            s.record_tombstone(&format!("t{}", i), *ts).unwrap();
        }
        let ids = s.load_tombstone_ids(2).unwrap();
        // Самые свежие (по removed_at_ms DESC): t2(300), t1(200).
        assert_eq!(ids, vec!["t2".to_string(), "t1".to_string()]);
        let all = s.load_tombstone_ids(100).unwrap();
        assert_eq!(all.len(), 3);
    }

    // ── Hop ─────────────────────────────────────────────────────────

    #[test]
    fn test_store_and_load_preserve_hop() {
        let s = store();
        let now = 1_000i64;
        let mut m = relay("m1", "pk_b", now);
        m.hop_count = MAX_HOPS - 1;
        s.store(&m, now).unwrap();
        let loaded = s.load_unexpired(now, 10).unwrap();
        assert_eq!(loaded[0].hop_count, MAX_HOPS - 1);
    }

    #[test]
    fn test_store_rejects_exhausted_hop() {
        let s = store();
        let now = 1_000i64;
        let mut m = relay("m1", "pk_b", now);
        m.hop_count = MAX_HOPS;
        assert!(s.store(&m, now).is_err());
        assert_eq!(s.count().unwrap(), 0);
    }

    // ── M8-C slice 2: encrypted records / quarantine ────────────────

    #[test]
    fn test_invalid_key_material_has_stable_quarantine_reason() {
        let error = AtRestError::InvalidKeyMaterial {
            expected: AT_REST_KEY_BYTES,
            found: 0,
        };
        assert_eq!(at_rest_reason(&error), "atrest-invalid-key-material");
    }

    /// Тестовый источник ключей (боевой — Android Keystore-мост позже).
    struct StaticKeySource {
        keys: HashMap<u16, [u8; AT_REST_KEY_BYTES]>,
        current: u16,
    }

    impl StaticKeySource {
        fn single(id: u16, byte: u8) -> Self {
            let mut keys = HashMap::new();
            keys.insert(id, [byte; AT_REST_KEY_BYTES]);
            StaticKeySource { keys, current: id }
        }
    }

    impl RelayAtRestKeySource for StaticKeySource {
        fn current_key(&self) -> Result<RelayAtRestKey, AtRestError> {
            self.keys
                .get(&self.current)
                .map(|&material| RelayAtRestKey {
                    key_id: self.current,
                    material,
                })
                .ok_or(AtRestError::KeySourceUnavailable)
        }
        fn key_by_id(&self, key_id: u16) -> Result<RelayAtRestKey, AtRestError> {
            self.keys
                .get(&key_id)
                .map(|&material| RelayAtRestKey { key_id, material })
                .ok_or(AtRestError::UnknownKeyId { key_id })
        }
    }

    fn keys() -> StaticKeySource {
        StaticKeySource::single(1, 0x5A)
    }

    /// Round-trip: все поля, включая зашифрованные origin/payload/hop,
    /// восстанавливаются точно; TTL не продлевается; порядок по expiry.
    #[test]
    fn test_enc_store_load_round_trip() {
        let s = store();
        let now = 1_000_000i64;
        let mut a = relay("a", "pk_b", now);
        a.expires_at_ms = now + 3_000;
        a.hop_count = 2;
        let mut b = relay("b", "pk_c", now);
        b.expires_at_ms = now + 1_500;
        b.e2e_payload = (0..=255u8).cycle().take(512).collect();

        assert!(s.store_encrypted(&keys(), &a, now).unwrap());
        assert!(s.store_encrypted(&keys(), &b, now).unwrap());
        assert_eq!(s.count_encrypted().unwrap(), 2);

        let out = s.load_unexpired_encrypted(&keys(), now, 10).unwrap();
        assert_eq!(out.quarantined, 0);
        assert_eq!(out.records.len(), 2);
        // expiry ASC: b раньше a.
        assert_eq!(out.records[0].msg_id, "b");
        assert_eq!(out.records[1].msg_id, "a");
        let ra = &out.records[1];
        assert_eq!(ra.origin_sender, "pk_origin");
        assert_eq!(ra.chat_scope, "chat-1");
        assert_eq!(ra.created_at_ms, now);
        assert_eq!(ra.expires_at_ms, now + 3_000); // НЕ продлён
        assert_eq!(ra.hop_count, 2);
        assert_eq!(out.records[0].e2e_payload, b.e2e_payload);
    }

    /// Хранимые байты не содержат ни payload, ни origin в открытую.
    #[test]
    fn test_enc_row_contains_no_cleartext_sensitive_bytes() {
        let s = store();
        let now = 1_000_000i64;
        let mut m = relay("m1", "pk_b", now);
        m.e2e_payload = vec![0xA5; 64];
        m.origin_sender = "pk_secret_origin".into();
        s.store_encrypted(&keys(), &m, now).unwrap();

        let (recipient, envelope): (String, Vec<u8>) = {
            let conn = s.conn.lock().unwrap();
            conn.query_row(
                "SELECT recipient, envelope FROM relay_records_enc WHERE msg_id = 'm1'",
                [],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .unwrap()
        };
        // Открытые колонки — только индексные.
        assert_eq!(recipient, "pk_b");
        let needle = [0xA5u8; 64];
        assert!(!envelope.windows(64).any(|w| w == needle.as_slice()));
        assert!(!envelope
            .windows(b"pk_secret_origin".len())
            .any(|w| w == b"pk_secret_origin"));
    }

    /// Обычный enqueue сохраняет first-wins, а явный retry обновляет expiry
    /// и чувствительную часть envelope тем же ID.
    #[test]
    fn test_enc_refresh_replaces_expired_or_existing_record() {
        let s = store();
        let now = 1_000_000i64;
        let mut original = relay("m1", "pk_b", now);
        original.expires_at_ms = now + 5;
        assert!(s.store_encrypted(&keys(), &original, now).unwrap());

        let mut automatic_duplicate = relay("m1", "pk_b", now + 1);
        automatic_duplicate.expires_at_ms = now + 10_000;
        assert!(!s
            .store_encrypted(&keys(), &automatic_duplicate, now + 1)
            .unwrap());
        let unchanged = s
            .load_unexpired_encrypted(&keys(), now + 1, 10)
            .unwrap();
        assert_eq!(unchanged.records[0].expires_at_ms, now + 5);

        let retry_at = now + 10;
        let mut refreshed = relay("m1", "pk_b", retry_at);
        refreshed.expires_at_ms = retry_at + 5_000;
        refreshed.e2e_payload = b"fresh sealed payload".to_vec();
        assert!(s.refresh_encrypted(&keys(), &refreshed, retry_at).unwrap());

        let loaded = s
            .load_unexpired_encrypted(&keys(), retry_at + 1, 10)
            .unwrap();
        assert_eq!(loaded.records.len(), 1);
        assert_eq!(loaded.records[0].created_at_ms, retry_at);
        assert_eq!(loaded.records[0].expires_at_ms, retry_at + 5_000);
        assert_eq!(loaded.records[0].e2e_payload, b"fresh sealed payload");
    }

    #[test]
    fn test_enc_refresh_inserts_missing_record() {
        let s = store();
        let now = 2_000_000i64;
        let mut retry = relay("m-after-cleanup", "pk_b", now);
        retry.expires_at_ms = now + 7 * 24 * 60 * 60 * 1000;
        assert!(!s.contains_encrypted("m-after-cleanup").unwrap());
        assert!(s.refresh_encrypted(&keys(), &retry, now).unwrap());
        assert!(s.contains_encrypted("m-after-cleanup").unwrap());
        let loaded = s.load_unexpired_encrypted(&keys(), now + 1, 10).unwrap();
        assert_eq!(loaded.records.len(), 1);
        assert_eq!(loaded.records[0].expires_at_ms, retry.expires_at_ms);
    }

    /// Дедуп как в V1: первый выиграл.
    #[test]
    fn test_enc_dedup_first_wins() {
        let s = store();
        let now = 1_000_000i64;
        assert!(s.store_encrypted(&keys(), &relay("m1", "pk_b", now), now).unwrap());
        assert!(!s.store_encrypted(&keys(), &relay("m1", "pk_x", now), now).unwrap());
        let out = s.load_unexpired_encrypted(&keys(), now, 10).unwrap();
        assert_eq!(out.records.len(), 1);
        assert_eq!(out.records[0].recipient, "pk_b");
    }

    /// Невалидная запись отклоняется ДО шифрования: ошибка caller'у,
    /// ничего не записано, карантин пуст (входной мусор ≠ карантин).
    #[test]
    fn test_enc_store_rejects_invalid_before_encrypt() {
        let s = store();
        let now = 1_000_000i64;
        let mut bad = relay("m1", "pk_b", now);
        bad.chat_scope = String::new();
        assert!(s.store_encrypted(&keys(), &bad, now).is_err());
        assert_eq!(s.count_encrypted().unwrap(), 0);
        assert_eq!(s.quarantine_count().unwrap(), 0);
    }

    /// Истёкшие исключаются из загрузки и удаляются purge (в т.ч. из карантина).
    #[test]
    fn test_enc_expired_excluded_and_purged() {
        let s = store();
        let now = 1_000i64;
        let mut short = relay("m1", "pk_b", now);
        short.expires_at_ms = now + 5;
        s.store_encrypted(&keys(), &short, now).unwrap();
        s.store_encrypted(&keys(), &relay("m2", "pk_b", now), now).unwrap();

        let out = s.load_unexpired_encrypted(&keys(), now + 10, 10).unwrap();
        assert_eq!(out.records.len(), 1);
        assert_eq!(out.records[0].msg_id, "m2");

        let (rec, quar) = s.purge_expired_encrypted(now + 10).unwrap();
        assert_eq!(rec, 1);
        assert_eq!(quar, 0);
        assert_eq!(s.count_encrypted().unwrap(), 1);
    }

    /// Загрузка по получателю (индекс открытой колонки работает).
    #[test]
    fn test_enc_load_for_recipient() {
        let s = store();
        let now = 1_000_000i64;
        s.store_encrypted(&keys(), &relay("m1", "pk_b", now), now).unwrap();
        s.store_encrypted(&keys(), &relay("m2", "pk_b", now), now).unwrap();
        s.store_encrypted(&keys(), &relay("m3", "pk_c", now), now).unwrap();
        let out = s
            .load_for_recipient_encrypted(&keys(), "pk_b", now, 100)
            .unwrap();
        assert_eq!(out.records.len(), 2);
        assert!(out.records.iter().all(|m| m.recipient == "pk_b"));

        let bounded = s
            .load_for_recipient_encrypted(&keys(), "pk_b", now, 1)
            .unwrap();
        assert_eq!(bounded.records.len(), 1);
    }

    /// Подмена открытой колонки recipient → AAD не сходится → запись
    /// уходит в карантин (атомарно), НЕ загружается, причина auth-failed.
    #[test]
    fn test_enc_tampered_recipient_goes_to_quarantine() {
        let s = store();
        let now = 1_000_000i64;
        s.store_encrypted(&keys(), &relay("m1", "pk_b", now), now).unwrap();
        s.store_encrypted(&keys(), &relay("m2", "pk_b", now), now).unwrap();
        {
            let conn = s.conn.lock().unwrap();
            conn.execute(
                "UPDATE relay_records_enc SET recipient = 'pk_evil' WHERE msg_id = 'm1'",
                [],
            )
            .unwrap();
        }
        let out = s.load_unexpired_encrypted(&keys(), now, 10).unwrap();
        assert_eq!(out.records.len(), 1);
        assert_eq!(out.records[0].msg_id, "m2");
        assert_eq!(out.quarantined, 1);
        // Строка перемещена: в основной таблице только валидная.
        assert_eq!(s.count_encrypted().unwrap(), 1);
        assert_eq!(s.quarantine_count().unwrap(), 1);
        let listed = s.list_quarantined(10).unwrap();
        assert_eq!(listed.len(), 1);
        assert_eq!(listed[0].0, "m1");
        assert_eq!(listed[0].1, "atrest-auth-failed");
    }

    /// Неизвестный key_id (data clear / другой Keystore) → карантин с
    /// кодом unknown-key-id; записи НЕ удаляются молча навсегда.
    #[test]
    fn test_enc_unknown_key_goes_to_quarantine() {
        let s = store();
        let now = 1_000_000i64;
        s.store_encrypted(&keys(), &relay("m1", "pk_b", now), now).unwrap();
        let other_keys = StaticKeySource::single(9, 0x11);
        let out = s.load_unexpired_encrypted(&other_keys, now, 10).unwrap();
        assert_eq!(out.records.len(), 0);
        assert_eq!(out.quarantined, 1);
        let listed = s.list_quarantined(10).unwrap();
        assert_eq!(listed[0].1, "atrest-unknown-key-id");
    }

    /// Неподдерживаемая версия конверта → карантин unsupported-version.
    #[test]
    fn test_enc_unsupported_version_goes_to_quarantine() {
        let s = store();
        let now = 1_000_000i64;
        s.store_encrypted(&keys(), &relay("m1", "pk_b", now), now).unwrap();
        {
            let conn = s.conn.lock().unwrap();
            let mut env: Vec<u8> = conn
                .query_row(
                    "SELECT envelope FROM relay_records_enc WHERE msg_id = 'm1'",
                    [],
                    |row| row.get(0),
                )
                .unwrap();
            env[0] = 0xEE; // несуществующая версия
            conn.execute(
                "UPDATE relay_records_enc SET envelope = ?1 WHERE msg_id = 'm1'",
                params![env],
            )
            .unwrap();
        }
        let out = s.load_unexpired_encrypted(&keys(), now, 10).unwrap();
        assert_eq!(out.records.len(), 0);
        assert_eq!(out.quarantined, 1);
        assert_eq!(s.list_quarantined(10).unwrap()[0].1, "atrest-unsupported-version");
    }

    /// Receipt-cleanup для encrypted-пути: атомарно remove + общий tombstone.
    #[test]
    fn test_enc_remove_and_tombstone_atomic() {
        let s = store();
        let now = 1_000_000i64;
        s.store_encrypted(&keys(), &relay("m1", "pk_b", now), now).unwrap();
        assert!(s.remove_encrypted_and_tombstone("m1", now + 1).unwrap());
        assert!(!s.contains_encrypted("m1").unwrap());
        // Tombstone-таблица общая с V1-путём.
        assert!(s.has_tombstone("m1").unwrap());
        // Повторно: записи нет, tombstone остаётся.
        assert!(!s.remove_encrypted_and_tombstone("m1", now + 2).unwrap());
        assert!(s.has_tombstone("m1").unwrap());
    }

    #[test]
    fn committed_cleanup_checks_encrypted_origin_atomically() {
        let s = store();
        let now = 1_000_000;
        let mut ours = relay("ours", "pk_b", now);
        ours.origin_sender = "pk_local".into();
        let foreign = relay("foreign", "pk_b", now);
        s.store_encrypted(&keys(), &ours, now).unwrap();
        s.store_encrypted(&keys(), &foreign, now).unwrap();

        // Neither an absent RAM entry nor a missing record proves ownership.
        assert!(!s.remove_encrypted_own(&keys(), "ours", "pk_other", now + 1).unwrap());
        assert!(!s.remove_encrypted_own(&keys(), "foreign", "pk_local", now + 1).unwrap());
        assert!(!s.remove_encrypted_own(&keys(), "missing", "pk_local", now + 1).unwrap());
        assert_eq!(s.tombstone_count().unwrap(), 0);
        assert!(s.contains_encrypted("ours").unwrap());
        assert!(s.contains_encrypted("foreign").unwrap());

        // Without the at-rest key, ownership is unknown and data is retained.
        assert!(!s.remove_encrypted_own(&StaticKeySource::single(2, 0x33), "ours", "pk_local", now + 1).unwrap());
        assert!(s.contains_encrypted("ours").unwrap());
        assert!(!s.has_tombstone("ours").unwrap());

        assert!(s.remove_encrypted_own(&keys(), "ours", "pk_local", now + 2).unwrap());
        assert!(s.has_tombstone("ours").unwrap());
        assert!(s.contains_encrypted("foreign").unwrap());
        assert_eq!(s.count_encrypted().unwrap(), 1);
    }

    /// Истёкший карантин чистится тем же абсолютным дедлайном.
    #[test]
    fn test_quarantine_purged_by_expiry() {
        let s = store();
        let now = 1_000i64;
        let mut m = relay("m1", "pk_b", now);
        m.expires_at_ms = now + 100;
        s.store_encrypted(&keys(), &m, now).unwrap();
        {
            let conn = s.conn.lock().unwrap();
            conn.execute(
                "UPDATE relay_records_enc SET recipient = 'pk_evil' WHERE msg_id = 'm1'",
                [],
            )
            .unwrap();
        }
        let out = s.load_unexpired_encrypted(&keys(), now, 10).unwrap();
        assert_eq!(out.quarantined, 1);
        assert_eq!(s.quarantine_count().unwrap(), 1);

        let (rec, quar) = s.purge_expired_encrypted(now + 200).unwrap();
        assert_eq!(rec, 0);
        assert_eq!(quar, 1);
        assert_eq!(s.quarantine_count().unwrap(), 0);
    }

    /// Загрузка ограничена limit; валидные записи не страдают от соседства
    /// с карантинной в той же выборке.
    #[test]
    fn test_enc_load_bounded_and_mixed() {
        let s = store();
        let now = 1_000_000i64;
        s.store_encrypted(&keys(), &relay("m1", "pk_b", now), now).unwrap();
        s.store_encrypted(&keys(), &relay("m2", "pk_b", now), now).unwrap();
        s.store_encrypted(&keys(), &relay("m3", "pk_b", now), now).unwrap();
        {
            let conn = s.conn.lock().unwrap();
            conn.execute(
                "UPDATE relay_records_enc SET recipient = 'pk_evil' WHERE msg_id = 'm2'",
                [],
            )
            .unwrap();
        }
        let out = s.load_unexpired_encrypted(&keys(), now, 100).unwrap();
        assert_eq!(out.records.len(), 2);
        assert_eq!(out.quarantined, 1);

        let bounded = s.load_unexpired_encrypted(&keys(), now, 1).unwrap();
        assert_eq!(bounded.records.len(), 1);
    }

    /// V1-путь продолжает работать рядом с V2-таблицами (обратная
    /// совместимость внутри одного файла БД).
    #[test]
    fn test_v1_and_encrypted_paths_coexist() {
        let s = store();
        let now = 1_000_000i64;
        s.store(&relay("v1", "pk_b", now), now).unwrap();
        s.store_encrypted(&keys(), &relay("v2", "pk_b", now), now).unwrap();
        assert_eq!(s.count().unwrap(), 1);
        assert_eq!(s.count_encrypted().unwrap(), 1);
        assert!(s.contains("v1").unwrap());
        assert!(s.contains_encrypted("v2").unwrap());
        assert_eq!(s.load_unexpired(now, 10).unwrap().len(), 1);
        assert_eq!(
            s.load_unexpired_encrypted(&keys(), now, 10)
                .unwrap()
                .records
                .len(),
            1
        );
    }
    /// Storage deduplicates transport IDs, not encrypted/semantic message bodies.
    #[test]
    fn same_body_with_new_transport_ids_is_not_a_duplicate_record() {
        let s = store();
        let now = 1_000_000;
        let original = relay("stable-id", "pk_b", now);
        assert!(s.store_encrypted(&keys(), &original, now).unwrap());
        for _ in 0..100 {
            assert!(!s.store_encrypted(&keys(), &original, now).unwrap());
        }
        assert_eq!(s.count_encrypted().unwrap(), 1);
        for n in 0..100 {
            let mut repeated_body = original.clone();
            repeated_body.msg_id = format!("new-id-{n}");
            assert!(s.store_encrypted(&keys(), &repeated_body, now).unwrap());
        }
        assert_eq!(s.count_encrypted().unwrap(), 101);
    }

    #[test]
    fn maintenance_is_bounded_replay_safe_and_preserves_live_ciphertext() {
        let s = store();
        let now = 20 * 24 * 60 * 60 * 1000;
        let live = relay("own-pending", "pk_b", now);
        s.store_encrypted(&keys(), &live, now).unwrap();
        s.store_encrypted(&keys(), &relay("expired", "pk_b", now - 7_200_000), now - 7_200_000).unwrap();
        s.store(&relay("legacy-expired", "pk_b", now - 7_200_000), now - 7_200_000).unwrap();
        s.record_tombstone("fresh-replay-guard", now - 7 * 24 * 60 * 60 * 1000).unwrap();
        {
            let mut c = s.conn.lock().unwrap();
            let tx = c.transaction().unwrap();
            for i in 0..5001 { tx.execute(SQL_TOMBSTONE_ADD, params![format!("old-{i}"), now - 9 * 24 * 60 * 60 * 1000]).unwrap(); }
            tx.commit().unwrap();
        }
        let first = s.automatic_maintenance(now).unwrap();
        assert_eq!(first, (2, 0, 5000, false));
        assert_eq!(s.tombstone_count().unwrap(), 2);
        assert!(s.has_tombstone("fresh-replay-guard").unwrap());
        let second = s.automatic_maintenance(now).unwrap();
        assert_eq!(second, (0, 0, 1, false));
        let loaded = s.load_unexpired_encrypted(&keys(), now, 10).unwrap();
        assert_eq!(loaded.records, vec![live]);
    }

    #[test]
    fn repeated_unknown_cleanup_has_no_markers_and_first_seen_age_is_stable() {
        let s = store();
        for now in 0..1000 { assert!(!s.remove_encrypted_and_tombstone("unknown", now).unwrap()); }
        assert_eq!(s.tombstone_count().unwrap(), 0);
        s.record_tombstone("known", 1).unwrap();
        s.record_tombstone("known", 1000).unwrap();
        assert_eq!(s.prune_tombstones(2, 10).unwrap(), 1);
    }

    #[test]
    fn foreign_admission_budget_does_not_evict_or_reject_own_pending() {
        let s = store();
        let now = 1_000_000;
        s.store_encrypted(&keys(), &relay("own-pending", "pk_b", now), now).unwrap();
        {
            let mut c = s.conn.lock().unwrap();
            let tx = c.transaction().unwrap();
            for i in 0..19_999 { tx.execute(SQL_STORE_ENC, params![format!("synthetic-{i}"), "pk_c", now + 3_600_000, b"synthetic".as_slice()]).unwrap(); }
            tx.commit().unwrap();
        }
        assert!(matches!(s.store_foreign_encrypted(&keys(), &relay("new-foreign", "pk_c", now), now), Err(RelayStoreError::Capacity)));
        assert_eq!(s.count_encrypted().unwrap(), 20_000);
        assert!(s.contains_encrypted("own-pending").unwrap());
        assert!(s.store_encrypted(&keys(), &relay("another-own", "pk_b", now), now).unwrap());
        assert_eq!(s.count_encrypted().unwrap(), 20_001);
    }

    #[test]
    fn automatic_legacy_compaction_reclaims_disk_without_changing_live_record() {
        let dir = std::env::temp_dir().join(format!("apu-maintenance-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir(&dir).unwrap();
        let path = dir.join("synthetic.sqlite");
        // Legacy NONE-mode store with >64MiB reclaimable physical pages.
        {
            let mut c = Connection::open(&path).unwrap();
            c.execute_batch(MIGRATION_RELAY_V1).unwrap();
            c.execute_batch(MIGRATION_RELAY_V2).unwrap();
            let tx = c.transaction().unwrap();
            for i in 0..70 { tx.execute(SQL_STORE_ENC, params![format!("old-{i}"), "pk_c", 1, vec![0u8; 1024 * 1024]]).unwrap(); }
            tx.commit().unwrap();
        }
        {
            let s = RelayStore::open(&path).unwrap();
            let now = 1_000_000;
            let live = relay("own-live", "pk_b", now);
            s.store_encrypted(&keys(), &live, now).unwrap();
            let before = std::fs::metadata(&path).unwrap().len();
            let result = s.automatic_maintenance(now).unwrap();
            assert_eq!(result.0, 70);
            assert!(result.3, "legacy store must automatically compact with sufficient headroom");
            let after = std::fs::metadata(&path).unwrap().len();
            assert!(after < before / 2, "actual physical DB size must shrink");
            assert_eq!(s.load_unexpired_encrypted(&keys(), now, 10).unwrap().records, vec![live]);
            assert_eq!(s.conn.lock().unwrap().query_row("PRAGMA integrity_check", [], |r| r.get::<_, String>(0)).unwrap(), "ok");
        }
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn incremental_vacuum_step_is_bounded_and_never_exceeds_free_pages() {
        // Отчёт CUBOT KINGKONG 9 (2026-11-23): 27 724 свободных страницы при
        // auto_vacuum=2 не возвращались, потому что большой шаг обрывался по
        // пятисекундному бюджету и откатывался. Шаг обязан влезать в бюджет и
        // не просить больше, чем свободно.
        assert_eq!(incremental_vacuum_step_pages(0), 0);
        assert_eq!(incremental_vacuum_step_pages(-5), 0);
        assert_eq!(incremental_vacuum_step_pages(10), 10);
        assert_eq!(incremental_vacuum_step_pages(INCREMENTAL_VACUUM_STEP_PAGES), INCREMENTAL_VACUUM_STEP_PAGES);
        assert_eq!(incremental_vacuum_step_pages(27_724), INCREMENTAL_VACUUM_STEP_PAGES);
        assert_eq!(incremental_vacuum_step_pages(i64::MAX), INCREMENTAL_VACUUM_STEP_PAGES);
        assert!(INCREMENTAL_VACUUM_STEP_PAGES >= 256, "шаг не должен вырождаться в ноль");
    }

    #[test]
    fn interrupted_vacuum_rolls_back_without_deleting_live_payload() {
        let c = Connection::open_in_memory().unwrap();
        c.execute_batch(MIGRATION_RELAY_V1).unwrap();
        c.execute_batch(MIGRATION_RELAY_V2).unwrap();
        for i in 0..100 { c.execute(SQL_STORE_ENC, params![format!("live-{i}"), "pk_c", 999999, vec![42u8; 8192]]).unwrap(); }
        let calls = std::sync::Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let counter = calls.clone();
        c.progress_handler(10, Some(move || counter.fetch_add(1, std::sync::atomic::Ordering::Relaxed) > 20));
        assert!(c.execute_batch("VACUUM").is_err());
        c.progress_handler(0, None::<fn() -> bool>);
        assert!(calls.load(std::sync::atomic::Ordering::Relaxed) > 20);
        assert_eq!(c.query_row(SQL_COUNT_ENC, [], |r| r.get::<_, i64>(0)).unwrap(), 100);
        let body: Vec<u8> = c.query_row("SELECT envelope FROM relay_records_enc WHERE msg_id='live-0'", [], |r| r.get(0)).unwrap();
        assert_eq!(body, vec![42u8; 8192]);
        assert_eq!(c.query_row("PRAGMA integrity_check", [], |r| r.get::<_, String>(0)).unwrap(), "ok");
    }

    #[test]
    fn shutdown_cancels_queued_old_generation_maintenance_without_losing_data() {
        let s = store();
        let now = 1_000_000;
        s.store_encrypted(&keys(), &relay("own-live", "pk_b", now), now).unwrap();
        let old_epoch = s.maintenance_epoch();
        s.interrupt_for_shutdown();
        assert_eq!(s.maintenance_for_epoch(now, old_epoch).unwrap(), (0,0,0,false));
        assert_eq!(s.count_encrypted().unwrap(), 1);
        assert!(s.store_encrypted(&keys(), &relay("after-restart", "pk_b", now), now).unwrap());
        assert_eq!(s.automatic_maintenance(now).unwrap(), (0,0,0,false));
        assert_eq!(s.count_encrypted().unwrap(), 2);
    }

}
