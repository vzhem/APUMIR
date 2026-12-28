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
 * «Чёрный список» в разделе «Безопасность» (владелец, 2026-12-28).
 *
 * Карточка — строка со стрелкой: открывает отдельный подраздел со списком
 * (владелец попросил заходить внутрь, а не видеть всё на месте, v649).
 * Сами блокировки ставятся из профиля собеседника и меню чата.
 * Вынесено отдельным файлом: `SettingsScreen` на потолке god-файла.
 */
@Composable
internal fun BlocklistSettingsCard(onOpen: () -> Unit) {
    val entries by BlocklistStore.entries.collectAsStateWithLifecycle()

    ApuSettingsSectionTitle(stringResource(R.string.section_blocklist))
    SettingsCard {
        SettingsItem(
            icon = Icons.Default.PersonOff,
            title = stringResource(R.string.section_blocklist),
            subtitle = if (entries.isEmpty()) {
                stringResource(R.string.blocklist_empty_hint)
            } else {
                stringResource(R.string.blocklist_count, entries.size)
            },
            onClick = onOpen,
        )
    }
}

/** Подраздел «Чёрный список»: список заблокированных или пустое состояние. */
@Composable
internal fun BlocklistSectionContent() {
    val context = LocalContext.current
    val entries by BlocklistStore.entries.collectAsStateWithLifecycle()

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
