package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GroupFanoutPolicyTest {
    @Test
    fun fanoutTargetsOnlyCurrentActiveMembers() = runBlocking {
        val group = GroupEntity("g", "Group", ownerId = "owner")
        val members = listOf(
            member("owner", GroupRole.OWNER),
            member("me", GroupRole.MEMBER),
            member("admin", GroupRole.ADMIN),
            member("member", GroupRole.MEMBER),
            member("future", "FUTURE_ROLE"),
            member("stale-owner", GroupRole.OWNER),
            member("banned", GroupRole.MEMBER, banned = true),
        )
        val dao = groupDao(group, members)

        assertEquals(
            setOf("owner", "admin", "member"),
            activeGroupFanoutRecipients(dao, "g", "me", excludeLocal = true)?.toSet(),
        )
        assertEquals(
            setOf("owner", "admin", "member", "me"),
            activeGroupFanoutRecipients(dao, "g", "me", excludeLocal = false)?.toSet(),
        )
    }

    @Test
    fun fanoutFailsClosedForLeftBannedOrInactiveLocalIdentity() = runBlocking {
        val active = member("me", GroupRole.MEMBER)
        assertNull(activeGroupFanoutRecipients(groupDao(group(isLeft = true), listOf(active)), "g", "me", true))
        assertNull(activeGroupFanoutRecipients(
            groupDao(group(), listOf(active.copy(isBanned = true))), "g", "me", true,
        ))
        assertNull(activeGroupFanoutRecipients(
            groupDao(group(), listOf(active.copy(role = "UNKNOWN"))), "g", "me", true,
        ))
    }

    @Test
    fun directTargetsAreRecheckedAndUnknownPeersNeedPublicMembershipContext() = runBlocking {
        val group = group()
        val members = listOf(
            member("owner", GroupRole.OWNER), member("me", GroupRole.ADMIN),
            member("active", GroupRole.MEMBER), member("stale", GroupRole.OWNER),
            member("banned", GroupRole.MEMBER, banned = true),
        )
        val dao = groupDao(group, members)
        assertEquals(listOf("active"), activeGroupPeerTargets(
            dao, "g", "me", listOf("active", "stale", "banned", "unknown", "me"),
        ))
        assertEquals(listOf("unknown"), activeGroupPeerTargets(
            groupDao(group(isPublic = true), members), "g", "me", listOf("unknown"),
        ))
        assertNull(activeGroupPeerTargets(
            groupDao(group(isLeft = true), members), "g", "me", listOf("active"),
        ))
    }

    private fun group(isLeft: Boolean = false, isPublic: Boolean = false) = GroupEntity(
        id = "g", title = "Group", ownerId = "owner", isLeft = isLeft, isPublic = isPublic,
    )

    private fun member(id: String, role: String, banned: Boolean = false) = GroupMemberEntity(
        groupId = "g", nodeId = id, role = role, isBanned = banned,
    )

    private fun groupDao(group: GroupEntity, members: List<GroupMemberEntity>): GroupDao =
        Proxy.newProxyInstance(GroupDao::class.java.classLoader, arrayOf(GroupDao::class.java)) { _, method, args ->
            when (method.name) {
                "getGroupById" -> group.takeIf { it.id == args[0] }
                "getMember" -> members.firstOrNull { it.groupId == args[0] && it.nodeId == args[1] }
                "getMembers" -> members.filter { it.groupId == args[0] }
                else -> error("Unexpected GroupDao call: ${method.name}")
            }
        } as GroupDao
}
