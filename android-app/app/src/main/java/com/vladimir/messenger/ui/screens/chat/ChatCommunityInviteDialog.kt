package com.vladimir.messenger.ui.screens.chat

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.R
import com.vladimir.messenger.data.local.dao.InvitableGroupForPeer
import com.vladimir.messenger.ui.components.ApuBubbleMutedColor
import com.vladimir.messenger.ui.components.ApuBubbleTextColor
import com.vladimir.messenger.ui.components.ApuPremiumCheckbox
import com.vladimir.messenger.ui.components.ApuSearchField
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuTextAction

@Composable
internal fun ChatCommunityInviteFlow(chatId: String, peerId: String, peerName: String, onDismiss: () -> Unit) {
    val vm: ChatCommunityInviteViewModel = hiltViewModel()
    // Владелец 2026-12-24: группы, где собеседник уже состоит, видны серыми.
    val groups by remember(peerId) { vm.availableFor(peerId) }.collectAsStateWithLifecycle<List<InvitableGroupForPeer>?>(null)
    val sending by vm.sending.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val context = LocalContext.current
    InviteCommunityDialog(peerName, groups, sending, error, onDismiss) { ids ->
        vm.send(chatId, peerId, ids) {
            Toast.makeText(context, context.getString(R.string.chat_invite_queued), Toast.LENGTH_SHORT).show()
            onDismiss()
        }
    }
}

@Composable
internal fun InviteCommunityDialog(
    peerName: String,
    groups: List<InvitableGroupForPeer>?,
    sending: Boolean,
    error: Boolean,
    onDismiss: () -> Unit,
    onSend: (List<String>) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(emptyList<String>()) }
    val shown = remember(groups, query) {
        groups?.filter { it.group.title.contains(query.trim(), ignoreCase = true) }.orEmpty()
    }
    ApuSettingsDialog(
        onDismissRequest = { if (!sending) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = !sending, dismissOnClickOutside = !sending),
        title = { Text(stringResource(R.string.contacts_invite_title, peerName)) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                ApuSearchField(query, { query = it }, stringResource(R.string.contacts_search_group), Modifier.fillMaxWidth())
                Text(stringResource(R.string.chat_invite_selection_count, selected.size, MAX_CHAT_COMMUNITY_INVITES),
                    modifier = Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
                when {
                    groups == null -> Text(stringResource(R.string.chat_invite_loading))
                    groups.isEmpty() -> Text(stringResource(R.string.contacts_no_invite_groups))
                    shown.isEmpty() -> Text(stringResource(R.string.contacts_nothing_found, query))
                    else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp).testTag("community-invite-list")) {
                        items(shown, key = { it.group.id }) { row ->
                            val group = row.group
                            // Владелец 2026-12-24: «такие группы должны быть видны
                            // серыми в которых абонент уже состоит» — строка
                            // видна, но выбрать её нельзя.
                            val member = row.peerIsMember
                            // Уже состоит — серая галочка, а не пустой квадрат (v653).
                            val checked = member || group.id in selected
                            val enabled = !sending && !member && (checked || selected.size < MAX_CHAT_COMMUNITY_INVITES)
                            val toggle = { if (!member) selected = toggleCommunitySelection(selected, group.id) }
                            Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = toggle).padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                ApuPremiumCheckbox(checked, { toggle() }, enabled = enabled)
                                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                                    Text(
                                        group.title.ifBlank { stringResource(if (group.isChannel) R.string.contacts_channel else R.string.contacts_group) },
                                        color = if (member) ApuBubbleMutedColor else ApuBubbleTextColor,
                                    )
                                    Text(
                                        if (member) {
                                            stringResource(R.string.chat_invite_already_member)
                                        } else {
                                            stringResource(if (group.isChannel) R.string.contacts_channel else R.string.contacts_group)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (member) ApuBubbleMutedColor else ApuBubbleTextColor,
                                    )
                                }
                            }
                        }
                    }
                }
                if (error) Text(stringResource(R.string.chat_invite_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            ApuTextAction(stringResource(R.string.contacts_send_in_apu), onClick = { onSend(selected) },
                enabled = !sending && selected.isNotEmpty())
        },
        dismissButton = { ApuTextAction(stringResource(R.string.action_cancel), onClick = onDismiss, enabled = !sending) },
    )
}
