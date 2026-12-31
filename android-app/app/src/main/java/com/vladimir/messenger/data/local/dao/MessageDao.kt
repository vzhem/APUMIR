package com.vladimir.messenger.data.local.dao

import androidx.room.*
import com.vladimir.messenger.data.local.MessagePinPolicy
import com.vladimir.messenger.data.local.entity.MessageEntity
import kotlinx.coroutines.flow.Flow

/** Результат атомарного изменения закрепа. */
enum class MessagePinMutation {
    UPDATED,
    UNCHANGED,
    LIMIT_REACHED,
    SCOPE_CONFLICT,
    NOT_FOUND,
}

/** р239: агрегат для уборки мусора «печатает…» (чат -> сколько строк). */
data class TypingJunkRow(val chatId: String, val count: Int)

/** Delivery ACK rows written by pre-fix versions (chat -> how many rows). */
data class DeliveryAckJunkRow(val chatId: String, val count: Int)

/** Only the sender and control text are needed when repairing a legacy ACK row. */
data class DeliveryAckJunkReceipt(val senderId: String, val content: String)

// SQLite's default TRIM removes only U+0020. Include Kotlin's whitespace set
// for legacy blank recipients; runtime rechecks every selected row. Embedded
// NUL is rejected because SQLite text functions and Kotlin can disagree on it.
private const val RETRY_BLANK_RECIPIENT =
    "TRIM(m.recipientId, CHAR(9,10,11,12,13,28,29,30,31,32,160,5760," +
        "8192,8193,8194,8195,8196,8197,8198,8199,8200,8201,8202,8232,8233,8239,8287,12288)) = ''"
private const val RETRY_NO_NUL = "INSTR(m.recipientId, CHAR(0)) = 0"
private const val RETRY_PEER_SCOPE =
    "(m.recipientId = :peerId OR " + RETRY_BLANK_RECIPIENT + " OR (" +
        "m.recipientId NOT GLOB 'pk_*' AND INSTR(m.recipientId, 'node=pk_') > 0 " +
        "AND SUBSTR(m.recipientId, INSTR(m.recipientId, 'node=pk_') + 5, LENGTH(:peerId)) = :peerId " +
        "AND SUBSTR(m.recipientId, INSTR(m.recipientId, 'node=pk_') + 5 + LENGTH(:peerId), 1) IN ('', '&')))"
private const val RETRY_PERSONAL_SCOPE =
    "(" + RETRY_NO_NUL + " AND (m.recipientId GLOB 'pk_*' OR INSTR(m.recipientId, 'node=pk_') > 0 " +
        "OR (" + RETRY_BLANK_RECIPIENT + " AND INSTR(c.contactId, CHAR(0)) = 0 " +
        "AND (c.contactId GLOB 'pk_*' OR INSTR(c.contactId, 'node=pk_') > 0))))"

@Dao
interface MessageDao {
    /** Direct-chat startup reads only the newest window, not the entire lifetime of the chat. */
    @Query(
        "SELECT * FROM messages WHERE chatId = :chatId " +
            "ORDER BY timestamp DESC, id DESC LIMIT :limit"
    )
    fun observeRecentMessages(chatId: String, limit: Int): Flow<List<MessageEntity>>

    /** Older direct-chat rows are fetched only when the user scrolls to the top. */
    @Query(
        "SELECT * FROM messages WHERE chatId = :chatId AND " +
            "(timestamp < :beforeTimestamp OR (timestamp = :beforeTimestamp AND id < :beforeId)) " +
            "ORDER BY timestamp DESC, id DESC LIMIT :limit"
    )
    suspend fun getOlderMessages(
        chatId: String,
        beforeTimestamp: Long,
        beforeId: String,
        limit: Int,
    ): List<MessageEntity>

    /**
     * Сообщения группы с визитками файлов (APUFILE1) — медиатека группы
     * показывает и то, что ещё не скачано целиком: сначала по визитке
     * видно, что файл вообще есть (задача 37).
     */
    @Query(
        "SELECT * FROM messages WHERE chatId = :chatId AND content LIKE '%APUFILE1:%' " +
            "ORDER BY timestamp DESC, id DESC LIMIT :limit"
    )
    suspend fun getGroupFileMarkerMessages(chatId: String, limit: Int): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity)
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMessageIgnore(message: MessageEntity): Long

    /** р226: свежесть переписки - обмен «кто отстал» между устройствами. */
    @Query("SELECT MAX(timestamp) FROM messages")
    suspend fun maxTimestamp(): Long?

    /** р226: хвост переписки для догана отставшего устройства зеркала. */
    @Query("SELECT * FROM messages WHERE timestamp > :since ORDER BY timestamp ASC LIMIT :lim")
    suspend fun messagesSince(since: Long, lim: Int): List<MessageEntity>

    /** Group/channel history is copied by the account snapshot; do not replay it
     * through the personal MirrorRow route, which would create a fake DM chat. */
    @Query(
        "SELECT m.* FROM messages m " +
            "WHERE m.timestamp > :since " +
            "AND NOT EXISTS (SELECT 1 FROM groups g WHERE g.id = m.chatId) " +
            "ORDER BY m.timestamp ASC LIMIT :lim",
    )
    suspend fun personalMessagesSince(since: Long, lim: Int): List<MessageEntity>

    /** The v42 outbox index avoids walking old SENT history on each shadow page. */
    @Query(
        "SELECT m.* FROM messages m INDEXED BY index_messages_outbox_status_order WHERE m.isFromMe = 1 " +
            "AND m.status IN ('PENDING', 'QUEUED_OFFLINE') AND m.channel <> 'GROUP' " +
            "AND (m.topicId IS NULL OR m.topicId = '') " +
            "AND NOT EXISTS (SELECT 1 FROM groups g WHERE g.id = m.chatId) " +
            "ORDER BY m.timestamp ASC, m.id ASC LIMIT :lim",
    )
    suspend fun pendingMirrorOutgoing(lim: Int): List<MessageEntity>

    /** Continue the same personal-only window, including rows with equal timestamps. */
    @Query(
        "SELECT m.* FROM messages m INDEXED BY index_messages_outbox_status_order WHERE m.isFromMe = 1 " +
            "AND m.status IN ('PENDING', 'QUEUED_OFFLINE') AND m.channel <> 'GROUP' " +
            "AND (m.topicId IS NULL OR m.topicId = '') " +
            "AND NOT EXISTS (SELECT 1 FROM groups g WHERE g.id = m.chatId) " +
            "AND m.timestamp >= :afterTimestamp AND (m.timestamp > :afterTimestamp OR " +
            "(m.timestamp = :afterTimestamp AND m.id > :afterId)) " +
            "ORDER BY m.timestamp ASC, m.id ASC LIMIT :lim",
    )
    suspend fun pendingMirrorOutgoingAfter(afterTimestamp: Long, afterId: String, lim: Int): List<MessageEntity>

    /** A finite visit budget ends each pass even if new rows are being added. */
    @Query(
        "SELECT COUNT(*) FROM messages m INDEXED BY index_messages_outbox_status_order WHERE m.isFromMe = 1 " +
            "AND m.status IN ('PENDING', 'QUEUED_OFFLINE') AND m.channel <> 'GROUP' " +
            "AND (m.topicId IS NULL OR m.topicId = '') " +
            "AND NOT EXISTS (SELECT 1 FROM groups g WHERE g.id = m.chatId)",
    )
    suspend fun countPendingMirrorOutgoing(): Int

    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE id = :messageId)")
    suspend fun messageExists(messageId: String): Boolean


    @Query("UPDATE messages SET status = :status WHERE id = :messageId")
    suspend fun updateMessageStatus(messageId: String, status: String)

    /** Retry result must never downgrade a delivery ACK that raced the network call. */
    @Query(
        "UPDATE messages SET status = :status, channel = :channel WHERE id = :messageId " +
            "AND isFromMe = 1 AND status IN ('PENDING', 'QUEUED_OFFLINE', 'SENT', 'FAILED')"
    )
    suspend fun updateOutgoingRetryResult(messageId: String, status: String, channel: String): Int

    /** A failed first send must not undo a successful concurrent retry or an ACK. */
    @Query(
        "UPDATE messages SET status = 'QUEUED_OFFLINE', channel = 'STORE_FORWARD' WHERE id = :messageId " +
            "AND isFromMe = 1 AND status IN ('PENDING', 'QUEUED_OFFLINE')"
    )
    suspend fun queueAfterInitialSendFailure(messageId: String): Int

    /** User may retry an expired/cancelled file, but delivered file rows stay terminal. */
    @Query(
        "UPDATE messages SET status = 'FILE_EXPIRED' WHERE id = :messageId " +
            "AND isFromMe = 1 AND status = 'LOCAL_FILE'"
    )
    suspend fun markOutgoingFileExpired(messageId: String): Int

    @Query(
        "UPDATE messages SET status = 'LOCAL_FILE' WHERE id = :messageId " +
            "AND isFromMe = 1 AND status IN ('LOCAL_FILE', 'FILE_EXPIRED')"
    )
    suspend fun markOutgoingFileRequeued(messageId: String): Int

    /** Only terminal outgoing rows may release locally held relay copies after restart. */
    @Query("SELECT id FROM messages WHERE id IN (:messageIds) AND isFromMe = 1 AND status IN ('DELIVERED', 'READ')")
    suspend fun terminalOutgoingIds(messageIds: List<String>): List<String>

    /** A delivery ACK can update only an outgoing message, and must not downgrade READ. */
    @Query(
        "UPDATE messages SET status = 'DELIVERED' WHERE id = :messageId " +
            "AND isFromMe = 1 AND status IN ('PENDING', 'QUEUED_OFFLINE', 'SENT', 'FAILED', 'LOCAL_FILE', 'FILE_EXPIRED')"
    )
    suspend fun markOutgoingMessageDelivered(messageId: String): Int

    /**
     * Чужие сообщения в чате - за них отправителю уходит отчёт «прочитано».
     * Берём последние: старые он уже видел отмеченными.
     */
    @Query(
        "SELECT * FROM messages WHERE chatId = :chatId AND isFromMe = 0 " +
            "ORDER BY timestamp DESC LIMIT :limit"
    )
    suspend fun recentIncoming(chatId: String, limit: Int): List<MessageEntity>

    /** Отметить свои сообщения прочитанными по отчёту собеседника. */
    @Query(
        "UPDATE messages SET status = 'READ' WHERE id IN (:messageIds) " +
            "AND isFromMe = 1 AND status <> 'READ'"
    )
    suspend fun markReadByIds(messageIds: List<String>): Int

    @Query("SELECT id FROM messages WHERE chatId = :chatId ORDER BY timestamp, id LIMIT :limit")
    suspend fun chatMessageIdsForClear(chatId: String, limit: Int): List<String>

    @Query("DELETE FROM messages WHERE chatId = :chatId AND id IN (:ids)")
    suspend fun deleteChatMessages(chatId: String, ids: List<String>): Int

    @Query("DELETE FROM messages WHERE chatId = :chatId")
    suspend fun deleteMessagesForChat(chatId: String)

    @Query("SELECT * FROM messages WHERE id = :messageId")
    suspend fun getMessageById(messageId: String): MessageEntity?

    /** Start with this contact's chats and their existing index, not the global outbox. */
    @Query(
        "SELECT m.* FROM chats c CROSS JOIN messages m INDEXED BY index_messages_chatId_timestamp " +
            "WHERE c.contactId = :peerId AND m.chatId = c.id AND m.isFromMe = 1 " +
            "AND m.status IN ('PENDING', 'QUEUED_OFFLINE') " +
            // Filter before LIMIT so unrelated rows cannot starve this peer.
            "AND " + RETRY_NO_NUL + " AND " + RETRY_PEER_SCOPE + " " +
            "ORDER BY m.timestamp ASC, m.id ASC LIMIT :limit"
    )
    suspend fun getRetryableOutgoingForPeer(peerId: String, limit: Int): List<MessageEntity>

    /** Continue a peer's bounded discovery scan without repeatedly visiting its oldest rows. */
    @Query(
        "SELECT m.* FROM chats c CROSS JOIN messages m INDEXED BY index_messages_chatId_timestamp " +
            "WHERE c.contactId = :peerId AND m.chatId = c.id AND m.isFromMe = 1 " +
            "AND m.status IN ('PENDING', 'QUEUED_OFFLINE') " +
            "AND " + RETRY_NO_NUL + " AND " + RETRY_PEER_SCOPE + " " +
            "AND m.timestamp >= :afterTimestamp AND (m.timestamp > :afterTimestamp OR " +
            "(m.timestamp = :afterTimestamp AND m.id > :afterId)) " +
            "ORDER BY m.timestamp ASC, m.id ASC LIMIT :limit"
    )
    suspend fun getRetryableOutgoingForPeerAfter(
        peerId: String, afterTimestamp: Long, afterId: String, limit: Int,
    ): List<MessageEntity>

    /**
     * р245: содержимое последних строк переписки - для насоса медиа. По нему
     * тень находит ссылки на гифки, байтов которых у неё ещё нет, и просит их
     * у активного устройства.
     */
    @Query("SELECT content FROM messages ORDER BY timestamp DESC LIMIT :limit")
    suspend fun recentContents(limit: Int): List<String>

    /** Personal text sent to a transport is not yet confirmed by the recipient's app. */
    @Query(
        "SELECT COUNT(*) FROM messages m INNER JOIN chats c ON c.id = m.chatId " +
            "WHERE m.isFromMe = 1 AND m.status = 'SENT' AND m.channel <> 'GROUP' " +
            "AND " + RETRY_PERSONAL_SCOPE + " " +
            "AND NOT EXISTS (SELECT 1 FROM groups g WHERE g.id = m.chatId) " +
            "AND m.id NOT GLOB 'deferred_*' AND m.content NOT GLOB 'APUGIFREF1|*' " +
            "AND (m.topicId IS NULL OR m.topicId = '')"
    )
    suspend fun countUnconfirmedPersonalSent(): Int

    @Query(
        "SELECT m.* FROM messages m INNER JOIN chats c ON c.id = m.chatId " +
            "WHERE m.isFromMe = 1 AND m.status = 'SENT' AND m.channel <> 'GROUP' " +
            "AND " + RETRY_PERSONAL_SCOPE + " " +
            "AND NOT EXISTS (SELECT 1 FROM groups g WHERE g.id = m.chatId) " +
            "AND m.id NOT GLOB 'deferred_*' AND m.content NOT GLOB 'APUGIFREF1|*' " +
            "AND (m.topicId IS NULL OR m.topicId = '') " +
            "ORDER BY m.timestamp ASC, m.id ASC LIMIT :limit"
    )
    suspend fun getUnconfirmedPersonalSent(limit: Int): List<MessageEntity>

    @Query(
        "SELECT m.* FROM messages m INNER JOIN chats c ON c.id = m.chatId " +
            "WHERE m.isFromMe = 1 AND m.status = 'SENT' AND m.channel <> 'GROUP' " +
            "AND " + RETRY_PERSONAL_SCOPE + " " +
            "AND NOT EXISTS (SELECT 1 FROM groups g WHERE g.id = m.chatId) " +
            "AND m.id NOT GLOB 'deferred_*' AND m.content NOT GLOB 'APUGIFREF1|*' " +
            "AND (m.topicId IS NULL OR m.topicId = '') AND m.timestamp >= :afterTimestamp " +
            "AND (m.timestamp > :afterTimestamp OR (m.timestamp = :afterTimestamp AND m.id > :afterId)) " +
            "ORDER BY m.timestamp ASC, m.id ASC LIMIT :limit"
    )
    suspend fun getUnconfirmedPersonalSentAfter(afterTimestamp: Long, afterId: String, limit: Int): List<MessageEntity>

    /** Keyset pagination prevents an unreachable oldest message from starving later chats. */
    @Query("SELECT * FROM messages WHERE isFromMe = 1 AND status IN ('PENDING', 'QUEUED_OFFLINE') ORDER BY timestamp ASC, id ASC LIMIT :limit")
    suspend fun getRetryableOutgoingMessages(limit: Int): List<MessageEntity>

    @Query(
        "SELECT * FROM messages WHERE isFromMe = 1 AND status IN ('PENDING', 'QUEUED_OFFLINE') " +
            "AND timestamp >= :afterTimestamp AND (timestamp > :afterTimestamp OR " +
            "(timestamp = :afterTimestamp AND id > :afterId)) " +
            "ORDER BY timestamp ASC, id ASC LIMIT :limit"
    )
    suspend fun getRetryableOutgoingMessagesAfter(afterTimestamp: Long, afterId: String, limit: Int): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE chatId = :chatId AND isFromMe = 1 ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentOutgoingMessagesForChat(chatId: String, limit: Int): List<MessageEntity>


    /** Like the pending discovery query, filter saved recipients before the bounded recent window. */
    @Query(
        "SELECT m.* FROM messages m WHERE m.chatId = :chatId AND m.isFromMe = 1 " +
            "AND m.status IN ('PENDING', 'QUEUED_OFFLINE', 'SENT') " +
            "AND " + RETRY_NO_NUL + " AND " + RETRY_PEER_SCOPE + " " +
            "ORDER BY m.timestamp DESC, m.id DESC LIMIT :limit"
    )
    suspend fun getUnconfirmedOutgoingMessages(chatId: String, peerId: String, limit: Int): List<MessageEntity>

    /** Continue the descending discovery window with the same recipient filter. */
    @Query(
        "SELECT m.* FROM messages m WHERE m.chatId = :chatId AND m.isFromMe = 1 " +
            "AND m.status IN ('PENDING', 'QUEUED_OFFLINE', 'SENT') " +
            "AND " + RETRY_NO_NUL + " AND " + RETRY_PEER_SCOPE + " " +
            "AND m.timestamp <= :beforeTimestamp AND (m.timestamp < :beforeTimestamp OR " +
            "(m.timestamp = :beforeTimestamp AND m.id < :beforeId)) " +
            "ORDER BY m.timestamp DESC, m.id DESC LIMIT :limit"
    )
    suspend fun getUnconfirmedOutgoingMessagesBefore(
        chatId: String, peerId: String, beforeTimestamp: Long, beforeId: String, limit: Int,
    ): List<MessageEntity>

    @Query("UPDATE messages SET channel = :channel WHERE id = :messageId")
    suspend fun updateMessageChannel(messageId: String, channel: String)


    @Query("SELECT * FROM messages ORDER BY timestamp DESC")
    fun observeAll(): Flow<List<MessageEntity>>

    /** Newly inserted local work, irrespective of the sender's clock or delivery delay. */
    @Query(
        "SELECT * FROM messages WHERE isFromMe = 0 AND notificationPending = 1 " +
            "AND (recipientId = :recipientId OR recipientId = '') ORDER BY rowid ASC LIMIT 512"
    )
    fun observePendingNotifications(recipientId: String): Flow<List<MessageEntity>>

    /** Legacy atomic claim, retained for existing callers and schema tests. */
    @Query("UPDATE messages SET notificationPending = 0 WHERE id = :id AND notificationPending = 1 AND isFromMe = 0")
    suspend fun claimPendingNotification(id: String): Int

    /** A direct-chat read consumes only work that was already present in this transaction. */
    @Query(
        "UPDATE messages SET notificationPending = 0 WHERE chatId = :chatId " +
            "AND isFromMe = 0 AND notificationPending = 1 AND channel <> 'GROUP' " +
            "AND (topicId IS NULL OR topicId = '') " +
            "AND NOT EXISTS (SELECT 1 FROM groups WHERE groups.id = messages.chatId)"
    )
    suspend fun clearPendingForReadDirectChat(chatId: String): Int

    /** Post first, then clear only the exact content/recipient snapshot that was shown. */
    @Query(
        "UPDATE messages SET notificationPending = 0 WHERE id = :id AND notificationPending = 1 AND isFromMe = 0 " +
            "AND chatId = :chatId AND senderId = :senderId AND recipientId = :recipientId " +
            "AND content = :content AND timestamp = :timestamp AND topicId IS :topicId AND channel = :channel"
    )
    suspend fun completePendingNotification(
        id: String, chatId: String, senderId: String, recipientId: String, content: String,
        timestamp: Long, topicId: String?, channel: String,
    ): Int

    /** Capture a finite upper bound, so newer arrivals cannot starve a retry. */
    @Query(
        "SELECT MAX(rowid) FROM messages WHERE isFromMe = 0 AND notificationPending = 1 " +
            "AND (recipientId = :recipientId OR recipientId = '')"
    )
    suspend fun maxPendingNotificationRowId(recipientId: String): Long?

    /** Resume the same bounded local pass; message contents are re-read before posting. */
    @Query(
        "SELECT rowid AS sequence, id FROM messages WHERE isFromMe = 0 AND notificationPending = 1 " +
            "AND (recipientId = :recipientId OR recipientId = '') AND (:after IS NULL OR rowid > :after) AND rowid <= :through " +
            "ORDER BY rowid ASC LIMIT :limit"
    )
    suspend fun pendingNotificationPage(recipientId: String, after: Long?, through: Long, limit: Int): List<PendingNotificationCandidate>

    // ── Группы и темы (v8) ──────────────────────────────────────────────────
    @Query("SELECT * FROM messages WHERE chatId = :chatId AND topicId = :topicId ORDER BY timestamp ASC, id ASC")
    fun observeTopicMessages(chatId: String, topicId: String): Flow<List<MessageEntity>>

    /**
     * Все сообщения чата разом, без разреза по темам.
     *
     * Нужно ленте канала: пост - это первое сообщение темы, а число
     * комментариев считается по остальным сообщениям той же темы.
     */
    @Query("SELECT * FROM messages WHERE chatId = :chatId ORDER BY timestamp ASC, id ASC")
    fun observeChatMessages(chatId: String): Flow<List<MessageEntity>>

    // Общие GroupWire-закрепы одной темы: личный pin публикации канала
    // (pinnedBy == null) не попадает в список обсуждения.
    @Query(
        "SELECT * FROM messages WHERE chatId = :chatId AND topicId = :topicId " +
            "AND isPinned = 1 AND pinnedBy IS NOT NULL ORDER BY pinnedAtMs DESC"
    )
    fun observePinnedMessages(chatId: String, topicId: String): Flow<List<MessageEntity>>

    @Query(
        "SELECT * FROM messages WHERE chatId = :chatId AND topicId = :topicId " +
            "AND isPinned = 1 AND pinnedBy IS NOT NULL ORDER BY pinnedAtMs DESC"
    )
    suspend fun getPinnedMessages(chatId: String, topicId: String): List<MessageEntity>

    // Закрепы личного чата без темы. Публикации канала имеют topicId и
    // отображаются по потоку публикаций, а не этим запросом.
    @Query(
        "SELECT * FROM messages WHERE chatId = :chatId " +
            "AND (topicId IS NULL OR topicId = '') AND isPinned = 1 " +
            "AND pinnedBy IS NULL " +
            "ORDER BY pinnedAtMs DESC"
    )
    fun observePinnedChatMessages(chatId: String): Flow<List<MessageEntity>>

    // Личные закрепы канала. Комментарии с общим GroupWire-pin имеют pinnedBy.
    @Query(
        "SELECT * FROM messages WHERE chatId = :chatId AND isPinned = 1 " +
            "AND pinnedBy IS NULL ORDER BY pinnedAtMs DESC"
    )
    fun observePinnedChannelPosts(chatId: String): Flow<List<MessageEntity>>

    @Query("SELECT COUNT(*) FROM messages WHERE chatId = :chatId AND isPinned = 1 AND pinnedBy IS NULL")
    suspend fun countPinnedInChat(chatId: String): Int

    @Query(
        "SELECT COUNT(*) FROM messages WHERE chatId = :chatId " +
            "AND COALESCE(topicId, '') = :topicId AND isPinned = 1 AND pinnedBy IS NOT NULL"
    )
    suspend fun countPinnedInTopic(chatId: String, topicId: String): Int

    /** Первый обычный текст темы — публикация канала; APUIMGP1 — только служебные части. */
    @Query(
        "SELECT id FROM messages WHERE chatId = :chatId " +
            "AND COALESCE(topicId, '') = :topicId AND content NOT LIKE 'APUIMGP1:%' " +
            "ORDER BY timestamp ASC, id ASC LIMIT 1"
    )
    suspend fun firstTextMessageIdInTopic(chatId: String, topicId: String): String?

    /** Количество закреплённых публикаций канала (комментарии не считаются). */
    @Query(
        "SELECT COUNT(*) FROM messages AS pinned WHERE pinned.chatId = :chatId " +
            "AND pinned.isPinned = 1 AND pinned.pinnedBy IS NULL " +
            "AND pinned.topicId IS NOT NULL AND pinned.topicId != '' " +
            "AND pinned.content NOT LIKE 'APUIMGP1:%' AND pinned.id IN (" +
            "SELECT head.id FROM messages AS head WHERE head.chatId = :chatId " +
            "AND head.topicId IS NOT NULL AND head.topicId != '' " +
            "AND head.content NOT LIKE 'APUIMGP1:%' AND head.id = (" +
            "SELECT first.id FROM messages AS first WHERE first.chatId = head.chatId " +
            "AND first.topicId = head.topicId AND first.content NOT LIKE 'APUIMGP1:%' " +
            "ORDER BY first.timestamp ASC, first.id ASC LIMIT 1))"
    )
    suspend fun countPinnedChannelPosts(chatId: String): Int

    @Query("UPDATE messages SET isPinned = :pinned, pinnedAtMs = :atMs, pinnedBy = :by WHERE id = :messageId")
    suspend fun updatePinned(messageId: String, pinned: Boolean, atMs: Long?, by: String?)

    /** Лимит закрепов личного чата: максимум 10 на chatId; лента канала считает публикации отдельно. */
    @Transaction
    suspend fun updatePinnedWithinChatLimit(
        messageId: String,
        pinned: Boolean,
        atMs: Long?,
        by: String?,
    ): MessagePinMutation {
        val message = getMessageById(messageId) ?: return MessagePinMutation.NOT_FOUND
        if (message.isPinned && message.pinnedBy != null) return MessagePinMutation.SCOPE_CONFLICT
        if (message.isPinned == pinned) return MessagePinMutation.UNCHANGED
        if (pinned && !MessagePinPolicy.canAddPin(countPinnedInChat(message.chatId))) {
            return MessagePinMutation.LIMIT_REACHED
        }
        updatePinned(messageId, pinned, atMs, by)
        return MessagePinMutation.UPDATED
    }

    /** Лимит закрепов публикаций канала: максимум 10 на всю ленту, комментарии идут по темам. */
    @Transaction
    suspend fun updatePinnedChannelPostWithinLimit(
        channelId: String,
        messageId: String,
        pinned: Boolean,
        atMs: Long?,
        by: String?,
    ): MessagePinMutation {
        val message = getMessageById(messageId) ?: return MessagePinMutation.NOT_FOUND
        val topicId = message.topicId?.takeIf { it.isNotBlank() }
            ?: return MessagePinMutation.NOT_FOUND
        if (message.chatId != channelId || firstTextMessageIdInTopic(channelId, topicId) != messageId) {
            return MessagePinMutation.NOT_FOUND
        }
        if (message.isPinned && message.pinnedBy != null) return MessagePinMutation.SCOPE_CONFLICT
        if (message.isPinned == pinned) return MessagePinMutation.UNCHANGED
        if (pinned && !MessagePinPolicy.canAddPin(countPinnedChannelPosts(channelId))) {
            return MessagePinMutation.LIMIT_REACHED
        }
        updatePinned(messageId, pinned, atMs, by)
        return MessagePinMutation.UPDATED
    }

    /** Лимит закрепов одной темы группы/обсуждения канала: максимум 10 на пару chatId/topicId. */
    @Transaction
    suspend fun updatePinnedWithinTopicLimit(
        chatId: String,
        topicId: String,
        messageId: String,
        pinned: Boolean,
        atMs: Long?,
        by: String?,
    ): MessagePinMutation {
        val message = getMessageById(messageId) ?: return MessagePinMutation.NOT_FOUND
        if (message.chatId != chatId || message.topicId.orEmpty() != topicId) {
            return MessagePinMutation.NOT_FOUND
        }
        if (message.isPinned && message.pinnedBy == null) return MessagePinMutation.SCOPE_CONFLICT
        if (message.isPinned == pinned) return MessagePinMutation.UNCHANGED
        if (pinned && !MessagePinPolicy.canAddPin(countPinnedInTopic(chatId, topicId))) {
            return MessagePinMutation.LIMIT_REACHED
        }
        updatePinned(messageId, pinned, atMs, by)
        return MessagePinMutation.UPDATED
    }

    @Query("SELECT COUNT(*) FROM messages WHERE chatId = :chatId AND topicId = :topicId")
    suspend fun countTopicMessages(chatId: String, topicId: String): Int

    /**
     * Сообщения темы разом, без подписки: нужны владельцу канала, чтобы
     * дослать опоздавшему подписчику пост с фотографиями.
     */
    @Query("SELECT * FROM messages WHERE chatId = :chatId AND topicId = :topicId ORDER BY timestamp ASC, id ASC")
    suspend fun getTopicMessages(chatId: String, topicId: String): List<MessageEntity>

    /** Время самого свежего сообщения темы (null - тема пуста); без загрузки всей темы. */
    @Query("SELECT MAX(timestamp) FROM messages WHERE chatId = :chatId AND topicId = :topicId")
    suspend fun latestTopicTimestamp(chatId: String, topicId: String): Long?

    /**
     * р250: когда ЭТОТ участник последний раз писал в группу (0 - ещё ни разу).
     *
     * По нему считается ожидание медленного режима: отсчёт идёт от моего
     * предыдущего сообщения, а не от чужих, - иначе участник наказывался бы за
     * чужую болтовню. Тема не важна: режим один на всю группу.
     */
    @Query("SELECT MAX(timestamp) FROM messages WHERE chatId = :chatId AND senderId = :senderId AND isFromMe = 1 AND timestamp <= :nowMs")
    suspend fun lastOutgoingAt(chatId: String, senderId: String, nowMs: Long): Long?

    /**
     * р250: приклеить к сообщению цитату ответа.
     *
     * Цитата приезжает отдельным конвертом `mrep` (старые телефоны его не
     * знают и просто показывают сообщение без цитаты), поэтому колонки
     * заполняются уже после вставки самой строки.
     */
    @Query(
        "UPDATE messages SET replyToId = :replyToId, replyAuthor = :replyAuthor, replyText = :replyText " +
            "WHERE id = :messageId AND chatId = :groupId AND senderId = :senderId " +
            "AND EXISTS (SELECT 1 FROM groups g WHERE g.id = messages.chatId AND g.isLeft = 0 " +
            "AND ((g.ownerId = :senderId AND NOT EXISTS (SELECT 1 FROM group_members ownerMember " +
            "WHERE ownerMember.groupId = g.id AND ownerMember.nodeId = :senderId AND ownerMember.isBanned = 1)) " +
            "OR EXISTS (SELECT 1 FROM group_members senderMember WHERE senderMember.groupId = g.id " +
            "AND senderMember.nodeId = :senderId AND senderMember.isBanned = 0 " +
            "AND senderMember.role IN ('ADMIN','MEMBER')))) " +
            "AND EXISTS (SELECT 1 FROM group_members gm WHERE gm.groupId = messages.chatId " +
            "AND gm.nodeId = :ownerId AND gm.isBanned = 0 " +
            "AND (gm.nodeId = (SELECT ownerId FROM groups WHERE id = messages.chatId) " +
            "OR gm.role IN ('ADMIN','MEMBER'))) " +
            "AND (replyToId IS NULL OR replyToId = '' OR " +
            "(replyToId = :replyToId AND replyAuthor = :replyAuthor AND replyText = :replyText))"
    )
    suspend fun applyGroupReply(
        groupId: String,
        messageId: String,
        senderId: String,
        ownerId: String,
        replyToId: String?,
        replyAuthor: String,
        replyText: String,
    ): Int

    /** Direct sidecars require a canonical personal transport and cannot overwrite a different quote. */
    @Query(
        "UPDATE messages SET replyToId = :replyToId, replyAuthor = :replyAuthor, replyText = :replyText " +
            "WHERE id = :messageId AND senderId = :senderId AND isFromMe = 0 " +
            "AND channel IN ('MQTT', 'CF', 'LOCAL', 'STORE_FORWARD', 'UNKNOWN') " +
            "AND (topicId IS NULL OR topicId = '') " +
            "AND EXISTS (SELECT 1 FROM chats c WHERE c.id = messages.chatId AND c.contactId = :senderId) " +
            "AND NOT EXISTS (SELECT 1 FROM groups g WHERE g.id = messages.chatId) " +
            "AND (replyToId IS NULL OR replyToId = '' OR " +
            "(replyToId = :replyToId AND replyAuthor = :replyAuthor AND replyText = :replyText))"
    )
    suspend fun applyDirectReplyFromPeer(
        senderId: String,
        messageId: String,
        replyToId: String,
        replyAuthor: String,
        replyText: String,
    ): Int

    // ── Комментарии большого канала (рой, этап 4) ────────────────────────────
    // Текстовые сообщения темы - без служебных кусков фото и длинного текста
    // ([partPattern] = `InlineImage.PART_MARKER + "%"`). В теме канала самое
    // раннее из них - пост, остальные - комментарии. Запросы с пределом:
    // у сборщика ветка может быть на тысячи комментариев, и поднимать её
    // целиком на каждую просьбу нельзя.

    /** Сколько текстовых сообщений (пост + комментарии) в теме. */
    @Query(
        "SELECT COUNT(*) FROM messages WHERE chatId = :chatId AND topicId = :topicId " +
            "AND content NOT LIKE :partPattern"
    )
    suspend fun countTopicTexts(chatId: String, topicId: String, partPattern: String): Int

    /** Задача 79: самое свежее видимое сообщение темы (пересчёт подписи после удалений). */
    @Query(
        "SELECT * FROM messages WHERE chatId = :chatId AND topicId = :topicId " +
            "AND content NOT LIKE :partPattern ORDER BY timestamp DESC, id DESC LIMIT 1"
    )
    suspend fun latestVisibleInTopic(chatId: String, topicId: String, partPattern: String): MessageEntity?

    /** Задача 79: мои сообщения с файлом по хэшу — авторскую копию уборка не сносит. */
    @Query("SELECT COUNT(*) FROM messages WHERE chatId = :chatId AND senderId = :senderId AND content LIKE :pattern")
    suspend fun countAuthoredWithSha(chatId: String, senderId: String, pattern: String): Int

    /** Текстовые сообщения темы между [afterMs] и [beforeMs] (не включая), от новых к старым, не больше [limit]. */
    @Query(
        "SELECT * FROM messages WHERE chatId = :chatId AND topicId = :topicId " +
            "AND content NOT LIKE :partPattern AND timestamp > :afterMs AND timestamp < :beforeMs " +
            "ORDER BY timestamp DESC, id DESC LIMIT :limit"
    )
    suspend fun getTopicTextsBetween(
        chatId: String,
        topicId: String,
        partPattern: String,
        afterMs: Long,
        beforeMs: Long,
        limit: Int,
    ): List<MessageEntity>

    /** Самые ранние текстовые сообщения темы (первое - пост), не больше [limit]. */
    @Query(
        "SELECT * FROM messages WHERE chatId = :chatId AND topicId = :topicId " +
            "AND content NOT LIKE :partPattern ORDER BY timestamp ASC, id ASC LIMIT :limit"
    )
    suspend fun getTopicTextsOldest(chatId: String, topicId: String, partPattern: String, limit: Int): List<MessageEntity>

    /** Идентификаторы всех текстовых сообщений темы - для сверки с описью сборщика. */
    @Query(
        "SELECT id FROM messages WHERE chatId = :chatId AND topicId = :topicId " +
            "AND content NOT LIKE :partPattern"
    )
    suspend fun topicTextIds(chatId: String, topicId: String, partPattern: String): List<String>

    /** Правка текста: пост канала редактируется под тем же id. */
    @Query("UPDATE messages SET content = :content WHERE id = :messageId")
    suspend fun updateContent(messageId: String, content: String)

    /** Правка текста с отметкой времени: пузырь покажет «изменено». */
    @Query("UPDATE messages SET content = :content, editedAtMs = :editedAtMs WHERE id = :messageId")
    suspend fun updateContentEdited(messageId: String, content: String, editedAtMs: Long)

    /**
     * Служебные строки по шаблону содержимого: куски длинного текста одного
     * сообщения (см. InlineImage.textPartPattern) - при правке куски прежней
     * редакции убираются.
     */
    @Query("SELECT * FROM messages WHERE chatId = :chatId AND content LIKE :pattern")
    suspend fun getByContentPattern(chatId: String, pattern: String): List<MessageEntity>

    @Query("DELETE FROM messages WHERE id = :messageId")
    suspend fun deleteById(messageId: String)

    /**
     * р239: служебные пакеты «печатает…», ошибочно сохранённые как сообщения
     * (r235-r238). Возвращает, сколько строк удалено.
     */
    @Query("DELETE FROM messages WHERE content LIKE 'APUTYP1|%'")
    suspend fun deleteTypingJunk(): Int

    /**
     * р240: сколько своих сообщений ЕЩЁ НЕ УШЛО (для диагностики).
     *
     * Считаем и `PENDING`, и `QUEUED_OFFLINE`: второе — сообщение, уже отданное
     * ядру, но ещё не подтверждённое получателем, то есть точно такое же «ещё не
     * ушло». Раньше в счёт попадало только `PENDING`, и строка «недоотправленных
     * сообщений» на экране диагностики показывала почти ноль, когда очередь
     * ядра стояла полной (владелец 2026-10-15: «своё ждёт получателя=1000»
     * против нуля в этой строке). Это тот же список, по которому работает
     * досылка (`pumpPendingOutgoing`), поэтому числа обязаны совпадать.
     */
    @Query(
        "SELECT COUNT(*) FROM messages WHERE isFromMe = 1 " +
            "AND status IN ('PENDING', 'QUEUED_OFFLINE')"
    )
    suspend fun countPendingOutgoing(): Int

    /** р239: в каких чатах лежит этот мусор и по скольку строк. */
    @Query(
        "SELECT chatId AS chatId, COUNT(*) AS count FROM messages " +
            "WHERE content LIKE 'APUTYP1|%' GROUP BY chatId"
    )
    suspend fun chatsWithTypingJunk(): List<TypingJunkRow>

    /** Exact UUID-shaped ACK rows accidentally stored as incoming chat messages by older clients. */
    @Query(
        "SELECT chatId AS chatId, COUNT(*) AS count FROM messages " +
            "WHERE isFromMe = 0 AND trim(content) GLOB :pattern GROUP BY chatId"
    )
    suspend fun chatsWithDeliveryAckJunk(pattern: String): List<DeliveryAckJunkRow>

    @Query("SELECT senderId, content FROM messages WHERE isFromMe = 0 AND trim(content) GLOB :pattern")
    suspend fun deliveryAckJunkRows(pattern: String): List<DeliveryAckJunkReceipt>

    @Query("DELETE FROM messages WHERE isFromMe = 0 AND trim(content) GLOB :pattern")
    suspend fun deleteDeliveryAckJunk(pattern: String): Int

    /**
     * Раунд 135: последнее сообщение чата - пересчёт превью после удаления.
     */
    @Query("SELECT * FROM messages WHERE chatId = :chatId ORDER BY timestamp DESC LIMIT 1")
    suspend fun getLatest(chatId: String): MessageEntity?

    /**
     * Раунд 135: чужая просьба «удали у всех». Стирает ТОЛЬКО сообщение
     * этого отправителя в этом чате: подделать чужое удаление нельзя,
     * свои сообщения чужой конверт не трогает. Прочтение (READ) не блокирует
     * удаление. Возвращает сколько стёрто.
     */
    @Query(
        "DELETE FROM messages WHERE id = :messageId AND chatId = :chatId " +
            "AND senderId = :senderId"
    )
    suspend fun deleteByIdChatAndSender(messageId: String, chatId: String, senderId: String): Int

    /**
     * р249: стереть сообщение по его идентификатору внутри известного чата.
     *
     * Отличается от [deleteByIdChatAndSender] тем, что не проверяет
     * отправителя: «удалить у себя» и зеркальное удаление приходят от самого
     * владельца, а отправитель строки может быть любым (своё сообщение или
     * чужое). Границы чата проверяем обязательно - иначе кадром из другой
     * переписки можно было бы стереть чужую строку.
     */
    @Query("DELETE FROM messages WHERE id = :messageId AND chatId = :chatId")
    suspend fun deleteByIdAndChat(messageId: String, chatId: String): Int

    /**
     * Стереть все сообщения группы. У messages нет внешнего ключа на groups,
     * поэтому каскад их не убирает — чистим явно при удалении группы.
     */
    @Query("DELETE FROM messages WHERE chatId = :chatId")
    suspend fun deleteGroupMessages(chatId: String)

    /** Сколько обычных сообщений этого отправителя в группе или канале. */
    @Query(
        "SELECT COUNT(*) FROM messages WHERE chatId = :chatId AND senderId = :senderId " +
            "AND content NOT LIKE 'APUIMGP1:%'"
    )
    suspend fun countMessagesBySenderInChat(chatId: String, senderId: String): Int

    /** Идентификаторы всех сообщений отправителя в группе/канале (для рассылки удаления). */
    @Query("SELECT id FROM messages WHERE chatId = :chatId AND senderId = :senderId")
    suspend fun getMessageIdsBySenderInChat(chatId: String, senderId: String): List<String>

    /** Стереть все сообщения конкретного отправителя в группе или канале. */
    @Query("DELETE FROM messages WHERE chatId = :chatId AND senderId = :senderId")
    suspend fun deleteMessagesBySenderInChat(chatId: String, senderId: String): Int

    /** Стереть все сообщения конкретной темы (например, при удалении поста канала). */
    @Query("DELETE FROM messages WHERE chatId = :chatId AND topicId = :topicId")
    suspend fun deleteTopicMessages(chatId: String, topicId: String): Int

    /**
     * Сколько стоит в офлайн-очереди. Считается вместо выгрузки строк: насосу
     * досылки нужен только сам факт «есть что досылать», а строки он читает
     * уже в момент попытки.
     */
    @Query("SELECT COUNT(*) FROM messages WHERE isFromMe = 1 AND status = 'QUEUED_OFFLINE'")
    suspend fun queuedOfflineCount(): Int
}
