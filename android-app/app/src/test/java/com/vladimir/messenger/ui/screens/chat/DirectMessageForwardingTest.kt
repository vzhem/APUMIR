package com.vladimir.messenger.ui.screens.chat

import com.vladimir.messenger.domain.model.Message
import com.vladimir.messenger.ui.components.ForwardKind
import com.vladimir.messenger.ui.components.ForwardTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DirectMessageForwardingTest {
    private val target = ForwardTarget(ForwardKind.FRIEND, "chat-2", "Friend")

    @Test
    fun `selected messages are forwarded separately and in order`() {
        val messages = listOf("one", "two", "three").map { id ->
            Message(id, "chat-1", "peer", "text-$id", id.length.toLong())
        }
        val sent = mutableListOf<Pair<String, String>>()
        var result: Boolean? = null

        sendSelectedMessagesToTarget(
            messages = messages,
            target = target,
            sendOne = { text, sourceId, destination, done ->
                assertEquals(target, destination)
                sent += sourceId to text
                done(true)
            },
            onDone = { result = it },
        )

        assertEquals(listOf("one" to "text-one", "two" to "text-two", "three" to "text-three"), sent)
        assertEquals(true, result)
    }

    @Test
    fun `forwarding reports partial failure and rejects an empty selection`() {
        val messages = listOf(
            Message("one", "chat-1", "peer", "first", 1),
            Message("two", "chat-1", "peer", "second", 2),
        )
        var result: Boolean? = null
        var count = 0

        sendSelectedMessagesToTarget(
            messages = messages,
            target = target,
            sendOne = { _, _, _, done ->
                count++
                done(count == 1)
            },
            onDone = { result = it },
        )
        assertFalse(result!!)

        result = null
        sendSelectedMessagesToTarget(emptyList(), target, sendOne = { _, _, _, _ -> error("unexpected send") }) {
            result = it
        }
        assertEquals(false, result)
    }
}
