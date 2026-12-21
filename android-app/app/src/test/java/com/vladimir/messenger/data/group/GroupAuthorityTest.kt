package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import org.junit.Assert.*
import org.junit.Test

class GroupAuthorityTest {
    private val owner = GroupMemberEntity("g", "o", role = GroupRole.OWNER)
    private val admin = owner.copy(nodeId = "a", role = GroupRole.ADMIN, permissions = GroupPermissions.Admin.ADD_ADMINS)
    private val member = GroupMemberEntity("g", "m")

    @Test fun ownerCanGrantAllButCannotEditSelf() {
        assertTrue(GroupAuthority.mayAssign("o", owner, member, GroupPermissions.Admin.ALL))
        assertFalse(GroupAuthority.mayAssign("o", owner, owner, 0L))
        assertFalse(GroupAuthority.mayAssign("o", owner, member, -1L))
    }

    @Test fun noSelfPromotionOrEditingStrongerAdmin() {
        assertFalse(GroupAuthority.mayAssign("o", admin, admin, 0L))
        assertFalse(GroupAuthority.mayAssign("o", admin, member, GroupPermissions.Admin.BAN_USERS))
        assertFalse(GroupAuthority.mayAssign("o", admin, admin.copy(nodeId = "b", permissions = GroupPermissions.Admin.ALL), 0L))
        assertTrue(GroupAuthority.mayAssign("o", admin, member, admin.permissions))
        val explicitZero = GroupPermissions.ADMIN_EXPLICIT_ZERO_MASK_FLAG
        assertTrue(GroupAuthority.mayAssign("o", admin, member, explicitZero))
        assertFalse(GroupPermissions.canModerateMessages(GroupRole.ADMIN, explicitZero))
        assertFalse(GroupAuthority.mayAssign("o", admin, member, explicitZero or GroupPermissions.Admin.CHANGE_INFO))
    }

    @Test fun bannedAndOrdinaryMembersCannotDelegate() {
        assertFalse(GroupAuthority.mayAssign("o", admin.copy(isBanned = true), member, 0L))
        assertFalse(GroupAuthority.mayAssign("o", owner, member.copy(isBanned = true), 0L))
        assertFalse(GroupAuthority.mayAssign("o", member.copy(permissions = GroupPermissions.Admin.ALL), admin, 0L))
    }

    @Test fun deletingOtherMessagesRequiresExplicitDeletePermissionAndActiveIdentity() {
        assertTrue(GroupAuthority.canModerateMessages("o", "o", null, 0L, false))
        assertFalse(GroupAuthority.canModerateMessages("o", "o", GroupRole.OWNER, GroupPermissions.Admin.ALL, true))
        for (mask in listOf(
            0L,
            GroupPermissions.Admin.DEFAULT,
            GroupPermissions.Admin.BAN_USERS,
            GroupPermissions.storedAdminMask(0L),
        )) {
            assertFalse("mask without DELETE_MESSAGES must not authorize deletion: $mask",
                GroupAuthority.canModerateMessages("o", "a", GroupRole.ADMIN, mask, false))
        }
        assertTrue(GroupAuthority.canModerateMessages(
            "o", "a", GroupRole.ADMIN, GroupPermissions.Admin.DELETE_MESSAGES, false,
        ))
        assertTrue(GroupAuthority.canModerateMessages(
            "o", "a", GroupRole.ADMIN,
            GroupPermissions.Admin.DELETE_MESSAGES or GroupPermissions.Admin.BAN_USERS, false,
        ))
        assertFalse("a stale OWNER row cannot stand in for the group owner ID",
            GroupAuthority.canModerateMessages("o", "a", GroupRole.OWNER, GroupPermissions.Admin.ALL, false))
    }

    @Test fun ownerCapabilitiesAreBoundToIdentityAndBanState() {
        assertTrue(GroupAuthority.canManageTopics("o", "o", null, 0L, false))
        assertFalse(GroupAuthority.canManageTopics("o", "a", GroupRole.OWNER, 0L, false))
        assertFalse(GroupAuthority.canManageTopics("o", "o", GroupRole.OWNER, 0L, true))
        assertTrue(GroupAuthority.canChangeInfo("o", "o", null, 0L, 0L, false))
        assertFalse(GroupAuthority.canChangeInfo("o", "a", GroupRole.OWNER, GroupPermissions.Admin.ALL, 0L, false))
        assertFalse(GroupAuthority.canChangeInfo("o", "legacy", "FUTURE_ROLE", 0L,
            GroupPermissions.Member.CHANGE_INFO, false))
    }

    @Test fun publicVisibilityRequiresActiveOwnerOrAdminChangeInfo() {
        val flag = GroupPermissions.Admin.CHANGE_INFO
        assertTrue(GroupAuthority.canChangeVisibility("o", "o", GroupRole.OWNER, 0L, false))
        assertTrue(GroupAuthority.canChangeVisibility("o", "a", GroupRole.ADMIN, flag, false))
        assertFalse(GroupAuthority.canChangeVisibility("o", "a", GroupRole.ADMIN, 0L, false))
        assertFalse(GroupAuthority.canChangeVisibility("o", "a", GroupRole.ADMIN, flag, true))
        assertFalse(GroupAuthority.canChangeVisibility("o", "m", GroupRole.MEMBER, GroupPermissions.Member.CHANGE_INFO, false))
        assertFalse(GroupAuthority.canChangeVisibility("o", "a", GroupRole.OWNER, flag, false))
        assertFalse(GroupAuthority.canChangeVisibility("o", "o", GroupRole.OWNER, flag, true))
    }

    @Test fun managingInvitesUsesCurrentOwnerOrActiveAdminCapability() {
        assertTrue(GroupAuthority.canManageInvites("o", "o", GroupRole.MEMBER, 0L, false))
        assertTrue(GroupAuthority.canManageInvites(
            "o", "a", GroupRole.ADMIN, GroupPermissions.Admin.INVITE_USERS, false,
        ))
        assertFalse(GroupAuthority.canManageInvites("o", "a", GroupRole.ADMIN, 0L, false))
        assertFalse(GroupAuthority.canManageInvites("o", "former", GroupRole.OWNER, GroupPermissions.Admin.ALL, false))
        assertFalse(GroupAuthority.canManageInvites("o", "o", GroupRole.OWNER, 0L, true))
    }

    @Test fun inviteRightsBindOwnerIdentityAndKeepMemberInvitePolicy() {
        assertTrue(GroupAuthority.canInvite("o", "o", null, 0L, 0L, false))
        assertTrue(GroupAuthority.canInvite("o", "a", GroupRole.ADMIN,
            GroupPermissions.Admin.INVITE_USERS, 0L, false))
        assertFalse(GroupAuthority.canInvite("o", "a", GroupRole.ADMIN, 0L, 0L, false))
        assertTrue(GroupAuthority.canInvite("o", "m", GroupRole.MEMBER,
            0L, GroupPermissions.Member.ADD_MEMBERS, false))
        assertFalse(GroupAuthority.canInvite("o", "stale", GroupRole.OWNER,
            GroupPermissions.Admin.ALL, GroupPermissions.Member.ALL, false))
        assertFalse(GroupAuthority.canInvite("o", "o", GroupRole.OWNER, 0L, 0L, true))
    }

    @Test fun pollVotesBindDeclaredVoterAndRequireActiveMembership() {
        assertTrue(GroupAuthority.canVoteInPoll("o", "o", "o", null, false))
        assertTrue(GroupAuthority.canVoteInPoll("o", "m", "m", GroupRole.MEMBER, false))
        assertTrue(GroupAuthority.canVoteInPoll("o", "a", "a", GroupRole.ADMIN, false))
        assertFalse(GroupAuthority.canVoteInPoll("o", "a", "m", GroupRole.ADMIN, false))
        assertFalse(GroupAuthority.canVoteInPoll("o", "m", "m", GroupRole.MEMBER, true))
        assertFalse(GroupAuthority.canVoteInPoll("o", "stale", "stale", GroupRole.OWNER, false))
        assertFalse(GroupAuthority.canVoteInPoll("o", null, "m", GroupRole.MEMBER, false))
    }

    @Test fun pollCloseRequiresCreatorOrCurrentActiveModerator() {
        assertTrue(GroupAuthority.canClosePoll("o", "o", null, "m", false))
        assertTrue(GroupAuthority.canClosePoll("o", "a", GroupRole.ADMIN, "m", false))
        assertTrue(GroupAuthority.canClosePoll("o", "m", GroupRole.MEMBER, "m", false))
        assertFalse(GroupAuthority.canClosePoll("o", "m", GroupRole.MEMBER, "other", false))
        assertFalse(GroupAuthority.canClosePoll("o", "stale", GroupRole.OWNER, "stale", false))
        assertFalse(GroupAuthority.canClosePoll("o", "m", GroupRole.MEMBER, "m", true))
    }

    @Test fun editRightsRequireMessageAuthorOrCurrentActiveOwner() {
        assertTrue(GroupAuthority.canEditMessage("o", "o", null, false, "m"))
        assertTrue(GroupAuthority.canEditMessage("o", "m", GroupRole.MEMBER, false, "m"))
        assertFalse(GroupAuthority.canEditMessage("o", "m", GroupRole.MEMBER, false, "other"))
        assertFalse(GroupAuthority.canEditMessage("o", "stale", GroupRole.OWNER, false, "stale"))
        assertFalse(GroupAuthority.canEditMessage("o", "o", null, true, "m"))
    }

    @Test fun messageDeleteAuthorizationUsesTransportActorNotClaimedDeleter() {
        assertTrue(GroupAuthority.canDeleteMessages("o", "m", GroupRole.MEMBER, 0L, false, "m"))
        assertFalse(GroupAuthority.canDeleteMessages("o", "m", GroupRole.MEMBER, 0L, false, "author"))
        assertTrue(GroupAuthority.canDeleteMessages(
            "o", "a", GroupRole.ADMIN, GroupPermissions.Admin.DELETE_MESSAGES, false, "author",
        ))
        assertFalse(GroupAuthority.canDeleteMessages(
            "o", "a", GroupRole.ADMIN, GroupPermissions.Admin.DELETE_MESSAGES, true, "author",
        ))
        for (mask in listOf(
            0L,
            GroupPermissions.Admin.DEFAULT,
            GroupPermissions.Admin.BAN_USERS,
            GroupPermissions.storedAdminMask(0L),
        )) {
            assertFalse("mask without DELETE_MESSAGES must fail closed: $mask",
                GroupAuthority.canDeleteMessages("o", "a", GroupRole.ADMIN, mask, false, "author"))
        }
        assertFalse(GroupAuthority.canDeleteMessages("o", "stale", GroupRole.OWNER,
            GroupPermissions.Admin.ALL, false, "stale"))
        assertFalse(GroupAuthority.canDeleteMessages("o", "m", GroupRole.MEMBER, 0L, false, null))
        assertTrue(GroupAuthority.canDeleteMessages("o", "o", null, 0L, false, null))
    }

    @Test fun messageModerationDoesNotAllowBans() {
        for (mask in listOf(0L, GroupPermissions.Admin.DEFAULT, GroupPermissions.Admin.DELETE_MESSAGES)) {
            assertFalse(GroupAuthority.canRestrict("o", "a", admin.copy(permissions = mask), "m", member))
        }
        val moderator = admin.copy(permissions = GroupPermissions.Admin.BAN_USERS)
        assertTrue(GroupAuthority.canRestrict("o", "a", moderator, "m", member))
        assertFalse("missing roster rows are not assumed to be ordinary members",
            GroupAuthority.canRestrict("o", "a", moderator, "unknown", null))
        assertFalse(GroupAuthority.canRestrict("o", "a", moderator, "o", owner))
        assertFalse(GroupAuthority.canRestrict("o", "a", moderator, "b", admin.copy(nodeId = "b")))
        assertFalse("unknown stored roles fail closed for delegated moderation",
            GroupAuthority.canRestrict("o", "a", moderator, "legacy", member.copy(nodeId = "legacy", role = "FUTURE_ROLE")))
        assertFalse("unknown stored roles cannot be promoted through stale/corrupt roster rows",
            GroupAuthority.mayAssign("o", admin, member.copy(nodeId = "legacy", role = "FUTURE_ROLE"), 0L))
        assertTrue("the owner may block a target whose row has not arrived",
            GroupAuthority.canRestrict("o", "o", owner, "unknown", null))
        assertTrue("a newly joined peer can authenticate a kick from the recorded owner before its roster arrives",
            GroupAuthority.canRestrict("o", "o", null, "m", member))
    }

    @Test fun profileCannotRedefineOwner() {
        assertFalse(GroupAuthority.acceptsProfile("o", "m", "m"))
        assertTrue(GroupAuthority.acceptsProfile(null, "o", "o"))
        assertTrue(GroupAuthority.acceptsProfile("o", "o", "o"))
    }

    @Test fun legacyRosterCannotCarryMasksButAuthorityWireDistinguishesLegacyAndExplicitZero() {
        val rows = listOf(
            GroupWire.RosterEntry("legacy", "Л", GroupRole.ADMIN, 0L),
            GroupWire.RosterEntry("zero", "А", GroupRole.ADMIN, GroupPermissions.ADMIN_EXPLICIT_ZERO_MASK_FLAG),
            GroupWire.RosterEntry("member", "Б", GroupRole.MEMBER, 0L),
        )
        val legacy = GroupWire.parse(GroupWire.buildRoster("g", rows)) as GroupWire.Packet.Roster
        assertNull(legacy.entries.first().adminMask)
        val packet = GroupWire.parse(GroupAuthorityWire.build("g", rows)) as GroupWire.Packet.Roster
        assertEquals(rows, packet.entries)
    }

    @Test fun invalidMasksAndDuplicateTargetsAreRejected() {
        val id = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("a".toByteArray())
        fun packet(role: String, mask: String) =
            "${GroupWire.PREFIX}|${GroupAuthorityWire.KIND}|g|$id,,${role},$mask"
        assertNull(GroupWire.parse(packet(GroupRole.ADMIN, "-1")))
        assertNull(GroupWire.parse(packet(GroupRole.OWNER, "0")))
        assertNull(GroupWire.parse(packet(GroupRole.MEMBER, "7")))
        val row = GroupAuthorityWire.build("g", listOf(
            GroupWire.RosterEntry("a", "Имя", GroupRole.ADMIN, 7L),
        )).substringAfterLast('|')
        assertNull(GroupWire.parse("${GroupWire.PREFIX}|${GroupAuthorityWire.KIND}|g|$row;$row"))
    }
}
