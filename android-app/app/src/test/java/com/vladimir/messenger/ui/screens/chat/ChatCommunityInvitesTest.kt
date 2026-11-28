package com.vladimir.messenger.ui.screens.chat

import com.vladimir.messenger.data.group.GroupInviteLinks
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.util.GroupInviteCardSender
import org.junit.Assert.*
import org.junit.Test

class ChatCommunityInvitesTest {
    private fun group(i: Int) = GroupEntity(id = "group$i", title = "Community $i", ownerId = "pk_owner", inviteSlug = "ABCDEFGH", isChannel = i % 2 == 0, isPublic = i % 3 == 0)

    @Test fun selectionIsBoundedAndCanBeChanged() {
        var selection = emptyList<String>()
        repeat(10) { selection = toggleCommunitySelection(selection, "$it") }
        assertEquals(10, selection.size)
        assertEquals(selection, toggleCommunitySelection(selection, "11"))
        selection = toggleCommunitySelection(selection, "0")
        assertEquals(10, toggleCommunitySelection(selection, "11").size)
    }

    @Test fun tenInvitesRoundTripAsCards() {
        val groups = (1..10).map(::group)
        val text = communityInviteText(groups.map { it.id }, groups)!!
        val card = GroupInviteCardSender.parseMultiCard(text)!!
        assertEquals(10, card.items.size)
        card.items.zip(groups).forEach { (item, group) ->
            val target = GroupInviteLinks.parseTarget(item.link)!!
            assertEquals(group.id, target.groupId)
            assertEquals(group.ownerId, target.ownerId)
            assertEquals(group.isChannel, item.isChannel)
            assertEquals(!group.isPublic, target.needsApproval)
        }
        assertNotNull(GroupInviteCardSender.parseCard(communityInviteText(listOf(groups[0].id), groups)!!))
    }

    @Test fun invalidOrStaleSelectionNeverSendsPartialText() {
        val groups = (1..11).map(::group)
        assertNull(communityInviteText(emptyList(), groups))
        assertNull(communityInviteText(groups.map { it.id }, groups))
        assertNull(communityInviteText(listOf(groups[0].id, groups[0].id), groups))
        assertNull(communityInviteText(listOf(groups[0].id, "missing"), groups))
        assertNull(communityInviteText(listOf(groups[0].id), listOf(groups[0].copy(isLeft = true))))
        assertNull(communityInviteText(listOf(groups[0].id), listOf(groups[0].copy(inviteSlug = "bad"))))
    }
}
