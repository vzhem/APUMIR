package com.vladimir.messenger.ui.screens.contacts

import com.vladimir.messenger.R
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vladimir.messenger.data.local.dao.NicknameDao
import com.vladimir.messenger.data.local.entity.NicknameEntity
import com.vladimir.messenger.data.local.entity.NicknameSuppressionEntity
import com.vladimir.messenger.data.repository.ChatRepository
import com.vladimir.messenger.data.security.DeviceIdentityGossip
import com.vladimir.messenger.data.security.DeviceProfileBinding
import com.vladimir.messenger.data.repository.ContactRepository
import com.vladimir.messenger.data.referral.ReferralAttributionSender
import com.vladimir.messenger.data.referral.ReferralWire
import com.vladimir.messenger.data.RustBridge
import com.vladimir.messenger.data.link.ShortLinks
import com.vladimir.messenger.util.InviteLinkParser
import com.vladimir.messenger.util.ProfileCallsign
import com.vladimir.messenger.util.VerifiedReferralInviteLink
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AddContactUiState(
    val inviteLink: String = "",
    val displayName: String = "",
    val isLoading: Boolean = false,
    val error: String? = null,
    val contactAdded: Boolean = false,
    // Поиск по @никнейму в роевом реестре.
    val nickQuery: String = "",
    val nickResults: List<NicknameEntity> = emptyList(),
    val nickSearching: Boolean = false,
    val nickSearchFailed: Boolean = false,
    /** Единое поле: текущий ввод похож на ссылку/ключ — поиск по реестру не нужен и «не нашлось» не показываем. */
    val queryIsInvite: Boolean = false,
    /** Current profile address on this phone, if the engine is already up. */
    val currentOwnerId: String? = null,
    /** Only owners proven by the device-local Keystore history are eligible for cleanup. */
    val sameDeviceOwnerIds: Set<String> = emptySet(),
    val notice: String? = null,
)

@HiltViewModel
class AddContactViewModel @Inject constructor(
    private val contactRepository: ContactRepository,
    private val chatRepository: ChatRepository,
    private val nicknameDao: NicknameDao,
    private val referralAttribution: ReferralAttributionSender,
    private val exchangePeerStore: com.vladimir.messenger.data.file.FileExchangePeerStore,
    private val fileTransferRouter: com.vladimir.messenger.data.file.FileTransferRouter,
    private val swarmPeerDirectory: com.vladimir.messenger.data.swarm.SwarmPeerDirectory,
    @dagger.hilt.android.qualifiers.ApplicationContext
    private val appContext: android.content.Context,
    private val linkShortener: com.vladimir.messenger.data.link.LinkShortener,
) : ViewModel() {

    companion object {
        private const val TAG = "AddContactVM"
    }

    private val _uiState = MutableStateFlow(AddContactUiState())
    val uiState = _uiState.asStateFlow()

    private var searchJob: Job? = null
    private val searchGeneration = java.util.concurrent.atomic.AtomicLong()

    /** Observe updates from the received registry and never show results for an old query. */
    fun onNickQueryChanged(value: String) {
        val generation = searchGeneration.incrementAndGet()
        searchJob?.cancel()
        val clean = value.trim().removePrefix("@").trim()
        // Прежние результаты на каждом символе не очищаем (задача 59): скачущая
        // высота карточки дёргала окно и клавиатура убиралась при вводе.
        _uiState.update { it.copy(nickQuery = value, nickResults = if (clean.isEmpty()) emptyList() else it.nickResults,
            nickSearching = clean.isNotEmpty(), nickSearchFailed = false, notice = null) }
        if (clean.isEmpty()) return
        searchJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                kotlinx.coroutines.delay(200)
                val current = currentOwnerId()
                repairLegacyCurrentOwner(current)
                nicknameDao.observeAll().collect { entries ->
                    val found = searchContactDirectory(entries, value)
                    val activeIds = found.map { it.ownerId }.toHashSet()
                    val visible = found.filter { entry ->
                        val replacement = DeviceProfileBinding.replacementOf(appContext, entry.ownerId)
                        replacement == null || replacement !in activeIds
                    }
                    val sameDevice = visible.asSequence().map { it.ownerId }
                        .filter { it != current }
                        .filter { DeviceProfileBinding.belongsToThisPhysicalDevice(appContext, it) }.toSet()
                    _uiState.update { state ->
                        if (state.nickQuery != value || searchGeneration.get() != generation) state else state.copy(
                            nickResults = visible, nickSearching = false, nickSearchFailed = false,
                            currentOwnerId = current, sameDeviceOwnerIds = sameDevice,
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.w(TAG, "directory search failed", e)
                _uiState.update { state ->
                    if (state.nickQuery != value || searchGeneration.get() != generation) state else state.copy(nickSearching = false, nickSearchFailed = true)
                }
            }
        }
    }

    /**
     * Единое поле добавления (задача 57): в него вводят что угодно — @никнейм,
     * код профиля 482-915, ссылку-приглашение или ключ. Ник/код сразу ищутся
     * по реестру известных профилей; ссылку/ключ поиск не дёргает — их
     * разбирает кнопка добавления ([onAddContactClicked] по inviteLink).
     */
    fun onUnifiedQueryChanged(value: String) {
        val inviteLike = isInviteLike(value)
        _uiState.update {
            it.copy(inviteLink = value, error = null, contactAdded = false, queryIsInvite = inviteLike)
        }
        if (inviteLike) {
            searchGeneration.incrementAndGet()
            searchJob?.cancel()
            _uiState.update {
                it.copy(
                    nickQuery = value, nickResults = emptyList(), nickSearching = false,
                    nickSearchFailed = false, notice = null,
                )
            }
            return
        }
        onNickQueryChanged(value)
    }

    /** Похож ли ввод на приглашение (ссылка, короткий код ссылки, ключ pk_), а не на ник/код поиска. */
    private fun isInviteLike(raw: String): Boolean {
        val text = raw.trim()
        if (text.isBlank()) return false
        if (text.contains("://")) return true
        if (text.contains("pk_")) return true
        if (ShortLinks.isShortLink(text)) return true
        return InviteLinkParser.parse(text) != null
    }

    private suspend fun activatePeerRoute(peerId: String) {
        runCatching { swarmPeerDirectory.invalidate() }
            .onFailure { Log.w(TAG, "directory invalidate skipped: ${it.message}") }
        runCatching { RustBridge.setPresenceAudience(swarmPeerDirectory.audienceIds()) }
            .onFailure { Log.w(TAG, "presence audience refresh skipped: ${it.message}") }
        runCatching { RustBridge.triggerGossipDiscovery() }
            .onFailure { Log.w(TAG, "gossip discovery trigger skipped: ${it.message}") }
        runCatching { fileTransferRouter.announceMyKeyTo(peerId) }
            .onFailure { Log.w(TAG, "key announce to $peerId skipped: ${it.message}") }
        DeviceIdentityGossip.announceToPeer(peerId)
    }

    fun clearNotice() {
        _uiState.update { it.copy(notice = null) }
    }

    private fun currentOwnerId(): String? =
        RustBridge.nodeId()?.trim()?.takeIf { it.isNotBlank() }
            ?: appContext.getSharedPreferences("p2p_prefs", android.content.Context.MODE_PRIVATE)
                .getString("node_id", null)
                ?.trim()
                ?.takeIf { it.isNotBlank() }

    /**
     * Older onboarding stored a shortened display fingerprint in the ownerId
     * column.  It is not a valid network address; repair only that exact value
     * and only when the full current owner is not already present.
     */
    private suspend fun repairLegacyCurrentOwner(current: String?) {
        if (current.isNullOrBlank() || current.length <= 16) return
        runCatching {
            if (nicknameDao.byOwner(current) == null) {
                nicknameDao.migrateLegacyOwnerId(current.take(16) + "...", current)
            }
        }.onFailure { Log.w(TAG, "legacy nickname owner repair skipped", it) }
    }

    /**
     * Remove only old registrations proven by the device-local identity
     * ledger.  The selected list is revalidated on the worker thread so a stale
     * UI cannot turn an equal nickname into a destructive delete.
     *
     * [forgetContacts] is opt-in because it removes local contacts and chats;
     * when a live replacement chat exists, its history is moved first.
     */
    fun cleanupSameDeviceEntries(entries: List<NicknameEntity>, forgetContacts: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = currentOwnerId()
            if (current.isNullOrBlank()) {
                _uiState.update { it.copy(notice = appContext.getString(R.string.ac_cleanup_no_current)) }
                return@launch
            }

            val eligible = entries
                .distinctBy { it.ownerId }
                .filter { it.ownerId != current }
                .filter { DeviceProfileBinding.belongsToThisPhysicalDevice(appContext, it.ownerId) }
            if (eligible.isEmpty()) {
                _uiState.update { it.copy(notice = appContext.getString(R.string.ac_cleanup_nothing)) }
                return@launch
            }

            var removed = 0
            var deletedContacts = 0
            val now = System.currentTimeMillis()
            for (entry in eligible) {
                val normalizedName = entry.name.trim().trimStart('@').lowercase()
                if (normalizedName.isBlank()) continue

                // Preserve history only when this phone has a live registration
                // and a current contact/chat that can receive the moved messages.
                val hasLiveReplacement = nicknameDao.byName(normalizedName)
                    .any { it.ownerId == current }
                if (forgetContacts) {
                    val oldContact = contactRepository.getContactByFingerprint(entry.ownerId)
                    val oldChat = chatRepository.getChatByContactId(entry.ownerId)
                    if (oldContact != null || oldChat != null) {
                        val liveContact = if (hasLiveReplacement) {
                            contactRepository.getContactByFingerprint(current)
                        } else {
                            null
                        }
                        if (oldChat != null && liveContact != null) {
                            // Move the whole message history before deleting
                            // the old contact.  This is the only safe merge
                            // path because the target is a verified live owner.
                            chatRepository.getOrCreateChat(current, liveContact.displayName)
                            chatRepository.absorbChatOf(entry.ownerId, current)
                        } else if (oldChat != null) {
                            // The user explicitly confirmed cleanup, but there
                            // is no live destination for this history.  Do not
                            // leave a chat that can still send to the dead id.
                            chatRepository.deleteChatsOf(entry.ownerId)
                        }
                        if (oldContact != null) {
                            contactRepository.deleteContact(entry.ownerId)
                            deletedContacts++
                        }
                    }
                }

                // Keep the revocation outside Room as well: logout clears the
                // database, but the same old gossip must still be rejected on
                // the next login while this app installation remains intact.
                com.vladimir.messenger.data.security.NicknameRevocationHistory
                    .revoke(appContext, entry.ownerId, normalizedName)
                com.vladimir.messenger.data.security.NicknameRevocationHistory
                    .revokeOwner(appContext, entry.ownerId)
                nicknameDao.suppress(
                    NicknameSuppressionEntity(
                        ownerId = entry.ownerId,
                        name = normalizedName,
                        revokedAtMs = now,
                    )
                )
                nicknameDao.deleteByOwnerAndName(entry.ownerId, normalizedName)
                runCatching { exchangePeerStore.forgetPin(entry.ownerId) }
                com.vladimir.messenger.data.security.MessageSealer
                    .forget(appContext, entry.ownerId)
                com.vladimir.messenger.data.peer.PeerRatingStore
                    .forget(appContext, entry.ownerId)
                removed++
            }

            // SwarmPeerDirectory caches its verified set for a minute; cleanup
            // is an explicit invalidation point so no new message uses the old
            // owner during that window.
            runCatching { swarmPeerDirectory.invalidate() }
            // The active Room observer refreshes results after the deletions.
            _uiState.update {
                it.copy(
                    notice = appContext.getString(
                        R.string.ac_cleanup_done,
                        removed,
                        deletedContacts,
                    ),
                )
            }
        }
    }

    /** Add a live owner to contacts directly from nickname search. */
    fun onAddByNicknameClicked(entry: NicknameEntity) {
        val state = _uiState.value
        if (!com.vladimir.messenger.util.NodeIds.isNodeId(entry.ownerId)) {
            _uiState.update { it.copy(notice = appContext.getString(R.string.ac_incomplete_address)) }
            return
        }
        if (entry.ownerId == state.currentOwnerId) {
            _uiState.update { it.copy(notice = appContext.getString(R.string.ac_current_address)) }
            return
        }
        if (entry.ownerId in state.sameDeviceOwnerIds) {
            _uiState.update { it.copy(notice = appContext.getString(R.string.ac_old_same_device)) }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isLoading = true, error = null, contactAdded = false) }
            val chosenName = _uiState.value.displayName.trim().ifBlank { entry.name }
            val result = contactRepository.addContact(
                displayName = chosenName,
                fingerprint = entry.ownerId,
                username = entry.name,
            )
            result
                .onSuccess { contact ->
                    chatRepository.createChat(entry.ownerId, contact.displayName)
                    activatePeerRoute(entry.ownerId)
                    // Контакт добавлен по @нику/коду из реестра, без подписанной
                    // ссылки. Это тот же случай, что короткая apu://-ссылка:
                    // просим токен у него же (tokq), иначе пригласившему не
                    // начислится ранг. Отвечает только та же попытка, что и у
                    // ссылки; для старой identity правило зачисления отсечёт.
                    requestTokenFor(entry.ownerId)
                    _uiState.update { it.copy(isLoading = false, contactAdded = true) }
                }
                .onFailure { error ->
                    if (error.message == "Contact already exists") {
                        val existing = contactRepository.getContactByFingerprint(entry.ownerId)
                        if (existing != null) {
                            chatRepository.getOrCreateChat(entry.ownerId, existing.displayName)
                        }
                        activatePeerRoute(entry.ownerId)
                        // Контакт мог быть добавлен раньше без атрибуции
                        // (например, до починки диалога ссылки) - просим токен
                        // и здесь, чтобы приглашение наконец засчиталось.
                        requestTokenFor(entry.ownerId)
                        _uiState.update { it.copy(isLoading = false, contactAdded = true) }
                    } else {
                        Log.e(TAG, "add by nickname failed", error)
                        _uiState.update {
                            it.copy(isLoading = false, error = error.message ?: appContext.getString(R.string.contact_add_failed))
                        }
                    }
                }
        }
    }

    fun onInviteLinkChanged(value: String) {
        // Единое поле показывает и ссылку из диплинка/QR: держим nickQuery и inviteLink в синхроне.
        _uiState.update {
            it.copy(
                inviteLink = value, nickQuery = value, queryIsInvite = isInviteLike(value),
                error = null, contactAdded = false,
            )
        }
    }

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    fun onDisplayNameChanged(value: String) {
        _uiState.update { it.copy(displayName = value) }
    }

    fun onAddContactClicked() {
        val pasted = _uiState.value.inviteLink.trim()
        if (pasted.isBlank()) {
            _uiState.update { it.copy(error = "Invite link is empty") }
            return
        }
        // Короткая ссылка https://<хост>/s/<код>: что за ней - знает сервис.
        // Разворачиваем и продолжаем с полной ссылкой.
        if (ShortLinks.isShortLink(pasted)) {
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                _uiState.update { it.copy(isLoading = true, error = null) }
                val full = runCatching { linkShortener.expandIfShort(pasted) }.getOrNull()
                _uiState.update { it.copy(isLoading = false) }
                if (full == null || full == pasted) {
                    _uiState.update {
                        it.copy(error = appContext.getString(R.string.acvm_link_failed))
                    }
                } else {
                    addContactFromLink(full)
                }
            }
            return
        }
        // Если в верхнее поле ввели короткий цифровой код (482-915 / APU-482915) или @никнейм —
        // сразу ищем человека в роевом реестре и добавляем без требования длинной ссылки.
        if (InviteLinkParser.parse(pasted) == null &&
            !pasted.startsWith("pk_", ignoreCase = true) &&
            !pasted.contains("://") &&
            (ProfileCallsign.isFullCodeQuery(pasted) || pasted.startsWith("@") ||
                pasted.all { it.isLetterOrDigit() || it == '_' })
        ) {
            resolveAndAddByCodeOrNick(pasted)
            return
        }
        addContactFromLink(pasted)
    }

    private fun resolveAndAddByCodeOrNick(rawQuery: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isLoading = true, error = null) }
            val current = currentOwnerId()
            val matches = exactContactDirectoryMatches(nicknameDao.allVisible(), rawQuery).filter { entry ->
                entry.ownerId != current &&
                    !DeviceProfileBinding.belongsToThisPhysicalDevice(appContext, entry.ownerId)
            }
            when {
                matches.size == 1 -> {
                    _uiState.update { it.copy(isLoading = false, currentOwnerId = current) }
                    onAddByNicknameClicked(matches.single())
                }
                matches.size > 1 -> {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            nickQuery = rawQuery,
                            queryIsInvite = false,
                            nickResults = matches,
                            currentOwnerId = current,
                            notice = appContext.getString(R.string.dpb_callsign_multiple),
                        )
                    }
                }
                else -> {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            error = appContext.getString(R.string.dpb_callsign_not_found),
                        )
                    }
                }
            }
        }
    }

    private fun addContactFromLink(raw: String) {
        // Сначала общий разборщик ссылок: приложение само генерирует
        // p2pmessenger://add?node_id=..., а этот блок раньше понимал только
        // p2p://invite/, p2p://key/ и голый pk_, то есть QR контакта не срабатывал.
        val parsedInvite = InviteLinkParser.parse(raw)
        val fingerprint = parsedInvite?.nodeId ?: when {
            raw.contains("node=pk_") -> "pk_" + raw.substringAfter("node=pk_").substringBefore("&")
            raw.startsWith("p2p://invite/") -> raw.removePrefix("p2p://invite/").trim()
            raw.startsWith("p2p://key/") -> raw.removePrefix("p2p://key/").trim()
            raw.startsWith("pk_") -> raw.trim()
            else -> raw.trim()
        }

        if (fingerprint.isBlank()) {
            _uiState.update { it.copy(error = "Invalid invite link") }
            return
        }

        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _uiState.update { it.copy(isLoading = true, error = null) }

            val displayName = _uiState.value.displayName.trim().takeIf { it.isNotBlank() }
                ?: parsedInvite?.displayName?.trim()?.takeIf { it.isNotBlank() }
                ?: "Contact ${fingerprint.takeLast(8)}"

            // 1. обавляем контакт
            val contactResult = contactRepository.addContact(
                displayName = displayName,
                fingerprint = fingerprint,
                username = parsedInvite?.username.orEmpty(),
            )

            contactResult
                .onSuccess { contact ->
                    Log.i(TAG, "Contact added: ${contact.displayName}")
                    // 2. Сразу создаём чат для этого контакта
                    val chat = chatRepository.createChat(fingerprint, contact.displayName)
                    Log.i(TAG, "Chat created: ${chat.id} for ${chat.contactName}")
                    // Контакт пришёл по пригласительной ссылке: запоминаем
                    // подписанный токен и сразу пробуем отправить пригласившему
                    // атрибуцию. Если транспорта нет, отправка повторится на
                    // первом же сообщении (см. ChatRepository.sendMessage).
                    rememberReferral(parsedInvite, fingerprint, chat.id)
                    activatePeerRoute(fingerprint)
                    requestReferralToken(parsedInvite, fingerprint)
                    _uiState.update { it.copy(isLoading = false, contactAdded = true, inviteLink = "", displayName = "") }
                }
                .onFailure { error ->
                    // сли контакт уже есть — ищем существующий чат
                    if (error.message == "Contact already exists") {
                        Log.i(TAG, "Contact already exists, finding existing chat")
                        // Всё равно регистрируем peer в Rust
                        try {
                            RustBridge.connectViaInvite(raw)
                        } catch (e: Exception) {
                            // Контакт уже есть: регистрация в ядре — вспомогательный
                            // шаг, её сбой не отменяет поиск существующего чата.
                            Log.w(TAG, "connectViaInvite failed for existing contact: ${e.message}")
                        }
                        // Пересканирование QR уже известного контакта = явное
                        // подтверждение личности. Только здесь снимаем
                        // закреплённый ключ: после переустановки у собеседника
                        // новый ключ, старый закреплён навсегда, и обмен
                        // ключами заклинивает - переписка идёт лишь в одну
                        // сторону. Сами, без участия человека, мы этого не
                        // делаем: так подмену ключа не отличить от переустановки.
                        runCatching { exchangePeerStore.forgetPin(fingerprint) }
                            .onSuccess { removed ->
                                if (removed) {
                                    com.vladimir.messenger.data.security.MessageSealer
                                        .forget(appContext, fingerprint)
                                    Log.i(TAG, "Exchange pin reset for rescanned contact")
                                }
                            }
                            .onFailure { Log.w(TAG, "Pin reset failed: ${it.message}") }
                        // Свой ключ отдаём сразу же. Обе стороны пересканируют
                        // QR и обе сбрасывают пин - если каждая будет только
                        // ждать чужой ключ, переписка не поднимется вовсе.
                        runCatching { fileTransferRouter.announceMyKeyTo(fingerprint) }
                            .onFailure { Log.w(TAG, "Key announce failed: ${it.message}") }
                        val existing = contactRepository.getContactByFingerprint(fingerprint)
                        if (existing != null) {
                            // роверяем есть ли уже чат, если нет — создаём
                            val existingChat = chatRepository.getOrCreateChat(fingerprint, existing.displayName)
                            rememberReferral(parsedInvite, fingerprint, existingChat.id)
                        }
                        activatePeerRoute(fingerprint)
                        requestReferralToken(parsedInvite, fingerprint)
                        _uiState.update { it.copy(isLoading = false, contactAdded = true, inviteLink = "", displayName = "") }
                    } else {
                        Log.e(TAG, "Failed to add contact", error)
                        _uiState.update {
                            it.copy(isLoading = false, error = error.message ?: "Failed to add contact")
                        }
                    }
                }
        }
    }

    /**
     * Ссылка несла подписанный токен приглашения — проверяем подпись и
     * запоминаем приглашение. Без токена (обычная ссылка на контакт) функция
     * ничего не делает: начисление ранга возможно только по подписанному
     * приглашению.
     */
    private suspend fun rememberReferral(
        parsedInvite: InviteLinkParser.Invite?,
        fingerprint: String,
        chatId: String,
    ) {
        val encoded = parsedInvite?.referralToken ?: return
        val token = ReferralWire.decode(encoded) ?: return
        val verified = VerifiedReferralInviteLink.verifyToken(token)
        if (verified == null) {
            Log.w(TAG, "invite token failed verification, attribution skipped")
            return
        }
        if (!verified.inviterNodeId.equals(fingerprint, ignoreCase = true)) {
            Log.w(TAG, "invite token does not match the added contact")
            return
        }
        if (referralAttribution.rememberInviter(fingerprint, verified.inviterNodeId, verified.token)) {
            referralAttribution.sendPending(chatId, fingerprint)
        }
    }

    /**
     * Короткая ссылка `apu://` не несёт подписанный токен - он занимал 427
     * символов из 589 и делал QR густой сеткой. Поэтому сразу после добавления
     * контакта просим токен у пригласившего по уже установленной связи: он
     * ответит подписью, и ранг начислится ровно как раньше.
     *
     * Для длинной ссылки с токеном запрос не нужен.
     */
    private fun requestReferralToken(
        parsedInvite: InviteLinkParser.Invite?,
        fingerprint: String,
    ) {
        if (!parsedInvite?.referralToken.isNullOrBlank()) return
        // Отправка - в ReferralAttributionSender.requestToken: тот же путь
        // использует диалог открытия ссылки в MainActivity, чтобы тап по
        // присланной ссылке тоже поднимал ранг пригласившего.
        requestTokenFor(fingerprint)
    }

    /**
     * Единая точка запроса токена после добавления контакта без подписанной
     * ссылки (короткая apu://, @никнейм, код из реестра). Сама отправка - в
     * [ReferralAttributionSender.requestToken]; здесь только корутина, чтобы
     * вызывающие места не дублировали её и не забыли путь IO.
     */
    private fun requestTokenFor(contactId: String) {
        viewModelScope.launch {
            referralAttribution.requestToken(contactId)
        }
    }
}
