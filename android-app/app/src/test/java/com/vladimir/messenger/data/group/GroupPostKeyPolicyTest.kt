package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupPostKeyPolicyTest {
    @Test
    fun responderAndRecipientMustHaveCurrentAuthority() {
        val group = GroupEntity("g", "Group", ownerId = "owner", isPublic = true)
        assertTrue(GroupPostKeyPolicy.mayRespond(
            group, "admin", member("admin", GroupRole.ADMIN), "newcomer", null,
        ))
        assertTrue(GroupPostKeyPolicy.mayRespond(
            group, "owner", null, "member", member("member", GroupRole.MEMBER),
        ))
        assertFalse(GroupPostKeyPolicy.mayRespond(
            group, "stale-admin", member("stale-admin", GroupRole.OWNER), "member", member("member", GroupRole.MEMBER),
        ))
        assertFalse(GroupPostKeyPolicy.mayRespond(
            group, "admin", member("admin", GroupRole.ADMIN, banned = true), "member", member("member", GroupRole.MEMBER),
        ))
        assertFalse(GroupPostKeyPolicy.mayRespond(
            group, "admin", member("admin", GroupRole.ADMIN), "banned", member("banned", GroupRole.MEMBER, banned = true),
        ))
        assertFalse(GroupPostKeyPolicy.mayRespond(
            group.copy(isLeft = true), "owner", null, "member", member("member", GroupRole.MEMBER),
        ))
        assertFalse(GroupPostKeyPolicy.mayRespond(
            group.copy(isPublic = false), "owner", null, "unknown", null,
        ))
    }

    @Test
    fun adminKeyListExcludesBannedFutureAndStaleOwnerRoles() {
        val members = listOf(
            member("owner", GroupRole.OWNER),
            member("admin", GroupRole.ADMIN),
            member("me", GroupRole.ADMIN),
            member("stale-owner", GroupRole.OWNER),
            member("banned", GroupRole.ADMIN, banned = true),
            member("future", "FUTURE_ROLE"),
        )
        assertEquals(listOf("admin"), GroupPostKeyPolicy.activeAdminIds("owner", "me", members))
    }

    private fun member(id: String, role: String, banned: Boolean = false) = GroupMemberEntity(
        groupId = "g", nodeId = id, role = role, isBanned = banned,
    )
}
