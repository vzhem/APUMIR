package com.vladimir.messenger.data.group

import android.util.Log
import com.vladimir.messenger.data.local.dao.GroupDao

/** Validate an ownership claim and persist the role/owner change atomically. */
internal suspend fun handleGroupOwnerClaim(
    groupDao: GroupDao,
    senderId: String,
    packet: GroupWire.Packet.OwnerClaim,
    myId: suspend () -> String?,
    ownerLastSeen: suspend (String) -> Long?,
    clock: () -> Long,
    relayClaim: suspend (groupId: String, envelope: String) -> Unit,
    publishRoster: suspend (groupId: String) -> Unit,
) {
    val me = myId() ?: return
    val mine = groupDao.getMember(packet.groupId, me) ?: return
    if (mine.isBanned || (!packet.voluntary && packet.previousOwnerId == me)) return
    val author = if (packet.voluntary) packet.previousOwnerId else packet.newOwnerId
    if (senderId != author || packet.newOwnerId == packet.previousOwnerId) return

    val currentOwner = groupDao.getGroupById(packet.groupId)?.ownerId ?: return
    val expectedPrevious: String
    val lastSeen: Long?
    if (packet.voluntary) {
        // A transfer is accepted only from the owner this local copy currently records.
        if (currentOwner != packet.previousOwnerId) return
        expectedPrevious = packet.previousOwnerId
        lastSeen = null
    } else {
        // A lower-ID heir may replace a competing claim, but the currently recorded
        // owner must independently satisfy the silence rule before the DAO commits it.
        if (currentOwner == me) return
        if (currentOwner != packet.previousOwnerId &&
            !GroupOwnership.shouldReplaceClaimer(currentOwner, packet.newOwnerId)
        ) return
        expectedPrevious = currentOwner
        lastSeen = ownerLastSeen(currentOwner)
    }

    if (!groupDao.commitOwnership(
            packet.groupId, expectedPrevious, packet.newOwnerId, packet.voluntary, lastSeen, clock(),
        )
    ) return

    val envelope = GroupWire.buildOwnerClaim(
        groupId = packet.groupId,
        newOwnerId = packet.newOwnerId,
        previousOwnerId = packet.previousOwnerId,
        atMs = packet.atMs,
        voluntary = packet.voluntary,
    )
    runCatching { relayClaim(packet.groupId, envelope) }
        .onFailure { Log.w(TAG, "owner-claim relay failed group=${packet.groupId}: ${it.message}") }
    if (me == packet.newOwnerId) publishRoster(packet.groupId)
}

private const val TAG = "GroupOwnerClaimHandler"
