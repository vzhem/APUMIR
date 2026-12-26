package com.vladimir.messenger.ui.screens.chat

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.dao.InvitableGroupForPeer
import com.vladimir.messenger.data.repository.ChatRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
internal class ChatCommunityInviteViewModel @Inject constructor(
    private val groups: GroupDao,
    private val chats: ChatRepository,
) : ViewModel() {

    /**
     * Группы, куда можно позвать ИМЕННО этого собеседника. Те, где он уже
     * состоит (или забанен), в список не попадают — владелец 2026-12-24:
     * «Нужно чтобы нельзя было пригласить в группы которые абонент уже состоит».
     * Поток холодный и адресный: диалог зовёт его с адресом контакта и
     * запоминает через remember(peerId). Тип nullable (сам поток null не
     * отдаёт): у collectAsStateWithLifecycle один типовой параметр T, и
     * начальное значение «ещё грузится» — null — требует Flow<List<…>?>.
     * Строки с peerIsMember = true показываются серыми и не выбираются.
     */
    fun availableFor(peerId: String): Flow<List<InvitableGroupForPeer>?> =
        groups.observeInvitableFor(peerId.trim()).flowOn(Dispatchers.IO)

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
                    // Диалог уже не показывает группы, где собеседник состоит;
                    // здесь та же проверка на случай, если состав изменился,
                    // пока диалог был открыт. Молча пропускаем — как группы
                    // без пригласительной ссылки.
                    val current = ids.mapNotNull { groups.getGroupById(it) }
                        .filter { groups.getMember(it.id, peerId) == null }
                    if (current.isEmpty()) return@withContext false
                    val body = communityInviteText(current.map { it.id }, current) ?: return@withContext false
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
