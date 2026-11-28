package com.vladimir.messenger.util

import org.junit.Assert.*
import org.junit.Test

class ProfileQrLinkTest {
    private val shortNode = "pk_" + "1a".repeat(16)
    private val longNode = "pk_" + "2b".repeat(32)

    @Test fun cameraLinkKeepsTheContactForTheApuScanner() {
        for (node in listOf(shortNode, longNode)) {
            val invite = ApuLink.build(node, "friend_7")!!
            val qr = ProfileQrLink.fromInvite(invite)!!
            assertTrue(qr.startsWith("https://"))
            val parsed = InviteLinkParser.parse(OfficialSite.contactFromQr(qr))!!
            assertEquals(node, parsed.nodeId)
            assertEquals("friend_7", parsed.username)
        }
    }

    @Test fun legacyInviteIsConvertedAndMissingIdentityFailsClosed() {
        val legacy = OwnInvite.buildLink(shortNode, "Friend", "friend_7", null)!!
        val restored = InviteLinkParser.parse(OfficialSite.contactFromQr(ProfileQrLink.fromInvite(legacy)))!!
        assertEquals(shortNode, restored.nodeId)
        assertEquals("friend_7", restored.username)
        assertNull(ProfileQrLink.fromInvite(null))
        assertNull(ProfileQrLink.fromInvite(""))
        assertNull(ProfileQrLink.fromInvite("p2p://invite/not-an-id"))
        assertNull(ProfileQrLink.fromInvite("https://example.org"))
    }
}
