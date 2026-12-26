package com.vladimir.messenger.ui.screens.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.PeerProfileSheet
import com.vladimir.messenger.ui.components.StoryViewerDialog

/** Profile and story overlays for a one-to-one chat, kept out of the feed screen. */
@Composable
internal fun DirectPeerProfileDialogs(
    visible: Boolean,
    uiState: ChatDetailUiState,
    viewModel: ChatDetailViewModel,
    contactId: String,
    contactName: String,
    isContact: Boolean,
    onDismiss: () -> Unit,
    onAddContact: (peerId: String, peerName: String) -> Unit,
    onRename: (contactId: String, currentName: String) -> Unit,
    onCall: (contactId: String, contactName: String) -> Unit,
) {
    val context = LocalContext.current
    val storiesStore by com.vladimir.messenger.data.story.StoryStore.items.collectAsStateWithLifecycle()
    var showStories by remember(contactId) { mutableStateOf(false) }
    val peerStories = remember(storiesStore, contactId) {
        com.vladimir.messenger.data.story.StoryStore.active()
            .filter { it.authorId == contactId && !it.mine }
            .sortedBy { it.createdAtMs }
    }

    if (visible) {
        PeerProfileSheet(
            name = contactName,
            contactId = contactId,
            isOnline = uiState.isContactOnline,
            vip = uiState.peerVip || uiState.selfVip,
            rankQualified = uiState.peerRankQualified,
            showRankLine = true,
            username = uiState.contactUsername,
            heartCount = uiState.heartCount,
            heartMine = uiState.heartMine,
            onHeartClick = if (contactId.startsWith("pk_")) {
                { viewModel.onHeartClick(contactId) }
            } else {
                null
            },
            antiRatingCount = uiState.antiRatingCount,
            antiRatingWarning = uiState.antiRatingWarning,
            antiRatingUntilMs = uiState.antiRatingUntilMs,
            antiRatingMine = uiState.antiRatingMine,
            onAntiRatingClick = if (contactId.startsWith("pk_") && !uiState.isSelfChat) {
                { viewModel.onAntiRatingClick(contactId) }
            } else {
                null
            },
            isContact = isContact,
            isSelf = uiState.isSelfChat,
            // We are already in this peer's chat, so writing does not require
            // adding the peer to contacts first.
            messageEnabled = !uiState.isSelfChat,
            onAddContact = if (contactId.isNotBlank() && !uiState.isSelfChat) {
                {
                    onDismiss()
                    onAddContact(contactId, contactName)
                }
            } else {
                null
            },
            onMessage = if (contactId.isNotBlank() && !uiState.isSelfChat) {
                onDismiss
            } else {
                null
            },
            onStoryClick = if (peerStories.isNotEmpty()) {
                {
                    onDismiss()
                    showStories = true
                }
            } else {
                null
            },
            onDismiss = onDismiss,
            onRename = if (contactId.isNotBlank()) {
                {
                    onDismiss()
                    onRename(contactId, contactName)
                }
            } else {
                null
            },
            onCall = if (contactId.startsWith("pk_") && uiState.canCall) {
                {
                    onDismiss()
                    onCall(contactId, contactName)
                }
            } else {
                null
            },
            onCopyId = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.grp_node), contactId))
                Toast.makeText(context, context.getString(R.string.toast_copied), Toast.LENGTH_SHORT).show()
            },
        )
    }

    if (showStories && peerStories.isNotEmpty()) {
        StoryViewerDialog(
            stories = peerStories,
            onDismiss = { showStories = false },
            onReact = viewModel::reactToStory,
            onComment = viewModel::commentOnStory,
            onStoryShown = viewModel::onStoryShown,
        )
    }
}
