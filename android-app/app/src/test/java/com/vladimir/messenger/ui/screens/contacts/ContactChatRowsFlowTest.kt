package com.vladimir.messenger.ui.screens.contacts

import com.vladimir.messenger.domain.model.Chat
import com.vladimir.messenger.domain.model.Contact
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Контракт пайплайна строк контактов (владелец 2026-12-22: «мерцание так и
 * осталось»): пустое состояние «Добавить контакт» не должно появляться раньше,
 * чем ответят ОБЕ таблицы. Прежний источник контактов был StateFlow-заглушкой
 * `emptyList()`, и первая эмиссия «пустая книга» обгоняла ответ Room.
 *
 * Источники здесь — подлинно холодные потоки (как запросы Room): значение
 * появляется только после «ответа базы».
 */
class ContactChatRowsFlowTest {
    private val contact = Contact(id = "pk_alice", displayName = "Алиса")
    private val chat = Chat(
        id = "chat-1",
        contactId = "pk_alice",
        contactName = "Алиса",
        lastMessage = "Привет!",
        lastMessageTime = 1_000L,
    )

    @Test
    fun noRowsUntilBothDatabasesAnswer() = runTest {
        val contactsReady = CompletableDeferred<Unit>()
        val chatsReady = CompletableDeferred<Unit>()
        val seen = mutableListOf<List<ContactChatRow>?>()
        val job = launch {
            contactChatRowsFlow(
                flow { contactsReady.await(); emit(listOf(contact)) },
                flow { chatsReady.await(); emit(listOf(chat)) },
            ).collect { seen += it }
        }
        advanceUntilIdle()

        // Первой ответила таблица контактов — строк ещё нет: экран держит
        // спиннер, а не пустое состояние с кнопкой «Добавить контакт».
        contactsReady.complete(Unit)
        advanceUntilIdle()
        assertTrue("строки не должны появляться до ответа chats", seen.isEmpty())

        chatsReady.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("pk_alice"), seen.single().orEmpty().map { it.contact.id })
        assertEquals("Привет!", seen.single()!!.single().chat.lastMessage)
        job.cancel()
    }

    @Test
    fun symmetricCaseChatsMayAnswerFirst() = runTest {
        val contactsReady = CompletableDeferred<Unit>()
        val chatsReady = CompletableDeferred<Unit>()
        val seen = mutableListOf<List<ContactChatRow>?>()
        val job = launch {
            contactChatRowsFlow(
                flow { contactsReady.await(); emit(listOf(contact)) },
                flow { chatsReady.await(); emit(listOf(chat)) },
            ).collect { seen += it }
        }
        advanceUntilIdle()

        chatsReady.complete(Unit)
        advanceUntilIdle()
        assertTrue("строки не должны появляться до ответа contacts", seen.isEmpty())

        contactsReady.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, seen.size)
        job.cancel()
    }

    @Test
    fun genuinelyEmptyBookEmptiesOnlyAfterBothAnswered() = runTest {
        val contactsReady = CompletableDeferred<Unit>()
        val chatsReady = CompletableDeferred<Unit>()
        val seen = mutableListOf<List<ContactChatRow>?>()
        val job = launch {
            contactChatRowsFlow(
                flow { contactsReady.await(); emit(emptyList()) },
                flow { chatsReady.await(); emit(emptyList()) },
            ).collect { seen += it }
        }
        advanceUntilIdle()

        contactsReady.complete(Unit)
        advanceUntilIdle()
        assertTrue("пустая книга не должна показываться до ответа chats", seen.isEmpty())

        chatsReady.complete(Unit)
        advanceUntilIdle()
        // Настоящая пустая книга — единственная пустая эмиссия.
        assertEquals(1, seen.size)
        assertTrue(seen.single()!!.isEmpty())
        job.cancel()
    }
}
