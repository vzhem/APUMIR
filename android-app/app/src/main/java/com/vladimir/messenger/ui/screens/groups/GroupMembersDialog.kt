package com.vladimir.messenger.ui.screens.groups

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import com.vladimir.messenger.data.textcolor.TextColorPalette
import com.vladimir.messenger.data.textcolor.TextColorSettingsStore
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.data.group.GroupRole
import com.vladimir.messenger.data.group.MemberSummary
import com.vladimir.messenger.ui.components.ApuBubbleMutedColor
import com.vladimir.messenger.ui.components.ApuBubbleTextColor
import com.vladimir.messenger.ui.components.ApuPremiumContentButton
import com.vladimir.messenger.ui.components.ApuPremiumChip
import com.vladimir.messenger.ui.components.ApuVipBadge
import com.vladimir.messenger.ui.components.ApuSearchField
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuTextAction
import com.vladimir.messenger.ui.components.DiagnosticsActionStyle
import com.vladimir.messenger.ui.components.PeerAvatar
import com.vladimir.messenger.ui.theme.AvatarStore
import java.text.Collator
import java.util.Locale

private enum class MembersFilter { ALL, ALPHABETICAL, VIP }

@Composable
internal fun GroupMembersDialog(
    members: List<MemberSummary>,
    canView: Boolean,
    ownerId: String = "",
    onDismiss: () -> Unit,
    onInvite: () -> Unit = {},
    vipNodeIds: Set<String> = emptySet(),
    onMemberClick: ((MemberSummary) -> Unit)? = null,
    /** Задача 84: бейдж ранга виден всем; смена - тем, кому можно (см. вызов). */
    onRankClick: ((MemberSummary) -> Unit)? = null,
    canAssignRanks: Boolean = false,
) {
    var query by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf(MembersFilter.ALL) }
    val russianCollator = remember { Collator.getInstance(Locale.forLanguageTag("ru")) }
    val normalizedVipIds = remember(vipNodeIds) { vipNodeIds.mapTo(mutableSetOf()) { it.lowercase() } }
    val avatars by AvatarStore.avatars.collectAsState()
    val colorContext = LocalContext.current
    val colorRevision by TextColorSettingsStore.revision.collectAsState()
    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.group_members_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ApuPremiumContentButton(
                    onClick = onInvite,
                    modifier = Modifier.fillMaxWidth(),
                    style = DiagnosticsActionStyle.PRIMARY,
                ) {
                    Icon(Icons.Filled.PersonAdd, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.contacts_invite_friend),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (!canView) {
                    Text(stringResource(R.string.group_members_hidden))
                } else {
                    ApuSearchField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = stringResource(R.string.group_members_search),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ApuPremiumChip(
                            label = stringResource(R.string.group_members_filter_all),
                            selected = selectedFilter == MembersFilter.ALL,
                            onClick = { selectedFilter = MembersFilter.ALL },
                        )
                        ApuPremiumChip(
                            label = stringResource(R.string.group_members_filter_alpha),
                            selected = selectedFilter == MembersFilter.ALPHABETICAL,
                            onClick = { selectedFilter = MembersFilter.ALPHABETICAL },
                        )
                        ApuPremiumChip(
                            label = stringResource(R.string.group_members_filter_vip),
                            selected = selectedFilter == MembersFilter.VIP,
                            onClick = { selectedFilter = MembersFilter.VIP },
                        )
                    }
                    val matching = members.filter { member ->
                        !member.isBanned && member.displayName.contains(query.trim(), ignoreCase = true) &&
                            (selectedFilter != MembersFilter.VIP || member.nodeId.lowercase() in normalizedVipIds)
                    }
                    val shown = if (selectedFilter == MembersFilter.ALPHABETICAL) {
                        matching.sortedWith(Comparator { left, right ->
                            russianCollator.compare(
                                left.displayName.ifBlank { left.nodeId },
                                right.displayName.ifBlank { right.nodeId },
                            )
                        })
                    } else {
                        matching
                    }
                    if (shown.isEmpty()) {
                        Text(
                            if (query.isBlank()) stringResource(R.string.group_members_empty)
                            else stringResource(R.string.group_members_not_found),
                        )
                    }
                    LazyColumn(
                        Modifier.heightIn(max = 400.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(shown, key = { it.nodeId }) { member ->
                            val isVip = member.nodeId.lowercase() in normalizedVipIds
                            Row(
                                modifier = if (onMemberClick != null && !member.isMe) {
                                    Modifier.fillMaxWidth().clickable { onMemberClick(member) }
                                } else {
                                    Modifier
                                },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PeerAvatar(
                                    name = member.displayName.ifBlank { member.nodeId.take(8) },
                                    avatarB64 = avatars[member.nodeId],
                                    size = 40.dp,
                                    vip = isVip,
                                    peerId = member.nodeId,
                                )
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    // Светлая подложка пузыря в любой теме: чернила
                                    // берём у неё, а не у ночной палитры (2026-11-18).
                                    val defaultMemberNameColor = ApuBubbleTextColor
                                    val memberNameColor = remember(member.nodeId, colorRevision, defaultMemberNameColor) {
                                        TextColorPalette.colorOr(
                                            TextColorSettingsStore.peerNameColor(colorContext, member.nodeId),
                                            defaultMemberNameColor,
                                        )
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            member.displayName.ifBlank { member.nodeId.take(8) },
                                            color = memberNameColor,
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (member.nodeId.lowercase() in normalizedVipIds) {
                                            Spacer(Modifier.width(6.dp))
                                            ApuVipBadge(compact = true)
                                        }
                                    }
                                    if (member.isMe) Text(stringResource(R.string.call_captions_you))
                                    // Задача 84/85: ранг виден всем; владельцу/админу с правом он подсвечен карандашом и тапается.
                                    val canChangeRank = canAssignRanks && onRankClick != null && !member.isMe && member.nodeId != ownerId
                                    Row(
                                        modifier = if (canChangeRank) Modifier.clickable { onRankClick?.invoke(member) } else Modifier,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            stringResource(R.string.group_rank_label, member.rank),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = if (canChangeRank) FontWeight.SemiBold else FontWeight.Normal,
                                            color = ApuBubbleMutedColor,
                                        )
                                        if (canChangeRank) {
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
                                    when {
                                        // Владелец - только записанный в ownerId группы:
                                        // устаревшая OWNER-метка бывшего владельца не
                                        // рисует второго владельца (владелец, 2026-12-22).
                                        member.nodeId == ownerId -> Text(stringResource(R.string.group_role_owner))
                                        member.role == GroupRole.OWNER -> Text(stringResource(R.string.group_role_admin))
                                        member.role == GroupRole.ADMIN -> Text(stringResource(R.string.group_role_admin))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            ApuTextAction(
                label = stringResource(R.string.action_close),
                onClick = onDismiss,
            )
        },
    )
}

/** First step after «Пригласить друга»: choose an in-APU or external share. */
@Composable
internal fun GroupInviteMethodDialog(
    onDismiss: () -> Unit,
    onInApu: () -> Unit,
    onExternal: () -> Unit,
) {
    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.contacts_invite_friend)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    stringResource(R.string.group_invite_choose_method),
                    color = ApuBubbleMutedColor,
                )
                ApuPremiumContentButton(
                    onClick = onInApu,
                    modifier = Modifier.fillMaxWidth(),
                    style = DiagnosticsActionStyle.PRIMARY,
                ) {
                    Icon(Icons.Filled.Send, contentDescription = null)
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.contacts_send_in_apu),
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            stringResource(R.string.invite_send_apu_hint),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                ApuPremiumContentButton(
                    onClick = onExternal,
                    modifier = Modifier.fillMaxWidth(),
                    style = DiagnosticsActionStyle.GLASS,
                ) {
                    Icon(Icons.Filled.Share, contentDescription = null)
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.contacts_other_app),
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            stringResource(R.string.group_invite_external_hint),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        },
        confirmButton = {
            ApuTextAction(
                label = stringResource(R.string.action_cancel),
                onClick = onDismiss,
            )
        },
    )
}
