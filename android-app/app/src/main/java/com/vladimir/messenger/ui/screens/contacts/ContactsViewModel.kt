package com.vladimir.messenger.ui.screens.contacts

import com.vladimir.messenger.R
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.dao.InboxPinDao
import com.vladimir.messenger.data.local.dao.InboxPinKind
import com.vladimir.messenger.data.local.dao.InboxPinMutation
import com.vladimir.messenger.data.mirror.MirrorHub
import com.vladimir.messenger.data.repository.ContactRepository
import com.vladimir.messenger.domain.model.Chat
import com.vladimir.messenger.domain.model.Contact
import com.vladimir.messenger.ui.screens.chat.clearChatAction
import com.vladimir.messenger.util.GroupInviteRef
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Группа или канал в списке «Пригласить в группу или канал». */
data class InvitableGroup(
    val id: String,
    val title: String,
    val isChannel: Boolean,
    val memberCount: Int,
    /**
     * Абонент уже состоит (или забанен) — строка видна серой и выбрать её
     * нельзя. Владелец 2026-12-24: «такие группы должны быть видны серыми в
     * которых абонент уже состоит».
     */
    val alreadyMember: Boolean = false,
)

@HiltViewModel
class ContactsViewModel @Inject constructor(
    private val contactRepository: ContactRepository,
    private val groupDao: GroupDao,
    private val inboxPinDao: InboxPinDao,
    private val chatClear: com.vladimir.messenger.data.chatclear.ChatClearDelivery,
    private val chatRepository: com.vladimir.messenger.data.repository.ChatRepository,
    private val groupRepository: com.vladimir.messenger.data.group.GroupRepository,
    private val peerRankStore: com.vladimir.messenger.data.rank.PeerRankStore,
    private val peerRankBroadcaster: com.vladimir.messenger.data.rank.PeerRankBroadcaster,
    @ApplicationContext private val appContext: Context,
) : ViewModel() {

    /** Короткий отчёт для всплывающей подсказки после отправки. */
    private val _toast = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val toast: kotlinx.coroutines.flow.StateFlow<String?> = _toast

    fun consumeToast() { _toast.value = null }

    /**
     * Выбранная сортировка адресной книги. Сохраняется локально: это настройка
     * владельца этого телефона, а не данные контакта, поэтому на зеркало её
     * не рассылаем.
     */
    private val sortPreferences = appContext.getSharedPreferences(
        CONTACTS_PREFERENCES,
        Context.MODE_PRIVATE,
    )
    private val _sortOrder = MutableStateFlow(
        ContactSortOrder.fromStored(sortPreferences.getString(CONTACTS_SORT_KEY, null)),
    )
    val sortOrder: StateFlow<ContactSortOrder> = _sortOrder.asStateFlow()

    fun setSortOrder(order: ContactSortOrder) {
        if (_sortOrder.value == order) return
        _sortOrder.value = order
        sortPreferences.edit().putString(CONTACTS_SORT_KEY, order.name).apply()
    }

    /**
     * Открыть переписку с контактом.
     *
     * Экран контактов раньше передавал в чат идентификатор КОНТАКТА вместо
     * идентификатора чата. Получался «другой» чат: переписка не показывалась,
     * а отправка висела на часиках, потому что сообщения писались в
     * несуществующую строку. Ищем настоящий чат, а если его ещё нет -
     * заводим один раз здесь.
     */
    fun openChatWith(contact: Contact, onReady: (chatId: String) -> Unit) {
        viewModelScope.launch {
            val chatId = withContext(Dispatchers.IO) {
                runCatching {
                    chatRepository.getChatByContactId(contact.id)?.id
                        ?: chatRepository.getOrCreateChat(contact.id, contact.displayName).id
                }.getOrNull()
            }
            // Без чата открывать нечего: молча ничего не делаем, чтобы не
            // повторять прежнюю поломку с пустым экраном.
            if (chatId != null) onReady(chatId)
        }
    }

    // ── Действия меню контакта (задача 60): те же, что у личного чата на главной ──

    /** Закрепить/открепить личный чат контакта (та же логика пина, что на главном экране). */
    fun togglePin(chat: Chat) {
        viewModelScope.launch(Dispatchers.IO) {
            val pinned = !chat.isPinned
            val atMs = if (pinned) System.currentTimeMillis() else 0L
            when (inboxPinDao.setPersonalPinned(chat.contactId, pinned, atMs)) {
                InboxPinMutation.UPDATED ->
                    MirrorHub.publishInboxPin(InboxPinKind.PERSONAL.wireValue, chat.contactId, pinned, atMs)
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

    /** Убрать личный чат контакта в архив или вернуть его в общий список. */
    fun setChatArchived(chatId: String, archived: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { chatRepository.setChatArchived(chatId, archived) }
        }
    }

    /** Поставить/снять беззвучный режим личного чата контакта («навсегда», как в меню главной). */
    fun setChatMuted(chatId: String, muted: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                chatRepository.setChatMutedUntil(
                    chatId,
                    if (muted) com.vladimir.messenger.data.repository.ChatRepository.MUTED_FOREVER_MS else 0L,
                )
            }
        }
    }

    /** Отметить прочитанным/непрочитанным личный чат контакта. */
    fun toggleChatReadState(chatId: String) {
        viewModelScope.launch(Dispatchers.IO) { runCatching { chatRepository.toggleReadState(chatId) } }
    }

    /** Очистить переписку личного чата контакта (чат остаётся, как в меню главной). */
    fun clearChatHistory(chatId: String, both: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { clearChatAction(appContext, chatRepository, chatClear, chatId, both) }
    }

    /**
     * Узлы со статусом VIP (ранг сообщён конвертом APURANK1 и дотягивает до
     * элиты). Адресная книга показывает тот же золотой значок у имени, что
     * и главный список чатов: статус человека не должен зависеть от того,
     * в каком списке на него смотрят.
     */
    val vipPeerIds: StateFlow<Set<String>> = peerRankStore.vipNodeIds
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptySet(),
        )

    val contacts: StateFlow<List<Contact>> = contactRepository
        .observeContacts()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    /**
     * Контакты с данными настоящих чатов для списка «Контакты».
     *
     * Раньше экран создавал здесь новый пустой чат из одного только контакта.
     * У него всегда были `lastMessage = null` и `lastMessageTime = null`, поэтому
     * под каждым человеком показывалось «Нет сообщений» даже при живой
     * переписке. Источник последнего сообщения - таблица `chats`, а не
     * `contacts`, поэтому подписываемся на обе таблицы и соединяем их по
     * contactId. Имя и online-статус по-прежнему берём из контакта: это
     * адресная книга пользователя.
     *
     * null = база ещё не ответила (состояние загрузки). Прежний
     * `initialValue = emptyList()` неотличим от пустой книги: на вкладке
     * «Контакты» на секунду мигал экран «добавить контакт» с пустым списком
     * (замена владельца 2026-12-21). Экран показывает пустое состояние только
     * после первого настоящего ответа базы.
     *
     * Дополнение 2026-12-22: мерцание осталось, потому что `combine` брал
     * контакты из StateFlow-заглушки `contacts` (emptyList) и выпускал
     * «пустую книгу» раньше ответа Room. Теперь источники — холодные потоки
     * запросов через [contactChatRowsFlow]: эмиссии нет, пока не ответят обе
     * таблицы. См. ContactChatRowsFlowTest.
     */
    val contactChatRows: StateFlow<List<ContactChatRow>?> =
        contactChatRowsFlow(contactRepository.observeContacts(), chatRepository.observeChats())
            .flowOn(Dispatchers.Default)
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue = null,
            )

    init {
        // Значок VIP нужен при первом же открытии книги, а ранг собеседника
        // мог никогда не доезжать рассылкой. Кого не знаем - спрашиваем
        // адресно (дальше ограничитель в самом отправителе: раз в сутки).
        viewModelScope.launch {
            contactChatRows.collect { rows ->
                for (row in rows.orEmpty()) {
                    val node = com.vladimir.messenger.data.rank.RankWire
                        .canonicalNodeId(row.chat.contactId) ?: continue
                    runCatching {
                        if (peerRankStore.qualifiedFor(node) == null) {
                            peerRankBroadcaster.requestRank(node)
                        }
                    }
                }
            }
        }
    }

    /** Ready, sorted address-book rows; filtering by a search phrase stays in the screen. */
    val sortedContactChatRows: StateFlow<List<ContactChatRow>?> = combine(
        contactChatRows,
        sortOrder,
    ) { rows, order ->
        rows?.let { sortContactChatRows(it, order) }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null,
        )

    /**
     * Группы и каналы, куда можно позвать ИМЕННО этого человека. Те, где он уже
     * состоит (или забанен), в список не попадают — владелец 2026-12-24: «Нужно
     * чтобы нельзя было пригласить в группы которые абонент уже состоит».
     * Чтение базы уводим с главного потока: холодный поток исполняется на потоке
     * собирателя; диалог запоминает его через remember(contact.id).
     */
    // Nullable-тип потока — ради начального null в collectAsStateWithLifecycle
    // («ещё грузится»); сам поток null не отдаёт.
    fun invitableGroupsFor(contactId: String): Flow<List<InvitableGroup>?> =
        groupDao.observeInvitableFor(contactId.trim())
            .map { rows ->
                rows.map { row ->
                    InvitableGroup(
                        id = row.group.id,
                        title = row.group.title,
                        isChannel = row.group.isChannel,
                        memberCount = row.group.memberCount,
                        alreadyMember = row.peerIsMember,
                    )
                }
            }
            .flowOn(Dispatchers.IO)

    /**
     * Собрать ссылки-приглашения для выбранных групп и отдать их экрану.
     * Группы без пригласительной ссылки молча пропускаем.
     */
    fun buildGroupInvites(
        groupIds: Collection<String>,
        onReady: (List<GroupInviteRef>) -> Unit,
    ) {
        if (groupIds.isEmpty()) return
        viewModelScope.launch {
            // Короткие веб-ссылки: в чужом мессенджере кликабельны и не
            // показывают идентификаторы группы и владельца. Раунд 218:
            // с признаком «канал» - для кнопок «Вступить»/«Подписаться».
            val invites = withContext(Dispatchers.IO) {
                runCatching { groupRepository.inviteRefsFor(groupIds) }.getOrDefault(emptyList())
            }
            if (invites.isNotEmpty()) onReady(invites)
        }
    }

    /**
     * Передать приглашения отдельным служебным конвертом: получатель увидит
     * их во входящих приглашениях сообществ, а не как сообщение в личном чате.
     * Системное меню «Поделиться» остаётся для людей вне APU.
     */
    /**
     * Отправить карточку контакта выбранным адресатам одним действием и
     * показать общий итог, а не отдельное уведомление для каждого абонента.
     */
    fun sendContactCards(recipients: List<Contact>, shared: Contact) {
        if (recipients.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val result = com.vladimir.messenger.util.ContactCardSender.sendToMany(
                chatRepository = chatRepository,
                recipients = recipients.map {
                    com.vladimir.messenger.util.ContactCardRecipient(it.id, it.displayName)
                },
                sharedNodeId = shared.id,
                sharedName = shared.displayName,
                sharedUsername = shared.username,
            )
            _toast.value = if (result.failed == 0) {
                appContext.getString(R.string.sent_count, result.sent)
            } else {
                appContext.getString(R.string.sent_failed, result.sent, result.failed)
            }
        }
    }

    fun sendGroupInvites(contactId: String, contactName: String, groupIds: Collection<String>) {
        if (groupIds.isEmpty() || contactId.isBlank()) return
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                // Владелец 2026-12-24: не приглашать туда, где человек уже
                // состоит — диалог такие группы не даёт выбрать, здесь та же
                // проверка на случай, если состав изменился, пока диалог был
                // открыт.
                val invitable = groupIds.filter { groupDao.getMember(it, contactId) == null }
                if (invitable.isEmpty()) return@withContext false
                // Те же короткие https-ссылки, что и наружу: в пузыре чата
                // кликабельны только http(s), и по нажатию APU открывает их
                // сам. Раунд 218: с признаком «канал» - карточка получателя
                // показывает «Подписаться» у каналов и «Вступить» у групп.
                val invites = runCatching { groupRepository.inviteRefsFor(invitable) }
                    .getOrDefault(emptyList())
                if (invites.isEmpty()) return@withContext false
                val envelope = com.vladimir.messenger.data.group.GroupInviteRequestWire.build(invites)
                    ?: return@withContext false
                val chat = chatRepository.getOrCreateChat(contactId, contactName)
                chatRepository.sendMessage(chat.id, contactId, envelope).isSuccess
            }
            _toast.value = if (ok) {
                appContext.getString(R.string.cvm_invite_sent)
            } else {
                appContext.getString(R.string.cvm_invite_failed)
            }
        }
    }

    fun deleteContact(contactId: String) {
        viewModelScope.launch {
            contactRepository.deleteContact(contactId)
        }
    }

    private companion object {
        const val CONTACTS_PREFERENCES = "contacts_preferences"
        const val CONTACTS_SORT_KEY = "sort_order"
    }
}
