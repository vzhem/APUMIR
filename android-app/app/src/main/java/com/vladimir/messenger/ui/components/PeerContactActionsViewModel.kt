package com.vladimir.messenger.ui.components

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vladimir.messenger.data.repository.ChatRepository
import com.vladimir.messenger.data.repository.ContactRepository
import com.vladimir.messenger.domain.model.Chat
import com.vladimir.messenger.domain.model.Contact
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Contact membership and direct-chat actions shared by group and channel profiles. */
@HiltViewModel
class PeerContactActionsViewModel @Inject constructor(
    contactRepository: ContactRepository,
    private val chatRepository: ChatRepository,
) : ViewModel() {
    private val _contactIds = MutableStateFlow<Set<String>>(emptySet())
    val contactIds = _contactIds.asStateFlow()

    /**
     * Строки адресной книги как есть: общей карточке профиля нужен @ник
     * человека, а не только «в контактах ли он».
     */
    private val _contacts = MutableStateFlow<List<Contact>>(emptyList())
    val contacts = _contacts.asStateFlow()

    init {
        viewModelScope.launch {
            contactRepository.observeContacts().collect { contacts ->
                _contactIds.value = contacts.flatMap { listOf(it.id, it.fingerprint) }.toSet()
                _contacts.value = contacts
            }
        }
    }

    fun openChat(peerId: String, peerName: String, onReady: (Chat) -> Unit) {
        if (peerId.isBlank()) return
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { chatRepository.getOrCreateChat(peerId, peerName) }
            }.onSuccess(onReady)
                .onFailure { Log.w("PeerContactActions", "could not open peer chat", it) }
        }
    }
}
