package com.vladimir.messenger.ui.screens.contacts

import com.vladimir.messenger.domain.model.Chat
import com.vladimir.messenger.domain.model.Contact
import kotlinx.coroutines.flow.MutableSharedFlow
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
        val contacts = MutableSharedFlow<List<Contact>>()
        val chats = MutableSharedFlow<List<Chat>>()
        val seen = mutableListOf<List<ContactChatRow>?>()
        val job = launch {
            contactChatRowsFlow(contacts, chats).collect { seen += it }
        }

        // Первой ответила таблица контактов — строк ещё нет: экран держит
        // спиннер, а не пустое состояние с кнопкой «Добавить контакт».
        contacts.emit(listOf(contact))
        advanceUntilIdle()
        assertTrue("строки не должны появляться до ответа chats", seen.isEmpty())

        chats.emit(listOf(chat))
        advanceUntilIdle()
        assertEquals(listOf("pk_alice"), seen.single()!!.map { it.contact.id })
        assertEquals("Привет!", seen.single()!!.single().chat.lastMessage)
        job.cancel()
    }

    @Test
    fun symmetricCaseChatsMayAnswerFirst() = runTest {
        val contacts = MutableSharedFlow<List<Contact>>()
        val chats = MutableSharedFlow<List<Chat>>()
        val seen = mutableListOf<List<ContactChatRow>?>()
        val job = launch {
            contactChatRowsFlow(contacts, chats).collect { seen += it }
        }

        chats.emit(listOf(chat))
        advanceUntilIdle()
        assertTrue("строки не должны появляться до ответа contacts", seen.isEmpty())

        contacts.emit(listOf(contact))
        advanceUntilIdle()
        assertEquals(1, seen.size)
        job.cancel()
    }

    @Test
    fun genuinelyEmptyBookEmptiesOnlyAfterBothAnswered() = runTest {
        val contacts = MutableSharedFlow<List<Contact>>()
        val chats = MutableSharedFlow<List<Chat>>()
        val seen = mutableListOf<List<ContactChatRow>?>()
        val job = launch {
            contactChatRowsFlow(contacts, chats).collect { seen += it }
        }

        contacts.emit(emptyList())
        advanceUntilIdle()
        assertTrue("пустая книга не должна показываться до ответа chats", seen.isEmpty())

        chats.emit(emptyList())
        advanceUntilIdle()
        // Настоящая пустая книга — единственная пустая эмиссия.
        assertEquals(1, seen.size)
        assertTrue(seen.single()!!.isEmpty())
        job.cancel()
    }
}
