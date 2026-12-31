package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.dao.GroupDao

/**
 * Задача 84: исходящие действия рангов (вынесено из GroupRepository - у того
 * потолка нет места). Права проверяются так же, как в репозитории: владелец
 * всегда; администратор — только с ASSIGN_RANKS; сам себе ранг не меняет
 * никто; ранк владельца неизменен. Итог дублируется кадром всем остальным.
 */
internal class GroupRankActions(
    private val groupDao: GroupDao,
    private val me: () -> String?,
    private val broadcast: suspend (groupId: String, envelope: String) -> Unit,
) {
    suspend fun setMemberRank(groupId: String, targetId: String, rank: Int): Result<Unit> {
        val gateRank = rank.coerceIn(1, 5)
        val meId = me() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        if (targetId == group.ownerId) return Result.failure(SecurityException("Ранг владельца неизменен"))
        if (targetId == meId) return Result.failure(SecurityException("Свой ранг изменить нельзя"))
        val member = groupDao.getMember(groupId, meId)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        if (!GroupPermissions.hasAdminCapability(group.ownerId, meId, member.role, member.permissions, GroupPermissions.Admin.ASSIGN_RANKS, member.isBanned)) {
            return Result.failure(SecurityException("Нет права выдавать ранги"))
        }
        if (groupDao.getMember(groupId, targetId) == null) {
            return Result.failure(IllegalStateException("Участник не найден"))
        }
        groupDao.updateMemberRank(groupId, targetId, gateRank)
        broadcast(groupId, GroupRankWire.buildMemberRank(groupId, targetId, gateRank))
        return Result.success(Unit)
    }

    suspend fun setTopicGate(topicId: String, minRank: Int, accessMode: Int): Result<Unit> {
        val gateRank = minRank.coerceIn(1, 5)
        val gateMode = accessMode.coerceIn(0, 2)
        val topic = groupDao.getTopicById(topicId)
            ?: return Result.failure(IllegalStateException("Тема не найдена"))
        val meId = me() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(topic.groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        val member = groupDao.getMember(topic.groupId, meId)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        if (!GroupAuthority.canManageTopics(group.ownerId, meId, member.role, member.permissions, member.isBanned)) {
            return Result.failure(SecurityException("Нет права управлять темами"))
        }
        groupDao.updateTopicGate(topicId, gateRank, gateMode)
        broadcast(topic.groupId, GroupRankWire.buildTopicGate(topic.groupId, topicId, gateRank, gateMode))
        return Result.success(Unit)
    }
}
