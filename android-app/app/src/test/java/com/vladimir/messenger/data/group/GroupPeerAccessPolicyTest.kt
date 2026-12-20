package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupPeerAccessPolicyTest {
    @Test
    fun knownPeersNeedCurrentActiveMembershipAndLocalCopyMustBeActive() {
        val group = GroupEntity("g", "Group", ownerId = "owner")
        assertTrue(GroupPeerAccessPolicy.localActive(group, "me", member("me", GroupRole.MEMBER)))
        assertFalse(GroupPeerAccessPolicy.localActive(group, "me", member("me", GroupRole.MEMBER, banned = true)))
        assertFalse(GroupPeerAccessPolicy.localActive(group, "me", member("me", "FUTURE_ROLE")))
        assertFalse(GroupPeerAccessPolicy.localActive(group.copy(isLeft = true), "me", member("me", GroupRole.MEMBER)))

        assertTrue(GroupPeerAccessPolicy.peerAllowed(group, "admin", member("admin", GroupRole.ADMIN)))
        assertFalse(GroupPeerAccessPolicy.peerAllowed(group, "stale", member("stale", GroupRole.OWNER)))
        assertFalse(GroupPeerAccessPolicy.peerAllowed(group, "banned", member("banned", GroupRole.MEMBER, banned = true)))
        assertTrue(GroupPeerAccessPolicy.localActive(group, "owner", null))
        assertTrue(GroupPeerAccessPolicy.peerAllowed(group, "owner", null))
        assertFalse(GroupPeerAccessPolicy.peerAllowed(group, "unknown", null))
        assertFalse(GroupPeerAccessPolicy.peerAllowed(group, "", null))
        assertFalse(GroupPeerAccessPolicy.peerAllowed(group.copy(isLeft = true), "owner", null))
    }

    @Test
    fun publicIncompleteRosterAllowsUnknownPeerButNeverKnownInactivePeer() {
        val group = GroupEntity("g", "Public", ownerId = "owner", isPublic = true)
        assertTrue(GroupPeerAccessPolicy.peerAllowed(group, "unknown", null))
        assertFalse(GroupPeerAccessPolicy.peerAllowed(group, "unknown", member("unknown", "FUTURE_ROLE")))
    }

    private fun member(id: String, role: String, banned: Boolean = false) = GroupMemberEntity(
        groupId = "g", nodeId = id, role = role, isBanned = banned,
    )
}
