package com.vladimir.messenger.ui.screens.groups

import com.vladimir.messenger.data.group.GroupPermissions
import com.vladimir.messenger.data.group.GroupRole
import com.vladimir.messenger.data.group.MemberSummary

/** UI affordance checks; GroupDao revalidates every action transactionally. */
internal object GroupAdminPolicy {
    fun canViewMembers(active: Boolean, isAdmin: Boolean, memberListVisible: Boolean): Boolean =
        active && (isAdmin || memberListVisible)

    fun visibleMembers(members: List<MemberSummary>, allowed: Boolean, isAdmin: Boolean): List<MemberSummary> = when {
        !allowed -> emptyList()
        isAdmin -> members
        else -> members.filterNot { it.isBanned }
    }

    fun canTransferOwnership(isOwner: Boolean, members: List<MemberSummary>, nodeId: String): Boolean =
        isOwner && members.any { it.nodeId == nodeId && !it.isMe && !it.isBanned && it.role == GroupRole.ADMIN }

    fun canEditAdmin(isOwner: Boolean, members: List<MemberSummary>, target: MemberSummary): Boolean {
        if (target.isMe || target.isBanned || target.role != GroupRole.ADMIN) return false
        if (isOwner) return true
        val actor = members.firstOrNull { it.isMe } ?: return false
        return !actor.isBanned && actor.role == GroupRole.ADMIN &&
            GroupPermissions.canAddAdmins(actor.role, actor.permissions) &&
            (GroupPermissions.Admin.visibleMask(target.permissions) and
                GroupPermissions.Admin.visibleMask(actor.permissions).inv()) == 0L
    }

    fun canPromoteMember(isOwner: Boolean, members: List<MemberSummary>, target: MemberSummary): Boolean {
        if (target.isMe || target.isBanned || target.role != GroupRole.MEMBER) return false
        if (isOwner) return true
        val actor = members.firstOrNull { it.isMe } ?: return false
        return !actor.isBanned && actor.role == GroupRole.ADMIN &&
            GroupPermissions.canAddAdmins(actor.role, actor.permissions)
    }

    fun canRestrictMember(isOwner: Boolean, members: List<MemberSummary>, target: MemberSummary): Boolean {
        if (target.isMe || target.isBanned || target.role == GroupRole.OWNER || target.nodeId.isBlank()) return false
        if (isOwner) return true
        val actor = members.firstOrNull { it.isMe } ?: return false
        return !actor.isBanned && actor.role == GroupRole.ADMIN && target.role == GroupRole.MEMBER &&
            GroupPermissions.canBan(actor.role, actor.permissions)
    }

    fun canUnbanMember(isOwner: Boolean, members: List<MemberSummary>, target: MemberSummary): Boolean {
        val current = members.firstOrNull { it.nodeId == target.nodeId } ?: return false
        if (!current.isBanned || current.nodeId.isBlank() || current.isMe || current.role == GroupRole.OWNER) return false
        if (isOwner) return true
        val actor = members.firstOrNull { it.isMe } ?: return false
        return !actor.isBanned && actor.role == GroupRole.ADMIN && current.role == GroupRole.MEMBER &&
            GroupPermissions.canBan(actor.role, actor.permissions)
    }

    fun canTogglePermission(
        isOwner: Boolean,
        members: List<MemberSummary>,
        target: MemberSummary,
        flag: Long,
    ): Boolean = canEditAdmin(isOwner, members, target) &&
        (isOwner || members.firstOrNull { it.isMe }?.let { GroupPermissions.has(it.permissions, flag) } == true)
}
