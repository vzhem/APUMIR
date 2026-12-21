package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupInviteEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GroupPrimaryInviteTest {
    private var group: GroupEntity? = GroupEntity(id = "g", title = "Group", ownerId = "owner", inviteSlug = "Abcdefghijkmnopq")
    private var member: GroupMemberEntity? = GroupMemberEntity("g", "owner", role = GroupRole.OWNER)
    private var invite: GroupInviteEntity? = GroupInviteEntity(slug = "Abcdefghijkmnopq", groupId = "g", requestApproval = true)
    private var now = 100L
    private val dao = Proxy.newProxyInstance(GroupDao::class.java.classLoader, arrayOf(GroupDao::class.java)) { _, method, args ->
        when (method.name) {
            "getGroupById" -> group?.takeIf { it.id == args[0] }
            "getMember" -> member?.takeIf { it.groupId == args[0] && it.nodeId == args[1] }
            "getInviteBySlug" -> invite?.takeIf { it.slug == args[0] }
            else -> error("Unexpected DAO call: ${method.name}")
        }
    } as GroupDao

    private suspend fun link(): Pair<String, String>? = primaryInviteForSharing(dao, "g", "owner", { now }) { it }

    @Test fun onlyKnownActivePrimaryIsSharedAndItsActualApprovalModeIsEncoded() = runTest {
        val result = link()
        assertNotNull(result)
        assertEquals("Group", result!!.first)
        assertEquals(true, GroupInviteLinks.parseTarget(result.second)!!.needsApproval)
        invite = null
        assertNull(link())
        invite = GroupInviteEntity(slug = "Abcdefghijkmnopq", groupId = "different")
        assertNull(link())
        invite = GroupInviteEntity(slug = "Abcdefghijkmnopq", groupId = "g", revoked = true)
        assertNull(link())
        invite = GroupInviteEntity(slug = "Abcdefghijkmnopq", groupId = "g", expiresAtMs = now)
        assertNull(link())
        invite = GroupInviteEntity(slug = "Abcdefghijkmnopq", groupId = "g", maxUses = 1, useCount = 1)
        assertNull(link())
        invite = GroupInviteEntity(slug = "Abcdefghijkmnopq", groupId = "g")
        member = member!!.copy(isBanned = true)
        assertNull(link())
        member = member!!.copy(isBanned = false)
        group = group!!.copy(isLeft = true)
        assertNull(link())
    }

    @Test fun ordinaryMemberRequiresGroupInvitePermission() = runTest {
        member = GroupMemberEntity("g", "member", role = GroupRole.MEMBER)
        group = group!!.copy(memberPermissions = GroupPermissions.GROUP_MEMBER_EXPLICIT_ZERO_FLAG)
        assertNull(primaryInviteForSharing(dao, "g", "member", { now }) { it })
        group = group!!.copy(memberPermissions = GroupPermissions.Member.ADD_MEMBERS)
        assertNotNull(primaryInviteForSharing(dao, "g", "member", { now }) { it })
    }

    @Test fun postLinksPreserveApprovalAndRequireChannel() = runTest {
        assertNull(primaryInviteForSharing(dao, "g", "owner", { now }, postTopicId = "post") { it })
        group = group!!.copy(isChannel = true)
        val link = primaryInviteForSharing(dao, "g", "owner", { now }, postTopicId = "post") { it }
        val parsed = GroupInviteLinks.parseTarget(link!!.second)!!
        assertEquals("post", parsed.postTopicId)
        assertEquals(true, parsed.needsApproval)
        assertEquals(true, parsed.isChannel)
    }

    @Test fun changingLinkOrPermissionsWhileShorteningSuppressesResult() = runTest {
        val started = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val task = async {
            primaryInviteForSharing(dao, "g", "owner", { now }) { value ->
                started.complete(Unit)
                proceed.await()
                value
            }
        }
        started.await()
        invite = invite!!.copy(revoked = true)
        proceed.complete(Unit)
        assertNull(task.await())
    }
}
