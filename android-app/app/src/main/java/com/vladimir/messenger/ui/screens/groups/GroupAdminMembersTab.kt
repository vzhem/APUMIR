package com.vladimir.messenger.ui.screens.groups

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.data.group.GroupPermissions
import com.vladimir.messenger.data.group.GroupRole
import com.vladimir.messenger.data.group.MemberSummary
import com.vladimir.messenger.data.textcolor.TextColorPalette
import com.vladimir.messenger.data.textcolor.TextColorSettingsStore
import com.vladimir.messenger.ui.components.ApuBubble
import com.vladimir.messenger.ui.components.ApuBubbleMutedColor
import com.vladimir.messenger.ui.components.ApuBubbleTextColor
import com.vladimir.messenger.ui.components.ApuPremiumButton
import com.vladimir.messenger.ui.components.ApuPremiumSwitch
import com.vladimir.messenger.ui.components.ApuSearchField
import com.vladimir.messenger.ui.components.ApuSettingsDivider
import com.vladimir.messenger.ui.components.ApuVipBadge
import com.vladimir.messenger.ui.components.DiagnosticsActionStyle
import com.vladimir.messenger.ui.components.PeerAvatar
import com.vladimir.messenger.ui.components.apuVipNameStyle

/**
 * Вкладка «Участники» админки группы — вынесена из [GroupAdminScreen]
 * отдельным файлом по шву (правило god-файлов: новый код пишем рядом, а не
 * внутрь уже большого экрана).
 *
 * Здесь же живёт кнопка «Разослать темы и состав заново» и подпись под ней:
 * сама досылка теперь автоматическая ([com.vladimir.messenger.data.group.GroupInfoResync]),
 * а ручная осталась как «сделать сейчас».
 */
@Composable
internal fun MembersTab(
    isOwner: Boolean,
    allMembers: List<MemberSummary>,
    members: List<MemberSummary>,
    /** Узлы-элита: кольцо и знак VIP у участников. */
    vipNodeIds: Set<String>,
    query: String,
    onQueryChange: (String) -> Unit,
    onToggleAdmin: (String, Boolean) -> Unit,
    onTogglePermission: (String, Long, Boolean) -> Unit,
    onSetRank: ((String, Int) -> Unit)? = null,
    canAssignRanks: Boolean = false,
    onBlock: (String, Boolean) -> Unit,
    onResync: () -> Unit,
    /**
     * Подпись «последняя рассылка …»: досылка «темы и состав» идёт сама, и
     * администратор видит, что она уже была, а не гадает, нужно ли жать кнопку.
     * null — ещё не рассылали.
     */
    lastResyncLabel: String? = null,
) {
    val canResync = isOwner || allMembers.any {
        it.isMe && !it.isBanned && it.role == GroupRole.ADMIN
    }
    Column(modifier = Modifier.fillMaxSize()) {
        // Досылка «карточка группы, темы и состав» идёт сама (GroupInfoResync):
        // адресно по просьбе участника и тихими проходами не чаще раза в
        // несколько часов. Кнопка осталась для «надо прямо сейчас», а подпись
        // под ней показывает, что автоматика уже сделала. Обычному участнику
        // этот блок не показываем: рассылка - дело администратора.
        if (canResync) {
            ApuBubble(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                ApuPremiumButton(label = stringResource(R.string.admin_resync), onClick = onResync, style = DiagnosticsActionStyle.GLASS)
                if (lastResyncLabel != null) {
                    Text(
                        lastResyncLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = ApuBubbleMutedColor,
                    )
                }
            }
        }
        ApuSearchField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = stringResource(R.string.admin_search_placeholder),
            modifier = Modifier.fillMaxWidth().padding(12.dp),
        )
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            items(members, key = { it.nodeId }) { member ->
                MemberRow(
                    isOwner = isOwner,
                    allMembers = allMembers,
                    member = member,
                    vip = member.nodeId.lowercase() in vipNodeIds,
                    onToggleAdmin = { onToggleAdmin(member.nodeId, member.role != GroupRole.ADMIN) },
                    onTogglePermission = { flag, enabled -> onTogglePermission(member.nodeId, flag, enabled) },
                    onSetRank = onSetRank?.let { set -> { rank -> set(member.nodeId, rank) } },
                    canAssignRanks = canAssignRanks,
                    onBlock = { onBlock(member.nodeId, true) },
                    onUnblock = { onBlock(member.nodeId, false) },
                )
                ApuSettingsDivider(startPadding = 16.dp)
            }
        }
    }
}

@Composable
internal fun MemberRow(
    isOwner: Boolean,
    allMembers: List<MemberSummary>,
    member: MemberSummary,
    /** Участник из элиты: кольцо вокруг аватарки и знак VIP у имени. */
    vip: Boolean = false,
    onToggleAdmin: () -> Unit,
    onTogglePermission: (Long, Boolean) -> Unit,
    onSetRank: ((Int) -> Unit)? = null,
    canAssignRanks: Boolean = false,
    onBlock: () -> Unit,
    onUnblock: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val textColorRevision by TextColorSettingsStore.revision.collectAsState()
    val textColorContext = LocalContext.current
    LaunchedEffect(Unit) { TextColorSettingsStore.initialize(textColorContext) }
    // Владелец 2026-11-18 (тёмная тема, «Участники»): имена VIP читались, а у
    // обычных участников имени не было вовсе. Строка лежит в `ApuBubble`, а он
    // светло-слоновый в любой теме, тогда как `colorScheme.onSurface` ночью
    // почти белый - белое на белом. Поэтому по умолчанию берём чернила самого
    // пузыря (`ApuBubbleTextColor`, он же `LocalContentColor`) - они одинаковы
    // днём и ночью. Цвет, выбранный пользователем, по-прежнему главнее.
    val defaultMemberNameColor = if (vip) Color(0xFF8A5F00) else ApuBubbleTextColor
    val memberNameColor = remember(member.nodeId, textColorRevision, defaultMemberNameColor) {
        TextColorPalette.colorOr(
            TextColorSettingsStore.peerNameColor(textColorContext, member.nodeId),
            defaultMemberNameColor,
        )
    }

    ApuBubble(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Аватарка участника: у элиты — в объёмном золотом кольце.
                val memberAvatars by com.vladimir.messenger.ui.theme.AvatarStore.avatars
                    .collectAsState()
                PeerAvatar(
                    name = member.displayName.ifBlank { member.nodeId },
                    avatarB64 = memberAvatars[member.nodeId],
                    vip = vip,
                    size = 40.dp, peerId = member.nodeId,
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            member.displayName.ifBlank { member.nodeId },
                            style = com.vladimir.messenger.ui.components.apuVipNameStyle(
                                MaterialTheme.typography.titleMedium, vip,
                            ),
                            fontWeight = FontWeight.Medium,
                            color = memberNameColor,
                        )
                        if (vip) {
                            Spacer(Modifier.width(6.dp))
                            ApuVipBadge(compact = true)
                        }
                    }
                    Text(
                        when (member.role) {
                            GroupRole.OWNER -> stringResource(R.string.admin_role_owner)
                            GroupRole.ADMIN -> stringResource(R.string.admin_role_admin)
                            else -> stringResource(R.string.admin_role_member)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = ApuBubbleMutedColor,
                    )
                }
            }
            val canManageAdmin = if (member.role == GroupRole.ADMIN) {
                GroupAdminPolicy.canEditAdmin(isOwner, allMembers, member)
            } else {
                GroupAdminPolicy.canPromoteMember(isOwner, allMembers, member)
            }
            val canRestrict = GroupAdminPolicy.canRestrictMember(isOwner, allMembers, member)
            val canUnban = GroupAdminPolicy.canUnbanMember(isOwner, allMembers, member)
            // Задача 84: ранг виден всем; менять — владелец и админы с правом (не себе, не владельцу).
            var rankDialog by remember { mutableStateOf(false) }
            val canSetRank = canAssignRanks && onSetRank != null && !member.isMe &&
                allMembers.firstOrNull { it.nodeId == member.nodeId }?.let { it.role != GroupRole.OWNER } != false
            Row(
                modifier = Modifier.padding(top = 4.dp)
                    .then(if (canSetRank) Modifier.clickable { rankDialog = true } else Modifier),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.group_rank_label, member.rank),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (canSetRank) FontWeight.SemiBold else FontWeight.Normal,
                    color = ApuBubbleMutedColor,
                )
                if (canSetRank) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        Icons.Filled.Edit,
                        contentDescription = stringResource(R.string.group_rank_edit),
                        modifier = Modifier.size(12.dp),
                        tint = ApuBubbleMutedColor,
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        stringResource(R.string.group_rank_edit),
                        style = MaterialTheme.typography.labelSmall,
                        color = ApuBubbleMutedColor,
                    )
                }
            }
            if (rankDialog && onSetRank != null) {
                MemberRankDialog(
                    memberName = member.displayName,
                    currentRank = member.rank,
                    onPick = { rank -> onSetRank(rank); rankDialog = false },
                    onDismiss = { rankDialog = false },
                )
            }
            if (canManageAdmin || canRestrict || canUnban) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                ) {
                    if (canManageAdmin) {
                        ApuPremiumButton(
                            label = stringResource(R.string.admin_perms),
                            onClick = { expanded = !expanded },
                            style = DiagnosticsActionStyle.GLASS,
                            modifier = if (canRestrict) Modifier.weight(1f) else Modifier.fillMaxWidth(),
                        )
                    }
                    if (canRestrict) {
                        ApuPremiumButton(
                            label = stringResource(R.string.admin_exclude),
                            onClick = onBlock,
                            style = DiagnosticsActionStyle.DANGER,
                            modifier = if (canManageAdmin || canUnban) Modifier.weight(1f) else Modifier.fillMaxWidth(),
                        )
                    }
                    if (canUnban) {
                        ApuPremiumButton(
                            label = stringResource(R.string.admin_unban),
                            onClick = onUnblock,
                            style = DiagnosticsActionStyle.GLASS,
                            modifier = if (canManageAdmin || canRestrict) Modifier.weight(1f) else Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            if (expanded && member.role == GroupRole.ADMIN &&
                GroupAdminPolicy.canEditAdmin(isOwner, allMembers, member)
            ) {
                ApuSettingsDivider(startPadding = 16.dp)
                Text(stringResource(R.string.admin_perms_title), style = MaterialTheme.typography.labelLarge)
                GroupPermissions.Admin.entries.forEach { entry ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.title)
                            Text(
                                entry.hint,
                                style = MaterialTheme.typography.bodySmall,
                                color = ApuBubbleMutedColor,
                            )
                        }
                        ApuPremiumSwitch(
                            checked = GroupPermissions.has(member.permissions, entry.flag),
                            enabled = GroupAdminPolicy.canTogglePermission(isOwner, allMembers, member, entry.flag),
                            onCheckedChange = { onTogglePermission(entry.flag, it) },
                        )
                    }
                }
            } else if (expanded && member.role == GroupRole.MEMBER &&
                GroupAdminPolicy.canPromoteMember(isOwner, allMembers, member)
            ) {
                ApuSettingsDivider(startPadding = 16.dp)
                ApuPremiumButton(
                    label = stringResource(R.string.admin_make_admin),
                    onClick = onToggleAdmin,
                    style = DiagnosticsActionStyle.GLASS,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

