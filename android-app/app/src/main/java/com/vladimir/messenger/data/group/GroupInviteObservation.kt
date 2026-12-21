package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupInviteEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest

/** Prepare addresses from the current group metadata; a newer snapshot cancels stale work. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun observeGroupInvites(
    groups: Flow<GroupEntity?>,
    invites: Flow<List<GroupInviteEntity>>,
    toSummary: (GroupInviteEntity, String?, Boolean, String?) -> InviteSummary,
    shorten: suspend (String) -> String,
): Flow<List<InviteSummary>> {
    val metadata = groups.map { group ->
        group?.takeUnless { it.isLeft }?.let { Triple(it.ownerId, it.isChannel, it.title) }
    }.distinctUntilChanged()
    return combine(metadata, invites) { group, list -> group to list }.transformLatest { (group, list) ->
        if (group == null) {
            emit(emptyList())
        } else {
            val plain = list.map { toSummary(it, group.first, group.second, group.third) }
            emit(plain)
            val shortened = plain.map { invite ->
                currentCoroutineContext().ensureActive()
                val link = if (invite.isActive) shorten(invite.link) else invite.link
                currentCoroutineContext().ensureActive()
                invite.copy(shareLink = link)
            }
            if (shortened != plain) emit(shortened)
        }
    }
}
