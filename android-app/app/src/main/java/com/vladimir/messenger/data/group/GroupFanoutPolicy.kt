package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.dao.GroupDao

/** Resolve local authorization and current recipients immediately before a group fanout. */
internal suspend fun activeGroupFanoutRecipients(
    groupDao: GroupDao,
    groupId: String,
    localId: String,
    excludeLocal: Boolean,
): List<String>? {
    if (localId.isBlank()) return null
    val group = groupDao.getGroupById(groupId) ?: return null
    if (group.isLeft) return null
    val local = groupDao.getMember(groupId, localId)
    if (!GroupPeerAccessPolicy.localActive(group, localId, local)) {
        return null
    }
    return groupDao.getMembers(groupId)
        .filter {
            (!excludeLocal || it.nodeId != localId) && GroupAuthority.isActiveParticipant(
                group.ownerId, it.nodeId, it.role, it.isBanned,
            )
        }
        .map { it.nodeId }
}

/** Validate current local authority and direct targets, allowing unknown peers only on public groups. */
internal suspend fun activeGroupPeerTargets(
    groupDao: GroupDao,
    groupId: String,
    localId: String,
    candidates: List<String>,
): List<String>? {
    if (localId.isBlank()) return null
    val group = groupDao.getGroupById(groupId) ?: return null
    val local = groupDao.getMember(groupId, localId)
    if (!GroupPeerAccessPolicy.localActive(group, localId, local)) return null
    return candidates.distinct().filter { peerId ->
        peerId != localId && GroupPeerAccessPolicy.peerAllowed(group, peerId, groupDao.getMember(groupId, peerId))
    }
}
