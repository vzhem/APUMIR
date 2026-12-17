package com.vladimir.messenger.data.group

import java.util.Base64
import com.vladimir.messenger.util.GroupInviteRef
import java.util.UUID

/** One-to-one, hidden control envelope for community invitations inside APU. */
object GroupInviteRequestWire {
    const val PREFIX = "APUGRINV1|"
    const val MAX_ITEMS = 12
    const val MAX_BYTES = 12 * 1024
    private const val VERSION = "1"

    data class Invite(val title: String, val link: String, val isChannel: Boolean)
    data class Request(val requestId: String, val invites: List<Invite>)

    fun build(invites: List<GroupInviteRef>, requestId: String = UUID.randomUUID().toString()): String? {
        if (requestId.length !in 1..64 || invites.isEmpty() || invites.size > MAX_ITEMS) return null
        val safe = invites.map { item ->
            val target = GroupInviteLinks.parseTarget(item.link)
            if (target?.isRoutable != true && !isValidShortLink(item.link)) return null
            if (target != null && target.isChannel != item.isChannel) return null
            Invite(item.title.trim().take(120), item.link, item.isChannel)
        }
        val cells = ArrayList<String>(4 + safe.size * 3)
        cells += VERSION
        cells += requestId
        cells += safe.size.toString()
        safe.forEach { invite ->
            cells += encode(invite.title)
            cells += if (invite.isChannel) "1" else "0"
            cells += encode(invite.link)
        }
        return (PREFIX + cells.joinToString("|")).takeIf { it.toByteArray(Charsets.UTF_8).size <= MAX_BYTES }
    }

    fun isPacket(value: String?): Boolean = value?.startsWith(PREFIX) == true

    fun parse(value: String?): Request? {
        if (value == null || value.toByteArray(Charsets.UTF_8).size > MAX_BYTES || !value.startsWith(PREFIX)) return null
        val parts = value.removePrefix(PREFIX).split('|')
        if (parts.size < 6 || parts[0] != VERSION) return null
        val requestId = parts[1]
        if (requestId.length !in 1..64 || requestId.any { it.isWhitespace() || it == '|' }) return null
        val count = parts[2].toIntOrNull()?.takeIf { it in 1..MAX_ITEMS } ?: return null
        if (parts.size != 3 + count * 3) return null
        val invites = ArrayList<Invite>(count)
        for (index in 0 until count) {
            val offset = 3 + index * 3
            val title = decode(parts[offset])?.take(120) ?: return null
            val isChannel = when (parts[offset + 1]) { "0" -> false; "1" -> true; else -> return null }
            val link = decode(parts[offset + 2]) ?: return null
            val target = GroupInviteLinks.parseTarget(link)
            if (target?.isRoutable != true && !isValidShortLink(link)) return null
            if (target != null && target.isChannel != isChannel) return null
            invites += Invite(title, link, isChannel)
        }
        return Request(requestId, invites.distinctBy { GroupInviteLinks.parseTarget(it.link)?.groupId ?: it.link })
            .takeIf { it.invites.isNotEmpty() }
    }

    private fun isValidShortLink(link: String): Boolean {
        val code = com.vladimir.messenger.data.link.ShortLinks.codeOf(link) ?: return false
        return link == com.vladimir.messenger.data.link.ShortLinks.build(code)
    }

    private fun encode(text: String): String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(text.toByteArray(Charsets.UTF_8))

    private fun decode(text: String): String? = try {
        String(Base64.getUrlDecoder().decode(text), Charsets.UTF_8)
    } catch (_: IllegalArgumentException) {
        null
    }
}
