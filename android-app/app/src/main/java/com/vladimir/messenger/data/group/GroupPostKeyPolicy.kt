package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity

/** Current-authority policy for the post-swarm signing-key exchange. */
internal object GroupPostKeyPolicy {
    fun mayExchange(
        group: GroupEntity,
        localId: String,
        local: GroupMemberEntity?,
        recipientId: String,
        recipient: GroupMemberEntity?,
    ): Boolean = recipientId != localId &&
        GroupPeerAccessPolicy.localActive(group, localId, local) &&
        GroupPeerAccessPolicy.peerAllowed(group, recipientId, recipient)

    fun mayRespond(
        group: GroupEntity,
        localId: String,
        local: GroupMemberEntity?,
        recipientId: String,
        recipient: GroupMemberEntity?,
    ): Boolean = GroupAuthority.isActiveOwnerOrAdmin(
        group.ownerId, localId, local?.role, local?.isBanned == true,
    ) && mayExchange(group, localId, local, recipientId, recipient)

    fun activeAdminIds(
        ownerId: String,
        localId: String,
        members: List<GroupMemberEntity>,
    ): List<String> = members.asSequence()
        .filter { it.nodeId != localId && it.nodeId != ownerId && it.role == GroupRole.ADMIN && !it.isBanned }
        .map { it.nodeId }
        .toList()
}
