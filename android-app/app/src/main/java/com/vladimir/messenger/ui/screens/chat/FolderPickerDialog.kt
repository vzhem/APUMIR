package com.vladimir.messenger.ui.screens.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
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
import com.vladimir.messenger.ui.components.ApuAction
import com.vladimir.messenger.ui.components.ApuActionsMenu
import com.vladimir.messenger.ui.components.ApuBubbleField
import com.vladimir.messenger.ui.components.ApuPremiumCheckbox
import com.vladimir.messenger.ui.components.ApuPremiumIconTile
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

/**
 * Создание пустой папки по «+» в конце полоски вкладок (задача 58): имя —
 * как в переименовании ниже по файлу; папка сразу появляется вкладкой.
 */
@Composable
internal fun CreateFolderDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.folder_create)) },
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
                label = stringResource(R.string.folder_create),
                onClick = {
                    val trimmed = name.trim()
                    if (trimmed.isNotEmpty()) onCreate(trimmed)
                },
                enabled = name.isNotBlank(),
            )
        },
        dismissButton = {
            ApuTextAction(label = stringResource(R.string.action_cancel), onClick = onDismiss)
        },
    )
}

/**
 * FAB-карандаш главного экрана: меню создания, а на вкладке ручной папки
 * над ним — «плюс» состава папки. Вынесена из `ChatListScreen` (потолок
 * god-файла): поведение то же, что было инлайн.
 */
@Composable
internal fun ChatListCreateFab(
    fabFolder: ChatFolder?,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onNewChat: () -> Unit,
    onNewGroup: () -> Unit,
    onNewChannel: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        fabFolder?.let { FolderAddFab(it) }
        Box {
            ApuPremiumFloatingActionButton(
                onClick = { onExpandedChange(true) },
                icon = Icons.Default.Edit,
                contentDescription = stringResource(R.string.chat_create),
            )
            ApuActionsMenu(
                expanded = expanded,
                onDismiss = { onExpandedChange(false) },
                actions = listOf(
                    ApuAction(
                        title = stringResource(R.string.chat_new_chat),
                        icon = Icons.Default.Person,
                        onClick = onNewChat,
                    ),
                    ApuAction(
                        title = stringResource(R.string.chat_new_group),
                        icon = Icons.Default.Group,
                        onClick = onNewGroup,
                    ),
                    ApuAction(
                        title = stringResource(R.string.chat_new_channel),
                        icon = Icons.Default.Campaign,
                        onClick = onNewChannel,
                    ),
                ),
            )
        }
    }
}

/**
 * Меню ручной папки по долгому нажатию на её вкладку (задача 52): состав
 * папки, переименование и удаление — те же действия, что в Настройки →
 * «Папки с чатами». Удаление спрашивает подтверждение; после него вкладка
 * пропадает, и вызывающий экран удерживает листалку в допустимых страницах.
 */
@Composable
internal fun FolderTabActionsDialog(
    folder: ChatFolder,
    onDismiss: () -> Unit,
    onDeleted: () -> Unit,
) {
    val context = LocalContext.current
    var confirmingDelete by remember(folder.id) { mutableStateOf(false) }
    var renameOpen by remember(folder.id) { mutableStateOf(false) }
    var addOpen by remember(folder.id) { mutableStateOf(false) }

    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        // Карандаш — сразу за концом имени папки (задача 56, как в диалоге
        // состава папки): переименовать можно прямо из заголовка, не ища
        // пункт в списке ниже.
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(folder.name, maxLines = 1)
                IconButton(
                    onClick = { renameOpen = true },
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(
                        Icons.Default.Edit,
                        contentDescription = stringResource(R.string.chat_rename),
                        tint = Color(0xFF1E2430),
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        },
        text = {
            if (confirmingDelete) {
                Text(
                    stringResource(R.string.folder_delete_text, folder.name),
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Column(Modifier.fillMaxWidth()) {
                    FolderTabActionRow(
                        icon = Icons.Default.Add,
                        label = stringResource(R.string.folder_menu_add),
                        onClick = { addOpen = true },
                    )
                    FolderTabActionRow(
                        icon = Icons.Default.Edit,
                        label = stringResource(R.string.chat_rename),
                        onClick = { renameOpen = true },
                    )
                    FolderTabActionRow(
                        icon = Icons.Default.Delete,
                        label = stringResource(R.string.folder_delete),
                        tint = Color(0xFFE5484D),
                        onClick = { confirmingDelete = true },
                    )
                }
            }
        },
        confirmButton = {
            if (confirmingDelete) {
                ApuTextAction(
                    label = stringResource(R.string.folder_delete),
                    onClick = {
                        ChatFolderStore.delete(context, folder.id)
                        onDeleted()
                    },
                )
            } else {
                ApuTextAction(label = stringResource(R.string.action_close), onClick = onDismiss)
            }
        },
        dismissButton = if (confirmingDelete) {
            { ApuTextAction(label = stringResource(R.string.action_cancel), onClick = { confirmingDelete = false }) }
        } else {
            null
        },
    )
    // Поддиалоги — после основного: так они рисуются поверх меню папки.
    if (addOpen) {
        FolderAddChatsDialog(folder = folder, onDismiss = { addOpen = false })
    }
    if (renameOpen) {
        FolderRenameDialog(folder = folder, onDismiss = { renameOpen = false })
    }
}

@Composable
private fun FolderTabActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color = Color(0xFF5A6472),
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (tint == Color(0xFFE5484D)) tint else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/**
 * Меню «⋮» в шапке главного экрана: подключение по ссылке, приглашение
 * и настройки папок. Вынесено из `ChatListScreen` (потолок god-файла).
 */
@Composable
internal fun ChatListHeaderMenu(
    onConnectByLink: () -> Unit,
    onInvite: () -> Unit,
    onFolders: () -> Unit,
) {
    Box {
        var menuOpen by remember { mutableStateOf(false) }
        IconButton(onClick = { menuOpen = true }) {
            ApuPremiumIconTile(
                icon = Icons.Default.MoreVert,
                contentDescription = stringResource(R.string.chat_more),
                size = 38.dp,
                corner = 12.dp,
                // Глянец приглушён, как у QR рядом (задача 62).
                gloss = 0.35f,
            )
        }
        ApuActionsMenu(
            expanded = menuOpen,
            onDismiss = { menuOpen = false },
            // Контакты, Группы, Профиль и Настройки живут в нижней панели,
            // «Избранное» — первым контактом в списке чатов.
            actions = listOf(
                ApuAction(stringResource(R.string.chat_connect_by_link), Icons.Default.Link) {
                    onConnectByLink()
                },
                ApuAction(stringResource(R.string.chat_invite_apu), Icons.Default.PersonAdd) {
                    onInvite()
                },
                ApuAction(stringResource(R.string.folder_title), Icons.Default.Folder) {
                    menuOpen = false
                    onFolders()
                },
            ),
        )
    }
}
