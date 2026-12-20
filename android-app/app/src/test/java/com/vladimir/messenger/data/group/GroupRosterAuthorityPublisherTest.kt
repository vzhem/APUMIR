package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupRosterAuthorityPublisherTest {
    @Test fun ownerSnapshotIncludesAllAdminMasksAndChangedMember() = runBlocking {
        val owner = GroupMemberEntity("g", "owner", role = GroupRole.OWNER)
        val admins = listOf(
            GroupMemberEntity("g", "a", role = GroupRole.ADMIN, permissions = GroupPermissions.Admin.DEFAULT),
            GroupMemberEntity("g", "zero", role = GroupRole.ADMIN, permissions = GroupPermissions.storedAdminMask(0L)),
            GroupMemberEntity("g", "legacy", role = GroupRole.ADMIN, permissions = 0L),
            GroupMemberEntity("g", "b", role = GroupRole.ADMIN, permissions = GroupPermissions.Admin.BAN_USERS, isBanned = true),
        )
        val member = GroupMemberEntity("g", "m", role = GroupRole.MEMBER)
        val sent = mutableListOf<String>()

        publishGroupAuthorityRoster(
            groupId = "g",
            members = listOf(owner) + admins + member,
            owner = true,
            currentNodeId = "owner",
            newcomer = null,
            adminsChanged = true,
            changedId = "m",
            broadcast = { _, envelope -> sent += envelope },
            deliver = { _, _, _ -> error("unexpected direct delivery") },
        )

        assertEquals(1, sent.size)
        val packet = GroupWire.parse(sent.single()) as GroupWire.Packet.Roster
        assertEquals(setOf("a", "zero", "legacy", "m"), packet.entries.map { it.nodeId }.toSet())
        assertEquals(GroupPermissions.Admin.DEFAULT, packet.entries.single { it.nodeId == "a" }.adminMask)
        assertEquals(GroupPermissions.ADMIN_EXPLICIT_ZERO_MASK_FLAG,
            packet.entries.single { it.nodeId == "zero" }.adminMask)
        assertEquals(0L, packet.entries.single { it.nodeId == "legacy" }.adminMask)
        assertEquals(0L, packet.entries.single { it.nodeId == "m" }.adminMask)
    }

    @Test fun ownerResyncSendsCurrentMasksOnlyToOneRecipient() = runBlocking {
        val members = listOf(
            GroupMemberEntity("g", "owner", role = GroupRole.OWNER),
            GroupMemberEntity("g", "admin", role = GroupRole.ADMIN, permissions = GroupPermissions.Admin.DELETE_MESSAGES),
            GroupMemberEntity("g", "legacy", role = GroupRole.ADMIN, permissions = 0L),
            GroupMemberEntity("g", "member", role = GroupRole.MEMBER),
        )
        val delivered = mutableListOf<Pair<String, String>>()

        publishGroupAuthorityResync(
            groupId = "g",
            groupOwnerId = "owner",
            members = members,
            currentNodeId = "owner",
            recipient = "offline-peer",
        ) { _, envelope, recipient -> delivered += recipient to envelope }

        assertEquals(listOf("offline-peer"), delivered.map { it.first })
        val entries = (GroupWire.parse(delivered.single().second) as GroupWire.Packet.Roster).entries
        assertEquals(setOf("admin", "legacy"), entries.map { it.nodeId }.toSet())
        assertEquals(GroupPermissions.Admin.DELETE_MESSAGES, entries.single { it.nodeId == "admin" }.adminMask)
        assertEquals(0L, entries.single { it.nodeId == "legacy" }.adminMask)
    }

    @Test fun delegateCannotAuthorAnOwnerResyncSnapshot() = runBlocking {
        val sent = mutableListOf<String>()
        publishGroupAuthorityResync(
            groupId = "g",
            groupOwnerId = "owner",
            members = listOf(
                GroupMemberEntity("g", "owner", role = GroupRole.OWNER),
                GroupMemberEntity("g", "actor", role = GroupRole.ADMIN, permissions = GroupPermissions.Admin.ALL),
            ),
            currentNodeId = "actor",
            recipient = "offline-peer",
        ) { _, envelope, _ -> sent += envelope }
        assertTrue(sent.isEmpty())
    }

    @Test fun delegatePublishesOnlyChangedTargetAndDirectNewcomerCopy() = runBlocking {
        val members = listOf(
            GroupMemberEntity("g", "owner", role = GroupRole.OWNER),
            GroupMemberEntity("g", "actor", role = GroupRole.ADMIN, permissions = GroupPermissions.Admin.ADD_ADMINS),
            GroupMemberEntity("g", "target", role = GroupRole.ADMIN, permissions = GroupPermissions.Admin.ADD_ADMINS),
            GroupMemberEntity("g", "other", role = GroupRole.ADMIN, permissions = GroupPermissions.Admin.ALL),
        )
        val sent = mutableListOf<String>()
        val delivered = mutableListOf<Pair<String, String>>()

        publishGroupAuthorityRoster(
            groupId = "g",
            members = members,
            owner = false,
            currentNodeId = "actor",
            newcomer = "new",
            adminsChanged = true,
            changedId = "target",
            broadcast = { _, envelope -> sent += envelope },
            deliver = { _, envelope, recipient -> delivered += recipient to envelope },
        )

        assertEquals(1, sent.size)
        assertEquals(listOf("new"), delivered.map { it.first })
        val packet = GroupWire.parse(sent.single()) as GroupWire.Packet.Roster
        assertEquals(listOf("target"), packet.entries.map { it.nodeId })
        assertEquals(GroupPermissions.Admin.ADD_ADMINS, packet.entries.single().adminMask)
        assertTrue(sent.single() == delivered.single().second)
    }
}
