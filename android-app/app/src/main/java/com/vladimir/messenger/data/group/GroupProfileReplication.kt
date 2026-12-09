package com.vladimir.messenger.data.group

import android.util.Log
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.entity.GroupEntity

/** Applies the profile-only portion of a delegated GroupInfo packet. */
internal suspend fun applyDelegatedGroupProfile(
    groupDao: GroupDao,
    packet: GroupWire.Packet.GroupInfo,
    senderId: String,
    current: GroupEntity?,
    memberMask: (GroupEntity) -> Long,
): Boolean {
    if (packet.ownerId == senderId) return false
    val group = current ?: return true
    val sender = groupDao.getMember(packet.groupId, senderId) ?: return true
    if (sender.isBanned || !GroupPermissions.canChangeInfo(sender.role, sender.permissions, memberMask(group))) return true
    if (packet.ownerId != group.ownerId || packet.isChannel != group.isChannel) return true
    val title = packet.title.ifBlank { group.title }
    if (title != group.title || packet.about != group.about) {
        groupDao.updateGroupProfile(packet.groupId, title, packet.about)
    }
    return true
}

/** Only an active member with topic-management permission may create/sync topics. */
internal suspend fun canManageGroupTopics(
    groupDao: GroupDao,
    groupId: String,
    senderId: String,
): Boolean {
    val sender = groupDao.getMember(groupId, senderId) ?: return false
    return !sender.isBanned && GroupPermissions.canManageTopics(sender.role, sender.permissions)
}

/** Serve a targeted topics repair only with the local and requesting memberships verified. */
internal suspend fun answerTopicsRequest(
    groupDao: GroupDao,
    resync: GroupInfoResync,
    packet: GroupWire.Packet.TopicsRequest,
    senderId: String,
    myId: String,
    memberMask: (GroupEntity) -> Long,
) {
    val group = groupDao.getGroupById(packet.groupId) ?: return
    val mine = groupDao.getMember(packet.groupId, myId) ?: return
    val requester = groupDao.getMember(packet.groupId, senderId) ?: return
    if (mine.isBanned || requester.isBanned) return
    if (GroupPermissions.canChangeInfo(mine.role, mine.permissions, memberMask(group))) {
        resync.sendGroupInfo(group, senderId)
    }
    if (GroupPermissions.canManageTopics(mine.role, mine.permissions)) {
        resync.sendTopics(packet.groupId, senderId)
    }
    Log.i("GroupRepository", "topics sent on request group=${packet.groupId} to=$senderId")
}

/** Broadcast a member-approved title/about change without allowing it to mutate owner settings. */
internal suspend fun broadcastGroupProfileUpdate(
    group: GroupEntity,
    title: String,
    about: String,
    broadcast: suspend (groupId: String, envelope: String, excludeSelf: Boolean) -> Unit,
) {
    val updated = group.copy(title = title, about = about)
    runCatching {
        broadcast(
            group.id,
            GroupWire.buildGroupInfo(
                groupId = updated.id,
                title = updated.title,
                about = updated.about,
                ownerId = updated.ownerId,
                inviteSlug = updated.inviteSlug,
                isPublic = updated.isPublic,
                topicsEnabled = updated.topicsEnabled,
                isChannel = updated.isChannel,
            ),
            true,
        )
    }.onFailure { Log.w("GroupRepository", "group profile broadcast failed group=${group.id}: ${it.message}") }
}
