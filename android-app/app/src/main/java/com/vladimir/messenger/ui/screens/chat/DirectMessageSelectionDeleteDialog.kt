package com.vladimir.messenger.ui.screens.chat

package com.vladimir.messenger.ui.screens.chat

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuTextAction

@Composable
internal fun DirectMessageSelectionDeleteDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    if (!visible) return
    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_delete_selected_title)) },
        text = { Text(stringResource(R.string.chat_delete_selected_body)) },
        confirmButton = {
            ApuTextAction(label = stringResource(R.string.channel_remove), onClick = onConfirm)
        },
        dismissButton = {
            ApuTextAction(label = stringResource(R.string.action_cancel), onClick = onDismiss)
        },
    )
}
