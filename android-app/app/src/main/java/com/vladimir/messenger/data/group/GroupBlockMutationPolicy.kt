package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.entity.GroupBlockMutationEntity

/** Deterministic, duplicate-safe ordering for ban and unban events. */
internal object GroupBlockMutationPolicy {
    fun nextLocalVersion(nowMs: Long, current: GroupBlockMutationEntity?): Long =
        maxOf(nowMs.coerceAtLeast(1L), (current?.eventAtMs ?: 0L).let { if (it == Long.MAX_VALUE) it else it + 1L })

    fun accepts(
        incomingAtMs: Long,
        incomingActorId: String,
        current: GroupBlockMutationEntity?,
    ): Boolean {
        if (incomingAtMs < 0L || incomingActorId.isBlank()) return false
        if (current == null) return true
        return incomingAtMs > current.eventAtMs ||
            (incomingAtMs == current.eventAtMs && incomingActorId > current.actorId)
    }
}
