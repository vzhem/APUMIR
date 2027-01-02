package com.vladimir.messenger.ui.screens.groups

import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.ForwardKind
import com.vladimir.messenger.ui.components.ForwardTarget
import com.vladimir.messenger.data.repository.forwardFriendUsernames
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vladimir.messenger.data.group.GroupPermissions
import com.vladimir.messenger.data.group.GroupRepository
import com.vladimir.messenger.data.group.GroupSummary
import com.vladimir.messenger.data.group.MemberSummary
import com.vladimir.messenger.domain.model.Chat
import com.vladimir.messenger.util.GroupInviteCardSender
import com.vladimir.messenger.data.local.MessagePinPolicy
import com.vladimir.messenger.data.notification.NotificationMuteStore
import com.vladimir.messenger.data.local.entity.MessageEntity
import com.vladimir.messenger.data.rank.FeatureRankPolicy
import com.vladimir.messenger.data.rank.RankCapability
import com.vladimir.messenger.data.rank.RankEntitlementText
import com.vladimir.messenger.data.referral.ReferralRankStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class GroupChatViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    internal val groupRepository: GroupRepository,
    private val savedItems: com.vladimir.messenger.data.repository.SavedItemsRepository,
    private val reactionRepository: com.vladimir.messenger.data.reaction.ReactionRepository,
    private val repostRepository: com.vladimir.messenger.data.repost.RepostRepository,
    internal val groupFiles: com.vladimir.messenger.data.group.GroupFileSwarm,
    private val fileTransferDao: com.vladimir.messenger.data.local.dao.FileTransferDao,
    internal val fileTransferRouter: com.vladimir.messenger.data.file.FileTransferRouter,
    private val botApi: com.vladimir.messenger.service.BotApi,
    private val chatRepository: com.vladimir.messenger.data.repository.ChatRepository,
    private val notificationMuteStore: NotificationMuteStore,
    private val stickerLibrary: com.vladimir.messenger.data.sticker.StickerLibrary,
    private val hearts: com.vladimir.messenger.data.heart.HeartRepository,
    private val groupTyping: com.vladimir.messenger.data.typing.GroupTypingRouter,
    /** Ранги собеседников: поток узлов-элиты для знака и кольца. */
    private val peerRankStore: com.vladimir.messenger.data.rank.PeerRankStore,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
) : ViewModel() {

    suspend fun setConversationWallpaper(value: String): Result<Unit> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        groupRepository.setWallpaper(groupId, value)
    }
    fun refreshConversationWallpaper() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { groupRepository.requestWallpaper(groupId) } }
    }

    internal val groupId: String = savedStateHandle.get<String>("groupId").orEmpty()

    /** Знак VIP/кольцо: ранг приходит конвертом APURANK1 от самого участника. */
    private fun observePeerVip() {
        viewModelScope.launch {
            peerRankStore.vipNodeIds.collect { ids ->
                _uiState.update { it.copy(vipNodeIds = ids) }
            }
        }
    }

    /** р237: черновик группы лежит под ключом группы (он общий у устройств). */
    @Volatile private var draftKey: String = ""

    /** р237: когда последний раз отправляли черновик партнёрскому устройству. */
    @Volatile private var lastDraftSentAt = 0L

    /** р237: восстановленный черновик отдан в uiState один раз. */
    @Volatile private var draftLoaded = false

    // ── р249: «печатает…» в группе ──────────────────────────────────────────

    /** Когда в последний раз говорили группе «я печатаю». */
    @Volatile private var lastTypingSentAt = 0L

    /** Группа уже знает, что я печатаю (значит, «перестал» отправлять надо). */
    @Volatile private var typingAnnounced = false

    /**
     * Тема, которую надо открыть сразу. Так канал открывает комментарии
     * конкретного поста, а не первую тему подряд.
     */
    private val requestedTopicId: String? =
        savedStateHandle.get<String>("topicId")?.takeIf { it.isNotBlank() }

    private val _uiState = MutableStateFlow(
        GroupChatUiState(groupId = groupId, startInTopic = requestedTopicId != null)
    )
    val uiState: StateFlow<GroupChatUiState> = _uiState.asStateFlow()
    val notificationMuteRevision: StateFlow<Long> = notificationMuteStore.revision

    init {
        observePeerVip()
        observeGroup()
        observeAllGroups()
        observeMembers()
        observeTopics()
        // Раунд 153: в группе «без тем» строк тем в базе нет - отправка
        // молча выходила (selectedTopicId == null), лента не запускалась,
        // владелец видел «Выберите тему» при пустом списке. Материализуем
        // General (детерминированный id, одинаковый у всех) и открываем
        // его как обычную тему: пишуться и лента, и «Отправить».
        viewModelScope.launch {
            repeat(10) {
                val g = _uiState.value.group
                if (g != null) {
                    if (!g.topicsEnabled) {
                        runCatching { groupRepository.ensureFlatTopic(groupId) }.getOrNull()?.let { id ->
                            if (_uiState.value.selectedTopicId == null) selectTopic(id)
                        }
                    }
                    return@launch
                }
                kotlinx.coroutines.delay(300)
            }
        }
        // Вступивший позже не застал создание тем и состава - просим только
        // недостающее (пустой список тем, неполный состав малой группы), а
        // владелец или администратор тут же тихо досылает отстающим
        // (GroupInfoResync): кнопку «Разослать темы и состав заново» нажимать
        // больше не нужно, и веера на весь состав при этом нет.
        viewModelScope.launch { groupRepository.onGroupOpened(groupId) }
        // р237: черновик темы - из хранилища и от партнёрского устройства.
        draftKey = com.vladimir.messenger.data.draft.DraftStore.groupKey(groupId)
        observeDrafts()
        // В канале ещё и сами посты: по ссылке на пост человек попадает сюда,
        // минуя ленту, и без этого видел бы пустые комментарии к пустому посту.
        // Репозиторий сам молчит, если это группа, владелец или уже просили.
        viewModelScope.launch { runCatching { groupRepository.requestPosts(groupId) } }
        observeReactions()
        observeReposts()
        observeCommentCounts()
        observeTransfers()
        // Закрепы подписываем на выбранную тему, а не на всю группу:
        // observePinned(topicId) стартует вместе с лентой сообщений.
        observeGifArrivals()
        observeStickerArrivals()
        observeJoinRequests()
        // р250: опросы группы/канала и отсчёт медленного режима.
        observePolls()
        observeSlowMode()
        observeSosCooldown()
        observeAntiRatings()
        observeGroupTyping()
    }

    /**
     * р249: «печатает…» в группе. Состояние живёт в памяти (TypingPeer) и само
     * гаснет; здесь только показываем имена тех, кто печатает в открытой теме.
     */
    private fun observeGroupTyping() {
        viewModelScope.launch {
            com.vladimir.messenger.data.typing.TypingPeer.groupTyping.collect { _ ->
                refreshTypingMembers()
            }
        }
    }

    /** р249: имена печатающих - по составу группы и открытой теме. */
    private fun refreshTypingMembers() {
        val topicId = _uiState.value.selectedTopicId.orEmpty()
        val ids = com.vladimir.messenger.data.typing.TypingPeer.typingMembers(groupId, topicId)
        if (ids.isEmpty()) {
            if (_uiState.value.typingMembers.isNotEmpty()) {
                _uiState.update { it.copy(typingMembers = emptyList()) }
            }
            return
        }
        val names = ids.mapNotNull { id ->
            _uiState.value.members.firstOrNull { it.nodeId == id }?.displayName
                ?.takeIf { it.isNotBlank() }
        }.sorted()
        _uiState.update { it.copy(typingMembers = names) }
    }

    /**
     * р249: сказать группе, что я набираю текст. Пакет уходит не чаще раза в
     * [TYPING_REFRESH_MS] - на каждую букву нельзя, это лишний трафик; когда
     * поле очистили или сообщение ушло - «перестал».
     */
    private fun publishTyping(active: Boolean) {
        val topicId = _uiState.value.selectedTopicId ?: return
        if (!active) {
            if (!typingAnnounced) return
            typingAnnounced = false
            lastTypingSentAt = 0L
            viewModelScope.launch { runCatching { groupTyping.publish(groupId, topicId, false) } }
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastTypingSentAt < TYPING_REFRESH_MS) return
        lastTypingSentAt = now
        typingAnnounced = true
        viewModelScope.launch { runCatching { groupTyping.publish(groupId, topicId, true) } }
    }

    /** Раунд 121: гифка из роя пришла файлом - сразу приложить к сообщению. */
    private fun observeGifArrivals() {
        viewModelScope.launch {
            // Раунд 130: гифка приезжает тихо - карточки-ссылки в ленте
            // оживают сами (GifRefCard слушает arrivals).
            com.vladimir.messenger.data.gif.GifLibrary.arrivalsFlow().collect { _ ->
                _uiState.update { it.copy(swarmStatus = null) }
            }
        }
    }

    // ── Файлы группы (рой, этап 9) ────────────────────────────────────────────

    /** Передачи файлов группы и мои просьбы - карточке файла в ленте. */
    private fun observeTransfers() {
        // Просьбы с диска (этап 10): карточки сразу показывают «Запрошено…».
        groupFiles.warmUp()
        viewModelScope.launch {
            fileTransferDao.observeForChat(groupId)
                .flowOn(Dispatchers.IO)
                .collect { list -> _uiState.update { it.copy(transfers = list) } }
        }
        viewModelScope.launch {
            groupFiles.pendingKeys.collect { keys -> _uiState.update { it.copy(pendingFiles = keys) } }
        }
        viewModelScope.launch {
            groupFiles.servedCounts.collect { counts -> _uiState.update { it.copy(servedFiles = counts) } }
        }
    }

    /**
     * Право прикреплять: ранг «Круг друзей» (как в личном чате) и право
     * «Отправка медиа» в этой группе (администраторам - всегда).
     */
    private fun refreshAttachRights(me: MemberSummary?, group: GroupSummary?) {
        val qualified = ReferralRankStore.qualifiedDirectCount(appContext)
        val byRank = FeatureRankPolicy.isAllowed(qualified, RankCapability.SEND_PHOTO)
        // Видео и опросы открываются отдельно от остальных вложений.
        val byVideoRank = FeatureRankPolicy.isAllowed(qualified, RankCapability.SEND_VIDEO)
        val byPollRank = FeatureRankPolicy.isAllowed(qualified, RankCapability.CREATE_POLL)
        val mask = group?.memberPermissions?.takeIf { it != 0L } ?: GroupPermissions.Member.DEFAULT
        val activeActor = group != null && !group.isLeft && me != null && !me.isBanned
        val admin = groupActorIsActiveOwnerOrAdmin(group?.ownerId, me)
        val byGroup = activeActor && (admin || GroupPermissions.has(mask, GroupPermissions.Member.SEND_MEDIA))
        val canPollByGroup = activeActor && (admin || GroupPermissions.has(mask, GroupPermissions.Member.SEND_POLLS))
        val hint = when {
            !byRank -> RankEntitlementText.locked(appContext, qualified, RankCapability.SEND_PHOTO)
            !byGroup -> appContext.getString(R.string.gc_files_forbidden)
            else -> ""
        }
        _uiState.update {
            it.copy(
                canAttach = byRank && byGroup,
                attachLockedHint = hint,
                canSendVideo = byVideoRank && byGroup,
                videoLockedHint = if (byVideoRank) {
                    if (byGroup) "" else appContext.getString(R.string.gc_files_forbidden)
                } else {
                    RankEntitlementText.locked(appContext, qualified, RankCapability.SEND_VIDEO)
                },
                canCreatePoll = byPollRank && canPollByGroup,
                pollLockedHint = if (byPollRank) {
                    if (canPollByGroup) "" else appContext.getString(R.string.gc_polls_forbidden)
                } else {
                    RankEntitlementText.locked(appContext, qualified, RankCapability.CREATE_POLL)
                },
            )
        }
    }

    fun onAttachLocked() {
        _uiState.update { it.copy(error = it.attachLockedHint.ifBlank { appContext.getString(R.string.grp_attach_unavailable) }) }
    }

    /** Кнопка опроса при закрытой возможности: объясняем причину, а не молчим. */
    fun onCreatePollLocked() {
        _uiState.update {
            it.copy(error = it.pollLockedHint.ifBlank { appContext.getString(R.string.gc_poll_needs) })
        }
    }

    /**
     * Файл выбран в системном окне: посчитать хэш, положить копию для
     * раздачи и показать карточку над полем ввода. Отправится вместе с
     * подписью по «Отправить».
     */
    fun onFileSelected(uri: android.net.Uri) {
        if (_uiState.value.isPreparingFile) return
        if (!_uiState.value.canAttach) {
            onAttachLocked()
            return
        }
        // Видео в группе — отдельное право («Проводник», 10). Проверяем ДО
        // подготовки файла: иначе человек ждёт разбор хэша тяжёлого видео,
        // чтобы увидеть отказ.
        val mime = runCatching { appContext.contentResolver.getType(uri) }.getOrNull().orEmpty()
        if (mime.startsWith("video/") && !_uiState.value.canSendVideo) {
            _uiState.update { it.copy(error = it.videoLockedHint) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isPreparingFile = true, error = null) }
            try {
                val previous = _uiState.value.stagedFile
                val info = groupFiles.stage(groupId, uri)
                if (previous != null && previous.sha256 != info.sha256) groupFiles.unstage(groupId, previous.sha256)
                _uiState.update { it.copy(stagedFile = info) }
            } catch (e: Exception) {
                android.util.Log.w("GroupChatVM", "group file stage failed", e)
                _uiState.update { it.copy(error = appContext.getString(R.string.gc_file_not_attached, e.message)) }
            } finally {
                _uiState.update { it.copy(isPreparingFile = false) }
            }
        }
    }

    // ── Каталог GIF (наш сервер -> Tenor; отправка через файловый рой) ──

    /** Открыть/обновить каталог: популярные или по запросу. */
    private val gifSession = com.vladimir.messenger.ui.components.gifSearchSource(appContext, botApi)

    fun searchGifs(query: String = "", more: Boolean = false) {
        gifSession.request(viewModelScope, query, more, _uiState.value.gifNext, start = {
            _uiState.update {
                it.copy(
                    gifLoading = true, gifError = null, gifNotice = null,
                    gifNext = if (more) it.gifNext else "",
                    gifItems = if (more) it.gifItems else emptyList(),
                )
            }
        }) { result, cached ->
            _uiState.update { state ->
                if (result == null) {
                    when {
                        cached != null -> state.copy(
                            gifLoading = false,
                            gifError = null,
                            gifNotice = appContext.getString(R.string.gif_server_busy) + " " + appContext.getString(R.string.sv_download_send_hint),
                            gifItems = cached.first,
                            gifNext = "",
                        )
                        more -> state.copy(
                            gifLoading = false,
                            gifError = null,
                            gifNotice = appContext.getString(R.string.cd_gif_more_unavailable),
                            gifNext = "",
                        )
                        else -> state.copy(
                            gifLoading = false,
                            gifError = appContext.getString(R.string.gc_gif_catalog_down),
                        )
                    }
                } else {
                    val (items, next) = result
                    if (items.isEmpty() && state.gifItems.isEmpty()) {
                        state.copy(gifLoading = false, gifError = appContext.getString(R.string.gc_gif_nothing))
                    } else {
                        state.copy(
                            gifLoading = false,
                            gifError = null,
                            gifNotice = null,
                            gifItems = (state.gifItems + items).distinctBy { it.id },
                            gifNext = next,
                        )
                    }
                }
            }
        }
    }

    fun closeGifCatalog() {
        gifSession.close()
        _uiState.update { it.copy(gifLoading = false, gifItems = emptyList(), gifNext = "", gifError = null, gifNotice = null) }
    }

    // ── Свой каталог роя (раунд 121) ────────────────────────────────────

    /** Открыли окно гифок: подтянуть мою библиотеку и каталог роя. */
    // ── Стикеры (раунд 138): единая панель ввода ────────────────────────────

    /** Мои стикеры для панели. */
    private val _stickerEntries = MutableStateFlow<List<com.vladimir.messenger.data.sticker.StickerLibrary.StickerEntry>>(emptyList())
    val stickerEntries: StateFlow<List<com.vladimir.messenger.data.sticker.StickerLibrary.StickerEntry>> = _stickerEntries.asStateFlow()

    /** Недавние стикеры для панели. */
    private val _stickerRecents = MutableStateFlow<List<com.vladimir.messenger.data.sticker.StickerLibrary.StickerEntry>>(emptyList())
    val stickerRecents: StateFlow<List<com.vladimir.messenger.data.sticker.StickerLibrary.StickerEntry>> = _stickerRecents.asStateFlow()

    /** Стикеры других телефонов роя для панели («Из сети»). */
    private val _swarmStickers = MutableStateFlow<List<com.vladimir.messenger.data.sticker.SwarmSticker>>(emptyList())
    val swarmStickers: StateFlow<List<com.vladimir.messenger.data.sticker.SwarmSticker>> = _swarmStickers.asStateFlow()

    /** sha стикера из сети, который ждём, чтобы сразу отправить (раунд 139). */
    private var pendingSwarmStickerSha: String? = null

    /** Перечитать библиотеку стикеров. */
    fun refreshStickers() {
        viewModelScope.launch(Dispatchers.IO) {
            _stickerEntries.value = stickerLibrary.all()
            _stickerRecents.value = stickerLibrary.recents()
            // Раунд 139: каталог роя - рассказать о себе и спросить чужие,
            // слить каталоги хранителей, подтянуть миниатюры для сетки.
            runCatching {
                stickerLibrary.syncWithSwarm(chatRepository, force = false)
            }
            val mine = _stickerEntries.value.map { it.sha256 }.toSet()
            val swarm = runCatching {
                com.vladimir.messenger.data.sticker.StickerLibrary.swarmCatalog(appContext, mine)
            }.getOrDefault(emptyList())
            _swarmStickers.value = swarm
            for (s in swarm.take(40)) {
                if (com.vladimir.messenger.data.sticker.StickerLibrary
                    .tinyThumbFile(appContext, s.sha256) == null
                ) {
                    runCatching {
                        com.vladimir.messenger.data.sticker.StickerLibrary.requestThumb(
                            appContext, chatRepository, s.sha256, s.holders,
                        )
                    }
                }
            }
        }
    }

    /** Добавить свой стикер из хранилища телефона. */
    fun addSticker(uri: android.net.Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { stickerLibrary.add(uri) }
            announceAdded()
            refreshStickers()
        }
    }

    /** Раунд 165: альбом стикеров .zip - в библиотеку, сетка обновится. */
    fun addStickerZip(uri: android.net.Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { stickerLibrary.addZip(uri) }
            announceAdded()
            refreshStickers()
        }
    }

    /**
     * Раунд 167: добавили стикеры (.zip или по одному) - объявить свой
     * каталог рою СРАЗУ: абоненты увидят их в «Из сети» без ожидания.
     */
    private suspend fun announceAdded() {
        runCatching { stickerLibrary.syncWithSwarm(chatRepository, force = true) }
    }

    /**
     * Раунд 174: удалить свой стикер случайно закинули). Из библиотеки,
     * каталог роя переобъявляется сразу - у абонентов исчезнет из
     * «Из сети». Кто уже скачал - у того остаётся (E2E).
     */
    fun removeSticker(entry: com.vladimir.messenger.data.sticker.StickerLibrary.StickerEntry) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { stickerLibrary.deleteBySha(entry.sha256) }
            announceAdded()
            refreshStickers()
        }
    }

    /**
     * Раунд 174: удалить свою гифку из библиотеки и роевого каталога.
     */
    fun removeOwnGif(sha256: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                com.vladimir.messenger.data.gif.GifLibrary.deleteOwn(appContext, sha256)
            }
            runCatching {
                com.vladimir.messenger.data.gif.GifLibrary.syncWithSwarm(
                    appContext, chatRepository, force = true,
                )
            }
            onGifCatalogOpened()
        }
    }

    /**
     * Отправить стикер в тему/комментарии: прикладываем его файл и сразу
     * отправляем (как обычный приложенный файл - карточка с картинкой).
     * Стикер встаёт в «Недавние».
     */
    fun sendSticker(entry: com.vladimir.messenger.data.sticker.StickerLibrary.StickerEntry) {
        if (_uiState.value.isPreparingFile) return
        // Раунд 206: непрорисованный стикер не отправляем «пустышкой».
        if (!entry.file.isFile) {
            val swarm = _swarmStickers.value.firstOrNull { it.sha256 == entry.sha256 }
            if (swarm != null) {
                autoFetchSticker(swarm)
                pendingSwarmStickerSha = entry.sha256
                _uiState.update { it.copy(swarmStatus = appContext.getString(R.string.gc_sticker_loading)) }
            } else {
                _uiState.update { it.copy(error = appContext.getString(R.string.gc_sticker_lost)) }
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isPreparingFile = true, error = null) }
            try {
                val topicId = _uiState.value.selectedTopicId ?: error(appContext.getString(R.string.gc_choose_topic))
                // Раунд 166: стикер - БАЙТАМИ (image/webp, имя «Стикер.webp»):
                // раньше стейджился FileProvider-uri файла <sha>.img, MIME
                // выходил не-картинка, и карточка в ленте была без картинки.
                // Раунд 171: чтение файла - в IO (главному потоку не место).
                val bytes = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    entry.file.readBytes()
                }
                val info = groupFiles.stageStickerBytes(groupId, bytes)
                val body = com.vladimir.messenger.util.GroupFileMarker.compose("", info)
                groupRepository.sendMessage(groupId, topicId, body)
                    .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
                    .onSuccess { _uiState.update { it.copy(stagedFile = null) } }
                stickerLibrary.touch(entry.sha256)
                refreshStickers()
            } catch (e: Exception) {
                android.util.Log.w("GroupChatVM", "sticker send failed", e)
                _uiState.update { it.copy(error = appContext.getString(R.string.gc_sticker_not_sent, e.message.orEmpty())) }
            } finally {
                _uiState.update { it.copy(isPreparingFile = false) }
            }
        }
    }

    /**
     * Раунд 139: выбрал стикер в «Из сети». Есть локально - сразу в чат;
     * нет - тихая просьба трём хранителям, байты приедут - отправим сами.
     */
    fun requestSwarmSticker(swarm: com.vladimir.messenger.data.sticker.SwarmSticker) {
        if (_uiState.value.isPreparingFile) return
        viewModelScope.launch {
            val local = kotlinx.coroutines.withContext(Dispatchers.IO) {
                stickerLibrary.entryOf(swarm.sha256)
            }
            if (local != null) {
                sendSticker(local)
                return@launch
            }
            com.vladimir.messenger.data.sticker.StickerLibrary.rememberWant(swarm.sha256)
            pendingSwarmStickerSha = swarm.sha256
            val holder = runCatching {
                com.vladimir.messenger.data.sticker.StickerLibrary.requestSticker(
                    appContext, chatRepository, swarm.sha256, swarm.holders,
                )
            }.getOrNull()
            _uiState.update {
                it.copy(
                    swarmStatus = when (holder) {
                        null -> appContext.getString(R.string.cd_net_silent)
                        "" -> appContext.getString(R.string.cd_already_downloading)
                        else -> appContext.getString(R.string.cdv_downloading_from, holder)
                    },
                )
            }
        }
    }

    /**
     * Раунд 206: тихая докачка плитки без файла (панель сама, при открытии).
     */
    fun autoFetchSticker(swarm: com.vladimir.messenger.data.sticker.SwarmSticker) {
        viewModelScope.launch {
            val local = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                stickerLibrary.entryOf(swarm.sha256)
            }
            if (local != null) return@launch
            com.vladimir.messenger.data.sticker.StickerLibrary.rememberWant(swarm.sha256)
            runCatching {
                com.vladimir.messenger.data.sticker.StickerLibrary.requestSticker(
                    appContext, chatRepository, swarm.sha256, swarm.holders,
                )
            }
        }
    }

    /** Раунд 206: «обновить» - сброс паузы, просьба ВСЕМ держателям (до 12). */
    fun retryFetchSticker(swarm: com.vladimir.messenger.data.sticker.SwarmSticker) {
        viewModelScope.launch {
            com.vladimir.messenger.data.sticker.StickerLibrary.rememberWant(swarm.sha256)
            _uiState.update { it.copy(swarmStatus = appContext.getString(R.string.gc_asking)) }
            val holder = runCatching {
                com.vladimir.messenger.data.sticker.StickerLibrary.requestSticker(
                    appContext, chatRepository, swarm.sha256, swarm.holders,
                    force = true,
                    maxTargets = 12,
                )
            }.getOrNull()
            _uiState.update {
                it.copy(
                    swarmStatus = when (holder) {
                        null -> appContext.getString(R.string.cd_net_silent)
                        "" -> appContext.getString(R.string.cd_already_downloading)
                        else -> appContext.getString(R.string.cdv_asked_by, holder)
                    },
                )
            }
        }
    }

    /** Раунд 139: стикер, которого ждали из роя, приехал - сразу отправить. */
    private fun observeStickerArrivals() {
        viewModelScope.launch {
            com.vladimir.messenger.data.sticker.StickerLibrary.arrivalsFlow().collect { sha ->
                _uiState.update { it.copy(swarmStatus = null) }
                refreshStickers()
                val wanted = pendingSwarmStickerSha
                // Ждали этот стикер и тема выбрана — шлём сразу, иначе он
                // уйдёт со следующим нажатием (правило прежнее).
                if (wanted != null && wanted == sha && _uiState.value.selectedTopicId != null) {
                    pendingSwarmStickerSha = null
                    kotlinx.coroutines.withContext(Dispatchers.IO) { stickerLibrary.entryOf(sha) }
                        ?.let { sendSticker(it) }
                }
            }
        }
    }

    // ── Заявки на вступление (раунд 143): пузырь владельца/админа ───────────

    /** Заявки на вступление, ждущие решения (поток из базы). */
    private val _joinRequests = MutableStateFlow<List<com.vladimir.messenger.data.group.JoinRequestSummary>>(emptyList())
    val joinRequests: StateFlow<List<com.vladimir.messenger.data.group.JoinRequestSummary>> = _joinRequests.asStateFlow()

    private fun observeJoinRequests() {
        viewModelScope.launch {
            groupRepository.observeJoinRequests(groupId).collect { list ->
                _joinRequests.value = list
                // Заявитель ещё не участник и может отсутствовать в контактах.
                // WHOIS адресно возвращает аватар; репозиторий ограничивает
                // частоту запросов. Не задерживаем публикацию списка в UI.
                list.map { it.nodeId }.distinct().forEach { nodeId ->
                    if (com.vladimir.messenger.ui.theme.AvatarStore.avatars.value[nodeId].isNullOrBlank()) {
                        launch { groupRepository.requestIdentity(nodeId) }
                    }
                }
            }
        }
    }

    /** Одобрить или отклонить заявку (решение уходит просителю). */
    fun decideJoinRequest(nodeId: String, approve: Boolean, stamp: Long) {
        viewModelScope.launch {
            groupRepository.decideJoinRequest(groupId, nodeId, approve, stamp)
                .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
        }
    }

    fun onGifCatalogOpened() {
        viewModelScope.launch {
            runCatching {
                com.vladimir.messenger.data.gif.GifLibrary.syncWithSwarm(
                    appContext, chatRepository, force = false,
                )
            }
            val my = runCatching {
                com.vladimir.messenger.data.gif.GifLibrary.entries(appContext)
            }.getOrDefault(emptyList())
            val swarm = runCatching {
                com.vladimir.messenger.data.gif.GifLibrary.swarmCatalog(appContext)
            }.getOrDefault(emptyList())
            _uiState.update {
                it.copy(
                    gifTab = if (my.isNotEmpty() || swarm.isNotEmpty()) "swarm" else "external",
                    myGifs = my,
                    swarmGifs = swarm,
                )
            }
        }
    }

    fun setGifTab(tab: String) {
        _uiState.update { it.copy(gifTab = tab) }
    }
    private val thumbRequestedAt = HashMap<String, Long>()

    /** Раунд 129: миниатюры чужих гифок для сетки каталога. */
    fun requestPeerThumbs(entries: List<com.vladimir.messenger.data.gif.SwarmGif>) {
        if (entries.isEmpty()) return
        viewModelScope.launch {
            for (sg in entries) {
                val sha = sg.entry.sha256
                if (com.vladimir.messenger.data.gif.GifLibrary.tinyThumbFile(appContext, sha) != null) continue
                val now = System.currentTimeMillis()
                if (now - (thumbRequestedAt[sha] ?: 0L) < 5 * 60_000L) continue
                thumbRequestedAt[sha] = now
                runCatching {
                    com.vladimir.messenger.data.gif.GifLibrary.requestThumb(
                        appContext, chatRepository, sha, sg.holders,
                    )
                }
            }
        }
    }
    /**
     * Раунд 124: СВОЯ гифка из хранилища телефона. Ложится в библиотеку
     * (превью + индекс), объявляется в каталоге нашей сети - теперь она
     * есть у всех телефонов, без внешнего ресурса.
     */
    fun addOwnGif(uri: android.net.Uri) {
        viewModelScope.launch {
            val added = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val bytes = appContext.contentResolver.openInputStream(uri)
                        ?.use { input -> input.readBytes() }
                        ?: return@withContext null
                    if (bytes.isEmpty() || bytes.size > 30 * 1024 * 1024) return@withContext null
                    val name = runCatching {
                        appContext.contentResolver.query(
                            uri, null, null, null, null,
                        )?.use { cursor ->
                            val idx = cursor.getColumnIndex(
                                android.provider.OpenableColumns.DISPLAY_NAME,
                            )
                            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
                        }
                    }.getOrNull()
                    com.vladimir.messenger.data.gif.GifLibrary.add(
                        appContext,
                        bytes,
                        null,
                        "своя",
                        name?.takeIf { it.isNotBlank() }
                            ?: "своя_${System.currentTimeMillis() / 1000}.gif",
                    )
                }.getOrNull()
            }
            if (added == null) {
                _uiState.update { it.copy(swarmStatus = appContext.getString(R.string.gc_gif_too_big)) }
            } else {
                runCatching {
                    com.vladimir.messenger.data.gif.GifLibrary.syncWithSwarm(
                        appContext, chatRepository, force = false,
                    )
                }
                onGifCatalogOpened()
                _uiState.update { it.copy(swarmStatus = appContext.getString(R.string.gc_gif_added)) }
            }
        }
    }

    /**
     * Раунд 124: файл (гифка) из групповой карточки - в избранное.
     * Копия не делается: хранится ссылка на принятую передачу.
     */
    fun saveFileToFavorites(transfer: com.vladimir.messenger.data.local.entity.FileTransferEntity) {
        viewModelScope.launch {
            val result = savedItems.saveFile(transfer, appContext.getString(R.string.saved_title_group))
            _uiState.update {
                it.copy(
                    swarmStatus = when (result) {
                        com.vladimir.messenger.data.repository.SaveResult.Saved -> appContext.getString(R.string.gc_saved_fav)
                        com.vladimir.messenger.data.repository.SaveResult.AlreadySaved -> appContext.getString(R.string.cd_already_saved)
                        com.vladimir.messenger.data.repository.SaveResult.FileNotReady -> appContext.getString(R.string.cd_file_incomplete)
                    },
                )
            }
        }
    }

    /**
     * Раунд 130: гифка в группу/комментарии уходит ССЫЛКОЙ (как в личке):
     * в ленту попадает карточка от лица отправителя, байты каждый участник
     * тихо подтягивает с хранителей. Файлы (скрепка) едут по-прежнему
     * через сцену и раздачу K2 - это их не касается.
     */
    fun attachLocalGif(sha256: String) {
        sendGifRefToGroup(sha256)
    }

    /** Раунд 130: гифка из сети (синяя точка) - в группу уходит моя ссылка. */
    fun requestSwarmGif(swarm: com.vladimir.messenger.data.gif.SwarmGif, onDone: () -> Unit) {
        sendGifRefToGroup(swarm.entry.sha256)
        onDone()
    }

    /**
     * Раунд 130: выбрал во внешнем каталоге - скачиваю ОДИН раз, селю в
     * библиотеку (становлюсь хранителем) и шлю в группу ССЫЛКУ. Байты
     * участники подтянут с меня тихо.
     */
    fun attachGif(item: com.vladimir.messenger.data.gif.GifItem, onDone: () -> Unit) {
        viewModelScope.launch {
            try {
                // Раунд 121: своя библиотека прежде внешнего каталога.
                var sha = com.vladimir.messenger.data.gif.GifLibrary
                    .shaForGiphyId(appContext, item.id)
                if (sha == null) {
                    val bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        botApi.downloadGif(item.gif)
                    } ?: throw IllegalStateException(appContext.getString(R.string.gc_gif_not_downloaded))
                    val added = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.vladimir.messenger.data.gif.GifLibrary.add(
                            appContext, bytes, item.id, gifSession.query, "gif_" + item.id + ".gif",
                        )
                    } ?: throw IllegalStateException(appContext.getString(R.string.gc_gif_not_saved))
                    sha = added.sha256
                }
                onDone()
                sendGifRefToGroup(sha)
            } catch (e: Exception) {
                android.util.Log.w("GroupChatVM", "gif attach failed", e)
                _uiState.update { it.copy(error = appContext.getString(R.string.gc_gif_not_sent, e.message)) }
            }
        }
    }

    /** Убрать приложенный, но ещё не отправленный файл. */
    fun clearStagedFile() {
        val staged = _uiState.value.stagedFile ?: return
        _uiState.update { it.copy(stagedFile = null) }
        viewModelScope.launch { groupFiles.unstage(groupId, staged.sha256) }
    }

    /** Нажатие «Скачать» на карточке файла: попросить у автора или соседей. */
    fun requestFile(message: MessageEntity, info: com.vladimir.messenger.util.GroupFileMarker.Info) {
        viewModelScope.launch {
            runCatching { groupFiles.request(groupId, message.id, info, message.senderId, manual = true) }
                .onFailure { e -> _uiState.update { it.copy(error = appContext.getString(R.string.gc_request_failed, e.message)) } }
        }
    }

    fun requestSaveReceivedFile(transfer: com.vladimir.messenger.data.local.entity.FileTransferEntity) {
        val file = receivedFileFor(transfer) ?: return
        requestSaveFile(transfer.displayName, file)
    }

    fun requestSaveFile(displayName: String, file: java.io.File) {
        if (!file.isFile) return
        _uiState.update {
            it.copy(pendingSave = com.vladimir.messenger.data.file.PendingFileExport(displayName, file))
        }
    }

    fun onSaveTargetPicked(target: android.net.Uri?) {
        val pending = _uiState.value.pendingSave
        _uiState.update { it.copy(pendingSave = null) }
        if (target == null || pending == null) return
        viewModelScope.launch {
            val ok = runCatching { fileTransferRouter.exportFile(pending.source, target) }.getOrDefault(false)
            _uiState.update {
                it.copy(error = if (ok) appContext.getString(R.string.gc_saved_as, pending.displayName) else appContext.getString(R.string.gc_save_failed))
            }
        }
    }

    /** «Поделиться» принятым файлом (или своей копией) через системное окно. */
    fun shareFile(file: java.io.File, displayName: String, mediaType: String, backTarget: String? = null) {
        val ctx = appContext
        viewModelScope.launch {
            runCatching {
                val dir = java.io.File(ctx.cacheDir, "shared").apply { mkdirs() }
                val dst = java.io.File(dir, displayName.ifBlank { file.name })
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { file.copyTo(dst, overwrite = true) }
                val caption = backTarget?.let { com.vladimir.messenger.data.link.ShortShare.shortened(ctx, it) }
                // Задача 82: плашка «Переслано из APU»+ссылка в самой картинке.
                val stamped = caption?.let { com.vladimir.messenger.data.link.ShareImageStamp.stamp(ctx, dst, mediaType, it) }
                val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", stamped ?: dst)
                val intent = android.content.Intent(android.content.Intent.ACTION_SEND)
                    .setType(mediaType.ifBlank { "application/octet-stream" })
                    .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (caption != null) intent.putExtra(android.content.Intent.EXTRA_TEXT, caption) else if (backTarget != null) _uiState.update { it.copy(error = appContext.getString(R.string.share_backlink_no_link)) }
                val chooser = android.content.Intent.createChooser(intent, appContext.getString(R.string.admin_share))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(chooser)
            }.onFailure { e -> _uiState.update { it.copy(error = appContext.getString(R.string.gc_share_error, e.message)) } }
        }
    }

    private fun observeGroup() {
        viewModelScope.launch {
            groupRepository.observeGroup(groupId).collect { summary ->
                _uiState.update { st ->
                    // Задача 73: права пересчитываем и здесь (участники могли прийти раньше группы).
                    val g = summary?.takeUnless { it.isLeft }
                    st.copy(group = summary, slowModeSeconds = summary?.slowModeSeconds ?: 0,
                        canPin = g?.let { groupActorCanPin(it.ownerId, st.me) } == true,
                        canManageTopics = g?.let { groupActorCanManageTopics(it.ownerId, st.me) } == true,
                        canModerate = g?.let { groupActorCanModerateMessages(it.ownerId, st.me) } == true,
                        myRank = st.me?.rank ?: 5,
                        canAssignRanks = g?.let { groupActorCanAssignRanks(it.ownerId, st.me) } == true)
                }
                refreshAttachRights(_uiState.value.me, summary)
            }
        }
    }

    // ── р250: опросы ────────────────────────────────────────────────────────

    /** Карточки опросов этой группы (канала): ключ - id сообщения. */
    private fun observePolls() = viewModelScope.launch {
        groupRepository.observePolls(groupId).collect { polls -> _uiState.update { it.copy(polls = polls) } }
    }

    /**
     * Новый опрос в текущей теме. Вопрос становится текстом сообщения (поста),
     * а сама карточка уходит следом своим конвертом: прежние версии приложения
     * увидят вопрос обычным сообщением.
     */
    fun createPoll(draft: com.vladimir.messenger.data.group.PollDraft) {
        if (_uiState.value.sending) return
        // Третий рубеж: диалог мог остаться открытым с прошлой версии.
        if (!_uiState.value.canCreatePoll) {
            _uiState.update { it.copy(error = _uiState.value.pollLockedHint) }
            return
        }
        val topicId = _uiState.value.selectedTopicId
        if (topicId == null) {
            _uiState.update { it.copy(error = appContext.getString(R.string.gc_choose_topic)) }
            return
        }
        val question = draft.question.trim()
        val options = draft.options.map { it.trim() }.filter { it.isNotBlank() }
            .take(com.vladimir.messenger.data.group.GroupWire.MAX_POLL_OPTIONS)
            .map { it.take(com.vladimir.messenger.data.group.GroupWire.MAX_POLL_OPTION_CHARS) }
        if (question.isBlank() || options.size < com.vladimir.messenger.data.group.GroupWire.MIN_POLL_OPTIONS) {
            _uiState.update { it.copy(error = appContext.getString(R.string.gc_poll_needs)) }
            return
        }
        _uiState.update { it.copy(sending = true, error = null) }
        viewModelScope.launch {
            try {
                groupRepository.sendMessage(
                    groupId = groupId,
                    topicId = topicId,
                    text = question,
                    poll = com.vladimir.messenger.data.group.PollDraft(
                        question = question,
                        options = options,
                        anonymous = draft.anonymous,
                        multiChoice = draft.multiChoice,
                    ),
                )
                    .onFailure { e -> _uiState.update { it.copy(sending = false, error = e.message) } }
                    .onSuccess { _uiState.update { it.copy(sending = false) } }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(error = e.message ?: appContext.getString(R.string.vm_message_send_failed)) }
            } finally {
                _uiState.update { it.copy(sending = false) }
            }
        }
    }

    /** Отметить вариант: в опросе с одним выбором повторный тап голос отзывает. */
    fun togglePollChoice(poll: com.vladimir.messenger.data.group.PollSummary, index: Int) {
        val current = poll.myChoices
        val next = if (poll.multiChoice) {
            if (index in current) current - index else (current + index).sorted()
        } else {
            if (current == listOf(index)) emptyList() else listOf(index)
        }
        votePoll(poll.pollId, next)
    }

    fun votePoll(pollId: String, choices: List<Int>) {
        viewModelScope.launch {
            groupRepository.votePoll(groupId, pollId, choices)
                .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
        }
    }

    /** Закрыть опрос: автор, владелец или администратор. */
    fun closePoll(pollId: String) {
        viewModelScope.launch {
            groupRepository.closePoll(groupId, pollId)
                .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
        }
    }

    // ── р250: медленный режим ───────────────────────────────────────────────

    /**
     * Остаток ожидания на экране: пока длится пауза, счётчик тикает twice в
     * секунду (человек должен видеть, сколько осталось), а когда режим
     * выключен - проверяем раз в пять секунд, чтобы не гонять базу зря.
     */
    private fun observeSlowMode() {
        viewModelScope.launch {
            while (true) {
                val me = _uiState.value.me?.nodeId.orEmpty()
                val wait = if (me.isBlank()) {
                    0L
                } else {
                    runCatching { groupRepository.slowModeWaitMs(groupId, me) }.getOrDefault(0L)
                }
                _uiState.update { it.copy(slowModeWaitMs = wait) }
                kotlinx.coroutines.delay(if (wait > 0L || _uiState.value.slowModeSeconds > 0) 500L else 1_000L)
            }
        }
    }

    /** Включить (или выключить) медленный режим прямо из чата. */
    fun setSlowMode(seconds: Int) {
        viewModelScope.launch {
            groupRepository.setSlowMode(groupId, seconds)
                .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
        }
    }

    // ── Кнопка SOS ────────────────────────────────────────────────────────

    /**
     * Остаток паузы после нажатия SOS: пока она длится, красная кнопка
     * показывает обратный отсчёт и не нажимается. Метка нажатия лежит в
     * базе, поэтому перезапуск приложения паузу не сбрасывает.
     */
    private fun observeSosCooldown() {
        viewModelScope.launch {
            while (true) {
                val wait = runCatching { groupRepository.sosCooldownRemainingMs(groupId) }
                    .getOrDefault(0L)
                _uiState.update { it.copy(sosCooldownMs = wait) }
                kotlinx.coroutines.delay(if (wait > 0L) 500L else 1_000L)
            }
        }
    }

    /**
     * Нажатие красной кнопки: в открытую тему уходит сразу несколько
     * тревожных сообщений (сколько - настройка группы). Права, видимость
     * кнопки и паузу от повторов проверяет репозиторий; сюда приходит
     * только итог, ошибка показывается общей плашкой.
     */
    fun sendSos() {
        if (_uiState.value.sosSending) return
        // Из списка тем тема не выбрана: пустой id репозиторий сам приведёт
        // к общей теме группы - тревогу должны увидеть все участники.
        val topicId = _uiState.value.selectedTopicId ?: ""
        _uiState.update { it.copy(sosSending = true, error = null) }
        viewModelScope.launch {
            try {
                groupRepository.sendSos(groupId, topicId)
                    .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(error = e.message ?: appContext.getString(R.string.vm_sos_send_failed)) }
            } finally {
                _uiState.update { it.copy(sosSending = false) }
            }
        }
    }

    // ── р250: ответы на сообщения ───────────────────────────────────────────

    /** Долгое нажатие → «Ответить»: цитата встаёт над полем ввода. */
    fun startReply(message: MessageEntity) {
        _uiState.update { it.copy(replyTo = message) }
    }

    fun clearReply() {
        _uiState.update { it.copy(replyTo = null) }
    }

    /** Имя автора сообщения из состава группы (участника могло не быть в списке). */
    private fun nameOf(senderId: String): String =
        _uiState.value.members.firstOrNull { it.nodeId == senderId }
            ?.displayName
            ?.takeIf { it.isNotBlank() }
            ?: appContext.getString(R.string.vm_member_fallback, senderId.takeLast(4))

    /**
     * Чем цитируем: словами из сообщения, без служебных строк - иначе в цитате
     * вместо текста торчали бы куски base64 фотографий и визитки файлов.
     */
    fun quoteText(message: MessageEntity): String =
        com.vladimir.messenger.util.ChatPreviews.human(
            com.vladimir.messenger.util.ForwardMarker.stripHeader(
                com.vladimir.messenger.util.InlineImage.stripImage(message.content)
            ),
        ).orEmpty().ifBlank { appContext.getString(R.string.vm_attachment) }

    /**
     * Левая колонка значков: все свои группы и каналы с непрочитанными.
     * Тот же поток, которым пользуется список групп, — счётчики те же.
     */
    private fun observeAllGroups() {
        viewModelScope.launch {
            groupRepository.observeGroups().collect { list ->
                _uiState.update { it.copy(allGroups = list) }
            }
        }
    }

    /**
     * Участники нужны и для прав (закреп, управление темами), и для подписей
     * сообщений в ленте.
     */
    private fun observeMembers() {
        viewModelScope.launch {
            groupRepository.observeMembers(groupId).collect { members ->
                val me = members.firstOrNull { it.isMe }
                _uiState.update { state ->
                    state.copy(
                        members = members,
                        me = me,
                        canPin = state.group?.takeUnless { it.isLeft }
                            ?.let { groupActorCanPin(it.ownerId, me) } == true,
                        canManageTopics = state.group?.takeUnless { it.isLeft }
                            ?.let { groupActorCanManageTopics(it.ownerId, me) } == true,
                        canModerate = state.group?.takeUnless { it.isLeft }
                            ?.let { groupActorCanModerateMessages(it.ownerId, me) } == true,
                        myRank = me?.rank ?: 5,
                        canAssignRanks = state.group?.takeUnless { it.isLeft }?.let { groupActorCanAssignRanks(it.ownerId, me) } == true,
                    )
                }
                refreshAttachRights(me, _uiState.value.group)
                // р249: состав обновился - имена печатающих могли появиться.
                refreshTypingMembers()
            }
        }
    }

    private fun observeTopics() {
        viewModelScope.launch {
            groupRepository.observeTopics(groupId).collect { topics ->
                val previous = _uiState.value.selectedTopicId
                _uiState.update { state ->
                    val selected = state.selectedTopicId?.takeIf { id -> topics.any { it.id == id } }
                        ?: requestedTopicId?.takeIf { id -> topics.any { it.id == id } }
                        ?: topics.firstOrNull { it.isGeneral }?.id
                        ?: topics.firstOrNull()?.id
                    val changed = selected != state.selectedTopicId
                    state.copy(
                        topics = topics,
                        selectedTopicId = selected,
                        pinned = if (changed) emptyList() else state.pinned,
                        error = if (changed) MessagePinPolicy.visibleError(state.error, 0) else state.error,
                    )
                }
                val selected = _uiState.value.selectedTopicId
                // Ленту и закрепы перезапускаем ТОЛЬКО при смене темы.
                //
                // Раньше они перезапускались на каждом обновлении списка тем, и
                // вместе со сбросом непрочитанных это давало замкнутый круг:
                // запись в group_topics -> новый список тем -> перезапуск ленты
                // -> снова запись. Экран при этом намертво зависал.
                if (selected != null && selected != previous) {
                    observeMessages(selected)
                    observePinned(selected)
                }
            }
        }
    }

    private var messagesJob: kotlinx.coroutines.Job? = null

    /** Просьбы о комментариях к сборщику, пока ветка канала открыта (рой, этап 4). */
    private var commentsJob: kotlinx.coroutines.Job? = null

    /** Открытая ветка: просим последние у сборщика сразу и раз в минуту, пока экран открыт. */
    private fun followComments(topicId: String) {
        commentsJob?.cancel()
        commentsJob = viewModelScope.launch {
            // Большая группа (рой, этап 5): сообщения, пропущенные в офлайне,
            // добираем у соседей; в канале и маленькой группе репозиторий
            // молчит. Один раз на открытие темы - в фоне повторять незачем:
            // живые сообщения приходят волной и эстафетой манифестов.
            runCatching { groupRepository.requestGroupMessages(groupId, topicId) }
            while (true) {
                runCatching { groupRepository.requestComments(groupId, topicId) }
                kotlinx.coroutines.delay(COMMENTS_REFRESH_MS)
            }
        }
    }

    /** «Показать ещё»: попросить у сборщика комментарии старше самых ранних, что есть. */
    fun loadOlderComments() {
        val topicId = _uiState.value.selectedTopicId ?: return
        viewModelScope.launch {
            runCatching { groupRepository.requestComments(groupId, topicId, older = true) }
        }
    }

    // ── Раунд 144: вход в тему - сразу на первом непрочитанном ──────────────

    /** Куда прыгнуть ленте: тема, индекс сообщения, сколько непрочитанных. */
    data class FeedJump(val topicId: String, val index: Int, val unread: Int)

    private val _feedJump = MutableStateFlow<FeedJump?>(null)
    val feedJump: StateFlow<FeedJump?> = _feedJump.asStateFlow()

    private var jumpTopicId: String? = null

    /** Однократный захват на входе в тему (счётчик - до markRead). */
    private var jumpCaptured = false

    fun consumeFeedJump() {
        _feedJump.value = null
    }

    /** Что человек видит: открытую тему и передний ли это план (см. TopicReadingPolicy). */
    private val feedVisibility = TopicFeedVisibility()

    /** Экран сообщает, что видно человеку: открытую тему (`null` — список тем). */
    fun setFeedVisible(topicId: String?, resumed: Boolean = true) {
        if (feedVisibility.update(topicId, resumed) && topicId != null) {
            // Перезапускаем ленту: захват «первого непрочитанного» обязан
            // пройти ДО сброса счётчика, иначе лента откроется на последнем
            // сообщении. Заодно снимается непрочитанное, если человек вернулся
            // в уже открытую тему (например, из фона) и новых событий нет.
            observeMessages(topicId)
        }
    }

    private fun observeMessages(topicId: String) {
        messagesJob?.cancel()
        followComments(topicId)
        jumpTopicId = topicId
        jumpCaptured = false
        messagesJob = viewModelScope.launch {
            groupRepository.observeTopicMessages(groupId, topicId).collect { all ->
                val list = TopicFeedMessages.visible(all)
                _uiState.update { it.copy(messages = list, loadedMessagesTopicId = topicId, moreComments = moreComments(topicId, list.size)) }
                // Только открытая лента на переднем плане считается чтением:
                // из списка тем тревога SOS раньше гасла незамеченной.
                if (!feedVisibility.canMarkRead(topicId)) return@collect
                // Раунд 144: первый выпуск ленты - захватить непрочитанные
                // ДО их сброса и указать ленте первое непрочитанное.
                if (jumpTopicId == topicId && !jumpCaptured) {
                    jumpCaptured = true
                    val unread = runCatching { groupRepository.peekTopicUnread(topicId) }.getOrDefault(0)
                    _feedJump.value = FeedJump(topicId, TopicFeedMessages.unreadIndex(unread, list.size), unread)
                }
                // Экран открыт - значит тема прочитана (и на новых сообщениях).
                groupRepository.markRead(groupId, topicId)
            }
        }
    }

    /** Сколько комментариев у сборщика сверх [shown] текстовых сообщений темы (включая пост). */
    private fun moreComments(topicId: String, shown: Int): Int {
        val atHub = groupRepository.commentCounts.value[topicId] ?: return 0
        return (atHub - (shown - 1).coerceAtLeast(0)).coerceAtLeast(0)
    }

    /** Число комментариев у сборщика пришло или изменилось - пересчитать «ещё N». */
    private fun observeCommentCounts() {
        viewModelScope.launch {
            groupRepository.commentCounts.collect {
                val topicId = _uiState.value.selectedTopicId
                if (topicId != null) {
                    _uiState.update { state -> state.copy(moreComments = moreComments(topicId, state.messages.size)) }
                }
            }
        }
    }

    private var pinnedJob: kotlinx.coroutines.Job? = null

    /** Закрепы выбранной темы. У каждой темы — свой список закреплённых. */
    private fun observePinned(topicId: String) {
        pinnedJob?.cancel()
        pinnedJob = viewModelScope.launch {
            groupRepository.observePinned(groupId, topicId).collect { list ->
                _uiState.update { state ->
                    if (state.selectedTopicId != topicId) state else state.copy(
                        pinned = list,
                        error = MessagePinPolicy.visibleError(state.error, list.size),
                    )
                }
            }
        }
    }

    fun selectTopic(topicId: String) {
        _uiState.update {
            it.copy(
                selectedTopicId = topicId,
                pinned = emptyList(),
                error = MessagePinPolicy.visibleError(it.error, 0),
            )
        }
        observeMessages(topicId)
        observePinned(topicId)
        // р249: индикатор «печатает…» считается по открытой теме.
        refreshTypingMembers()
    }

    /** Срок паузы уведомлений отдельной темы или ветки комментариев канала. */
    fun topicMutedUntilMs(topicId: String): Long =
        notificationMuteStore.topicMutedUntilMs(groupId, topicId)

    fun setTopicNotificationsMutedUntil(topicId: String, untilMs: Long) {
        notificationMuteStore.setTopicMutedUntil(groupId, topicId, untilMs)
    }

    /** Пауза уведомлений всей группы или канала (личная настройка). */
    fun setGroupNotificationsMutedUntil(untilMs: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { groupRepository.setGroupMutedUntil(groupId, untilMs) }
                .onFailure { error ->
                    _uiState.update { it.copy(error = error.message ?: appContext.getString(R.string.cd_notify_failed)) }
                }
        }
    }

    /**
     * Раунд 213: короткая ссылка-приглашение для QR в шапке группы/канала.
     * Null - бессрочной ссылки нет (её создают в «Ссылках» управления).
     */
    suspend fun inviteQrLink(): String? =
        runCatching { groupRepository.inviteQrLink(groupId) }.getOrNull()

    /** Обычная ссылка для отправки через системное меню Android. */
    fun inviteShareLink(onLoaded: (Pair<String, String>?) -> Unit) {
        viewModelScope.launch {
            val invite = withContext(Dispatchers.IO) {
                runCatching { groupRepository.inviteLinkFor(groupId) }.getOrNull()
            }
            onLoaded(invite)
        }
    }

    /** Личные чаты — адресаты приглашения внутри APU. */
    fun personalChatsOnce(onLoaded: (List<Chat>) -> Unit) {
        viewModelScope.launch {
            val chats = withContext(Dispatchers.IO) {
                runCatching { chatRepository.getAllChats() }.getOrDefault(emptyList())
            }
            onLoaded(chats.sortedBy { it.contactName.lowercase() })
        }
    }

    /** Не предлагаем повторно приглашать уже вступивших участников. */
    fun groupMemberIdsOnce(targetGroupId: String, onLoaded: (Set<String>) -> Unit) {
        viewModelScope.launch {
            val ids = withContext(Dispatchers.IO) {
                runCatching {
                    groupRepository.searchMembers(targetGroupId, "").map { it.nodeId }
                }.getOrDefault(emptyList())
            }
            onLoaded(ids.toSet())
        }
    }

    /** Отправляет карточки APU с верным действием «Вступить»/«Подписаться». */
    fun sendGroupInviteToChats(
        group: GroupSummary,
        chatIds: List<String>,
        onDone: (sent: Int, failed: Int) -> Unit,
    ) {
        viewModelScope.launch {
            val recipients = chatIds.distinct().take(GroupInviteCardSender.MAX_RECIPIENTS)
            val invite = withContext(Dispatchers.IO) {
                runCatching { groupRepository.inviteLinkFor(group.id) }.getOrNull()
            }
            if (invite == null) {
                onDone(0, recipients.size)
                return@launch
            }

            val body = GroupInviteCardSender.build(
                isChannel = group.isChannel,
                title = invite.first,
                about = group.about,
                link = invite.second,
                isPublic = group.isPublic,
                needsApproval = !group.isPublic,
            )
            var sent = 0
            var failed = 0
            for (chatId in recipients) {
                val chat = withContext(Dispatchers.IO) {
                    runCatching { chatRepository.getChatById(chatId) }.getOrNull()
                }
                if (chat == null || chat.contactId.isBlank()) {
                    failed++
                    continue
                }
                val result = runCatching {
                    chatRepository.sendMessage(chat.id, chat.contactId, body)
                }.getOrNull()
                if (result?.isSuccess == true) sent++ else failed++
            }
            onDone(sent, failed)
        }
    }

    fun createTopic(name: String, iconEmoji: String) {
        viewModelScope.launch {
            groupRepository.createTopic(groupId, name, iconEmoji)
                .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
        }
    }

    /** Раунд 260: правка темы из шапки (имя + значок). */
    fun updateTopic(topicId: String, name: String, iconEmoji: String) {
        viewModelScope.launch {
            groupRepository.updateTopic(topicId, name, iconEmoji)
                .reportTopicError()
        }
    }

    fun deleteTopic(topicId: String) { viewModelScope.launch { groupRepository.deleteTopic(topicId).reportTopicError() } }
    /** Задача 84: доступ темы по рангу и ранг участнику. */
    fun setTopicGate(topicId: String, minRank: Int, accessMode: Int) { viewModelScope.launch { groupRepository.setTopicGate(topicId, minRank, accessMode).reportTopicError() } }
    fun setMemberRank(targetId: String, rank: Int) { viewModelScope.launch { groupRepository.setMemberRank(groupId, targetId, rank).reportTopicError() } }
    fun setTopicClosed(topicId: String, closed: Boolean) { viewModelScope.launch { groupRepository.setTopicClosed(topicId, closed).reportTopicError() } }
    private fun Result<Unit>.reportTopicError() = onFailure { e -> _uiState.update { it.copy(error = e.message) } }

    // ── р237: черновик темы ────────────────────────────────────────────────

    /**
     * Текст поля ввода изменился: держим черновик у себя и (не чаще раза в
     * 1.5 с) рассказываем партнёрскому устройству - на втором телефоне
     * той же личности текст должен ждать так же, как здесь.
     */
    fun onDraftChanged(text: String) {
        _uiState.update { it.copy(draft = text) }
        // р249: группа должна видеть «печатает…» так же, как собеседник в личке.
        publishTyping(text.isNotBlank())
        val key = draftKey
        if (key.isBlank()) return
        com.vladimir.messenger.data.draft.DraftStore.save(key, text)
        val now = System.currentTimeMillis()
        if (now - lastDraftSentAt < DRAFT_REFRESH_MS && text.isNotEmpty()) return
        lastDraftSentAt = now
        com.vladimir.messenger.data.mirror.MirrorHub.publishDraft(key, text)
    }

    /** р237: черновик с партнёрского устройства - показать, если поле пустое. */
    private fun observeDrafts() {
        viewModelScope.launch {
            com.vladimir.messenger.data.draft.DraftStore.drafts.collect { drafts ->
                val key = draftKey
                if (key.isBlank()) return@collect
                val text = drafts[key].orEmpty()
                if (text.isEmpty()) return@collect
                if (_uiState.value.draft.isNotBlank()) return@collect
                _uiState.update { it.copy(draft = text) }
            }
        }
    }

    /** Отложенная отправка текста группы в назначенное время (тема - выбранная). */
    fun scheduleSend(context: android.content.Context, sendAtMs: Long, quiet: Boolean) {
        val state = _uiState.value
        val topicId = state.selectedTopicId ?: return
        val text = state.draft.trim()
        if (text.isEmpty() || state.stagedFile != null) return
        com.vladimir.messenger.worker.ScheduledSendWorker.enqueue(
            context,
            com.vladimir.messenger.data.schedule.ScheduledSendStore.Item(
                id = java.util.UUID.randomUUID().toString(),
                isGroup = true,
                targetId = groupId,
                topicId = topicId,
                text = text,
                sendAtMs = sendAtMs,
                quiet = quiet,
            ),
        )
        onDraftChanged("")
    }

    fun send(text: String, quiet: Boolean = false) {
        if (_uiState.value.sending) return
        val topicId = _uiState.value.selectedTopicId ?: return
        val staged = _uiState.value.stagedFile
        if (text.isBlank() && staged == null) return
        // р250: ответ уходит вместе с сообщением, остальным доедет своим конвертом.
        val source = _uiState.value.replyTo
        val reply = if (source == null) {
            null
        } else {
            com.vladimir.messenger.data.group.GroupRepository.ReplyTarget(
                messageId = source.id,
                author = nameOf(source.senderId),
                text = quoteText(source),
            )
        }
        // Черновик снимаем ДО отправки: уход с экрана отменяет viewModelScope и колбэк не выполнится.
        if (text.isNotBlank()) onDraftChanged("")
        _uiState.update { it.copy(sending = true, error = null) }
        viewModelScope.launch {
            try {
                // Файл (этап 9): в сообщении едет визитка и подпись «📎 имя
                // (размер)» - старые версии видят подпись, новые рисуют карточку;
                // сам файл участники просят у меня и друг у друга.
                val body = if (staged == null) {
                    if (quiet) com.vladimir.messenger.util.QuietMessage.wrap(text) else text
                } else {
                    com.vladimir.messenger.util.GroupFileMarker.compose(text, staged)
                }
                groupRepository.sendMessage(groupId, topicId, body, reply = reply)
                    .onFailure { e -> _uiState.update { it.copy(sending = false, draft = com.vladimir.messenger.data.draft.restoredDraftText(draftKey, text), error = e.message) } }
                    .onSuccess {
                        // Ответ отправлен - цитата над полем ввода больше не нужна.
                        _uiState.update { it.copy(sending = false, stagedFile = null, replyTo = null) }
                    }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(error = e.message ?: appContext.getString(R.string.vm_message_send_failed)) }
            } finally {
                _uiState.update { it.copy(sending = false) }
            }
        }
    }

    /** «Поделиться координатами» в группу/тему: тот же провод APULOC1, что в личке. */
    fun sendLocation(lat: Double, lon: Double, accuracyM: Int?, label: String) {
        val topicId = _uiState.value.selectedTopicId ?: return
        val qualified = ReferralRankStore.qualifiedDirectCount(appContext)
        if (!FeatureRankPolicy.isAllowed(qualified, RankCapability.SHARE_LOCATION)) {
            _uiState.update {
                it.copy(error = RankEntitlementText.locked(appContext, qualified, RankCapability.SHARE_LOCATION))
            }
            return
        }
        viewModelScope.launch {
            groupRepository.sendMessage(
                groupId, topicId,
                com.vladimir.messenger.util.LocationShare.format(lat, lon, accuracyM, label),
            ).onFailure { e -> _uiState.update { it.copy(error = e.message) } }
        }
    }

    /** Подсказка по геолокации - в общую плашку ошибок группы. */
    fun showLocationNotice(text: String) {
        _uiState.update { it.copy(error = text) }
    }

    /**
     * Раунд 130: отправить ССЫЛКУ на гифку в группу/тему комментариев.
     * Карточка от лица отправителя; байты каждый участник тихо тянет
     * с хранителей - в личные чаты ничего не приходит.
     */
    fun sendGifRefToGroup(sha256: String) {
        if (_uiState.value.sending) return
        val topicId = _uiState.value.selectedTopicId
        if (topicId == null) {
            _uiState.update { it.copy(error = appContext.getString(R.string.gc_choose_topic)) }
            return
        }
        _uiState.update { it.copy(sending = true, error = null) }
        viewModelScope.launch {
            try {
                groupRepository.sendMessage(groupId, topicId, com.vladimir.messenger.data.gif.GifLibrary.refContent(sha256))
                    .onFailure { e -> _uiState.update { it.copy(sending = false, error = e.message) } }
                    .onSuccess {
                        _uiState.update { it.copy(sending = false) }
                        ensureGifRefInternal(sha256)
                        // Раунд 131: объявить каталог - участники должны узнать
                        // во мне хранителя новой гифки.
                        runCatching {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                com.vladimir.messenger.data.gif.GifLibrary.syncWithSwarm(
                                    appContext, chatRepository, force = false,
                                )
                            }
                        }
                    }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(error = e.message ?: appContext.getString(R.string.vm_message_send_failed)) }
            } finally {
                _uiState.update { it.copy(sending = false) }
            }
        }
    }

    /** Раунд 129: миниатюры уже подключены; карточка просит байты. */
    fun ensureGifRef(sha256: String) {
        viewModelScope.launch { ensureGifRefInternal(sha256) }
    }

    private suspend fun ensureGifRefInternal(sha256: String) {
        val have = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.vladimir.messenger.data.gif.GifLibrary.gifFile(appContext, sha256)?.isFile == true
        }
        if (have) return
        val holders = runCatching {
            com.vladimir.messenger.data.gif.GifLibrary.swarmCatalog(appContext)
        }.getOrDefault(emptyList())
            .firstOrNull { it.entry.sha256 == sha256 }?.holders.orEmpty()
        if (holders.isEmpty()) return
        com.vladimir.messenger.data.gif.GifLibrary.rememberWant(sha256)
        runCatching {
            com.vladimir.messenger.data.gif.GifLibrary.requestGif(
                appContext, chatRepository, sha256, holders,
            )
        }
    }

    fun togglePin(messageId: String, pinned: Boolean) {
        val topicAtRequest = _uiState.value.selectedTopicId
        viewModelScope.launch(Dispatchers.IO) {
            groupRepository.setPinned(groupId, messageId, pinned)
                .onFailure { error ->
                    _uiState.update { state ->
                        // A delayed failure in the previous topic must not leak into this one.
                        if (error.message == MessagePinPolicy.LIMIT_REACHED_MESSAGE &&
                            state.selectedTopicId != topicAtRequest
                        ) state else state.copy(error = error.message)
                    }
                }
        }
    }

    /** Раунд 135: удалить сообщение только у себя. */
    /** Отредактировать своё сообщение группы/канала (провод и приёмник уже есть). */
    fun editMessage(messageId: String, newText: String) {
        viewModelScope.launch {
            groupRepository.editMessage(groupId, messageId, newText)
                .onFailure { e -> _uiState.update { it.copy(error = e.message.orEmpty()) } }
        }
    }

    fun deleteMessageForMe(messageId: String) {
        viewModelScope.launch {
            runCatching { groupRepository.deleteMessageForMe(groupId, messageId) }
                .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
        }
    }

    /** Раунд 135: удалить своё сообщение у всех (автор или владелец). */
    fun deleteMessageForAll(messageId: String) {
        viewModelScope.launch {
            groupRepository.deleteMessageForAll(groupId, messageId)
                .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
        }
    }

    /** Множественный выбор сообщений в ленте группы/канала. */
    fun toggleSelectMessage(messageId: String) {
        _uiState.update { state ->
            val next = state.selectedMessageIds.toMutableSet()
            if (!next.add(messageId)) next.remove(messageId)
            state.copy(selectedMessageIds = next)
        }
    }

    fun clearMessageSelection() {
        _uiState.update { it.copy(selectedMessageIds = emptySet()) }
    }

    /** Сколько сообщений у автора в этой группе или канале. */
    suspend fun countAuthorMessages(authorId: String): Int =
        groupRepository.countMessagesByAuthor(groupId, authorId)

    /**
     * Выполнить выбранные действия из модального окна удаления и модерации:
     * удаление выбранных сообщений, удаление всех сообщений автора, очистка всей
     * истории группы/канала, выставление анти-рейтинга профилю, ограничение прав
     * и блокировка автора.
     */
    fun applyModeration(
        messageIds: List<String>,
        authorId: String,
        result: com.vladimir.messenger.ui.components.ApuModerationResult,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(selectedMessageIds = emptySet()) }
            when {
                result.deleteAllInGroup -> {
                    groupRepository.deleteAllMessagesInGroup(groupId)
                        .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
                }
                result.deleteAllFromAuthor && authorId.isNotBlank() -> {
                    groupRepository.deleteAllMessagesFromAuthor(groupId, authorId)
                        .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
                }
                else -> {
                    for (msgId in messageIds) {
                        if (result.deleteForAll) {
                            groupRepository.deleteMessageForAll(groupId, msgId)
                                .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
                        } else {
                            runCatching { groupRepository.deleteMessageForMe(groupId, msgId) }
                                .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
                        }
                    }
                }
            }
            if (result.giveAntiRating && authorId.isNotBlank()) {
                val peers = _uiState.value.members.map { it.nodeId }
                hearts.addAntiRating(authorId, peers)
            }
            if (result.restrictAuthorPermissions && authorId.isNotBlank()) {
                groupRepository.restrictMemberPermissions(groupId, authorId, result.allowedMemberMask)
                    .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
            }
            if (result.blockAuthor && authorId.isNotBlank()) {
                groupRepository.setMemberBlocked(groupId, authorId, true)
                    .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
            }
        }
    }

    /** Подписка на счётчики анти-рейтинга участников. */
    private fun observeAntiRatings() {
        viewModelScope.launch {
            hearts.observeAntiCountsMap().collect { map ->
                _uiState.update { state ->
                    val peer = state.inspectedPeerId
                    state.copy(
                        antiRatings = map,
                        inspectedPeerAntiCount = if (peer != null) (map[peer] ?: 0) else state.inspectedPeerAntiCount,
                    )
                }
            }
        }
        viewModelScope.launch {
            hearts.observeAntiWarnings().collect { warnings ->
                _uiState.update { state ->
                    val peer = state.inspectedPeerId
                    val until = if (peer != null) (warnings[peer] ?: 0L) else state.inspectedPeerAntiUntilMs
                    state.copy(
                        antiWarnings = warnings,
                        inspectedPeerAntiWarning = peer != null && until > 0L,
                        inspectedPeerAntiUntilMs = until,
                    )
                }
            }
        }
        viewModelScope.launch {
            val me = kotlinx.coroutines.withContext(Dispatchers.IO) {
                appContext.getSharedPreferences("p2p_prefs", android.content.Context.MODE_PRIVATE)
                    .getString("node_id", null)
                    ?.takeIf { it.isNotBlank() }
                    ?: com.vladimir.messenger.data.RustBridge.nodeId().orEmpty()
            }
            if (me.isBlank()) return@launch
            hearts.observeMyAntiTargets(me).collect { targets ->
                _uiState.update { state ->
                    val peer = state.inspectedPeerId
                    state.copy(
                        myAntiRatings = targets,
                        inspectedPeerAntiMine = if (peer != null) (peer in targets) else state.inspectedPeerAntiMine,
                    )
                }
            }
        }
    }

    /** Открыть карточку профиля участника группы/канала. */
    fun openPeerProfile(peerId: String, peerName: String) {
        if (peerId.isBlank()) return
        _uiState.update {
            it.copy(
                inspectedPeerId = peerId, inspectedPeerName = peerName,
                inspectedPeerHearts = 0, inspectedPeerHeartMine = false,
                inspectedPeerAntiCount = it.antiRatings[peerId] ?: 0, inspectedPeerAntiMine = peerId in it.myAntiRatings,
                inspectedPeerAntiWarning = false, inspectedPeerAntiUntilMs = 0L,
            )
        }
        viewModelScope.launch {
            val hCount = hearts.countOf(peerId)
            val hMine = hearts.isMine(peerId)
            val anti = hearts.antiStateOf(peerId)
            val aMine = hearts.isMyAntiRating(peerId)
            _uiState.update { state ->
                if (state.inspectedPeerId != peerId) state else state.copy(
                    inspectedPeerHearts = hCount,
                    inspectedPeerHeartMine = hMine,
                    inspectedPeerAntiCount = anti.total,
                    inspectedPeerAntiMine = aMine,
                    inspectedPeerAntiWarning = anti.warning,
                    inspectedPeerAntiUntilMs = anti.warningUntilMs,
                )
            }
        }
    }

    fun closePeerProfile() {
        _uiState.update { it.copy(inspectedPeerId = null) }
    }

    fun togglePeerHeart(peerId: String) {
        if (peerId.isBlank()) return
        viewModelScope.launch {
            val mine = hearts.toggle(peerId)
            val count = hearts.countOf(peerId)
            _uiState.update { state ->
                if (state.inspectedPeerId != peerId) state else state.copy(
                    inspectedPeerHeartMine = mine,
                    inspectedPeerHearts = count,
                )
            }
        }
    }

    fun togglePeerAntiRating(peerId: String) {
        if (peerId.isBlank()) return
        viewModelScope.launch {
            val peers = _uiState.value.members.map { it.nodeId }
            val mine = hearts.toggleAntiRating(peerId, peers)
            val anti = hearts.antiStateOf(peerId)
            _uiState.update { state ->
                if (state.inspectedPeerId != peerId) state else state.copy(
                    inspectedPeerAntiMine = mine,
                    inspectedPeerAntiCount = anti.total,
                    inspectedPeerAntiWarning = anti.warning,
                    inspectedPeerAntiUntilMs = anti.warningUntilMs,
                )
            }
        }
    }

    /** Переслать сообщение темы себе в «Избранное». */
    fun saveToFavorites(text: String) {
        val source = _uiState.value.group?.title.orEmpty()
        val topicId = _uiState.value.selectedTopicId.orEmpty()
        viewModelScope.launch {
            // Вложенная картинка (служебная строка) уходит в фотографии
            // записи, а не в её текст: иначе в избранном тянулись бы «буквы».
            savedItems.saveText(
                com.vladimir.messenger.util.InlineImage.stripImage(text),
                if (source.isBlank()) "" else appContext.getString(R.string.saved_title_group_named, source),
                com.vladimir.messenger.data.repository.SavedOrigin(
                    kind = com.vladimir.messenger.data.repository.SavedOrigin.GROUP,
                    id = groupId,
                    topicId = topicId,
                ),
                photos = listOfNotNull(com.vladimir.messenger.util.InlineImage.extractB64(text)),
            )
            _uiState.update { it.copy(error = appContext.getString(R.string.gc_saved_fav)) }
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(error = null) }
    }

    /** Реакции всей группы: поток уже уведён на IO внутри репозитория. */
    private fun observeReposts() {
        viewModelScope.launch {
            repostRepository.observeCounts(groupId).collect { map ->
                _uiState.update { it.copy(repostCounts = map) }
            }
        }
    }

    private fun observeReactions() {
        viewModelScope.launch {
            reactionRepository.observeChat(groupId).collect { map ->
                _uiState.update { it.copy(reactions = map) }
            }
        }
    }

    /** Поставить или снять реакцию на сообщение группы или канала. */
    fun toggleReaction(messageId: String, emoji: String) {
        viewModelScope.launch { reactionRepository.toggle(groupId, messageId, emoji) }
    }

    /** Убрать свою реакцию, какой бы она ни была. */
    fun removeReaction(messageId: String) {
        viewModelScope.launch { reactionRepository.removeMine(groupId, messageId) }
    }

    // Раунд 203: «Поделиться в APU» - друзья, группы+темы, каналы+посты.
    suspend fun forwardTargets(): List<com.vladimir.messenger.ui.components.ForwardTarget> {
        val nicks = chatRepository.forwardFriendUsernames()
        val friends = chatRepository.forwardFriends().map {
            ForwardTarget(ForwardKind.FRIEND, it.id, it.contactName, subtitle = nicks[it.contactId].orEmpty())
        }
        val groups = groupRepository.forwardGroups().map {
            com.vladimir.messenger.ui.components.ForwardTarget(
                com.vladimir.messenger.ui.components.ForwardKind.GROUP,
                it.id,
                it.title,
                it.isChannel,
            )
        }
        return friends + groups
    }

    /** Темы группы / посты канала для второго шага выбора цели. */
    suspend fun forwardTopics(groupId: String): List<com.vladimir.messenger.ui.components.ForwardTopic> =
        groupRepository.forwardTopics(groupId).map {
            com.vladimir.messenger.ui.components.ForwardTopic(it.id, it.name, it.iconEmoji)
        }

    /**
     * Раунд 203: переслать текст в выбранную цель. Над пересылаемым
     * пишется ссылка на источник: «↩ Переслано из «…»».
     */
    fun forwardMessage(
        text: String,
        sourceLabel: String,
        target: com.vladimir.messenger.ui.components.ForwardTarget,
        sourceMessageId: String = "",
        onResult: (Boolean) -> Unit,
    ) {
        viewModelScope.launch {
            val topic = _uiState.value.selectedTopicId ?: ""
            val srcGroup = runCatching { groupRepository.forwardGroupById(groupId) }.getOrNull()
            val body = com.vladimir.messenger.util.ForwardMarker.buildBody(
                true,
                groupId,
                topic,
                sourceLabel,
                text,
                srcGroup?.inviteSlug.orEmpty(),
                srcGroup?.ownerId.orEmpty(),
                srcGroup?.isChannel == true,
            )
            val res = if (target.kind == com.vladimir.messenger.ui.components.ForwardKind.FRIEND) {
                chatRepository.sendMessage(target.id, "", body)
            } else {
                groupRepository.sendMessage(target.id, target.topicId ?: "", body)
            }
            // Счётчик репостов исходного сообщения: сигнал уходит группе.
            if (res.isSuccess && sourceMessageId.isNotBlank()) {
                runCatching { repostRepository.noteForward(groupId, sourceMessageId) }
            }
            onResult(res.isSuccess)
        }
    }

    /** Раунд 203: тап по источнику пересылки - куда открывать. */
    suspend fun resolveForwardTap(ref: com.vladimir.messenger.util.ForwardMarker.Ref): com.vladimir.messenger.util.ForwardMarker.Open {
        return if (!ref.isGroup) {
            val chat = chatRepository.forwardChatByContact(ref.id)
            if (chat == null) {
                com.vladimir.messenger.util.ForwardMarker.Open.Missing(appContext.getString(R.string.cd_no_contact))
            } else {
                com.vladimir.messenger.util.ForwardMarker.Open.Chat(chat.id, chat.contactName, chat.contactId)
            }
        } else {
            val group = groupRepository.forwardGroupById(ref.id)
            if (group == null || group.isLeft) {
                // Раунд 203 (владелец): вместо «недоступно» - вступить/подписаться.
                if (ref.slug.isNotBlank()) {
                    com.vladimir.messenger.util.ForwardMarker.Open.Join(
                        com.vladimir.messenger.data.group.GroupInviteLinks.build(
                            ref.slug,
                            ref.id,
                            ref.ownerId.takeIf { it.isNotBlank() },
                            ref.isChannel,
                            false,
                            ref.topicId.takeIf { it.isNotBlank() },
                        )
                    )
                } else {
                    com.vladimir.messenger.util.ForwardMarker.Open.Missing(appContext.getString(R.string.cd_no_invite_link))
                }
            } else {
                com.vladimir.messenger.util.ForwardMarker.Open.Group(group.id, ref.topicId.takeIf { it.isNotBlank() })
            }
        }
    }

    private companion object {
        /** р237: черновик уходит партнёру не чаще раза в 1.5 с. */
        const val DRAFT_REFRESH_MS = 1_500L

        /** Пока ветка открыта, просьба о комментариях повторяется с таким шагом. */
        const val COMMENTS_REFRESH_MS = 60_000L

        /** р249: «печатаю» группе повторяем не чаще раза в 2.5 с. */
        const val TYPING_REFRESH_MS = 2_500L
    }
}
