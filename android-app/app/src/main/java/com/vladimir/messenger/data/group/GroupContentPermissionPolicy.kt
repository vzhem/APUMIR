package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.gif.GifLibrary
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import com.vladimir.messenger.util.GroupFileMarker
import com.vladimir.messenger.util.InlineImage
import com.vladimir.messenger.util.SosMessage

/** Member permission checks for group message content on both send and ingress. */
internal object GroupContentPermissionPolicy {
    /** True for an inline-image head, legacy inline image, or an actual photo part. */
    fun hasPhotoContent(content: String): Boolean =
        InlineImage.photoCount(content) > 0 || InlineImage.extractB64(content) != null ||
            (InlineImage.parsePart(content)?.photo ?: 0) > 0

    fun sosModeMatches(content: String, sos: Boolean): Boolean = SosMessage.isSos(content) == sos

    fun sosAllowed(group: GroupEntity, actorId: String, actor: GroupMemberEntity?): Boolean =
        !group.isChannel && group.sosEnabled && GroupSos.canPress(
            group.ownerId, actorId, actor?.role, group.sosPressRole, actor?.isBanned == true,
        )

    fun canSend(group: GroupEntity, actorId: String, actor: GroupMemberEntity?, content: String): Boolean {
        if (SosMessage.isSos(content)) return false
        val groupMask = if (group.memberPermissions == 0L) GroupPermissions.Member.DEFAULT else group.memberPermissions
        val mask = GroupPermissions.effectiveMemberPermissions(actor?.permissions ?: 0L, groupMask)
        return allowsIncoming(group, actorId, actor, actorId, actor, mask, content, isCommentRelay = false)
    }

    /** Validate both the authenticated relay and the claimed author against the current roster. */
    fun allowsIncoming(
        group: GroupEntity,
        senderId: String,
        sender: GroupMemberEntity?,
        authorId: String,
        author: GroupMemberEntity?,
        memberMask: Long,
        content: String,
        isCommentRelay: Boolean,
    ): Boolean {
        if (!GroupPeerAccessPolicy.peerAllowed(group, senderId, sender)) return false
        val trustedCommentRelay = isCommentRelay && GroupAuthority.isActiveOwnerOrAdmin(
            group.ownerId, senderId, sender?.role, sender?.isBanned == true,
        )
        if (!GroupAuthority.isActiveParticipant(group.ownerId, authorId, author?.role, author?.isBanned == true) &&
            !(author == null && authorId != group.ownerId && trustedCommentRelay)
        ) return false

        val isSos = SosMessage.isSos(content)
        if (isSos && !sosAllowed(group, authorId, author)) return false
        val isAdmin = GroupAuthority.isActiveOwnerOrAdmin(
            group.ownerId, authorId, author?.role, author?.isBanned == true,
        ) || (author == null && trustedCommentRelay)
        return denial(
            memberMask = memberMask,
            isAdmin = isAdmin,
            isSos = isSos,
            hasPhotoAttachments = hasPhotoContent(content),
            fileCard = GroupFileMarker.line(content),
            body = content,
        ) == null
    }

    fun denial(
        memberMask: Long,
        isAdmin: Boolean,
        isSos: Boolean,
        hasPhotoAttachments: Boolean,
        fileCard: String?,
        body: String,
    ): String? {
        val fileInfo = fileCard?.let(GroupFileMarker::parse)
        val hasMedia = hasPhotoAttachments || fileInfo != null
        val hasStickerOrGif = GifLibrary.isGifRef(body) ||
            fileInfo?.let(GroupFileMarker::isAnimatedImage) == true
        if (!isSos && !isAdmin && !GroupPermissions.has(memberMask, GroupPermissions.Member.SEND_MESSAGES)) {
            return "Отправка сообщений в этой группе запрещена"
        }
        if (!isAdmin && hasMedia && !GroupPermissions.has(memberMask, GroupPermissions.Member.SEND_MEDIA)) {
            return "Отправка медиа в этой группе запрещена"
        }
        if (!isAdmin && hasStickerOrGif && !GroupPermissions.has(memberMask, GroupPermissions.Member.SEND_STICKERS)) {
            return "Стикеры и GIF в этой группе запрещены"
        }
        return null
    }
}
