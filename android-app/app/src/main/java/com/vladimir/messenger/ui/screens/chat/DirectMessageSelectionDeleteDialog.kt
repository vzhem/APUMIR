package com.vladimir.messenger.ui.screens.chat

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.R
import com.vladimir.messenger.domain.model.Message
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

/**
 * Подтверждение удаления сообщения «у всех» (вынесено из гигантского
 * `ChatDetailScreen` ради потолка god-файла; поведение не менялось).
 */
@Composable
internal fun DeleteForAllConfirmDialog(
    target: Message?,
    onDismiss: () -> Unit,
    onConfirm: (Message) -> Unit,
) {
    target ?: return
    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_delete_for_all_title)) },
        text = { Text(stringResource(R.string.chat_delete_for_all_text)) },
        confirmButton = {
            ApuTextAction(
                label = stringResource(R.string.action_delete),
                onClick = { onConfirm(target) },
                danger = true,
            )
        },
        dismissButton = {
            ApuTextAction(label = stringResource(R.string.action_cancel), onClick = onDismiss)
        },
    )
}

/**
 * Подтверждение блокировки собеседника из меню чата (чёрный список):
 * действие меняет доставку, поэтому не одним нажатием.
 */
@Composable
internal fun BlockPeerConfirmDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    if (!visible) return
    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.blocklist_confirm_title)) },
        text = { Text(stringResource(R.string.blocklist_confirm_body)) },
        confirmButton = {
            ApuTextAction(label = stringResource(R.string.blocklist_block), onClick = onConfirm)
        },
        dismissButton = {
            ApuTextAction(label = stringResource(R.string.action_close), onClick = onDismiss)
        },
    )
}
