package com.vladimir.messenger.data.repository

import android.util.Log
import com.vladimir.messenger.data.local.dao.ChatDao
import com.vladimir.messenger.data.local.dao.MessageDao
import com.vladimir.messenger.data.receipt.DeliveryAckWire

/**
 * Уборка служебного мусора в переписке. Вынесено из ChatRepository (god-файл
 * режется по швам при каждом касании; потолок строк не растёт).
 *
 * Оба правила делают одно и то же с чатами, где удалились строки: чинят
 * счётчик непрочитанных и превью списка чатов.
 */
internal object ChatJunkCleanup {
    /**
     * р239: убрать из переписки служебные пакеты «печатает…», которые успели
     * сохраниться как сообщения (r235-r238). Заодно чинятся превью списка
     * чатов и счётчик непрочитанных.
     */
    suspend fun typingJunk(messageDao: MessageDao, chatDao: ChatDao): Int {
        val chats = runCatching { messageDao.chatsWithTypingJunk() }.getOrDefault(emptyList())
        val deleted = runCatching { messageDao.deleteTypingJunk() }.getOrDefault(0)
        if (deleted > 0) {
            Log.i(TAG, "typing junk removed: $deleted message(s) in ${chats.size} chat(s)")
            repairChats(messageDao, chatDao, chats.map { it.chatId to it.count })
        }
        return deleted
    }

    /**
     * Remove UUID-shaped delivery ACKs written as chat rows by receivers that
     * predate the direct-ACK handler. Repair the unread count and chat preview
     * so an update also cleans up the visible residue from that protocol bug.
     */
    suspend fun deliveryAckJunk(
        messageDao: MessageDao,
        chatDao: ChatDao,
        scope: suspend (messageId: String, senderId: String) -> Unit,
    ): Int {
        val pattern = DeliveryAckWire.persistedUuidAckGlobPattern
        val chats = runCatching { messageDao.chatsWithDeliveryAckJunk(pattern) }
            .getOrDefault(emptyList())
        // A failed read must not turn into deletion of receipts we never inspected.
        val oldAcks = messageDao.deliveryAckJunkRows(pattern)
        // Preserve only receipts scoped to the sender of the old incoming row.
        oldAcks.forEach { row ->
            if (DeliveryAckWire.isPersistedUuidAck(row.content)) {
                DeliveryAckWire.messageId(row.content)?.let { scope(it, row.senderId) }
            }
        }
        val deleted = runCatching { messageDao.deleteDeliveryAckJunk(pattern) }.getOrDefault(0)
        if (deleted > 0) {
            Log.i(TAG, "delivery ACK junk removed: $deleted message(s) in ${chats.size} chat(s)")
            repairChats(messageDao, chatDao, chats.map { it.chatId to it.count })
        }
        return deleted
    }

    private suspend fun repairChats(
        messageDao: MessageDao,
        chatDao: ChatDao,
        chats: List<Pair<String, Int>>,
    ) {
        for ((chatId, count) in chats) {
            runCatching {
                chatDao.decrementUnread(chatId, count)
                val last = messageDao.getLatest(chatId)
                chatDao.updateLastMessage(
                    chatId,
                    last?.let { com.vladimir.messenger.util.ChatPreviews.human(it.content) ?: it.content }.orEmpty(),
                    last?.timestamp ?: 0L,
                )
            }
        }
    }

    private const val TAG = "ChatRepository"
}
