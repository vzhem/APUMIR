package com.vladimir.messenger.ui.screens.settings

import android.content.Intent
import android.widget.Toast
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.ApuPremiumIconTile
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuTextAction

/** Exit and in-app uninstall paths; Android owns uninstall flows started elsewhere. */
@Composable
internal fun SettingsExitDialogs(
    showLogoutDialog: Boolean,
    onLogoutDismiss: () -> Unit,
    showDeleteAppDialog: Boolean,
    onDeleteAppDismiss: () -> Unit,
    uiState: SettingsUiState,
    viewModel: SettingsViewModel,
    onProfileBackupClick: () -> Unit,
) {
    if (showLogoutDialog) {
        val nick = uiState.protectedNick
        ApuSettingsDialog(
            onDismissRequest = onLogoutDismiss,
            icon = { ApuPremiumIconTile(icon = Icons.Default.Logout, size = 34.dp, corner = 10.dp) },
            title = { Text(stringResource(R.string.settings_logout_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        buildString {
                            append(stringResource(R.string.settings_logout_body))
                            append("\n\n")
                            if (nick.isNullOrBlank()) {
                                append(stringResource(R.string.settings_logout_warning))
                            } else {
                                append(stringResource(R.string.profile_return_hint, nick))
                            }
                        },
                    )
                    when {
                        uiState.logoutBackupChecking -> Text(stringResource(R.string.logout_backup_checking))
                        uiState.logoutBackupStatus == null -> Text(stringResource(R.string.logout_backup_check_unavailable))
                        else -> {
                            val backupStatus = uiState.logoutBackupStatus!!
                            val savedDate = backupStatus.lastSavedAtMs.takeIf { it > 0L }?.let {
                                java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it))
                            }
                            val statusMessage = when {
                                !backupStatus.found -> R.string.logout_backup_missing
                                backupStatus.needsUpdate && savedDate == null -> R.string.logout_backup_date_unknown
                                backupStatus.needsUpdate -> R.string.logout_backup_stale
                                else -> R.string.logout_backup_fresh
                            }
                            Text(if (savedDate != null) stringResource(statusMessage, savedDate) else stringResource(statusMessage))
                            if (backupStatus.needsUpdate) {
                                ApuTextAction(
                                    label = stringResource(R.string.logout_backup_open_action),
                                    onClick = {
                                        onLogoutDismiss()
                                        onProfileBackupClick()
                                    },
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                ApuTextAction(
                    label = stringResource(
                        when {
                            uiState.logoutBackupChecking -> R.string.logout_backup_checking_action
                            uiState.logoutBackupStatus == null || uiState.logoutBackupStatus?.needsUpdate == true -> R.string.logout_without_fresh_backup
                            else -> R.string.action_logout
                        },
                    ),
                    onClick = { if (!uiState.logoutBackupChecking) viewModel.logout() },
                    danger = true,
                )
            },
            dismissButton = {
                ApuTextAction(label = stringResource(R.string.action_cancel), onClick = onLogoutDismiss)
            },
        )
    }

    if (showDeleteAppDialog) {
        val context = LocalContext.current
        ApuSettingsDialog(
            onDismissRequest = onDeleteAppDismiss,
            icon = { ApuPremiumIconTile(icon = Icons.Default.Delete, size = 34.dp, corner = 10.dp) },
            title = { Text(stringResource(R.string.settings_delete_app_title)) },
            text = { Text(stringResource(R.string.settings_delete_app_warning)) },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ApuTextAction(
                        label = stringResource(R.string.logout_backup_open_action),
                        onClick = {
                            onDeleteAppDismiss()
                            onProfileBackupClick()
                        },
                    )
                    ApuTextAction(
                        label = stringResource(R.string.settings_delete_app_continue),
                        onClick = {
                            onDeleteAppDismiss()
                            try {
                                context.startActivity(
                                    Intent(Intent.ACTION_DELETE).apply {
                                        data = android.net.Uri.parse("package:${context.packageName}")
                                    },
                                )
                            } catch (e: Exception) {
                                Log.w("SettingsExitDialogs", "system uninstall screen could not be opened: ${e.javaClass.simpleName}: ${e.message}")
                                Toast.makeText(
                                    context,
                                    R.string.settings_delete_app_unavailable,
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        },
                        danger = true,
                    )
                }
            },
            dismissButton = {
                ApuTextAction(label = stringResource(R.string.action_cancel), onClick = onDeleteAppDismiss)
            },
        )
    }
}
