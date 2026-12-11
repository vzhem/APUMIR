package com.vladimir.messenger.ui.screens.chat

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.vladimir.messenger.R
import com.vladimir.messenger.domain.model.Message
import com.vladimir.messenger.ui.components.ForwardChooserDialog
import com.vladimir.messenger.ui.components.ForwardKind
import com.vladimir.messenger.ui.components.ForwardTarget
import com.vladimir.messenger.ui.components.ForwardTopic
import com.vladimir.messenger.ui.components.ForwardTopicPickerDialog
import com.vladimir.messenger.ui.components.sendForwardToMany

/**
 * Пересылка одного или нескольких сообщений лички внутри APU: друзья —
 * флажками сразу нескольким, группы/каналы — по одному с выбором темы/поста
 * вторым шагом. Вынесено из ChatDetailScreen, чтобы не раздувать экран.
 */
@Composable
fun ChatForwardFlow(
    messages: List<Message>,
    sourceLabel: String,
    loadTargets: suspend () -> List<ForwardTarget>,
    loadTopics: suspend (String) -> List<ForwardTopic>,
    onSend: (List<Message>, ForwardTarget, (Boolean) -> Unit) -> Unit,
    onSent: () -> Unit,
    onDismiss: () -> Unit,
) {
    val fCtx = androidx.compose.ui.platform.LocalContext.current
    var fLoading by remember { mutableStateOf(true) }
    var fTargets by remember { mutableStateOf<List<ForwardTarget>>(emptyList()) }
    var fPicked by remember { mutableStateOf<ForwardTarget?>(null) }
    var fTopics by remember { mutableStateOf<List<ForwardTopic>>(emptyList()) }
    var fTopicsLoading by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(messages.map { it.id }) {
        fTargets = loadTargets()
        fLoading = false
    }
    androidx.compose.runtime.LaunchedEffect(fPicked?.id) {
        val picked = fPicked ?: return@LaunchedEffect
        fTopicsLoading = true
        fTopics = loadTopics(picked.id)
        fTopicsLoading = false
    }
    fun failed() {
        Toast.makeText(fCtx, fCtx.getString(R.string.toast_forward_failed), Toast.LENGTH_SHORT).show()
    }
    ForwardChooserDialog(
        targets = fTargets,
        loading = fLoading,
        onDismiss = onDismiss,
        onPick = { target ->
            if (target.kind == ForwardKind.FRIEND) {
                // Запасной одиночный путь: в мульти-режиме тап по другу
                // только переключает флажок, отправка — через onPickMany.
                onDismiss()
                onSend(messages, target) { ok -> if (ok) onSent() else failed() }
            } else {
                fPicked = target
            }
        },
        multiFriends = true,
        onPickMany = { picked ->
            onDismiss()
            sendForwardToMany(picked, { target, callback -> onSend(messages, target, callback) }) { ok ->
                if (ok) onSent() else failed()
            }
        },
    )
    fPicked?.let { target ->
        ForwardTopicPickerDialog(
            targetTitle = target.title,
            isChannel = target.isChannel,
            topics = fTopics,
            loading = fTopicsLoading,
            onDismiss = { fPicked = null },
            onPick = { topic ->
                fPicked = null
                onDismiss()
                onSend(messages, target.copy(topicId = topic.id, topicTitle = topic.name)) { ok ->
                    if (ok) onSent() else failed()
                }
            },
        )
    }
}

/** Send each selected source item as its own message to one in-app target. */
internal fun sendSelectedMessagesToTarget(
    messages: List<Message>,
    target: ForwardTarget,
    sendOne: (String, String, ForwardTarget, (Boolean) -> Unit) -> Unit,
    onDone: (Boolean) -> Unit,
) {
    if (messages.isEmpty()) {
        onDone(false)
        return
    }
    var index = 0
    var failed = false
    fun sendNext() {
        val message = messages.getOrNull(index++)
        if (message == null) {
            onDone(!failed)
            return
        }
        val content = com.vladimir.messenger.util.ForwardMarker.stripHeader(
            com.vladimir.messenger.util.QuietMessage.strip(message.content),
        )
        sendOne(content, message.id, target) { sent ->
            if (!sent) failed = true
            sendNext()
        }
    }
    sendNext()
}
