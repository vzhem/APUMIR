package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupInviteEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity

/** A locally known active primary link, not proof that the owner currently accepts it. */
internal suspend fun primaryInviteForSharing(
    dao: GroupDao,
    groupId: String,
    actorId: String,
    clock: () -> Long,
    postTopicId: String? = null,
    shareLink: suspend (String) -> String,
): Pair<String, String>? {
    suspend fun snapshot(): Triple<GroupEntity, GroupInviteEntity, GroupMemberEntity>? {
        val group = dao.getGroupById(groupId)?.takeUnless { it.isLeft } ?: return null
        if (group.inviteSlug.isBlank() || (postTopicId != null && !group.isChannel)) return null
        val member = dao.getMember(groupId, actorId) ?: return null
        if (!GroupAuthority.canInvite(group.ownerId, actorId, member.role, member.permissions,
                GroupPermissions.decodedGroupMemberMask(group.memberPermissions), member.isBanned)) return null
        val invite = dao.getInviteBySlug(group.inviteSlug) ?: return null
        if (invite.groupId != groupId || invite.revoked ||
            (invite.expiresAtMs != null && invite.expiresAtMs <= clock()) ||
            (invite.maxUses != 0 && invite.useCount >= invite.maxUses)) return null
        return Triple(group, invite, member)
    }
    val (group, invite, member) = snapshot() ?: return null
    val link = shareLink(GroupInviteLinks.build(
        slug = invite.slug, groupId = group.id, ownerId = group.ownerId,
        isChannel = group.isChannel, requestApproval = invite.requestApproval,
        postTopicId = postTopicId, title = group.title,
    ))
    // Shortening may suspend; do not return a link after the local state has changed.
    if (snapshot() != Triple(group, invite, member)) return null
    return group.title to link
}
