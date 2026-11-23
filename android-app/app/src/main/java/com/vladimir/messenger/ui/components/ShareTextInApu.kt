package com.vladimir.messenger.ui.components

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.R

/**
 * Отправка готового текста внутрь APU: выбор цели, для групп и каналов —
 * выбор темы/поста вторым шагом, затем [onSend] с полностью выбранной целью
 * (у групп/каналов заполнены topicId/topicTitle).
 *
 * Сам текст здесь не виден: его уже показал вызывающий экран (ссылка в
 * QR-диалоге), а уходит он как есть, без пересылочной шапки.
 * [includeFriends]=false — только группы и каналы: личные чаты
 * для приглашений уже покрыты карточками ([GroupInviteRecipientsDialog]).
 */
@Composable
fun ShareTextInApuDialog(
    includeFriends: Boolean = true,
    loadTargets: suspend () -> List<ForwardTarget>,
    loadTopics: suspend (String) -> List<ForwardTopic>,
    onSend: (ForwardTarget) -> Unit,
    onDismiss: () -> Unit,
) {
    var loading by remember { mutableStateOf(true) }
    var targets by remember { mutableStateOf<List<ForwardTarget>>(emptyList()) }
    var picked by remember { mutableStateOf<ForwardTarget?>(null) }
    var topics by remember { mutableStateOf<List<ForwardTopic>>(emptyList()) }
    var topicsLoading by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        targets = loadTargets()
        loading = false
    }
    LaunchedEffect(picked?.id) {
        val target = picked ?: return@LaunchedEffect
        topicsLoading = true
        topics = loadTopics(target.id)
        topicsLoading = false
    }
    val shown = if (includeFriends) targets else targets.filter { it.kind == ForwardKind.GROUP }
    if (!loading && !includeFriends && shown.isEmpty()) {
        ApuSettingsDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.chat_share_in_apu)) },
            text = { Text(stringResource(R.string.invite_no_groups)) },
            confirmButton = {
                ApuTextAction(label = stringResource(R.string.action_cancel), onClick = onDismiss)
            },
        )
        return
    }
    ForwardChooserDialog(
        targets = shown,
        loading = loading,
        onDismiss = onDismiss,
        onPick = { target ->
            if (target.kind == ForwardKind.FRIEND) onSend(target) else picked = target
        },
    )
    picked?.let { target ->
        ForwardTopicPickerDialog(
            targetTitle = target.title,
            isChannel = target.isChannel,
            topics = topics,
            loading = topicsLoading,
            onDismiss = { picked = null },
            onPick = { topic ->
                picked = null
                onSend(target.copy(topicId = topic.id, topicTitle = topic.name))
            },
        )
    }
}
