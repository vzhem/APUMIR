package com.vladimir.messenger.data.group

import android.util.Log
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.dao.MessageDao
import com.vladimir.messenger.data.local.entity.GroupTopicEntity

/** Applies only topic-management packets after re-reading both local and authenticated actors. */
internal class GroupTopicIngress(
    private val groupDao: GroupDao,
    private val messageDao: MessageDao,
    private val clock: () -> Long,
) {
    suspend fun create(me: String, senderId: String, packet: GroupWire.Packet.TopicCreated) {
        val group = groupDao.getGroupById(packet.groupId) ?: return
        if (group.isLeft) return
        val local = groupDao.getMember(packet.groupId, me) ?: return
        if (!GroupAuthority.isActiveParticipant(group.ownerId, me, local.role, local.isBanned) ||
            !canManageGroupTopics(groupDao, packet.groupId, senderId)
        ) return
        if (groupDao.getTopicById(packet.topicId) != null) return
        val senderName = groupDao.getMember(packet.groupId, senderId)?.displayName.orEmpty()
        groupDao.insertTopic(
            GroupTopicEntity(
                id = packet.topicId,
                groupId = packet.groupId,
                name = packet.name,
                ownerId = senderId,
                ownerName = senderName,
                iconEmoji = packet.iconEmoji,
                createdAtMs = clock(),
            ),
        )
    }

    suspend fun update(me: String, senderId: String, packet: GroupWire.Packet.TopicUpdated) {
        val group = groupDao.getGroupById(packet.groupId) ?: return
        if (group.isLeft) return
        val local = groupDao.getMember(packet.groupId, me) ?: return
        if (!GroupAuthority.isActiveParticipant(group.ownerId, me, local.role, local.isBanned) ||
            !canManageGroupTopics(groupDao, packet.groupId, senderId) ||
            groupDao.getTopicById(packet.topicId) == null
        ) return
        groupDao.renameTopic(packet.topicId, packet.name.take(GroupRepository.MAX_TOPIC_CHARS))
        groupDao.updateTopicIcon(packet.topicId, packet.iconEmoji.take(16))
    }

    /**
     * Задача 73: удаление темы тем же действием, что у автора: тема и её
     * сообщения уходят локально. Служебная General удалению не подлежит,
     * даже если пакет пришёл (защита от подделки/ошибки старой версии).
     */
    suspend fun delete(me: String, senderId: String, packet: GroupWire.Packet.TopicDeleted) {
        val group = groupDao.getGroupById(packet.groupId) ?: return
        if (group.isLeft) return
        val local = groupDao.getMember(packet.groupId, me) ?: return
        val topic = groupDao.getTopicById(packet.topicId) ?: return
        if (topic.isGeneral || topic.groupId != packet.groupId) return
        if (!GroupAuthority.isActiveParticipant(group.ownerId, me, local.role, local.isBanned) ||
            !canManageGroupTopics(groupDao, packet.groupId, senderId)
        ) return
        messageDao.deleteTopicMessages(packet.groupId, packet.topicId)
        groupDao.deleteTopic(packet.topicId)
        Log.i(TAG, "topic deleted group=${packet.groupId} topic=${packet.topicId}")
    }

    suspend fun apply(me: String, senderId: String, packet: GroupWire.Packet.Topics) {
        val group = groupDao.getGroupById(packet.groupId) ?: return
        if (group.isLeft) return
        val local = groupDao.getMember(packet.groupId, me) ?: return
        if (!GroupAuthority.isActiveParticipant(group.ownerId, me, local.role, local.isBanned) ||
            !canManageGroupTopics(groupDao, packet.groupId, senderId)
        ) return
        val now = clock()
        val senderName = groupDao.getMember(packet.groupId, senderId)?.displayName.orEmpty()
        packet.entries.forEach { entry ->
            if (groupDao.getTopicById(entry.topicId) == null) {
                groupDao.insertTopic(
                    GroupTopicEntity(
                        id = entry.topicId,
                        groupId = packet.groupId,
                        name = entry.name,
                        ownerId = senderId,
                        ownerName = senderName,
                        iconEmoji = entry.iconEmoji,
                        createdAtMs = now,
                        minRank = entry.minRank,
                        accessMode = entry.accessMode,
                    ),
                )
            } else {
                // Задача 84: снимок несёт доступ темы по рангу.
                groupDao.updateTopicGate(entry.topicId, entry.minRank, entry.accessMode)
            }
        }
        Log.i(TAG, "topics applied group=${packet.groupId} count=${packet.entries.size}")
    }

    private companion object {
        const val TAG = "GroupTopicIngress"
    }
}
