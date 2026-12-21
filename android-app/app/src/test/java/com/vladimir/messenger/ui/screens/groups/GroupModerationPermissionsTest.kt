package com.vladimir.messenger.ui.screens.groups

import com.vladimir.messenger.data.group.GroupPermissions
import com.vladimir.messenger.data.group.GroupRole
import com.vladimir.messenger.data.group.GroupSummary
import com.vladimir.messenger.data.group.MemberSummary
import com.vladimir.messenger.ui.screens.channels.ChannelUiState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupModerationPermissionsTest {
    private fun member(role: String, permissions: Long, nodeId: String = "actor", isBanned: Boolean = false) =
        MemberSummary(nodeId, nodeId, role, 0L, permissions, "", isBanned, true)

    private fun summary(ownerId: String) = GroupSummary(
        id = "g", title = "Group", about = "", ownerId = ownerId,
        isPublic = false, topicsEnabled = true,
        memberPermissions = GroupPermissions.Member.DEFAULT,
        memberCount = 2, unreadCount = 0, lastMessagePreview = null,
        lastMessageAtMs = null, myRole = GroupRole.MEMBER, pendingRequests = 0,
    )

    @Test fun actorUiCapabilitiesRespectBanAndExplicitZeroAdminMask() {
        val owner = member(GroupRole.OWNER, GroupPermissions.Admin.ALL, "owner")
        assertTrue(groupActorCanPin("owner", owner))
        assertTrue(groupActorCanManageTopics("owner", owner))
        assertTrue(groupActorCanModerateMessages("owner", owner))

        val bannedOwner = owner.copy(isBanned = true)
        assertFalse(groupActorCanPin("owner", bannedOwner))
        assertFalse(groupActorCanManageTopics("owner", bannedOwner))
        assertFalse(groupActorCanModerateMessages("owner", bannedOwner))

        val zeroAdmin = member(GroupRole.ADMIN, GroupPermissions.ADMIN_EXPLICIT_ZERO_MASK_FLAG)
        assertFalse(groupActorCanPin("owner", zeroAdmin))
        assertFalse(groupActorCanManageTopics("owner", zeroAdmin))
        assertFalse(groupActorCanModerateMessages("owner", zeroAdmin))

        val staleOwner = member(GroupRole.OWNER, GroupPermissions.Admin.ALL)
        assertFalse(groupActorCanPin("owner", staleOwner))
        assertFalse(groupActorCanManageTopics("owner", staleOwner))
        assertFalse(groupActorCanModerateMessages("owner", staleOwner))
    }

    @Test fun messageDeletePermissionDoesNotGrantBanUsers() {
        val admin = member(GroupRole.ADMIN, GroupPermissions.Admin.DELETE_MESSAGES)
        val groupPermissions = GroupChatUiState(
            group = summary("owner"), me = admin, canModerate = true,
        ).moderationPermissions()
        val channelPermissions = ChannelUiState(
            channel = summary("owner"), members = listOf(admin), myId = admin.nodeId,
            canModerate = true,
        ).moderationPermissions()

        assertFalse(groupPermissions.canRestrictMembers)
        assertFalse(groupPermissions.canRestrictAdmins)
        assertFalse(channelPermissions.canRestrictMembers)
        assertFalse(channelPermissions.canRestrictAdmins)
    }

    @Test fun deleteCapabilityIsExplicitForGroupsAndChannels() {
        val masksWithoutDelete = listOf(
            0L,
            GroupPermissions.Admin.DEFAULT,
            GroupPermissions.Admin.BAN_USERS,
            GroupPermissions.storedAdminMask(0L),
        )
        for (mask in masksWithoutDelete) {
            val admin = member(GroupRole.ADMIN, mask)
            val group = GroupChatUiState(
                group = summary("owner"), me = admin, canModerate = true,
            ).moderationPermissions()
            val channel = ChannelUiState(
                channel = summary("owner"), members = listOf(admin), myId = admin.nodeId,
                canModerate = true,
            ).moderationPermissions()
            assertFalse("group mask $mask", group.canModerate)
            assertFalse("channel mask $mask", channel.canModerate)
        }
        val admin = member(GroupRole.ADMIN, GroupPermissions.Admin.DELETE_MESSAGES)
        assertTrue(GroupChatUiState(
            group = summary("owner"), me = admin, canModerate = true,
        ).moderationPermissions().canModerate)
        assertTrue(ChannelUiState(
            channel = summary("owner"), members = listOf(admin), myId = admin.nodeId,
            canModerate = true,
        ).moderationPermissions().canModerate)
    }

    @Test fun banPermissionAndOwnerIdentityAreSeparated() {
        val bannedAdmin = member(GroupRole.ADMIN, GroupPermissions.Admin.BAN_USERS, isBanned = true)
        val bannedPermissions = GroupChatUiState(
            group = summary("owner"), me = bannedAdmin, canModerate = true,
        ).moderationPermissions()
        val bannedChannelPermissions = ChannelUiState(
            channel = summary("owner"), members = listOf(bannedAdmin), myId = bannedAdmin.nodeId,
            canModerate = true,
        ).moderationPermissions()
        assertFalse(bannedPermissions.canModerate)
        assertFalse(bannedChannelPermissions.canModerate)
        assertFalse(bannedPermissions.canRestrictMembers)

        val moderator = member(GroupRole.ADMIN, GroupPermissions.Admin.BAN_USERS)
        val adminPermissions = GroupChatUiState(
            group = summary("owner"), me = moderator,
        ).moderationPermissions()
        assertTrue(adminPermissions.canRestrictMembers)
        assertFalse(adminPermissions.canRestrictAdmins)

        val owner = member(GroupRole.OWNER, GroupPermissions.Admin.ALL, "owner")
        val ownerPermissions = GroupChatUiState(
            group = summary(owner.nodeId), me = owner,
        ).moderationPermissions()
        assertTrue(ownerPermissions.canRestrictMembers)
        assertTrue(ownerPermissions.canRestrictAdmins)
    }

    @Test fun missingOrLeftGroupCannotExposeStaleModerationActions() {
        val actor = member(GroupRole.ADMIN, GroupPermissions.Admin.ALL)
        for (card in listOf(null, summary(actor.nodeId).copy(isLeft = true))) {
            val group = GroupChatUiState(group = card, me = actor, canModerate = true)
            val channel = ChannelUiState(
                channel = card?.copy(isChannel = true), members = listOf(actor),
                myId = actor.nodeId, canModerate = true,
            )
            for (rights in listOf(group.moderationPermissions(), channel.moderationPermissions())) {
                assertFalse(rights.canModerate)
                assertFalse(rights.canRestrictMembers)
                assertFalse(rights.canRestrictAdmins)
            }
        }
    }
}
