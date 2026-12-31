package com.vladimir.messenger.ui.screens.groups

import com.vladimir.messenger.data.group.GroupAuthority
import com.vladimir.messenger.data.group.GroupPermissions
import com.vladimir.messenger.data.group.GroupRole
import com.vladimir.messenger.data.group.GroupSos
import com.vladimir.messenger.data.group.GroupSummary
import com.vladimir.messenger.data.group.GroupWallpaper
import com.vladimir.messenger.data.group.MemberSummary
import com.vladimir.messenger.ui.components.ApuModerationPermissions
import com.vladimir.messenger.ui.screens.channels.ChannelUiState

internal fun groupActorIsActiveOwnerOrAdmin(ownerId: String?, actor: MemberSummary?): Boolean =
    GroupAuthority.isActiveOwnerOrAdmin(
        ownerId.orEmpty(), actor?.nodeId, actor?.role, actor?.isBanned == true,
    )

internal fun groupActorCanPressSos(group: GroupSummary?, actor: MemberSummary?): Boolean =
    group != null && actor != null && !group.isLeft && !group.isChannel && group.sosEnabled &&
        GroupSos.canPress(group.ownerId, actor.nodeId, actor.role, group.sosPressRole, actor.isBanned)

internal fun groupActorCanChangeWallpaper(group: GroupSummary?, actor: MemberSummary?): Boolean =
    group != null && actor != null && !group.isLeft && GroupWallpaper.canChange(
        group.ownerId, actor.nodeId, actor.role, actor.permissions, actor.isBanned,
    )

internal fun groupActorCanAssignRanks(ownerId: String?, actor: MemberSummary?): Boolean =
    GroupAuthority.canAssignRanks(
        ownerId.orEmpty(), actor?.nodeId, actor?.role, actor?.permissions ?: 0L, actor?.isBanned == true,
    )

internal fun groupActorCanPin(ownerId: String?, actor: MemberSummary?): Boolean =
    GroupAuthority.canPinMessages(
        ownerId.orEmpty(), actor?.nodeId, actor?.role, actor?.permissions ?: 0L, actor?.isBanned == true,
    )

internal fun groupActorCanManageTopics(ownerId: String?, actor: MemberSummary?): Boolean =
    GroupAuthority.canManageTopics(
        ownerId.orEmpty(), actor?.nodeId, actor?.role, actor?.permissions ?: 0L, actor?.isBanned == true,
    )

internal fun groupActorCanModerateMessages(ownerId: String?, actor: MemberSummary?): Boolean =
    GroupAuthority.canModerateMessages(
        groupOwnerId = ownerId.orEmpty(),
        actorId = actor?.nodeId,
        actorRole = actor?.role,
        adminMask = actor?.permissions ?: 0L,
        isBanned = actor?.isBanned == true,
    )

/** Resolve the explicit BAN_USERS capability separately from message moderation. */
internal fun GroupChatUiState.moderationPermissions(): ApuModerationPermissions {
    if (group?.isLeft != false) return ApuModerationPermissions()
    val actor = me
    val owner = actor != null && !actor.isBanned && group?.ownerId == actor.nodeId
    val canBan = actor != null && !actor.isBanned &&
        actor.role == GroupRole.ADMIN && GroupPermissions.canBan(actor.role, actor.permissions)
    return ApuModerationPermissions(
        canModerate = canModerate && GroupAuthority.canModerateMessages(
            groupOwnerId = group?.ownerId.orEmpty(),
            actorId = actor?.nodeId,
            actorRole = actor?.role,
            adminMask = actor?.permissions ?: 0L,
            isBanned = actor?.isBanned == true,
        ),
        canRestrictMembers = owner || canBan,
        canRestrictAdmins = owner,
    )
}

/** The same explicit moderation policy for channel posts and subscribers. */
internal fun ChannelUiState.moderationPermissions(): ApuModerationPermissions {
    if (channel?.isLeft != false) return ApuModerationPermissions()
    val actor = members.firstOrNull { it.nodeId == myId }
    val owner = actor != null && !actor.isBanned && channel?.ownerId == actor.nodeId
    val canBan = actor != null && !actor.isBanned &&
        actor.role == GroupRole.ADMIN && GroupPermissions.canBan(actor.role, actor.permissions)
    return ApuModerationPermissions(
        canModerate = canModerate && GroupAuthority.canModerateMessages(
            groupOwnerId = channel?.ownerId.orEmpty(),
            actorId = actor?.nodeId,
            actorRole = actor?.role,
            adminMask = actor?.permissions ?: 0L,
            isBanned = actor?.isBanned == true,
        ),
        canRestrictMembers = owner || canBan,
        canRestrictAdmins = owner,
    )
}
