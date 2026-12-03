import Foundation
import CSQLite
import APUMessageWire

/// Local building block only: no transport, decryption or authentication is performed here.
/// Callers MUST authenticate the peer and frame before storing incoming data or applying receipts.
/// Only sealed wire frames may be persisted; keys and plaintext do not belong in this store.
public final class MessageStore {
    public enum Failure: Error { case invalidInput, database(Int32), conflictingMessage }
    public enum Status: String { case pending, sent, delivered, received }
    public struct Record: Equatable {
        public let id: String
        public let peer: String
        public let frame: Data
        public let createdMs: Int64
        public let status: Status
    }
    private var db: OpaquePointer?
    private let lock = NSLock()
    private static let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
    private static let maxFrameBytes = SealedWire.maxWireChars

    /// Supply a private, account-specific file URL, never a public or shared location.
    public init(url: URL) throws {
        guard url.isFileURL else { throw Failure.invalidInput }
        var handle: OpaquePointer?
        let result = sqlite3_open_v2(url.path, &handle, SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE | SQLITE_OPEN_FULLMUTEX, nil)
        guard result == SQLITE_OK, let handle = handle else {
            if let handle = handle { sqlite3_close(handle) }
            throw Failure.database(result)
        }
        db = handle
        do {
            #if os(iOS)
            // Use rollback journal in the protected private container, with no unprotected WAL sidecar.
            try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: url.path)
            #endif
            try exec("PRAGMA journal_mode=DELETE; PRAGMA synchronous=FULL; PRAGMA busy_timeout=5000;")
            try exec("""
                CREATE TABLE IF NOT EXISTS messages (
                  id TEXT PRIMARY KEY NOT NULL, peer TEXT NOT NULL, frame BLOB NOT NULL,
                  created_ms INTEGER NOT NULL, status TEXT NOT NULL
                    CHECK(status IN ('pending','sent','delivered','received'))
                );
                CREATE INDEX IF NOT EXISTS retry_order ON messages(status, created_ms, id);
                """)
        } catch {
            sqlite3_close(handle); db = nil
            throw error
        }
    }

    deinit { if let db = db { sqlite3_close(db) } }

    /// Commit before attempting a network send. An exact retry is idempotent;
    /// reusing an ID for a different peer, frame or timestamp is rejected.
    public func storeOutgoing(id: String, peer: String, sealedFrame: Data, createdMs: Int64) throws {
        try store(id: id, peer: peer, frame: sealedFrame, createdMs: createdMs, status: .pending)
    }

    /// Only call after verifying the envelope and sender. Commit before sending any ACK.
    public func storeVerifiedIncoming(id: String, peer: String, sealedFrame: Data, createdMs: Int64) throws {
        try store(id: id, peer: peer, frame: sealedFrame, createdMs: createdMs, status: .received)
    }

    private func store(id: String, peer: String, frame: Data, createdMs: Int64, status: Status) throws {
        guard !id.isEmpty, id.utf8.count <= 256, !peer.isEmpty, peer.utf8.count <= 256,
              !id.contains("\0"), !peer.contains("\0"), createdMs >= 0,
              !frame.isEmpty, frame.count <= Self.maxFrameBytes,
              let wire = String(data: frame, encoding: .utf8),
              let parts = SealedWire.decode(wire), parts.ciphertext.count >= 16 else { throw Failure.invalidInput }
        lock.lock(); defer { lock.unlock() }
        try exec("BEGIN IMMEDIATE")
        do {
            if let existing = try findLocked(id: id) {
                let expectedDirection = status == .received
                guard existing.peer == peer, existing.frame == frame, existing.createdMs == createdMs,
                      (existing.status == .received) == expectedDirection else { throw Failure.conflictingMessage }
            } else {
                let stmt = try prepare("INSERT INTO messages(id,peer,frame,created_ms,status) VALUES(?,?,?,?,?)")
                defer { sqlite3_finalize(stmt) }
                try bind(id, at: 1, to: stmt); try bind(peer, at: 2, to: stmt)
                let bound = frame.withUnsafeBytes { sqlite3_bind_blob(stmt, 3, $0.baseAddress, Int32($0.count), Self.transient) }
                try check(bound); try check(sqlite3_bind_int64(stmt, 4, createdMs)); try bind(status.rawValue, at: 5, to: stmt)
                try done(stmt)
            }
            try exec("COMMIT")
        } catch {
            // Preserve the original error if rollback itself fails.
            _ = sqlite3_exec(db, "ROLLBACK", nil, nil, nil)
            throw error
        }
    }

    /// A transport accepted the attempt, but it is not yet a delivery receipt.
    public func markSent(id: String, peer: String) throws -> Bool {
        try transition(id: id, peer: peer, sql: "UPDATE messages SET status='sent' WHERE id=? AND peer=? AND status='pending'")
    }

    /// Call ONLY after authenticating a recipient receipt and matching its sender to peer.
    public func recordVerifiedDelivery(id: String, peer: String) throws -> Bool {
        try transition(id: id, peer: peer, sql: "UPDATE messages SET status='delivered' WHERE id=? AND peer=? AND status IN ('pending','sent')")
    }

    private func transition(id: String, peer: String, sql: String) throws -> Bool {
        lock.lock(); defer { lock.unlock() }
        let stmt = try prepare(sql); defer { sqlite3_finalize(stmt) }
        try bind(id, at: 1, to: stmt); try bind(peer, at: 2, to: stmt); try done(stmt)
        return sqlite3_changes(db) == 1
    }

    /// Bounded ordered retries include sent-but-unconfirmed messages after a restart.
    public func retryCandidates(limit: Int) throws -> [Record] {
        guard (1...500).contains(limit) else { throw Failure.invalidInput }
        lock.lock(); defer { lock.unlock() }
        let stmt = try prepare("SELECT id,peer,frame,created_ms,status FROM messages WHERE status IN ('pending','sent') ORDER BY created_ms,id LIMIT ?")
        defer { sqlite3_finalize(stmt) }
        try check(sqlite3_bind_int(stmt, 1, Int32(limit)))
        var records: [Record] = []
        while true {
            let result = sqlite3_step(stmt)
            if result == SQLITE_DONE { return records }
            guard result == SQLITE_ROW else { throw Failure.database(result) }
            records.append(try read(stmt))
        }
    }

    public func find(id: String) throws -> Record? {
        lock.lock(); defer { lock.unlock() }
        return try findLocked(id: id)
    }

    private func findLocked(id: String) throws -> Record? {
        let stmt = try prepare("SELECT id,peer,frame,created_ms,status FROM messages WHERE id=?")
        defer { sqlite3_finalize(stmt) }
        try bind(id, at: 1, to: stmt)
        let result = sqlite3_step(stmt)
        if result == SQLITE_DONE { return nil }
        guard result == SQLITE_ROW else { throw Failure.database(result) }
        return try read(stmt)
    }

    private func read(_ stmt: OpaquePointer) throws -> Record {
        guard let id = sqlite3_column_text(stmt, 0), let peer = sqlite3_column_text(stmt, 1),
              let blob = sqlite3_column_blob(stmt, 2), let statusText = sqlite3_column_text(stmt, 4),
              let status = Status(rawValue: String(cString: statusText)) else { throw Failure.database(SQLITE_CORRUPT) }
        return Record(id: String(cString: id), peer: String(cString: peer),
                      frame: Data(bytes: blob, count: Int(sqlite3_column_bytes(stmt, 2))),
                      createdMs: sqlite3_column_int64(stmt, 3), status: status)
    }
    private func exec(_ sql: String) throws { try check(sqlite3_exec(db, sql, nil, nil, nil)) }
    private func prepare(_ sql: String) throws -> OpaquePointer {
        var stmt: OpaquePointer?
        try check(sqlite3_prepare_v2(db, sql, -1, &stmt, nil))
        guard let stmt = stmt else { throw Failure.database(SQLITE_ERROR) }
        return stmt
    }
    private func bind(_ text: String, at index: Int32, to stmt: OpaquePointer) throws {
        try check(sqlite3_bind_text(stmt, index, text, -1, Self.transient))
    }
    private func done(_ stmt: OpaquePointer) throws {
        let result = sqlite3_step(stmt)
        guard result == SQLITE_DONE else { throw Failure.database(result) }
    }
    private func check(_ result: Int32) throws { if result != SQLITE_OK { throw Failure.database(result) } }
}
