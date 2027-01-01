package com.vladimir.messenger.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.R
import com.vladimir.messenger.data.heartgame.HeartGameStore
import com.vladimir.messenger.data.file.FileTransferRankPolicy
import com.vladimir.messenger.data.rank.RankProgressPolicy
import com.vladimir.messenger.data.referral.ReferralRankStore
import com.vladimir.messenger.ui.theme.LocalAppDarkTheme
import com.vladimir.messenger.data.heartgame.HeartGameWire
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Цвета счётчика сердечек поверх обоев: внутри светлых пузырей текст тёмный,
 * а на главной и в списке настроек счётчик стоит прямо на обоях — в тёмной
 * теме тёмный текст там пропадал. Поэтому цвет выбирается по теме.
 */
@Composable
private fun heartWallpaperTextColor(): Color =
    if (LocalAppDarkTheme.current) Color(0xFFE6E4F8) else ApuBubbleTextColor

@Composable
private fun heartWallpaperMutedColor(): Color =
    if (LocalAppDarkTheme.current) Color(0xFFB7B2D8) else ApuBubbleMutedColor

@Composable
private fun heartWallpaperAccentColor(): Color =
    if (LocalAppDarkTheme.current) Color(0xFFF0C96A) else ApuBubbleAccentColor

@Composable
fun HeartGameCounter(onlyWhenEnabled: Boolean = false, onClick: (() -> Unit)? = null) {
    val context = LocalContext.current
    val revision by HeartGameStore.revision.collectAsStateWithLifecycle()
    val ready by com.vladimir.messenger.service.CoreStatus.ready.collectAsStateWithLifecycle()
    val id = remember(ready, revision) { HeartGameStore.ownId() }
    val enabled = remember(id, revision) { id?.let { HeartGameStore.enabled(context, it) } ?: false }
    var place by remember(id) { mutableStateOf<Int?>(null) }
    val you = stringResource(R.string.heart_game_you)
    // `ready` в ключах: подпись личности встаёт вместе с ядром, и до этого
    // места не посчитать. Раньше пересчёта после готовности ядра не было, и
    // «место №—» оставалось на экране до перезапуска.
    LaunchedEffect(id, revision, you, ready) {
        place = null
        val account = id ?: return@LaunchedEffect
        place = HeartGameStore.ownPlace(context, account, you)
    }
    val account = id ?: return
    if (onlyWhenEnabled && !enabled) return
    val count = remember(account, revision) { HeartGameStore.score(context, account) }
    // Владелец, скриншот 01.01.2027: «Когда нажимаешь на количество сердечек то
    // тоже должно открываться "Лидеры по сердечкам"». Весь счётчик — сердечко,
    // число и место в таблице — открывает ту же таблицу, что и кнопка ниже.
    Column(
        Modifier.padding(top = 8.dp).then(
            if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Default.Favorite, null, tint = Color(0xFFFF537F), modifier = Modifier.size(20.dp))
            Text(count.toString(), fontWeight = FontWeight.Bold, color = heartWallpaperAccentColor())
            Text(stringResource(R.string.heart_game_points), style = MaterialTheme.typography.labelMedium,
                color = heartWallpaperTextColor())
        }
        Text(stringResource(R.string.heart_game_my_place_short, place?.toString() ?: "—"),
            style = MaterialTheme.typography.labelSmall, color = heartWallpaperMutedColor())
    }
}

@Composable
fun HeartGameHeaderStatus(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val context = LocalContext.current
    val revision by HeartGameStore.revision.collectAsStateWithLifecycle()
    val ready by com.vladimir.messenger.service.CoreStatus.ready.collectAsStateWithLifecycle()
    val id = remember(ready, revision) { if (ready) HeartGameStore.ownId() else null } ?: return
    val enabled = remember(id, revision) { HeartGameStore.enabled(context, id) }
    val score = remember(id, revision) { HeartGameStore.score(context, id) }
    var place by remember(id) { mutableStateOf<Int?>(null) }
    val you = stringResource(R.string.heart_game_you)
    // `ready` в ключах: без подписи личности (она встаёт вместе с ядром) место
    // не считалось вовсе, и в шапке навсегда оставалось «место №—».
    LaunchedEffect(id, revision, you, enabled, ready) {
        place = null
        if (!enabled) return@LaunchedEffect
        place = HeartGameStore.ownPlace(context, id, you)
    }
    if (!enabled) return
    Row(
        modifier.then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(Icons.Default.Favorite, null, tint = Color(0xFFE0245E), modifier = Modifier.size(13.dp))
        // Шапка теперь всегда на светлом пузыре (задача 61), поэтому статус
        // красится пузырными чернилами, а не обоями (задача 62): обоинный
        // почти-белый цвет в тёмной теме замывал счёт и место.
        Text(score.toString(), style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold, color = ApuBubbleTextColor)
        Text("·", style = MaterialTheme.typography.labelSmall, color = ApuBubbleMutedColor)
        Text(stringResource(R.string.heart_game_header_place, place?.toString() ?: "—"),
            style = MaterialTheme.typography.labelSmall, color = ApuBubbleMutedColor, maxLines = 1)
    }
}

@Composable
fun HeartGameSettings(
    onOpenRanks: (() -> Unit)? = null,
    /** Перейти в личную переписку из карточки участника таблицы лидеров. */
    onOpenChat: ((chatId: String, contactName: String, contactId: String) -> Unit)? = null,
    /** Добавить участника в друзья из карточки (где есть навигация). */
    onAddContact: ((peerId: String, peerName: String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val revision by HeartGameStore.revision.collectAsStateWithLifecycle()
    val ready by com.vladimir.messenger.service.CoreStatus.ready.collectAsStateWithLifecycle()
    val id = remember(ready, revision) { HeartGameStore.ownId() }
    val enabled = remember(id, revision) { id?.let { HeartGameStore.enabled(context, it) } ?: false }
    val rankRevision by ReferralRankStore.changes.collectAsStateWithLifecycle()
    val account = id
    val gameScore = remember(account, revision) {
        account?.let { HeartGameStore.score(context, it) } ?: 0L
    }
    val qualified = remember(account, revision, rankRevision) {
        ReferralRankStore.qualifiedDirectCount(context)
    }
    val earnedInvites = remember(rankRevision) {
        ReferralRankStore.earnedDirectCount(context)
    }
    val promoBonus = remember(rankRevision) { com.vladimir.messenger.data.referral.PromoCodes.bonus(context) }
    val currentRank = remember(qualified) { FileTransferRankPolicy.entitlement(qualified) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var showBoard by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var refreshResult by remember {
        mutableStateOf<com.vladimir.messenger.data.heartgame.HeartGameNetwork.RefreshResult?>(null)
    }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.heart_game_title), Modifier.weight(1f), fontWeight = FontWeight.Bold)
            ApuPremiumSwitch(enabled, onCheckedChange = { value ->
                val account = id
                if (!busy && account != null) {
                    busy = true
                    scope.launch {
                        try { if (!HeartGameStore.setEnabled(context, account, value))
                            Toast.makeText(context, R.string.heart_game_save_error, Toast.LENGTH_SHORT).show()
                        } finally { busy = false }
                    }
                }
            }, enabled = !busy && id != null)
        }
        Text(stringResource(R.string.heart_game_hint), style = MaterialTheme.typography.bodySmall)
        HintBubble {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.EmojiEvents, contentDescription = null,
                        tint = ApuBubbleAccentColor, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.heart_game_rank_summary, currentRank.rankName, qualified),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(stringResource(R.string.heart_game_rank_rule), style = MaterialTheme.typography.bodySmall)
                Text(
                    stringResource(R.string.heart_game_invite_rule),
                    style = MaterialTheme.typography.bodySmall,
                    color = ApuBubbleMutedColor,
                )
                Text(
                    stringResource(
                        R.string.heart_game_rank_progress,
                        gameScore,
                        RankProgressPolicy.heartsToNextRank(gameScore),
                        earnedInvites,
                        promoBonus,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = ApuBubbleMutedColor,
                )
                if (onOpenRanks != null) {
                    ApuTextAction(
                        label = stringResource(R.string.heart_game_open_ranks),
                        onClick = onOpenRanks,
                    )
                }
            }
        }
        HeartGameCounter(onClick = { showBoard = true })
        ApuTextAction(
            label = stringResource(if (refreshing) R.string.heart_game_refresh_working else R.string.heart_game_refresh),
            enabled = !refreshing && id != null,
            onClick = {
                refreshing = true
                scope.launch {
                    try {
                        val network = dagger.hilt.android.EntryPointAccessors.fromApplication(
                            context.applicationContext,
                            com.vladimir.messenger.MainActivityEntryPoint::class.java,
                        ).heartGameNetwork()
                        refreshResult = network.refreshWithOnlinePeers()
                    } catch (_: Exception) {
                        refreshResult = com.vladimir.messenger.data.heartgame.HeartGameNetwork
                            .RefreshResult(false, 0, 0, 0)
                    } finally { refreshing = false }
                }
            })
        Text(stringResource(R.string.heart_game_refresh_hint), style = MaterialTheme.typography.bodySmall)
        refreshResult?.let { result ->
            Text(
                when {
                    !result.ready -> stringResource(R.string.heart_game_refresh_not_ready)
                    result.targets == 0 -> stringResource(R.string.heart_game_refresh_none_online)
                    else -> stringResource(R.string.heart_game_refresh_done,
                        result.online, result.targets, result.sentScore, result.sentRequests)
                },
                style = MaterialTheme.typography.labelSmall)
        }
        ApuTextAction(label = stringResource(R.string.heart_game_leaders), onClick = { showBoard = true })
    }
    if (showBoard) HeartGameLeaderboardDialog(id, onOpenChat = onOpenChat, onAddContact = onAddContact) { showBoard = false }
}

@Composable
fun HeartGameLeaderboardDialog(
    id: String?,
    /** Перейти в личную переписку из карточки участника (где есть навигация). */
    onOpenChat: ((chatId: String, contactName: String, contactId: String) -> Unit)? = null,
    /** Добавить участника в друзья из карточки (где есть навигация). */
    onAddContact: ((peerId: String, peerName: String) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val revision by HeartGameStore.revision.collectAsStateWithLifecycle()
    var entries by remember(id) { mutableStateOf<List<HeartGameWire.Row>>(emptyList()) }
    var ownKey by remember(id) { mutableStateOf("local:$id") }
    var loading by remember(id) { mutableStateOf(true) }
    var failed by remember(id) { mutableStateOf(false) }
    val you = stringResource(R.string.heart_game_you)
    val boardContacts = rememberBoardContacts(context)
    var profilePeer by remember(id) { mutableStateOf<HeartGameWire.Entry?>(null) }
    // contactNames в ключах: адресная книга приходит асинхронно, и без неё
    // первая сборка таблицы показала бы короткие обозначения узлов вместо имён.
    LaunchedEffect(id, revision, you, boardContacts) {
        if (id == null) { loading = false; return@LaunchedEffect }
        try {
            ownKey = HeartGameStore.ownKeyId(context) ?: "local:$id"
            val own = HeartGameWire.Entry(id, you, HeartGameStore.score(context, id), System.currentTimeMillis(), "", ownKey)
            // Одна строка на участника: у одного человека может быть несколько
            // ключей подписи (телефон, компьютер, переустановка), и таблица
            // раньше показывала его дважды подряд (скриншот владельца 28.10).
            //
            // Имя подставляется ДО склейки: у результата с сердечками всегда
            // есть имя - подписанное, из адресной книги или короткое
            // обозначение узла. Строки без имени в таблице нет (владелец,
            // 29.10: «Без имени вообще такого не должно быть»).
            entries = HeartGameWire.table(
                (HeartGameStore.board(context, id).filter { it.keyId != ownKey } + own)
                    .map { entry ->
                        entry.copy(
                            name = if (entry.keyId == ownKey) you
                            else HeartGameWire.displayName(entry, boardContacts[entry.nodeId.trim().lowercase()]?.displayName?.trim()),
                        )
                    },
                ownKey,
            )
            failed = false
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        finally { loading = false }
    }
    val ownIndex = entries.indexOfFirst { it.entry.keyId == ownKey }
    val ownPlace = ownIndex + 1
    val mergedAny = entries.any { it.merged > 1 }
    val rows: List<Pair<Int, HeartGameWire.Row>> =
        if (ownIndex < 100) entries.take(100).mapIndexed { i, e -> (i + 1) to e }
        else entries.take(99).mapIndexed { i, e -> (i + 1) to e } + (100 to entries[ownIndex])
    val listHeight = (LocalConfiguration.current.screenHeightDp * 0.45f).coerceIn(200f, 420f).dp
    ApuSettingsDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.heart_game_leaders)) },
        confirmButton = { ApuTextAction(stringResource(R.string.heart_game_close), onClick = onDismiss) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.heart_game_board_hint), style = MaterialTheme.typography.bodySmall)
                // Пояснение появляется только когда склейка действительно была:
                // иначе строка вводила бы в заблуждение тех, у кого дублей нет.
                if (mergedAny) {
                    Text(stringResource(R.string.heart_game_board_merged), style = MaterialTheme.typography.labelSmall)
                }
                if (loading) ApuPremiumSpinner()
                if (failed) Text(stringResource(R.string.heart_game_save_error))
                if (!loading && entries.none { it.entry.keyId != ownKey }) Text(stringResource(R.string.heart_game_empty))
                // Таблица на 100 мест. Если вы ниже 100-го, вы занимаете 100-ю строку
                // с настоящим местом в подписи. Лента прокручивается внутри окна.
                if (rows.isNotEmpty()) {
                    LazyColumn(Modifier.fillMaxWidth().height(listHeight), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(rows, key = { it.first }) { (place, row) ->
                            val entry = row.entry
                            val isMe = entry.keyId == ownKey
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                // Тап по строке — профиль участника (владелец 2026-12-22:
                                // «из этого списка тоже можно было переходить в профиль участника»).
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { profilePeer = entry },
                            ) {
                                Text("$place", modifier = Modifier.width(36.dp), fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.End)
                                if (place <= 3) Icon(Icons.Default.EmojiEvents, stringResource(R.string.heart_game_place, place),
                                    tint = listOf(Color(0xFFD9A329), Color(0xFF8B9CAD), Color(0xFFB77942))[place - 1],
                                    modifier = Modifier.size(22.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        entry.name,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    if (isMe) {
                                        Text(stringResource(R.string.heart_game_you_place, ownPlace),
                                            style = MaterialTheme.typography.labelSmall, color = ApuBubbleAccentColor)
                                    } else {
                                        Text(
                                            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                                                .format(Date(entry.updated)),
                                            style = MaterialTheme.typography.labelSmall,
                                        )
                                    }
                                }
                                Icon(Icons.Default.Favorite, null, tint = Color(0xFFFF537F), modifier = Modifier.size(16.dp))
                                Text(entry.score.toString(), fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        })

    // Профиль участника поверх таблицы: тап по строке списка (владелец
    // 2026-12-22: «из этого списка тоже можно было переходить в профиль
    // участника»).
    profilePeer?.let { entry ->
        HeartGamePeerProfileCard(
            entry = entry,
            isMe = entry.keyId == ownKey,
            onOpenChat = onOpenChat?.let { navigate ->
                { chatId: String, contactName: String, contactId: String ->
                    profilePeer = null
                    onDismiss()
                    navigate(chatId, contactName, contactId)
                }
            },
            onAddContact = onAddContact?.let { add ->
                { peerId: String, peerName: String ->
                    profilePeer = null
                    onDismiss()
                    add(peerId, peerName)
                }
            },
            onDismiss = { profilePeer = null },
        )
    }
}

/**
 * Профиль участника таблицы лидеров — открывается тапом по строке списка.
 * Та же карточка, что из групп и переписки: сердечко профиля, копирование
 * узла, личная переписка. Показывает то, что телефон уже знает; сеть не
 * опрашивается.
 */
@Composable
private fun HeartGamePeerProfileCard(
    entry: HeartGameWire.Entry,
    isMe: Boolean,
    onOpenChat: ((chatId: String, contactName: String, contactId: String) -> Unit)?,
    onAddContact: ((peerId: String, peerName: String) -> Unit)?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val peerActions: PeerContactActionsViewModel = androidx.hilt.navigation.compose.hiltViewModel()
    val contactIds by peerActions.contactIds.collectAsStateWithLifecycle()
    val hearts = remember(context) {
        runCatching {
            dagger.hilt.android.EntryPointAccessors.fromApplication(
                context.applicationContext,
                com.vladimir.messenger.MainActivityEntryPoint::class.java,
            ).heartRepository()
        }.getOrNull()
    }
    val nodeId = entry.nodeId
    val heartCountFlow = remember(nodeId, hearts) {
        hearts?.observeCount(nodeId) ?: kotlinx.coroutines.flow.flowOf(0)
    }
    val heartCount by heartCountFlow.collectAsStateWithLifecycle(initialValue = 0)
    var heartMine by remember(nodeId) { mutableStateOf(false) }
    LaunchedEffect(nodeId, hearts) {
        heartMine = runCatching { hearts?.isMine(nodeId) ?: false }.getOrDefault(false)
    }
    PeerProfileSheet(
        name = entry.name,
        contactId = nodeId,
        // Настоящее присутствие: то, что телефон знает (владелец 2026-12-22:
        // «показывает что он в сети хотя он не в сети»).
        isOnline = rememberPeerOnline(context, nodeId),
        isContact = nodeId in contactIds,
        isSelf = isMe,
        heartCount = heartCount,
        heartMine = heartMine,
        onHeartClick = if (!isMe && hearts != null) {
            {
                scope.launch {
                    runCatching { hearts.toggle(nodeId) }.onSuccess { heartMine = it }
                }
            }
        } else {
            null
        },
        // Таблица лидеров — место знакомства: писать можно и не контакту.
        messageEnabled = true,
        onMessage = if (!isMe && onOpenChat != null) {
            {
                peerActions.openChat(nodeId, entry.name) { chat ->
                    onOpenChat(chat.id, chat.contactName, chat.contactId)
                }
            }
        } else {
            null
        },
        onAddContact = if (!isMe && onAddContact != null) {
            {
                onAddContact(nodeId, entry.name)
            }
        } else {
            null
        },
        onCopyId = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.grp_node), nodeId))
            Toast.makeText(context, context.getString(R.string.toast_copied), Toast.LENGTH_SHORT).show()
        },
        onDismiss = onDismiss,
    )
}

/**
 * Контакты адресной книги по каноничному узлу (вместо прежней карты имён:
 * карточке участника нужны и имя, и присутствие).
 *
 * В подписанной записи счёта имя приходит от клиента и может быть пустым
 * (профиль без имени, старая версия, сброс профиля). Показывать вместо него
 * слово-заглушку нельзя: это читается как ник несуществующего человека
 * (жалоба владельца 29.10.2026). Адресная книга знает настоящее имя по узлу,
 * поэтому пустое имя подменяем им, а записи-заглушки («Contact a1b2…») не
 * используем - они не лучше пустоты. В карту попадают только контакты с
 * настоящими именами; показ имени - через HeartGameWire.displayName.
 *
 * Сеть и ядро не нужны: читаются только контакты этого телефона.
 */
@Composable
private fun rememberBoardContacts(
    context: android.content.Context,
): Map<String, com.vladimir.messenger.domain.model.Contact> {
    val repository = remember(context) {
        runCatching {
            dagger.hilt.android.EntryPointAccessors.fromApplication(
                context.applicationContext,
                com.vladimir.messenger.MainActivityEntryPoint::class.java,
            ).contactRepository()
        }.getOrNull()
    }
    val flow = remember(context, repository) { repository?.observeContacts() }
    // Без репозитория (теоретически возможно в тестовой сборке) остаётся
    // пустой список: таблица тогда честно показывает «Без имени».
    val fallback = remember { mutableStateOf(emptyList<com.vladimir.messenger.domain.model.Contact>()) }
    val contacts by if (flow != null) {
        flow.collectAsStateWithLifecycle(initialValue = emptyList())
    } else {
        fallback
    }
    return remember(contacts, repository) {
        val byNode = mutableMapOf<String, com.vladimir.messenger.domain.model.Contact>()
        if (repository != null) {
            for (contact in contacts) {
                if (!repository.isRealName(contact.displayName)) continue
                val node = com.vladimir.messenger.data.rank.RankWire.canonicalNodeId(contact.id) ?: continue
                byNode[node] = contact
            }
        }
        byNode
    }
}
