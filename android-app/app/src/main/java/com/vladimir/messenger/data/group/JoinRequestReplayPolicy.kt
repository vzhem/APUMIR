package com.vladimir.messenger.data.group

/** Rules out delayed retries while allowing a genuinely new request after a prior decision. */
internal object JoinRequestReplayPolicy {
    fun shouldIgnore(
        status: String,
        requestedAtMs: Long,
        decidedAtMs: Long?,
        isAlreadyMember: Boolean,
    ): Boolean {
        if (status == "PENDING") return false
        // A queued request sent before the decision must not resurrect itself.
        if (requestedAtMs > 0L && decidedAtMs != null && requestedAtMs <= decidedAtMs) return true
        // Old clients do not stamp requests. Preserve the old duplicate guard for
        // them because a timestamp-free packet cannot be distinguished from a retry.
        return status == "APPROVED" && isAlreadyMember && requestedAtMs <= 0L
    }
}
