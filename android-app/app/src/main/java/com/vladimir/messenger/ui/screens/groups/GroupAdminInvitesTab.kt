package com.vladimir.messenger.ui.screens.groups

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.data.group.InviteSummary
import com.vladimir.messenger.ui.components.ApuBubble
import com.vladimir.messenger.ui.components.ApuBubbleMutedColor
import com.vladimir.messenger.ui.components.ApuPremiumButton
import com.vladimir.messenger.ui.components.ApuPremiumCheckbox
import com.vladimir.messenger.ui.components.ApuPremiumSwitch
import com.vladimir.messenger.ui.components.DiagnosticsActionStyle
import com.vladimir.messenger.util.AppShare
import com.vladimir.messenger.util.QrCodeGenerator
import kotlinx.coroutines.delay

@Composable
internal fun InvitesTab(
    invites: List<InviteSummary>,
    groupId: String,
    groupTitle: String,
    isChannel: Boolean,
    isPublic: Boolean,
    canManage: Boolean,
    onCreate: (Boolean) -> Unit,
    onRevoke: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    // No address or QR is revealed after management rights have been removed.
    if (!canManage) return
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            ApuBubble {
                var needsApproval by remember(groupId, isPublic) { mutableStateOf(!isPublic) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.admin_approval_only), fontWeight = FontWeight.Medium)
                        Text(
                            if (needsApproval) stringResource(R.string.admin_by_link_request)
                            else stringResource(R.string.admin_by_link_direct),
                            style = MaterialTheme.typography.bodySmall,
                            color = ApuBubbleMutedColor,
                        )
                    }
                    ApuPremiumSwitch(checked = needsApproval, onCheckedChange = { needsApproval = it })
                }
                ApuPremiumButton(
                    label = stringResource(R.string.chat_create_link),
                    onClick = { onCreate(needsApproval) },
                    style = DiagnosticsActionStyle.PRIMARY,
                )
                if (!isPublic) Text(
                    stringResource(R.string.admin_private_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = ApuBubbleMutedColor,
                )
            }
        }
        items(invites, key = { it.slug }) { invite ->
            InviteCard(invite, groupTitle, isChannel, { onRevoke(invite.slug) }, { onDelete(invite.slug) })
        }
    }
}

@Composable
private fun InviteCard(
    invite: InviteSummary,
    groupTitle: String,
    isChannel: Boolean,
    onRevoke: () -> Unit,
    onDelete: () -> Unit,
) {
    var now by remember(invite.slug) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(invite.slug, invite.expiresAtMs, invite.revoked, invite.maxUses, invite.useCount) {
        while (true) {
            now = System.currentTimeMillis()
            val expiry = invite.expiresAtMs
            val untilExpiry = if (expiry != null && expiry > now) expiry - now else 60_000L
            delay(untilExpiry.coerceIn(1L, 60_000L))
        }
    }
    val active = invite.isActiveAt(now)
    val bitmap = remember(invite.link, active) { if (active) QrCodeGenerator.generateQrCode(invite.link) else null }
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var attachApk by remember(invite.slug) { mutableStateOf(true) }

    ApuBubble {
        Column {
            Row {
                Column(modifier = Modifier.weight(1f)) {
                    if (active) {
                        SelectionContainer { Text(invite.shareLink, style = MaterialTheme.typography.bodyMedium) }
                        Spacer(Modifier.height(4.dp))
                    }
                    Text(
                        buildString {
                            append(if (invite.requestApproval) stringResource(R.string.ga_invite_request) else stringResource(R.string.ga_invite_direct))
                            append(stringResource(R.string.ga_invite_uses)).append(invite.useCount)
                            if (invite.maxUses > 0) append("/").append(invite.maxUses)
                            when {
                                invite.revoked -> append(stringResource(R.string.ga_invite_revoked))
                                invite.expiresAtMs != null && invite.expiresAtMs <= now -> append(stringResource(R.string.ga_invite_expired))
                                invite.maxUses > 0 && invite.useCount >= invite.maxUses -> append(stringResource(R.string.ga_invite_limit_reached))
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = ApuBubbleMutedColor,
                    )
                }
                if (active) {
                    Spacer(Modifier.width(12.dp))
                    if (bitmap != null) Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.admin_qr_desc),
                        modifier = Modifier.size(120.dp),
                    ) else Text(
                        stringResource(R.string.admin_qr_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = ApuBubbleMutedColor,
                    )
                }
            }
            if (active) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clip(RoundedCornerShape(14.dp))
                        .clickable { attachApk = !attachApk }.padding(horizontal = 4.dp),
                ) {
                    ApuPremiumCheckbox(checked = attachApk, onCheckedChange = { attachApk = it })
                    Text(stringResource(R.string.contacts_attach_apk), style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(4.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (active) {
                    ApuPremiumButton(
                        label = stringResource(R.string.action_copy),
                        onClick = { if (invite.isActive) clipboard.setText(AnnotatedString(invite.shareLink)) },
                        style = DiagnosticsActionStyle.GLASS,
                        modifier = Modifier.weight(1f),
                    )
                    ApuPremiumButton(
                        label = stringResource(R.string.admin_share),
                        onClick = { if (invite.isActive) AppShare.shareGroupInvite(context, groupTitle, invite.shareLink, isChannel, attachApk) },
                        style = DiagnosticsActionStyle.GLASS,
                        modifier = Modifier.weight(1f),
                    )
                }
                ApuPremiumButton(
                    label = stringResource(if (invite.revoked) R.string.action_delete else R.string.admin_revoke),
                    onClick = if (invite.revoked) onDelete else onRevoke,
                    style = DiagnosticsActionStyle.DANGER,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
