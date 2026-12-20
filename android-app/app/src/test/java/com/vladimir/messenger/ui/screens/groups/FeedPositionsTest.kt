package com.vladimir.messenger.ui.screens.groups

import org.junit.Assert.assertEquals
import org.junit.Test

class FeedPositionsTest {
    @Test fun onlyShownRowsCount() {
        val shown = listOf("a", "c", "d")
        assertEquals(1, FeedPositions.target(shown, "c", 0) { it })
        assertEquals(2, FeedPositions.target(shown, "c", 1) { it })
        assertEquals(-1, FeedPositions.target(shown, "b", 1) { it })
    }

    @Test fun remainingUsesLayoutCountIncludingHeaders() {
        assertEquals(0, FeedPositions.remaining(3, 2))
        assertEquals(2, FeedPositions.remaining(4, 1))
        assertEquals(0, FeedPositions.remaining(0, null))
        assertEquals(0, FeedPositions.remaining(2, 8))
    }
}
