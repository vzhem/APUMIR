package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.dao.AvatarDao
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.entity.AvatarEntity
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupAvatarReplicationTest {
    @Test
    fun localActionsRequireActiveIdentityAndCurrentInfoPermission() = runBlocking {
        val dao = Avatars()
        var group = group()
        var member = member(role = GroupRole.MEMBER, permissions = 0)
        val replication = GroupAvatarReplication(
            groupDao = groups(group, member), avatarDao = dao, nodeId = { "me" }, clock = { 10L },
            memberMask = { GroupPermissions.Member.DEFAULT }, recipients = { _, _ -> emptyList() },
            deliver = { _, _, _ -> error("no recipients expected") },
        )

        assertTrue(replication.save("g1", "YWJj").isFailure)
        assertTrue(dao.rows.isEmpty())

        member = member.copy(permissions = GroupPermissions.Member.CHANGE_INFO)
        val allowed = GroupAvatarReplication(
            groupDao = groups(group, member), avatarDao = dao, nodeId = { "me" }, clock = { 10L },
            memberMask = { GroupPermissions.Member.CHANGE_INFO }, recipients = { _, _ -> emptyList() },
            deliver = { _, _, _ -> error("no recipients expected") },
        )
        assertTrue(allowed.save("g1", "YWJj").isSuccess)
        assertEquals("YWJj", dao.rows.values.single().dataB64)

        group = group.copy(isLeft = true)
        assertTrue(replication(group, member, dao).save("g1", "ZGVm").isFailure)
        assertEquals(1, dao.rows.size)
    }

    @Test
    fun ingressRequiresAuthenticatedAdminAndActiveLocalMember() = runBlocking {
        val dao = Avatars()
        val replication = replication(group(), member(role = GroupRole.MEMBER), dao)
        val envelope = GroupWire.Packet.Avatar("g:g1", "YWJj", 20L, 0)

        assertTrue(replication.receive(envelope, "member")) // consumed, but ordinary member cannot set info
        assertTrue(dao.rows.isEmpty())
        assertTrue(replication.receive(envelope.copy(ownerId = "g:other"), "admin"))
        assertTrue(dao.rows.isEmpty())

        val bannedLocal = replication(group(), member(role = GroupRole.MEMBER, banned = true), dao)
        assertTrue(bannedLocal.receive(envelope, "owner"))
        assertTrue(dao.rows.isEmpty())
    }

    @Test
    fun incomingAvatarUsesAuthenticatedSenderAndReplacesOnlyWithNewerRevision() = runBlocking {
        val dao = Avatars()
        val replication = replication(group(), member(role = GroupRole.ADMIN), dao)
        val initial = GroupWire.Packet.Avatar("g:g1", "YWJj", 20L, 0)
        assertTrue(replication.receive(initial, "admin"))
        assertEquals(20L, dao.rows.values.single().updatedAtMs)

        val spoofed = replication(group(), member(role = GroupRole.ADMIN), dao)
        assertTrue(spoofed.receive(initial.copy(dataB64 = "ZGVm", updatedAtMs = 30L), "stranger"))
        assertEquals("YWJj", dao.rows.values.single().dataB64)

        assertTrue(replication.receive(initial.copy(dataB64 = "ZGVm", updatedAtMs = 19L), "owner"))
        assertEquals("YWJj", dao.rows.values.single().dataB64)
        assertFalse(replication.receive(initial.copy(ownerId = "peer"), "owner"))
    }

    private fun replication(
        group: GroupEntity,
        local: GroupMemberEntity,
        dao: Avatars = Avatars(),
    ) = GroupAvatarReplication(
        groupDao = groups(group, local), avatarDao = dao, nodeId = { "me" }, clock = { 10L },
        memberMask = { GroupPermissions.Member.DEFAULT }, recipients = { _, _ -> listOf("peer") },
        deliver = { _, _, _ -> },
    )

    private fun groups(group: GroupEntity, local: GroupMemberEntity): GroupDao =
        Proxy.newProxyInstance(GroupDao::class.java.classLoader, arrayOf(GroupDao::class.java)) { _, method, args ->
            when (method.name) {
                "getGroupById" -> group.takeIf { it.id == args[0] }
                "getMember" -> when (val id = args[1] as String) {
                    "me" -> local
                    "owner" -> member(nodeId = id, role = GroupRole.OWNER)
                    "admin" -> member(
                        nodeId = id, role = GroupRole.ADMIN,
                        permissions = GroupPermissions.Admin.CHANGE_INFO,
                    )
                    "member" -> member(nodeId = id, role = GroupRole.MEMBER)
                    else -> null
                }
                else -> error("Unexpected GroupDao call: ${method.name}")
            }
        } as GroupDao

    private fun group(isLeft: Boolean = false) = GroupEntity(
        id = "g1", title = "Group", ownerId = "owner", isLeft = isLeft,
    )

    private fun member(
        nodeId: String = "me",
        role: String,
        permissions: Long = 0L,
        banned: Boolean = false,
    ) = GroupMemberEntity(
        groupId = "g1", nodeId = nodeId, displayName = nodeId, role = role,
        isBanned = banned, permissions = permissions,
    )

    private class Avatars : AvatarDao {
        val rows = mutableMapOf<String, AvatarEntity>()
        override fun observeAll(): kotlinx.coroutines.flow.Flow<List<AvatarEntity>> =
            error("Not used by replication policy")
        override suspend fun all(): List<AvatarEntity> = error("Not used by replication policy")
        override suspend fun byOwner(ownerId: String): AvatarEntity? = rows[ownerId]
        override suspend fun upsert(entry: AvatarEntity) {
            rows[entry.ownerId] = entry
        }
        override suspend fun deleteByOwner(ownerId: String) {
            rows.remove(ownerId)
        }
    }
}
