package com.vladimir.messenger.ui.components

import com.vladimir.messenger.data.group.GroupRole

/** Separate capabilities: message moderation never grants member restriction. */
data class ApuModerationPermissions(
    val canModerate: Boolean = false,
    val canRestrictMembers: Boolean = false,
    val canRestrictAdmins: Boolean = false,
)

internal data class ApuModerationTargetActions(
    val canBlockAuthor: Boolean,
    val canRestrictAuthor: Boolean,
)

/** Do not assume an author missing from a partial roster is a regular member. */
internal fun apuModerationTargetActions(
    showAuthorActions: Boolean,
    authorRole: String,
    permissions: ApuModerationPermissions,
): ApuModerationTargetActions {
    val isOwner = authorRole == GroupRole.OWNER
    val isMember = authorRole == GroupRole.MEMBER
    return ApuModerationTargetActions(
        canBlockAuthor = permissions.canRestrictMembers && showAuthorActions && !isOwner &&
            (isMember || permissions.canRestrictAdmins),
        canRestrictAuthor = permissions.canRestrictMembers && showAuthorActions && isMember,
    )
}
