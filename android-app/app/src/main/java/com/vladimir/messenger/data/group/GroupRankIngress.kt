package com.vladimir.messenger.data.group

import android.util.Log
import com.vladimir.messenger.data.local.dao.GroupDao

/**
 * Задача 84: входящие кадры рангов (mrank/tgate).
 *
 * Права проверяются так же строго, как у тем: локальная запись группы и
 * участников перечитывается заново, отправитель обязан быть активным
 * участником с правом (владелец - всегда, администратор - только с
 * ASSIGN_RANKS для рангов и MANAGE_TOPICS для доступа тем). Ранг владельца
 * неизменен: кадр про владельца игнорируется.
 */
// Public because GroupRouter's constructor (also public, used by DI) carries it.
class GroupRankIngress(
    private val groupDao: GroupDao,
    private val meProvider: suspend () -> String?,
) {
    /** true - кадр наш и поглощён (применён или отклонён по правам). */
    suspend fun receive(senderId: String, text: String): Boolean {
        val me = meProvider() ?: return true
        GroupRankWire.parseMemberRank(text)?.let { frame ->
            applyMemberRank(me, senderId, frame)
            return true
        }
        GroupRankWire.parseTopicGate(text)?.let { frame ->
            applyTopicGate(me, senderId, frame)
            return true
        }
        return false
    }

    private suspend fun applyMemberRank(me: String, senderId: String, frame: MemberRankFrame) {
        val group = groupDao.getGroupById(frame.groupId) ?: return
        if (group.isLeft) return
        val local = groupDao.getMember(frame.groupId, me) ?: return
        if (!GroupAuthority.isActiveParticipant(group.ownerId, me, local.role, local.isBanned)) return
        if (frame.targetId == group.ownerId) return // владелец всегда 5
        val sender = groupDao.getMember(frame.groupId, senderId)
        if (!GroupPermissions.hasAdminCapability(
                group.ownerId, senderId, sender?.role, sender?.permissions ?: 0L,
                GroupPermissions.Admin.ASSIGN_RANKS, sender?.isBanned ?: true,
            )
        ) return
        if (groupDao.getMember(frame.groupId, frame.targetId) == null) return
        groupDao.updateMemberRank(frame.groupId, frame.targetId, frame.rank)
        Log.i(TAG, "member rank group=${frame.groupId} target=${frame.targetId} rank=${frame.rank} by=$senderId")
    }

    private suspend fun applyTopicGate(me: String, senderId: String, frame: TopicGateFrame) {
        val group = groupDao.getGroupById(frame.groupId) ?: return
        if (group.isLeft) return
        val local = groupDao.getMember(frame.groupId, me) ?: return
        if (!GroupAuthority.isActiveParticipant(group.ownerId, me, local.role, local.isBanned)) return
        if (!canManageGroupTopics(groupDao, frame.groupId, senderId)) return
        val topic = groupDao.getTopicById(frame.topicId) ?: return
        if (topic.groupId != frame.groupId) return
        groupDao.updateTopicGate(frame.topicId, frame.minRank, frame.accessMode)
        Log.i(TAG, "topic gate group=${frame.groupId} topic=${frame.topicId} min=${frame.minRank} mode=${frame.accessMode} by=$senderId")
    }

    private companion object {
        const val TAG = "GroupRankIngress"
    }
}
