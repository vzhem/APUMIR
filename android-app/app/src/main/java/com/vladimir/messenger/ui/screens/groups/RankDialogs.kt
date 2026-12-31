package com.vladimir.messenger.ui.screens.groups

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.data.group.TopicAccess
import com.vladimir.messenger.ui.components.ApuPremiumRadioButton
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuTextAction

/** Задача 84: выбор ранга участника (1..5, 5 - высший). */
@Composable
internal fun MemberRankDialog(
    memberName: String,
    currentRank: Int,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by remember { mutableIntStateOf(currentRank.coerceIn(1, 5)) }
    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.group_rank_set)) },
        text = {
            Column {
                Text(
                    stringResource(R.string.group_rank_pick_hint),
                    style = MaterialTheme.typography.bodySmall,
                )
                (1..5).forEach { rank ->
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .clickable { selected = rank }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ApuPremiumRadioButton(selected = selected == rank, onClick = { selected = rank })
                        Text(
                            stringResource(R.string.group_rank_label, rank),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (selected == rank) FontWeight.SemiBold else FontWeight.Normal,
                        )
                        if (selected == rank) {
                            Icon(
                                Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            ApuTextAction(
                label = stringResource(R.string.action_save),
                onClick = { onPick(selected) },
            )
        },
        dismissButton = {
            ApuTextAction(
                label = stringResource(R.string.action_cancel),
                onClick = onDismiss,
            )
        },
    )
}

/** Задача 84: минимальный ранг темы и режим для младших рангов. */
@Composable
internal fun TopicGateDialog(
    topicName: String,
    currentMinRank: Int,
    currentMode: Int,
    onPick: (Int, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var minRank by remember { mutableIntStateOf(currentMinRank.coerceIn(1, 5)) }
    var mode by remember { mutableIntStateOf(currentMode.coerceIn(0, 2)) }
    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.group_topic_gate)) },
        text = {
            Column {
                Text(
                    stringResource(R.string.group_topic_gate_hint),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    stringResource(R.string.group_topic_gate_min),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                )
                (1..5).forEach { rank ->
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .clickable { minRank = rank }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ApuPremiumRadioButton(selected = minRank == rank, onClick = { minRank = rank })
                        Text(
                            stringResource(R.string.group_rank_label, rank),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (minRank == rank) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
                val modes = listOf(
                    TopicAccess.HIDDEN to Pair(R.string.group_topic_mode_hidden, R.string.group_topic_mode_hidden_hint),
                    TopicAccess.LOCKED to Pair(R.string.group_topic_mode_locked, R.string.group_topic_mode_locked_hint),
                    TopicAccess.READONLY to Pair(R.string.group_topic_mode_readonly, R.string.group_topic_mode_readonly_hint),
                )
                modes.forEach { (value, labels) ->
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .clickable { mode = value }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ApuPremiumRadioButton(selected = mode == value, onClick = { mode = value })
                        Column {
                            Text(
                                stringResource(labels.first),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (mode == value) FontWeight.SemiBold else FontWeight.Normal,
                            )
                            Text(
                                stringResource(labels.second),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            ApuTextAction(
                label = stringResource(R.string.action_save),
                onClick = { onPick(minRank, mode) },
            )
        },
        dismissButton = {
            ApuTextAction(
                label = stringResource(R.string.action_cancel),
                onClick = onDismiss,
            )
        },
    )
}
