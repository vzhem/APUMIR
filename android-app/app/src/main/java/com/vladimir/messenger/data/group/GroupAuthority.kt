package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.entity.GroupMemberEntity

/** Общие правила для локального действия и прямого пакета его автора. */
object GroupAuthority {
    fun mayAssign(owner: String, actor: GroupMemberEntity?, target: GroupMemberEntity, mask: Long): Boolean {
        if (actor == null || actor.isBanned || target.isBanned || actor.nodeId == target.nodeId ||
            target.nodeId == owner || target.nodeId.isBlank() ||
            (target.role != GroupRole.MEMBER && target.role != GroupRole.ADMIN) ||
            GroupPermissions.validatedAdminAuthorityMask(mask) == null) return false
        if (actor.nodeId == owner) return true
        if (actor.role != GroupRole.ADMIN || !GroupPermissions.canAddAdmins(actor.role, actor.permissions)) return false
        val existing = if (target.role == GroupRole.ADMIN) {
            GroupPermissions.Admin.visibleMask(target.permissions)
        } else {
            0L
        }
        val requested = GroupPermissions.Admin.visibleMask(mask)
        val ceiling = GroupPermissions.Admin.visibleMask(actor.permissions)
        return ((existing or requested) and ceiling.inv()) == 0L
    }

    /** Owner identity, not a stale OWNER roster role, grants unconditional authority. */
    fun isActiveOwnerOrAdmin(
        groupOwnerId: String,
        actorId: String?,
        actorRole: String?,
        isBanned: Boolean,
    ): Boolean = actorId != null && actorId.isNotBlank() && !isBanned &&
        (actorId == groupOwnerId || actorRole == GroupRole.ADMIN)

    /** Admin-only capability checks; OWNER role alone is never an identity proof. */
    fun hasAdminCapability(
        groupOwnerId: String,
        actorId: String?,
        actorRole: String?,
        adminMask: Long,
        capability: Long,
        isBanned: Boolean,
    ): Boolean = GroupPermissions.hasAdminCapability(
        groupOwnerId, actorId, actorRole, adminMask, capability, isBanned,
    )

    fun canManageTopics(
        groupOwnerId: String, actorId: String?, actorRole: String?, adminMask: Long, isBanned: Boolean,
    ): Boolean = hasAdminCapability(
        groupOwnerId, actorId, actorRole, adminMask, GroupPermissions.Admin.MANAGE_TOPICS, isBanned,
    )

    /** Changing public visibility is an administrative capability, not member profile editing. */
    fun canChangeVisibility(
        groupOwnerId: String, actorId: String?, actorRole: String?, adminMask: Long, isBanned: Boolean,
    ): Boolean = hasAdminCapability(
        groupOwnerId, actorId, actorRole, adminMask, GroupPermissions.Admin.CHANGE_INFO, isBanned,
    )

    fun canManageInvites(
        groupOwnerId: String, actorId: String?, actorRole: String?, adminMask: Long, isBanned: Boolean,
    ): Boolean = hasAdminCapability(
        groupOwnerId, actorId, actorRole, adminMask, GroupPermissions.Admin.INVITE_USERS, isBanned,
    )

    /** Invite/admission authority, including the explicit member-level ADD_MEMBERS policy. */
    fun canInvite(
        groupOwnerId: String,
        actorId: String?,
        actorRole: String?,
        adminMask: Long,
        memberMask: Long,
        isBanned: Boolean,
    ): Boolean {
        if (actorId.isNullOrBlank() || isBanned) return false
        if (actorId == groupOwnerId) return true
        return when (actorRole) {
            GroupRole.ADMIN -> GroupPermissions.has(adminMask, GroupPermissions.Admin.INVITE_USERS)
            GroupRole.MEMBER -> GroupPermissions.has(memberMask, GroupPermissions.Member.ADD_MEMBERS)
            else -> false
        }
    }

    /** A transport identity must still be a current, unbanned participant. */
    fun isActiveParticipant(
        groupOwnerId: String,
        actorId: String?,
        actorRole: String?,
        isBanned: Boolean,
    ): Boolean = !actorId.isNullOrBlank() && !isBanned &&
        (actorId == groupOwnerId || actorRole == GroupRole.ADMIN || actorRole == GroupRole.MEMBER)

    /** Poll votes are bound to the authenticated sender and an active roster identity. */
    fun canVoteInPoll(
        groupOwnerId: String,
        senderId: String?,
        declaredVoterId: String,
        senderRole: String?,
        isBanned: Boolean,
    ): Boolean = senderId == declaredVoterId &&
        isActiveParticipant(groupOwnerId, senderId, senderRole, isBanned)

    /** A poll creator may close their own poll while active; owners/admins may close any. */
    fun canClosePoll(
        groupOwnerId: String,
        senderId: String?,
        senderRole: String?,
        pollCreatorId: String,
        isBanned: Boolean,
    ): Boolean = isActiveOwnerOrAdmin(groupOwnerId, senderId, senderRole, isBanned) ||
        (senderId == pollCreatorId && isActiveParticipant(groupOwnerId, senderId, senderRole, isBanned))

    /** Editing is authorized from the authenticated sender and an active roster identity. */
    fun canEditMessage(
        groupOwnerId: String,
        actorId: String?,
        actorRole: String?,
        isBanned: Boolean,
        messageAuthorId: String,
    ): Boolean = isActiveParticipant(groupOwnerId, actorId, actorRole, isBanned) &&
        (actorId == groupOwnerId || actorId == messageAuthorId)

    /** Apply delete rights to the authenticated sender, never to a packet's claimed deleter. */
    fun canDeleteMessages(
        groupOwnerId: String,
        actorId: String?,
        actorRole: String?,
        adminMask: Long,
        isBanned: Boolean,
        targetAuthorId: String?,
    ): Boolean = isActiveParticipant(groupOwnerId, actorId, actorRole, isBanned) &&
        (canModerateMessages(groupOwnerId, actorId, actorRole, adminMask, isBanned) ||
            (targetAuthorId != null && actorId == targetAuthorId))

    fun canPinMessages(
        groupOwnerId: String, actorId: String?, actorRole: String?, adminMask: Long, isBanned: Boolean,
    ): Boolean = hasAdminCapability(
        groupOwnerId, actorId, actorRole, adminMask, GroupPermissions.Admin.PIN_MESSAGES, isBanned,
    )

    /** Apply CHANGE_INFO while binding OWNER authority to the recorded owner ID. */
    fun canChangeInfo(
        groupOwnerId: String,
        actorId: String?,
        actorRole: String?,
        adminMask: Long,
        memberMask: Long,
        isBanned: Boolean,
    ): Boolean {
        if (actorId.isNullOrBlank() || isBanned) return false
        if (actorId == groupOwnerId) return true
        return when (actorRole) {
            GroupRole.ADMIN -> GroupPermissions.canChangeInfo(GroupRole.ADMIN, adminMask, memberMask)
            GroupRole.MEMBER -> GroupPermissions.canChangeInfo(GroupRole.MEMBER, adminMask, memberMask)
            else -> false
        }
    }

    /** Resolve message-moderation rights from identity, role, mask, and ban state. */
    fun canModerateMessages(
        groupOwnerId: String,
        actorId: String?,
        actorRole: String?,
        adminMask: Long,
        isBanned: Boolean,
    ): Boolean {
        if (actorId.isNullOrBlank() || isBanned) return false
        if (actorId == groupOwnerId) return true
        if (actorRole != GroupRole.ADMIN) return false
        return GroupPermissions.canModerateMessages(GroupRole.ADMIN, adminMask)
    }

    fun canRestrict(
        owner: String,
        actorId: String,
        actor: GroupMemberEntity?,
        targetId: String,
        target: GroupMemberEntity?,
    ): Boolean {
        if (actorId.isBlank() || targetId.isBlank() || targetId == actorId || targetId == owner ||
            target?.role == GroupRole.OWNER || actor?.nodeId?.let { it != actorId } == true) return false
        // The group card authenticates the owner ID; the owner's member row can
        // legitimately be missing on a newly joined peer before roster repair.
        if (actorId == owner) return actor?.isBanned != true
        if (actor == null || actor.isBanned) return false
        // A delegated admin cannot assume an unknown target role is an ordinary
        // member: partial rosters or legacy rows may hide protected roles.
        if (target == null || target.role != GroupRole.MEMBER) return false
        return actor.role == GroupRole.ADMIN && GroupPermissions.canBan(actor.role, actor.permissions)
    }

    /** Unban clears only ban state; it never restores membership or old permissions. */
    fun canUnban(
        owner: String,
        actorId: String,
        actor: GroupMemberEntity?,
        targetId: String,
        target: GroupMemberEntity?,
    ): Boolean {
        if (actorId.isBlank() || targetId.isBlank() || targetId == actorId || targetId == owner ||
            actor?.nodeId?.let { it != actorId } == true || target?.role == GroupRole.OWNER) return false
        if (actorId == owner) return actor?.isBanned != true
        if (actor == null || actor.isBanned || actor.role != GroupRole.ADMIN ||
            !GroupPermissions.canBan(actor.role, actor.permissions)) return false
        return target == null || target.role == GroupRole.MEMBER
    }

    fun acceptsProfile(currentOwner: String?, sender: String, declared: String): Boolean =
        sender.isNotBlank() && sender == declared && (currentOwner == null || currentOwner == sender)
}
