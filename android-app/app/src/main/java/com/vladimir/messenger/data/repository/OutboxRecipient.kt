package com.vladimir.messenger.data.repository

import com.vladimir.messenger.data.local.entity.MessageEntity

/** A retry belongs to the original message recipient, not a later chat contact. */
internal object OutboxRecipient {
    fun forMessage(row: MessageEntity, chatContactId: String?): String =
        normalize(row.recipientId.ifBlank { chatContactId.orEmpty() })

    fun normalize(raw: String): String {
        // SQLite text functions and native APIs need not agree on embedded NUL.
        // Never reinterpret a malformed saved address as another contact.
        if ('\u0000' in raw) return ""
        // Match initial/manual sending and support older mirror rows containing
        // an invite link. A nonblank but invalid stored value never falls back to
        // a different person just because the chat now points there.
        return when {
            raw.startsWith("pk_") -> raw
            raw.contains("node=pk_") -> "pk_" + raw.substringAfter("node=pk_").substringBefore("&")
            else -> raw
        }
    }
}

/** Recheck the live row, not just the page snapshot, before any direct retry. */
internal fun MessageEntity.isPersonalRetryBody(): Boolean =
    isFromMe && channel != "GROUP" && topicId.isNullOrBlank() && !id.startsWith("deferred_") &&
        !content.startsWith("APUSTORY1|") && !com.vladimir.messenger.util.ChatPreviews.isServicePacket(content)

/** A failed status refresh must not turn an accepted send into a second user send. */
internal suspend fun MessageEntity.afterSend(find: suspend (String) -> MessageEntity?): MessageEntity = try {
    find(id)?.takeIf { it.isFromMe && it.chatId == chatId && it.recipientId == recipientId } ?: this
} catch (cancelled: kotlinx.coroutines.CancellationException) {
    throw cancelled
} catch (error: Exception) {
    android.util.Log.w("OutboxRecipient", "Post-send status refresh failed: ${error.javaClass.simpleName}")
    this
}
