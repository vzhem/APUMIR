package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupJoinRequestEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity

/** Bounded, per-repository throttle for replaying an already committed admission. */
internal class GroupAdmissionRetry(private val clock: () -> Long, private val gapMs: Long = 60_000L) {
    private val lastSent = LinkedHashMap<Pair<String, String>, Long>()

    @Synchronized
    fun shouldSend(group: GroupEntity, request: GroupJoinRequestEntity?, member: GroupMemberEntity?,
        nodeId: String, requestedAtMs: Long): Boolean {
        if (!isApprovedRetry(group, request, member, nodeId, requestedAtMs)) return false
        val key = group.id to nodeId
        val now = clock()
        val last = lastSent[key]
        if (last != null && now >= last && now - last < gapMs) return false
        lastSent.remove(key)
        lastSent[key] = now
        if (lastSent.size > 256) lastSent.remove(lastSent.keys.first())
        return true
    }
}

/** Zero timestamps cannot distinguish a legacy retry from a later application. */
internal fun isApprovedRetry(group: GroupEntity, request: GroupJoinRequestEntity?, member: GroupMemberEntity?,
    nodeId: String, requestedAtMs: Long): Boolean =
    !group.isLeft && requestedAtMs > 0L && request?.groupId == group.id && request.nodeId == nodeId &&
        request.status == "APPROVED" && request.requestedAtMs == requestedAtMs &&
        member?.groupId == group.id && member.nodeId == nodeId &&
        GroupAuthority.isActiveParticipant(group.ownerId, nodeId, member.role, member.isBanned)
