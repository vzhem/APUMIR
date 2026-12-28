package com.vladimir.messenger.ui.screens.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.R
import com.vladimir.messenger.data.folder.ChatFolder
import com.vladimir.messenger.data.folder.ChatFolderStore
import com.vladimir.messenger.ui.components.ApuBubbleField
import com.vladimir.messenger.ui.components.ApuPremiumCheckbox
import com.vladimir.messenger.ui.components.ApuPremiumFloatingActionButton
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuTextAction

/**
 * Выбор папки из меню чата (задача 47): тап по ручной папке добавляет чат
 * в неё или убирает обратно; галочка — чат уже там. Автоматические папки
 * («Новые», «Личные») сюда не входят: их состав считается сам. Новая папка
 * создаётся сразу с этим чатом, имя правится в Настройки → «Папки с чатами».
 */
@Composable
internal fun FolderPickerDialog(chatKey: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val untitled = stringResource(R.string.folder_untitled)
    remember { ChatFolderStore.load(context) }
    val folders by ChatFolderStore.folders.collectAsStateWithLifecycle()
    val custom = folders.filter { it.rule == ChatFolder.Rule.CUSTOM }
    var renaming by remember { mutableStateOf<ChatFolder?>(null) }

    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.folder_menu_add)) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                if (custom.isEmpty()) {
                    Text(
                        stringResource(R.string.folder_picker_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(custom, key = { it.id }) { folder ->
                        val included = chatKey in folder.chatKeys
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    ChatFolderStore.setChatIncluded(context, folder.id, chatKey, !included)
                                }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(folder.name, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    stringResource(R.string.folder_chat_count, folder.chatKeys.size),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            IconButton(onClick = { renaming = folder }) {
                                Icon(
                                    Icons.Default.Edit,
                                    contentDescription = stringResource(R.string.chat_rename),
                                    tint = Color(0xFF7A8494),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            if (included) {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = null,
                                    tint = Color(0xFF3AA655),
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { ChatFolderStore.createWithChat(context, untitled, chatKey) }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, tint = Color(0xFF1F8FE0))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        stringResource(R.string.folder_create),
                        style = MaterialTheme.typography.bodyLarge,
                        color = Color(0xFF1F8FE0),
                    )
                }
            }
        },
        confirmButton = {
            ApuTextAction(label = stringResource(R.string.action_close), onClick = onDismiss)
        },
    )

    renaming?.let { target ->
        folders.find { it.id == target.id }?.let { fresh ->
            FolderRenameDialog(folder = fresh, onDismiss = { renaming = null })
        }
    }
}

/** Кнопка «+» на вкладке ручной папки: открывает состав папки для правки. */
@Composable
internal fun FolderAddFab(folder: ChatFolder) {
    var open by remember { mutableStateOf(false) }
    ApuPremiumFloatingActionButton(
        onClick = { open = true },
        icon = Icons.Default.Add,
        contentDescription = stringResource(R.string.folder_menu_add),
    )
    if (open) {
        FolderAddChatsDialog(folder = folder, onDismiss = { open = false })
    }
}

/**
 * Состав ручной папки: список всех чатов с отметками; отметка снимается и
 * ставится сразу, без отдельной кнопки сохранения (папка — вкладка списка).
 */
@Composable
internal fun FolderAddChatsDialog(folder: ChatFolder, onDismiss: () -> Unit) {
    val context = LocalContext.current
    remember { ChatFolderStore.load(context) }
    val folders by ChatFolderStore.folders.collectAsStateWithLifecycle()
    val current = folders.find { it.id == folder.id } ?: folder
    val viewModel: ChatFoldersViewModel = hiltViewModel()
    val options by viewModel.options.collectAsStateWithLifecycle()
    var renameOpen by remember { mutableStateOf(false) }

    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(current.name)
                IconButton(onClick = { renameOpen = true }) {
                    Icon(
                        Icons.Default.Edit,
                        contentDescription = stringResource(R.string.chat_rename),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                items(options, key = { it.key }) { option ->
                    val included = option.key in current.chatKeys
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                ChatFolderStore.setChatIncluded(context, current.id, option.key, !included)
                            }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ApuPremiumCheckbox(
                            checked = included,
                            onCheckedChange = { checked ->
                                ChatFolderStore.setChatIncluded(context, current.id, option.key, checked)
                            },
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(option.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                            Text(
                                stringResource(
                                    when {
                                        option.isChannel -> R.string.folder_type_channel
                                        option.isGroup -> R.string.folder_type_group
                                        else -> R.string.folder_type_chat
                                    },
                                ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            ApuTextAction(label = stringResource(R.string.action_close), onClick = onDismiss)
        },
    )

    if (renameOpen) {
        FolderRenameDialog(folder = current, onDismiss = { renameOpen = false })
    }
}

/**
 * Переименование папки по тапу на карандаш (задача 48): имя применяется
 * сразу и одинаково видно и во вкладках главного экрана, и в настройках.
 * Пустое имя сохраняет прежнее — папка без имени не остаётся.
 */
@Composable
internal fun FolderRenameDialog(folder: ChatFolder, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var name by remember(folder.id) { mutableStateOf(folder.name) }
    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_rename)) },
        text = {
            ApuBubbleField(
                value = name,
                onValueChange = { name = it },
                placeholder = { Text(stringResource(R.string.folder_name_hint)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
        },
        confirmButton = {
            ApuTextAction(
                label = stringResource(R.string.action_save),
                onClick = {
                    val trimmed = name.trim()
                    if (trimmed.isNotEmpty() && trimmed != folder.name) {
                        ChatFolderStore.update(context, folder.copy(name = trimmed))
                    }
                    onDismiss()
                },
            )
        },
        dismissButton = {
            ApuTextAction(label = stringResource(R.string.action_cancel), onClick = onDismiss)
        },
    )
}
