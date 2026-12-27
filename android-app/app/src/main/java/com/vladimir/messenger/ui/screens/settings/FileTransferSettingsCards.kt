package com.vladimir.messenger.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.R
import com.vladimir.messenger.data.file.FileRetentionSettings
import com.vladimir.messenger.data.group.GroupHistorySettings
import com.vladimir.messenger.data.swarm.StoragePolicy
import com.vladimir.messenger.ui.components.ApuPremiumButton
import com.vladimir.messenger.ui.components.ApuPremiumSwitch
import com.vladimir.messenger.ui.components.ApuSettingsCard
import com.vladimir.messenger.ui.components.ApuSettingsDivider
import com.vladimir.messenger.ui.components.ApuSettingsItem
import com.vladimir.messenger.ui.components.ApuSettingsSectionTitle
import com.vladimir.messenger.ui.components.DiagnosticsActionStyle

/**
 * Карточки раздела «Передача файлов», вынесенные из SettingsScreen по шву
 * «очистка и место»: экран остаётся списком, а правило безопасной уборки копий
 * обновления живёт рядом с данным, которые оно показывает.
 */
@Composable
internal fun FileTransferSettingsCards(
    viewModel: SettingsViewModel,
    onOpenLibrary: () -> Unit = {},
) {
    RetentionSettingsCard()
    ApuSettingsCard(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        ApuSettingsItem(
            icon = Icons.Default.Delete,
            title = stringResource(R.string.settings_stop_stuck),
            subtitle = stringResource(R.string.settings_stop_stuck_hint),
            onClick = viewModel::onCancelStalledTransfers,
        )
        ApuSettingsDivider()
        ApuSettingsItem(
            icon = Icons.Default.CleaningServices,
            title = stringResource(R.string.settings_clear_done),
            subtitle = stringResource(R.string.settings_clear_done_hint),
            onClick = viewModel::onPurgeCompletedTransfers,
        )
        ApuSettingsDivider()
        ApuSettingsItem(
            icon = Icons.Default.PhotoLibrary,
            title = stringResource(R.string.settings_open_library_title),
            subtitle = stringResource(R.string.settings_open_library_hint),
            onClick = onOpenLibrary,
        )
    }
    UpdateStorageCard(viewModel)
    ApuSettingsSectionTitle(stringResource(R.string.section_seeding))
    SeedingDashboardCard()
}

@Composable
private fun UpdateStorageCard(viewModel: SettingsViewModel) {
    val report by viewModel.updateStorageReport.collectAsStateWithLifecycle()
    val busy by viewModel.updateStorageBusy.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.refreshUpdateStorage() }

    ApuSettingsCard(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        ApuSettingsItem(
            icon = Icons.Default.Storage,
            title = stringResource(R.string.storage_update_title),
            subtitle = stringResource(R.string.storage_update_hint),
        )
        val snapshot = report
        if (snapshot == null) {
            Text(
                stringResource(R.string.settings_counting_space),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            )
        } else {
            Text(
                stringResource(
                    R.string.storage_update_installed,
                    StoragePolicy.format(snapshot.installedApkBytes),
                    StoragePolicy.format(snapshot.extractedNativeBytes),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
            )
            Text(
                stringResource(
                    R.string.storage_update_copies,
                    StoragePolicy.format(snapshot.updateCopyBytes),
                    StoragePolicy.format(snapshot.encryptedUpdateBytes),
                    StoragePolicy.format(snapshot.seedPlaintextBytes),
                    StoragePolicy.format(snapshot.receivedUpdatePlaintextBytes),
                    StoragePolicy.format(snapshot.installHandoffBytes),
                    StoragePolicy.format(snapshot.publicDownloadBytes),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
            )
            Text(
                stringResource(R.string.storage_update_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            )
        }
        ApuPremiumButton(
            label = stringResource(R.string.storage_update_clean),
            icon = Icons.Default.CleaningServices,
            style = DiagnosticsActionStyle.QUIET,
            enabled = !busy,
            progress = busy,
            onClick = viewModel::onCleanUpdateStorage,
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        )
    }
}

/**
 * Два переключателя владельца (2026-12-27): вечное хранение полученных файлов
 * и загрузка старой истории групп при вступлении. Карточка самодостаточна,
 * как DeliveryAssuranceCard: состояние читает/пишет напрямую, без вьюмодели.
 */
@Composable
private fun RetentionSettingsCard() {
    val context = LocalContext.current
    var keepForever by remember {
        mutableStateOf(FileRetentionSettings.keepCompletedForever(context))
    }
    var loadHistory by remember {
        mutableStateOf(GroupHistorySettings.enabled(context))
    }

    ApuSettingsCard(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.settings_keep_forever_title),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                )
                ApuPremiumSwitch(
                    checked = keepForever,
                    onCheckedChange = { value ->
                        FileRetentionSettings.setKeepCompletedForever(context, value)
                        keepForever = value
                    },
                )
            }
            Text(
                text = stringResource(R.string.settings_keep_forever_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ApuSettingsDivider()
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.settings_load_history_title),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                )
                ApuPremiumSwitch(
                    checked = loadHistory,
                    onCheckedChange = { value ->
                        GroupHistorySettings.setEnabled(context, value)
                        loadHistory = value
                    },
                )
            }
            Text(
                text = stringResource(R.string.settings_load_history_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
