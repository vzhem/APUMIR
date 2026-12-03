package com.vladimir.messenger.ui.screens.chat

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.ApuActionBubble

/** Local deletion is available for either author; remote deletion only for the sender. */
@Composable
internal fun DirectMessageDeletionActions(isFromMe: Boolean, onDeleteForMe: () -> Unit, onDeleteForAll: () -> Unit) {
    ApuActionBubble(stringResource(R.string.chat_delete_for_me), Icons.Filled.Delete, destructive = true, onClick = onDeleteForMe)
    if (isFromMe) {
        ApuActionBubble(stringResource(R.string.chat_delete_for_all), Icons.Filled.Delete, destructive = true, onClick = onDeleteForAll)
    }
}
