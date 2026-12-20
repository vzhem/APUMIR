package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.dao.GroupDao

/** Apply a restriction only while the local copy is an active member. */
internal suspend fun applyIncomingGroupRestriction(
    groupDao: GroupDao,
    senderId: String,
    packet: GroupWire.Packet.MemberRestrict,
    localNodeId: String,
): Boolean {
    val group = groupDao.getGroupById(packet.groupId) ?: return false
    val local = groupDao.getMember(packet.groupId, localNodeId) ?: return false
    if (group.isLeft || !GroupAuthority.isActiveParticipant(
            group.ownerId, localNodeId, local.role, local.isBanned,
        )) return false
    return groupDao.changeRestriction(packet.groupId, senderId, packet.nodeId, packet.permissionsMask)
}

/** Apply an authenticated kick locally, recording the ban on every active group copy. */
internal suspend fun applyIncomingGroupKick(
    groupDao: GroupDao,
    senderId: String,
    packet: GroupWire.Packet.Kick,
    localNodeId: String,
    nowMs: Long,
): Boolean = if (packet.nodeId == localNodeId) {
    groupDao.receiveKick(packet.groupId, senderId, localNodeId)
} else {
    groupDao.changeBlock(packet.groupId, senderId, packet.nodeId, banned = true, now = nowMs)
}
