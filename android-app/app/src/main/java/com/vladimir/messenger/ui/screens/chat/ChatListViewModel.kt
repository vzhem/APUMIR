package com.vladimir.messenger.ui.screens.chat

import android.util.Log
import com.vladimir.messenger.R
import com.vladimir.messenger.util.localizedChatPreview
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vladimir.messenger.domain.model.Chat
import com.vladimir.messenger.domain.usecase.ObserveNetworkStatusUseCase
import com.vladimir.messenger.data.group.GroupRole
import com.vladimir.messenger.data.local.dao.ChatDao
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.dao.InboxPinDao
import com.vladimir.messenger.data.local.dao.InboxPinKind
import com.vladimir.messenger.data.local.dao.InboxPinMutation
import com.vladimir.messenger.data.repository.NetworkStatus
import com.vladimir.messenger.data.mirror.MirrorHub
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Разделы главного экрана.
 *
 * Полоска разделов под рангом пролистывается вбок. Разделы «Админ ...»
 * появляются только у того, кто группу или канал создал (или назначен
 * администратором): остальным они не показываются вовсе.
 * Вкладка «Не прочитано» — как в Viber: только чаты/группы/каналы с
 * unreadCount>0, с бейджем количества чатов.
 */
enum class InboxSection(@StringRes val labelRes: Int) {
    All(R.string.inbox_all),
    Unread(R.string.inbox_unread),
    /**
     * Заявки на вступление, которые этот телефон может решить (владелец
     * или администратор с правом приглашать). Появляется только когда
     * такие заявки есть — как «Не прочитано» (владелец, 2026-12-28).
     */
    JoinRequests(R.string.inbox_join_requests),
    Chats(R.string.inbox_chats),
    Groups(R.string.inbox_groups),
    Channels(R.string.inbox_channels),
    AdminGroups(R.string.inbox_admin_groups),
    AdminChannels(R.string.inbox_admin_channels),
    /** р249: убранное из общего списка - чаты, группы и каналы в архиве. */
    Archive(R.string.inbox_archive),
}

// Модели строк (InboxGroup, InboxItem) вынесены в InboxItems.kt рядом.

data class ChatListUiState(
    val chats: List<Chat>        = emptyList(),
    val isLoading: Boolean       = true,
    val error: String?           = null,
    val networkStatus: NetworkStatus = NetworkStatus.Disconnected,
    val searchQuery: String      = "",
    val filteredChats: List<Chat> = emptyList(),
    val rankBadge: String        = "",
    /**
     * Ранг VIP («Проводник», 10-й, и выше): знак у имени и кольцо у аватарки.
     * Решение владельца от 2026-10-06.
     */
    val rankVip: Boolean         = false,
    /**
     * Собеседники, чей сообщённый ранг дотягивает до VIP (конверт APURANK1):
     * у их имён в списке стоит знак VIP. Пустое множество — никто ещё не
     * сообщал ранг, и знаков нет.
     */
    val vipPeerIds: Set<String>  = emptySet(),
    /** Группы, в которых телефон состоит (без тех, из которых вышел). */
    val groups: List<InboxGroup> = emptyList(),
    /** Выбранный раздел. */
    val section: InboxSection    = InboxSection.All,
    /** Разделы, которые этому телефону показывать: админские - по факту наличия групп. */
    val sections: List<InboxSection> = listOf(
        InboxSection.All,
        InboxSection.Chats,
        InboxSection.Groups,
        InboxSection.Channels,
    ),
    /** Готовый список выбранного раздела, уже отфильтрованный поиском. */
    val items: List<InboxItem>   = emptyList(),
    /**
     * Готовые списки ВСЕХ разделов, посчитанные один раз в фоне.
     *
     * Листалка во время жеста показывает две страницы сразу, и раньше соседняя
     * страница пересчитывала свой список прямо во время отрисовки. Теперь все
     * разделы считаются разом при изменении данных, а страница только берёт
     * готовое.
     */
    val itemsBySection: Map<InboxSection, List<InboxItem>> = emptyMap(),
    /** Папки чатов (Telegram-стиль): порядок здесь — порядок вкладок. */
    val folders: List<com.vladimir.messenger.data.folder.ChatFolder> = emptyList(),
    /** Готовые списки папок по их id, посчитаны тем же проходом, что и разделы. */
    val itemsByFolder: Map<String, List<InboxItem>> = emptyMap(),
    /** Сколько чатов с непрочитанным в каждой папке — бейджи папок-вкладок. */
    val folderUnread: Map<String, Int> = emptyMap(),
    /** Сколько строк сейчас загружено с диска (окно). */
    val loadedWindow: Int = 50,
    /** Есть ли ещё строки за пределами окна - список досыпается на прокрутке. */
    val canLoadMore: Boolean = false,
    /** Количество чатов/групп/каналов с непрочитано >0 — бейдж вкладки «Не прочитано». */
    val unreadCount: Int = 0,
    /** Заявки на вступление, которые этот телефон вправе решить сам (вкладка «Заявки»). */
    val joinRequests: List<InboxJoinRequest> = emptyList(),
    /** Сколько таких заявок — бейдж вкладки «Заявки». */
    val pendingJoinCount: Int = 0,
)

@kotlinx.coroutines.FlowPreview
@kotlinx.coroutines.ExperimentalCoroutinesApi
@HiltViewModel
class ChatListViewModel @Inject constructor(
    private val observeNetworkStatusUseCase: ObserveNetworkStatusUseCase,
    private val chatDao: ChatDao,
    private val groupDao: GroupDao,
    private val inboxPinDao: InboxPinDao,
    private val chatRepository: com.vladimir.messenger.data.repository.ChatRepository,
    private val chatClear: com.vladimir.messenger.data.chatclear.ChatClearDelivery,
    private val contactRepository: com.vladimir.messenger.data.repository.ContactRepository,
    private val groupRepository: com.vladimir.messenger.data.group.GroupRepository,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
    /** Рассылка своего ранга собеседникам (знак VIP у имени): нужна, когда ранг вырос. */
    private val peerRankBroadcaster: com.vladimir.messenger.data.rank.PeerRankBroadcaster,
    /**
     * Ранги собеседников: поток узлов-элиты, по нему рисуется знак VIP у имени.
     * Источник — общая таблица `peer_ranks`, а не адресная книга, поэтому знак
     * виден и у тех, кого в контактах нет.
     */
    private val peerRankStore: com.vladimir.messenger.data.rank.PeerRankStore,
    /** Отклики на истории: значки и комментарии зрителей. */
    private val storyFeedback: com.vladimir.messenger.data.story.StoryFeedbackRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ChatListUiState())
    val uiState: StateFlow<ChatListUiState> = _uiState.asStateFlow()

    /** Выбранный раздел и строка поиска - отдельными потоками. */
    private val section = MutableStateFlow(InboxSection.All)
    private val searchQuery = MutableStateFlow("")

    /**
     * Размер загруженного окна.
     *
     * С диска читается не вся переписка, а верхушка списка. Когда прокрутка
     * подходит к концу загруженного, окно растёт на страницу - и запрос к базе
     * перезапускается сам, потому что окно участвует в потоке данных.
     */
    private val windowSize = MutableStateFlow(PAGE_SIZE)

    /**
     * Мой идентификатор узла. Спрашиваем ядро ОДИН раз за жизнь экрана.
     *
     * Раньше его дёргали на каждое обновление списка групп. Вызов уходит в
     * ядро и ждёт его внутренний замок, поэтому при частых обновлениях экран
     * замирал. Идентификатор за время работы не меняется - незачем спрашивать
     * повторно.
     */
    private val myNodeId = CompletableDeferred<String>()

    // Раунд 201 (владелец: «долго этот экран при включении»): конвейер
    // списка НЕ ждёт готовности узла. myNodeId.await() в пути данных
    // держал первый кадр, пока ядро поднимается (без сети - особенно
    // долго). Список собирается сразу из базы; роли владельца/админа
    // подтянутся отдельным кадром, когда идентификатор прилетит.
    private val myIdFlow = MutableStateFlow("")

    init {
        viewModelScope.launch {
            val resolved = withContext(Dispatchers.IO) {
                    // Сначала спрашиваем сохранённый идентификатор, и только
                    // если его нет - ядро. Раньше список чатов ЖДАЛ ответа
                    // ядра: пока движок поднимается (а он ждёт сеть), главный
                    // экран показывал пустоту с крутилкой. Идентификатор не
                    // меняется, он лежит в настройках с первого запуска -
                    // читать его с диска мгновенно и сети не требует.
                    val saved = appContext
                        .getSharedPreferences("p2p_prefs", android.content.Context.MODE_PRIVATE)
                        .getString("node_id", null)
                    saved?.takeIf { it.isNotBlank() }
                        ?: com.vladimir.messenger.data.RustBridge.nodeId().orEmpty()
                }
            myIdFlow.value = resolved
            myNodeId.complete(resolved)
        }
        observeInbox()
        observeNetworkStatus()
        observePeerVip()
        askUnknownPeerRanks()
        refreshRankBadge()
    }

    /**
     * Единый конвейер главного экрана.
     *
     * Раньше список чатов и список групп жили двумя независимыми потоками, и
     * каждый сам себе перекладывал состояние. Любое изменение перестраивало всё
     * заново, а тяжёлая часть - разбор по разделам, поиск и сортировка -
     * выполнялась дважды и в неудачный момент.
     *
     * Теперь источники сведены в один поток. Тяжёлая часть считается на
     * рабочем потоке (`Dispatchers.Default`), главному потоку достаётся только
     * готовый результат. Поиск ждёт паузы в наборе, поэтому набор строки
     * больше не пересобирает список на каждую букву.
     */
    init {
        com.vladimir.messenger.data.folder.ChatFolderStore.load(appContext)
    }

    private fun observeInbox() {
        val queryFlow = searchQuery
            .debounce { if (it.isBlank()) 0L else SEARCH_DEBOUNCE_MS }
            .distinctUntilChanged()

        // Окно и строка поиска вместе решают, ЧТО спросить у базы. При пустом
        // поиске - верхушка списка длиной в окно; при поиске - совпадения по
        // всей таблице, тоже ограниченные окном. Меняется окно или запрос -
        // подписка на базу пересоздаётся, и приходит уже нужный кусок.
        val sourcesFlow = combine(windowSize, queryFlow) { window, query -> window to query }
            .distinctUntilChanged()
            .flatMapLatest { (window, query) ->
                val chats = if (query.isBlank()) {
                    chatRepository.observeChatsWindow(window)
                } else {
                    chatRepository.searchChats(query.trim(), window)
                }
                val groups = if (query.isBlank()) {
                    combine(
                        groupDao.observeGroupsWindow(window),
                        groupDao.observeChannelsWindow(window),
                    ) { g, c -> g + c }
                } else {
                    groupDao.searchGroups(query.trim(), window)
                }
                combine(chats, groups, chatRepository.observeChatCount()) { c, g, total ->
                    Sources(c, g, query, window, total)
                }
            }
            .flowOn(Dispatchers.IO)

        // Непрочитанные — отдельный поток без ограничения окном: вкладка
        // «Не прочитано» должна показывать ВСЕ непрочитанные, а не только
        // верхушку окна. Бейдж тоже считается отсюда.
        val unreadChatsFlow = chatRepository.observeUnreadChats()
        val unreadGroupsFlow = groupDao.observeUnreadGroups()
        val unreadCombined = combine(unreadChatsFlow, unreadGroupsFlow) { uc, ug -> Pair(uc, ug) }
            .flowOn(Dispatchers.IO)

        // Заявки по всем группам: подписка зависит от моего узла, поэтому
        // поток едет от myIdFlow. Пока узел не известен — заявок нет:
        // вкладка «Заявки» появится кадром позже вместе с ролями.
        val joinFlow = myIdFlow
            .flatMapLatest { me ->
                if (me.isBlank()) {
                    flowOf(me to emptyList<com.vladimir.messenger.data.local.dao.PendingJoinRow>())
                } else {
                    groupDao.observePendingJoinRequestsAcrossGroups(me).map { me to it }
                }
            }
            .flowOn(Dispatchers.IO)

        viewModelScope.launch {
            combine(
                sourcesFlow,
                unreadCombined,
                section,
                com.vladimir.messenger.data.folder.ChatFolderStore.folders,
                joinFlow,
            ) { src, unreadPair, current, folders, join ->
                val groups = toInboxGroups(src.groups)
                val unreadGroups = toInboxGroups(unreadPair.second)
                Snapshot(
                    chats = src.chats,
                    groups = groups,
                    query = src.query,
                    section = current,
                    window = src.window,
                    totalChats = src.total,
                    unreadChats = unreadPair.first,
                    unreadGroups = unreadGroups,
                    folders = folders,
                    me = join.first,
                    joinRows = join.second,
                )
            }
                // Сборка разделов, поиск и сортировка - на рабочем потоке.
                // Главный поток получает готовые списки и только рисует их.
                .map { snap ->
                    // Зависшие «Черновик: …» после уже отправленного текста снимаем
                    // на рабочем потоке: в списке видны и черновик, и последняя строка.
                    com.vladimir.messenger.data.draft.DraftHealer.heal(snap.chats, snap.groups.map {
                        com.vladimir.messenger.data.draft.DraftLine(
                            com.vladimir.messenger.data.draft.DraftStore.groupKey(it.id), it.preview, it.timeMs,
                        )
                    })
                    buildState(snap)
                }
                .flowOn(Dispatchers.Default)
                .collect { built ->
                    _uiState.update { state ->
                        state.copy(
                            chats = built.chats,
                            filteredChats = built.filtered,
                            groups = built.groups,
                            sections = built.sections,
                            section = built.section,
                            // searchQuery НЕ трогаем: поле ввода принадлежит
                            // набору текста. Пересчёт отстаёт от набора на паузу,
                            // и запись отставшего значения возвращала бы курсор
                            // к уже стёртым буквам.
                            items = built.items,
                            itemsBySection = built.itemsBySection,
                            folders = built.folders,
                            itemsByFolder = built.itemsByFolder,
                            folderUnread = built.folderUnread,
                            loadedWindow = built.window,
                            canLoadMore = built.canLoadMore,
                            unreadCount = built.unreadCount,
                            joinRequests = built.joinRequests,
                            pendingJoinCount = built.pendingJoinCount,
                            isLoading = false,
                            error = null,
                        )
                    }
                }
        }
    }

    /** Сырые источники одного пересчёта. */
    private data class Snapshot(
        val chats: List<Chat>,
        val groups: List<InboxGroup>,
        val query: String,
        val section: InboxSection,
        val window: Int,
        val totalChats: Int,
        val unreadChats: List<Chat>,
        val unreadGroups: List<InboxGroup>,
        val folders: List<com.vladimir.messenger.data.folder.ChatFolder> = emptyList(),
        val me: String = "",
        val joinRows: List<com.vladimir.messenger.data.local.dao.PendingJoinRow> = emptyList(),
    )

    /** То, что пришло из базы за один заход. */
    private data class Sources(
        val chats: List<Chat>,
        val groups: List<com.vladimir.messenger.data.local.entity.GroupEntity>,
        val query: String,
        val window: Int,
        val total: Int,
    )

    /** Готовый результат пересчёта - всё, что нужно экрану. */
    private data class Built(
        val chats: List<Chat>,
        val filtered: List<Chat>,
        val groups: List<InboxGroup>,
        val sections: List<InboxSection>,
        val section: InboxSection,
        val query: String,
        val items: List<InboxItem>,
        val itemsBySection: Map<InboxSection, List<InboxItem>>,
        val folders: List<com.vladimir.messenger.data.folder.ChatFolder> = emptyList(),
        val itemsByFolder: Map<String, List<InboxItem>> = emptyMap(),
        val folderUnread: Map<String, Int> = emptyMap(),
        val window: Int,
        val canLoadMore: Boolean,
        val unreadCount: Int,
        val joinRequests: List<InboxJoinRequest>,
        val pendingJoinCount: Int,
    )

    /** Роли считаем один раз на пересчёт, а не на каждую строку списка. */
    private suspend fun toInboxGroups(entities: List<com.vladimir.messenger.data.local.entity.GroupEntity>): List<InboxGroup> {
        val me = myIdFlow.value
        val roles = if (me.isBlank()) {
            emptyMap()
        } else {
            withContext(Dispatchers.IO) {
                groupDao.getMyMemberships(me).associate { it.groupId to it.role }
            }
        }
        return entities.filter { !it.isLeft }.map { g ->
            InboxGroup(
                id = g.id,
                title = g.title,
                preview = appContext.localizedChatPreview(g.lastMessagePreview),
                timeMs = g.lastMessageAtMs,
                unreadCount = g.unreadCount,
                memberCount = g.memberCount,
                isPublic = g.isPublic,
                myRole = if (g.ownerId == me) GroupRole.OWNER else roles[g.id] ?: GroupRole.MEMBER,
                isChannel = g.isChannel,
                isPinned = g.pinnedAtMs != null,
                pinnedAtMs = g.pinnedAtMs,
                isArchived = g.archived,
                mutedUntilMs = g.mutedUntilMs,
            )
        }
    }

    private fun com.vladimir.messenger.data.local.entity.ChatEntity.toDomain() = Chat(
        id = id,
        contactId = contactId,
        contactName = contactName,
        lastMessage = appContext.localizedChatPreview(lastMessage),
        lastMessageTime = lastMessageTime,
        unreadCount = unreadCount,
        isContactOnline = isContactOnline,
        isPinned = pinnedAtMs != null,
        pinnedAtMs = pinnedAtMs,
        isArchived = archived,
        mutedUntilMs = mutedUntilMs,
    )

    /**
     * Один проход по данным вместо прохода на каждый раздел.
     *
     * Личные чаты и группы фильтруются поиском ровно один раз, затем
     * раскладываются по разделам. Сортировка тоже одна: общий список уже
     * упорядочен, разделы наследуют порядок.
     */
    private fun buildState(snap: Snapshot): Built {
        val query = snap.query.trim()
        val unreadCount = snap.unreadChats.size + snap.unreadGroups.size
        // Заявки, которые я вправе решить: вкладка и бейдж — по полному
        // числу, список — отфильтрованный поиском, как «Не прочитано».
        val joinAll = decidableJoinRequests(snap.joinRows, snap.me)
        val joinRequests = if (query.isBlank()) {
            joinAll
        } else {
            joinAll.filter {
                it.groupTitle.contains(query, ignoreCase = true) ||
                    it.displayName.contains(query, ignoreCase = true) ||
                    it.note.contains(query, ignoreCase = true)
            }
        }
        val sections = sectionsFor(snap.chats, snap.groups, unreadCount, joinAll.size)
        // Во время поиска показываем «Все»: человек ищет собеседника, а не
        // раздел, и находка в группах не должна прятаться только потому, что
        // открыта вкладка «Чаты».
        val section = when {
            query.isNotBlank() -> InboxSection.All
            snap.section in sections -> snap.section
            else -> InboxSection.All
        }
        // р249: архив из общих разделов убран - он живёт в своей вкладке.
        // Поиск при этом ищет и там: иначе убранный чат нельзя было бы найти.
        val showArchived = query.isNotBlank()
        val filteredChats = filterChats(snap.chats, query)
            .filter { showArchived || !it.isArchived }
        val filteredGroups = snap.groups.filter { row ->
            (query.isBlank() ||
                row.title.contains(query, ignoreCase = true) ||
                row.preview?.contains(query, ignoreCase = true) == true) &&
                (showArchived || !row.isArchived)
        }
        val archivedChats = filterChats(snap.chats, query).filter { it.isArchived }
        val archivedGroups = snap.groups.filter { row ->
            row.isArchived &&
                (query.isBlank() ||
                    row.title.contains(query, ignoreCase = true) ||
                    row.preview?.contains(query, ignoreCase = true) == true)
        }

        val personal = filteredChats
            .map { InboxItem.Personal(it, it.lastMessageTime ?: 0L) }
            .sortedWith { left, right -> compareInboxItems(left, right) }
        val groupItems = filteredGroups
            .map { InboxItem.Group(it, it.timeMs ?: 0L) }
            .sortedWith { left, right -> compareInboxItems(left, right) }

        val manages = { row: InboxGroup ->
            row.myRole == GroupRole.OWNER || row.myRole == GroupRole.ADMIN
        }
        val plainGroups = groupItems.filter { !it.group.isChannel }
        val channels = groupItems.filter { it.group.isChannel }

        // «Не прочитано» — отдельный список из ПОЛНЫХ непрочитанных (вне окна),
        // отфильтрованных поиском так же как остальные.
        val filteredUnreadChats = filterChats(snap.unreadChats, query)
        val filteredUnreadGroups = snap.unreadGroups.filter { row ->
            query.isBlank() ||
                row.title.contains(query, ignoreCase = true) ||
                row.preview?.contains(query, ignoreCase = true) == true
        }
        val unreadPersonal = filteredUnreadChats
            .map { InboxItem.Personal(it, it.lastMessageTime ?: 0L) }
            .sortedWith { left, right -> compareInboxItems(left, right) }
        val unreadGroupsRaw = filteredUnreadGroups
            .map { InboxItem.Group(it, it.timeMs ?: 0L) }
            .sortedWith { left, right -> compareInboxItems(left, right) }
        val unreadMerged = mergeInboxItems(unreadPersonal, unreadGroupsRaw)

        // р249: архив - те же строки, что и в обычных разделах, только
        // отфильтрованные по флагу: отдельного хранилища у него нет.
        val archivedPersonal = archivedChats
            .map { InboxItem.Personal(it, it.lastMessageTime ?: 0L) }
            .sortedWith { left, right -> compareInboxItems(left, right) }
        val archivedGroupItems = archivedGroups
            .map { InboxItem.Group(it, it.timeMs ?: 0L) }
            .sortedWith { left, right -> compareInboxItems(left, right) }

        val bySection = mutableMapOf<InboxSection, List<InboxItem>>()
        for (target in sections) {
            bySection[target] = when (target) {
                InboxSection.All -> mergeInboxItems(personal, groupItems)
                InboxSection.Unread -> unreadMerged
                // Страница «Заявки» рисует не строки чатов, а список заявок.
                InboxSection.JoinRequests -> emptyList()
                InboxSection.Chats -> personal
                InboxSection.Groups -> plainGroups
                InboxSection.Channels -> channels
                InboxSection.AdminGroups -> plainGroups.filter { manages(it.group) }
                InboxSection.AdminChannels -> channels.filter { manages(it.group) }
                InboxSection.Archive -> mergeInboxItems(archivedPersonal, archivedGroupItems)
            }
        }

        // Досыпать есть что, если база вернула полное окно (значит за ним
        // что-то осталось) или всего чатов больше, чем в окне.
        val canLoadMore = snap.chats.size >= snap.window ||
            snap.groups.size >= snap.window ||
            snap.totalChats > snap.chats.size

        // Папки считаются из «Все»: ручные — по ключам строк, автоматические
        // («Новые», «Личные») — по признаку строки. Архив сюда не попадает:
        // его нет и в общем списке, из которого всё берётся.
        val allItems = bySection[InboxSection.All].orEmpty()
        fun unreadOf(item: InboxItem): Int = when (item) {
            is InboxItem.Personal -> item.chat.unreadCount
            is InboxItem.Group -> item.group.unreadCount
        }
        val itemsByFolder = snap.folders.associate { folder ->
            val matched = allItems.filter { item ->
                when (folder.rule) {
                    com.vladimir.messenger.data.folder.ChatFolder.Rule.CUSTOM ->
                        stableInboxKey(item) in folder.chatKeys
                    com.vladimir.messenger.data.folder.ChatFolder.Rule.UNREAD ->
                        unreadOf(item) > 0
                    com.vladimir.messenger.data.folder.ChatFolder.Rule.PERSONAL ->
                        item is InboxItem.Personal
                }
            }
            folder.id to matched
        }
        val folderUnread = snap.folders.associate { folder ->
            folder.id to (itemsByFolder[folder.id].orEmpty().count { unreadOf(it) > 0 })
        }

        return Built(
            chats = snap.chats,
            filtered = filteredChats,
            groups = snap.groups,
            sections = sections,
            section = section,
            query = snap.query,
            items = bySection[section].orEmpty(),
            itemsBySection = bySection,
            folders = snap.folders,
            itemsByFolder = itemsByFolder,
            folderUnread = folderUnread,
            window = snap.window,
            canLoadMore = canLoadMore,
            unreadCount = unreadCount,
            joinRequests = joinRequests,
            pendingJoinCount = joinAll.size,
        )
    }

    // Порядок и слияние строк вынесены в InboxOrdering.kt рядом.

    /** Админские разделы - только тому, у кого есть своя группа или канал. */
    private fun sectionsFor(
        chats: List<Chat>,
        groups: List<InboxGroup>,
        unreadCount: Int,
        pendingJoinCount: Int = 0,
    ): List<InboxSection> {
        val sections = mutableListOf(InboxSection.All)
        if (unreadCount > 0) sections += InboxSection.Unread
        // «Заявки» — рядом с «Не прочитано»: обе вкладки про то, что ждёт
        // моего решения. Появляется только когда есть что решать.
        if (pendingJoinCount > 0) sections += InboxSection.JoinRequests
        sections += listOf(
            InboxSection.Chats,
            InboxSection.Groups,
            InboxSection.Channels,
        )
        val manages = { row: InboxGroup ->
            row.myRole == GroupRole.OWNER || row.myRole == GroupRole.ADMIN
        }
        if (groups.any { !it.isChannel && manages(it) }) sections += InboxSection.AdminGroups
        // Раздел появляется только у того, кто канал создал или ведёт:
        // пустым он показываться не должен.
        if (groups.any { it.isChannel && manages(it) }) sections += InboxSection.AdminChannels
        // р249: «Архив» виден только когда в нём что-то есть - так же, как
        // «Не прочитано». Пустая вкладка только занимала бы место в полосе.
        if (chats.any { it.isArchived } || groups.any { it.isArchived }) {
            sections += InboxSection.Archive
        }
        return sections
    }

    /** Пустая ручная папка по «+» в конце полоски вкладок (задача 58). */
    fun createFolder(name: String) = com.vladimir.messenger.data.folder.ChatFolderStore.createEmpty(appContext, name)

    /** Переключение раздела полоской под рангом. */
    fun onSectionSelected(target: InboxSection) {
        // Списки всех разделов уже готовы, поэтому переключение мгновенное:
        // берём посчитанное, ничего не пересобирая.
        section.value = target
        _uiState.update { state ->
            state.copy(
                section = target,
                items = state.itemsBySection[target].orEmpty(),
            )
        }
    }

    /**
     * Одобрить или отклонить заявку из вкладки «Заявки».
     *
     * Тот же вызов, что у экранов группы: решение пишется в базу и
     * рассылается просителю, строка из вкладки уходит сама следующим
     * кадром состояния (а с ней — и бейдж).
     */
    fun decideJoinRequest(groupId: String, nodeId: String, approve: Boolean, stamp: Long) {
        viewModelScope.launch {
            groupRepository.decideJoinRequest(groupId, nodeId, approve, stamp)
                .onFailure { e -> Log.w(TAG, "join decision failed: ${e.message}") }
        }
    }

    /**
     * Список конкретного раздела для страницы листалки.
     *
     * Ничего не считает - отдаёт готовое, посчитанное в фоне.
     */
    fun itemsOf(state: ChatListUiState, target: InboxSection): List<InboxItem> =
        state.itemsBySection[target].orEmpty()

    /**
     * Знак VIP у имён собеседников. Подписка на поток узлов-элиты: экран сам не
     * опрашивает базу — таблица `peer_ranks` сообщает об изменении, как только
     * придёт конверт APURANK1.
     */
    /**
     * Спросить ранг у собеседников, о которых ещё ничего не известно.
     *
     * Знак VIP раньше ждал двух событий: «абонент появился в сети» (в этот
     * момент служба просит ранг) или недельной рассылки его телефона. Если
     * телефон открыли, когда собеседник уже был в сети, запрос не уходил
     * вообще, и знак не появлялся днями. Теперь запрос идёт с главного экрана
     * по видимым личным чатам - в пределах бюджета, с отметкой на каждого
     * собеседника (её же держит PeerRankBroadcaster: не чаще раза в сутки,
     * а если пакет лёг в офлайн-очередь ядра - повтор через 10 минут).
     */
    private fun askUnknownPeerRanks() {
        viewModelScope.launch {
            val asked = HashSet<String>()
            uiState
                .map { state ->
                    state.itemsBySection.values.asSequence()
                        .flatten()
                        .filterIsInstance<InboxItem.Personal>()
                        .mapNotNull { com.vladimir.messenger.data.rank.RankWire.canonicalNodeId(it.chat.contactId) }
                        .distinct()
                        .toList()
                }
                .distinctUntilChanged()
                .collect { nodes ->
                    var budget = MAX_RANK_ASKS_PER_PASS
                    for (node in nodes) {
                        if (budget <= 0) break
                        if (node in asked) continue
                        val known = withContext(Dispatchers.IO) { peerRankStore.qualifiedFor(node) }
                        if (com.vladimir.messenger.data.rank.PeerRankStore.isVipRank(known)) continue
                        budget--
                        val started = runCatching { peerRankBroadcaster.requestRank(node) }
                            .getOrDefault(false)
                        // Отметку ставим только когда запрос действительно начат:
                        // раннее «ядро не готово» не должно съедать попытку.
                        if (started) asked += node
                    }
                }
        }
    }

    private fun observePeerVip() {
        viewModelScope.launch {
            peerRankStore.vipNodeIds.collect { ids ->
                _uiState.update { state -> state.copy(vipPeerIds = ids) }
            }
        }
    }

    /** Видный бейдж ранга на главном экране: имя ранга + число квалифицированных друзей. */
    private fun refreshRankBadge() {
        // Ранг лежит в SharedPreferences: первое чтение открывает файл с диска,
        // а это блокирующая работа. На главном потоке она задерживает первую
        // отрисовку списка, поэтому уводим её в фон.
        //
        // Подписка вместо разового чтения: промокод поднимает ранг, пока экран
        // уже открыт, и раньше на главной так и висел прежний ранг до
        // перезапуска приложения.
        viewModelScope.launch {
            com.vladimir.messenger.data.referral.ReferralRankStore.changes.collect {
                val rank = withContext(Dispatchers.IO) {
                    val qualified = com.vladimir.messenger.data.referral.ReferralRankStore
                        .qualifiedDirectCount(appContext)
                    com.vladimir.messenger.data.file.FileTransferRankPolicy
                        .entitlement(qualified)
                }
                _uiState.update { state ->
                    // Только название: медаль рисует отдельный значок
                    // RankMedal - объёмный и анимированный, эмодзи такого не
                    // умеет и выглядит по-разному на разных прошивках.
                    // Флаг VIP едет рядом с названием: он решает, какая медаль
                    // (обычная или элитная) и есть ли знак VIP у имени.
                    state.copy(rankBadge = rank.rankName, rankVip = rank.isVip)
                }
                // Ранг мог дойти до VIP: собеседники должны увидеть знак у
                // имени, не дожидаясь следующей недели. Рассылка сама решает,
                // нужна ли она (внутри — отметка о последней отправке).
                runCatching { peerRankBroadcaster.broadcastIfNeeded() }
            }
        }
    }

    private fun observeNetworkStatus() {
        viewModelScope.launch {
            observeNetworkStatusUseCase()
                .collect { status ->
                    _uiState.update { it.copy(networkStatus = status) }
                }
        }
    }

    fun onSearchQueryChanged(query: String) {
        // Поле ввода откликается сразу, а пересчёт списка ждёт паузы в наборе.
        _uiState.update { it.copy(searchQuery = query) }
        searchQuery.value = query
    }

    /** Pins a personal chat by stable contact id (chat row ids differ per device). */
    fun togglePersonalPin(chat: Chat) {
        setConversationPinned(InboxPinKind.PERSONAL, chat.contactId, !chat.isPinned)
    }

    /** Groups and channels share the same ten-slot home-inbox limit. */
    fun toggleGroupPin(group: InboxGroup) {
        setConversationPinned(InboxPinKind.GROUP, group.id, !group.isPinned)
    }

    private fun setConversationPinned(kind: InboxPinKind, itemId: String, pinned: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val atMs = if (pinned) System.currentTimeMillis() else 0L
            val result = when (kind) {
                InboxPinKind.PERSONAL -> inboxPinDao.setPersonalPinned(itemId, pinned, atMs)
                InboxPinKind.GROUP -> inboxPinDao.setGroupPinned(itemId, pinned, atMs)
            }
            when (result) {
                InboxPinMutation.UPDATED ->
                    MirrorHub.publishInboxPin(kind.wireValue, itemId, pinned, atMs)
                InboxPinMutation.LIMIT_REACHED -> withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        appContext,
                        com.vladimir.messenger.data.local.InboxPinPolicy.LIMIT_REACHED_MESSAGE,
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
                InboxPinMutation.NOT_FOUND -> withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        appContext,
                        appContext.getString(R.string.clv_chat_unavailable),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
                InboxPinMutation.UNCHANGED -> Unit
            }
        }
    }

    // ── Действия меню «⋮» в пузырях ───────────────────────────────────────

    /** Удалить личный чат вместе с историей (только на этом телефоне). */
    fun deleteChat(chatId: String) {
        viewModelScope.launch(Dispatchers.IO) { chatRepository.deleteChat(chatId) }
    }

    /** Очистить переписку, сам чат остаётся. */
    fun clearChatHistory(chatId: String, both: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) { clearChatAction(appContext, chatRepository, chatClear, chatId, both) }
    }

    // ── р249: архив и «без звука» ──────────────────────────────────────────

    /** Убрать личный чат в архив или вернуть его в общий список. */
    fun setChatArchived(chatId: String, archived: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { chatRepository.setChatArchived(chatId, archived) }
                .onFailure { Log.w(TAG, "архив чата не переключился: ${it.message}") }
        }
    }

    /** Поставить или снять временную паузу уведомлений личного чата. */
    fun setChatMutedUntil(chatId: String, untilMs: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { chatRepository.setChatMutedUntil(chatId, untilMs) }
                .onFailure { Log.w(TAG, "пауза уведомлений чата не изменилась: ${it.message}") }
        }
    }

    /** Совместимость со старым переключателем: true означает «навсегда». */
    fun setChatMuted(chatId: String, muted: Boolean) {
        setChatMutedUntil(
            chatId,
            if (muted) com.vladimir.messenger.data.repository.ChatRepository.MUTED_FOREVER_MS else 0L,
        )
    }

    /** Убрать группу или канал в архив или вернуть. */
    fun setGroupArchived(groupId: String, archived: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { groupRepository.setGroupArchived(groupId, archived) }
                .onFailure { Log.w(TAG, "архив группы не переключился: ${it.message}") }
        }
    }

    /** Поставить или снять временную паузу уведомлений группы или канала. */
    fun setGroupMutedUntil(groupId: String, untilMs: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { groupRepository.setGroupMutedUntil(groupId, untilMs) }
                .onFailure { Log.w(TAG, "пауза уведомлений группы не изменилась: ${it.message}") }
        }
    }

    /** Совместимость со старым переключателем: true означает «навсегда». */
    fun setGroupMuted(groupId: String, muted: Boolean) {
        setGroupMutedUntil(
            groupId,
            if (muted) com.vladimir.messenger.data.repository.ChatRepository.MUTED_FOREVER_MS else 0L,
        )
    }

    /** Переключить прочитанность личного чата из меню списка. */
    fun toggleChatReadState(chatId: String) {
        viewModelScope.launch(Dispatchers.IO) { chatRepository.toggleReadState(chatId) }
    }

    /** Сбросить счётчик непрочитанных группы или канала. */
    fun markGroupRead(groupId: String) {
        viewModelScope.launch(Dispatchers.IO) { groupRepository.markGroupRead(groupId) }
    }

    /** Выйти из группы или канала (не владельцу). */
    fun leaveGroup(groupId: String) {
        viewModelScope.launch(Dispatchers.IO) { groupRepository.leaveGroup(groupId) }
    }

    /**
     * Позвать в группу: готовим ссылку и отдаём её системному «Поделиться».
     *
     * Одна ссылка работает в обе стороны. У кого APU уже стоит - откроет её и
     * сразу попадёт в группу. У кого нет - увидит в том же сообщении, откуда
     * скачать приложение, поставит и войдёт по той же ссылке. Поэтому
     * отдельного пункта «для своих» и «для чужих» не нужно.
     */
    /**
     * QR для личной встречи: ссылка со входом БЕЗ одобрения.
     * Люди стоят рядом и видят друг друга, подтверждать нечего.
     */
    fun prepareQrGroupInvite(groupId: String, onReady: (title: String, link: String) -> Unit) {
        viewModelScope.launch {
            val prepared = withContext(Dispatchers.IO) {
                runCatching { groupRepository.qrInviteLinkFor(groupId) }.getOrNull()
            }
            if (prepared != null) onReady(prepared.first, prepared.second)
        }
    }

    fun shareGroupInvite(groupId: String, onReady: (title: String, link: String) -> Unit) {
        viewModelScope.launch {
            // Короткая веб-ссылка без идентификаторов группы и владельца;
            // тип входа (по заявке для частной) решает репозиторий.
            val prepared = withContext(Dispatchers.IO) {
                runCatching { groupRepository.inviteLinkFor(groupId) }.getOrNull()
            }
            if (prepared != null) onReady(prepared.first, prepared.second)
        }
    }

    /**
     * Раунд 159: nodeId участников группы - уже состоящие в «Кому
     * отправить» показываются серыми с пометкой и не выбираются.
     */
    fun groupMemberIdsOnce(groupId: String, onLoaded: (Set<String>) -> Unit) {
        viewModelScope.launch {
            val ids = withContext(Dispatchers.IO) {
                runCatching { groupDao.getMembers(groupId).map { it.nodeId } }
                    .getOrDefault(emptyList())
            }
            onLoaded(ids.toSet())
        }
    }

    /** Раунд 158: личные чаты для выбора адресатов приглашения. */
    fun personalChatsOnce(onLoaded: (List<com.vladimir.messenger.domain.model.Chat>) -> Unit) {
        viewModelScope.launch {
            val chats = withContext(Dispatchers.IO) {
                runCatching { chatRepository.getAllChats() }.getOrDefault(emptyList())
            }
            onLoaded(chats.sortedBy { it.contactName.lowercase() })
        }
    }

    /**
     * Раунд 158: разослать приглашение выбранным адресатам в ЛИЧНЫЕ чаты
     * (владелец: «отправить ссылку в APU»). Ограничение выбора - 100
     * человек (владелец: «ограждение выбрать абонентов сделай 100»).
     */
    /** Раунд 175: адресная книга для «Поделиться контактом» из списка чатов. */
    val contacts: kotlinx.coroutines.flow.Flow<List<com.vladimir.messenger.domain.model.Contact>> =
        contactRepository.observeContacts()

    /** Отправить карточку контакта нескольким абонентам и показать один общий итог. */
    fun sendContactCards(
        recipients: List<com.vladimir.messenger.domain.model.Contact>,
        sharedNodeId: String,
        sharedName: String,
    ) {
        if (recipients.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val result = com.vladimir.messenger.util.ContactCardSender.sendToMany(
                chatRepository = chatRepository,
                recipients = recipients.map {
                    com.vladimir.messenger.util.ContactCardRecipient(it.id, it.displayName)
                },
                sharedNodeId = sharedNodeId,
                sharedName = sharedName,
                sharedUsername = "",
            )
            // Toast только с главного потока; один итог вместо серии уведомлений.
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                val message = if (result.failed == 0) {
                    appContext.getString(R.string.sent_count, result.sent)
                } else {
                    appContext.getString(R.string.sent_failed, result.sent, result.failed)
                }
                android.widget.Toast.makeText(appContext, message, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun sendGroupInviteToChats(
        groupId: String,
        what: String,
        chatIds: List<String>,
        onDone: (sent: Int, failed: Int) -> Unit,
    ) {
        viewModelScope.launch {
            val prepared = withContext(Dispatchers.IO) {
                runCatching { groupRepository.inviteLinkFor(groupId) }.getOrNull()
            }
            if (prepared == null) {
                onDone(0, chatIds.size)
                return@launch
            }
            val (title, link) = prepared
            var sent = 0
            var failed = 0
            for (chatId in chatIds.take(MAX_INVITE_RECIPIENTS)) {
                val chat = withContext(Dispatchers.IO) {
                    runCatching { chatRepository.getChatById(chatId) }.getOrNull()
                }
                if (chat == null) {
                    failed++
                    continue
                }
                // Раунд 189: приглашение КАРТОЧКОЙ - заголовок, описание,
                // ссылка; получатель увидит пузырь «Вступить»/«Подписаться».
                val group = runCatching { groupDao.getGroupById(groupId) }.getOrNull()
                val body = if (group != null) {
                    com.vladimir.messenger.util.GroupInviteCardSender.build(
                        isChannel = group.isChannel,
                        title = title,
                        about = group.about,
                        link = link,
                        isPublic = group.isPublic,
                        needsApproval = !group.isPublic,
                    )
                } else {
                    appContext.getString(R.string.vm_invite_share, what, title, link)
                }
                val result = chatRepository.sendMessage(chatId, chat.contactId, body)
                if (result.isSuccess) sent++ else failed++
            }
            onDone(sent, failed)
        }
    }

    /** Удалить свою группу или канал у всех участников (только владельцу). */
    fun deleteGroup(groupId: String) {
        viewModelScope.launch(Dispatchers.IO) { groupRepository.deleteGroup(groupId) }
    }

    private fun filterChats(chats: List<Chat>, query: String): List<Chat> {
        if (query.isBlank()) return chats
        return chats.filter {
            it.contactName.contains(query, ignoreCase = true) ||
            it.lastMessage?.contains(query, ignoreCase = true) == true
        }
    }

    /**
     * Прокрутка подошла к концу загруженного - досыпаем следующую страницу.
     *
     * Вызывается из списка. Повторные вызовы безопасны: окно растёт только
     * если есть что грузить, а сама дозагрузка идёт запросом к базе, не
     * трогая уже показанные строки.
     */
    fun loadMore() {
        if (!_uiState.value.canLoadMore) return
        val current = windowSize.value
        if (current >= MAX_WINDOW) return
        windowSize.value = (current + PAGE_SIZE).coerceAtMost(MAX_WINDOW)
    }

    companion object {
        private const val TAG = "ChatList"

        /** Раунд 158: максимум адресатов за одну рассылку приглашения. */
        const val MAX_INVITE_RECIPIENTS = com.vladimir.messenger.util.GroupInviteCardSender.MAX_RECIPIENTS

        /** Пауза в наборе, после которой пересчитывается поиск. */
        private const val SEARCH_DEBOUNCE_MS = 200L

        /**
         * Страница загрузки. Экран показывает около десятка строк, поэтому
         * полсотни хватает и на первый экран, и на запас под быструю прокрутку.
         */
        const val PAGE_SIZE = 50

        /**
         * Сколько запросов ранга уходит за один проход по списку чатов.
         * Ограничение нужно, чтобы открытие главного экрана не превращалось в
         * веер пакетов на сотню собеседников: остальные дойдут на следующих
         * изменениях списка.
         */
        private const val MAX_RANK_ASKS_PER_PASS = 8

        /**
         * Предел окна. Даже при десятках тысяч чатов в памяти не окажется
         * больше этого числа строк: дальше прокрутка идёт по уже загруженному,
         * а глубже человек ищет поиском, который спрашивает всю таблицу.
         */
        const val MAX_WINDOW = 3000
    }

    /**
     * Публикация своей истории открывается с «Круга друзей» (3 подтверждённых
     * приглашения); просмотр чужих остаётся бесплатным. Правило и текст отказа
     * живут в data/rank — здесь только состояние экрана.
     */
    fun canPublishStory(): Boolean = StoryRankGate.canPublish(appContext)

    /** Тап по «добавить историю» без права: объясняем в общей плашке ошибок. */
    fun onStoryLocked() {
        _uiState.update { it.copy(error = StoryRankGate.lockedNotice(appContext)) }
    }

    fun acknowledgeError(expected: String) {
        _uiState.update { if (it.error == expected) it.copy(error = null) else it }
    }

    internal fun publishVideoStory(exported: com.vladimir.messenger.data.story.StoryVideoExporter.Exported) {
        if (!canPublishStory()) {
            onStoryLocked()
            exported.delete()
            return
        }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val me = com.vladimir.messenger.data.RustBridge.nodeId().orEmpty()
                    check(me.isNotBlank()) { appContext.getString(R.string.vm_wait_connection) }
                    val id = java.util.UUID.randomUUID().toString()
                    val cover = com.vladimir.messenger.data.story.StoryPhoto.prepare(appContext, android.net.Uri.fromFile(exported.cover))
                    com.vladimir.messenger.data.story.StoryVideoStorage.install(appContext, me, id, exported.file, exported.media)
                    val story = com.vladimir.messenger.data.story.StoryStore.publish(me, exported.draft.caption, 0,
                        cover, video = exported.media, id = id, videoCircle = exported.draft.circle)
                    check(chatRepository.enqueueStory(story)) {
                        appContext.getString(R.string.vm_video_queued_no_recipients)
                    }
                    chatRepository.pumpStoryOutbox()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) {
                _uiState.update { it.copy(error = failure.message ?: appContext.getString(R.string.vm_video_publish_failed)) }
            }
        }.invokeOnCompletion { exported.delete() }
    }

    /** Своя история: сохранить и разослать контактам личных чатов. */
    fun publishStory(text: String, bg: Int, photoB64: String? = null, photoCircle: Boolean = false) {
        if (text.isBlank() && photoB64 == null) return
        if (!canPublishStory()) {
            onStoryLocked()
            return
        }
        viewModelScope.launch {
            val me = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.vladimir.messenger.data.RustBridge.nodeId().orEmpty()
            }
            if (me.isBlank()) {
                _uiState.update { it.copy(error = appContext.getString(R.string.vm_core_not_ready)) }
                return@launch
            }
            val story = com.vladimir.messenger.data.story.StoryStore.publish(me, text.take(200), bg, photoB64, photoCircle)
            if (!chatRepository.enqueueStory(story)) {
                _uiState.update { it.copy(error = appContext.getString(R.string.vm_story_saved_no_recipients)) }
            } else {
                chatRepository.pumpStoryOutbox()
            }
        }
    }

    /**
     * Значок на истории: поставить или снять.
     *
     * Действие сначала ложится локально (человек видит свой значок сразу), затем
     * досылается: автору истории - если история чужая, зрителям - если своя.
     * null значит «ядро не готово»: отклик не принят, показываем почему.
     */
    fun reactToStory(story: com.vladimir.messenger.data.story.StoryStore.Story, emoji: String) {
        viewModelScope.launch {
            val added = storyFeedback.react(story, emoji)
            if (added == null) {
                _uiState.update { it.copy(error = appContext.getString(R.string.story_feedback_core_not_ready)) }
            }
        }
    }

    /** Комментарий к истории: виден всем, кто её откроет. */
    fun commentOnStory(story: com.vladimir.messenger.data.story.StoryStore.Story, body: String) {
        viewModelScope.launch {
            if (!storyFeedback.comment(story, body)) {
                _uiState.update { it.copy(error = appContext.getString(R.string.story_feedback_core_not_ready)) }
            }
        }
    }

    /**
     * История показана: спросить у автора сводку откликов, если у нас её нет
     * (зритель был офлайн или открыл историю первым). Частоту ограничивает
     * очередь, поэтому листание ленты не засыпает автора просьбами.
     */
    fun onStoryShown(story: com.vladimir.messenger.data.story.StoryStore.Story) {
        viewModelScope.launch { storyFeedback.onStoryOpened(story) }
    }

    /** Досрочно снять свою историю: у друзей она тоже исчезает. */
    fun deleteStory(storyId: String) {
        viewModelScope.launch {
            val story = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.vladimir.messenger.data.story.StoryStore.revokeMine(storyId)
            } ?: return@launch
            com.vladimir.messenger.data.story.StoryOutbox.cancel(story.id)
            if (!chatRepository.enqueueStory(story, revoke = true)) {
                _uiState.update { it.copy(error = appContext.getString(R.string.vm_story_deleted_queue_failed)) }
            } else {
                chatRepository.pumpStoryOutbox()
            }
        }
    }
}
