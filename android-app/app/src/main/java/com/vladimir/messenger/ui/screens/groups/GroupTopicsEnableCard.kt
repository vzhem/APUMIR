package com.vladimir.messenger.ui.screens.groups

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.ApuBubble
import com.vladimir.messenger.ui.components.ApuBubbleMutedColor
import com.vladimir.messenger.ui.components.ApuPremiumSwitch
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuTextAction

@Composable
internal fun GroupTopicsEnableCard(allowed: Boolean, pending: Boolean, onConfirm: () -> Unit) {
    var showConfirmation by remember(allowed) { mutableStateOf(false) }
    ApuBubble {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = androidx.compose.ui.Modifier.weight(1f)) {
                Text(stringResource(R.string.admin_topics_title), fontWeight = FontWeight.Medium)
                Text(stringResource(R.string.admin_topics_hint), style = MaterialTheme.typography.bodySmall, color = ApuBubbleMutedColor)
            }
            ApuPremiumSwitch(checked = false, enabled = allowed && !pending, onCheckedChange = { showConfirmation = true })
        }
    }
    if (showConfirmation && allowed && !pending) {
        ApuSettingsDialog(
            onDismissRequest = { showConfirmation = false },
            title = { Text(stringResource(R.string.admin_topics_title)) },
            text = { Text(stringResource(R.string.admin_topics_confirm_body)) },
            confirmButton = { ApuTextAction(label = stringResource(R.string.action_confirm), onClick = { showConfirmation = false; onConfirm() }) },
            dismissButton = { ApuTextAction(label = stringResource(R.string.action_cancel), onClick = { showConfirmation = false }) },
        )
    }
}
