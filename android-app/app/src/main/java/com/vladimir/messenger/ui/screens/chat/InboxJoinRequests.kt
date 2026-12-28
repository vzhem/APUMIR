package com.vladimir.messenger.ui.screens.chat

import com.vladimir.messenger.data.group.GroupAuthority
import com.vladimir.messenger.data.local.dao.PendingJoinRow

/**
 * Заявка на вступление из вкладки «Заявки» главного экрана: человек,
 * группа и его записка. Решение по ней принимает тот же [GroupAuthority],
 * что и экран администрирования группы.
 */
data class InboxJoinRequest(
    val groupId: String,
    val groupTitle: String,
    val isChannel: Boolean,
    val nodeId: String,
    val displayName: String,
    val note: String,
    val requestedAtMs: Long,
)

/**
 * Оставить только заявки, которые этот телефон вправе решить сам.
 *
 * Зеркало условий `GroupDao.resolveJoin`: я участник строки (иначе решать
 * некому), не вышел из группы, заявку подал не я и не владелец группы, и
 * у меня есть право приглашать (`canManageInvites`: владелец либо
 * администратор с битом INVITE_USERS, не забаненный). Вкладка «Заявки»
 * и её бейдж считаются по этому списку, поэтому фильтр обязан совпадать
 * с тем, что реально примет база.
 */
internal fun decidableJoinRequests(
    rows: List<PendingJoinRow>,
    me: String,
): List<InboxJoinRequest> {
    if (me.isBlank()) return emptyList()
    return rows.filter { row ->
        row.myRole != null &&
            !row.groupIsLeft &&
            row.nodeId != row.ownerId &&
            row.nodeId != me &&
            GroupAuthority.canManageInvites(
                row.ownerId, me, row.myRole,
                row.myPermissions ?: 0L, row.myBanned ?: false,
            )
    }.map { row ->
        InboxJoinRequest(
            groupId = row.groupId,
            groupTitle = row.groupTitle,
            isChannel = row.isChannel,
            nodeId = row.nodeId,
            displayName = row.displayName,
            note = row.note,
            requestedAtMs = row.requestedAtMs,
        )
    }
}
