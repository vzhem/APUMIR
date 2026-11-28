package com.vladimir.messenger.ui.screens.chat

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.repository.ChatRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
internal class ChatCommunityInviteViewModel @Inject constructor(
    private val groups: GroupDao,
    private val chats: ChatRepository,
) : ViewModel() {
    val available = groups.observeInvitable().flowOn(Dispatchers.IO)
        .stateIn<List<GroupEntity>?>(viewModelScope, SharingStarted.WhileSubscribed(0), null)
    private val _sending = MutableStateFlow(false)
    val sending = _sending.asStateFlow()
    private val _error = MutableStateFlow(false)
    val error = _error.asStateFlow()

    fun send(chatId: String, peerId: String, ids: List<String>, onDone: () -> Unit) {
        if (_sending.value) return
        _sending.value = true
        _error.value = false
        viewModelScope.launch {
            try {
                val accepted = withContext(Dispatchers.IO) {
                    if (ids.isEmpty() || ids.size > MAX_CHAT_COMMUNITY_INVITES || ids.distinct().size != ids.size) return@withContext false
                    val chat = chats.getChatById(chatId) ?: return@withContext false
                    if (peerId.isBlank() || chat.contactId != peerId) return@withContext false
                    val current = ids.mapNotNull { groups.getGroupById(it) }
                    val body = communityInviteText(ids, current) ?: return@withContext false
                    chats.sendMessage(chatId, peerId, body).isSuccess
                }
                if (accepted) onDone() else _error.value = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("ChatCommunityInvite", "Could not prepare or queue community invitation", error)
                _error.value = true
            } finally {
                _sending.value = false
            }
        }
    }
}
