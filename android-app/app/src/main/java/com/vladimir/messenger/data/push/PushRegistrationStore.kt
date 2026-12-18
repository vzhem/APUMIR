package com.vladimir.messenger.data.push

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteCorruptException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Log
import java.io.File
import java.io.IOException
import java.security.InvalidAlgorithmParameterException
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import java.security.cert.CertificateException
import java.util.concurrent.CancellationException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import uniffi.p2p_core.fileExchangeBindingNodeId

/**
 * Device-bound journal for locally issued wake epochs and registration sequence
 * numbers. This is a preparation component, not a Firebase integration.
 *
 * The caller must supply a peer binding already read from the established pin
 * store, not one learned from the packet being handled. Every network effect
 * must re-check the current pin and local identity. Local process/SQLite
 * serialization does not lock identity replacement or other devices. A wiped,
 * restored, or rolled-back journal cannot prove freshness and requires recovery.
 *
 * No token or capability is stored here. Epochs, device ids and route-index
 * addresses are encrypted with a non-exportable Keystore key and excluded from
 * application backup. The index stores only the opaque route hash in cleartext;
 * on an incoming wake it is only a hint: the caller must re-check the current
 * identity, peer pin, registration state and freshly derived route before use.
 * JVM strings and copies outside this class cannot be reliably zeroized.
 */
internal class PushRegistrationStore(
    context: Context,
    private val databaseFile: File = File(context.applicationContext.noBackupFilesDir, "push_registration_v1.sqlite"),
    private val keyAlias: String = "apu_push_registration_v1",
    private val maxEntries: Int = MAX_ENTRIES,
    private val bindingNodeId: (ByteArray) -> String = ::fileExchangeBindingNodeId,
    private val random: SecureRandom = SecureRandom(),
    /**
     * Куда уходит фиксированный код причины, если журнал не дался.
     *
     * Отчёт говорил только «локальное хранилище регистрации отказало», и по
     * нему нельзя было отличить кончившееся место от отозванного ключа защиты
     * или повреждённой базы — лечится это по-разному. Код фиксированный, без
     * текста исключения: сообщение исключения могло бы вынести в отчёт пути и
     * идентификаторы. По умолчанию никто не слушает, поэтому приборные тесты
     * журнала не пишут в диагностику.
     */
    private val onStorageError: (String) -> Unit = {},
) {
    private val app = context.applicationContext
    private var helper: SQLiteOpenHelper? = null

    init { require(maxEntries in 1..MAX_ENTRIES) }

    class Participants(
        val localId: String,
        val peerId: String,
        val localBinding: ByteArray,
        val pinnedPeerBinding: ByteArray,
    ) {
        override fun toString(): String = "PushRegistrationParticipants(redacted)"
    }

    sealed interface Result {
        object Missing : Result
        object Rejected : Result
        object Full : Result
        object Unavailable : Result
        class Ready(val state: PushRegistrationState.State) : Result {
            override fun toString(): String = "PushRegistrationReady(redacted)"
        }
    }

    sealed interface RouteResult {
        object Missing : RouteResult
        object Unavailable : RouteResult
        /**
         * These identifiers are only a hint; revalidate current trust and derived route.
         *
         * [registeredAtMs] is when the server last accepted a registration of
         * this exact route. The server expires registrations, so an unchanged
         * FCM token must not be treated as proof that the route is still alive.
         */
        class Found(
            val localId: String,
            val peerId: String,
            val generation: Long,
            val registeredAtMs: Long = 0,
        ) : RouteResult {
            override fun toString(): String = "PushRegisteredRoute(redacted)"
        }
    }

    sealed interface RecoveryPage {
        object Invalid : RecoveryPage
        object Unavailable : RecoveryPage
        /** Opaque hints only, not authenticated messages or permission to sync. */
        class Ready internal constructor(routes: List<String>, val next: String?) : RecoveryPage {
            val routes: List<String> = java.util.Collections.unmodifiableList(routes.toList())
            override fun toString(): String = "PushRecoveryPage(redacted)"
        }
    }

    private sealed interface IndexChange {
        object Keep : IndexChange
        object Clear : IndexChange
        class Set(val route: String) : IndexChange
    }

    fun read(participants: Participants): Result = change(participants, false, 0, write = false) { it }

    /** Persist a strictly increasing sequence before a register/revoke attempt. */
    fun reserve(participants: Participants, nowMs: Long): Result =
        change(participants, true, nowMs) { it.reserve() }

    /**
     * Creates the record for a newly pinned pair if it does not exist yet, and
     * returns the current one otherwise.
     *
     * The epoch and device id are generated here, locally, and never leave this
     * journal unencrypted: the peer only ever receives the sealed announcement.
     * This does not register anything and does not prove the peer can be
     * reached; it only makes a first `register` attempt possible.
     */
    fun ensure(participants: Participants, nowMs: Long): Result =
        change(participants, true, nowMs, write = true) { it }

    /** Index the derived route only after the matching server operation was accepted. */
    fun registered(participants: Participants, sequence: Long, tokenFingerprint: String, nowMs: Long, route: String): Result {
        if (!ROUTE.matches(route)) return Result.Rejected
        return change(participants, false, 0, index = IndexChange.Set(route)) { it.registered(sequence, tokenFingerprint, nowMs) }
    }

    /** A revoke stops local route admission immediately, even if the server is offline. */
    fun beginRevocation(participants: Participants): Result =
        change(participants, false, 0, index = IndexChange.Clear) { it.beginRevocation() }

    fun revoked(participants: Participants, sequence: Long): Result =
        change(participants, false, 0) { it.revoked(sequence) }

    fun announced(participants: Participants, generation: Long): Result =
        change(participants, false, 0) { it.announced(generation) }

    fun rotate(participants: Participants): Result =
        change(participants, false, 0, index = IndexChange.Clear) { it.rotate(randomId()) }

    /**
     * Lookup by an opaque route from FCM. This is not proof of a valid message
     * or current trust; bind the result to the live profile/pin and re-derive
     * the route before scheduling work or displaying any notification.
     */
    /**
     * Number of routes currently in the index, for diagnostics only.
     *
     * A count, never a route and never a participant id: the report must show
     * whether this device is addressable at all without exposing who with. Zero
     * is the interesting value - it means a wake cannot reach this device
     * whatever the provider does.
     */
    fun indexedRoutes(): Int? = synchronized(LOCK) {
        try {
            val db = db()
            db.rawQuery("SELECT count(*) FROM registrations", null).use { cursor ->
                if (!cursor.moveToFirst()) null else cursor.getInt(0)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    fun findRoute(route: String): RouteResult = synchronized(LOCK) {
        if (!ROUTE.matches(route)) return@synchronized RouteResult.Unavailable
        try {
            val db = db()
            db.rawQuery(
                "SELECT CASE WHEN length(record_key)=64 THEN record_key ELSE NULL END, length(address), " +
                    "CASE WHEN length(address) BETWEEN 30 AND 256 THEN address ELSE NULL END " +
                    "FROM registrations WHERE route=?", arrayOf(route),
            ).use { cursor ->
                if (!cursor.moveToFirst()) return@synchronized RouteResult.Missing
                val record = cursor.getString(0) ?: error("invalid push route record")
                check(ROUTE.matches(record) && cursor.getInt(1) in 30..256)
                val fields = decrypt(routeAad(record, route), cursor.getBlob(2)).split('|')
                check(fields.size == 3 && fields[0] == "APUPADDR1")
                val local = fields[1]
                val peer = fields[2]
                check(NODE.matches(local) && NODE.matches(peer) && local != peer && recordKey(local, peer) == record)
                val state = readStored(db, record) ?: error("push route has no registration")
                check(state.phase == PushRegistrationState.Phase.ACTIVE && state.registeredAtMs > 0)
                RouteResult.Found(local, peer, state.generation, state.registeredAtMs)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Push route index unavailable: ${error.javaClass.simpleName}")
            RouteResult.Unavailable
        }
    }

    /**
     * Bounded keyset enumeration for a future lost-FCM/full-mailbox recovery.
     * Results are only index hints: every route still needs live identity, pin,
     * journal and freshly derived-route checks before any network or UI effect.
     * The cursor is not authority and must be protected with the matching local
     * recovery state. Concurrent insertions before it require a later full pass.
     * An absent/rolled-back database still cannot be distinguished from a new
     * installation. This method does not schedule or contact any provider.
     */
    fun recoveryPage(after: String? = null, limit: Int = 16): RecoveryPage = synchronized(LOCK) {
        if (limit !in 1..16 || after != null && !ROUTE.matches(after)) return@synchronized RecoveryPage.Invalid
        try {
            val db = db()
            db.beginTransaction()
            try {
                // A valid journal cannot exceed this limit: creations check it
                // in a transaction. Do not silently scan a restored/tampered
                // oversized journal whose stable tail could exceed the scan budget.
                val oversized = db.rawQuery(
                    "SELECT 1 FROM registrations LIMIT 1 OFFSET ?", arrayOf(MAX_ENTRIES.toString()),
                ).use { it.moveToFirst() }
                if (oversized) return@synchronized RecoveryPage.Unavailable
                // Do not silently skip a malformed/partial index even when it
                // sorts before the requested cursor. The journal is bounded to
                // 2048 entries and no ciphertext or node id is loaded here.
                // SQLite's text functions stop at NUL, so both text and byte
                // lengths are required before accepting a 64-byte route.
                val damaged = db.rawQuery(
                    "SELECT 1 FROM registrations WHERE (route IS NULL AND address IS NOT NULL) OR " +
                        "(route IS NOT NULL AND (typeof(route)<>'text' OR length(route)<>64 OR " +
                        "length(CAST(route AS BLOB))<>64 OR route GLOB '*[^0-9a-f]*' OR " +
                        "typeof(address)<>'blob' OR length(address) NOT BETWEEN 30 AND 256)) LIMIT 1",
                    null,
                ).use { it.moveToFirst() }
                if (damaged) return@synchronized RecoveryPage.Unavailable
                val routes = db.rawQuery(
                    "SELECT CASE WHEN length(CAST(route AS BLOB))=64 THEN route ELSE NULL END " +
                        "FROM registrations WHERE route IS NOT NULL AND route>? ORDER BY route LIMIT ?",
                    arrayOf(after ?: "", (limit + 1).toString()),
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add(cursor.getString(0) ?: error("invalid route index"))
                    }
                }
                // Check the lookahead too: never return a partial page around a
                // corrupt record. This authenticates the index, not the peer.
                for (route in routes) {
                    if (!ROUTE.matches(route) || findRoute(route) !is RouteResult.Found) {
                        return@synchronized RecoveryPage.Unavailable
                    }
                }
                val selected = routes.take(limit)
                val next = if (routes.size > limit) selected.last() else null
                db.setTransactionSuccessful()
                RecoveryPage.Ready(selected, next)
            } finally { db.endTransaction() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // No route, address, state or exception text in diagnostics.
            Log.w(TAG, "Push recovery index unavailable: ${error.javaClass.simpleName}")
            RecoveryPage.Unavailable
        }
    }

    fun close() = synchronized(LOCK) { helper?.close(); helper = null }

    private fun change(
        participants: Participants,
        create: Boolean,
        nowMs: Long,
        write: Boolean = true,
        index: IndexChange = IndexChange.Keep,
        transition: (PushRegistrationState.State) -> PushRegistrationState.State?,
    ): Result = synchronized(LOCK) {
        if (participants.localBinding.size !in 1..512 || participants.pinnedPeerBinding.size !in 1..512 ||
            participants.localId.length !in 35..67 || participants.peerId.length !in 35..67
        ) return@synchronized Result.Rejected
        val local = participants.localBinding.copyOf()
        val peer = participants.pinnedPeerBinding.copyOf()
        try {
            if (!validParticipants(participants.localId, participants.peerId, local, peer)) return@synchronized Result.Rejected
            val localHash = PushEpochProtocol.bindingHash(local)
            val peerHash = PushEpochProtocol.bindingHash(peer)
            val record = recordKey(participants.localId, participants.peerId)
            val db = db()
            db.beginTransaction()
            try {
                val existing = readStored(db, record)
                var before = if (existing == null) {
                    if (!create) return@synchronized Result.Missing
                    if (nowMs !in 1..PushRegistrationState.MAX_NUMBER) return@synchronized Result.Rejected
                    if (count(db) >= maxEntries) return@synchronized Result.Full
                    PushRegistrationState.fresh(localHash, peerHash, nowMs, randomId(), randomId())
                        ?: return@synchronized Result.Rejected
                } else existing
                // Changed identity or pin requires explicit recovery, never overwrite.
                if (before.ownerHash != localHash || before.peerHash != peerHash) return@synchronized Result.Rejected
                if (existing != null) {
                    val indexed = hasValidIndex(db, record, participants.localId, participants.peerId)
                    check(!indexed || before.phase == PushRegistrationState.Phase.ACTIVE && before.registeredAtMs > 0)
                    // v1 journals predate the index: preserve epoch/sequence, but
                    // require a fresh server confirmation before an offer.
                    if (!indexed && before.phase == PushRegistrationState.Phase.ACTIVE && before.registeredAtMs > 0) {
                        before = before.requireReregistration()
                    }
                }
                val after = transition(before) ?: return@synchronized Result.Rejected
                if (write) {
                    val encrypted = encrypt(aad(record), after.encode(), allowCreate = count(db) == 0)
                    val values = ContentValues().apply {
                        put("payload", encrypted)
                        when (index) {
                            IndexChange.Keep -> Unit
                            IndexChange.Clear -> { putNull("route"); putNull("address") }
                            is IndexChange.Set -> {
                                put("route", index.route)
                                put("address", encrypt(routeAad(record, index.route),
                                    "APUPADDR1|${participants.localId}|${participants.peerId}", allowCreate = false))
                            }
                        }
                    }
                    if (existing == null) {
                        values.put("record_key", record)
                        // Never REPLACE: a route collision must not evict another journal.
                        check(db.insertOrThrow("registrations", null, values) != -1L)
                    } else {
                        check(db.update("registrations", values, "record_key=?", arrayOf(record)) == 1)
                    }
                }
                db.setTransactionSuccessful()
                Result.Ready(after)
            } finally { db.endTransaction() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // Never print node ids, epoch, device id, tokens, or exception messages.
            val reason = storageReason(error)
            Log.w(TAG, "Push registration storage unavailable: ${error.javaClass.simpleName} ($reason)")
            try {
                onStorageError(reason)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Диагностика не имеет права превратить отказ хранилища в падение,
                // но и не может молчать: иначе причина снова потеряется.
                Log.w(TAG, "push storage reason sink unavailable")
            }
            Result.Unavailable
        } finally {
            local.fill(0)
            peer.fill(0)
        }
    }

    /**
     * Фиксированное имя причины отказа хранилища.
     *
     * Класс исключения — единственный допустимый источник: текст исключения
     * уезжает в отчёт владельцу и может содержать путь файла, имя ключа или
     * идентификатор. Имя класса уже печаталось в системе, поэтому здесь оно
     * безопасно и достаточно, чтобы отличить «место кончилось» от «ключ защиты
     * отозван» и «база повреждена».
     */
    private fun storageReason(error: Throwable): String = when {
        error is SQLiteFullException -> "sqlite_full"
        error is SQLiteDatabaseLockedException -> "sqlite_locked"
        error is SQLiteCantOpenDatabaseException -> "sqlite_cant_open"
        error is SQLiteDiskIOException || error is SQLiteCorruptException -> "sqlite_io"
        error is SQLiteException -> "sqlite"
        error is KeyStoreException || error is UnrecoverableKeyException ||
            error is KeyPermanentlyInvalidatedException -> "keystore"
        error is InvalidKeyException || error is InvalidAlgorithmParameterException ||
            error is NoSuchAlgorithmException || error is IllegalBlockSizeException ||
            error is AEADBadTagException || error is CertificateException -> "cipher"
        error is IOException -> "io"
        // `check(...)` в журле бросает именно это: повреждённая запись, ключ,
        // которого нет, или вызов не в том состоянии. От «storage» отличаем,
        // потому что чинится это не очисткой места.
        error is IllegalStateException || error is IllegalArgumentException -> "state"
        else -> "storage"
    }

    private fun validParticipants(localId: String, peerId: String, local: ByteArray, peer: ByteArray): Boolean {
        if (!NODE.matches(localId) || !NODE.matches(peerId) || localId == peerId ||
            local.size !in 1..512 || peer.size !in 1..512 || local.contentEquals(peer)
        ) return false
        return try {
            bindingNodeId(local) == localId && bindingNodeId(peer) == peerId
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Push binding verification unavailable: ${error.javaClass.simpleName}")
            false
        }
    }

    private fun db(): SQLiteDatabase {
        if (helper == null) {
            helper = object : SQLiteOpenHelper(app, databaseFile.absolutePath, null, 2) {
                override fun onCreate(db: SQLiteDatabase) {
                    db.execSQL("CREATE TABLE registrations (record_key TEXT PRIMARY KEY NOT NULL, payload BLOB NOT NULL, route TEXT, address BLOB)")
                    db.execSQL("CREATE UNIQUE INDEX registration_route ON registrations(route)")
                }
                override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
                    check(oldVersion == 1 && newVersion == 2) { "unsupported push registration migration" }
                    db.execSQL("ALTER TABLE registrations ADD COLUMN route TEXT")
                    db.execSQL("ALTER TABLE registrations ADD COLUMN address BLOB")
                    db.execSQL("CREATE UNIQUE INDEX registration_route ON registrations(route)")
                }
            }
        }
        return helper!!.writableDatabase
    }

    private fun readStored(db: SQLiteDatabase, record: String): PushRegistrationState.State? =
        db.rawQuery(
            "SELECT length(payload), CASE WHEN length(payload) BETWEEN 30 AND 512 THEN payload ELSE NULL END " +
                "FROM registrations WHERE record_key=?", arrayOf(record),
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            check(cursor.getInt(0) in 30..512)
            PushRegistrationState.decode(decrypt(aad(record), cursor.getBlob(1))) ?: error("invalid registration state")
        }

    /** A completely absent index is a v1 record; a partial/corrupt index fails closed. */
    private fun hasValidIndex(db: SQLiteDatabase, record: String, localId: String, peerId: String): Boolean =
        db.rawQuery(
            "SELECT length(route), CASE WHEN length(route)=64 THEN route ELSE NULL END, length(address), " +
                "CASE WHEN length(address) BETWEEN 30 AND 256 THEN address ELSE NULL END " +
                "FROM registrations WHERE record_key=?", arrayOf(record),
        ).use { cursor ->
            check(cursor.moveToFirst())
            if (cursor.isNull(0) && cursor.isNull(2)) return false
            check(!cursor.isNull(0) && !cursor.isNull(2) && cursor.getInt(0) == 64 && cursor.getInt(2) in 30..256)
            val route = cursor.getString(1) ?: error("invalid route index")
            check(ROUTE.matches(route))
            check(decrypt(routeAad(record, route), cursor.getBlob(3)) == "APUPADDR1|$localId|$peerId")
            true
        }

    private fun count(db: SQLiteDatabase): Int =
        db.rawQuery("SELECT COUNT(*) FROM registrations", null).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }

    private fun secretKey(allowCreate: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        check(allowCreate) { "push registration key unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }

    private fun encrypt(aad: ByteArray, wire: String, allowCreate: Boolean): ByteArray {
        val plaintext = wire.toByteArray(Charsets.UTF_8)
        try {
            check(plaintext.size <= 384)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey(allowCreate))
            cipher.updateAAD(aad)
            val iv = cipher.iv
            check(iv.size == 12)
            return byteArrayOf(1) + iv + cipher.doFinal(plaintext)
        } finally { plaintext.fill(0) }
    }

    private fun decrypt(aad: ByteArray, blob: ByteArray): String {
        check(blob.size in 30..512 && blob[0] == 1.toByte())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(false), GCMParameterSpec(128, blob.copyOfRange(1, 13)))
        cipher.updateAAD(aad)
        val plaintext = cipher.doFinal(blob.copyOfRange(13, blob.size))
        return try { plaintext.toString(Charsets.UTF_8) } finally { plaintext.fill(0) }
    }

    private fun randomId(): String {
        repeat(4) {
            val value = ByteArray(16)
            try {
                random.nextBytes(value)
                if (value.any { byte -> byte != 0.toByte() }) {
                    return value.joinToString("") { byte -> "%02x".format(byte.toInt() and 255) }
                }
            } finally { value.fill(0) }
        }
        error("push entropy unavailable")
    }

    private fun recordKey(localId: String, peerId: String): String = PushEpochProtocol.bindingHash(
        "apu-push-registration-record-v1\u0000$localId\u0000$peerId".toByteArray(Charsets.US_ASCII),
    )

    private fun aad(record: String) = "apu-push-registration-store-v1\u0000$record".toByteArray(Charsets.US_ASCII)
    private fun routeAad(record: String, route: String) =
        "apu-push-route-index-v1\u0000$record\u0000$route".toByteArray(Charsets.US_ASCII)

    companion object {
        const val MAX_ENTRIES = 2048
        private const val TAG = "PushRegistrationStore"
        private val LOCK = Any()
        private val NODE = Regex("^pk_[0-9a-f]{32}([0-9a-f]{32})?$")
        private val ROUTE = Regex("^[0-9a-f]{64}$")
    }
}
