package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.avatavideo.AvatarVideoWire
import com.vladimir.messenger.data.security.DeviceProfileAnchor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression coverage for APUGRP1 sub-protocols dispatched before normal group parsing. */
class GroupRouterAuthenticationTest {
    @Test
    fun groupPacketsRequireVerifiedIdentityOrAuthenticatedMirrorSource() {
        assertFalse(hasVerifiedGroupSenderIdentity(senderAuthenticated = false))
        assertTrue(hasVerifiedGroupSenderIdentity(senderAuthenticated = true))
        assertTrue(hasVerifiedGroupSenderIdentity(senderAuthenticated = false, pairedMirrorSourceAuthenticated = true))
    }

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

    @Test
    fun deviceProfileTofuBindRequiresTransportIdentityButReplacementUsesPinnedAnchorProof() {
        val owner = "pk_0123456789abcdef0123456789abcdef"
        val oldOwner = "pk_fedcba9876543210fedcba9876543210"
        val bind = DeviceProfileAnchor.Wire.createBind(owner, "a1b2c3d4e5f60718", 1_762_000_000_000L)!!
        val replace = DeviceProfileAnchor.Wire.createReplace(
            oldOwnerId = oldOwner,
            newOwnerId = owner,
            nickname = "owner",
            displayName = "Owner",
            androidId = "a1b2c3d4e5f60718",
            timestampMs = 1_762_000_001_000L,
        )!!

        assertTrue(DeviceProfileAnchor.Wire.parseVerified(bind) is DeviceProfileAnchor.Wire.Packet.Bind)
        assertTrue(DeviceProfileAnchor.Wire.parseVerified(replace) is DeviceProfileAnchor.Wire.Packet.Replace)
        assertFalse(shouldApplyEarlyDeviceProfileControl(bind, senderAuthenticated = false))
        assertTrue(shouldApplyEarlyDeviceProfileControl(bind, senderAuthenticated = true))
        assertTrue(shouldApplyEarlyDeviceProfileControl(bind, senderAuthenticated = false, pairedMirrorSourceAuthenticated = true))
        assertTrue(shouldApplyEarlyDeviceProfileControl(replace, senderAuthenticated = false))
    }
}
