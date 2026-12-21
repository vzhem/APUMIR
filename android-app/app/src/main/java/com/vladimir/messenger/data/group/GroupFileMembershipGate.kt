package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.dao.GroupDao

/** Live database authorization for file-swarm requests, seeds, and queued fanout. */
internal class GroupFileMembershipGate(private val groupDao: GroupDao) {
    suspend fun requireLocalActive(groupId: String, localId: String) {
        check(canUse(groupId, localId)) { "Вы уже не состоите в этой группе" }
    }

    suspend fun canUse(groupId: String, localId: String, peerId: String? = null): Boolean {
        if (localId.isBlank()) return false
        val group = groupDao.getGroupById(groupId) ?: return false
        if (!GroupPeerAccessPolicy.localActive(group, localId, groupDao.getMember(groupId, localId))) return false
        if (peerId == null) return true
        return peerId != localId && GroupPeerAccessPolicy.peerAllowed(
            group, peerId, groupDao.getMember(groupId, peerId),
        )
    }

    /** null means local membership failed; otherwise the list is rechecked against the live roster. */
    suspend fun activePeers(groupId: String, localId: String, candidates: List<String>): List<String>? {
        if (localId.isBlank()) return null
        val group = groupDao.getGroupById(groupId) ?: return null
        if (!GroupPeerAccessPolicy.localActive(group, localId, groupDao.getMember(groupId, localId))) return null
        val targets = ArrayList<String>()
        for (peerId in candidates.distinct()) {
            if (peerId != localId && GroupPeerAccessPolicy.peerAllowed(
                    group, peerId, groupDao.getMember(groupId, peerId),
                )) targets.add(peerId)
        }
        return targets
    }

    suspend fun anyActivePeer(groupIds: Collection<String>, localId: String, peerId: String): Boolean {
        for (groupId in groupIds) if (canUse(groupId, localId, peerId)) return true
        return false
    }
}
