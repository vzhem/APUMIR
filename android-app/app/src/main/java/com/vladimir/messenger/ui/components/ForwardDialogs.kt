package com.vladimir.messenger.ui.components

import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

// Раунд 203: «Поделиться в APU» - пересылка сообщения с указанием источника.
// Цель: друг (личный чат) ИЛИ группа+тема ИЛИ канал+пост (пост канала - это
// тема с комментариями). Ссылка на источник пишется НАД пересылаемым текстом
// (см. forwardMessage в ChatDetailViewModel / GroupChatViewModel).

enum class ForwardKind { FRIEND, GROUP }

/** Куда пересылаем: чат друга, группа+тема или канал+пост. */
data class ForwardTarget(
    val kind: ForwardKind,
    /** chatId у друга, groupId у группы/канала. */
    val id: String,
    val title: String,
    val isChannel: Boolean = false,
    /** Выбранная тема группы / пост канала. */
    val topicId: String? = null,
    val topicTitle: String? = null,
    /** Ник друга второй строкой; по нему же ищет поиск. */
    val subtitle: String = "",
)

/** Что пересылаем: текст сообщения и подпись источника для шапки. */
data class ForwardPayload(val text: String, val label: String, val messageId: String = "")

data class ForwardTopic(val id: String, val name: String, val iconEmoji: String = "")

@Composable
private fun ForwardRow(title: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Строка друга: имя, под ним @ник (если есть), слева флажок выбора. */
@Composable
private fun ForwardFriendRow(
    target: ForwardTarget,
    checked: Boolean?,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (checked != null) {
            ApuPremiumCheckbox(
                checked = checked,
                onCheckedChange = { onClick() },
                modifier = Modifier.padding(end = 10.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(target.title, style = MaterialTheme.typography.bodyLarge)
            if (target.subtitle.isNotBlank()) {
                Text(
                    "@" + target.subtitle.removePrefix("@"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ForwardLoading() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ApuPremiumSpinner(modifier = Modifier.size(28.dp))
        Text(
            stringResource(R.string.action_loading),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Выбор адресата: друзья, затем группы, затем каналы.
 *
 * Поиск сверху фильтрует всех: друзей — по имени и нику, группы и каналы —
 * по названию. [multiFriends]=true — друзья выбираются флажками (тап
 * переключает, а не отправляет сразу), кнопка «Отправить (N)» отдаёт всех
 * выбранных в [onPickMany]; группы и каналы и там жмутся по одному, как
 * раньше (у каждой свой второй шаг — тема/пост).
 */
@Composable
fun ForwardChooserDialog(
    targets: List<ForwardTarget>,
    loading: Boolean,
    onDismiss: () -> Unit,
    onPick: (ForwardTarget) -> Unit,
    multiFriends: Boolean = false,
    onPickMany: ((List<ForwardTarget>) -> Unit)? = null,
) {
    var query by remember { mutableStateOf("") }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    val friends = targets.filter { it.kind == ForwardKind.FRIEND }
    val selected = friends.filter { it.id in selectedIds }
    fun matchTitle(title: String) = query.isBlank() || title.contains(query, ignoreCase = true)
    val shownFriends = friends.filter { matchTitle(it.title) || (query.isNotBlank() && it.subtitle.contains(query, ignoreCase = true)) }
    val shownGroups = targets.filter { it.kind == ForwardKind.GROUP && !it.isChannel && matchTitle(it.title) }
    val shownChannels = targets.filter { it.kind == ForwardKind.GROUP && it.isChannel && matchTitle(it.title) }
    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_share_in_apu)) },
        text = {
            if (loading) {
                ForwardLoading()
            } else {
                Column(modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        placeholder = { Text(stringResource(R.string.fwd_search_hint)) },
                        singleLine = true,
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (shownFriends.isEmpty() && shownGroups.isEmpty() && shownChannels.isEmpty()) {
                            Text(
                                stringResource(if (query.isBlank()) R.string.fwd_nobody else R.string.fwd_search_empty),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        if (shownFriends.isNotEmpty()) {
                            Text(
                                stringResource(R.string.fwd_friends),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            shownFriends.forEach { target ->
                                if (multiFriends && onPickMany != null) {
                                    ForwardFriendRow(
                                        target = target,
                                        checked = target.id in selectedIds,
                                        onClick = {
                                            selectedIds = if (target.id in selectedIds) {
                                                selectedIds - target.id
                                            } else {
                                                selectedIds + target.id
                                            }
                                        },
                                    )
                                } else {
                                    ForwardFriendRow(target = target, checked = null) { onPick(target) }
                                }
                            }
                        }
                        if (shownGroups.isNotEmpty()) {
                            Text(
                                stringResource(R.string.inbox_groups),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            shownGroups.forEach { target ->
                                ForwardRow(target.title) { onPick(target) }
                            }
                        }
                        if (shownChannels.isNotEmpty()) {
                            Text(
                                stringResource(R.string.inbox_channels),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            shownChannels.forEach { target ->
                                ForwardRow(target.title) { onPick(target) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (multiFriends && onPickMany != null && selected.isNotEmpty()) {
                ApuTextAction(
                    label = stringResource(R.string.fwd_send_count, selected.size),
                    onClick = { onPickMany(selected) },
                )
            } else {
                ApuTextAction(label = stringResource(R.string.action_cancel), onClick = onDismiss)
            }
        },
    )
}

/**
 * Отправка в несколько целей: каждый вызов [send] — обычная одиночная
 * отправка со своим колбэком успеха, [onDone] — один раз в конце. Успех —
 * только если дошли все; колбэки приходят в главном потоке (как и раньше
 * у одиночной отправки), поэтому счётчики без синхронизации.
 */
fun sendForwardToMany(
    targets: List<ForwardTarget>,
    send: (ForwardTarget, (Boolean) -> Unit) -> Unit,
    onDone: (Boolean) -> Unit,
) {
    if (targets.isEmpty()) {
        onDone(false)
        return
    }
    var done = 0
    var failed = 0
    val total = targets.size
    targets.forEach { target ->
        send(target) { ok ->
            if (!ok) failed++
            done++
            if (done == total) onDone(failed == 0)
        }
    }
}

/** Выбор темы группы / поста канала - второй шаг для групп и каналов. */
@Composable
fun ForwardTopicPickerDialog(
    targetTitle: String,
    isChannel: Boolean,
    topics: List<ForwardTopic>,
    loading: Boolean,
    onDismiss: () -> Unit,
    onPick: (ForwardTopic) -> Unit,
) {
    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isChannel) stringResource(R.string.fwd_pick_post) else stringResource(R.string.fwd_pick_topic)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (loading) {
                    ForwardLoading()
                } else if (topics.isEmpty()) {
                    Text(
                        if (isChannel) {
                            stringResource(R.string.fwd_no_posts, targetTitle)
                        } else {
                            stringResource(R.string.fwd_no_topics, targetTitle)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    // Раунд 203: только название - ключ значка (iconEmoji)
                    // в строке выглядел «странным текстом» (владелец, скрин).
                    topics.forEach { topic ->
                        ForwardRow(topic.name) { onPick(topic) }
                    }
                }
            }
        },
        confirmButton = {
            ApuTextAction(label = stringResource(R.string.action_cancel), onClick = onDismiss)
        },
    )
}

/** Раунд 203: подтверждение пересылки - плашка по центру экрана (владелец). */
@Composable
fun ForwardSentOverlay(visible: Boolean, onTimeout: () -> Unit) {
    androidx.compose.runtime.LaunchedEffect(visible) {
        if (visible) {
            kotlinx.coroutines.delay(2200)
            onTimeout()
        }
    }
    if (!visible) return
    androidx.compose.foundation.layout.Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 40.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            stringResource(R.string.fwd_sent),
            color = androidx.compose.ui.graphics.Color.White,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier
                .background(
                    androidx.compose.ui.graphics.Color(0xCC1E2430),
                    androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
                )
                .padding(horizontal = 22.dp, vertical = 12.dp),
        )
    }
}
