package com.vladimir.messenger.data.group

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JoinRequestReplayPolicyTest {
    @Test
    fun `fresh request cannot remove an existing member after prior approval`() {
        assertTrue(
            JoinRequestReplayPolicy.shouldIgnore(
                status = "APPROVED",
                requestedAtMs = 2_000L,
                decidedAtMs = 1_000L,
                isAlreadyMember = true,
            )
        )
    }

    @Test
    fun `delayed retry from before approval remains suppressed`() {
        assertTrue(
            JoinRequestReplayPolicy.shouldIgnore(
                status = "APPROVED",
                requestedAtMs = 900L,
                decidedAtMs = 1_000L,
                isAlreadyMember = true,
            )
        )
    }

    @Test
    fun `timestamp-free legacy retry from an existing member remains suppressed`() {
        assertTrue(
            JoinRequestReplayPolicy.shouldIgnore(
                status = "APPROVED",
                requestedAtMs = 0L,
                decidedAtMs = 1_000L,
                isAlreadyMember = true,
            )
        )
    }

    @Test
    fun `fresh request from someone not in roster is allowed`() {
        assertFalse(
            JoinRequestReplayPolicy.shouldIgnore(
                status = "APPROVED",
                requestedAtMs = 2_000L,
                decidedAtMs = 1_000L,
                isAlreadyMember = false,
            )
        )
    }

    @Test
    fun `existing member is ignored even without an existing request or with pending status`() {
        for (status in listOf(null, "PENDING", "REJECTED", "APPROVED")) {
            assertTrue(JoinRequestReplayPolicy.shouldIgnore(status, 2_000L, 1_000L, true))
        }
    }

    @Test
    fun `new request without member or prior request is accepted`() {
        assertFalse(JoinRequestReplayPolicy.shouldIgnore(null, 2_000L, null, false))
    }

}
