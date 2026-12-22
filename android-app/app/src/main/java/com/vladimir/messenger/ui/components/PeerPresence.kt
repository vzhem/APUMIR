package com.vladimir.messenger.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.flowOf

/**
 * Настоящее присутствие участника — то, что телефон уже знает: адресная книга
 * (зелёные точки в списке контактов) и строки чатов (ядро обновляет их при
 * подключении и уходе узла). Выдуманного онлайна нет: владелец 2026-12-22:
 * «в его профиле всегда показывает что он в сети хотя он не в сети». Если
 * данных о участнике нет — он показывается не в сети: это честнее, чем
 * всегда «в сети».
 */
@Composable
fun rememberPeerOnline(context: android.content.Context, nodeId: String): Boolean {
    val contactRepository = remember(context) {
        runCatching {
            dagger.hilt.android.EntryPointAccessors.fromApplication(
                context.applicationContext,
                com.vladimir.messenger.MainActivityEntryPoint::class.java,
            ).contactRepository()
        }.getOrNull()
    }
    val chatRepository = remember(context) {
        runCatching {
            dagger.hilt.android.EntryPointAccessors.fromApplication(
                context.applicationContext,
                com.vladimir.messenger.MainActivityEntryPoint::class.java,
            ).chatRepository()
        }.getOrNull()
    }
    val contactsFlow = remember(contactRepository) {
        contactRepository?.observeContacts() ?: flowOf(emptyList<com.vladimir.messenger.domain.model.Contact>())
    }
    val chatsFlow = remember(chatRepository) {
        chatRepository?.observeChats() ?: flowOf(emptyList<com.vladimir.messenger.domain.model.Chat>())
    }
    val contacts by contactsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val chats by chatsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    return remember(nodeId, contacts, chats) {
        val node = com.vladimir.messenger.data.rank.RankWire.canonicalNodeId(nodeId)
            ?: nodeId.trim().lowercase()
        contacts.any {
            it.isOnline && (com.vladimir.messenger.data.rank.RankWire.canonicalNodeId(it.id)
                ?: it.id.trim().lowercase()) == node
        } || chats.any {
            it.isContactOnline && (com.vladimir.messenger.data.rank.RankWire.canonicalNodeId(it.contactId)
                ?: it.contactId.trim().lowercase()) == node
        }
    }
}
