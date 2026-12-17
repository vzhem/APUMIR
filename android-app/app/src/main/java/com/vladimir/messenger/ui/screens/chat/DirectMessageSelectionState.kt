package com.vladimir.messenger.ui.screens.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

internal class DirectMessageSelectionState(
    private val selectedIds: MutableState<Set<String>>,
) {
    val ids: Set<String> get() = selectedIds.value

    fun toggle(id: String) {
        selectedIds.value = if (id in selectedIds.value) selectedIds.value - id else selectedIds.value + id
    }

    fun clear() {
        selectedIds.value = emptySet()
    }
}

@Composable
internal fun rememberDirectMessageSelection(key: String): DirectMessageSelectionState {
    val ids = remember(key) { mutableStateOf(emptySet<String>()) }
    return remember(key) { DirectMessageSelectionState(ids) }
}
