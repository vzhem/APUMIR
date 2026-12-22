package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity

/** Send only the authority-controlled role/mask rows that changed or are owner-authored. */
internal suspend fun publishGroupAuthorityRoster(
    groupId: String,
    members: List<GroupMemberEntity>,
    owner: Boolean,
    currentNodeId: String?,
    newcomer: String?,
    adminsChanged: Boolean,
    changedId: String?,
    broadcast: suspend (groupId: String, envelope: String) -> Unit,
    deliver: suspend (groupId: String, envelope: String, recipient: String) -> Unit,
    group: GroupEntity? = null,
) {
    // Владелец 2026-12-22: новичок видит SOS-кнопку, хотя она выключена.
    // Досылка снимка настроек новичку идёт ПОЛЮБОМУ (до ранних return ниже):
    // запрос ростера приходит после durable-членства - здесь чинятся и гонка
    // «настройки раньше решения о приёме», и их полная потеря.
    if (group != null && !newcomer.isNullOrBlank() && newcomer != currentNodeId) {
        deliverGroupSettingsSnapshot(groupId, group, newcomer, deliver)
    }
    val roles = members.filter {
        !it.isBanned && (it.nodeId == changedId || (owner && it.role == GroupRole.ADMIN))
    }.filter { it.role != GroupRole.OWNER }.mapNotNull {
        val mask = if (it.role == GroupRole.ADMIN) {
            GroupPermissions.validatedAdminAuthorityMask(it.permissions) ?: return@mapNotNull null
        } else {
            0L
        }
        GroupWire.RosterEntry(it.nodeId, it.displayName, it.role, mask)
    }
    if (roles.isEmpty()) return

    if (!adminsChanged && (newcomer.isNullOrBlank() || newcomer == currentNodeId)) return
    for (packet in GroupAuthorityWire.buildPackets(groupId, roles)) {
        if (adminsChanged) broadcast(groupId, packet)
        if (!newcomer.isNullOrBlank() && newcomer != currentNodeId) {
            deliver(groupId, packet, newcomer)
        }
    }
}
