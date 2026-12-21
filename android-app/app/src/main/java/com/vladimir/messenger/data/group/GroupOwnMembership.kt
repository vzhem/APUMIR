package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/** Observe only this device's membership, including bans. Wait safely for identity startup. */
internal fun observeOwnMembership(
    nodeId: () -> String?,
    observe: (String) -> Flow<GroupMemberEntity?>,
    retryDelayMs: Long = 1_000L,
): Flow<MemberSummary?> = flow {
    var id = nodeId()?.takeIf { it.isNotBlank() }
    if (id == null) emit(null)
    while (id == null) {
        delay(retryDelayMs)
        id = nodeId()?.takeIf { it.isNotBlank() }
    }
    emitAll(observe(id).map { row ->
        row?.let { MemberSummary(it.nodeId, it.displayName, it.role, it.joinedAtMs, it.permissions, it.customTitle, it.isBanned, true) }
    })
}
