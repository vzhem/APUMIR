package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupJoinRequestEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupAdmissionRetryTest {
    private val group = GroupEntity("g", "Group", ownerId = "owner")
    private val request = GroupJoinRequestEntity("g", "member", requestedAtMs = 10L, status = "APPROVED")
    private val member = GroupMemberEntity("g", "member", role = GroupRole.MEMBER)

    @Test fun retryRequiresExactNonlegacyRequestAndActiveMembership() {
        assertTrue(isApprovedRetry(group, request, member, "member", 10L))
        assertFalse(isApprovedRetry(group, request, member, "member", 11L))
        assertFalse(isApprovedRetry(group, request.copy(requestedAtMs = 0), member, "member", 0L))
        assertFalse(isApprovedRetry(group, request.copy(status = "PENDING"), member, "member", 10L))
        assertFalse(isApprovedRetry(group, request, member.copy(isBanned = true), "member", 10L))
        assertFalse(isApprovedRetry(group.copy(isLeft = true), request, member, "member", 10L))
        assertFalse(isApprovedRetry(group, request, null, "member", 10L))
        assertFalse(isApprovedRetry(group, request, member, "other", 10L))
    }

    @Test fun retriesAreThrottledAndClockRollbackDoesNotBlockThemForever() {
        var now = 100L
        val gate = GroupAdmissionRetry({ now }, gapMs = 60L)
        assertTrue(gate.shouldSend(group, request, member, "member", 10L))
        assertFalse(gate.shouldSend(group, request, member, "member", 10L))
        now = 159L
        assertFalse(gate.shouldSend(group, request, member, "member", 10L))
        now = 160L
        assertTrue(gate.shouldSend(group, request, member, "member", 10L))
        now = 5L
        assertTrue(gate.shouldSend(group, request, member, "member", 10L))
    }
}
