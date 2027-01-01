package com.vladimir.messenger.ui.screens.channels

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.PeerContactActionsViewModel
import com.vladimir.messenger.ui.components.PeerProfileSheet

@Composable
internal fun ChannelPeerProfileDialog(
    state: ChannelUiState,
    viewModel: ChannelViewModel,
    peerActions: PeerContactActionsViewModel,
    onAddContact: (peerId: String, peerName: String) -> Unit,
    onOpenChat: (chatId: String, contactName: String, contactId: String) -> Unit,
) {
    val peerId = state.inspectedPeerId?.takeIf { it.isNotBlank() } ?: return
    val context = LocalContext.current
    val isSelf = state.myId.isBlank() || state.myId == peerId
    val peerName = state.inspectedPeerName.ifBlank {
        stringResource(R.string.member_fallback, peerId.takeLast(4))
    }
    val peerContactIds by peerActions.contactIds.collectAsStateWithLifecycle()
    PeerProfileSheet(
        name = peerName,
        contactId = peerId,
        // Настоящее присутствие, как в группах и в карточке лидера: раньше
        // здесь стояло `true`, и карточка всегда писала «в сети» (владелец
        // 2026-12-22: «показывает что он в сети хотя он не в сети»).
        isOnline = com.vladimir.messenger.ui.components.rememberPeerOnline(context, peerId),
        vip = peerId.lowercase() in state.vipNodeIds,
        heartCount = state.inspectedPeerHearts,
        heartMine = state.inspectedPeerHeartMine,
        onHeartClick = if (!isSelf) ({ viewModel.togglePeerHeart(peerId) }) else null,
        antiRatingCount = state.inspectedPeerAntiCount,
        antiRatingWarning = state.inspectedPeerAntiWarning,
        antiRatingUntilMs = state.inspectedPeerAntiUntilMs,
        antiRatingMine = state.inspectedPeerAntiMine,
        onAntiRatingClick = if (!isSelf) ({ viewModel.togglePeerAntiRating(peerId) }) else null,
        onDismiss = viewModel::closePeerProfile,
        isContact = peerId in peerContactIds,
        isSelf = isSelf,
        onAddContact = if (!isSelf) ({ onAddContact(peerId, peerName) }) else null,
        // Писать можно и постороннему автору канала — без добавления в
        // контакты (то же правило, что в группе: владелец 2026-12-22).
        messageEnabled = true,
        onMessage = if (!isSelf) ({
            peerActions.openChat(peerId, peerName) { chat ->
                viewModel.closePeerProfile()
                onOpenChat(chat.id, chat.contactName, chat.contactId)
            }
        }) else null,
        onCopyId = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.grp_node), peerId))
            Toast.makeText(context, context.getString(R.string.toast_copied), Toast.LENGTH_SHORT).show()
        },
    )
}
