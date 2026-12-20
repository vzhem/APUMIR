package com.vladimir.messenger.ui.components

import com.vladimir.messenger.data.group.GroupRole
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApuModerationPolicyTest {
    @Test fun messageModerationAloneDoesNotExposeBlockOrRestriction() {
        val actions = apuModerationTargetActions(
            showAuthorActions = true,
            authorRole = GroupRole.MEMBER,
            permissions = ApuModerationPermissions(canModerate = true),
        )
        assertFalse(actions.canBlockAuthor)
        assertFalse(actions.canRestrictAuthor)
    }

    @Test fun delegatedBanRightOnlyAppliesToKnownRegularMembers() {
        val permissions = ApuModerationPermissions(canRestrictMembers = true)
        assertTrue(apuModerationTargetActions(true, GroupRole.MEMBER, permissions).canBlockAuthor)
        assertTrue(apuModerationTargetActions(true, GroupRole.MEMBER, permissions).canRestrictAuthor)
        assertFalse(apuModerationTargetActions(true, GroupRole.ADMIN, permissions).canBlockAuthor)
        assertFalse(apuModerationTargetActions(true, GroupRole.OWNER, permissions).canBlockAuthor)
        assertFalse(apuModerationTargetActions(true, "", permissions).canBlockAuthor)
    }

    @Test fun ownerMayBlockAdminsButIndividualRestrictionsRemainMemberOnly() {
        val permissions = ApuModerationPermissions(
            canModerate = true,
            canRestrictMembers = true,
            canRestrictAdmins = true,
        )
        val admin = apuModerationTargetActions(true, GroupRole.ADMIN, permissions)
        val unknown = apuModerationTargetActions(true, "", permissions)
        assertTrue(admin.canBlockAuthor)
        assertFalse(admin.canRestrictAuthor)
        assertTrue(unknown.canBlockAuthor)
        assertFalse(unknown.canRestrictAuthor)
        assertFalse(apuModerationTargetActions(true, GroupRole.OWNER, permissions).canBlockAuthor)
        assertFalse(apuModerationTargetActions(false, GroupRole.MEMBER, permissions).canBlockAuthor)
    }
}
