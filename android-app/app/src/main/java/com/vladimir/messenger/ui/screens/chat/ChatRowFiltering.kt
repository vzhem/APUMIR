package com.vladimir.messenger.ui.screens.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.vladimir.messenger.data.story.StoryStore
import com.vladimir.messenger.data.textcolor.TextColorSettingsStore
import com.vladimir.messenger.data.textcolor.TextColorPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class FilteredChatRows(val rows: List<ChatRow>, val current: Boolean)

private class FilterResult(val source: List<ChatRow>, val query: String, val revision: Long, val rows: List<ChatRow>)

@Composable
internal fun rememberFilteredChatRows(
    chatId: String,
    rows: List<ChatRow>,
    query: String,
    colorRevision: Long,
): FilteredChatRows {
    val context = LocalContext.current.applicationContext
    var result by remember(chatId, context) { mutableStateOf<FilterResult?>(null) }
    LaunchedEffect(rows, query, colorRevision, context, chatId) {
        val filtered = withContext(Dispatchers.Default) {
            val term = query.trim()
            val selectedColor = TextColorSettingsStore.selectedReadColor(context)
                .takeIf { TextColorSettingsStore.readOnlySelectedColor(context) }
            rows.filter { row ->
                ensureActive()
                val message = row.message
                !StoryStore.isStoryPacket(message?.content) &&
                    (message == null || selectedColor == null || TextColorPalette.normalize(message.textColor) == selectedColor) &&
                    (query.isBlank() || message?.content.orEmpty().contains(term, ignoreCase = true))
            }
        }
        result = FilterResult(rows, query, colorRevision, filtered)
    }
    val current = result?.takeIf { it.revision == colorRevision }
    return FilteredChatRows(
        rows = current?.rows.orEmpty(),
        current = current != null && current.source == rows && current.query == query,
    )
}
