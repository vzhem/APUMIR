package com.vladimir.messenger.ui.components

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R

/** Compact common actions for a multi-selection in a group or channel. */
@Composable
internal fun BulkSelectionActionBar(
    selectedCount: Int,
    onClear: () -> Unit,
    onCopy: () -> Unit,
    onForwardToApu: () -> Unit,
    onShareExternally: () -> Unit,
    onDelete: () -> Unit,
) {
    ApuBubbleCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 4.dp),
        premium = 6.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClear, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.channel_clear_selection))
            }
            Text(
                text = stringResource(R.string.ch_selected_n, selectedCount),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = ApuBubbleTextColor,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onCopy, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Default.ContentCopy,
                    contentDescription = stringResource(R.string.channel_copy_selected),
                    tint = ApuBubbleAccentColor,
                )
            }
            IconButton(onClick = onForwardToApu, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Default.Send,
                    contentDescription = stringResource(R.string.chat_forward_selected_apu),
                    tint = ApuBubbleAccentColor,
                )
            }
            IconButton(onClick = onShareExternally, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Default.Share,
                    contentDescription = stringResource(R.string.channel_share_selected),
                    tint = ApuBubbleAccentColor,
                )
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = stringResource(R.string.channel_delete_selected),
                    tint = ApuSettingsDangerColor,
                )
            }
        }
    }
}

/** Open the Android chooser with the selected plain-text content. */
internal fun shareSelectedText(context: Context, text: String, chooserTitle: String) {
    if (text.isBlank()) return
    val intent = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(intent, chooserTitle))
}
