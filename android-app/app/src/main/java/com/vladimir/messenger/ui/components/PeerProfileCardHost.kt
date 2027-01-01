package com.vladimir.messenger.ui.components

// =============================================================================
// PEERPROFILECARDHOST.KT — один вход в общую карточку профиля
// =============================================================================
// Владелец, 01.01.2027 (два скриншота): в таблице лидеров карточка участника
// открывалась вообще без кнопок («Кнопка добавить в друзья потерялась»), а в
// списке «Приглашённые друзья» не было видно, кто уже VIP. Причина не в самой
// карточке: она одна на всё приложение (PeerProfileSheet), но каждый
// вызывающий сам решал, какой набор данных и действий передать — и часть
// терялась по дороге (таблица лидеров звалась без колбэков навигации).
//
// Этот хост собирает всё, что телефон уже знает о человеке, сам:
//   * VIP — из общего потока узлов-элиты (PeerRankStore.vipNodeIds);
//   * «в сети» — настоящее присутствие из адресной книги и строк чатов;
//   * сердечки и анти-рейтинг — из HeartRepository (живые счётчики + свои
//     отметки), без прослойки в экране;
//   * контакты — из PeerContactActionsViewModel (и «Написать» через него);
//   * адрес узла — копирование в буфер.
// Кнопки «Написать» и «Добавить в контакт» для чужого профиля есть ВСЕГДА:
// «Добавить» лишь серая «Уже в контактах», когда человек уже в адресной книге
// (как в группах и каналах), а не исчезает. Навигация приходит колбэками без
// значений по умолчанию — забыть её теперь не даст компилятор.
// =============================================================================

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.R
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * Узлы-элита по всему приложению: поток VIP-узлов из [PeerRankStore].
 *
 * Один источник для всех экранов: значок VIP у имени, золотое кольцо и
 * золотая карточка профиля не должны расходиться между списками.
 */
@Composable
fun rememberVipNodeIds(): Set<String> {
    val context = LocalContext.current
    val store = remember(context) {
        runCatching {
            dagger.hilt.android.EntryPointAccessors.fromApplication(
                context.applicationContext,
                com.vladimir.messenger.MainActivityEntryPoint::class.java,
            ).peerRankStore()
        }.getOrNull()
    }
    val flow = remember(store) { store?.vipNodeIds ?: flowOf(emptySet<String>()) }
    val ids by flow.collectAsStateWithLifecycle(initialValue = emptySet())
    return ids
}

/**
 * VIP ли этот узел по общему потоку. Узел сравнивается в каноническом виде:
 * конверт ранга приходит в любом регистре, а множество хранится в нижнем.
 */
fun isVipNode(nodeId: String, vipNodeIds: Set<String>): Boolean {
    if (nodeId.isBlank() || vipNodeIds.isEmpty()) return false
    val canonical = com.vladimir.messenger.data.rank.RankWire.canonicalNodeId(nodeId)
        ?: nodeId.trim().lowercase()
    return canonical in vipNodeIds
}

/** VIP ли этот узел: короткая обёртка для одной строки списка. */
@Composable
fun rememberVipNode(nodeId: String): Boolean {
    val ids = rememberVipNodeIds()
    return remember(nodeId, ids) { isVipNode(nodeId, ids) }
}

/**
 * Полная карточка профиля с данными из общих хранилищ телефона.
 *
 * Нужна там, где у экрана нет своей модели участника (таблица лидеров,
 * список приглашённых друзей): экран знает только адрес узла и имя, а всё
 * остальное — VIP, присутствие, сердечки, анти-рейтинг, контактность —
 * подставляет хост. В группах, каналах и личной переписке те же данные
 * приходят из своих моделей экрана (там есть групповые действия), и они
 * по-прежнему рисуют [PeerProfileSheet] напрямую.
 *
 * @param onOpenChat переход в личную переписку (обязателен: кнопка «Написать»
 *                   есть всегда у чужого профиля).
 * @param onAddContact переход на добавление контакта (обязателен: кнопка
 *                    «Добавить в контакт» не пропадает).
 * @param vip явное значение для своего профиля/особых случаев; null — из
 *            общего потока VIP-узлов.
 * @param isOnline явное присутствие; null — настоящее из адресной книги и чатов.
 */
@Composable
fun PeerProfileCardHost(
    nodeId: String,
    name: String,
    onDismiss: () -> Unit,
    onOpenChat: (chatId: String, contactName: String, contactId: String) -> Unit,
    onAddContact: (peerId: String, peerName: String) -> Unit,
    username: String = "",
    isSelf: Boolean = false,
    vip: Boolean? = null,
    isOnline: Boolean? = null,
    showRankLine: Boolean = false,
    rankQualified: Int? = null,
    onRename: (() -> Unit)? = null,
    onCall: (() -> Unit)? = null,
    onStoryClick: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val peerActions: PeerContactActionsViewModel =
        androidx.hilt.navigation.compose.hiltViewModel()
    val contactIds by peerActions.contactIds.collectAsStateWithLifecycle()
    val addressBook by peerActions.contacts.collectAsStateWithLifecycle()
    // Контакт сверяется без учёта регистра: идентификатор приходит то так, то
    // так (конверт, адресная книга), а человек от этого не перестаёт быть
    // контактом.
    val contactRow = remember(nodeId, addressBook) {
        addressBook.firstOrNull {
            it.id.equals(nodeId, ignoreCase = true) || it.fingerprint.equals(nodeId, ignoreCase = true)
        }
    }
    // remember зовётся всегда (не в ветке и не по короткой схеме `||`):
    // у Compose это правило, а не стиль.
    val listedAsContact = remember(nodeId, contactIds) {
        nodeId in contactIds || contactIds.any { it.equals(nodeId, ignoreCase = true) }
    }
    val knownContacts = contactRow != null || listedAsContact
    // @ник, если экран его не передал: он лежит в той же строке адресной книги.
    val shownUsername = username.ifBlank { contactRow?.username.orEmpty() }
    val hearts = remember(context) {
        runCatching {
            dagger.hilt.android.EntryPointAccessors.fromApplication(
                context.applicationContext,
                com.vladimir.messenger.MainActivityEntryPoint::class.java,
            ).heartRepository()
        }.getOrNull()
    }
    val streamVip = rememberVipNode(nodeId)
    // Свой ранг лежит не в таблице чужих рангов, а в настройках профиля:
    // в своём профиле VIP решает он (то же правило, что в личной переписке).
    val selfVip = rememberSelfVip()
    val vipResolved = vip ?: if (isSelf) selfVip else streamVip
    val presence = rememberPeerOnline(context, nodeId)
    val online = isOnline ?: presence

    val heartFlow = remember(nodeId, hearts) { hearts?.observeCount(nodeId) ?: flowOf(0) }
    val heartCount by heartFlow.collectAsStateWithLifecycle(initialValue = 0)
    val antiFlow = remember(nodeId, hearts) {
        hearts?.observeAntiState(nodeId)
            ?: flowOf(com.vladimir.messenger.data.heart.AntiRatingState())
    }
    val anti by antiFlow.collectAsStateWithLifecycle(
        initialValue = com.vladimir.messenger.data.heart.AntiRatingState(),
    )
    var heartMine by remember(nodeId) { mutableStateOf(false) }
    var antiMine by remember(nodeId) { mutableStateOf(false) }
    LaunchedEffect(nodeId, hearts) {
        heartMine = runCatching { hearts?.isMine(nodeId) ?: false }.getOrDefault(false)
        antiMine = runCatching { hearts?.isMyAntiRating(nodeId) ?: false }.getOrDefault(false)
    }

    PeerProfileSheet(
        name = name,
        contactId = nodeId,
        isOnline = online,
        username = shownUsername,
        isContact = knownContacts,
        isSelf = isSelf,
        vip = vipResolved,
        rankQualified = rankQualified,
        showRankLine = showRankLine,
        heartCount = heartCount,
        heartMine = heartMine,
        // Себе сердечко не ставится: это ровно та накрутка, от которой
        // рейтинг и защищаем.
        onHeartClick = if (!isSelf && hearts != null) {
            {
                scope.launch {
                    runCatching { hearts?.toggle(nodeId) }
                        .onSuccess { mine -> heartMine = mine == true }
                }
            }
        } else {
            null
        },
        antiRatingCount = anti.total,
        antiRatingWarning = anti.warning,
        antiRatingUntilMs = anti.warningUntilMs,
        antiRatingMine = antiMine,
        onAntiRatingClick = if (!isSelf && hearts != null) {
            {
                scope.launch {
                    runCatching { hearts?.toggleAntiRating(nodeId) }
                        .onSuccess { mine -> antiMine = mine == true }
                }
            }
        } else {
            null
        },
        // Таблица лидеров и приглашённые — место знакомства: писать можно и
        // не контакту, поэтому кнопка «Написать» живая всегда.
        messageEnabled = true,
        onMessage = if (!isSelf) {
            {
                peerActions.openChat(nodeId, name) { chat ->
                    onOpenChat(chat.id, chat.contactName, chat.contactId)
                }
            }
        } else {
            null
        },
        // Кнопка «Добавить в контакт» не пропадает и у того, кто уже в
        // адресной книге: она просто серая «Уже в контактах» (как в группах).
        onAddContact = if (!isSelf) {
            { onAddContact(nodeId, name) }
        } else {
            null
        },
        onRename = onRename,
        onCall = onCall,
        onStoryClick = onStoryClick,
        onCopyId = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.grp_node), nodeId))
            Toast.makeText(context, context.getString(R.string.toast_copied), Toast.LENGTH_SHORT).show()
        },
        onDismiss = onDismiss,
    )
}
