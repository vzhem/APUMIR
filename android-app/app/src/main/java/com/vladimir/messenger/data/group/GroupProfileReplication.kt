package com.vladimir.messenger.data.group

import android.util.Log
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.entity.GroupEntity

/** Birthdays are direct-only and their packet owner must match the authenticated transport sender. */
internal fun applyAuthenticatedBirthday(
    packet: GroupWire.Packet.Birthday,
    senderId: String,
    localId: String?,
    apply: (nodeId: String, day: Int, month: Int, updatedAtMs: Long) -> Unit,
) {
    if (!GroupAuthority.acceptsProfile(null, senderId, packet.ownerId) || packet.ownerId == localId) return
    apply(packet.ownerId, packet.day, packet.month, packet.updatedAtMs)
}

/** Applies the profile-only portion of a delegated GroupInfo packet. */
internal suspend fun applyDelegatedGroupProfile(
    groupDao: GroupDao,
    packet: GroupWire.Packet.GroupInfo,
    senderId: String,
    current: GroupEntity?,
    memberMask: (GroupEntity) -> Long,
): Boolean {
    if (packet.ownerId == senderId) {
        if (groupDao.getMember(packet.groupId, senderId)?.isBanned == true) return true
        return !GroupAuthority.acceptsProfile(current?.ownerId, senderId, packet.ownerId)
    }
    val group = current ?: return true
    val sender = groupDao.getMember(packet.groupId, senderId) ?: return true
    if (!GroupAuthority.canChangeInfo(
            groupOwnerId = group.ownerId,
            actorId = senderId,
            actorRole = sender.role,
            adminMask = sender.permissions,
            memberMask = memberMask(group),
            isBanned = sender.isBanned,
        )) return true
    if (packet.ownerId != group.ownerId || packet.isChannel != group.isChannel) return true
    val title = packet.title.ifBlank { group.title }
    if (title != group.title || packet.about != group.about) {
        groupDao.updateGroupProfile(packet.groupId, title, packet.about)
    }
    return true
}

/** Only an active member with topic-management permission may create/sync topics. */
internal suspend fun isRosterSourceAllowed(
    groupDao: GroupDao,
    groupId: String,
    group: GroupEntity,
    senderId: String,
): Boolean {
    val sender = groupDao.getMember(groupId, senderId)
    if (senderId == group.ownerId) return sender?.isBanned != true
    return sender != null && GroupAuthority.isActiveParticipant(
        group.ownerId, senderId, sender.role, sender.isBanned,
    )
}

internal suspend fun canManageGroupTopics(
    groupDao: GroupDao,
    groupId: String,
    senderId: String,
): Boolean {
    val group = groupDao.getGroupById(groupId) ?: return false
    if (group.isLeft) return false
    val sender = groupDao.getMember(groupId, senderId)
    return GroupAuthority.canManageTopics(
        groupOwnerId = group.ownerId,
        actorId = senderId,
        actorRole = sender?.role,
        adminMask = sender?.permissions ?: 0L,
        isBanned = sender?.isBanned == true,
    )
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
    if (group.isLeft) return
    val mine = groupDao.getMember(packet.groupId, myId) ?: return
    val requester = groupDao.getMember(packet.groupId, senderId) ?: return
    if (!GroupAuthority.isActiveParticipant(group.ownerId, myId, mine.role, mine.isBanned) ||
        !GroupAuthority.isActiveParticipant(group.ownerId, senderId, requester.role, requester.isBanned)
    ) return
    if (GroupAuthority.canChangeInfo(
            group.ownerId, myId, mine.role, mine.permissions, memberMask(group), mine.isBanned,
        )) {
        resync.sendGroupInfo(group, senderId)
    }
    if (GroupAuthority.canManageTopics(
            group.ownerId, myId, mine.role, mine.permissions, mine.isBanned,
        )) {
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
