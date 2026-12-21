package com.vladimir.messenger.data.group

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupPermissionsTest {

    @Test
    fun ownerCanPinWithoutAnyMask() {
        assertTrue(GroupPermissions.canPinMessages(GroupRole.OWNER, 0L))
    }

    @Test
    fun adminCannotPinWithoutExplicitRight() {
        assertFalse(GroupPermissions.canPinMessages(GroupRole.ADMIN, 0L))
        assertFalse(
            "право на бан не должно давать право на закреп",
            GroupPermissions.canPinMessages(GroupRole.ADMIN, GroupPermissions.Admin.BAN_USERS),
        )
    }

    @Test
    fun adminCanPinOnlyWithPinRight() {
        assertTrue(GroupPermissions.canPinMessages(GroupRole.ADMIN, GroupPermissions.Admin.PIN_MESSAGES))
        assertTrue(
            GroupPermissions.canPinMessages(
                GroupRole.ADMIN,
                GroupPermissions.Admin.PIN_MESSAGES or GroupPermissions.Admin.CHANGE_INFO,
            )
        )
    }

    @Test
    fun memberCanNeverPinEvenWithFullMemberMask() {
        assertFalse(GroupPermissions.canPinMessages(GroupRole.MEMBER, GroupPermissions.Member.ALL))
        assertFalse(GroupPermissions.canPinMessages("", GroupPermissions.Member.ALL))
    }

    @Test
    fun defaultAdminMaskExcludesDestructiveRights() {
        val mask = GroupPermissions.Admin.DEFAULT
        assertTrue(GroupPermissions.has(mask, GroupPermissions.Admin.CHANGE_INFO))
        assertTrue(GroupPermissions.has(mask, GroupPermissions.Admin.INVITE_USERS))
        assertTrue(GroupPermissions.has(mask, GroupPermissions.Admin.PIN_MESSAGES))
        assertTrue(GroupPermissions.has(mask, GroupPermissions.Admin.MANAGE_TOPICS))
        assertFalse("удаление чужих сообщений не выдаётся по умолчанию", GroupPermissions.has(mask, GroupPermissions.Admin.DELETE_MESSAGES))
        assertFalse("баны не выдаются по умолчанию", GroupPermissions.has(mask, GroupPermissions.Admin.BAN_USERS))
        assertFalse("назначение админов не выдаётся по умолчанию", GroupPermissions.has(mask, GroupPermissions.Admin.ADD_ADMINS))
    }

    @Test
    fun defaultMemberMaskAllowsSendingButNotChangeInfo() {
        val mask = GroupPermissions.Member.DEFAULT
        assertTrue(GroupPermissions.has(mask, GroupPermissions.Member.SEND_MESSAGES))
        assertTrue(GroupPermissions.has(mask, GroupPermissions.Member.SEND_MEDIA))
        assertFalse(GroupPermissions.has(mask, GroupPermissions.Member.CHANGE_INFO))
    }

    /**
     * Право приглашать НЕ входит в маску обычного участника.
     *
     * Раньше ADD_MEMBERS стоял в Member.DEFAULT, и любой участник мог
     * создавать и отзывать ссылки-приглашения своей группы.
     */
    @Test
    fun defaultMemberMaskDoesNotAllowInvites() {
        assertFalse(
            "обычный участник не должен иметь право приглашать",
            GroupPermissions.has(GroupPermissions.Member.DEFAULT, GroupPermissions.Member.ADD_MEMBERS),
        )
    }

    @Test
    fun onlyOwnerAndAdminWithInviteRightManageInvites() {
        assertTrue(GroupPermissions.canManageInvites(GroupRole.OWNER, 0L))
        assertTrue(
            GroupPermissions.canManageInvites(
                GroupRole.ADMIN,
                GroupPermissions.withFlag(0L, GroupPermissions.Admin.INVITE_USERS, true),
            ),
        )
        assertFalse(
            "админ без права приглашать ссылками не управляет",
            GroupPermissions.canManageInvites(GroupRole.ADMIN, 0L),
        )
        assertFalse(
            "участник ссылками не управляет, даже с ADD_MEMBERS в маске",
            GroupPermissions.canManageInvites(
                GroupRole.MEMBER,
                GroupPermissions.withFlag(0L, GroupPermissions.Member.ADD_MEMBERS, true),
            ),
        )
    }

    /**
     * Закреплять можно ЛЮБОЕ сообщение группы, не только своё: проверка идёт
     * по роли и праву, автор сообщения в ней не участвует.
     */
    @Test
    fun ownerAndAdminWithPinRightCanPinAnyMessage() {
        assertTrue(GroupPermissions.canPinMessages(GroupRole.OWNER, 0L))
        assertTrue(
            GroupPermissions.canPinMessages(
                GroupRole.ADMIN,
                GroupPermissions.withFlag(0L, GroupPermissions.Admin.PIN_MESSAGES, true),
            ),
        )
        assertFalse(
            "админ без права закреплять не может",
            GroupPermissions.canPinMessages(GroupRole.ADMIN, 0L),
        )
        assertFalse(
            "участник не может закреплять даже со всеми правами участника",
            GroupPermissions.canPinMessages(GroupRole.MEMBER, GroupPermissions.Member.ALL),
        )
    }

    @Test
    fun withFlagTogglesSingleBit() {
        var mask = GroupPermissions.Admin.DEFAULT
        assertFalse(GroupPermissions.has(mask, GroupPermissions.Admin.BAN_USERS))
        mask = GroupPermissions.withFlag(mask, GroupPermissions.Admin.BAN_USERS, true)
        assertTrue(GroupPermissions.has(mask, GroupPermissions.Admin.BAN_USERS))
        mask = GroupPermissions.withFlag(mask, GroupPermissions.Admin.BAN_USERS, false)
        assertFalse(GroupPermissions.has(mask, GroupPermissions.Admin.BAN_USERS))
        assertEquals(GroupPermissions.Admin.DEFAULT, mask)
    }

    @Test
    fun hasRequiresAllBitsOfFlag() {
        val mask = GroupPermissions.Admin.PIN_MESSAGES
        assertFalse(GroupPermissions.has(mask, GroupPermissions.Admin.PIN_MESSAGES or GroupPermissions.Admin.BAN_USERS))
    }

    @Test
    fun adminAndMemberMasksAreIndependentNamespaces() {
        // Обе маски живут в разных полях, поэтому совпадение числовых значений
        // не должно давать участнику администраторских прав.
        assertEquals(GroupPermissions.Admin.CHANGE_INFO, GroupPermissions.Member.SEND_MESSAGES)
        val memberMask = GroupPermissions.Member.ALL
        assertFalse(GroupPermissions.canPinMessages(GroupRole.MEMBER, memberMask))
        assertFalse(GroupPermissions.canBan(GroupRole.MEMBER, memberMask))
        assertFalse(GroupPermissions.canManageTopics(GroupRole.MEMBER, memberMask))
    }

    @Test
    fun inviteFallsBackToMemberRight() {
        assertTrue(
            GroupPermissions.canInvite(GroupRole.MEMBER, 0L, GroupPermissions.Member.ADD_MEMBERS)
        )
        assertFalse(GroupPermissions.canInvite(GroupRole.MEMBER, 0L, GroupPermissions.Member.SEND_MESSAGES))
        assertTrue(GroupPermissions.canInvite(GroupRole.ADMIN, GroupPermissions.Admin.INVITE_USERS, 0L))
    }

    @Test
    fun bannedMemberLosesSendRightEvenWithFullMask() {
        assertFalse(
            GroupPermissions.canSendMessages(GroupRole.MEMBER, GroupPermissions.Member.ALL, isBanned = true)
        )
        assertTrue(
            GroupPermissions.canSendMessages(GroupRole.MEMBER, GroupPermissions.Member.ALL, isBanned = false)
        )
    }

    @Test
    fun unknownRoleNormalizesToMember() {
        assertEquals(GroupRole.MEMBER, GroupRole.normalize("SUPERUSER"))
        assertEquals(GroupRole.MEMBER, GroupRole.normalize(null))
        assertEquals(GroupRole.ADMIN, GroupRole.normalize("ADMIN"))
        assertFalse(GroupRole.isAdminOrOwner(GroupRole.MEMBER))
    }

    @Test
    fun everyDocumentedFlagIsListedForUi() {
        val adminFlags = GroupPermissions.Admin.entries.map { it.flag }.toSet()
        assertEquals(
            "каждое право администратора должно иметь подпись для экрана",
            GroupPermissions.Admin.ALL,
            adminFlags.fold(0L) { acc, f -> acc or f },
        )
        val memberFlags = GroupPermissions.Member.entries.map { it.flag }.toSet()
        assertEquals(
            GroupPermissions.Member.ALL,
            memberFlags.fold(0L) { acc, f -> acc or f },
        )
    }

    @Test
    fun adminAuthorityWireAcceptsOnlyLegacyOrExplicitZeroMarkerWithoutMixedHiddenBits() {
        val marker = GroupPermissions.ADMIN_EXPLICIT_ZERO_MASK_FLAG
        assertEquals(0L, GroupPermissions.validatedAdminAuthorityMask(0L))
        assertEquals(GroupPermissions.Admin.DEFAULT,
            GroupPermissions.validatedAdminAuthorityMask(GroupPermissions.Admin.DEFAULT))
        assertEquals(marker, GroupPermissions.validatedAdminAuthorityMask(marker))
        assertEquals(null, GroupPermissions.validatedAdminAuthorityMask(marker or GroupPermissions.Admin.CHANGE_INFO))
        assertEquals(null, GroupPermissions.validatedAdminAuthorityMask(1L shl 30))
    }

    @Test
    fun deletingOtherMessagesRequiresDeleteMessagesAndIndividualRestrictionsApply() {
        assertTrue(GroupPermissions.canModerateMessages(GroupRole.OWNER, 0L))
        for (mask in listOf(
            0L,
            GroupPermissions.Admin.DEFAULT,
            GroupPermissions.Admin.BAN_USERS,
            GroupPermissions.storedAdminMask(0L),
        )) {
            assertFalse("mask without DELETE_MESSAGES must not authorize deletion: $mask",
                GroupPermissions.canModerateMessages(GroupRole.ADMIN, mask))
        }
        assertTrue(GroupPermissions.canModerateMessages(GroupRole.ADMIN, GroupPermissions.Admin.DELETE_MESSAGES))
        assertTrue(GroupPermissions.canModerateMessages(
            GroupRole.ADMIN, GroupPermissions.Admin.DELETE_MESSAGES or GroupPermissions.Admin.BAN_USERS,
        ))
        assertFalse(GroupPermissions.canModerateMessages(GroupRole.MEMBER, GroupPermissions.Member.ALL))

        val groupDefault = GroupPermissions.Member.DEFAULT
        assertEquals(groupDefault, GroupPermissions.effectiveMemberPermissions(0L, groupDefault))

        val readOnly = GroupPermissions.packIndividualMemberMask(0L)
        assertEquals(0L, GroupPermissions.effectiveMemberPermissions(readOnly, groupDefault))

        val textOnly = GroupPermissions.packIndividualMemberMask(GroupPermissions.Member.SEND_MESSAGES)
        assertEquals(
            GroupPermissions.Member.SEND_MESSAGES,
            GroupPermissions.effectiveMemberPermissions(textOnly, groupDefault),
        )
    }
    @Test
    fun groupMemberPolicyDistinguishesLegacyAndExplicitZero() {
        val permissions = GroupPermissions
        val flag = GroupPermissions.Member.SEND_MESSAGES
        assertEquals(GroupPermissions.Member.DEFAULT, permissions.decodedGroupMemberMask(0L))
        assertEquals(0L, permissions.decodedGroupMemberMask(permissions.storedGroupMemberMask(0L)))
        assertEquals(flag, permissions.decodedGroupMemberMask(permissions.storedGroupMemberMask(flag)))
        assertEquals(0L, permissions.GROUP_MEMBER_EXPLICIT_ZERO_FLAG and GroupPermissions.Member.ALL)
        assertEquals(0L, permissions.GROUP_MEMBER_EXPLICIT_ZERO_FLAG and permissions.INDIVIDUAL_MEMBER_MASK_FLAG)
        assertEquals(0L, permissions.GROUP_MEMBER_EXPLICIT_ZERO_FLAG and permissions.ADMIN_EXPLICIT_ZERO_MASK_FLAG)
        try {
            permissions.storedGroupMemberMask(flag or permissions.GROUP_MEMBER_EXPLICIT_ZERO_FLAG)
            org.junit.Assert.fail("unknown bits must be rejected")
        } catch (_: IllegalArgumentException) { }
    }

}
