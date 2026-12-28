package com.vladimir.messenger.ui.screens.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PersonOff
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.R
import com.vladimir.messenger.data.block.BlocklistStore
import com.vladimir.messenger.ui.components.ApuBubbleMutedColor
import com.vladimir.messenger.ui.components.ApuSettingsDivider
import com.vladimir.messenger.ui.components.ApuSettingsSectionTitle
import com.vladimir.messenger.ui.components.ApuTextAction

/**
 * Карточка «Чёрный список» раздела «Безопасность» (владелец, 2026-12-28).
 *
 * Сами блокировки ставятся из профиля собеседника и меню чата; здесь —
 * список и снятие в одном месте. Вынесена отдельным файлом: `SettingsScreen`
 * на потолке god-файла.
 */
@Composable
internal fun BlocklistSettingsCard() {
    val context = LocalContext.current
    val entries by BlocklistStore.entries.collectAsStateWithLifecycle()

    ApuSettingsSectionTitle(stringResource(R.string.section_blocklist))
    SettingsCard {
        if (entries.isEmpty()) {
            SettingsItem(
                icon = Icons.Default.PersonOff,
                title = stringResource(R.string.blocklist_empty_title),
                subtitle = stringResource(R.string.blocklist_empty_hint),
            )
        } else {
            entries.forEachIndexed { index, entry ->
                if (index > 0) ApuSettingsDivider()
                val blockedAt = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault())
                    .format(java.util.Date(entry.blockedAtMs))
                SettingsItem(
                    icon = Icons.Default.PersonOff,
                    title = entry.displayName.ifBlank { entry.nodeId },
                    subtitle = stringResource(R.string.blocklist_blocked_at, blockedAt),
                    trailingContent = {
                        ApuTextAction(
                            label = stringResource(R.string.blocklist_unblock),
                            onClick = { BlocklistStore.unblock(context, entry.nodeId) },
                        )
                    },
                )
            }
            ApuSettingsDivider()
            Text(
                text = stringResource(R.string.blocklist_note),
                fontSize = 12.sp,
                color = ApuBubbleMutedColor,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}
