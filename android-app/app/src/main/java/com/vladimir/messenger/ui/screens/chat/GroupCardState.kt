package com.vladimir.messenger.ui.screens.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.data.draft.DraftStore
import com.vladimir.messenger.ui.theme.AvatarStore
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun rememberGroupCardAvatar(groupId: String) = observeEntry(AvatarStore.avatars, "g:$groupId")

@Composable
internal fun rememberGroupCardDraft(groupId: String) = observeEntry(DraftStore.drafts, DraftStore.groupKey(groupId))

@Composable
private fun observeEntry(source: StateFlow<Map<String, String>>, key: String) =
    remember(source, key) { source.map { it[key] }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(initialValue = source.value[key])
