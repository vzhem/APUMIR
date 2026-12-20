package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity

/** Current peer membership checks for flows with intentionally incomplete public rosters. */
internal object GroupPeerAccessPolicy {
    fun localActive(group: GroupEntity, localId: String, member: GroupMemberEntity?): Boolean =
        !group.isLeft && !localId.isBlank() && member?.isBanned != true &&
            (localId == group.ownerId || (member != null && GroupAuthority.isActiveParticipant(
                group.ownerId, localId, member.role, member.isBanned,
            )))

    fun peerAllowed(group: GroupEntity, peerId: String, member: GroupMemberEntity?): Boolean {
        if (group.isLeft || peerId.isBlank() || member?.isBanned == true) return false
        if (peerId == group.ownerId) return true
        return if (member == null) group.isPublic else GroupAuthority.isActiveParticipant(
            group.ownerId, peerId, member.role, member.isBanned,
        )
    }
}
