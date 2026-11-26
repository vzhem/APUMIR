package com.vladimir.messenger.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.R
import com.vladimir.messenger.data.swarm.ServerMode
import com.vladimir.messenger.ui.components.ApuPremiumChoiceRow
import com.vladimir.messenger.ui.components.ApuSettingsCard

/** The user-facing choice between a light client and an always-on swarm server. */
@Composable
fun PhoneBackgroundModeCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val serverMode = ServerMode.enabled.collectAsStateWithLifecycle().value

    ApuSettingsCard(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_background_mode_title),
                style = MaterialTheme.typography.titleSmall,
            )
            ApuPremiumChoiceRow(
                title = stringResource(R.string.settings_mode_automatic),
                subtitle = stringResource(R.string.settings_mode_automatic_body),
                selected = !serverMode,
                onClick = { ServerMode.set(context, false) },
            )
            ApuPremiumChoiceRow(
                title = stringResource(R.string.settings_i_am_server),
                subtitle = stringResource(R.string.settings_mode_server_body),
                selected = serverMode,
                onClick = { ServerMode.set(context, true) },
            )
        }
    }
}
