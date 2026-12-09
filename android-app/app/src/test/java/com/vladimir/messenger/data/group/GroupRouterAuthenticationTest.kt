package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.avatavideo.AvatarVideoWire
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression coverage for APUGRP1 sub-protocols dispatched before normal group parsing. */
class GroupRouterAuthenticationTest {
    @Test
    fun avatarVideoControlIsRecognizedButMustNotBeAppliedWithoutVerifiedSender() {
        val frame = AvatarVideoWire.announce(
            ownerId = "pk_0123456789abcdef0123456789abcdef",
            sha256 = "a".repeat(64),
            bytes = 128,
            circle = false,
            updatedAtMs = 1,
        )

        assertTrue(AvatarVideoWire.isPacket(frame))
        assertFalse(shouldApplyEarlyAvatarVideoControl(senderAuthenticated = false))
        assertTrue(shouldApplyEarlyAvatarVideoControl(senderAuthenticated = true))
        assertTrue(shouldApplyEarlyAvatarVideoControl(senderAuthenticated = false, pairedMirrorSourceAuthenticated = true))
    }
}
