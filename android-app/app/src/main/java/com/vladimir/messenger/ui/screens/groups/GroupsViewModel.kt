package com.vladimir.messenger.ui.screens.groups

import com.vladimir.messenger.R
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vladimir.messenger.data.group.GroupRepository
import com.vladimir.messenger.data.group.JoinOutcome
import com.vladimir.messenger.data.group.GroupSummary
import com.vladimir.messenger.data.group.joinedMessage
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.repository.ChatRepository
import com.vladimir.messenger.domain.model.Chat
import com.vladimir.messenger.util.GroupInviteCardSender
import com.vladimir.messenger.data.group.requestSentMessage
import com.vladimir.messenger.data.local.entity.DirectoryEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

data class GroupsUiState(
    /** Все сообщества этого телефона: группы, свои каналы и подписки. */
    val groups: List<GroupSummary> = emptyList(),
    val filtered: List<GroupSummary> = emptyList(),
    val isLoading: Boolean = true,
    val searchQuery: String = "",
    val canCreate: Boolean = false,
    /** Текст ошибки создания группы (например, низкий ранг). */
    val createError: String? = null,
    val creating: Boolean = false,
    /** Присоединение по ссылке/QR: идём прямо сейчас. */
    val joining: Boolean = false,
    /** Что сказать владельцу про попытку войти по ссылке. */
    val joinMessage: String? = null,
    /** Группа, в которую удалось войти: экран откроет её чат. */
    val joinedGroupId: String? = null,
    /** Тип сообщества из результата входа, не зависит от задержки потоков Room. */
    val joinedIsChannel: Boolean = false,
    /** Ссылка вела к конкретному посту канала - откроем сразу его. */
    val joinedPostTopicId: String? = null,
    /** Найдено в сети: чужие публичные группы и каналы из роевого каталога. */
    val directoryMatches: List<DirectoryEntity> = emptyList(),
)

@HiltViewModel
class GroupsViewModel @Inject constructor(
    private val groupRepository: GroupRepository,
    private val chatRepository: ChatRepository,
    private val groupDao: GroupDao,
    private val groupInviteInbox: com.vladimir.messenger.data.group.GroupInviteInboxStore,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
) : ViewModel() {

    /** Сколько заявок подано: первое число - в группы, второе - в каналы. Нужно, чтобы показывать раздел только при наличии заявок. */
    val myRequestCounts: StateFlow<Pair<Int, Int>> = groupRepository.observeMyJoinRequests()
        .map { list -> list.count { !it.isChannel } to list.count { it.isChannel } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0 to 0)

    val incomingCommunityInvites: StateFlow<List<com.vladimir.messenger.data.group.GroupInviteInboxStore.Entry>> =
        groupInviteInbox.entries

    private val _uiState = MutableStateFlow(GroupsUiState())
    val uiState: StateFlow<GroupsUiState> = _uiState.asStateFlow()

    /** Последнее состояние сетевого каталога - для матчинга по запросу. */
    private var latestDirectory: List<DirectoryEntity> = emptyList()

    /**
     * Атомарный барьер для кнопок каталога. Одно только чтение StateFlow перед
     * запуском coroutine оставляет окно для двух быстрых тапов подряд.
     */
    private val joinInFlight = AtomicBoolean(false)
    private val profileRefreshRequested = ConcurrentHashMap.newKeySet<String>()

    init {
        // Всё, что читает диск, - только в фоне: `viewModelScope.launch` без
        // диспетчера исполняется на ГЛАВНОМ потоке и подвешивает экран.
        viewModelScope.launch {
            val can = withContext(Dispatchers.IO) { groupRepository.canCreateGroupsNow() }
            _uiState.update { it.copy(canCreate = can) }
        }
        // Возвращаем владельцу его строку участника, если её стёрла авария с
        // перезаписью группы: иначе группа есть в списке, но ничего не даёт.
        viewModelScope.launch(Dispatchers.IO) { groupRepository.repairOwnerMemberships() }
        // Каталог рассылается сам по расписанию (не чаще раза в 6 часов) и
        // сразу при создании публичной группы. Открытие раздела не рассылает
        // каталог контактам; один адресный запрос карточек восстанавливает
        // актуальные названия, если обновление было пропущено офлайн.
        observe()
    }

    private fun observe() {
        viewModelScope.launch {
            // GroupDao.observeGroups() исключает каналы. Ждём оба первых
            // снимка и обновляем список при изменении любого из потоков.
            CommunityList.observe(
                groups = groupRepository.observeGroups(),
                channels = groupRepository.observeChannels(),
            ).collect { communities ->
                val refreshIds = communities.asSequence()
                    .take(24)
                    .map { it.id }
                    .filter { it.isNotBlank() && profileRefreshRequested.add(it) }
                    .toList()
                if (refreshIds.isNotEmpty()) {
                    viewModelScope.launch(Dispatchers.IO) {
                        refreshIds.forEach { id -> runCatching { groupRepository.requestGroupInfo(id) } }
                    }
                }
                _uiState.update { state ->
                    state.copy(
                        groups = communities,
                        filtered = CommunityList.filter(communities, state.searchQuery),
                        directoryMatches = matchDirectory(state.searchQuery, communities),
                        isLoading = false,
                    )
                }
            }
        }
        viewModelScope.launch {
            groupRepository.observeDirectory().collect { dir ->
                latestDirectory = dir
                _uiState.update { state ->
                    state.copy(directoryMatches = matchDirectory(state.searchQuery, state.groups))
                }
            }
        }
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { state ->
            state.copy(
                searchQuery = query,
                filtered = CommunityList.filter(state.groups, query),
                directoryMatches = matchDirectory(query, state.groups),
            )
        }
    }

    /**
     * Ищем в каталоге то, чего ещё нет в своих группах.
     *
     * При ПУСТОМ запросе показываем подсказки: самое свежее из того, что сеть
     * успела рассказать. Раньше пустой поиск не показывал ничего, и человек не
     * догадывался, что в APU вообще есть чужие публичные группы и каналы.
     */
    private fun matchDirectory(query: String, communities: List<GroupSummary>): List<DirectoryEntity> =
        CommunityList.directoryMatches(latestDirectory, communities, query)

    /** Личные чаты — адресаты приглашения в группу или канал внутри APU. */
    fun personalChatsOnce(onLoaded: (List<Chat>) -> Unit) {
        viewModelScope.launch {
            val chats = withContext(Dispatchers.IO) {
                runCatching { chatRepository.getAllChats() }.getOrDefault(emptyList())
            }
            onLoaded(chats.sortedBy { it.contactName.lowercase() })
        }
    }

    /** ID участников нужны, чтобы не предлагать повторное приглашение. */
    fun groupMemberIdsOnce(groupId: String, onLoaded: (Set<String>) -> Unit) {
        viewModelScope.launch {
            val ids = withContext(Dispatchers.IO) {
                runCatching { groupDao.getMembers(groupId).map { it.nodeId } }
                    .getOrDefault(emptyList())
            }
            onLoaded(ids.toSet())
        }
    }

    /**
     * Отправить карточку приглашения выбранным личным чатам. Тип сообщества
     * передаётся в карточку: группа покажет «Вступить», канал — «Подписаться».
     */
    fun sendGroupInviteToChats(
        group: GroupSummary,
        chatIds: List<String>,
        onDone: (sent: Int, failed: Int) -> Unit,
    ) {
        viewModelScope.launch {
            val recipientIds = chatIds.distinct().take(GroupInviteCardSender.MAX_RECIPIENTS)
            val invite = withContext(Dispatchers.IO) {
                runCatching { groupRepository.inviteLinkFor(group.id) }.getOrNull()
            }
            if (invite == null) {
                onDone(0, recipientIds.size)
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
            for (chatId in recipientIds) {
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

    fun createGroup(
        title: String,
        about: String,
        isPublic: Boolean,
        topicsEnabled: Boolean,
        onCreated: (String) -> Unit,
        isChannel: Boolean = false,
    ) {
        _uiState.update { it.copy(creating = true, createError = null) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { groupRepository.createGroup(
                title = title,
                about = about,
                isPublic = isPublic,
                topicsEnabled = topicsEnabled,
                isChannel = isChannel,
            ) }
            result.onSuccess { group ->
                _uiState.update { it.copy(creating = false, createError = null) }
                onCreated(group.id)
            }.onFailure { e ->
                _uiState.update {
                    it.copy(
                        creating = false,
                        createError = e.message
                            ?: if (isChannel) appContext.getString(R.string.groups_create_channel_failed) else appContext.getString(R.string.groups_create_group_failed),
                    )
                }
            }
        }
    }

    /**
     * Пункт меню «Обновить список»: рассылаем свой каталог принудительно и
     * просим контакты прислать свой. Обычно это происходит само раз в шесть
     * часов - здесь владелец делает это руками, когда ждать не хочет.
     */
    fun refreshDirectory() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { groupRepository.publishMyDirectory(force = true) }
        }
    }

    /** Отметить группу прочитанной - пункт меню в её пузыре. */
    fun markGroupRead(groupId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { groupRepository.markGroupRead(groupId) }
        }
    }

    /** Поставить или снять личную паузу уведомлений группы/канала. */
    fun setNotificationsMutedUntil(groupId: String, untilMs: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { groupRepository.setGroupMutedUntil(groupId, untilMs) }
        }
    }

    /**
     * Выйти из группы, а владельцу - удалить её. Решение принимается по роли,
     * поэтому экран не может случайно удалить чужую группу.
     */
    fun leaveOrDelete(group: GroupSummary) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                if (group.myRole == com.vladimir.messenger.data.group.GroupRole.OWNER) {
                    groupRepository.deleteGroup(group.id)
                } else {
                    groupRepository.leaveGroup(group.id)
                }
            }
        }
    }

    /** Ссылка-приглашение в группу: готовим и отдаём экрану для «Поделиться». */
    fun shareInvite(groupId: String, onReady: (title: String, link: String) -> Unit) {
        viewModelScope.launch {
            val prepared = withContext(Dispatchers.IO) {
                runCatching { groupRepository.inviteLinkFor(groupId) }.getOrNull()
            }
            if (prepared != null) onReady(prepared.first, prepared.second)
        }
    }

    /**
     * QR для личной встречи: готовим ссылку со входом без одобрения.
     * Ссылка новая каждый раз - показанный вживую код не должен жить вечно.
     */
    fun prepareQrInvite(groupId: String, onReady: (title: String, link: String) -> Unit) {
        viewModelScope.launch {
            val prepared = withContext(Dispatchers.IO) {
                runCatching { groupRepository.qrInviteLinkFor(groupId) }.getOrNull()
            }
            if (prepared != null) onReady(prepared.first, prepared.second)
        }
    }

    fun dismissCreateError() {
        _uiState.update { it.copy(createError = null) }
    }

    fun acceptCommunityInvite(
        entry: com.vladimir.messenger.data.group.GroupInviteInboxStore.Entry,
        onComplete: (Boolean) -> Unit = {},
    ) {
        joinByLink(entry.link) { completed ->
            if (!completed) onComplete(false)
            else viewModelScope.launch(Dispatchers.IO) {
                groupInviteInbox.mark(entry.id, com.vladimir.messenger.data.group.GroupInviteInboxStore.ACCEPTED)
                withContext(Dispatchers.Main) { onComplete(true) }
            }
        }
    }

    fun declineCommunityInvite(entryId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            groupInviteInbox.mark(entryId, com.vladimir.messenger.data.group.GroupInviteInboxStore.REJECTED)
        }
    }

    /**
     * Вход в группу по ссылке или QR — с любого телефона.
     * Ссылка без одобрения — сразу участник; иначе владельцу уходит заявка.
     */
    fun joinByLink(raw: String, onComplete: ((Boolean) -> Unit)? = null) {
        // The StateFlow check below is useful for rendering, but it is not an
        // atomic click guard: two taps can enter before the launched coroutine
        // publishes joining=true. The CAS closes that small window.
        if (raw.isBlank() || _uiState.value.joining || !joinInFlight.compareAndSet(false, true)) {
            onComplete?.invoke(false)
            return
        }
        viewModelScope.launch {
            try {
                _uiState.update {
                    it.copy(
                        joining = true,
                        joinMessage = null,
                        joinedGroupId = null,
                        joinedIsChannel = false,
                        joinedPostTopicId = null,
                    )
                }
                // Короткая ссылка /s/<код>: сперва узнаём у сервиса полную. Не
                // ответил - говорим прямо, а не «это не ссылка».
                val link = withContext(Dispatchers.IO) {
                    try {
                        groupRepository.expandLink(raw)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
                if (link == null) {
                    _uiState.update {
                        it.copy(
                            joining = false,
                            joinMessage = appContext.getString(R.string.acvm_link_failed),
                        )
                    }
                    onComplete?.invoke(false)
                    return@launch
                }
                // Тема поста едет в самой ссылке: достаём до вступления, чтобы
                // потом открыть нужную запись, а не начало ленты.
                val postTopicId = com.vladimir.messenger.data.group.GroupInviteLinks
                    .parseTarget(link)?.postTopicId
                val outcome = withContext(Dispatchers.IO) { groupRepository.joinByLink(link) }
                when (outcome) {
                    is JoinOutcome.Joined -> {
                        _uiState.update {
                            it.copy(
                                joining = false,
                                joinedGroupId = outcome.groupId,
                                joinedIsChannel = outcome.isChannel,
                                joinedPostTopicId = postTopicId,
                                joinMessage = joinedMessage(outcome),
                            )
                        }
                        onComplete?.invoke(true)
                    }
                    is JoinOutcome.RequestSent -> {
                        _uiState.update {
                            it.copy(
                                joining = false,
                                joinMessage = requestSentMessage(outcome, postTopicId != null),
                            )
                        }
                        onComplete?.invoke(true)
                    }
                    is JoinOutcome.Failed -> {
                        _uiState.update {
                            it.copy(joining = false, joinMessage = appContext.getString(R.string.groups_join_failed, outcome.reason))
                        }
                        onComplete?.invoke(false)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Repository/Room failures are shown in the same APU dialog;
                // they must never escape viewModelScope and kill the process.
                _uiState.update {
                    it.copy(
                        joining = false,
                        joinMessage = appContext.getString(R.string.cd_join_failed2),
                    )
                }
                onComplete?.invoke(false)
            } finally {
                joinInFlight.set(false)
            }
        }
    }

    /** Экран забрал результат входа — убираем, чтобы не показать его дважды. */
    fun consumeJoinResult() {
        _uiState.update {
            it.copy(joinMessage = null, joinedGroupId = null, joinedIsChannel = false, joinedPostTopicId = null)
        }
    }
}
