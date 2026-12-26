package com.vladimir.messenger.ui.screens.groups

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.PeerContactActionsViewModel
import com.vladimir.messenger.ui.components.PeerProfileSheet
import com.vladimir.messenger.ui.components.rememberPeerOnline

@Composable
internal fun GroupPeerProfileDialog(
    state: GroupChatUiState,
    viewModel: GroupChatViewModel,
    peerActions: PeerContactActionsViewModel,
    onAddContact: (peerId: String, peerName: String) -> Unit,
    onOpenChat: (chatId: String, contactName: String, contactId: String) -> Unit,
) {
    val peerId = state.inspectedPeerId?.takeIf { it.isNotBlank() } ?: return
    val context = LocalContext.current
    val isSelf = state.me?.nodeId?.let { it == peerId } ?: true
    val peerName = state.inspectedPeerName.ifBlank {
        stringResource(R.string.member_fallback, peerId.takeLast(4))
    }
    val peerContactIds by peerActions.contactIds.collectAsStateWithLifecycle()
    PeerProfileSheet(
        name = peerName,
        contactId = peerId,
        isOnline = rememberPeerOnline(context, peerId),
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
        // Писать можно и постороннему участнику группы — без добавления в
        // контакты (владелец 2026-12-22: «сделай чтобы можно было написать»).
        messageEnabled = true,
        onAddContact = if (!isSelf) ({ onAddContact(peerId, peerName) }) else null,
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
