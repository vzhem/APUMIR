package com.vladimir.messenger.data.group

import android.util.Log
import com.vladimir.messenger.data.local.dao.AvatarDao
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.entity.AvatarEntity
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import com.vladimir.messenger.ui.theme.AvatarStore

/** Owns the group-specific avatar save, publish, and authenticated receive paths. */
internal class GroupAvatarReplication(
    private val groupDao: GroupDao,
    private val avatarDao: AvatarDao,
    private val nodeId: () -> String?,
    private val clock: () -> Long,
    private val memberMask: (GroupEntity) -> Long,
    private val recipients: suspend (groupId: String, me: String) -> List<String>,
    private val deliver: suspend (groupId: String, envelope: String, recipients: List<String>) -> Unit,
) {
    /** Returns true when a group-avatar namespace packet was consumed. */
    suspend fun receive(packet: GroupWire.Packet.Avatar, senderId: String): Boolean {
        if (!packet.ownerId.startsWith(PREFIX)) return false
        val groupId = packet.ownerId.removePrefix(PREFIX)
        if (groupId.isBlank() || packet.hops != 0 || packet.updatedAtMs < 0L ||
            !isValid(packet.dataB64)
        ) return true
        val group = groupDao.getGroupById(groupId) ?: return true
        if (group.isLeft) return true
        val me = nodeId().orEmpty()
        val local = groupDao.getMember(groupId, me) ?: return true
        if (!isActive(group, me, local)) return true
        val actor = groupDao.getMember(groupId, senderId)
        if (!GroupAuthority.canChangeInfo(
                group.ownerId, senderId, actor?.role, actor?.permissions ?: 0L,
                memberMask(group), actor?.isBanned == true,
            )) return true
        val key = PREFIX + groupId
        val older = avatarDao.byOwner(key)
        if (older == null || packet.updatedAtMs >= older.updatedAtMs) {
            avatarDao.upsert(AvatarEntity(key, packet.dataB64, packet.updatedAtMs))
            AvatarStore.put(key, packet.dataB64)
        }
        return true
    }

    suspend fun save(groupId: String, dataB64: String): Result<Unit> {
        if (!isValid(dataB64)) return Result.failure(IllegalArgumentException("Некорректный аватар группы"))
        val (group, _) = authorize(groupId).getOrElse { return Result.failure(it) }
        val key = PREFIX + group.id
        avatarDao.upsert(AvatarEntity(key, dataB64, clock()))
        AvatarStore.put(key, dataB64)
        return Result.success(Unit)
    }

    suspend fun publish(groupId: String, dataB64: String): Result<Unit> {
        if (!isValid(dataB64)) return Result.failure(IllegalArgumentException("Некорректный аватар группы"))
        val (group, me) = authorize(groupId).getOrElse { return Result.failure(it) }
        val targets = recipients(group.id, me)
        if (targets.isNotEmpty()) {
            val envelope = GroupWire.buildAvatar(PREFIX + group.id, dataB64, clock(), hops = 0)
            runCatching { deliver(group.id, envelope, targets) }
                .onFailure { Log.w(TAG, "group avatar publish failed: ${it.message}") }
        }
        return Result.success(Unit)
    }

    private suspend fun authorize(groupId: String): Result<Pair<GroupEntity, String>> {
        val me = nodeId()
            ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        val actor = groupDao.getMember(groupId, me)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        if (!isActive(group, me, actor) || !GroupAuthority.canChangeInfo(
                group.ownerId, me, actor.role, actor.permissions, memberMask(group), actor.isBanned,
            )) return Result.failure(SecurityException("Нет права менять аватар группы"))
        return Result.success(group to me)
    }

    private fun isActive(group: GroupEntity, id: String, member: GroupMemberEntity): Boolean =
        GroupAuthority.isActiveParticipant(group.ownerId, id, member.role, member.isBanned)

    private fun isValid(value: String): Boolean =
        value.length in 1..64_000 && value.matches(Regex("[A-Za-z0-9+/]+={0,2}"))

    private companion object {
        const val PREFIX = "g:"
        const val TAG = "GroupAvatarReplication"
    }
}
