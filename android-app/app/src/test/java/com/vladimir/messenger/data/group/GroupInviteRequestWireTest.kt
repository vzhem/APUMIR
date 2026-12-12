package com.vladimir.messenger.data.group

import com.vladimir.messenger.util.GroupInviteRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupInviteRequestWireTest {
    @Test
    fun roundTripsMultipleGroupAndChannelInvitesWithoutPlainTextNamesInEnvelope() {
        val groupLink = GroupInviteLinks.build("Abcdef23456789XY", "group-1", "pk_owner")
        val channelLink = GroupInviteLinks.build("Abcdef23456789XZ", "channel-1", "pk_owner", isChannel = true)
        val request = GroupInviteRequestWire.build(
            listOf(
                GroupInviteRef("Private group", groupLink, false),
                GroupInviteRef("Announcements", channelLink, true),
            ),
            requestId = "request-1",
        )!!

        assertTrue(request.startsWith(GroupInviteRequestWire.PREFIX))
        assertFalse(request.contains("Private group"))
        val parsed = GroupInviteRequestWire.parse(request)!!
        assertEquals("request-1", parsed.requestId)
        assertEquals(2, parsed.invites.size)
        assertEquals("Private group", parsed.invites[0].title)
        assertFalse(parsed.invites[0].isChannel)
        assertTrue(parsed.invites[1].isChannel)
        assertEquals(channelLink, parsed.invites[1].link)
    }

    @Test
    fun acceptsShortHttpsLinksForCommunityInvites() {
        val link = com.vladimir.messenger.data.link.ShortLinks.build("Abcdef234567")
        val envelope = GroupInviteRequestWire.build(listOf(GroupInviteRef("Updates", link, true)))!!
        assertEquals(link, GroupInviteRequestWire.parse(envelope)?.invites?.single()?.link)
    }

    @Test
    fun rejectsMalformedAndUnroutableEntries() {
        assertNull(GroupInviteRequestWire.parse(GroupInviteRequestWire.PREFIX + "bad"))
        assertNull(GroupInviteRequestWire.build(listOf(GroupInviteRef("Not a link", "hello", false))))
    }
}
