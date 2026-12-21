package com.vladimir.messenger.ui.screens.groups

import com.vladimir.messenger.R
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vladimir.messenger.data.group.GroupAuthority
import com.vladimir.messenger.data.group.GroupPermissions
import com.vladimir.messenger.data.group.GroupRepository
import com.vladimir.messenger.data.group.GroupRole
import com.vladimir.messenger.data.group.GroupStats
import com.vladimir.messenger.data.group.GroupSummary
import com.vladimir.messenger.data.group.InviteSummary
import com.vladimir.messenger.data.group.JoinRequestSummary
import com.vladimir.messenger.data.group.MemberSummary
import com.vladimir.messenger.data.group.TopicSummary
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import javax.inject.Inject

data class GroupAdminUiState(
    val groupId: String = "",
    val group: GroupSummary? = null,
    val members: List<MemberSummary> = emptyList(),
    /**
     * Узлы-элита: у участника в списке — золотое кольцо вокруг аватарки и знак
     * VIP. Ранг участник сообщил сам конвертом APURANK1 (решение владельца
     * 2026-10-07: «VIP должно быть видно везде, и в группах, и в каналах»).
     */
    val vipNodeIds: Set<String> = emptySet(),
    val searchQuery: String = "",
    val searchResults: List<MemberSummary> = emptyList(),
    val requests: List<JoinRequestSummary> = emptyList(),
    val decidingRequests: Set<String> = emptySet(),
    val invites: List<InviteSummary> = emptyList(),
    val stats: GroupStats? = null,
    val isStatsRefreshing: Boolean = false,
    /** Темы нужны, чтобы в статистике показывать имена тем, а не их идентификаторы. */
    val topics: List<TopicSummary> = emptyList(),
    val memberPermissions: Long = GroupPermissions.Member.DEFAULT,
    val isAdmin: Boolean = false,
    val canViewMembers: Boolean = false,
    val isOwner: Boolean = false,
    /** Менять название и описание: владелец, админ с CHANGE_INFO или участник с таким правом группы. */
    val canChangeInfo: Boolean = false,
    val canChangeVisibility: Boolean = false,
    val canManageTopics: Boolean = false,
    val isEnablingTopics: Boolean = false,
    /** Создавать, отзывать и удалять ссылки-приглашения: только владелец и админы с правом приглашать. */
    val canManageInvites: Boolean = false,
    /** Картина владения: молчит ли владелец и могу ли я забрать права (наследование). */
    val ownership: GroupRepository.OwnershipState? = null,
    /**
     * Подпись «последняя рассылка …» под кнопкой: досылка «темы и состав»
     * идёт сама, и администратор должен видеть, что она уже была, а не гадать,
     * нужно ли жать кнопку. null — ещё не рассылали.
     */
    val lastResyncLabel: String? = null,
    val error: String? = null,
    val notice: String? = null,
    val messageVersion: Long = 0L,
)

@HiltViewModel
class GroupAdminViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val groupRepository: GroupRepository,
    /** Ранги собеседников: поток узлов-элиты для знака и кольца. */
    private val peerRankStore: com.vladimir.messenger.data.rank.PeerRankStore,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
) : ViewModel() {

    private val groupId: String = savedStateHandle.get<String>("groupId").orEmpty()

    /**
     * Знак VIP и золотое кольцо у участников в списке: подписка на поток
     * узлов-элиты. Ранги приходят конвертами APURANK1 от самих участников.
     */
    private fun observePeerVip() {
        viewModelScope.launch {
            peerRankStore.vipNodeIds.collect { ids ->
                _uiState.update { it.copy(vipNodeIds = ids) }
            }
        }
    }

    private val _uiState = MutableStateFlow(GroupAdminUiState(groupId = groupId))
    val uiState: StateFlow<GroupAdminUiState> = _uiState.asStateFlow()

    private var statsJob: Job? = null
    private val memberPermissionMutex = Mutex()

    init {
        observePeerVip()
        observeGroup()
        observeMembers()
        observeRequests()
        observeInvites()
        observeTopics()
        // Открытие админки тоже повод для тихой досылки: если срок прохода
        // истёк, отстающие получат карточку, темы и состав порциями, без
        // кнопки и без веера на весь состав.
        viewModelScope.launch {
            groupRepository.onGroupOpened(groupId)
            // Проход мог уйти прямо сейчас — подпись обновляем после него.
            refreshResyncLabel()
        }
    }

    /** Подпись под кнопкой: когда последний раз уходила досылка участникам. */
    private fun refreshResyncLabel() {
        val at = groupRepository.lastResyncAtMs(groupId)
        _uiState.update { it.copy(lastResyncLabel = resyncLabel(at)) }
    }

    private fun resyncLabel(atMs: Long): String? = if (atMs <= 0L) null else appContext.getString(
        R.string.admin_resync_last,
        java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale.getDefault())
            .format(java.util.Date(atMs)),
    )

    private fun observeGroup() {
        viewModelScope.launch {
            combine(groupRepository.observeGroup(groupId), groupRepository.observeOwnMembership(groupId)) { summary, me ->
                summary to me
            }.collect { (summary, me) ->
                val role = me?.role ?: GroupRole.MEMBER
                val myMask = me?.permissions ?: 0L
                val memberMask = summary?.memberPermissions ?: GroupPermissions.Member.DEFAULT
                val activeActor = summary?.isLeft == false && me != null && !me.isBanned
                val activeAdmin = activeActor && GroupAuthority.isActiveOwnerOrAdmin(
                    summary?.ownerId.orEmpty(), me?.nodeId, role, me?.isBanned == true,
                )
                if (!activeAdmin) { statsJob?.cancel(); statsJob = null }
                val canViewMembers = GroupAdminPolicy.canViewMembers(
                    activeActor, activeAdmin, summary?.memberListVisible != false,
                )
                val mayManageInvites = activeActor && GroupAuthority.canManageInvites(
                    summary?.ownerId.orEmpty(), me?.nodeId, role, myMask, me?.isBanned == true,
                )
                // Владение смотрим вместе с составом: молчание владельца и
                // право на наследование зависят от моей роли в группе.
                val ownership = runCatching { groupRepository.ownershipState(groupId) }.getOrNull()
                _uiState.update { state ->
                    val members = GroupAdminPolicy.visibleMembers(state.members, canViewMembers, activeAdmin)
                    val query = if (!canViewMembers || (state.isAdmin && !activeAdmin)) "" else state.searchQuery
                    state.copy(
                        group = summary,
                        isAdmin = activeAdmin,
                        canViewMembers = canViewMembers,
                        members = members,
                        searchQuery = query,
                        searchResults = if (canViewMembers) applySearch(members, query) else emptyList(),
                        stats = if (activeAdmin) state.stats else null,
                        isOwner = activeActor && me?.nodeId == summary?.ownerId,
                        canChangeInfo = activeActor && GroupAuthority.canChangeInfo(
                            summary?.ownerId.orEmpty(), me?.nodeId, role, myMask, memberMask, me?.isBanned == true,
                        ),
                        canChangeVisibility = activeActor && GroupAuthority.canChangeVisibility(
                            summary?.ownerId.orEmpty(), me?.nodeId, role, myMask, me?.isBanned == true,
                        ),
                        canManageTopics = activeActor && GroupAuthority.canManageTopics(
                            summary?.ownerId.orEmpty(), me?.nodeId, role, myMask, me?.isBanned == true,
                        ),
                        canManageInvites = mayManageInvites,
                        requests = if (mayManageInvites) state.requests else emptyList(),
                        invites = if (mayManageInvites) state.invites else emptyList(),
                        ownership = ownership,
                        // Берём сохранённую политику группы: раньше здесь всегда
                        // подставлялся DEFAULT, и вкладка «Разрешения» показывала
                        // не то, что реально включено.
                        memberPermissions = summary?.memberPermissions
                            ?: GroupPermissions.Member.DEFAULT,
                    )
                }
            }
        }
    }

    private fun observeMembers() {
        viewModelScope.launch {
            _uiState.map { it.canViewMembers to it.isAdmin }.distinctUntilChanged().collectLatest { (allowed, admin) ->
                if (!allowed) {
                    _uiState.update { if (!it.canViewMembers) it.copy(members = emptyList(), searchResults = emptyList(), searchQuery = "") else it }
                } else {
                    groupRepository.observeMembers(groupId, includeBanned = admin).collect { members ->
                        _uiState.update { state ->
                            if (!state.canViewMembers || state.isAdmin != admin) state else {
                                val visible = GroupAdminPolicy.visibleMembers(members, allowed = true, isAdmin = admin)
                                state.copy(members = visible, searchResults = applySearch(visible, state.searchQuery))
                            }
                        }
                    }
                }
            }
        }
    }

    private fun observeRequests() {
        viewModelScope.launch {
            _uiState.map { it.canManageInvites }.distinctUntilChanged().collectLatest { allowed ->
                if (!allowed) {
                    _uiState.update { if (!it.canManageInvites) it.copy(requests = emptyList()) else it }
                } else coroutineScope {
                    groupRepository.observeJoinRequests(groupId).collect { list ->
                        _uiState.update { if (it.canManageInvites) it.copy(requests = list) else it }
                        list.map { it.nodeId }.distinct().forEach { nodeId ->
                            if (_uiState.value.canManageInvites && com.vladimir.messenger.ui.theme.AvatarStore.avatars.value[nodeId].isNullOrBlank()) {
                                launch { if (_uiState.value.canManageInvites) groupRepository.requestIdentity(nodeId) }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun observeInvites() {
        viewModelScope.launch {
            _uiState.map { it.canManageInvites }.distinctUntilChanged().collectLatest { allowed ->
                if (!allowed) {
                    _uiState.update { if (!it.canManageInvites) it.copy(invites = emptyList()) else it }
                } else {
                    groupRepository.observeInvites(groupId).collect { list ->
                        _uiState.update { if (it.canManageInvites) it.copy(invites = list) else it }
                    }
                }
            }
        }
    }

    private fun observeTopics() {
        viewModelScope.launch {
            groupRepository.observeTopics(groupId).collect { list ->
                _uiState.update { it.copy(topics = list) }
            }
        }
    }

    fun refreshStats() {
        // Не выдаём обычному участнику ошибку лишь из-за открытия настроек.
        if (!_uiState.value.isAdmin) {
            _uiState.update { it.copy(stats = null) }
            return
        }
        if (statsJob?.isActive == true) return
        statsJob = viewModelScope.launch {
            _uiState.update { it.copy(isStatsRefreshing = true) }
            try {
                val snapshot = groupRepository.stats(groupId).getOrThrow()
                _uiState.update { state -> state.copy(stats = snapshot.takeIf { state.isAdmin }) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { state ->
                    if (state.isAdmin) state.withError(e.message?.takeIf { it.isNotBlank() } ?: appContext.getString(R.string.ga_stats_failed))
                    else state.copy(stats = null)
                }
            } finally {
                _uiState.update { it.copy(isStatsRefreshing = false) }
            }
        }
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { state ->
            if (state.canViewMembers) state.copy(searchQuery = query, searchResults = applySearch(state.members, query))
            else state.copy(searchQuery = "", searchResults = emptyList())
        }
    }

    fun decideRequest(nodeId: String, approve: Boolean) {
        val previous = _uiState.getAndUpdate { it.copy(decidingRequests = it.decidingRequests + nodeId) }
        if (nodeId in previous.decidingRequests) return
        viewModelScope.launch {
            try {
                groupRepository.decideJoinRequest(groupId, nodeId, approve)
                    .onFailure { e -> showError(e) }
                    .onSuccess { showNotice(if (approve) appContext.getString(R.string.ga_member_added) else appContext.getString(R.string.ga_request_declined)) }
            } finally {
                _uiState.update { it.copy(decidingRequests = it.decidingRequests - nodeId) }
            }
        }
    }

    fun createInvite(requestApproval: Boolean) {
        viewModelScope.launch {
            groupRepository.createInvite(groupId, requestApproval = requestApproval)
                .onFailure { e -> showError(e) }
                .onSuccess { showNotice(appContext.getString(R.string.ga_link_created)) }
        }
    }

    /**
     * Разослать темы и состав заново. Лечит участников, которые вступили раньше,
     * чем группа научилась присылать темы, и видят пустой чат.
     */
    fun resyncMembers() {
        viewModelScope.launch {
            groupRepository.resyncMembers(groupId)
                .onFailure { e -> showError(e) }
                .onSuccess { count ->
                    refreshResyncLabel()
                    showNotice(appContext.getString(R.string.ga_sent_to_members, count))
                }
        }
    }

    fun revokeInvite(slug: String) {
        viewModelScope.launch {
            groupRepository.revokeInvite(groupId, slug)
                .onFailure { e -> showError(e) }
                .onSuccess { showNotice(appContext.getString(R.string.ga_link_revoked)) }
        }
    }

    /** Убрать отозванную ссылку из списка совсем. */
    fun deleteInvite(slug: String) {
        viewModelScope.launch {
            groupRepository.deleteInvite(groupId, slug)
                .onFailure { e -> showError(e) }
                .onSuccess { showNotice(appContext.getString(R.string.ga_link_deleted)) }
        }
    }

    fun toggleAdmin(nodeId: String, admin: Boolean) {
        viewModelScope.launch {
            groupRepository.setAdminRole(groupId, nodeId, admin)
                .onFailure { e -> showError(e) }
        }
    }

    fun setAdminPermission(nodeId: String, flag: Long, enabled: Boolean) {
        viewModelScope.launch {
            groupRepository.toggleAdminFlag(groupId, nodeId, flag, enabled)
                .onFailure { e -> showError(e) }
        }
    }

    fun setMemberPermission(flag: Long, enabled: Boolean) {
        // Enter the mutex queue immediately, in click order, before Room or identity lookup suspend.
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            memberPermissionMutex.withLock {
                groupRepository.setMemberPermissions(groupId, flag = flag, enabled = enabled)
                    .onFailure { e -> showError(e) }
            }
        }
    }

    fun setPublic(isPublic: Boolean) {
        viewModelScope.launch {
            groupRepository.setPublic(groupId, isPublic)
                .onFailure { e -> showError(e) }
                .onSuccess { showNotice(if (isPublic) appContext.getString(R.string.ga_public) else appContext.getString(R.string.ga_private)) }
        }
    }

    /** Раунд 153: перевести группу «без тем» в группу с темами. */
    fun enableTopics() {
        val previous = _uiState.getAndUpdate { state ->
            if (state.canManageTopics && !state.isEnablingTopics) state.copy(isEnablingTopics = true) else state
        }
        if (!previous.canManageTopics || previous.isEnablingTopics) return
        viewModelScope.launch {
            try {
                groupRepository.enableTopics(groupId)
                    .onFailure { e -> showError(e) }
                    .onSuccess { showNotice(appContext.getString(R.string.ga_topics_on)) }
            } finally {
                _uiState.update { it.copy(isEnablingTopics = false) }
            }
        }
    }

    /**
     * р250: медленный режим - [seconds] секунд между сообщениями участника
     * (0 - выключен). Право то же, что у названия и описания группы: режим
     * меняет владелец, администратор с правом «Изменять информацию» или
     * участник, которому это право дано (см. GroupPermissions.canChangeInfo).
     */
    fun setMemberListVisible(visible: Boolean) {
        viewModelScope.launch {
            groupRepository.setMemberListVisible(groupId, visible)
                .onFailure { e -> showError(e) }
        }
    }

    fun setQuietHours(schedule: String) {
        viewModelScope.launch {
            groupRepository.setQuietHours(groupId, schedule)
                .onFailure { e -> showError(e) }
                .onSuccess { showNotice(appContext.getString(R.string.ga_schedule_saved)) }
        }
    }

    /**
     * Настройки красной кнопки SOS: показывать ли кнопку, сколько тревожных
     * сообщений уходит за одно нажатие (3..5) и кто вправе нажимать.
     * Право то же, что у медленного режима: владелец, администратор с правом
     * «Изменять информацию» или участник с таким правом.
     */
    fun setSosSettings(enabled: Boolean, count: Int, pressRole: String) {
        viewModelScope.launch {
            groupRepository.setSosSettings(groupId, enabled, count, pressRole)
                .onFailure { e -> showError(e) }
                .onSuccess { showNotice(appContext.getString(R.string.sos_settings_saved)) }
        }
    }

    /**
     * Свой текст тревожного сообщения SOS из поля в настройках (пусто -
     * вернуть текст по умолчанию). Настройка общая на группу: репозиторий
     * разошлёт её конвертом всем участникам и новичку при вступлении.
     */
    fun setSosText(text: String) {
        viewModelScope.launch {
            groupRepository.setSosText(groupId, text)
                .onFailure { e -> showError(e) }
                .onSuccess { showNotice(appContext.getString(R.string.sos_text_saved)) }
        }
    }

    fun setSlowMode(seconds: Int) {
        viewModelScope.launch {
            groupRepository.setSlowMode(groupId, seconds)
                .onFailure { e -> showError(e) }
                .onSuccess {
                    showNotice(if (seconds <= 0) {
                        appContext.getString(R.string.ga_slow_off)
                    } else {
                        appContext.getString(R.string.ga_slow_mode_notice, secondsWords(seconds))
                    })
                }
        }
    }

    private fun secondsWords(seconds: Int): String = when (seconds) {
        10 -> appContext.getString(R.string.ga_slow_10s)
        30 -> appContext.getString(R.string.ga_slow_30s)
        60 -> appContext.getString(R.string.ga_slow_1m)
        300 -> appContext.getString(R.string.ga_slow_5m)
        900 -> appContext.getString(R.string.ga_slow_15m)
        else -> appContext.getString(R.string.ga_seconds_short, seconds)
    }

    fun updateProfile(title: String, about: String) {
        viewModelScope.launch {
            groupRepository.updateProfile(groupId, title, about)
                .onFailure { e -> showError(e) }
                .onSuccess { showNotice(appContext.getString(R.string.ga_saved)) }
        }
    }

    /**
     * Аватар группы/канала (раунд 42): сжимаем выбранную картинку, сохраняем в
     * роевой реестр и рассылаем контактам - участники увидят её в списке и в
     * шапке группы.
     */
    fun setGroupAvatar(uri: android.net.Uri) {
        viewModelScope.launch {
            val b64 = com.vladimir.messenger.util.AvatarCompress
                .compressUri(appContext, uri.toString())
            if (b64 == null) {
                _uiState.update { it.withError(appContext.getString(R.string.ga_image_read)) }
                return@launch
            }
            groupRepository.saveGroupAvatar(groupId, b64)
                .onFailure { error ->
                    showError(error)
                    return@launch
                }
            groupRepository.publishGroupAvatar(groupId, b64)
                .onFailure { error ->
                    showError(error)
                    return@launch
                }
            showNotice(appContext.getString(R.string.ga_avatar_updated))
        }
    }

    fun blockMember(nodeId: String, banned: Boolean) {
        viewModelScope.launch {
            groupRepository.setMemberBlocked(groupId, nodeId, banned)
                .onFailure { e -> showError(e) }
                .onSuccess {
                    val notice = if (banned) R.string.ga_member_removed else R.string.ga_member_unbanned
                    showNotice(appContext.getString(notice))
                }
        }
    }

    /**
     * Добровольная передача владения администратору. UI обязан спросить
     * подтверждение: обратной передачи «в один тап» нет - бывший владелец
     * становится администратором.
     */
    fun transferOwnership(nodeId: String) {
        viewModelScope.launch {
            groupRepository.transferOwnership(groupId, nodeId)
                .onSuccess { showNotice(appContext.getString(R.string.ga_ownership_moved)) }
                .onFailure { e -> showError(e) }
        }
    }

    /** Наследование: забрать владение у владельца, который долго молчал. */
    /** Recheck while the settings screen is resumed even if the roster is unchanged. */
    suspend fun refreshOwnership() {
        val ownership = groupRepository.ownershipState(groupId)
        _uiState.update { state ->
            if (state.group?.let { it.ownerId == ownership.ownerId && !it.isLeft } == true) state.copy(ownership = ownership)
            else state
        }
    }

    fun claimOwnership() {
        viewModelScope.launch {
            groupRepository.claimOwnership(groupId)
                .onSuccess { showNotice(appContext.getString(R.string.ga_now_owner)) }
                .onFailure { e -> showError(e) }
        }
    }

    fun leaveGroup(onLeft: () -> Unit) {
        viewModelScope.launch {
            groupRepository.leaveGroup(groupId)
                .onSuccess { onLeft() }
                .onFailure { e -> showError(e) }
        }
    }

    /**
     * Удалить группу целиком. UI обязан спросить подтверждение дважды
     * (второй раз — ввести название группы), поэтому вызов сюда доходит
     * только при осознанном решении.
     */
    fun deleteGroup(onDeleted: () -> Unit) {
        viewModelScope.launch {
            groupRepository.deleteGroup(groupId)
                .onSuccess { onDeleted() }
                .onFailure { e -> showError(e) }
        }
    }

    private fun showError(error: Throwable) {
        if (error is CancellationException) throw error
        _uiState.update { it.withError(error.message?.takeIf { it.isNotBlank() } ?: appContext.getString(R.string.ga_operation_failed)) }
    }

    private fun showNotice(message: String) {
        _uiState.update { it.withNotice(message) }
    }

    fun dismissMessages(expectedVersion: Long) {
        _uiState.update { it.dismissMessage(expectedVersion) }
    }

    private fun applySearch(members: List<MemberSummary>, query: String): List<MemberSummary> {
        if (query.isBlank()) return members
        return members.filter {
            it.displayName.contains(query, ignoreCase = true) || it.nodeId.contains(query, ignoreCase = true)
        }
    }
}
