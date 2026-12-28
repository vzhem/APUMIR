package com.vladimir.messenger.ui.screens.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.ApuBubble
import com.vladimir.messenger.ui.components.ApuBubbleMutedColor
import com.vladimir.messenger.ui.components.ApuPremiumButton
import com.vladimir.messenger.ui.components.DiagnosticsActionStyle
import com.vladimir.messenger.ui.components.HintBubble
import com.vladimir.messenger.ui.components.HintBubbleMutedColor
import com.vladimir.messenger.ui.components.HintBubbleTextColor
import com.vladimir.messenger.ui.components.PeerAvatar

/**
 * Вкладка «Заявки» главного экрана: заявки на вступление в мои группы,
 * которые я вправе одобрить или отклонить (владелец, 2026-12-28).
 *
 * Строки — как в администрировании группы (имя, записка, «Одобрить»/
 * «Отклонить»), только ещё с названием группы: заявок здесь из нескольких
 * групп сразу. Тап по карточке открывает администрирование этой группы.
 */
@Composable
internal fun JoinRequestsList(
    requests: List<InboxJoinRequest>,
    isSearchActive: Boolean,
    onDecide: (groupId: String, nodeId: String, approve: Boolean, stamp: Long) -> Unit,
    onOpenGroupAdmin: (groupId: String) -> Unit,
    onAddContact: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (requests.isEmpty()) {
        // Как «Не прочитано» пустая: вкладка ещё видна, а решать уже нечего
        // (или поиск ничего не нашёл — тогда общий пустой экран поиска).
        if (isSearchActive) {
            Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyChatList(isSearchActive = true, onAddContact = onAddContact)
            }
        } else {
            Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                HintBubble(modifier = Modifier.padding(24.dp)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.DoneAll,
                            contentDescription = null,
                            modifier = Modifier.size(72.dp),
                            tint = HintBubbleMutedColor,
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            stringResource(R.string.admin_no_requests),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = HintBubbleTextColor,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.inbox_join_requests_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                            color = HintBubbleMutedColor,
                        )
                    }
                }
            }
        }
        return
    }
    val applicantAvatars by com.vladimir.messenger.ui.theme.AvatarStore.avatars.collectAsState()
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(requests, key = { "join:" + it.groupId + ":" + it.nodeId }) { request ->
            ApuBubble(
                modifier = Modifier.clickable { onOpenGroupAdmin(request.groupId) },
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PeerAvatar(
                            name = request.displayName.ifBlank { request.nodeId.take(8) },
                            avatarB64 = applicantAvatars[request.nodeId],
                            size = 44.dp, peerId = request.nodeId,
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                request.displayName.ifBlank { request.nodeId },
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                request.groupTitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = ApuBubbleMutedColor,
                            )
                        }
                    }
                    if (request.note.isNotBlank()) {
                        Text(
                            request.note,
                            style = MaterialTheme.typography.bodySmall,
                            color = ApuBubbleMutedColor,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ApuPremiumButton(
                            label = stringResource(R.string.admin_approve),
                            onClick = { onDecide(request.groupId, request.nodeId, true, request.requestedAtMs) },
                            style = DiagnosticsActionStyle.PRIMARY,
                            modifier = Modifier.weight(1f),
                        )
                        ApuPremiumButton(
                            label = stringResource(R.string.admin_reject),
                            onClick = { onDecide(request.groupId, request.nodeId, false, request.requestedAtMs) },
                            style = DiagnosticsActionStyle.DANGER,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}
