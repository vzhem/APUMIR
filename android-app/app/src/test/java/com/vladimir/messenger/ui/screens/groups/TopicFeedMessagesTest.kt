package com.vladimir.messenger.ui.screens.groups

import org.junit.Assert.assertEquals
import org.junit.Test

class TopicFeedMessagesTest {
    @Test
    fun unreadBoundaryPointsToFirstUnreadMessage() {
        assertEquals(2, TopicFeedMessages.unreadIndex(unread = 3, size = 5))
    }

    @Test
    fun unreadCountLargerThanLoadedPageStartsAtFirstLoadedMessage() {
        assertEquals(0, TopicFeedMessages.unreadIndex(unread = 8, size = 5))
    }

    @Test
    fun readFeedOpensAtLatestMessage() {
        assertEquals(4, TopicFeedMessages.unreadIndex(unread = 0, size = 5))
    }

    @Test
    fun emptyFeedHasSafeStartIndex() {
        assertEquals(0, TopicFeedMessages.unreadIndex(unread = 0, size = 0))
    }
}
