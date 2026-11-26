package com.vladimir.messenger.service

import java.security.MessageDigest
import java.util.LinkedHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Avoid repeating expensive envelope opening/routing for an identical packet
 * whose ACK has already been queued in this process. The bounded cache uses
 * sender/message ID as a key and stores only a SHA-256 wire fingerprint, never
 * the message text or ciphertext.
 *
 * A reused transport ID with different wire bytes is deliberately NOT treated
 * as a duplicate. Entries are added only after the normal handler elects to
 * ACK, so failed/unfinished handling remains eligible for retry.
 */
internal object IncomingAckDeduplicator {
    private const val MAX_ENTRIES = 4_096
    private val lock = Any()
    private val entries = object : LinkedHashMap<Key, Entry>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Entry>): Boolean =
            size > MAX_ENTRIES
    }
    private val skippedDuplicates = AtomicLong(0L)

    /** Returns the prior room-commit bit when this is an identical ACKed packet; otherwise null. */
    fun previouslyAcknowledged(senderId: String, messageId: String, wireText: String): Boolean? {
        val key = Key(senderId, messageId)
        val entry = synchronized(lock) { entries[key] } ?: return null
        if (!MessageDigest.isEqual(entry.fingerprint, fingerprint(wireText))) return null
        skippedDuplicates.incrementAndGet()
        return entry.roomCommitted
    }

    fun recordAcknowledged(
        senderId: String,
        messageId: String,
        wireText: String,
        roomCommitted: Boolean,
    ) {
        val entry = Entry(fingerprint(wireText), roomCommitted)
        synchronized(lock) {
            entries[Key(senderId, messageId)] = entry
        }
    }

    fun acknowledgeDuplicate(senderId: String, messageId: String, wireText: String): Boolean {
        val roomCommitted = previouslyAcknowledged(senderId, messageId, wireText) ?: return false
        return sendDeliveryAck(messageId, senderId, wireText, roomCommitted)
    }

    fun sendDeliveryAck(
        messageId: String,
        senderId: String,
        wireText: String,
        roomCommitted: Boolean = false,
    ): Boolean {
        val accepted = com.vladimir.messenger.data.RustBridge.sendDeliveryAck(
            messageId,
            senderId,
            roomCommitted = roomCommitted,
        )
        recordIfAckAccepted(senderId, messageId, wireText, roomCommitted, accepted)
        return accepted
    }

    internal fun recordIfAckAccepted(
        senderId: String,
        messageId: String,
        wireText: String,
        roomCommitted: Boolean,
        accepted: Boolean,
    ) {
        if (accepted) recordAcknowledged(senderId, messageId, wireText, roomCommitted)
    }

    /** Privacy-safe process-local metric for the next apu-diag/6 snapshot. */
    fun reportLine(): String = synchronized(lock) {
        "дедуп входящих: кэш=${entries.size}/$MAX_ENTRIES · повторов пропущено=${skippedDuplicates.get()}"
    }

    private fun fingerprint(text: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))

    private data class Key(val senderId: String, val messageId: String)
    private data class Entry(val fingerprint: ByteArray, val roomCommitted: Boolean)
}
