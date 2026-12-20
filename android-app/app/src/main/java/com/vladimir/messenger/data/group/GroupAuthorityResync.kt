package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.entity.GroupMemberEntity

/** Deliver the current owner's authority snapshot to one resync recipient only. */
internal suspend fun publishGroupAuthorityResync(
    groupId: String,
    groupOwnerId: String,
    members: List<GroupMemberEntity>,
    currentNodeId: String,
    recipient: String,
    deliver: suspend (groupId: String, envelope: String, recipient: String) -> Unit,
) {
    publishGroupAuthorityRoster(
        groupId = groupId,
        members = members,
        owner = groupOwnerId == currentNodeId,
        currentNodeId = currentNodeId,
        newcomer = recipient,
        adminsChanged = false,
        changedId = null,
        broadcast = { _, _ -> Unit },
        deliver = deliver,
    )
}
