package com.vladimir.messenger.data.group

import android.util.Log
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupJoinRequestEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity

/** State repairs shared by voluntary leave and re-entry handling. */
internal object GroupMembershipTransitions {
    data class JoinRequestState(
        val ignore: Boolean,
        val priorMember: GroupMemberEntity?,
        val staleApprovedMember: Boolean,
    )

    suspend fun inspectJoinRequest(
        groupDao: GroupDao,
        groupId: String,
        nodeId: String,
        existing: GroupJoinRequestEntity?,
        requestedAtMs: Long,
    ): JoinRequestState {
        val priorMember = groupDao.getMember(groupId, nodeId)
        return JoinRequestState(
            ignore = existing != null && JoinRequestReplayPolicy.shouldIgnore(
                status = existing.status,
                requestedAtMs = requestedAtMs,
                decidedAtMs = existing.decidedAtMs,
                isAlreadyMember = priorMember != null,
            ),
            priorMember = priorMember,
            staleApprovedMember = existing?.status == "APPROVED" &&
                priorMember != null && requestedAtMs > 0L,
        )
    }

    suspend fun recordAutomaticApproval(
        groupDao: GroupDao,
        groupId: String,
        nodeId: String,
        hadExistingRequest: Boolean,
        decidedAtMs: Long,
        decidedBy: String,
    ) {
        if (hadExistingRequest) {
            groupDao.updateJoinRequestStatus(groupId, nodeId, "APPROVED", decidedAtMs, decidedBy)
        }
    }

    suspend fun sendJoinInfo(
        groupDao: GroupDao,
        group: GroupEntity,
        requesterId: String,
        deliver: suspend (String) -> Unit,
    ) {
        val count = groupDao.getGroupById(group.id)?.memberCount ?: group.memberCount
        runCatching {
            deliver(
                GroupWire.buildJoinInfo(
                    group.id, requesterId, group.title, count,
                    group.isChannel, group.ownerName, group.createdAtMs,
                )
            )
        }
    }

    suspend fun sendMemberLeft(
        groupId: String,
        nodeId: String,
        send: suspend (String) -> Unit,
    ) {
        runCatching { send(GroupWire.buildMemberLeft(groupId, nodeId)) }
            .onFailure { Log.w(TAG, "member-left broadcast failed group=$groupId: ${it.message}") }
    }

    suspend fun removeStaleMemberForReentry(
        groupDao: GroupDao,
        groupId: String,
        nodeId: String,
        publishRoster: suspend () -> Unit,
    ) {
        groupDao.deleteMember(groupId, nodeId)
        groupDao.refreshMemberCount(groupId)
        publishRoster()
    }

    suspend fun applyMemberLeft(
        groupDao: GroupDao,
        senderId: String,
        packet: GroupWire.Packet.MemberLeft,
    ) {
        if (packet.nodeId != senderId) return
        val group = groupDao.getGroupById(packet.groupId) ?: return
        if (group.isLeft || packet.nodeId == group.ownerId) return
        val member = groupDao.getMember(packet.groupId, packet.nodeId) ?: return
        if (!GroupAuthority.isActiveParticipant(group.ownerId, senderId, member.role, member.isBanned)) return
        groupDao.deleteMember(packet.groupId, packet.nodeId)
        groupDao.refreshMemberCount(packet.groupId)
        Log.i(TAG, "member left group=${packet.groupId} node=${packet.nodeId}")
    }

    private const val TAG = "GroupMembershipTransitions"
}
