package com.vladimir.messenger.data.group

import android.util.Log
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.dao.MessageDao
import com.vladimir.messenger.data.local.entity.MessageEntity
import com.vladimir.messenger.util.InlineImage

/**
 * Применение входящей правки сообщения группы/канала.
 *
 * Вынесено из GroupRepository (god-файл с потолком строк): здесь только
 * приём и проверки, всё остальное — у вызывающей стороны.
 *
 * Правит автор и владелец группы. Приходят только слова (и пометка о
 * продолжении длинного текста): служебные строки фото не трогаем.
 */
internal class GroupEditIncoming(
    private val groupDao: GroupDao,
    private val messageDao: MessageDao,
    /** Правка заголовка темы канала и прочая общая работа — из репозитория. */
    private val applyEdit: suspend (message: MessageEntity, content: String) -> Unit,
    /** Запрос ленты: сообщение не доехало, а правка пришла. */
    private val requestHistory: suspend (groupId: String, topicId: String) -> Unit,
    private val maxMessageChars: Int,
) {

    /**
     * Вернуть true, если правка была применена (нужно вызывающей стороне для
     * журнала); false — пакет отклонён по правам, чату или пустоте текста.
     */
    suspend fun apply(
        senderId: String,
        me: String,
        groupId: String,
        topicId: String,
        messageId: String,
        text: String,
    ): Boolean {
        if (senderId.isBlank() || groupId.isBlank() || messageId.isBlank() ||
            text.isBlank() || text.length > maxMessageChars
        ) return false
        val group = groupDao.getGroupById(groupId) ?: return false
        if (group.isLeft) return false
        val localMember = groupDao.getMember(groupId, me)
        if (!GroupPeerAccessPolicy.localActive(group, me, localMember)) return false
        // Authenticate the sender's current group membership before a missing
        // message can trigger a history fetch. Otherwise any verified outsider
        // could use an edit-shaped packet as an unbounded history-request oracle.
        val sender = groupDao.getMember(groupId, senderId)
        if (!GroupAuthority.isActiveParticipant(
                group.ownerId, senderId, sender?.role, sender?.isBanned == true,
            )) return false
        val message = messageDao.getMessageById(messageId)
        if (message == null) {
            // A current participant may have a legitimate edit race with the
            // original post; only then ask for the missing parent history.
            Log.i(TAG, "edit for unknown message $messageId - requesting history")
            requestHistory(groupId, topicId)
            return false
        }
        if (message.chatId != groupId) return false
        // Право берём у проверенного отправителя и текущего roster state;
        // stale OWNER claims never substitute for group.ownerId.
        if (!GroupAuthority.canEditMessage(
                group.ownerId, senderId, sender?.role, sender?.isBanned == true, message.senderId,
            )) return false
        val content = InlineImage.replaceText(message.content, text)
        if (content.isBlank() || content.length > maxMessageChars ||
            !GroupContentPermissionPolicy.canSend(group, senderId, sender, content)
        ) return false
        applyEdit(message, content)
        // Куски текста прежних редакций больше не подклеиваются — убираем.
        val keepRev = InlineImage.textTail(content)?.rev
        for (row in messageDao.getByContentPattern(group.id, InlineImage.textPartPattern(messageId))) {
            val part = InlineImage.parseTextPart(row.content) ?: continue
            if (part.headId == messageId && part.rev != keepRev) messageDao.deleteById(row.id)
        }
        return true
    }

    private companion object {
        const val TAG = "GroupEditIncoming"
    }
}
