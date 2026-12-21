package com.vladimir.messenger.data.group

/** Rules out delayed retries while allowing a genuinely new request after a prior decision. */
internal object JoinRequestReplayPolicy {
    fun shouldIgnore(
        status: String?,
        requestedAtMs: Long,
        decidedAtMs: Long?,
        isAlreadyMember: Boolean,
    ): Boolean {
        // A request is not proof that a stored member has left. Preserve roles
        // and bans until an authenticated membership transition removes the row.
        if (isAlreadyMember) return true
        if (status == null || status == "PENDING") return false
        // A queued request sent before the decision must not resurrect itself.
        if (requestedAtMs > 0L && decidedAtMs != null && requestedAtMs <= decidedAtMs) return true
        return false
    }
}
