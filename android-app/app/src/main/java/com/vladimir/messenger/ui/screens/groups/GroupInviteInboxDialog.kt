package com.vladimir.messenger.ui.screens.groups

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.data.group.GroupInviteInboxStore
import com.vladimir.messenger.ui.components.ApuSettingsCard
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuTextAction

@Composable
internal fun GroupInviteInboxDialogHost(
    visible: Boolean,
    invites: List<GroupInviteInboxStore.Entry>,
    onDismiss: () -> Unit,
    onAccept: (GroupInviteInboxStore.Entry) -> Unit,
    onDecline: (String) -> Unit,
) {
    if (visible) GroupInviteInboxDialog(invites, onDismiss, onAccept, onDecline)
}

@Composable
internal fun GroupInviteInboxDialog(
    invites: List<GroupInviteInboxStore.Entry>,
    onDismiss: () -> Unit,
    onAccept: (GroupInviteInboxStore.Entry) -> Unit,
    onDecline: (String) -> Unit,
) {
    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.groups_incoming_invites)) },
        text = {
            if (invites.isEmpty()) {
                Text(stringResource(R.string.groups_no_incoming_invites))
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(invites, key = { it.id }) { entry ->
                        ApuSettingsCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                Text(
                                    entry.title.ifBlank {
                                        stringResource(if (entry.isChannel) R.string.contacts_channel else R.string.contacts_group)
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    stringResource(R.string.groups_invited_by, entry.senderName),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ApuTextAction(
                                        label = stringResource(R.string.groups_invite_decline),
                                        onClick = { onDecline(entry.id) },
                                        danger = true,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    ApuTextAction(
                                        label = stringResource(if (entry.isChannel) R.string.groups_invite_subscribe else R.string.groups_invite_join),
                                        onClick = { onAccept(entry) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            ApuTextAction(label = stringResource(R.string.action_done), onClick = onDismiss)
        },
    )
}
