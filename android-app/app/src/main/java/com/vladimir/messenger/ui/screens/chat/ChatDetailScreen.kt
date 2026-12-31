package com.vladimir.messenger.ui.screens.chat

import com.vladimir.messenger.ui.motion.scrollToItemWithMotion
import com.vladimir.messenger.ui.motion.JumpToItemOnce
import com.vladimir.messenger.ui.components.messageAppearance
import com.vladimir.messenger.ui.components.ApuAction
import com.vladimir.messenger.ui.components.ConversationHeader
import com.vladimir.messenger.ui.components.ApuPremiumSpinner
import com.vladimir.messenger.ui.components.ApuBubbleTextColor
import com.vladimir.messenger.ui.components.ApuBubbleMutedColor
import com.vladimir.messenger.ui.components.ApuBubbleAccentColor
import com.vladimir.messenger.R
import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.ui.components.ApuFormTextField
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuPremiumDialog
import com.vladimir.messenger.ui.components.ApuTextAction
import com.vladimir.messenger.ui.components.BulkSelectionTopBar
import com.vladimir.messenger.ui.components.PeerAvatar
import com.vladimir.messenger.ui.theme.AvatarStore
import com.vladimir.messenger.ui.components.ApuBubbleCard
import com.vladimir.messenger.ui.components.ApuBubbleLinkColor
import com.vladimir.messenger.ui.components.apuBubbleSurface
import com.vladimir.messenger.ui.components.swipeBack
import androidx.compose.foundation.layout.*
import com.vladimir.messenger.ui.components.ChatWallpaper
import com.vladimir.messenger.ui.components.bubbleModifier; import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.detectTapGestures
import com.vladimir.messenger.ui.components.PeerContactActionsViewModel
import com.vladimir.messenger.ui.components.NotificationMuteDialog
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.ui.components.FileTransferBubble
import com.vladimir.messenger.ui.components.MessageBubble
import com.vladimir.messenger.data.local.MessagePinPolicy
import com.vladimir.messenger.domain.model.Message
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChatDetailScreen(
    chatId: String,
    contactName: String,
    contactId: String = "",
    onBackClick: () -> Unit,
    onRenameClick: (contactId: String, currentName: String) -> Unit = { _, _ -> },
    onCallClick: (contactId: String, contactName: String) -> Unit = { _, _ -> },
    onVideoCallClick: (contactId: String, contactName: String) -> Unit = { _, _ -> },
    /** Раунд 176: открыть добавление контакта по ссылке из карточки в чате. */
    onAddContactInvite: (String) -> Unit = {},
    /** Добавить собеседника из профиля в контакты. */
    onAddPeerContact: (peerId: String, peerName: String) -> Unit = { _, _ -> },
    /** Раунд 203: тап по источнику пересылки - открыть чат друга. */
    onOpenChat: (chatId: String, contactName: String, contactId: String) -> Unit = { _, _, _ -> },
    /** Раунд 203: тап по источнику пересылки - открыть группу/канал (тему). */
    onOpenGroup: (groupId: String, topicId: String?) -> Unit = { _, _ -> },
    /** Раунд 203: источника нет на телефоне - карточка «Вступить»/«Подписаться». */
    onJoinByLink: (link: String) -> Unit = {},
    targetMsgId: String? = null,
    viewModel: ChatDetailViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val peerContactActions: PeerContactActionsViewModel = hiltViewModel()
    val peerContactIds by peerContactActions.contactIds.collectAsStateWithLifecycle()
    val peerBlocked = contactId.isNotBlank() && contactId in com.vladimir.messenger.data.block.BlocklistStore.blockedIds.collectAsStateWithLifecycle().value // чёрный список: плашка вместо ввода, звонки в шапке выключены
    var wallpaperPulse by remember(chatId) { mutableIntStateOf(0) }; val recentIds = com.vladimir.messenger.ui.components.rememberRecentMessageIds(chatId, remember(uiState.messages) { uiState.messages.takeLast(20).map { it.id } }, com.vladimir.messenger.ui.motion.animationPreferences().sendAppearance, !uiState.isLoading && uiState.historyError == null)
    val deleteEffect = com.vladimir.messenger.ui.components.rememberMessageDeleteEffect(chatId); com.vladimir.messenger.ui.components.TrackOpenChat(chatId)  // этот чат читают: плашку не мигать
    var showWallpaper by remember { mutableStateOf(false) }; var showCommunityInvite by remember(chatId) { mutableStateOf(false) }
    if (showCommunityInvite) ChatCommunityInviteFlow(chatId, contactId, contactName) { showCommunityInvite = false }; if (showWallpaper) com.vladimir.messenger.ui.components.ConversationWallpaperDialog(
        scope = "direct:$chatId", onDismiss = { showWallpaper = false })
    val scheduledAll by com.vladimir.messenger.data.schedule.ScheduledSendStore.items.collectAsStateWithLifecycle()
    val storeContext = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(storeContext) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.vladimir.messenger.data.schedule.ScheduledSendStore.load(storeContext)
        }
    }
    val textColorRevision by com.vladimir.messenger.data.textcolor.TextColorSettingsStore.revision
        .collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        com.vladimir.messenger.data.textcolor.TextColorSettingsStore.initialize(storeContext)
    }
    // Раунд 189: результат «Вступить/Подписаться» - всплывающей подсказкой.
    val inviteStatus by viewModel.inviteStatus.collectAsStateWithLifecycle()
    val toastContext = LocalContext.current
    LaunchedEffect(inviteStatus) {
        inviteStatus?.let {
            android.widget.Toast.makeText(toastContext, it, android.widget.Toast.LENGTH_LONG).show()
            viewModel.consumeInviteStatus()
        }
    }
    val listState = rememberLazyListState()
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var activeMessage by remember { mutableStateOf<Message?>(null) }
    var showCopyDialog by remember { mutableStateOf<Message?>(null) }
    val messageSelection = rememberDirectMessageSelection(chatId)
    val selectedMessageIds = messageSelection.ids
    // Раунд 203: «Поделиться в APU» - пересылка с указанием источника.
    var forwardMessages by remember { mutableStateOf<List<Message>?>(null) }
    var showDeleteSelectedConfirm by remember { mutableStateOf(false) }
    val fwdScope = androidx.compose.runtime.rememberCoroutineScope()
    val localSettingsScope = androidx.compose.runtime.rememberCoroutineScope()
    var localSettingsUndo by remember { mutableStateOf<LocalSettingsUndo?>(null) }
    // Раунд 203: подтверждение пересылки - плашка по центру экрана.
    var fwdSent by remember { mutableStateOf(false) }
    if (fwdSent) {
        com.vladimir.messenger.ui.components.ForwardSentOverlay(visible = true, onTimeout = { fwdSent = false })
    }
    // Раунд 135: подтверждение «удалить у всех» - действие необратимое.
    var deleteForAllTarget by remember { mutableStateOf<Message?>(null) }
    var editTarget by remember { mutableStateOf<Message?>(null) }
    // Сообщение, для которого открыт выбор реакции.
    var reactionFor by remember { mutableStateOf<String?>(null) }
    // Текст, открытый в окне выделения части.
    var selectTextOf by remember { mutableStateOf<String?>(null) }

    // Сброс выделения и диалога копирования
    fun resetSelection() {
        activeMessage = null
        showCopyDialog = null
    }

    val context = LocalContext.current
    var showVideoNoteRecorder by remember(chatId) { mutableStateOf(false) }
    com.vladimir.messenger.ui.components.VideoNoteRecordingDialog(
        visible = showVideoNoteRecorder,
        onDismiss = { showVideoNoteRecorder = false },
        onReady = { uri ->
            showVideoNoteRecorder = false
            viewModel.onFileSelected(uri)
        },
        onError = {
            showVideoNoteRecorder = false
            android.widget.Toast.makeText(context, context.getString(R.string.video_note_prepare_failed), android.widget.Toast.LENGTH_LONG).show()
        },
    )

    // «Поделиться координатами»: фикс ждёт подтверждения в диалоге -
    // координаты приватны, поэтому сначала показываем, что именно уйдёт.
    var locationFix by remember {
        mutableStateOf<com.vladimir.messenger.data.location.CurrentLocation.Fix?>(null)
    }
    val (requestLocation, isLocating) = com.vladimir.messenger.ui.components.rememberShareLocationAction(
        onReady = { locationFix = it },
        onError = { viewModel.showLocationNotice(it) },
    )

    // F3: системный выбор файла (SAF) → зашифрованная подготовка → durable отправка
    // Каталог GIF (кнопка «GIF» у скрепки).
    var showGifCatalog by remember { mutableStateOf(false) }

    // р252: опрос в личном чате. Вопрос уходит обычным сообщением, варианты -
    // конвертом APUPOLL1 (ранг 3 проверяет ViewModel).
    var showCreatePoll by remember { mutableStateOf(false) }
    var openPollMessageId by remember { mutableStateOf<String?>(null) }
    DirectPollDialogs(
        showCreate = showCreatePoll,
        onDismissCreate = { showCreatePoll = false },
        onCreate = viewModel::createPoll,
        polls = uiState.polls,
        openMessageId = openPollMessageId,
        onDismissOpen = { openPollMessageId = null },
        onToggle = { poll, index -> viewModel.togglePollChoice(poll, index) },
        onClose = { viewModel.closePoll(it) },
    )

    if (showGifCatalog) {
        androidx.compose.runtime.DisposableEffect(viewModel) { onDispose { viewModel.closeGifCatalog() } }
        // Раунд 138: единая панель ввода - Эмодзи / Гиф / Стикеры в одном
        // пузыре, сверху лента пузырей разделов, следящая за прокруткой.
        val stickerEntries by viewModel.stickerEntries.collectAsStateWithLifecycle()
        val stickerRecents by viewModel.stickerRecents.collectAsStateWithLifecycle()
        val swarmStickers by viewModel.swarmStickers.collectAsStateWithLifecycle()
        com.vladimir.messenger.ui.components.InputPanelDialog(
            myGifs = uiState.myGifs,
            swarmGifs = uiState.swarmGifs,
            swarmStatus = uiState.swarmStatus,
            items = uiState.gifItems,
            next = uiState.gifNext,
            loading = uiState.gifLoading,
            error = uiState.gifError,
            notice = uiState.gifNotice,
            onSearch = { viewModel.searchGifs(it) },
            onMore = { viewModel.searchGifs(more = true) },
            onAttach = { item ->
                showGifCatalog = false
                viewModel.attachGif(item)
            },
            onAttachLocal = { entry ->
                showGifCatalog = false
                viewModel.attachLocalGif(entry.sha256)
            },
            onRequestSwarm = { swarm ->
                // Раунд 129: выбрал - окно закрылось, показан чат с карточкой.
                showGifCatalog = false
                viewModel.requestSwarmGif(swarm)
            },
            onRequestThumbs = { viewModel.requestPeerThumbs(it) },
            onAddOwnGif = { uri -> viewModel.addOwnGif(uri) },
            stickers = stickerEntries,
            stickerRecents = stickerRecents,
            swarmStickers = swarmStickers,
            onSticker = {
                // Раунд 170: выбрал стикер - окно закрывается, видно чат.
                showGifCatalog = false
                viewModel.sendSticker(it)
            },
            onAddSticker = { uri -> viewModel.addSticker(uri) },
            onAddStickerZip = { uri -> viewModel.addStickerZip(uri) },
            onRemoveSticker = { viewModel.removeSticker(it) },
            // Раунд 206: пустые плитки сами докачиваются; ↻ - всем держателям.
            onAutoFetchSticker = { viewModel.autoFetchSticker(it) },
            onRetryFetchSticker = { viewModel.retryFetchSticker(it) },
            onRemoveGif = { viewModel.removeOwnGif(it.sha256) },
            onRequestSwarmSticker = { swarm ->
                showGifCatalog = false
                viewModel.requestSwarmSticker(swarm)
            },
            onEmoji = { emoji -> viewModel.onInputTextChanged(uiState.inputText + emoji) },
            onOpened = { viewModel.refreshStickers() },
            onDismiss = {
                showGifCatalog = false
            },
        )
    }
    // Фото из чата: снять камерой или взять из галереи, поправить, подписать.
    val photoAttach = com.vladimir.messenger.ui.components.rememberChatPhotoAttach(onReady = viewModel::onFileSelected, onReadyBatch = viewModel::onFilesSelected)
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        // Картинка сперва открывается в редакторе с подписью, прочие файлы
        // уходят прежним путём, без правок.
        uri?.let { picked -> if (!photoAttach.openEditorIfImage(picked)) viewModel.onFileSelected(picked) }
    }
    val retryFilePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> viewModel.onRetryFilePickerResult(uri) }
    LaunchedEffect(uiState.pendingRetryFilePickerId) {
        uiState.pendingRetryFilePickerId?.let { messageId ->
            retryFilePicker.launch(arrayOf("*/*"))
            viewModel.onRetryFilePickerLaunched(messageId)
        }
    }

    // F3: экспорт принятого файла — системный диалог «куда сохранить»
    val savePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        viewModel.onSaveTargetPicked(uri)
    }
    val pendingSave = uiState.pendingSave
    LaunchedEffect(pendingSave) {
        pendingSave?.let { transfer -> savePicker.launch(transfer.displayName) }
    }

    ChatHistoryPagingEffect(listState, viewModel::loadOlderMessages)

    // SnackBar для ошибок
    val snackbarHostState = remember { SnackbarHostState() }
    val displayedError = MessagePinPolicy.visibleError(uiState.error, uiState.pinned.size)
    LaunchedEffect(displayedError) {
        displayedError?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearError()
        }
    }

    // Карточка собеседника: открывается тапом по имени в шапке.
    var showPeerProfile by remember { mutableStateOf(false) }
    var showNotificationMuteDialog by remember { mutableStateOf(false) }
    var confirmBlockPeer by remember { mutableStateOf(false) } // чёрный список: подтверждение блокировки из меню чата (не нашлась владельцем в v648 — кнопки не было в этом меню)

    DirectPeerProfileDialogs(
        visible = showPeerProfile,
        uiState = uiState,
        viewModel = viewModel,
        contactId = contactId,
        contactName = contactName,
        isContact = contactId in peerContactIds,
        onDismiss = { showPeerProfile = false },
        onAddContact = onAddPeerContact,
        onRename = onRenameClick,
        onCall = onCallClick,
    )
    DirectMessageSelectionDeleteDialog(
        visible = showDeleteSelectedConfirm,
        onDismiss = { showDeleteSelectedConfirm = false },
        onConfirm = {
            showDeleteSelectedConfirm = false
            selectedMessageIds.toList().forEach(viewModel::deleteMessageForMe)
            messageSelection.clear()
        },
    )
    // Чёрный список: блокировка из меню чата — с подтверждением, как в профиле.
    BlockPeerConfirmDialog(visible = confirmBlockPeer, onDismiss = { confirmBlockPeer = false }, onConfirm = {
        com.vladimir.messenger.data.block.BlocklistStore.block(context, contactId, contactName); confirmBlockPeer = false
    })

    // Подложка на весь экран, в том числе под верхней панелью.
    Box(
        modifier = Modifier
            .fillMaxSize()
            // Смахивание вправо работает как «Назад».
            .swipeBack(onBack = onBackClick),
    ) {
        ChatWallpaper(scope = "direct:$chatId"); com.vladimir.messenger.ui.components.ChatSendGlow(wallpaperPulse)
        // Раунд 266: клавиатура не закрывает переписку - список сообщений
        // сжимается над клавиатурой, последние сообщения видны сразу.
        Scaffold(
        modifier = Modifier.imePadding(),
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (selectedMessageIds.isNotEmpty()) {
                val selected = uiState.messages.filter { it.id in selectedMessageIds }
                BulkSelectionTopBar(
                    selectedCount = selectedMessageIds.size,
                    onClear = messageSelection::clear,
                    actions = listOf(
                        ApuAction(
                            title = stringResource(R.string.chat_forward_selected_apu),
                            icon = Icons.Default.Send,
                        ) {
                            if (selected.isNotEmpty()) forwardMessages = selected
                            messageSelection.clear()
                        },
                        ApuAction(
                            title = stringResource(R.string.channel_share_selected),
                            icon = Icons.Default.Share,
                        ) {
                            val text = selected.joinToString("\n\n") {
                                com.vladimir.messenger.util.ForwardMarker.stripHeader(
                                    com.vladimir.messenger.util.QuietMessage.strip(it.content),
                                )
                            }.trim()
                            com.vladimir.messenger.ui.components.shareSelectedText(
                                storeContext, text, storeContext.getString(R.string.channel_share_selected),
                            )
                            messageSelection.clear()
                        },
                        ApuAction(
                            title = stringResource(R.string.chat_delete_selected_action),
                            icon = Icons.Default.Delete,
                            destructive = true,
                        ) { showDeleteSelectedConfirm = true },
                    ),
                )
            } else {
            val headerAvatars by AvatarStore.avatars.collectAsStateWithLifecycle()
            val canCall = contactId.startsWith("pk_")
            val notificationsMuted = uiState.mutedUntilMs > System.currentTimeMillis()
            ConversationHeader(
                name = contactName,
                status = when {
                    uiState.isPeerTyping -> stringResource(R.string.chat_typing)
                    uiState.isContactOnline -> stringResource(R.string.chat_online)
                    else -> stringResource(R.string.chat_offline)
                },
                active = uiState.isPeerTyping || uiState.isContactOnline,
                onBack = onBackClick,
                onProfile = { showPeerProfile = true },
                avatar = if (contactId.isNotBlank()) ({
                    PeerAvatar(name = contactName, avatarB64 = headerAvatars[contactId],
                        vip = uiState.peerVip || uiState.selfVip, size = 30.dp, peerId = contactId)
                }) else null,
                vip = uiState.peerVip,
                actions = listOfNotNull(
                    ApuAction(title = stringResource(R.string.action_search), icon = Icons.Default.Search,
                        onClick = { searchOpen = !searchOpen; if (!searchOpen) searchQuery = "" }),
                    ApuAction(title = stringResource(R.string.menu_call), icon = Icons.Default.Call,
                        enabled = canCall && uiState.canCall && !peerBlocked, onClick = { onCallClick(contactId, contactName) }),
                    ApuAction(title = stringResource(R.string.menu_video_call), icon = Icons.Default.Videocam,
                        enabled = canCall && uiState.canVideoCall && !peerBlocked, onClick = { onVideoCallClick(contactId, contactName) }),
                    if (contactId.isNotBlank() && !uiState.isSelfChat) ApuAction(title = stringResource(R.string.contacts_invite_to_group_or_channel), icon = Icons.Default.GroupAdd, onClick = { showCommunityInvite = true }) else null, if (contactId.isNotBlank()) ApuAction(title = stringResource(R.string.chat_rename),
                        icon = Icons.Default.Edit, onClick = { onRenameClick(contactId, contactName) }) else null,
                    ApuAction(title = stringResource(R.string.conversation_wallpaper), icon = Icons.Default.Wallpaper,
                        onClick = { showWallpaper = true }),
                    ApuAction(
                        title = stringResource(R.string.chat_reset_local_settings),
                        icon = Icons.Default.RestartAlt,
                        onClick = {
                            localSettingsScope.launch {
                                val scope = "direct:$chatId"
                                val previousWallpaper = com.vladimir.messenger.data.wallpaper.ConversationWallpaper.personal(context, scope)
                                val previousTextColor = com.vladimir.messenger.data.textcolor.TextColorSettingsStore.scopeOverride(context, scope)
                                com.vladimir.messenger.data.wallpaper.ConversationWallpaper.setPersonal(context, scope, null)
                                com.vladimir.messenger.data.textcolor.TextColorSettingsStore.resetScope(context, scope)
                                localSettingsUndo = LocalSettingsUndo(scope, previousWallpaper, previousTextColor)
                            }
                        },
                    ),
                    ApuAction(title = stringResource(if (notificationsMuted) R.string.chat_change_mute else R.string.menu_mute),
                        icon = if (notificationsMuted) Icons.Default.NotificationsActive else Icons.Default.NotificationsOff,
                        onClick = { showNotificationMuteDialog = true }),
                    // Чёрный список в меню чата: разблокировка — сразу, блокировка — через подтверждение выше.
                    if (contactId.isNotBlank() && !uiState.isSelfChat) ApuAction(title = stringResource(if (peerBlocked) R.string.blocklist_unblock else R.string.blocklist_block), icon = Icons.Default.Block, destructive = !peerBlocked,
                        onClick = { if (peerBlocked) com.vladimir.messenger.data.block.BlocklistStore.unblock(context, contactId) else confirmBlockPeer = true }) else null,
                ),
            )
            }
        },
        bottomBar = {
            if (peerBlocked && selectedMessageIds.isEmpty()) {
                BlockedComposerNotice(contactId = contactId)
            } else if (selectedMessageIds.isNotEmpty()) {
                Spacer(Modifier.height(0.dp))
            } else {
            // р252: кнопка опроса — одна и та же для открытого и закрытого ранга.
            val directPollEntry: () -> Unit = {
                if (uiState.canCreatePoll) showCreatePoll = true else viewModel.onCreatePollLocked()
            }
            MessageInputBar(
                text         = uiState.inputText,
                onTextChange = viewModel::onInputTextChanged,
                onSend       = { val hasText = uiState.inputText.isNotBlank(); viewModel.onSendMessage(); if (hasText) wallpaperPulse++ },
                onSendChoice = { choice ->
                    val sendAt = choice.sendAtMs
                    if (sendAt == null) {
                        val hasText = uiState.inputText.isNotBlank(); viewModel.onSendMessage(quiet = choice.quiet); if (hasText) wallpaperPulse++
                    } else {
                        val text = uiState.inputText.trim()
                        if (text.isNotEmpty()) {
                            com.vladimir.messenger.worker.ScheduledSendWorker.enqueue(
                                context,
                                com.vladimir.messenger.data.schedule.ScheduledSendStore.Item(
                                    id = java.util.UUID.randomUUID().toString(),
                                    isGroup = false,
                                    targetId = chatId,
                                    topicId = "",
                                    text = text,
                                    sendAtMs = sendAt,
                                    quiet = choice.quiet,
                                ),
                            )
                            viewModel.onInputTextChanged("")
                        }
                    }
                },
                scheduled    = scheduledAll.filter { !it.isGroup && it.targetId == chatId },
                onVoiceReady = { uri -> viewModel.onFileSelected(uri) },
                onVoiceLocked = viewModel::onVoiceLocked,
                onVideoNoteClick = { showVideoNoteRecorder = true },
                onVideoNoteLocked = viewModel::onAttachmentsLocked,
                onCancelScheduled = { id -> com.vladimir.messenger.worker.ScheduledSendWorker.cancel(context, id) },
                // `?.let` обязателен: без него имя подставлялось и без выбора, и плашка не закрывалась.
                replyAuthor  = uiState.replyTo?.let { if (it.isFromMe) stringResource(R.string.grp_you) else contactName },
                replyText    = uiState.replyTo?.content.orEmpty(),
                onClearReply = viewModel::clearReply,
                isSending    = uiState.isSending,
                isSelfChat   = uiState.isSelfChat,
                // «От него не открывается»: показываем плашку и кнопку «отдать
                // свой ключ» — раньше про это знал только отчёт «Логи».
                keyDesync    = uiState.keyDesync,
                onKeyDesyncAction = viewModel::onKeyDesyncAction,
                canAttach    = uiState.canSendAttachments,
                onCameraClick = if (photoAttach.allowed) ({ if (uiState.canSendAttachments) photoAttach.openCamera() else viewModel.onAttachmentsLocked() }) else null,
                onAttach     = {
                    if (uiState.canSendAttachments) {
                        photoAttach.openMediaPicker(multiSelect = true)
                    } else {
                        viewModel.onAttachmentsLocked()
                    }
                },
                isPreparingFile = uiState.isPreparingFile,
                onPastedMedia = { uri -> if (!photoAttach.openEditorIfImage(uri)) viewModel.onFileSelected(uri) },
                onPasteLocked = viewModel::onAttachmentsLocked,
                onGifClick = {
                    showGifCatalog = true
                    viewModel.onGifCatalogOpened()
                },
                onLocationClick = requestLocation,
                isLocating = isLocating,
                // В переписке с самим собой опрос бессмыслен: кнопки нет.
                onCreatePoll = if (uiState.isSelfChat) null else {
                    {
                        if (uiState.canCreatePoll) showCreatePoll = true
                        else viewModel.onCreatePollLocked()
                    }
                },
                canCreatePoll = uiState.canCreatePoll,
            )
            }
        },
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { resetSelection() }
                    )
                },
        ) {
            when {
                uiState.isLoading && uiState.messages.isEmpty() -> {
                    ApuPremiumSpinner(
                        modifier = Modifier.align(Alignment.Center)
                    )
                }

                uiState.historyError != null && uiState.messages.isEmpty() -> {
                    ChatHistoryError(
                        message = uiState.historyError.orEmpty(),
                        onRetry = viewModel::retryMessages,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                uiState.messages.isEmpty() -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center)
                            .padding(horizontal = 16.dp)
                            .apuBubbleSurface()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            Icons.Default.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint     = ApuBubbleAccentColor.copy(alpha = 0.75f),
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            stringResource(R.string.chat_e2e_notice),
                            style = MaterialTheme.typography.bodyMedium,
                            color = ApuBubbleMutedColor,
                        )
                        Text(
                            stringResource(R.string.chat_write_first),
                            style = MaterialTheme.typography.bodySmall,
                            color = ApuBubbleMutedColor,
                        )
                    }
                }

                else -> {
                    val rowsSnapshot = rememberChatRows(chatId, uiState.messages, uiState.transfers)
                    val chatRows = rowsSnapshot?.rows.orEmpty()
                    // Раунд 173: закреплённые сообщения личного чата; тап -
                    // лента прыгает к самому сообщению.
                    // Раунд 246: закреп и лента живут в Column. Раньше оба были
                    // детьми Box, и лента с fillMaxSize рисовалась ПОВЕРХ
                    // закрепа - закреп «проваливался под ленту» (скрин владельца
                    // 01.10: стикер наезжал на плашку «Закреплённые»).
                    Column(modifier = Modifier.fillMaxSize()) {
                    if (uiState.historyError != null) {
                        ChatHistoryError(
                            message = uiState.historyError.orEmpty(),
                            onRetry = viewModel::retryMessages,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    val filteredRows = rememberFilteredChatRows(chatId, chatRows, searchQuery, textColorRevision); val shownRows = filteredRows.rows; val albumPlan = remember(shownRows, uiState.reactions, selectedMessageIds.isNotEmpty()) { chatAlbumPlan(shownRows, uiState.reactions.filterValues { it.isNotEmpty() }.keys, allow = selectedMessageIds.isEmpty()) }
                    val visiblePinned = remember(uiState.pinned, textColorRevision) { uiState.pinned.filter { com.vladimir.messenger.data.textcolor.TextColorSettingsStore.allowsMessage(storeContext, it.textColor) } }
                    if (visiblePinned.isNotEmpty()) {
                        val feedScope = androidx.compose.runtime.rememberCoroutineScope()
                        ApuBubbleCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Icon(androidx.compose.material.icons.Icons.Filled.PushPin, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.pinned_count, visiblePinned.size, com.vladimir.messenger.data.local.MessagePinPolicy.MAX_PINNED_PER_SCOPE), fontWeight = FontWeight.Medium)
                                }
                                visiblePinned.forEach { m ->
                                    val pinnedIndex = shownRows.indexOfFirst { it.message?.id == m.id }
                                    val rowModifier = if (filteredRows.current && pinnedIndex >= 0) Modifier.fillMaxWidth().clickable { feedScope.launch { listState.scrollToItemWithMotion(pinnedIndex) } } else Modifier.fillMaxWidth()
                                    Row(
                                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                        modifier = rowModifier,
                                    ) {
                                        Text(
                                            com.vladimir.messenger.util.ChatPreviews.human(
                                                com.vladimir.messenger.util.InlineImage.stripImage(m.content)
                                            ) ?: m.content.take(80),
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 2,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        IconButton(onClick = { viewModel.togglePin(m.id, false) }) {
                                            Icon(
                                                androidx.compose.material.icons.Icons.Filled.Close,
                                                contentDescription = stringResource(R.string.menu_unpin),
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    val dateRevision = com.vladimir.messenger.ui.components.rememberChatDateRevision(); ChatLatestMessageScrollEffect(
                        listState, uiState.scrollToBottom,
                        if (filteredRows.current && rowsSnapshot?.messages === uiState.messages && rowsSnapshot?.transfers === uiState.transfers) shownRows.size else 0,
                        viewModel::onScrolledToBottom,
                    )
                    // Задача 78: глубокая ссылка сразу к сообщению.
                    JumpToItemOnce(targetMsgId, { shownRows.indexOfFirst { it.message?.id == targetMsgId } }) { listState.scrollToItemWithMotion(it) }
                    if (searchOpen) {
                        com.vladimir.messenger.ui.components.ChatSearchField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                    com.vladimir.messenger.ui.components.ChatFeedWithStickyDate(Modifier.weight(1f).fillMaxWidth(), listState, remember(shownRows) { shownRows.map { com.vladimir.messenger.ui.components.ChatDateEntry(it.key, it.orderMs) } }, dateRevision) { LazyColumn(
                        state          = listState,
                        // Раунд 246: лента занимает остаток Column под закрепом.
                        modifier       = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 8.dp),
                        reverseLayout  = false,
                    ) {
                        itemsIndexed(
                            items = shownRows,
                            key   = { _, row -> row.key },
                        ) { index, row ->
                            Column { com.vladimir.messenger.ui.components.ChatDateSeparator(row.orderMs, shownRows.getOrNull(index - 1)?.orderMs, dateRevision); Box(modifier = Modifier.fillMaxWidth().messageAppearance(row.message?.id?.let { it in recentIds } == true).combinedClickable(
                                onClick = { row.message?.let { if (selectedMessageIds.isNotEmpty()) messageSelection.toggle(it.id) } },
                                onLongClick = { row.message?.let { messageSelection.toggle(it.id) } },
                            )) {
                            val transfer = row.transfer
                            if (transfer != null) {
                                row.message?.takeIf { selectedMessageIds.isNotEmpty() }?.let { selectionMessage ->
                                    com.vladimir.messenger.ui.components.ApuCircleCheckIndicator(
                                        checked = selectionMessage.id in selectedMessageIds,
                                        modifier = Modifier.align(Alignment.CenterStart).clickable {
                                            messageSelection.toggle(selectionMessage.id)
                                        },
                                    )
                                }
                                val albumRun = albumPlan.starts[index]
                                if (albumRun != null) {
                                    com.vladimir.messenger.ui.components.ChatMediaAlbumBubble(
                                        items = albumRun.mapNotNull { memberIndex ->
                                            val memberRow = shownRows[memberIndex]
                                            val memberTransfer = memberRow.transfer ?: return@mapNotNull null
                                            com.vladimir.messenger.ui.components.ChatAlbumMediaItem(memberTransfer, viewModel.previewFileFor(memberTransfer), memberRow.message?.id ?: memberTransfer.messageId)
                                        },
                                        isFromMe = transfer.direction == "OUTGOING",
                                        selectionMode = selectedMessageIds.isNotEmpty(),
                                        onToggleItem = { messageId -> messageSelection.toggle(messageId) },
                                        onSwipeReplyItem = { messageId -> shownRows.firstOrNull { it.message?.id == messageId }?.message?.let { viewModel.startReply(it) }; Unit },
                                    )
                                } else if (index !in albumPlan.members) {
                                FileTransferBubble(
                                    transfer = transfer,
                                    isFromMe = transfer.direction == "OUTGOING",
                                    messageStatus = row.message?.status,
                                    modifier = if (selectedMessageIds.isNotEmpty()) Modifier.padding(start = 30.dp) else Modifier,
                                    previewFile = viewModel.previewFileFor(transfer),
                                    onShareClick = { viewModel.shareTransferFile(transfer) },
                                    onSaveClick = if (viewModel.saveableFile(transfer) != null) {
                                        { viewModel.requestSaveReceivedFile(transfer) }
                                    } else {
                                        null
                                    },
                                    onSaveToFavorites = if (transfer.state == "COMPLETE") {
                                        { viewModel.saveToFavorites(transfer, contactName) }
                                    } else {
                                        null
                                    },
                                    onLongPress = row.message?.let { message -> { messageSelection.toggle(message.id) } },
                                    // Задача 83: тап по фото с нашей ссылкой в подписи - к источнику в APU.
                                    onOpenPhotoSource = { code ->
                                        fwdScope.launch {
                                            com.vladimir.messenger.data.link.ShortShare.openSourceByCode(toastContext, code)
                                        }
                                    },
                                    // Реакция на голосовое - из его собственного
                                    // меню (точки на проигрывателе).
                                    onReactClick = row.message?.let { message ->
                                        { reactionFor = message.id }
                                    },
                                    onSwipeReply = row.message?.let { message ->
                                        { viewModel.startReply(message) }
                                    },
                                    onRetry = row.message?.takeIf { message ->
                                        transfer.direction == "OUTGOING" && message.isFromMe &&
                                            message.status !in setOf(
                                                com.vladimir.messenger.domain.model.MessageStatus.DELIVERED,
                                                com.vladimir.messenger.domain.model.MessageStatus.READ,
                                            ) && (
                                                message.status == com.vladimir.messenger.domain.model.MessageStatus.FILE_EXPIRED ||
                                                    (message.status == com.vladimir.messenger.domain.model.MessageStatus.LOCAL_FILE &&
                                                        transfer.state != "COMPLETE") ||
                                                    transfer.state in setOf(
                                                        "SENT", "WAITING_RECIPIENT", "CUSTODIED", "FAILED", "EXPIRED", "CANCELLED",
                                                    )
                                            )
                                    }?.let { { viewModel.retryFileTransfer(transfer.messageId) } },
                                )
                                }
                                // Реакции файла/гифки - той же строкой под пузырём,
                                // что и у текстовых сообщений.
                                row.message?.let { message ->
                                    androidx.compose.foundation.layout.Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        com.vladimir.messenger.ui.components.ReactionRow(
                                            reactions = uiState.reactions[message.id].orEmpty(),
                                            onToggle = { reactionFor = message.id },
                                            modifier = Modifier.padding(horizontal = 14.dp),
                                        )
                                        com.vladimir.messenger.ui.components.RepostCountChip(
                                            count = uiState.repostCounts[message.id] ?: 0,
                                        )
                                    }
                                }
                            } else {
                                val message = row.message!!
                                Column(
                                    horizontalAlignment = if (message.isFromMe) {
                                        Alignment.End
                                    } else {
                                        Alignment.Start
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                // Раунд 128: ССЫЛКА на гифку - карточка с
                                // анимацией (байты подтягиваются тихо с сети).
                                // Раунд 203: у пересланного служебные строки
                                // (маркер+шапка) впереди - узнаём гифку в теле.
                                val fwdBody = remember(message.id) { com.vladimir.messenger.util.ForwardMarker.stripHeader(message.content) }
                                val onForwardTap: (com.vladimir.messenger.util.ForwardMarker.Ref) -> Unit = { ref ->
                                    fwdScope.launch {
                                        when (val open = viewModel.resolveForwardTap(ref)) {
                                            is com.vladimir.messenger.util.ForwardMarker.Open.Chat ->
                                                onOpenChat(open.chatId, open.contactName, open.contactId)
                                            is com.vladimir.messenger.util.ForwardMarker.Open.Group ->
                                                onOpenGroup(open.groupId, open.topicId)
                                            is com.vladimir.messenger.util.ForwardMarker.Open.Join ->
                                                onJoinByLink(open.link)
                                            is com.vladimir.messenger.util.ForwardMarker.Open.Missing ->
                                                Toast.makeText(toastContext, open.message, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                                val fwdSource = remember(message.id) { com.vladimir.messenger.util.ForwardMarker.parseRef(message.content) }
                                val fwdHasHeader = remember(message.id) { com.vladimir.messenger.util.ForwardMarker.hasHeader(message.content) }
                                @Composable fun CardForwardHeader() = ChatCardForwardHeader(
                                    fwdHasHeader, fwdSource, message.content, onForwardTap,
                                )
                                // Раунд 203: пересланный файл/стикер - визитка без
                                // передачи: рисуем стикер из локальной библиотеки,
                                // иначе честную карточку, но не «код».
                                val fwdFile = remember(fwdBody) { com.vladimir.messenger.util.GroupFileMarker.parse(fwdBody) }
                                val fwdLocal = remember(message.id, fwdFile?.sha256) {
                                    fwdFile?.let { viewModel.localSwarmFile(it.sha256) }
                                }
                                val callLog = remember(message.id, message.content) { com.vladimir.messenger.data.call.CallLogMarker.parse(message.content) }
                                when {
                                    fwdFile != null -> {
                                        CardForwardHeader()
                                        if (fwdLocal != null &&
                                            (com.vladimir.messenger.util.GroupFileMarker.isAnimatedImage(fwdFile) ||
                                                com.vladimir.messenger.util.GroupFileMarker.isSticker(fwdFile))
                                        ) {
                                            var showFullFwd by remember(message.id) { mutableStateOf(false) }
                                            com.vladimir.messenger.ui.components.StickerAnimated(
                                                file = fwdLocal,
                                                contentDescription = fwdFile.displayName,
                                                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                                                modifier = Modifier
                                                    .align(if (message.isFromMe) Alignment.End else Alignment.Start)
                                                    .sizeIn(maxWidth = 340.dp, maxHeight = 320.dp)
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .clickable { showFullFwd = true },
                                            )
                                            if (showFullFwd) {
                                                com.vladimir.messenger.ui.components.PhotoViewer(
                                                    photos = listOf(
                                                        com.vladimir.messenger.ui.components.PhotoSource.File(fwdLocal.path)
                                                    ),
                                                    onDismiss = { showFullFwd = false },
                                                )
                                            }
                                        } else {
                                            Text(
                                                com.vladimir.messenger.util.GroupFileMarker.caption(fwdFile) +
                                                    stringResource(R.string.fwd_file_missing_line),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = if (message.isFromMe)
                                                    com.vladimir.messenger.ui.theme.LocalMessengerColors.current.messageBubbleOwnText
                                                else ApuBubbleTextColor,
                                                modifier = Modifier.align(if (message.isFromMe) Alignment.End else Alignment.Start)
                                                    .apuBubbleSurface(color = if (message.isFromMe)
                                                        com.vladimir.messenger.ui.theme.LocalMessengerColors.current.messageBubbleOwn
                                                    else com.vladimir.messenger.ui.theme.LocalMessengerColors.current.messageBubbleOther)
                                                    .padding(10.dp),
                                            )
                                        }
                                    }
                                    com.vladimir.messenger.data.gif.GifLibrary.isGifRef(fwdBody) -> {
                                        CardForwardHeader()
                                    com.vladimir.messenger.ui.components.GifRefCard(
                                        content = fwdBody,
                                        modifier = Modifier.align(
                                            if (message.isFromMe) Alignment.End else Alignment.Start
                                        ),
                                        onEnsure = { sha -> viewModel.ensureGifRef(sha) },
                                        onMenu = {
                                            activeMessage = message
                                            showCopyDialog = message
                                        },
                                    )
                                    }
                                    callLog != null -> com.vladimir.messenger.ui.components.CallLogEntryBubble(entry = callLog, timestampMs = message.timestamp, modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 2.dp))
                                    else -> MessageBubble(
                                    message = message, bubbleModifier = deleteEffect.bubbleModifier(message.id, if (message.isFromMe) com.vladimir.messenger.ui.theme.LocalMessengerColors.current.messageBubbleOwn else com.vladimir.messenger.ui.theme.LocalMessengerColors.current.messageBubbleOther),
                                    isSelected = activeMessage?.id == message.id,
                                    isMessageSelected = message.id in selectedMessageIds,
                                    selectionMode = selectedMessageIds.isNotEmpty(),
                                    onToggleSelect = { messageSelection.toggle(message.id) },
                                    linkColor = ApuBubbleLinkColor,
                                    onContactInvite = onAddContactInvite,
                                    onGroupInvite = { viewModel.joinByInviteLink(it) },
                                    onTap = { reactionFor = message.id },
                                    onReply = { viewModel.startReply(message) },
                                    // Удержание запускает множественный выбор; последующие касания отмечают другие сообщения.
                                    onLongClick = { messageSelection.toggle(message.id) },
                                    onOpenForward = onForwardTap,
                                    // Раунд 211: «три точки» на пузыре - то же
                                    // меню «Действия с сообщением».
                                    onMenu = {
                                        activeMessage = message
                                        showCopyDialog = message
                                    },
                                    onRetry = { viewModel.retryMessage(message) },
                                    hideBubble = uiState.polls.containsKey(message.id), // вопрос уже в карточке
                                )
                                }
                                uiState.polls[message.id]?.let { poll ->
                                    DirectPollFeedCard(
                                        poll = poll,
                                        onToggle = { index -> viewModel.togglePollChoice(poll, index) },
                                        onClose = { viewModel.closePoll(poll) },
                                        canClose = poll.isMine && !poll.closed,
                                        onOpen = { openPollMessageId = message.id },
                                        modifier = Modifier.fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 4.dp),
                                    )
                                }
                                // Реакции живут отдельной строкой под пузырём -
                                // внутрь его класть нельзя, там своя ширина.
                                androidx.compose.foundation.layout.Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    com.vladimir.messenger.ui.components.ReactionRow(
                                        reactions = uiState.reactions[message.id].orEmpty(),
                                        // Нажатие на сам значок открывает тот же
                                        // пузырь: там и меняют, и убирают.
                                        onToggle = { reactionFor = message.id },
                                        modifier = Modifier.padding(horizontal = 14.dp),
                                    )
                                    com.vladimir.messenger.ui.components.RepostCountChip(
                                        count = uiState.repostCounts[message.id] ?: 0,
                                    )
                                }
                                }
                            }
                        } }
                        }
                    } }
                    } // Раунд 246: закрыли Column «закреп + лента».
                }
            }
        }
    }

    // Окно действий над сообщением. Раньше оно называлось «Копировать
    // сообщение?» и «В избранное» пряталось на месте кнопки «Отмена» - её там
    // никто не искал. Теперь это список действий, а отмена закрывает окно.
    showCopyDialog?.let { message ->
        ApuSettingsDialog(
            onDismissRequest = { showCopyDialog = null },
            title = { Text(stringResource(R.string.chat_message_actions)) },
            text = {
                Column {
                    // Раунд 203/222: превью без служебных строк пересылки, а
                    // маркеры - по-человечески: «Гифка» или «📎 имя (размер)».
                    val previewText = remember(message.id) {
                        val stripped = com.vladimir.messenger.util.ForwardMarker.stripHeader(com.vladimir.messenger.util.QuietMessage.strip(message.content))
                        when {
                            com.vladimir.messenger.data.call.CallLogMarker.parse(stripped) != null -> com.vladimir.messenger.util.ChatPreviews.human(stripped) ?: stripped
                            com.vladimir.messenger.data.gif.GifLibrary.isGifRef(stripped) -> context.getString(R.string.cd_gif)
                            else -> com.vladimir.messenger.util.GroupFileMarker.parse(stripped)
                                ?.let { com.vladimir.messenger.util.GroupFileMarker.caption(it) }
                                ?: stripped
                        }
                    }
                    Text(
                        previewText.take(100) +
                            if (previewText.length > 100) "..." else "",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    // Раунд 211/253: пункты - золотыми пузырями, как в
                    // группах; ответ на сообщение - первым пунктом меню.
                    ChatReplyActionBubble { resetSelection(); viewModel.startReply(message) }
                    com.vladimir.messenger.ui.components.ApuActionBubble(
                        stringResource(R.string.chat_share_in_apu),
                        androidx.compose.material.icons.Icons.Filled.Send,
                    ) {
                        showCopyDialog = null
                        forwardMessages = listOf(message)
                    }
                    com.vladimir.messenger.ui.components.ApuActionBubble(
                        stringResource(R.string.chat_copy_all),
                        androidx.compose.material.icons.Icons.Filled.ContentCopy,
                    ) {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                            as ClipboardManager
                        val clip = ClipData.newPlainText(context.getString(R.string.group_message_placeholder), message.content)
                        clipboard.setPrimaryClip(clip)
                        Toast.makeText(context, context.getString(R.string.toast_copied), Toast.LENGTH_SHORT).show()
                        showCopyDialog = null
                        resetSelection()
                    }
                    // Раунд 173: закрепить/открепить сообщение личного чата.
                    com.vladimir.messenger.ui.components.ApuActionBubble(
                        if (message.isPinned) stringResource(R.string.menu_unpin) else stringResource(R.string.menu_pin),
                        androidx.compose.material.icons.Icons.Filled.PushPin,
                    ) {
                        showCopyDialog = null
                        viewModel.togglePin(message.id, !message.isPinned)
                    }
                    com.vladimir.messenger.ui.components.ApuActionBubble(
                        stringResource(R.string.chat_select_text),
                        androidx.compose.material.icons.Icons.Filled.Edit,
                    ) {
                        showCopyDialog = null
                        selectTextOf = message.content
                    }
                    // Раунд 124: у файла/гифки в избранное кладётся САМ ФАЙЛ
                    // (ссылка на принятую передачу), а не пустой текст.
                    val savedMessageFile = uiState.transfers.firstOrNull {
                        it.messageId == message.id &&
                            it.direction == "INCOMING" &&
                            it.state == "COMPLETE"
                    }
                    val folderFile = uiState.transfers.firstOrNull {
                        it.messageId == message.id && viewModel.saveableFile(it) != null
                    }
                    if (folderFile != null) {
                        com.vladimir.messenger.ui.components.ApuActionBubble(
                            stringResource(R.string.ft_save_folder),
                            androidx.compose.material.icons.Icons.Filled.Save,
                        ) {
                            viewModel.requestSaveReceivedFile(folderFile)
                            showCopyDialog = null
                            resetSelection()
                        }
                    }
                    if (savedMessageFile != null) {
                        com.vladimir.messenger.ui.components.ApuActionBubble(
                            stringResource(R.string.chat_file_to_saved),
                            androidx.compose.material.icons.Icons.Filled.Star,
                        ) {
                            viewModel.saveToFavorites(savedMessageFile, contactName)
                            showCopyDialog = null
                            resetSelection()
                        }
                    }
                    if (message.content.isNotBlank()) {
                        com.vladimir.messenger.ui.components.ApuActionBubble(
                            stringResource(R.string.chat_to_saved),
                            androidx.compose.material.icons.Icons.Filled.Star,
                        ) {
                            // Раунд 203: в избранное - без служебных строк.
                            viewModel.saveTextToFavorites(com.vladimir.messenger.util.ForwardMarker.stripHeader(message.content), contactName)
                            showCopyDialog = null
                            resetSelection()
                        }
                    }
                    com.vladimir.messenger.ui.components.ApuActionBubble(
                        stringResource(R.string.chat_add_reaction),
                        androidx.compose.material.icons.Icons.Filled.EmojiEmotions,
                    ) {
                        showCopyDialog = null
                        reactionFor = message.id
                    }
                    // Правка своего ушедшего сообщения (и прочитанного
                    // тоже). Только обычный текст: файлы, гифки и служебные
                    // карточки правкой не становятся другим сообщением.
                    if (message.isFromMe && message.content.isNotBlank() &&
                        !message.content.startsWith("APU") &&
                        com.vladimir.messenger.util.GroupFileMarker.parse(message.content) == null &&
                        !com.vladimir.messenger.data.gif.GifLibrary.isGifRef(message.content)
                    ) {
                        com.vladimir.messenger.ui.components.ApuActionBubble(
                            stringResource(R.string.chat_edit_message),
                            androidx.compose.material.icons.Icons.Filled.Edit,
                        ) {
                            showCopyDialog = null
                            editTarget = message
                        }
                    }
                    DirectMessageDeletionActions(message.isFromMe,
                        onDeleteForMe = { showCopyDialog = null; viewModel.deleteMessageForMe(message.id); deleteEffect.play(message.id) },
                        onDeleteForAll = { showCopyDialog = null; deleteForAllTarget = message },
                    )
                }
            },
            confirmButton = {
                ApuTextAction(label = stringResource(R.string.action_close), onClick = { showCopyDialog = null })
            },
        )
    }

    // «Переслать в APU» - выбор друга, группы+темы или канала+поста.
    // Множественный выбор отправляет исходные сообщения по отдельности.
    forwardMessages?.let { selectedMessages ->
        val sourceLabel = contactName.ifBlank { stringResource(R.string.fwd_default_chat) }
        ChatForwardFlow(
            messages = selectedMessages,
            sourceLabel = sourceLabel,
            loadTargets = { viewModel.forwardTargets() },
            loadTopics = { viewModel.forwardTopics(it) },
            onSend = { messages, target, cb ->
                sendSelectedMessagesToTarget(
                    messages = messages,
                    target = target,
                    sendOne = { text, sourceId, destination, result ->
                        viewModel.forwardMessage(
                            text,
                            sourceLabel,
                            destination,
                            sourceMessageId = sourceId,
                            onResult = result,
                        )
                    },
                    onDone = cb,
                )
            },
            onSent = { fwdSent = true },
            onDismiss = { forwardMessages = null },
        )
    }

    // Редактирование своего сообщения: поле с текущим текстом, «Сохранить»
    // меняет текст у себя сразу и шлёт правку собеседнику.
    editTarget?.let { target ->
        var editText by remember(target.id) { mutableStateOf(target.content) }
        ApuSettingsDialog(
            onDismissRequest = { editTarget = null },
            title = { Text(stringResource(R.string.chat_edit_title)) },
            text = {
                Column {
                    Text(
                        stringResource(R.string.chat_edit_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = com.vladimir.messenger.ui.components.ApuBubbleMutedColor,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    com.vladimir.messenger.ui.components.ApuFormTextField(
                        value = editText,
                        onValueChange = { editText = it },
                        label = stringResource(R.string.chat_edit_message),
                        singleLine = false,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                ApuTextAction(
                    label = stringResource(R.string.action_save),
                    onClick = {
                        val text = editText.trim()
                        editTarget = null
                        if (text.isNotEmpty() && text != target.content) {
                            viewModel.editMessage(target.id, text)
                        }
                    },
                )
            },
            dismissButton = {
                ApuTextAction(label = stringResource(R.string.action_cancel), onClick = { editTarget = null })
            },
        )
    }

    // Подтверждение отправки координат: точка и необязательная подпись.
    locationFix?.let { fix ->
        com.vladimir.messenger.ui.components.LocationPickerDialog(
            ownFix = fix,
            onDismiss = { locationFix = null },
            onSend = { lat, lon, accuracyM, label ->
                locationFix = null
                viewModel.sendLocation(lat, lon, accuracyM, label)
            },
        )
    }

    // Подтверждение удаления у всех, включая прочитанные сообщения (диалог — в DirectMessageSelectionDeleteDialog.kt).
    DeleteForAllConfirmDialog(target = deleteForAllTarget, onDismiss = { deleteForAllTarget = null }, onConfirm = { target ->
        deleteForAllTarget = null; viewModel.deleteMessageForAll(target.id); deleteEffect.play(target.id)
    })

    selectTextOf?.let { body ->
        com.vladimir.messenger.ui.components.SelectTextDialog(
            text = body,
            onDismiss = {
                selectTextOf = null
                resetSelection()
            },
        )
    }

    reactionFor?.let { messageId ->
        val mine = uiState.reactions[messageId].orEmpty()
            .filter { it.mine }.map { it.emoji }.toSet()
        com.vladimir.messenger.ui.components.ReactionPickerDialog(
            onDismiss = { reactionFor = null },
            myEmojis = mine,
            onRemove = {
                viewModel.removeReaction(messageId)
                reactionFor = null
                resetSelection()
            },
            // Пикер НЕ закрываем после нажатия: владелец просил ставить
            // сразу до пяти реакций подряд. Закрытие - кнопкой «Закрыть»,
            // по фону или «Убрать реакцию».
            onPick = { emoji ->
                viewModel.toggleReaction(messageId, emoji)
            },
        )
    }
    localSettingsUndo?.let { undo ->
        ApuPremiumDialog(
            title = stringResource(R.string.chat_reset_local_settings),
            onDismiss = { localSettingsUndo = null },
            confirmLabel = stringResource(R.string.settings_reset_undo),
            onConfirm = {
                localSettingsScope.launch {
                    com.vladimir.messenger.data.wallpaper.ConversationWallpaper.setPersonal(
                        context,
                        undo.scope,
                        undo.wallpaper,
                    )
                    if (undo.textColor == null) {
                        com.vladimir.messenger.data.textcolor.TextColorSettingsStore.resetScope(context, undo.scope)
                    } else {
                        com.vladimir.messenger.data.textcolor.TextColorSettingsStore.setTextColor(
                            context,
                            undo.scope,
                            undo.textColor,
                        )
                    }
                }
                localSettingsUndo = null
            },
            dismissLabel = stringResource(R.string.groups_ok),
        ) {
            Text(stringResource(R.string.chat_reset_local_settings_done))
        }
    }
    if (showNotificationMuteDialog) {
        NotificationMuteDialog(
            targetName = contactName,
            mutedUntilMs = uiState.mutedUntilMs,
            onSelectUntil = { untilMs ->
                viewModel.setNotificationsMutedUntil(untilMs)
                showNotificationMuteDialog = false
            },
            onTurnOn = {
                viewModel.setNotificationsMutedUntil(0L)
                showNotificationMuteDialog = false
            },
            onDismiss = { showNotificationMuteDialog = false },
        )
    }
    }
}
