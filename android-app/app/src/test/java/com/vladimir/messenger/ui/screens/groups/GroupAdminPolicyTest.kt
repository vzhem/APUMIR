package com.vladimir.messenger.ui.screens.groups

import com.vladimir.messenger.data.group.GroupPermissions
import com.vladimir.messenger.data.group.GroupRole
import com.vladimir.messenger.data.group.MemberSummary
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupAdminPolicyTest {
    private fun member(
        id: String,
        role: String = GroupRole.MEMBER,
        permissions: Long = 0L,
        isMe: Boolean = false,
        isBanned: Boolean = false,
    ) = MemberSummary(id, id, role, 0L, permissions, "", isBanned, isMe)

    @Test fun hiddenMembersAreVisibleOnlyToActiveAdmins() {
        assertTrue(GroupAdminPolicy.canViewMembers(active = true, isAdmin = true, memberListVisible = false))
        assertTrue(GroupAdminPolicy.canViewMembers(active = true, isAdmin = false, memberListVisible = true))
        assertFalse(GroupAdminPolicy.canViewMembers(active = true, isAdmin = false, memberListVisible = false))
        assertFalse(GroupAdminPolicy.canViewMembers(active = false, isAdmin = true, memberListVisible = true))
        val active = member("member")
        val banned = member("banned", isBanned = true)
        assertTrue(GroupAdminPolicy.visibleMembers(listOf(active, banned), allowed = false, isAdmin = true).isEmpty())
        assertTrue(GroupAdminPolicy.visibleMembers(listOf(active, banned), allowed = true, isAdmin = false) == listOf(active))
        assertTrue(GroupAdminPolicy.visibleMembers(listOf(active, banned), allowed = true, isAdmin = true) == listOf(active, banned))
    }

    @Test fun transferRequiresCurrentActiveAdministratorAndOwner() {
        val candidate = member("admin", GroupRole.ADMIN)
        assertTrue(GroupAdminPolicy.canTransferOwnership(true, listOf(candidate), "admin"))
        assertFalse(GroupAdminPolicy.canTransferOwnership(false, listOf(candidate), "admin"))
        assertFalse(GroupAdminPolicy.canTransferOwnership(true, listOf(candidate.copy(isBanned = true)), "admin"))
        assertFalse(GroupAdminPolicy.canTransferOwnership(true, listOf(candidate.copy(role = GroupRole.MEMBER)), "admin"))
        assertFalse(GroupAdminPolicy.canTransferOwnership(true, listOf(candidate.copy(isMe = true)), "admin"))
        assertFalse(GroupAdminPolicy.canTransferOwnership(true, emptyList(), "admin"))
    }

    @Test fun ownerCanManageOthersButNeverSelfOrOwnerRow() {
        val owner = member("owner", GroupRole.OWNER, isMe = true)
        val admin = member("admin", GroupRole.ADMIN)
        val regular = member("member")
        assertTrue(GroupAdminPolicy.canEditAdmin(true, listOf(owner, admin), admin))
        assertTrue(GroupAdminPolicy.canPromoteMember(true, listOf(owner, regular), regular))
        assertTrue(GroupAdminPolicy.canRestrictMember(true, listOf(owner, admin), admin))
        assertFalse(GroupAdminPolicy.canEditAdmin(true, listOf(owner), owner))
        assertFalse(GroupAdminPolicy.canPromoteMember(true, listOf(owner), owner))
        assertFalse(GroupAdminPolicy.canRestrictMember(true, listOf(owner), owner))
    }

    @Test fun delegatedAdminCanOnlyEditSubordinateRolesAndPermissions() {
        val actorMask = GroupPermissions.Admin.ADD_ADMINS or GroupPermissions.Admin.BAN_USERS
        val actor = member("actor", GroupRole.ADMIN, actorMask, isMe = true)
        val targetAdmin = member("target", GroupRole.ADMIN, GroupPermissions.Admin.BAN_USERS)
        val strongerAdmin = member("stronger", GroupRole.ADMIN, actorMask or GroupPermissions.Admin.CHANGE_INFO)
        val regular = member("regular")
        val unknownRole = member("legacy", "FUTURE_ROLE")
        val members = listOf(actor, targetAdmin, strongerAdmin, regular, unknownRole)

        assertTrue(GroupAdminPolicy.canEditAdmin(false, members, targetAdmin))
        assertFalse(GroupAdminPolicy.canEditAdmin(false, members, strongerAdmin))
        assertTrue(GroupAdminPolicy.canPromoteMember(false, members, regular))
        assertTrue(GroupAdminPolicy.canTogglePermission(false, members, targetAdmin, GroupPermissions.Admin.BAN_USERS))
        assertFalse(GroupAdminPolicy.canTogglePermission(false, members, targetAdmin, GroupPermissions.Admin.CHANGE_INFO))
        assertTrue(GroupAdminPolicy.canRestrictMember(false, members, regular))
        assertFalse(GroupAdminPolicy.canRestrictMember(false, members, targetAdmin))
        assertFalse(GroupAdminPolicy.canPromoteMember(false, members, unknownRole))
        assertFalse(GroupAdminPolicy.canRestrictMember(false, members, unknownRole))
    }

    @Test fun unbanNeedsOwnerOrBanUsersAndDoesNotExposeSelfOrOwner() {
        val owner = member("owner", GroupRole.OWNER, isMe = true)
        val bannedMember = member("member", isBanned = true)
        val bannedAdmin = member("admin", GroupRole.ADMIN, isBanned = true)
        assertTrue(GroupAdminPolicy.canUnbanMember(true, listOf(owner, bannedMember), bannedMember))
        assertTrue(GroupAdminPolicy.canUnbanMember(true, listOf(owner, bannedAdmin), bannedAdmin))
        assertFalse(GroupAdminPolicy.canUnbanMember(true, listOf(owner), owner))

        val admin = member("actor", GroupRole.ADMIN, GroupPermissions.Admin.BAN_USERS, isMe = true)
        assertTrue(GroupAdminPolicy.canUnbanMember(false, listOf(admin, bannedMember), bannedMember))
        assertFalse(GroupAdminPolicy.canUnbanMember(false, listOf(admin, bannedAdmin), bannedAdmin))
        assertFalse(GroupAdminPolicy.canUnbanMember(false, listOf(admin), bannedMember))
        val noBan = member("no-ban", GroupRole.ADMIN, GroupPermissions.Admin.DEFAULT, isMe = true)
        assertFalse(GroupAdminPolicy.canUnbanMember(false, listOf(noBan, bannedMember), bannedMember))
    }

    @Test fun explicitZeroMaskDoesNotMakeSubordinateAdminLookStronger() {
        val actor = member("actor", GroupRole.ADMIN, GroupPermissions.Admin.ADD_ADMINS, isMe = true)
        val target = member("target", GroupRole.ADMIN, GroupPermissions.storedAdminMask(0L))
        assertTrue(GroupAdminPolicy.canEditAdmin(false, listOf(actor, target), target))
    }

    @Test fun ordinaryAndBannedAdminsCannotExposeModerationActions() {
        val regularActor = member("actor", GroupRole.MEMBER, GroupPermissions.Admin.ALL, isMe = true)
        val target = member("target")
        assertFalse(GroupAdminPolicy.canPromoteMember(false, listOf(regularActor, target), target))
        assertFalse(GroupAdminPolicy.canRestrictMember(false, listOf(regularActor, target), target))

        val bannedActor = member(
            "actor", GroupRole.ADMIN, GroupPermissions.Admin.ALL, isMe = true, isBanned = true,
        )
        val targetAdmin = member("target", GroupRole.ADMIN)
        assertFalse(GroupAdminPolicy.canEditAdmin(false, listOf(bannedActor, targetAdmin), targetAdmin))
        assertFalse(GroupAdminPolicy.canPromoteMember(false, listOf(bannedActor, target), target))
        assertFalse(GroupAdminPolicy.canRestrictMember(false, listOf(bannedActor, target), target))
    }
}
