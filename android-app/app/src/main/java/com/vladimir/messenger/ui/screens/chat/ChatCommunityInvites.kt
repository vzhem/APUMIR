package com.vladimir.messenger.ui.screens.chat

import com.vladimir.messenger.data.group.GroupInviteLinks
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.util.InviteText

internal const val MAX_CHAT_COMMUNITY_INVITES = 10

internal fun toggleCommunitySelection(selected: List<String>, id: String): List<String> = when {
    id in selected -> selected - id
    selected.size < MAX_CHAT_COMMUNITY_INVITES -> selected + id
    else -> selected
}

/** Fail closed: do not silently send a subset if a selected group is no longer invitable. */
internal fun communityInviteText(ids: List<String>, groups: List<GroupEntity>): String? {
    if (ids.isEmpty() || ids.size > MAX_CHAT_COMMUNITY_INVITES || ids.distinct().size != ids.size) return null
    val byId = groups.associateBy { it.id }
    val communities = ids.map { id ->
        val group = byId[id] ?: return null
        if (group.isLeft || group.id.isBlank() || group.ownerId.isBlank() || !GroupInviteLinks.isValidSlug(group.inviteSlug)) return null
        // Existing web-link fallback carries the same group and approval data,
        // without contacting the URL-shortening service during an active chat.
        val title = group.title.replace('\n', ' ').replace('\r', ' ').replace('«', ' ').replace('»', ' ')
            .trim().take(128).ifBlank { "APU" }
        val link = GroupInviteLinks.buildWebLink(
            slug = group.inviteSlug, groupId = group.id, ownerId = group.ownerId,
            isChannel = group.isChannel, requestApproval = !group.isPublic, title = title,
        )
        val target = GroupInviteLinks.parseTarget(link) ?: return null
        if (!target.isRoutable || target.groupId != group.id || target.ownerId != group.ownerId ||
            target.isChannel != group.isChannel || target.needsApproval != !group.isPublic) return null
        InviteText.Community(title, link, group.isChannel)
    }
    return InviteText.communities(communities)
}
