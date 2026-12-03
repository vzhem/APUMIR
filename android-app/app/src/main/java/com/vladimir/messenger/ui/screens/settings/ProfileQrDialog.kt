package com.vladimir.messenger.ui.screens.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuTextAction
import com.vladimir.messenger.util.ProfileQrLink
import com.vladimir.messenger.util.QrCodeGenerator

@Composable
internal fun ProfileQrDialog(inviteLink: String, onDismiss: () -> Unit) {
    val webLink = remember(inviteLink) { ProfileQrLink.fromInvite(inviteLink) }
    val bitmap = remember(webLink) { webLink?.let { QrCodeGenerator.generateQrCode(it) } }
    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_my_qr)) },
        text = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (webLink != null && bitmap != null) {
                    Image(bitmap.asImageBitmap(), stringResource(R.string.settings_qr_desc), Modifier.size(280.dp))
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.profile_qr_install_hint), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    Text(webLink, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(stringResource(R.string.profile_qr_unavailable), style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { ApuTextAction(label = stringResource(R.string.action_close), onClick = onDismiss) },
    )
}
