package com.vladimir.messenger.ui.screens.chat

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.ApuPremiumContentButton
import com.vladimir.messenger.ui.components.DiagnosticsActionStyle
import com.vladimir.messenger.ui.components.HintBubble
import com.vladimir.messenger.ui.components.HintBubbleMutedColor
import com.vladimir.messenger.ui.components.HintBubbleTextColor

/**
 * Пустое состояние главного списка. Раньше жил в `ChatListScreen.kt`
 * (потолок god-файла) — вынесен в соседний файл того же пакета.
 */
@Composable
internal fun EmptyChatList(
    isSearchActive: Boolean,
    onAddContact: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Раунд 48: пустое состояние тоже в пузыре HintBubble - на обоях и в ночной
    // теме текст цвета onSurfaceVariant читался плохо.
    HintBubble(
        modifier = modifier.padding(32.dp),
    ) {
        if (isSearchActive) {
            Icon(
                Icons.Default.SearchOff,
                contentDescription = null,
                modifier = Modifier.size(64.dp),
                tint     = HintBubbleMutedColor,
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                stringResource(R.string.chat_nothing_found),
                style = MaterialTheme.typography.titleMedium,
                color = HintBubbleTextColor,
            )
        } else {
            Icon(
                Icons.Default.Forum,
                contentDescription = null,
                modifier = Modifier.size(80.dp),
                tint     = HintBubbleMutedColor,
            )
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                stringResource(R.string.chat_no_chats),
                style     = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color     = HintBubbleTextColor,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                stringResource(R.string.chat_add_contact_hint),
                style     = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color     = HintBubbleMutedColor,
            )
            Spacer(modifier = Modifier.height(24.dp))
            ApuPremiumContentButton(
                onClick = onAddContact,
                style = DiagnosticsActionStyle.PRIMARY,
            ) {
                Icon(Icons.Default.PersonAdd, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.chat_add_contact))
            }
        }
    }
}

/**
 * Пустая ручная папка на главном экране (задача 58): объявление говорит, что
 * сюда можно добавить контакт, группу или канал, и даёт три кнопки создания
 * под ним; уже имеющиеся чаты кладутся сюда из их меню («В папку…») или
 * кнопкой «+» на этой вкладке.
 */
@Composable
internal fun EmptyFolderChats(
    onAddContact: () -> Unit,
    onCreateGroup: () -> Unit,
    onCreateChannel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    HintBubble(
        modifier = modifier.padding(32.dp),
    ) {
        Icon(
            Icons.Default.FolderOpen,
            contentDescription = null,
            modifier = Modifier.size(72.dp),
            tint = HintBubbleMutedColor,
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            stringResource(R.string.folder_empty_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            color = HintBubbleTextColor,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            stringResource(R.string.folder_empty_hint),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = HintBubbleMutedColor,
        )
        Spacer(modifier = Modifier.height(20.dp))
        ApuPremiumContentButton(
            onClick = onAddContact,
            style = DiagnosticsActionStyle.PRIMARY,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Default.PersonAdd, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.chat_add_contact))
        }
        Spacer(modifier = Modifier.height(10.dp))
        ApuPremiumContentButton(
            onClick = onCreateGroup,
            style = DiagnosticsActionStyle.GLASS,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Default.Group, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.chat_new_group))
        }
        Spacer(modifier = Modifier.height(10.dp))
        ApuPremiumContentButton(
            onClick = onCreateChannel,
            style = DiagnosticsActionStyle.GLASS,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Default.Campaign, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.chat_new_channel))
        }
    }
}
