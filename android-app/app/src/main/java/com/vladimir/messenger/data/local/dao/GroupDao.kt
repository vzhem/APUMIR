package com.vladimir.messenger.data.local.dao

import com.vladimir.messenger.data.group.GroupAuthority
import com.vladimir.messenger.data.group.GroupOwnership
import com.vladimir.messenger.data.group.GroupPermissions
import com.vladimir.messenger.data.group.GroupWire
import com.vladimir.messenger.data.group.GroupRole
import com.vladimir.messenger.data.group.GroupBlockMutationPolicy
import com.vladimir.messenger.data.group.JoinRequestReplayPolicy
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupInviteEntity
import com.vladimir.messenger.data.local.entity.GroupJoinRequestEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import com.vladimir.messenger.data.local.entity.GroupBlockMutationEntity
import com.vladimir.messenger.data.local.entity.GroupMessageStatEntity
import com.vladimir.messenger.data.local.entity.GroupTopicEntity
import kotlinx.coroutines.flow.Flow

/** Агрегат публикации: никакого тела сообщения/фотографий в статистику не загружаем. */
data class ChannelPostStatRow(
    val topicId: String,
    val publishedAtMs: Long,
    val authorId: String,
    val commentCount: Int,
    val viewCount: Int,
)

data class TopicEnableResult(val topic: GroupTopicEntity, val changed: Boolean, val created: Boolean)
data class LocalJoinDecision(val group: GroupEntity, val request: GroupJoinRequestEntity)

@Dao
interface GroupDao {
    /** Повторно сверяем владельца и состав внутри той же транзакции, что и запись. */
    @Transaction
    suspend fun commitOwnership(groupId: String, previous: String, next: String, voluntary: Boolean,
                                lastSeen: Long?, now: Long): Boolean {
        val group = getGroupById(groupId) ?: return false
        if (group.isLeft || group.ownerId != previous || previous == next || next.isBlank() || previous.isBlank()) return false
        val successor = getMember(groupId, next) ?: return false
        val successorRole = GroupOwnership.activeCandidateRole(
            groupOwnerId = group.ownerId,
            candidateId = next,
            storedRole = successor.role,
            isBanned = successor.isBanned,
        ) ?: return false
        val former = getMember(groupId, previous)
        if (voluntary) {
            if (former?.isBanned == true || successorRole != GroupRole.ADMIN) return false
        } else {
            // The recorded owner is not an independent administrator even if
            // a stale roster row labels that same identity ADMIN.
            val activeAdminsExist = getAdmins(groupId).any {
                it.nodeId != group.ownerId && it.role == GroupRole.ADMIN && !it.isBanned
            }
            if (!GroupOwnership.canTakeOver(successorRole, activeAdminsExist, lastSeen, now)) return false
        }
        for (row in getAdmins(groupId)) {
            if (row.role == GroupRole.OWNER && row.nodeId != previous && row.nodeId != next) {
                updateMemberRole(groupId, row.nodeId, GroupRole.MEMBER, 0L)
            }
        }
        if (former != null) {
            // Role updates preserve the ban column; a former owner must not
            // remain protected as an OWNER merely because its row is banned.
            updateMemberRole(groupId, previous, GroupOwnership.FORMER_OWNER_ROLE, GroupPermissions.Admin.ALL)
        }
        updateMemberRole(groupId, next, GroupRole.OWNER, GroupPermissions.Admin.ALL)
        updateGroupOwner(groupId, next)
        return true
    }

    @Transaction
    suspend fun editAdmin(groupId: String, sender: String, targetId: String, promote: Boolean?,
                          permissions: Long?, flag: Long?, enabled: Boolean): Boolean {
        val group = getGroupById(groupId) ?: return false
        val actor = getMember(groupId, sender) ?: return false
        val target = getMember(groupId, targetId) ?: return false
        if (group.isLeft || (promote == null && target.role != GroupRole.ADMIN)) return false
        val ceiling = if (sender == group.ownerId) GroupPermissions.Admin.ALL else actor.permissions
        val mask = when {
            promote == false -> 0L
            flag != null -> GroupPermissions.withFlag(GroupPermissions.Admin.visibleMask(target.permissions), flag, enabled)
            permissions != null -> permissions
            target.role == GroupRole.ADMIN -> GroupPermissions.Admin.visibleMask(target.permissions)
            else -> GroupPermissions.Admin.DEFAULT and ceiling
        }
        if (!GroupAuthority.mayAssign(group.ownerId, actor, target, mask)) return false
        if (promote == false && target.role != GroupRole.ADMIN) return false
        val role = if (promote == false) GroupRole.MEMBER else GroupRole.ADMIN
        val storedMask = if (role == GroupRole.ADMIN) GroupPermissions.storedAdminMask(mask) else 0L
        updateMemberRole(groupId, targetId, role, storedMask)
        return true
    }

    @Transaction
    suspend fun mergeAuthorizedRoster(groupId: String, sender: String, entries: List<GroupWire.RosterEntry>, now: Long): Boolean {
        val group = getGroupById(groupId) ?: return false
        val actor = getMember(groupId, sender)
        val owner = group.ownerId == sender && sender.isNotBlank()
        if (group.isLeft || actor?.isBanned == true || (!owner && actor == null)) return false
        var changed = false
        for (entry in entries) {
            val current = getMember(groupId, entry.nodeId)
            if (entry.nodeId.isBlank() || current?.isBanned == true) continue
            // A delegated admin may update an existing member's role, but a
            // signed role packet is not itself proof that an unknown node was admitted.
            if (current == null && !owner && entry.adminMask != null) continue
            val row = current ?: GroupMemberEntity(groupId, entry.nodeId, joinedAtMs = now)
            val keepName = !owner && sender != row.nodeId && row.displayName.isNotBlank() &&
                (GroupRole.isAdminOrOwner(row.role) || entry.role == GroupRole.ADMIN)
            var updated = if (keepName) row else row.copy(displayName = entry.displayName.ifBlank { row.displayName })
            val mask = entry.adminMask
            if (mask != null && GroupPermissions.validatedAdminAuthorityMask(mask) == null) continue
            if (mask != null && entry.role == GroupRole.MEMBER && mask != 0L) continue
            if (mask != null && entry.role !in setOf(GroupRole.ADMIN, GroupRole.MEMBER)) continue
            if (mask != null && !owner && !GroupAuthority.mayAssign(group.ownerId, actor, row, mask)) continue
            updated = when {
                entry.nodeId == group.ownerId && row.role == GroupRole.OWNER -> updated
                entry.nodeId == group.ownerId -> updated.copy(role = GroupRole.OWNER, permissions = GroupPermissions.Admin.ALL)
                (owner || mask != null) && entry.role == GroupRole.ADMIN -> updated.copy(
                    role = GroupRole.ADMIN,
                    permissions = when {
                        mask != null -> mask
                        row.role == GroupRole.ADMIN -> row.permissions
                        else -> GroupPermissions.Admin.DEFAULT
                    },
                )
                (owner && row.role == GroupRole.OWNER) || ((owner || mask != null) &&
                    entry.role == GroupRole.MEMBER && row.role == GroupRole.ADMIN) ->
                    updated.copy(role = GroupRole.MEMBER, permissions = 0L)
                else -> updated
            }
            if (current != updated) {
                insertMember(updated)
                changed = true
            }
        }
        return changed
    }

    @Transaction
    suspend fun changeBlock(groupId: String, actorId: String, targetId: String, banned: Boolean, now: Long): Boolean =
        changeBlockWithVersion(groupId, actorId, targetId, banned, now) != null

    /** Local ban/unban mutation; returns the durable, strictly increasing per-target version. */
    @Transaction
    suspend fun changeBlockWithVersion(
        groupId: String, actorId: String, targetId: String, banned: Boolean, now: Long,
    ): Long? {
        val group = getGroupById(groupId) ?: return null
        val target = getMember(groupId, targetId)
        if (group.isLeft) return null
        val actor = getMember(groupId, actorId)
        val allowed = if (banned) {
            GroupAuthority.canRestrict(group.ownerId, actorId, actor, targetId, target)
        } else {
            GroupAuthority.canUnban(group.ownerId, actorId, actor, targetId, target)
        }
        if (!allowed || (banned == (target?.isBanned == true))) return null

        val version = GroupBlockMutationPolicy.nextLocalVersion(now, getBlockMutation(groupId, targetId))
        putBlockMutation(GroupBlockMutationEntity(groupId, targetId, version, actorId, banned))
        if (banned) {
            if (target == null) {
                insertMember(GroupMemberEntity(groupId, targetId, "Участник " + targetId.takeLast(4),
                    joinedAtMs = now, isBanned = true))
            } else {
                updateMemberBanned(groupId, targetId, true)
            }
        } else {
            deleteMember(groupId, targetId)
        }
        refreshMemberCount(groupId)
        return version
    }

    /** Apply a versioned event; unban only clears ban state and never restores membership. */
    @Transaction
    suspend fun applyBlockMutation(
        groupId: String,
        actorId: String,
        targetId: String,
        banned: Boolean,
        eventAtMs: Long,
        localNodeId: String,
    ): Boolean {
        if (eventAtMs < 0L || actorId.isBlank() || targetId.isBlank() || targetId == actorId) return false
        val group = getGroupById(groupId) ?: return false
        val target = getMember(groupId, targetId)
        val localUnban = !banned && targetId == localNodeId
        if (group.isLeft && !localUnban) return false
        if (banned && targetId == localNodeId && target == null) return false
        val actor = getMember(groupId, actorId)
        val allowed = if (banned) {
            GroupAuthority.canRestrict(group.ownerId, actorId, actor, targetId, target)
        } else {
            GroupAuthority.canUnban(group.ownerId, actorId, actor, targetId, target)
        }
        if (!allowed) return false
        val current = getBlockMutation(groupId, targetId)
        if (!GroupBlockMutationPolicy.accepts(eventAtMs, actorId, current)) return false

        putBlockMutation(GroupBlockMutationEntity(groupId, targetId, eventAtMs, actorId, banned))
        when {
            banned && targetId == localNodeId -> {
                if (target == null) return false
                deleteMember(groupId, targetId)
                markLeft(groupId)
            }
            banned && target == null -> insertMember(
                GroupMemberEntity(
                    groupId, targetId, "Участник " + targetId.takeLast(4),
                    joinedAtMs = eventAtMs, isBanned = true,
                )
            )
            banned && target?.isBanned == false -> updateMemberBanned(groupId, targetId, true)
            !banned && target?.isBanned == true -> deleteMember(groupId, targetId)
        }
        refreshMemberCount(groupId)
        return true
    }

    @Transaction
    suspend fun receiveKick(groupId: String, actorId: String, me: String): Boolean =
        applyBlockMutation(groupId, actorId, me, banned = true, eventAtMs = 0L, localNodeId = me)

    @Transaction
    suspend fun changeRestriction(groupId: String, actorId: String, targetId: String, packed: Long): Boolean {
        val group = getGroupById(groupId) ?: return false
        val target = getMember(groupId, targetId) ?: return false
        if (group.isLeft || target.isBanned || target.role == GroupRole.ADMIN || target.role == GroupRole.OWNER ||
            GroupPermissions.packIndividualMemberMask(packed) != packed ||
            !GroupAuthority.canRestrict(group.ownerId, actorId, getMember(groupId, actorId), targetId, target)) return false
        updateMemberPermissions(groupId, targetId, packed)
        return true
    }

    @Transaction
    suspend fun changeGroupMemberPermissions(groupId: String, actorId: String, mask: Long): Boolean {
        val group = getGroupById(groupId) ?: return false
        val actor = getMember(groupId, actorId) ?: return false
        if (group.isLeft || !GroupAuthority.canChangeInfo(
                group.ownerId, actorId, actor.role, actor.permissions, 0L, actor.isBanned,
            )) return false
        if (mask != (mask and GroupPermissions.Member.ALL)) return false
        updateGroupMemberPermissions(groupId, GroupPermissions.storedGroupMemberMask(mask))
        return true
    }

    /** Read and edit one flag inside the same Room transaction. */
    @Transaction
    suspend fun changeGroupMemberPermissionFlag(groupId: String, actorId: String, flag: Long, enabled: Boolean): Boolean {
        if (flag == 0L || (flag and (flag - 1)) != 0L || (flag and GroupPermissions.Member.ALL) != flag) return false
        val group = getGroupById(groupId) ?: return false
        val actor = getMember(groupId, actorId) ?: return false
        if (group.isLeft || !GroupAuthority.canChangeInfo(
                group.ownerId, actorId, actor.role, actor.permissions, 0L, actor.isBanned,
            )) return false
        val current = GroupPermissions.decodedGroupMemberMask(group.memberPermissions)
        val next = GroupPermissions.withFlag(current, flag, enabled)
        updateGroupMemberPermissions(groupId, GroupPermissions.storedGroupMemberMask(next))
        return true
    }

    @Query("UPDATE groups SET wallpaper = :value, wallpaperRevision = :revision WHERE id = :groupId AND wallpaperRevision < :revision")
    suspend fun setWallpaper(groupId: String, value: String, revision: String): Int


    // ── Группы ────────────────────────────────────────────────────────────────
    // Каналы лежат в той же таблице, поэтому в выборках групп они отсекаются:
    // иначе канал показывался бы и в списке групп, и в списке каналов.
    @Query(
        "SELECT * FROM groups WHERE isLeft = 0 AND isChannel = 0 ORDER BY " +
            "CASE WHEN pinnedAtMs IS NULL THEN 1 ELSE 0 END, " +
            "pinnedAtMs DESC, lastMessageAtMs DESC"
    )
    fun observeGroups(): Flow<List<GroupEntity>>

    @Query(
        "SELECT * FROM groups WHERE isLeft = 0 AND isChannel = 0 ORDER BY " +
            "CASE WHEN pinnedAtMs IS NULL THEN 1 ELSE 0 END, " +
            "pinnedAtMs DESC, lastMessageAtMs DESC"
    )
    suspend fun getGroups(): List<GroupEntity>

    @Query(
        "SELECT * FROM groups WHERE isLeft = 0 AND isChannel = 1 ORDER BY " +
            "CASE WHEN pinnedAtMs IS NULL THEN 1 ELSE 0 END, " +
            "pinnedAtMs DESC, lastMessageAtMs DESC"
    )
    fun observeChannels(): Flow<List<GroupEntity>>

    /**
     * Каналы, где я состою, — разовым списком. Нужен рассылке своего ранга:
     * подписчики канала это обычные узлы, и ранг им уходит так же, как
     * участникам группы (см. `PeerRankBroadcaster`).
     */
    @Query("SELECT * FROM groups WHERE isLeft = 0 AND isChannel = 1")
    suspend fun getChannels(): List<GroupEntity>

    // ── Окна для главного экрана ──────────────────────────────────────────
    // Главный экран берёт верхушку списка и досыпает по мере прокрутки,
    // поэтому в память не попадает больше, чем видно.

    @Query(
        "SELECT * FROM groups WHERE isLeft = 0 AND isChannel = 0 " +
            "ORDER BY CASE WHEN pinnedAtMs IS NULL THEN 1 ELSE 0 END, " +
            "pinnedAtMs DESC, lastMessageAtMs DESC LIMIT :limit"
    )
    fun observeGroupsWindow(limit: Int): Flow<List<GroupEntity>>

    @Query(
        "SELECT * FROM groups WHERE isLeft = 0 AND isChannel = 1 " +
            "ORDER BY CASE WHEN pinnedAtMs IS NULL THEN 1 ELSE 0 END, " +
            "pinnedAtMs DESC, lastMessageAtMs DESC LIMIT :limit"
    )
    fun observeChannelsWindow(limit: Int): Flow<List<GroupEntity>>

    /** Поиск по всей таблице, а не по загруженному окну. */
    @Query(
        "SELECT * FROM groups WHERE isLeft = 0 AND (" +
            "title LIKE '%' || :query || '%' OR lastMessagePreview LIKE '%' || :query || '%') " +
            "ORDER BY CASE WHEN pinnedAtMs IS NULL THEN 1 ELSE 0 END, " +
            "pinnedAtMs DESC, lastMessageAtMs DESC LIMIT :limit"
    )
    fun searchGroups(query: String, limit: Int): Flow<List<GroupEntity>>

    /** Мои ПУБЛИЧНЫЕ группы и каналы со ссылкой - их каталог рассылает
     *  контактам (раунд 154: закрытые в каталог не попадают - владелец
     *  увидел закрытую группу в поиске у участников). */
    @Query("SELECT * FROM groups WHERE ownerId = :ownerId AND isLeft = 0 AND inviteSlug != '' AND isPublic = 1")
    suspend fun getOwnPublishable(ownerId: String): List<GroupEntity>

    /**
     * Группы и каналы, в которые можно позвать человека: телефон в них состоит
     * и у записи есть пригласительный slug. Сортировка по названию - список
     * показывается человеку с поиском, а не по времени сообщений.
     */
    @Query(
        "SELECT * FROM groups WHERE isLeft = 0 AND inviteSlug != '' " +
            "ORDER BY title COLLATE NOCASE ASC"
    )
    fun observeInvitable(): Flow<List<GroupEntity>>

    @Query("SELECT * FROM groups WHERE id = :groupId")
    suspend fun getGroupById(groupId: String): GroupEntity?

    /** р249: убрать группу или канал в архив (строка и история целы). */
    @Query("UPDATE groups SET archived = :archived WHERE id = :groupId")
    suspend fun setArchived(groupId: String, archived: Boolean)

    /** р249: выключить звук до :untilMs (0 - включить обратно). */
    @Query("UPDATE groups SET mutedUntilMs = :untilMs WHERE id = :groupId")
    suspend fun setMutedUntil(groupId: String, untilMs: Long)

    /**
     * р250: медленный режим - сколько секунд участник ждёт между сообщениями
     * (0 - режим выключен). Ставит только тот, кто вправе менять информацию о
     * группе: проверка прав живёт в GroupRepository.
     */
    @Query("UPDATE groups SET slowModeSeconds = :seconds WHERE id = :groupId")
    suspend fun setSlowMode(groupId: String, seconds: Int)

    @Query("UPDATE groups SET quietHours = :schedule WHERE id = :groupId")
    suspend fun setQuietHours(groupId: String, schedule: String)

    /**
     * Настройки красной кнопки SOS: показывать ли, сколько тревожных
     * сообщений слать за нажатие и кто вправе нажимать. Проверка прав -
     * в GroupRepository; отметку последнего нажатия не трогаем.
     */
    @Query(
        "UPDATE groups SET sosEnabled = :enabled, sosMessageCount = :count, sosPressRole = :pressRole " +
            "WHERE id = :groupId"
    )
    suspend fun setSosSettings(groupId: String, enabled: Boolean, count: Int, pressRole: String)

    /** Свой текст тревожного сообщения SOS (пусто - текст по умолчанию). */
    @Query("UPDATE groups SET sosText = :text WHERE id = :groupId")
    suspend fun setSosText(groupId: String, text: String)

    /** Локальная отметка нажатия SOS этим телефоном (пауза от повторов). */
    @Query("UPDATE groups SET sosLastSentAtMs = :atMs WHERE id = :groupId")
    suspend fun setSosLastSentAt(groupId: String, atMs: Long)

    @Query("UPDATE groups SET memberListVisible = :visible WHERE id = :groupId")
    suspend fun setMemberListVisible(groupId: String, visible: Boolean)

    /** р249: звук выключен прямо сейчас (см. ChatDao.countMuted про COUNT(*)). */
    @Query("SELECT COUNT(*) FROM groups WHERE id = :groupId AND mutedUntilMs > :nowMs")
    suspend fun countMuted(groupId: String, nowMs: Long): Int

    @Query("SELECT * FROM groups WHERE id = :groupId")
    fun observeGroup(groupId: String): Flow<GroupEntity?>

    /**
     * ВАЖНО: ABORT, а не REPLACE.
     *
     * У group_members, group_topics, group_invites, group_join_requests и
     * group_message_stats внешний ключ на groups.id с ON DELETE CASCADE, а
     * INSERT OR REPLACE под капотом УДАЛЯЕТ старую строку группы. Вместе с ней
     * каскадом улетают все участники и все темы - группа остаётся, но пустая,
     * а владелец видит «вы не участник группы». Поэтому здесь ABORT: случайная
     * перезапись упадёт громко, а не тихо сотрёт данные.
     *
     * Обновлять поля существующей группы нужно точечными UPDATE ниже.
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertGroup(group: GroupEntity)

    /** Маска прав обычных участников. Только UPDATE: см. предупреждение у insertGroup. */
    @Query("UPDATE groups SET memberPermissions = :mask WHERE id = :groupId")
    suspend fun updateGroupMemberPermissions(groupId: String, mask: Long)

    /**
     * Обновить карточку группы по данным владельца - используется, когда
     * человек вошёл по ссылке и получил пакет GroupInfo. Только UPDATE:
     * перезапись строки стёрла бы участников и темы.
     */
    @Query(
        "UPDATE groups SET title = :title, about = :about, inviteSlug = :inviteSlug, " +
            "isPublic = :isPublic, topicsEnabled = :topicsEnabled WHERE id = :groupId"
    )
    suspend fun updateGroupFromOwner(
        groupId: String,
        title: String,
        about: String,
        inviteSlug: String,
        isPublic: Boolean,
        topicsEnabled: Boolean,
    )

    @Query("UPDATE groups SET title = :title, about = :about WHERE id = :groupId")
    suspend fun updateGroupProfile(groupId: String, title: String, about: String)

    @Query("UPDATE groups SET isPublic = :isPublic WHERE id = :groupId")
    suspend fun updateGroupVisibility(groupId: String, isPublic: Boolean)

    @Query("UPDATE group_invites SET requestApproval = :requestApproval WHERE groupId = :groupId AND slug = :slug AND revoked = 0 AND (expiresAtMs IS NULL OR expiresAtMs > :nowMs) AND (maxUses = 0 OR useCount < maxUses)")
    suspend fun updateActiveInviteApproval(groupId: String, slug: String, requestApproval: Boolean, nowMs: Long): Int

    /** Local visibility and an existing active primary invite must commit together. */
    @Transaction
    suspend fun changeGroupVisibility(groupId: String, actorId: String, isPublic: Boolean, nowMs: Long): Boolean {
        val group = getGroupById(groupId) ?: return false
        val actor = getMember(groupId, actorId) ?: return false
        if (group.isLeft || !GroupAuthority.canChangeVisibility(
                group.ownerId, actorId, actor.role, actor.permissions, actor.isBanned,
            )) return false
        updateGroupVisibility(groupId, isPublic)
        if (group.inviteSlug.isNotBlank()) updateActiveInviteApproval(groupId, group.inviteSlug, !isPublic, nowMs)
        return true
    }

    /** Serialize flat-topic creation against switching to topics, without replacing messages. */
    @Transaction
    suspend fun ensureFlatGroupTopic(groupId: String, actorId: String?, topicId: String, now: Long): String? {
        val group = getGroupById(groupId) ?: return null
        if (group.topicsEnabled) return null
        (getGeneralTopic(groupId) ?: getTopics(groupId).firstOrNull())?.let { return it.id }
        if (actorId.isNullOrBlank()) return null
        val member = getMember(groupId, actorId)
        val topic = GroupTopicEntity(id = topicId, groupId = groupId, name = "General", ownerId = actorId,
            ownerName = member?.displayName.orEmpty(), createdAtMs = now, isGeneral = true)
        return if (insertTopicIfAbsent(topic) == -1L) null else topic.id
    }

    /** Authorize and create/reuse General in the same Room transaction as the mode switch. */
    @Transaction
    suspend fun enableGroupTopics(groupId: String, actorId: String, newId: String, now: Long): TopicEnableResult? {
        val group = getGroupById(groupId) ?: return null
        val member = getMember(groupId, actorId) ?: return null
        if (group.isLeft || group.isChannel || !GroupAuthority.canManageTopics(
                group.ownerId, actorId, member.role, member.permissions, member.isBanned,
            )) return null
        var topic = getGeneralTopic(groupId) ?: getTopics(groupId).firstOrNull()
        if (group.topicsEnabled) return topic?.let { TopicEnableResult(it, false, false) }
        var created = false
        if (topic == null) {
            topic = GroupTopicEntity(id = newId, groupId = groupId, name = "General", ownerId = actorId,
                ownerName = member.displayName, createdAtMs = now, isGeneral = true)
            if (insertTopicIfAbsent(topic) == -1L) return null
            created = true
        } else if (!topic.isGeneral) {
            markTopicGeneral(topic.id)
            topic = topic.copy(isGeneral = true)
        }
        setTopicsEnabled(groupId)
        return TopicEnableResult(topic, true, created)
    }

    // Раунд 153: перевод группы «без тем» в обычную группу с темами.
    @Query("UPDATE groups SET topicsEnabled = 1 WHERE id = :groupId")
    suspend fun setTopicsEnabled(groupId: String)

    @Query("UPDATE groups SET topicsEnabled = :enabled WHERE id = :groupId")
    suspend fun updateTopicsEnabled(groupId: String, enabled: Boolean)

    /**
     * Смена владельца группы (передача прав или наследование после пропажи).
     * Только UPDATE: перезапись строки стёрла бы участников и темы каскадом.
     */
    @Query("UPDATE groups SET ownerId = :ownerId, ownerName = COALESCE((SELECT displayName FROM group_members " +
        "WHERE groupId = :groupId AND nodeId = :ownerId), '') WHERE id = :groupId")
    suspend fun updateGroupOwner(groupId: String, ownerId: String)

    @Query("UPDATE groups SET isLeft = 1, pinnedAtMs = NULL WHERE id = :groupId")
    suspend fun markLeft(groupId: String)

    /** Возврат в группу после одобрения заявки: снимает признак выхода. */
    @Query("UPDATE groups SET isLeft = 0 WHERE id = :groupId")
    suspend fun clearLeft(groupId: String)

    @Query(
        "UPDATE groups SET lastMessagePreview = :preview, lastMessageAtMs = :atMs " +
            "WHERE id = :groupId"
    )
    suspend fun updateGroupLastMessage(groupId: String, preview: String, atMs: Long)

    @Query("UPDATE groups SET unreadCount = unreadCount + 1 WHERE id = :groupId")
    suspend fun incrementGroupUnread(groupId: String)

    @Query("UPDATE groups SET unreadCount = 0 WHERE id = :groupId AND unreadCount <> 0")
    suspend fun resetGroupUnread(groupId: String)

    @Query(
        "UPDATE messages SET notificationPending = 0 WHERE chatId = :groupId AND channel = 'GROUP' " +
            "AND isFromMe = 0 AND notificationPending = 1 AND EXISTS (SELECT 1 FROM groups WHERE id = :groupId)"
    )
    suspend fun clearPendingGroupAlerts(groupId: String): Int

    /** Read and pending-alert state move together; later arrivals remain pending. */
    @Transaction
    suspend fun markGroupRead(groupId: String) {
        resetGroupUnread(groupId)
        clearPendingGroupAlerts(groupId)
    }

    /**
     * Счётчик группы = сумма непрочитанных по её темам.
     *
     * Прочитали одну тему - обнулять всю группу нельзя: в остальных темах
     * сообщения могли остаться непрочитанными. Поэтому после сброса темы
     * счётчик группы просто пересчитывается.
     */
    @Query("SELECT COALESCE(SUM(unreadCount), 0) FROM group_topics WHERE groupId = :groupId")
    suspend fun sumTopicUnread(groupId: String): Int

    @Query("UPDATE groups SET unreadCount = :count WHERE id = :groupId")
    suspend fun setGroupUnread(groupId: String, count: Int)

    @Query("UPDATE groups SET memberCount = :count WHERE id = :groupId")
    suspend fun updateMemberCount(groupId: String, count: Int)

    /**
     * Поднять счётчик до размера локальной таблицы, но не опускать: на
     * большом канале таблица участника заведомо неполная (владелец даёт
     * выборку соседей), а число подписчиков он присылает отдельно.
     */
    @Query(
        "UPDATE groups SET memberCount = MAX(memberCount, " +
            "(SELECT COUNT(*) FROM group_members WHERE groupId = :groupId AND isBanned = 0)) " +
            "WHERE id = :groupId"
    )
    suspend fun bumpMemberCount(groupId: String)

    // ── Участники ─────────────────────────────────────────────────────────────
    @Query("SELECT * FROM group_members WHERE groupId = :groupId AND isBanned = 0 ORDER BY joinedAtMs ASC")
    fun observeMembers(groupId: String): Flow<List<GroupMemberEntity>>

    /** Moderation view includes locally known bans so authorized admins can unban them. */
    @Query("SELECT * FROM group_members WHERE groupId = :groupId ORDER BY joinedAtMs ASC")
    fun observeModerationMembers(groupId: String): Flow<List<GroupMemberEntity>>

    @Query("SELECT * FROM group_members WHERE groupId = :groupId ORDER BY joinedAtMs ASC")
    suspend fun getModerationMembers(groupId: String): List<GroupMemberEntity>

    @Query("SELECT * FROM group_members WHERE groupId = :groupId AND isBanned = 0 ORDER BY joinedAtMs ASC")
    suspend fun getMembers(groupId: String): List<GroupMemberEntity>

    /**
     * Роли этого телефона во всех группах разом.
     *
     * Нужно главному экрану: раздел «Админ группы» показывается только тем,
     * кто группу создал или кого назначили администратором. Один запрос вместо
     * обхода всех групп.
     */
    @Query("SELECT * FROM group_members WHERE nodeId = :nodeId AND isBanned = 0")
    suspend fun getMyMemberships(nodeId: String): List<GroupMemberEntity>

    @Query("SELECT * FROM group_members WHERE groupId = :groupId AND nodeId = :nodeId")
    suspend fun getMember(groupId: String, nodeId: String): GroupMemberEntity?

    @Query("SELECT * FROM group_members WHERE groupId = :groupId AND nodeId = :nodeId")
    fun observeMember(groupId: String, nodeId: String): Flow<GroupMemberEntity?>

    @Query(
        "SELECT * FROM group_members WHERE groupId = :groupId AND role IN ('OWNER','ADMIN') " +
            "AND isBanned = 0 ORDER BY joinedAtMs ASC"
    )
    suspend fun getAdmins(groupId: String): List<GroupMemberEntity>

    @Query("SELECT COUNT(*) FROM group_members WHERE groupId = :groupId AND isBanned = 0")
    suspend fun countMembers(groupId: String): Int

    /**
     * В скольких общих сообществах состоят два узла (рой, этап 9). Файл
     * группы идёт напрямую от участника, с которым у меня может не быть ни
     * чата, ни контакта: пакет пускаем, если мы хотя бы в одной группе вместе.
     */
    @Query(
        "SELECT COUNT(*) FROM group_members a JOIN group_members b ON a.groupId = b.groupId " +
            "JOIN groups g ON g.id = a.groupId " +
            "WHERE a.nodeId = :me AND b.nodeId = :other AND a.isBanned = 0 AND b.isBanned = 0 " +
            "AND g.isLeft = 0 " +
            "AND (a.nodeId = g.ownerId OR a.role IN ('ADMIN','MEMBER')) " +
            "AND (b.nodeId = g.ownerId OR b.role IN ('ADMIN','MEMBER'))"
    )
    suspend fun countSharedGroups(me: String, other: String): Int

    /**
     * Владельцы и админы всех сообществ, где телефон состоит: ярус
     * «стабильные» в рое (им пакеты уходят раньше прочих незнакомцев).
     */
    @Query(
        "SELECT DISTINCT nodeId FROM group_members WHERE isBanned = 0 " +
            "AND role IN ('OWNER','ADMIN') " +
            "AND groupId IN (SELECT id FROM groups WHERE isLeft = 0)"
    )
    suspend fun getAllAdminIds(): List<String>

    /** Поиск участников по имени или идентификатору узла. */
    @Query(
        "SELECT * FROM group_members WHERE groupId = :groupId AND isBanned = 0 AND " +
            "(displayName LIKE '%' || :query || '%' OR nodeId LIKE '%' || :query || '%') " +
            "ORDER BY displayName ASC"
    )
    suspend fun searchMembers(groupId: String, query: String): List<GroupMemberEntity>

    @Query(
        "SELECT * FROM group_members WHERE groupId = :groupId AND " +
            "(displayName LIKE '%' || :query || '%' OR nodeId LIKE '%' || :query || '%') " +
            "ORDER BY displayName ASC"
    )
    suspend fun searchModerationMembers(groupId: String, query: String): List<GroupMemberEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMember(member: GroupMemberEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMemberIfAbsent(member: GroupMemberEntity): Long

    @Query("SELECT * FROM group_block_mutations WHERE groupId = :groupId AND nodeId = :nodeId")
    suspend fun getBlockMutation(groupId: String, nodeId: String): GroupBlockMutationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putBlockMutation(mutation: GroupBlockMutationEntity)

    @Query("DELETE FROM group_members WHERE groupId = :groupId AND nodeId = :nodeId")
    suspend fun deleteMember(groupId: String, nodeId: String)

    @Query("UPDATE group_members SET role = :role, permissions = :permissions WHERE groupId = :groupId AND nodeId = :nodeId")
    suspend fun updateMemberRole(groupId: String, nodeId: String, role: String, permissions: Long)

    @Query("UPDATE group_members SET permissions = :permissions WHERE groupId = :groupId AND nodeId = :nodeId")
    suspend fun updateMemberPermissions(groupId: String, nodeId: String, permissions: Long)

    @Query("UPDATE group_members SET isBanned = :banned WHERE groupId = :groupId AND nodeId = :nodeId")
    suspend fun updateMemberBanned(groupId: String, nodeId: String, banned: Boolean)

    // ── Темы ──────────────────────────────────────────────────────────────────
    @Query("SELECT * FROM group_topics WHERE groupId = :groupId ORDER BY lastMessageAtMs DESC, createdAtMs ASC")
    fun observeTopics(groupId: String): Flow<List<GroupTopicEntity>>

    @Query("SELECT * FROM group_topics WHERE groupId = :groupId ORDER BY lastMessageAtMs DESC, createdAtMs ASC")
    suspend fun getTopics(groupId: String): List<GroupTopicEntity>

    @Query("SELECT * FROM group_topics WHERE id = :topicId")
    suspend fun getTopicById(topicId: String): GroupTopicEntity?

    @Query("SELECT * FROM group_topics WHERE groupId = :groupId AND isGeneral = 1 LIMIT 1")
    suspend fun getGeneralTopic(groupId: String): GroupTopicEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTopic(topic: GroupTopicEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTopicIfAbsent(topic: GroupTopicEntity): Long

    @Query("UPDATE group_topics SET isGeneral = 1 WHERE id = :topicId")
    suspend fun markTopicGeneral(topicId: String)

    @Query("UPDATE group_topics SET name = :name WHERE id = :topicId")
    suspend fun renameTopic(topicId: String, name: String)

    // Раунд 260: смена значка темы (эмодзи/живой значок).
    @Query("UPDATE group_topics SET iconEmoji = :emoji WHERE id = :topicId")
    suspend fun updateTopicIcon(topicId: String, emoji: String)

    @Query("UPDATE group_topics SET isClosed = :closed WHERE id = :topicId")
    suspend fun updateTopicClosed(topicId: String, closed: Boolean)

    @Query(
        "UPDATE group_topics SET messageCount = messageCount + 1, " +
            "lastMessagePreview = :preview, lastMessageAtMs = :atMs WHERE id = :topicId"
    )
    suspend fun registerTopicMessage(topicId: String, preview: String, atMs: Long)

    @Query("UPDATE group_topics SET messageCount = MAX(0, messageCount - 1), " +
        "unreadCount = MIN(unreadCount, MAX(0, messageCount - 1)), " +
        "lastMessagePreview = :preview, lastMessageAtMs = :atMs WHERE id = :topicId")
    suspend fun refreshDeferredTopicAfterDelete(topicId: String, preview: String, atMs: Long)

    @Query("UPDATE group_topics SET unreadCount = unreadCount + 1 WHERE id = :topicId")
    suspend fun incrementTopicUnread(topicId: String)

    @Query("UPDATE group_topics SET unreadCount = 0 WHERE id = :topicId AND groupId = :groupId AND unreadCount <> 0")
    suspend fun resetTopicUnread(groupId: String, topicId: String)

    @Query(
        "UPDATE messages SET notificationPending = 0 WHERE chatId = :groupId AND topicId = :topicId AND channel = 'GROUP' " +
            "AND isFromMe = 0 AND notificationPending = 1 AND EXISTS " +
            "(SELECT 1 FROM group_topics WHERE id = :topicId AND groupId = :groupId)"
    )
    suspend fun clearPendingTopicAlerts(groupId: String, topicId: String): Int

    @Transaction
    suspend fun markTopicRead(groupId: String, topicId: String) {
        resetTopicUnread(groupId, topicId)
        clearPendingTopicAlerts(groupId, topicId)
    }

    @Query("DELETE FROM group_topics WHERE id = :topicId")
    suspend fun deleteTopic(topicId: String)

    @Query("SELECT COALESCE(SUM(messageCount), 0) FROM group_topics WHERE groupId = :groupId")
    suspend fun totalTopicMessages(groupId: String): Int

    // ── Заявки на вступление ──────────────────────────────────────────────────
    @Query("SELECT * FROM group_join_requests WHERE groupId = :groupId AND status = 'PENDING' ORDER BY requestedAtMs DESC")
    fun observePendingRequests(groupId: String): Flow<List<GroupJoinRequestEntity>>

    @Query("SELECT * FROM group_join_requests WHERE groupId = :groupId AND status = 'PENDING' ORDER BY requestedAtMs DESC")
    suspend fun getPendingRequests(groupId: String): List<GroupJoinRequestEntity>

    @Query("SELECT COUNT(*) FROM group_join_requests WHERE groupId = :groupId AND status = 'PENDING'")
    suspend fun countPendingRequests(groupId: String): Int

    @Query("SELECT * FROM group_join_requests WHERE groupId = :groupId AND nodeId = :nodeId")
    suspend fun getJoinRequest(groupId: String, nodeId: String): GroupJoinRequestEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertJoinRequest(request: GroupJoinRequestEntity)

    @Query("DELETE FROM group_join_requests WHERE groupId = :groupId AND nodeId = :nodeId")
    suspend fun deleteJoinRequest(groupId: String, nodeId: String)

    @Query(
        "UPDATE group_join_requests SET status = :status, decidedAtMs = :decidedAtMs, " +
            "decidedBy = :decidedBy WHERE groupId = :groupId AND nodeId = :nodeId"
    )
    suspend fun updateJoinRequestStatus(
        groupId: String,
        nodeId: String,
        status: String,
        decidedAtMs: Long,
        decidedBy: String,
    )

    /** Recheck authority and the displayed request version; commit membership and decision together. */
    @Transaction
    suspend fun decideLocalJoinRequest(groupId: String, actorId: String, nodeId: String,
        expectedRequestedAtMs: Long, approve: Boolean, now: Long): LocalJoinDecision? {
        val group = getGroupById(groupId) ?: return null
        val actor = getMember(groupId, actorId) ?: return null
        if (group.isLeft || !GroupAuthority.canInvite(group.ownerId, actorId, actor.role, actor.permissions, 0L, actor.isBanned)) return null
        val request = getJoinRequest(groupId, nodeId) ?: return null
        if (request.status != "PENDING" || request.requestedAtMs != expectedRequestedAtMs) return null
        if (approve) {
            val member = getMember(groupId, nodeId)
            if (member != null && !GroupAuthority.isActiveParticipant(group.ownerId, nodeId, member.role, member.isBanned)) return null
            if (member == null && insertMemberIfAbsent(GroupMemberEntity(groupId, nodeId,
                    displayName = request.displayName, role = GroupRole.MEMBER, joinedAtMs = now)) == -1L) return null
            refreshMemberCount(groupId)
        }
        updateJoinRequestStatus(groupId, nodeId, if (approve) "APPROVED" else "REJECTED", now, actorId)
        return LocalJoinDecision(getGroupById(groupId) ?: group, request)
    }

    /** Admit against a live open invite and reserve one use within the same transaction. */
    @Transaction
    suspend fun admitLocalOpenInvite(groupId: String, actorId: String, nodeId: String, slug: String,
        displayName: String, requestedAtMs: Long, now: Long): GroupEntity? {
        val group = getGroupById(groupId) ?: return null
        val actor = getMember(groupId, actorId) ?: return null
        if (group.isLeft || !GroupAuthority.canInvite(group.ownerId, actorId, actor.role, actor.permissions, 0L, actor.isBanned)) return null
        val member = getMember(groupId, nodeId)
        if (member != null) return null // Do not reset roles, bans or count a repeated admission.
        val previous = getJoinRequest(groupId, nodeId)
        if (previous != null && JoinRequestReplayPolicy.shouldIgnore(previous.status, requestedAtMs, previous.decidedAtMs, false)) return null
        if (consumeOpenInvite(groupId, slug, now) != 1) return null
        check(insertMemberIfAbsent(GroupMemberEntity(groupId, nodeId, displayName = displayName,
            role = GroupRole.MEMBER, joinedAtMs = now)) != -1L) { "member insertion raced" }
        insertJoinRequest(GroupJoinRequestEntity(groupId, nodeId, displayName = displayName,
            requestedAtMs = requestedAtMs, status = "APPROVED", decidedAtMs = now, decidedBy = actorId))
        refreshMemberCount(groupId)
        return getGroupById(groupId) ?: group
    }

    @Query("UPDATE group_invites SET useCount = useCount + 1 WHERE groupId = :groupId AND slug = :slug " +
        "AND revoked = 0 AND requestApproval = 0 AND (expiresAtMs IS NULL OR expiresAtMs > :now) " +
        "AND (maxUses <= 0 OR useCount < maxUses)")
    suspend fun consumeOpenInvite(groupId: String, slug: String, now: Long): Int

    // ── Ссылки-приглашения ────────────────────────────────────────────────────
    @Query("SELECT * FROM group_invites WHERE groupId = :groupId ORDER BY createdAtMs DESC")
    fun observeInvites(groupId: String): Flow<List<GroupInviteEntity>>

    @Query("SELECT * FROM group_invites WHERE groupId = :groupId ORDER BY createdAtMs DESC")
    suspend fun getInvites(groupId: String): List<GroupInviteEntity>

    @Query("SELECT * FROM group_invites WHERE slug = :slug")
    suspend fun getInviteBySlug(slug: String): GroupInviteEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertInvite(invite: GroupInviteEntity)

    @Query("UPDATE group_invites SET revoked = 1 WHERE groupId = :groupId AND slug = :slug AND revoked = 0")
    suspend fun markInviteRevoked(groupId: String, slug: String): Int

    @Query("DELETE FROM group_invites WHERE groupId = :groupId AND slug = :slug AND revoked = 1")
    suspend fun deleteRevokedInvite(groupId: String, slug: String): Int

    /** Recheck group membership, authority and link scope in the same transaction as the mutation. */
    @Transaction
    suspend fun manageInvite(groupId: String, actorId: String, slug: String, delete: Boolean): Int {
        val group = getGroupById(groupId) ?: return 0
        val actor = getMember(groupId, actorId) ?: return 0
        if (group.isLeft || !GroupAuthority.canManageInvites(
                group.ownerId, actorId, actor.role, actor.permissions, actor.isBanned,
            )) return 0
        return if (delete) deleteRevokedInvite(groupId, slug) else markInviteRevoked(groupId, slug)
    }

    @Query("UPDATE group_invites SET useCount = useCount + 1 WHERE slug = :slug")
    suspend fun registerInviteUse(slug: String)

    // ── Статистика для администраторов ────────────────────────────────────────
    @Query("SELECT * FROM group_message_stats WHERE groupId = :groupId AND topicId = :topicId AND dayKey = :dayKey")
    suspend fun getStat(groupId: String, topicId: String, dayKey: String): GroupMessageStatEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertStat(stat: GroupMessageStatEntity)

    @Query("SELECT * FROM group_message_stats WHERE groupId = :groupId AND topicId = '' ORDER BY dayKey DESC LIMIT :limit")
    suspend fun getGroupStats(groupId: String, limit: Int): List<GroupMessageStatEntity>

    /** Ограничение с обеих сторон: будущие/старые записи не вытесняют дни графика. */
    @Query(
        "SELECT * FROM group_message_stats WHERE groupId = :groupId AND topicId = '' " +
            "AND dayKey BETWEEN :fromDayKey AND :toDayKey ORDER BY dayKey ASC"
    )
    suspend fun getGroupStatsInRange(groupId: String, fromDayKey: String, toDayKey: String): List<GroupMessageStatEntity>

    /**
     * Как в ленте: первый обычный текст темы — пост, остальные — комментарии.
     * Пустая тема и APUIMGP1 (части фото/текста) не становятся публикациями.
     * Просмотры уже дедуплицированы парой topicId/viewerId; их сумма НЕ есть
     * число уникальных читателей канала. Агрегируем до JOIN, чтобы комментарии
     * и просмотры не умножали друг друга.
     */
    @Query(
        "SELECT t.id AS topicId, head.timestamp AS publishedAtMs, head.senderId AS authorId, " +
            "texts.textCount - 1 AS commentCount, COALESCE(views.viewCount, 0) AS viewCount " +
            "FROM group_topics AS t " +
            "JOIN (SELECT topicId, COUNT(*) AS textCount FROM messages " +
                "WHERE chatId = :groupId AND content NOT LIKE 'APUIMGP1:%' GROUP BY topicId) AS texts " +
                "ON texts.topicId = t.id " +
            "JOIN messages AS head ON head.id = (SELECT first.id FROM messages AS first " +
                "WHERE first.chatId = :groupId AND first.topicId = t.id " +
                "AND first.content NOT LIKE 'APUIMGP1:%' ORDER BY first.timestamp ASC, first.id ASC LIMIT 1) " +
            "LEFT JOIN (SELECT v.topicId, COUNT(*) AS viewCount FROM post_views AS v " +
                "JOIN group_topics AS vt ON vt.id = v.topicId WHERE vt.groupId = :groupId " +
                "GROUP BY v.topicId) AS views ON views.topicId = t.id " +
            "WHERE t.groupId = :groupId ORDER BY head.timestamp DESC, head.id DESC"
    )
    suspend fun getChannelPostStats(groupId: String): List<ChannelPostStatRow>

    @Query("SELECT * FROM group_message_stats WHERE groupId = :groupId AND topicId != '' ORDER BY dayKey DESC LIMIT :limit")
    suspend fun getTopicStats(groupId: String, limit: Int): List<GroupMessageStatEntity>

    /** Счётчик сообщений и активных отправителей за период — для карточки статистики. */
    @Query(
        "SELECT COALESCE(SUM(messageCount), 0) FROM group_message_stats " +
            "WHERE groupId = :groupId AND topicId = '' AND dayKey >= :fromDayKey"
    )
    suspend fun sumMessagesSince(groupId: String, fromDayKey: String): Int

    /** Непрочитанные группы и каналы — для вкладки «Не прочитано». */
    @Query(
        "SELECT * FROM groups WHERE isLeft = 0 AND unreadCount > 0 ORDER BY " +
            "CASE WHEN pinnedAtMs IS NULL THEN 1 ELSE 0 END, " +
            "pinnedAtMs DESC, lastMessageAtMs DESC"
    )
    fun observeUnreadGroups(): Flow<List<GroupEntity>>

    // ── Удаление группы ───────────────────────────────────────────────────────
    /**
     * Удалить группу. Дочерние строки (участники, темы, заявки, ссылки,
     * статистика) убираются сами: у их таблиц внешний ключ на groups(id)
     * с ON DELETE CASCADE. Сообщения чистит MessageDao.deleteGroupMessages.
     */
    @Query("DELETE FROM groups WHERE id = :groupId")
    suspend fun deleteGroup(groupId: String)

    // ── Служебное ─────────────────────────────────────────────────────────────
    /** Пересчёт memberCount из таблицы участников; вызывать после добавления/удаления. */
    @Transaction
    suspend fun refreshMemberCount(groupId: String) {
        updateMemberCount(groupId, countMembers(groupId))
    }
}
