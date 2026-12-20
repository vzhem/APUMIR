package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupFileMembershipGateTest {
    @Test
    fun publicFallbackNeverTurnsARecordedBanIntoAnUnknownPeer() = runBlocking {
        val group = GroupEntity("g", "Public", ownerId = "owner", isPublic = true)
        val members = listOf(
            member("me", GroupRole.MEMBER),
            member("active", GroupRole.ADMIN),
            member("banned", GroupRole.MEMBER, banned = true),
            member("stale-owner", GroupRole.OWNER),
        )
        val gate = GroupFileMembershipGate(dao(group, members))

        assertEquals(listOf("active", "newcomer"), gate.activePeers("g", "me", listOf("active", "banned", "newcomer")))
        assertFalse(gate.canUse("g", "me", "banned"))
        assertTrue(gate.canUse("g", "me", "newcomer"))
        assertFalse(gate.canUse("g", "me", "stale-owner"))
    }

    private fun member(id: String, role: String, banned: Boolean = false) = GroupMemberEntity(
        groupId = "g", nodeId = id, role = role, isBanned = banned,
    )

    private fun dao(group: GroupEntity, members: List<GroupMemberEntity>): GroupDao =
        Proxy.newProxyInstance(GroupDao::class.java.classLoader, arrayOf(GroupDao::class.java)) { _, method, args ->
            when (method.name) {
                "getGroupById" -> group.takeIf { it.id == args[0] }
                "getMember" -> members.firstOrNull { it.groupId == args[0] && it.nodeId == args[1] }
                else -> error("Unexpected GroupDao call: ${method.name}")
            }
        } as GroupDao
}
