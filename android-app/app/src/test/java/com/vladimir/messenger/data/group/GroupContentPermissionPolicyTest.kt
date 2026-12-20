package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.gif.GifLibrary
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import com.vladimir.messenger.util.GroupFileMarker
import com.vladimir.messenger.util.InlineImage
import com.vladimir.messenger.util.SosMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupContentPermissionPolicyTest {
    @Test
    fun mediaAndStickerPermissionsAreCheckedAtTheRepositoryBoundary() {
        val textOnly = GroupPermissions.Member.SEND_MESSAGES
        assertNull(GroupContentPermissionPolicy.denial(textOnly, false, false, false, null, "hello"))
        assertEquals(
            "Отправка медиа в этой группе запрещена",
            GroupContentPermissionPolicy.denial(textOnly, false, false, true, null, ""),
        )
        val sticker = GroupFileMarker.build(
            GroupFileMarker.Info("a".repeat(64), 1, "image/webp", "Стикер.webp"),
        )
        assertEquals(
            "Стикеры и GIF в этой группе запрещены",
            GroupContentPermissionPolicy.denial(
                textOnly or GroupPermissions.Member.SEND_MEDIA, false, false, false, sticker, "",
            ),
        )
        assertEquals(
            "Стикеры и GIF в этой группе запрещены",
            GroupContentPermissionPolicy.denial(textOnly, false, false, false, null, GifLibrary.refContent("b".repeat(64))),
        )
    }

    @Test
    fun adminAndSosExemptionsDoNotBypassMediaRights() {
        assertNull(GroupContentPermissionPolicy.denial(0L, true, false, true, null, ""))
        assertNull(GroupContentPermissionPolicy.denial(0L, false, true, false, null, "SOS"))
        assertEquals(
            "Отправка медиа в этой группе запрещена",
            GroupContentPermissionPolicy.denial(0L, false, true, true, null, "SOS"),
        )
    }

    @Test
    fun incomingHeadsAndPhotoPartsRequireSendMedia() {
        val group = GroupEntity("g", "Group", ownerId = "owner")
        val author = member("me", GroupRole.MEMBER)
        val textAndMedia = GroupPermissions.Member.SEND_MESSAGES or GroupPermissions.Member.SEND_MEDIA
        val photoHead = InlineImage.withPhotoCount("Photo", 1)
        val photoPart = InlineImage.buildPart(1, 1, 1, "YWJj")

        assertTrue(incoming(group, "me", author, textAndMedia, photoHead))
        assertTrue(incoming(group, "me", author, textAndMedia, photoPart))
        assertFalse(incoming(group, "me", author, GroupPermissions.Member.SEND_MESSAGES, photoHead))
        assertFalse(incoming(group, "me", author, GroupPermissions.Member.SEND_MESSAGES, photoPart))
    }

    @Test
    fun incomingAnimatedFilesNeedStickerPermissionAndSosUsesConfiguredRole() {
        val group = GroupEntity("g", "Group", ownerId = "owner", sosPressRole = GroupSos.PRESS_ADMINS)
        val member = member("me", GroupRole.MEMBER)
        val admin = member("admin", GroupRole.ADMIN)
        val textAndMedia = GroupPermissions.Member.SEND_MESSAGES or GroupPermissions.Member.SEND_MEDIA
        val sticker = GroupFileMarker.build(
            GroupFileMarker.Info("c".repeat(64), 1, "image/webp", "sticker.webp"),
        )

        assertFalse(incoming(group, "me", member, textAndMedia, sticker))
        assertTrue(incoming(group, "me", member, textAndMedia or GroupPermissions.Member.SEND_STICKERS, sticker))
        assertFalse(incoming(group, "me", member, 0L, SosMessage.wrap("Help")))
        assertTrue(incoming(group, "admin", admin, 0L, SosMessage.wrap("Help")))
        assertFalse(incoming(group.copy(isChannel = true), "admin", admin, 0L, SosMessage.wrap("Help")))
        assertFalse(incoming(group.copy(sosEnabled = false), "admin", admin, 0L, SosMessage.wrap("Help")))
    }

    @Test
    fun editingCannotRestoreRevokedMediaRightsOrForgeSosMarkers() {
        val group = GroupEntity(
            "g", "Group", ownerId = "owner", memberPermissions = GroupPermissions.Member.SEND_MESSAGES,
        )
        val author = member("me", GroupRole.MEMBER)
        val photo = InlineImage.withPhotoCount("Photo", 1)

        assertTrue(GroupContentPermissionPolicy.canSend(group, "me", author, "Edited text"))
        assertFalse(GroupContentPermissionPolicy.canSend(group, "me", author, photo))
        assertFalse(GroupContentPermissionPolicy.canSend(group, "me", author, SosMessage.wrap("Help")))
    }

    @Test
    fun unknownClaimedCommentAuthorRequiresAnActiveAdminRelay() {
        val group = GroupEntity("g", "Group", ownerId = "owner")
        val admin = member("admin", GroupRole.ADMIN)

        assertTrue(GroupContentPermissionPolicy.allowsIncoming(
            group, "admin", admin, "not-in-roster", null, 0L, "Comment", isCommentRelay = true,
        ))
        assertFalse(GroupContentPermissionPolicy.allowsIncoming(
            group, "admin", admin, "not-in-roster", null, 0L, "Comment", isCommentRelay = false,
        ))
        assertFalse(GroupContentPermissionPolicy.allowsIncoming(
            group, "admin", member("admin", GroupRole.MEMBER), "not-in-roster", null, 0L,
            "Comment", isCommentRelay = true,
        ))
        assertFalse(GroupContentPermissionPolicy.allowsIncoming(
            group, "banned", member("banned", GroupRole.MEMBER, banned = true), "banned",
            member("banned", GroupRole.MEMBER, banned = true), GroupPermissions.Member.DEFAULT,
            "Comment", isCommentRelay = false,
        ))
    }

    private fun incoming(
        group: GroupEntity,
        id: String,
        member: GroupMemberEntity,
        mask: Long,
        content: String,
    ): Boolean = GroupContentPermissionPolicy.allowsIncoming(
        group, id, member, id, member, mask, content, isCommentRelay = false,
    )

    private fun member(id: String, role: String, banned: Boolean = false) = GroupMemberEntity(
        groupId = "g", nodeId = id, role = role, isBanned = banned,
    )
}
