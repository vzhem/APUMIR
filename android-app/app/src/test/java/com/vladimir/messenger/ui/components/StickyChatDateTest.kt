package com.vladimir.messenger.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.TimeZone

class StickyChatDateTest {
    private val zone = TimeZone.getTimeZone("UTC")
    private val day = 86_400_000L
    private val entries = listOf(ChatDateEntry("a", day), ChatDateEntry("b", day + 1000), ChatDateEntry("c", day * 2), ChatDateEntry("d", day * 2 + 1000))
    private fun row(key: String, offset: Int = 0, size: Int = 50) = VisibleChatRow(key, offset, size)
    private fun find(vararg rows: VisibleChatRow) = stickyChatTimestamp(rows.toList(), -8, 200, entries, zone)

    @Test fun dateStaysAtTopAndChangesWithFirstVisibleDay() {
        assertNull(find(row("a"))) // natural marker is already at the top
        assertEquals(day, find(row("a", -20)))
        assertEquals(day + 1000, find(row("b"), row("c", 50)))
        assertNull(find(row("c")))
        assertEquals(day * 2, find(row("c", -20)))
        assertEquals(day * 2 + 1000, find(row("d")))
    }

    @Test fun auxiliaryRowsClippedRowsAndStaleKeysAreIgnored() {
        assertEquals(day + 1000, find(row("more-comments"), row("a", -70), row("b", 20)))
        assertNull(find(row("skeleton")))
        assertNull(find(row("missing")))
        assertNull(find(row("b", 210)))
    }

    @Test fun filteredAndPagedEntriesUseKeysNotListIndices() {
        val filtered = listOf(entries[1], entries[3])
        assertNull(stickyChatTimestamp(listOf(row("d")), -8, 200, filtered, zone))
        assertEquals(day * 2 + 1000, stickyChatTimestamp(listOf(row("d", -20)), -8, 200, filtered, zone))
        assertNull(stickyChatTimestamp(listOf(row("b")), -8, 200, emptyList(), zone))
    }
}
