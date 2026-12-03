package com.vladimir.messenger.util

/** A camera-openable profile QR must also retain a usable contact for APU's scanner. */
object ProfileQrLink {
    fun fromInvite(invite: String?): String? {
        val parsed = InviteLinkParser.parse(invite) ?: return null
        val contact = ApuLink.build(parsed.nodeId, parsed.username) ?: return null
        val web = OfficialSite.qrLink(null, contact)
        // Fail closed: never silently display a download-only QR as a contact invite.
        if (OfficialSite.contactFromQr(web) != contact) return null
        return web
    }
}
