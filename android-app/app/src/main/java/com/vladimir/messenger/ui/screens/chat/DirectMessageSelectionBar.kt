package com.vladimir.messenger.ui.screens.chat

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.ApuBubbleCard
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuSettingsDangerColor
import com.vladimir.messenger.ui.components.ApuTextAction

@Composable
internal fun DirectMessageSelectionBar(
    selectedCount: Int,
    onClear: () -> Unit,
    onShare: () -> Unit,
    onDeleteConfirmed: () -> Unit,
) {
    var confirmDelete by remember { mutableStateOf(false) }
    if (selectedCount > 0) {
        ApuBubbleCard(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            premium = 6.dp,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClear, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.channel_clear_selection))
                }
                Text(
                    stringResource(R.string.ch_selected_n, selectedCount),
                    modifier = Modifier.weight(1f),
                    fontWeight = FontWeight.Bold,
                )
                IconButton(onClick = onShare, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Share, contentDescription = stringResource(R.string.channel_share_selected))
                }
                IconButton(onClick = { confirmDelete = true }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.channel_delete_selected), tint = ApuSettingsDangerColor)
                }
            }
        }
    }
    if (confirmDelete) {
        ApuSettingsDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.chat_delete_selected_title)) },
            text = { Text(stringResource(R.string.chat_delete_selected_body)) },
            confirmButton = {
                ApuTextAction(
                    label = stringResource(R.string.channel_remove),
                    onClick = {
                        confirmDelete = false
                        onDeleteConfirmed()
                    },
                )
            },
            dismissButton = {
                ApuTextAction(label = stringResource(R.string.action_cancel), onClick = { confirmDelete = false })
            },
        )
    }
}
