package com.vladimir.messenger.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import java.util.TimeZone

/** One key per existing list row; auxiliary rows (skeleton/load more) have no entry. */
internal data class ChatDateEntry(val key: Any, val timestamp: Long)
internal data class VisibleChatRow(val key: Any, val offset: Int, val size: Int)
private data class DateRow(val timestamp: Long, val previous: Long?)
private data class VisibleDateRow(val key: Any, val scrolledPastTop: Boolean)

private fun dateRows(entries: List<ChatDateEntry>): Map<Any, DateRow> = entries.mapIndexed { index, entry ->
    entry.key to DateRow(entry.timestamp, entries.getOrNull(index - 1)?.timestamp)
}.toMap()

private fun firstDateRow(visible: List<VisibleChatRow>, start: Int, end: Int, rows: Map<Any, DateRow>): VisibleDateRow? =
    visible.firstOrNull { it.offset + it.size > start && it.offset < end && it.key in rows }
        ?.let { VisibleDateRow(it.key, it.offset < 0) }

private fun stickyTimestamp(first: VisibleDateRow?, rows: Map<Any, DateRow>, zone: TimeZone): Long? {
    val row = first?.let { rows[it.key] } ?: return null
    val startsDay = row.previous == null || !sameChatDay(row.timestamp, row.previous, zone)
    // The real marker is already at the top when the first row has not
    // scrolled away; do not draw two identical labels over one another.
    return if (startsDay && !first.scrolledPastTop) null else row.timestamp
}

/** Stable keys keep paging and optional load-more/skeleton rows from shifting dates. */
internal fun stickyChatTimestamp(visible: List<VisibleChatRow>, start: Int, end: Int, entries: List<ChatDateEntry>, zone: TimeZone): Long? {
    val rows = dateRows(entries)
    return stickyTimestamp(firstDateRow(visible, start, end, rows), rows, zone)
}

/** The pinned label is an overlay, never a new lazy-list item or a scroll target. */
@Composable
internal fun ChatFeedWithStickyDate(
    modifier: Modifier, state: LazyListState, entries: List<ChatDateEntry>, now: Long, content: @Composable () -> Unit,
) {
    val zone = TimeZone.getDefault()
    val rows = remember(entries) { dateRows(entries) }
    val first by remember(state, rows) {
        derivedStateOf {
            val layout = state.layoutInfo
            firstDateRow(layout.visibleItemsInfo.map { VisibleChatRow(it.key, it.offset, it.size) },
                layout.viewportStartOffset, layout.viewportEndOffset, rows)
        }
    }
    val timestamp = remember(first, rows, zone.id, now) { stickyTimestamp(first, rows, zone) }
    Box(modifier) {
        content()
        if (timestamp != null) ChatDateSeparator(timestamp, null, now)
    }
}
