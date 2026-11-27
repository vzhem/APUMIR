package com.vladimir.messenger.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class RecentMessageAppearanceTest {
    @Test fun onlyNewAppendedMessagesAreSelected() {
        assertEquals(emptySet<String>(), appendedMessageIds(emptyList(), listOf("old1", "old2")))
        assertEquals(emptySet<String>(), appendedMessageIds(listOf("a", "b"), listOf("history", "a", "b")))
        assertEquals(setOf("c", "d"), appendedMessageIds(listOf("a", "b"), listOf("a", "b", "c", "d")))
        assertEquals(emptySet<String>(), appendedMessageIds(listOf("a", "b"), listOf("other", "conversation")))
        assertEquals(emptySet<String>(), appendedMessageIds(listOf("a", "b"), listOf("b", "a")))
    }
}
