package com.vladimir.messenger.ui.screens.chat

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.data.block.BlocklistStore
import com.vladimir.messenger.ui.components.ApuBubble
import com.vladimir.messenger.ui.components.ApuBubbleMutedColor
import com.vladimir.messenger.ui.components.ApuTextAction

/**
 * Плашка вместо поля ввода, когда собеседник в чёрном списке: честно
 * объясняет, почему писать нельзя, и даёт снять блокировку в один тап.
 * История переписки при этом остаётся на месте (владелец, 2026-12-28).
 */
@Composable
internal fun BlockedComposerNotice(contactId: String) {
    val context = LocalContext.current
    ApuBubble(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Default.Block,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.blocklist_chat_notice),
                style = MaterialTheme.typography.bodyMedium,
                color = ApuBubbleMutedColor,
                modifier = Modifier.weight(1f),
            )
            ApuTextAction(
                label = stringResource(R.string.blocklist_unblock),
                onClick = { BlocklistStore.unblock(context, contactId) },
            )
        }
    }
}
