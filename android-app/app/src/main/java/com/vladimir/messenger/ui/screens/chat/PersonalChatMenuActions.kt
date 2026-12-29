package com.vladimir.messenger.ui.screens.chat

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Markunread
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.R
import com.vladimir.messenger.domain.model.Chat
import com.vladimir.messenger.ui.components.BubbleMenuAction

/**
 * Действия меню «⋮» личного чата главного списка.
 *
 * Отдельный файл — список экранов большой; шов держит отдельно формирование
 * подписей/иконок и передачу действий, не меняя поведение самих пунктов.
 */
@Composable
internal fun personalChatMenuActions(
    chat: Chat,
    onOpenChat: (chatId: String, contactName: String, contactId: String) -> Unit,
    onCall: (contactId: String, contactName: String) -> Unit,
    onVideoCall: (contactId: String, contactName: String) -> Unit,
    onShareContact: (Chat) -> Unit,
    onTogglePin: (Chat) -> Unit,
    onToggleArchive: (Chat) -> Unit,
    onToggleMute: (Chat) -> Unit,
    onToggleReadState: (chatId: String) -> Unit,
    onClear: (Chat) -> Unit,
    onDelete: (Chat) -> Unit,
    /** Ручная папка открытой вкладки, если чат сейчас в ней (пункт «Убрать из папки»). */
    currentFolder: com.vladimir.messenger.data.folder.ChatFolder? = null,
    /** Открыть выбор папки по ключу чата (диалог живёт на экране списка). */
    onFolderPicker: (String) -> Unit = {},
    /** Экран контактов переиспользует это меню, но со своим удалением (контакта), а не чата. */
    includeDeleteChat: Boolean = true,
): List<BubbleMenuAction> {
    // Чёрный список: состояние собеседника и само действие — здесь же в меню.
    val context = LocalContext.current
    val blockedIds by com.vladimir.messenger.data.block.BlocklistStore.blockedIds.collectAsState()
    val blocked = chat.contactId in blockedIds
    // Приглашение собеседника в группу/канал — тот же сценарий, что в открытом чате.
    var inviteOpen by remember(chat.id) { mutableStateOf(false) }
    if (inviteOpen) {
        ChatCommunityInviteFlow(chat.id, chat.contactId, chat.contactName) { inviteOpen = false }
    }
    return listOfNotNull(
    BubbleMenuAction(
        title = if (chat.isPinned) stringResource(R.string.menu_unpin) else stringResource(R.string.menu_pin),
        icon = Icons.Filled.PushPin,
        onClick = { onTogglePin(chat) },
    ),
    BubbleMenuAction(
        title = stringResource(R.string.menu_open_chat),
        icon = Icons.Default.Forum,
        onClick = { onOpenChat(chat.id, chat.contactName, chat.contactId) },
    ),
    if (!blocked) BubbleMenuAction(
        title = stringResource(R.string.menu_call),
        icon = Icons.Default.Call,
        onClick = { onCall(chat.contactId, chat.contactName) },
    ) else null,
    if (!blocked) BubbleMenuAction(
        title = stringResource(R.string.menu_video_call),
        icon = Icons.Default.Videocam,
        onClick = { onVideoCall(chat.contactId, chat.contactName) },
    ) else null,
    BubbleMenuAction(
        title = stringResource(R.string.menu_share_contact),
        icon = Icons.Default.Share,
        onClick = { onShareContact(chat) },
    ),
    if (!blocked && chat.contactId.isNotBlank()) BubbleMenuAction(
        title = stringResource(R.string.contacts_invite_to_group_or_channel),
        icon = Icons.Default.GroupAdd,
        onClick = { inviteOpen = true },
    ) else null,
    // Архив и беззвучный режим переключаются; подпись показывает следующий шаг.
    BubbleMenuAction(
        title = if (chat.isArchived) stringResource(R.string.menu_unarchive) else stringResource(R.string.menu_archive),
        icon = Icons.Default.Archive,
        onClick = { onToggleArchive(chat) },
    ),
    BubbleMenuAction(
        title = if (chat.isMuted()) stringResource(R.string.menu_unmute) else stringResource(R.string.menu_mute),
        icon = if (chat.isMuted()) Icons.Default.NotificationsActive else Icons.Default.NotificationsOff,
        onClick = { onToggleMute(chat) },
    ),
    BubbleMenuAction(
        title = if (chat.unreadCount > 0) {
            stringResource(R.string.menu_mark_read)
        } else {
            stringResource(R.string.menu_mark_unread)
        },
        icon = if (chat.unreadCount > 0) Icons.Default.DoneAll else Icons.Default.Markunread,
        onClick = { onToggleReadState(chat.id) },
    ),
    BubbleMenuAction(
        title = stringResource(R.string.menu_clear_chat),
        icon = Icons.Default.CleaningServices,
        onClick = { onClear(chat) },
    ),
    // Папки: в ручной папке открытой вкладки чат можно убрать в один тап;
    // «В папку…» открывает выбор папки (добавить/убрать по галочкам).
    if (currentFolder != null && currentFolder.rule == com.vladimir.messenger.data.folder.ChatFolder.Rule.CUSTOM &&
        com.vladimir.messenger.data.folder.ChatFolder.personalKey(chat.id) in currentFolder.chatKeys
    ) BubbleMenuAction(
        title = stringResource(R.string.folder_menu_remove),
        icon = Icons.Default.FolderOpen,
        onClick = {
            com.vladimir.messenger.data.folder.ChatFolderStore.setChatIncluded(context, currentFolder.id, com.vladimir.messenger.data.folder.ChatFolder.personalKey(chat.id), false)
            android.widget.Toast.makeText(context, context.getString(R.string.folder_removed_toast, currentFolder.name), android.widget.Toast.LENGTH_SHORT).show()
        },
    ) else null,
    BubbleMenuAction(
        title = stringResource(R.string.folder_menu_add),
        icon = Icons.Default.Folder,
        onClick = { onFolderPicker(com.vladimir.messenger.data.folder.ChatFolder.personalKey(chat.id)) },
    ),
    BubbleMenuAction(
        title = stringResource(if (blocked) R.string.blocklist_unblock else R.string.blocklist_block),
        icon = Icons.Default.Block,
        onClick = {
            if (blocked) com.vladimir.messenger.data.block.BlocklistStore.unblock(context, chat.contactId)
            else com.vladimir.messenger.data.block.BlocklistStore.block(context, chat.contactId, chat.contactName)
        },
    ),
    if (includeDeleteChat) BubbleMenuAction(
        title = stringResource(R.string.menu_delete_chat),
        icon = Icons.Default.Delete,
        destructive = true,
        onClick = { onDelete(chat) },
    ) else null,
    )
}
