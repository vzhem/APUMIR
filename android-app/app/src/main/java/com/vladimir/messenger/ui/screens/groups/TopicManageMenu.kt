package com.vladimir.messenger.ui.screens.groups

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.R
import com.vladimir.messenger.data.group.TopicSummary
import com.vladimir.messenger.ui.components.ApuAction
import com.vladimir.messenger.ui.components.ApuActionsMenu
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuTextAction

/**
 * Задача 73: кнопка «три точки» темы в списке тем страницы группы и её меню:
 * перейти, редактировать (имя+значок), закрыть/снова открыть, удалить.
 * Удаление служебной General в меню не предлагаем — репозиторий и ingress
 * его тоже отклоняют. Видимость кнопки решает вызывающий (canManageTopics):
 * без права управлять темами меню не показываем вовсе.
 */
@Composable
internal fun TopicManageButton(
    topic: TopicSummary,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onToggleClosed: () -> Unit,
    onOpenGate: (() -> Unit)? = null,
    onDelete: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = stringResource(R.string.group_topic_open),
            )
        }
        ApuActionsMenu(
            expanded = expanded,
            onDismiss = { expanded = false },
            actions = listOf(
                ApuAction(
                    title = stringResource(R.string.group_topic_open),
                    icon = Icons.Filled.Forum,
                    onClick = onOpen,
                ),
                ApuAction(
                    title = stringResource(R.string.group_edit_topic),
                    icon = Icons.Filled.Edit,
                    onClick = onEdit,
                ),
                ApuAction(
                    title = stringResource(
                        if (topic.isClosed) R.string.group_topic_reopen else R.string.group_topic_close,
                    ),
                    icon = if (topic.isClosed) Icons.Filled.LockOpen else Icons.Filled.Lock,
                    onClick = onToggleClosed,
                ),
                if (onOpenGate != null) {
                    ApuAction(
                        title = stringResource(R.string.group_topic_gate_pick),
                        icon = Icons.Filled.Lock,
                        onClick = onOpenGate,
                    )
                } else {
                    null
                },
                if (topic.isGeneral) {
                    null
                } else {
                    ApuAction(
                        title = stringResource(R.string.group_topic_delete),
                        icon = Icons.Filled.Delete,
                        destructive = true,
                        onClick = onDelete,
                    )
                },
            ),
        )
    }
}

/**
 * Задача 73: подтверждение удаления темы. Тема уходит у всех участников
 * (TopicDeleted), поэтому отмена случайного нажатия обязательна.
 */
@Composable
internal fun TopicDeleteDialog(
    topic: TopicSummary?,
    onDismiss: () -> Unit,
    onConfirm: (topicId: String) -> Unit,
) {
    if (topic == null) return
    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.group_topic_delete_q)) },
        text = {
            Text(
                stringResource(
                    R.string.group_topic_delete_body,
                    "«${topic.name}»",
                ),
            )
        },
        confirmButton = {
            ApuTextAction(
                label = stringResource(R.string.action_delete),
                danger = true,
                onClick = { onConfirm(topic.id) },
            )
        },
        dismissButton = {
            ApuTextAction(
                label = stringResource(R.string.action_cancel),
                onClick = onDismiss,
            )
        },
    )
}
