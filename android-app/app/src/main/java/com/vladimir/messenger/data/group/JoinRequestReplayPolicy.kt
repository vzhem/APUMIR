package com.vladimir.messenger.data.group

internal object JoinRequestReplayPolicy {
    // Absence alone means legacy. Never turn a malformed version into a legacy packet.
    fun parse(raw: String?): Long? = if (raw == null) 0L else
        raw.toLongOrNull()?.takeIf { it > 0 && it.toString() == raw }

    fun suffix(stamp: Long): String = if (stamp > 0) "|$stamp" else ""

    // Compare only stamps from the same requester, never with the administrator's clock.
    fun shouldIgnore(previous: Long, incoming: Long, status: String, member: Boolean): Boolean =
        if (previous > 0) incoming <= previous else incoming == 0L && (member || status == "PENDING")

    fun matches(pending: Boolean, expected: Long, actual: Long): Boolean = pending && expected == actual
}
