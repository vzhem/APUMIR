package com.vladimir.messenger.data.group

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InviteSummaryTest {
    private val invite = InviteSummary(
        slug = "slug", groupId = "group", link = "link", createdAtMs = 1L,
        expiresAtMs = null, maxUses = 0, useCount = 0, revoked = false, requestApproval = false,
    )

    @Test fun inviteAvailabilityRespectsRevocationExpirationAndLimit() {
        assertTrue(invite.isActiveAt(100L))
        assertFalse(invite.copy(revoked = true).isActiveAt(100L))
        assertTrue(invite.copy(expiresAtMs = 101L).isActiveAt(100L))
        assertFalse(invite.copy(expiresAtMs = 100L).isActiveAt(100L))
        assertFalse(invite.copy(expiresAtMs = 99L).isActiveAt(100L))
        assertTrue(invite.copy(maxUses = 2, useCount = 1).isActiveAt(100L))
        assertFalse(invite.copy(maxUses = 2, useCount = 2).isActiveAt(100L))
        assertFalse(invite.copy(maxUses = 2, useCount = 3).isActiveAt(100L))
        assertTrue(invite.copy(maxUses = 0, useCount = 10).isActiveAt(100L))
    }
}
