package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.dao.MessageDao

/**
 * Keep early group replies separate by local identity, group and claimed sender.
 * The database update must check active local and remote membership, compare the
 * sender with the stored parent author and reject conflicting quotes. Transport
 * authentication is provided by GroupRouter; this class does not serialize local
 * identity replacement or make the in-memory buffer durable.
 */
internal class GroupReplyIngress(
    private val localId: () -> String?,
    private val isMember: suspend (String, String) -> Boolean,
    private val parentGroup: suspend (String) -> String?,
    private val apply: suspend (String, String, GroupWire.Packet.Reply) -> Unit,
    capacity: Int,
    ttlMs: Long,
    clock: () -> Long,
    /** Recheck sender membership as well as the local buffer owner. */
    private val isActiveSender: suspend (String, String) -> Boolean = { _, _ -> true },
) {
    private data class Pending(val sender: String, val packet: GroupWire.Packet.Reply)
    private val pending = GroupReplyBuffer<Pending>(capacity, ttlMs, clock)

    suspend fun receive(sender: String, packet: GroupWire.Packet.Reply) {
        val owner = localId()?.takeIf { it.isNotBlank() } ?: return
        if (sender.isBlank() || !isMember(packet.groupId, owner) || localId() != owner) return
        if (!isActiveSender(packet.groupId, sender) || localId() != owner) return
        val parent = parentGroup(packet.messageId)
        if (localId() != owner || !isActiveSender(packet.groupId, sender)) return
        if (parent != packet.groupId) {
            pending.put(owner, packet.groupId, packet.messageId, sender, Pending(sender, packet))
            // A parent can be inserted and drain the buffer between our first
            // lookup and put. Recheck so that ordering does not strand a reply.
            if (localId() == owner && isMember(packet.groupId, owner) &&
                isActiveSender(packet.groupId, sender) && parentGroup(packet.messageId) == packet.groupId
            ) {
                drain(owner, packet.groupId, packet.messageId)
            }
        } else {
            apply(owner, sender, packet)
        }
    }

    suspend fun parentInserted(groupId: String, messageId: String) {
        val owner = localId()?.takeIf { it.isNotBlank() } ?: return
        drain(owner, groupId, messageId)
    }

    private suspend fun drain(owner: String, groupId: String, messageId: String) {
        if (localId() != owner || !isMember(groupId, owner) || localId() != owner) return
        for (entry in pending.take(owner, groupId, messageId)) {
            if (localId() != owner) return
            if (!isActiveSender(groupId, entry.sender) || localId() != owner) continue
            apply(owner, entry.sender, entry.packet)
        }
    }
}

internal fun roomGroupReplyIngress(
    groupDao: GroupDao,
    messageDao: MessageDao,
    myId: () -> String?,
    capacity: Int,
    ttlMs: Long,
    clock: () -> Long,
): GroupReplyIngress = GroupReplyIngress(
    localId = myId,
    isMember = { groupId, owner ->
        val group = groupDao.getGroupById(groupId)
        val member = groupDao.getMember(groupId, owner)
        group != null && !group.isLeft && GroupAuthority.isActiveParticipant(
            group.ownerId, owner, member?.role, member?.isBanned == true,
        )
    },
    isActiveSender = { groupId, sender ->
        val group = groupDao.getGroupById(groupId)
        val member = groupDao.getMember(groupId, sender)
        group != null && !group.isLeft && GroupAuthority.isActiveParticipant(
            group.ownerId, sender, member?.role, member?.isBanned == true,
        )
    },
    parentGroup = { id -> messageDao.getMessageById(id)?.chatId },
    apply = { owner, sender, packet ->
        messageDao.applyGroupReply(
            groupId = packet.groupId, messageId = packet.messageId, senderId = sender, ownerId = owner,
            replyToId = packet.replyToId, replyAuthor = packet.replyAuthor,
            replyText = GroupWire.replyPreview(packet.replyText),
        )
    },
    capacity = capacity,
    ttlMs = ttlMs,
    clock = clock,
)
