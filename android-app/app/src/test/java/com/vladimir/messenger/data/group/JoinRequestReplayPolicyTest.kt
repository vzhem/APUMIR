package com.vladimir.messenger.data.group

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JoinRequestReplayPolicyTest {
    @Test
    fun `fresh request after prior approval is not suppressed by stale member row`() {
        assertFalse(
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
}
