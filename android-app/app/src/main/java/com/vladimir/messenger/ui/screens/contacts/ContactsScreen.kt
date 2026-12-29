package com.vladimir.messenger.ui.screens.contacts


import com.vladimir.messenger.R
import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuTextAction
import com.vladimir.messenger.ui.components.swipeBack
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import com.vladimir.messenger.ui.components.ApuScrollbar
import com.vladimir.messenger.ui.components.ApuBubbleMutedColor
import com.vladimir.messenger.ui.components.ApuBubbleSurfaceColor
import com.vladimir.messenger.ui.components.ApuBubbleTextColor
import com.vladimir.messenger.ui.components.ApuSearchField
import com.vladimir.messenger.ui.components.ShareContactChooserDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SortByAlpha
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.vladimir.messenger.util.AppShare
import com.vladimir.messenger.data.link.ShortShare
import com.vladimir.messenger.util.OwnInvite
import androidx.compose.ui.Alignment
import com.vladimir.messenger.ui.components.ChatWallpaper
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.domain.model.Chat
import com.vladimir.messenger.domain.model.Contact
import com.vladimir.messenger.ui.screens.chat.ChatClearDialog
import com.vladimir.messenger.ui.screens.chat.FolderPickerDialog
import com.vladimir.messenger.ui.screens.chat.personalChatMenuActions
import com.vladimir.messenger.ui.components.BubbleKind
import com.vladimir.messenger.ui.components.BubbleMenuAction
import com.vladimir.messenger.ui.components.ContactCard
import com.vladimir.messenger.ui.components.HintBubble
import com.vladimir.messenger.ui.components.HintBubbleTextColor
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.draw.clip
import com.vladimir.messenger.ui.components.ApuPremiumContentButton
import com.vladimir.messenger.ui.components.ApuPremiumSpinner
import com.vladimir.messenger.ui.components.ApuPremiumCheckbox
import com.vladimir.messenger.ui.components.DiagnosticsActionStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactsScreen(
    onNavigateBack: () -> Unit,
    /** Открыть переписку: chatId уже найден, contact нужен для шапки. */
    onContactClick: (chatId: String, contact: Contact) -> Unit,
    onAddContactClick: () -> Unit,
    onRenameContactClick: (contactId: String, currentName: String) -> Unit = { _, _ -> },
    onCallContactClick: (contactId: String, contactName: String) -> Unit = { _, _ -> },
    onVideoCallContactClick: (contactId: String, contactName: String) -> Unit = { _, _ -> },
    /**
     * Нижняя панель разделов. Приходит снаружи, из навигации: экран не знает
     * маршрутов и не должен их знать. Пустая по умолчанию, чтобы превью и
     * тесты обходились без навигации.
     */
    bottomBar: @Composable () -> Unit = {},
    viewModel: ContactsViewModel = hiltViewModel()
) {
    val contacts by viewModel.contacts.collectAsState()
    val sortOrder by viewModel.sortOrder.collectAsState()
    val vipPeerIds by viewModel.vipPeerIds.collectAsState()
    var vipOnly by rememberSaveable { mutableStateOf(false) }
    var searchVisible by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    BackHandler(enabled = searchVisible) {
        searchVisible = false
        query = ""
    }
    // In contrast to the address book, a list row also needs the real chat:
    // message preview, time and unread badge live in the chats table.
    val contactChatRows by viewModel.sortedContactChatRows.collectAsState()
    val context = LocalContext.current
    // Подтверждение удаления контакта из меню «⋮» в пузыре.
    var confirmDelete by remember { mutableStateOf<Contact?>(null) }
    // Контакт, которого приглашаем в группы: не null - открыт выбор групп.
    var inviteFor by remember { mutableStateOf<Contact?>(null) }
    var showInviteShare by remember { mutableStateOf(false) }
    // Раунд 175: «Поделиться контактом» - сначала выбор пути (в APU / наружу).
    var shareTarget by remember { mutableStateOf<Contact?>(null) }
    // Меню контакта — то же, что у личного чата на главной (задача 60): очистка и папка спрашивают здесь.
    var confirmClearChat by remember { mutableStateOf<Chat?>(null) }
    var folderPickerKey by remember { mutableStateOf<String?>(null) }

    // Подложка на весь экран, в том числе под верхней панелью.
    Box(
        modifier = Modifier
            .fillMaxSize()
            // Смахивание вправо работает как «Назад».
            .swipeBack(onBack = onNavigateBack),
    ) {
        ChatWallpaper()
        Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        bottomBar = bottomBar,
        topBar = {
            ContactsHeader(
                sortOrder = sortOrder,
                vipOnly = vipOnly,
                onVipFilterChange = { vipOnly = it },
                onBack = onNavigateBack,
                onSort = viewModel::setSortOrder,
                onInvite = { showInviteShare = true },
                onAdd = onAddContactClick,
                searchVisible = searchVisible,
                searchQuery = query,
                onSearchQueryChange = { query = it },
                onSearchOpen = { searchVisible = true },
                onSearchClose = { searchVisible = false; query = "" },
            )
        }
    ) { paddingValues ->
        Column(Modifier.fillMaxSize().padding(paddingValues)) {
            if (vipOnly) {
                ApuTextAction(label = stringResource(R.string.contacts_vip_clear), onClick = { vipOnly = false },
                    modifier = Modifier.padding(horizontal = 12.dp))
            }
            val rows = contactChatRows
            val shown = remember(rows, query, vipOnly, vipPeerIds) {
                filterContacts(rows.orEmpty(), query, vipOnly, vipPeerIds)
            }
            if (rows == null) {
                // База ещё не ответила: пустое состояние НЕ показываем — иначе
                // на вкладке «Контакты» на секунду мигает экран «добавить
                // контакт» с пустым списком (замена владельца 2026-12-21).
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ApuPremiumSpinner(modifier = Modifier.size(36.dp))
                }
            }
            if (rows != null && shown.isEmpty() && rows.isNotEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    // Раунд 48: подсказка в пузыре HintBubble - на обоях и в
                    // ночной теме голый текст не читался.
                    HintBubble {
                        Text(
                            if (query.isBlank() && vipOnly) stringResource(R.string.contacts_no_vip)
                            else stringResource(R.string.contacts_none_found, query),
                            style = MaterialTheme.typography.bodyMedium,
                            color = HintBubbleTextColor,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        if (rows != null && rows.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                // Раунд 48: пустой список контактов тоже в пузыре HintBubble.
                HintBubble {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                    Text(
                        text = stringResource(R.string.contacts_empty),
                        style = MaterialTheme.typography.titleMedium,
                        color = HintBubbleTextColor
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    ApuPremiumContentButton(
                        onClick = onAddContactClick,
                        style = DiagnosticsActionStyle.PRIMARY,
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.chat_add_contact))
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    // Пустой список - самое место, чтобы позвать первого друга.
                    ApuPremiumContentButton(
                        onClick = {
                            showInviteShare = true
                        },
                        style = DiagnosticsActionStyle.QUIET,
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.contacts_invite_friend))
                    }
                    }
                }
            }
        } else if (rows != null) {
            // Бегунок справа: в длинном списке видно, где мы находимся.
            val scrollState = rememberLazyListState()
            Box(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    state = scrollState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    items(
                        items = shown,
                        key = { it.contact.id }
                    ) { row ->
                        val contact = row.contact
                        // Пузырь контакта — тот же ContactCard, что на главной:
                        // он получает настоящий чат, поэтому превью, время и
                        // счётчик непрочитанных совпадают с разделом «Чаты».
                        ContactCard(
                            chat = row.chat,
                            // VIP-статус абонента: золотой значок у имени, как
                            // на главной. Раньше адресная книга его не
                            // показывала, хотя ранг человека уже был известен.
                            peerVip = isVipContact(row, vipPeerIds),
                            // Идём через viewModel: он находит настоящий чат.
                            // Прямая передача contact.id открывала «другой»
                            // чат - пустой и с вечными часиками при отправке.
                            onClick = { viewModel.openChatWith(contact) { id -> onContactClick(id, contact) } },
                            username = contact.username,
                            kind = BubbleKind.Personal,
                            presenceLabel = contactPresenceLabel(
                                isOnline = contact.isOnline,
                                lastSeenAtMs = contact.lastSeenAtMs,
                                labels = presenceLabels(),
                            ),
                            // Меню контакта = меню личного чата с главной (задача 60):
                            // закрепить, открыть, звонки, архив, без звука, непрочитанное,
                            // очистка, папка, блок — плюс свои переименование и удаление контакта.
                            menuActions = personalChatMenuActions(
                                chat = row.chat,
                                onOpenChat = { _, _, _ ->
                                    viewModel.openChatWith(contact) { id -> onContactClick(id, contact) }
                                },
                                onCall = { id, name -> onCallContactClick(id, name) },
                                onVideoCall = { id, name -> onVideoCallContactClick(id, name) },
                                onShareContact = { shareTarget = contact },
                                onTogglePin = { viewModel.togglePin(it) },
                                onToggleArchive = { viewModel.setChatArchived(it.id, !it.isArchived) },
                                onToggleMute = { viewModel.setChatMuted(it.id, !it.isMuted()) },
                                onToggleReadState = { viewModel.toggleChatReadState(it) },
                                onClear = { confirmClearChat = it },
                                onDelete = {},
                                onFolderPicker = { folderPickerKey = it },
                                includeDeleteChat = false,
                            ) + listOf(
                                BubbleMenuAction(
                                    title = stringResource(R.string.chat_rename),
                                    icon = Icons.Default.Edit,
                                    onClick = {
                                        onRenameContactClick(contact.id, contact.displayName)
                                    },
                                ),
                                BubbleMenuAction(
                                    title = stringResource(R.string.contacts_delete),
                                    icon = Icons.Default.Delete,
                                    destructive = true,
                                    onClick = { confirmDelete = contact },
                                ),
                            ),
                        )
                    }
                }
                ApuScrollbar(state = scrollState)
            }
        }
        }
    }
    }

    // Подтверждение удаления контакта.
    confirmDelete?.let { contact ->
        ApuSettingsDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(stringResource(R.string.contacts_delete_title)) },
            text = { Text(stringResource(R.string.contacts_remove_body, contact.displayName)) },
            confirmButton = {
                ApuTextAction(
                    label = stringResource(R.string.action_delete),
                    onClick = {
                    viewModel.deleteContact(contact.id)
                    confirmDelete = null
                },
                )
            },
            dismissButton = {
                ApuTextAction(label = stringResource(R.string.action_cancel), onClick = { confirmDelete = null })
            },
        )
    }

    // Очистка переписки из меню контакта: тот же диалог, что на главной.
    confirmClearChat?.let { chat ->
        ChatClearDialog(chat = chat, onDismiss = { confirmClearChat = null }) { both ->
            viewModel.clearChatHistory(chat.id, both)
            confirmClearChat = null
        }
    }

    // «В папку…» из меню контакта: тот же выбор папок, что на главной.
    folderPickerKey?.let { key ->
        FolderPickerDialog(chatKey = key, onDismiss = { folderPickerKey = null })
    }

    // Раунд 200: перед отправкой приглашения спрашиваем про APK.
    if (showInviteShare) {
        com.vladimir.messenger.ui.components.InviteAttachDialog(
            title = stringResource(R.string.chat_invite_apu),
            onDismiss = { showInviteShare = false },
            onShare = { attach ->
                showInviteShare = false
                OwnInvite.link(context)?.let { link ->
                    ShortShare.shareInvite(
                        context, OwnInvite.displayName(context), link, attach,
                    )
                }
            },
        )
    }

    // Выбор групп для приглашения: список с поиском, можно отметить несколько.
    inviteFor?.let { contact ->
        InviteToGroupsDialog(
            contactName = contact.displayName,
            // Владелец 2026-12-24: группы, где человек уже состоит, не показываем.
            groups = remember(contact.id) { viewModel.invitableGroupsFor(contact.id) }
                .collectAsStateWithLifecycle<List<InvitableGroup>?>(null)
                .value ?: emptyList(),
            onDismiss = { inviteFor = null },
            // В APU — отдельным приглашением в сообщества, без сообщения в личку.
            onSendInApp = { ids ->
                inviteFor = null
                viewModel.sendGroupInvites(contact.id, contact.displayName, ids)
            },
            // Через другие приложения: тем, у кого APU ещё не стоит.
            onShare = { ids, attachApk ->
                inviteFor = null
                viewModel.buildGroupInvites(ids) { invites ->
                    AppShare.shareGroupInvites(context, invites, attachApk)
                }
            },
        )
    }

    // Раунд 175: выбор адресата внутри APU - выбранному уходит ссылка контакта.
    shareTarget?.let { shared ->
        ShareContactChooserDialog(
            sharedName = shared.displayName,
            contacts = viewModel.contacts.collectAsState().value.filter { it.id != shared.id },
            onDismiss = { shareTarget = null },
            onSend = { recipients ->
                viewModel.sendContactCards(recipients, shared)
            },
        )
    }

    // Короткий отчёт об отправке приглашения.
    val toast by viewModel.toast.collectAsState()
    LaunchedEffect(toast) {
        val message = toast
        if (message != null) {
            android.widget.Toast.makeText(
                context,
                message,
                android.widget.Toast.LENGTH_SHORT,
            ).show()
            viewModel.consumeToast()
        }
    }
}

/**
 * Меню сортировки адресной книги. Это тоже светлый APU-пузырь: обычное тёмное
 * меню Material на обоях выглядело бы отдельным, чужим слоем интерфейса.
 */
@Composable
internal fun ContactSortMenu(
    expanded: Boolean,
    selected: ContactSortOrder,
    onDismiss: () -> Unit,
    onSelect: (ContactSortOrder) -> Unit,
    vipOnly: Boolean = false,
    onVipFilterChange: (Boolean) -> Unit = {},
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = Modifier
            .widthIn(min = 232.dp)
            .padding(6.dp),
        shape = RoundedCornerShape(22.dp),
        containerColor = ApuBubbleSurfaceColor,
        tonalElevation = 0.dp,
        shadowElevation = 14.dp,
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.30f),
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(
                    R.string.contacts_sort_desc,
                    stringResource(selected.titleRes),
                ),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                color = ApuBubbleTextColor,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(1f))
        }
        Spacer(Modifier.height(2.dp))
        ContactSortOrder.entries.forEach { order ->
            val isSelected = order == selected
            val icon = when (order) {
                ContactSortOrder.LAST_ACTIVITY -> Icons.Default.AccessTime
                ContactSortOrder.ALPHABETICAL -> Icons.Default.SortByAlpha
                ContactSortOrder.ONLINE_FIRST -> Icons.Default.Wifi
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        if (isSelected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        } else {
                            androidx.compose.ui.graphics.Color.Transparent
                        },
                    )
                    .clickable(
                        role = Role.RadioButton,
                        onClick = { onSelect(order) },
                    )
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(
                            if (isSelected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)
                            } else {
                                ApuBubbleMutedColor.copy(alpha = 0.10f)
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (isSelected) MaterialTheme.colorScheme.primary else ApuBubbleMutedColor,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(order.titleRes),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (isSelected) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Medium,
                        color = ApuBubbleTextColor,
                        maxLines = 1,
                    )
                    Text(
                        text = stringResource(order.descRes),
                        style = MaterialTheme.typography.labelSmall,
                        color = ApuBubbleMutedColor,
                        maxLines = 1,
                    )
                }
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = stringResource(R.string.contacts_selected),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        VipFilterMenuItem(checked = vipOnly, onChange = onVipFilterChange)
    }
}

/**
 * Диалог «Пригласить в группу или канал»: свои группы и каналы, поиск по названию,
 * отметки на нескольких сразу. Одна ссылка годится и тем, у кого APU уже
 * стоит, и тем, кому его ещё ставить - в тексте есть ссылка на установку.
 */
@Composable
private fun InviteToGroupsDialog(
    contactName: String,
    groups: List<InvitableGroup>,
    onDismiss: () -> Unit,
    onSendInApp: (List<String>) -> Unit,
    /** Раунд 198: вторым аргументом - «приложить установочный APK». */
    onShare: (List<String>, Boolean) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val selected = remember { mutableStateListOf<String>() }
    // Раунд 198: получатель извне может быть без APU - по умолчанию
    // прикладываем установочный APK; галочка позволяет не таскать 40 МБ.
    var attachApk by remember { mutableStateOf(true) }
    val shown = remember(groups, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) groups else groups.filter { it.title.lowercase().contains(q) }
    }
    val listState = rememberLazyListState()

    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.contacts_invite_title, contactName)) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                ApuSearchField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = stringResource(R.string.contacts_search_group),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { attachApk = !attachApk }
                        .padding(horizontal = 4.dp),
                ) {
                    ApuPremiumCheckbox(checked = attachApk, onCheckedChange = { attachApk = it })
                    Text(
                        stringResource(R.string.contacts_attach_apk),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Spacer(Modifier.height(4.dp))
                if (groups.isEmpty()) {
                    Text(
                        stringResource(R.string.contacts_no_invite_groups),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else if (shown.isEmpty()) {
                    Text(
                        stringResource(R.string.contacts_nothing_found, query),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                    ) {
                        items(items = shown, key = { it.id }) { group ->
                            // Владелец 2026-12-24: «такие группы должны быть видны
                            // серыми в которых абонент уже состоит» — строка
                            // видна, но выбрать её нельзя.
                            val member = group.alreadyMember
                            // Уже состоит — серая галочка, а не пустой квадрат (v653).
                            val checked = member || selected.contains(group.id)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable(enabled = !member) {
                                        if (checked) selected.remove(group.id)
                                        else selected.add(group.id)
                                    }
                                    .padding(horizontal = 4.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ApuPremiumCheckbox(
                                    checked = checked,
                                    enabled = !member,
                                    onCheckedChange = {
                                        if (checked) selected.remove(group.id)
                                        else selected.add(group.id)
                                    },
                                )
                                Spacer(Modifier.width(4.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        group.title.ifBlank {
                                            if (group.isChannel) stringResource(R.string.contacts_channel) else stringResource(R.string.contacts_group)
                                        },
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = if (member) ApuBubbleMutedColor else ApuBubbleTextColor,
                                    )
                                    Text(
                                        if (member) {
                                            stringResource(R.string.chat_invite_already_member)
                                        } else {
                                            (if (group.isChannel) stringResource(R.string.contacts_channel) else stringResource(R.string.contacts_group)) +
                                                " • " + stringResource(R.string.contacts_members_tpl, group.memberCount)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (member) ApuBubbleMutedColor else ApuBubbleTextColor,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                ApuPremiumContentButton(
                    onClick = { onSendInApp(selected.toList()) },
                    style = DiagnosticsActionStyle.PRIMARY,
                    enabled = selected.isNotEmpty(),
                ) {
                    Icon(Icons.Default.Send, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.contacts_send_in_apu))
                }
                ApuTextAction(
                    label = stringResource(R.string.contacts_other_app),
                    onClick = { onShare(selected.toList(), attachApk) },
                    enabled = selected.isNotEmpty(),
                    icon = Icons.Default.Share,
                )
            }
        },
        dismissButton = {
            ApuTextAction(label = stringResource(R.string.action_cancel), onClick = onDismiss)
        },
    )
}
