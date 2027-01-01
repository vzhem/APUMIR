package com.vladimir.messenger.ui.screens.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.R
import com.vladimir.messenger.data.rank.RankWire
import com.vladimir.messenger.data.referral.ReferralAttributionStore
import com.vladimir.messenger.ui.components.ApuSettingsDivider
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuTextAction
import com.vladimir.messenger.ui.components.ApuVipBadge
import com.vladimir.messenger.ui.components.HintBubbleMutedColor
import com.vladimir.messenger.ui.components.PeerProfileCardHost
import com.vladimir.messenger.ui.components.apuVipNameStyle
import com.vladimir.messenger.ui.components.isVipNode
import com.vladimir.messenger.ui.components.rememberVipNodeIds
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.flowOf

/**
 * Строка «Подтверждённых друзей: N» на карточке ранга (задача 65): тап
 * открывает список, кого пригласили и когда зачли. Имена берутся из адресной
 * книги по nodeId; кого в контактах нет — показываем короткий адрес узла.
 * Даты у приглашений до этой версии не велись — честно помечаем сноской.
 */
@Composable
internal fun ConfirmedFriendsCountText(
    earned: Int,
    onOpenPeerChat: (chatId: String, contactName: String, contactId: String) -> Unit,
    onAddPeerContact: (peerId: String, peerName: String) -> Unit,
) {
    var showList by remember { mutableStateOf(false) }
    var profile by remember { mutableStateOf<ConfirmedFriendProfile?>(null) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.clickable { showList = true },
    ) {
        Text(
            stringResource(R.string.rank_confirmed_friends, earned),
            style = MaterialTheme.typography.bodySmall,
            color = HintBubbleMutedColor,
        )
        Icon(
            Icons.Default.ChevronRight,
            contentDescription = null,
            tint = HintBubbleMutedColor,
            modifier = Modifier.size(16.dp),
        )
    }
    if (showList) {
        ConfirmedFriendsDialog(
            onDismiss = { showList = false },
            // Тап по нику: список закрываем, открываем профиль (задача 66).
            onOpenProfile = {
                showList = false
                profile = it
            },
        )
    }
    val target = profile
    if (target != null) {
        // Полная карточка (задача 67) — та же, что в таблице лидеров, группах
        // и переписке: VIP, присутствие, сердечки, анти-рейтинг, «Написать» и
        // «Добавить в контакт» собирает общий хост (владелец, 01.01.2027:
        // «Нужно чтобы общая была и ничего не терялось»). «Добавить» больше
        // не исчезает у того, кто уже в контактах: кнопка серая «Уже в
        // контактах», как в группах и каналах.
        PeerProfileCardHost(
            nodeId = target.nodeId,
            name = target.name,
            username = target.username,
            onDismiss = { profile = null },
            onOpenChat = { chatId, contactName, contactId ->
                profile = null
                onOpenPeerChat(chatId, contactName, contactId)
            },
            onAddContact = { peerId, peerName ->
                profile = null
                onAddPeerContact(peerId, peerName)
            },
        )
    }
}

/** Кого открываем в профиле из списка приглашённых (задача 66). */
private data class ConfirmedFriendProfile(
    val nodeId: String,
    val name: String,
    val username: String,
)

@Composable
private fun ConfirmedFriendsDialog(
    onDismiss: () -> Unit,
    onOpenProfile: (ConfirmedFriendProfile) -> Unit,
) {
    val context = LocalContext.current
    val invitees = remember { ReferralAttributionStore.creditedInvitees(context) }
    val creditedAt = remember { ReferralAttributionStore.creditedAt(context) }
    val repository = remember(context) {
        runCatching {
            dagger.hilt.android.EntryPointAccessors.fromApplication(
                context.applicationContext,
                com.vladimir.messenger.MainActivityEntryPoint::class.java,
            ).contactRepository()
        }.getOrNull()
    }
    val contactsFlow = remember(repository) {
        repository?.observeContacts()
            ?: flowOf(emptyList<com.vladimir.messenger.domain.model.Contact>())
    }
    val contacts by contactsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val contactById = remember(contacts) {
        contacts.associate {
            (RankWire.canonicalNodeId(it.id) ?: it.id.trim().lowercase()) to it
        }
    }
    // Кто из приглашённых уже VIP: тот же общий поток узлов-элиты, что и в
    // списке чатов (владелец, скриншот 01.01.2027: «в этой карточке было
    // видно кто уже VIP»).
    val vipNodeIds = rememberVipNodeIds()
    val dateFormat = remember { SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()) }
    // Свежие зачёты сверху; записи без даты — после них.
    val sorted = remember(invitees, creditedAt) {
        invitees.sortedByDescending { creditedAt[it] ?: 0L }
    }
    val hasUndated = sorted.any { creditedAt[it] == null }
    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rank_confirmed_friends_title)) },
        text = {
            if (sorted.isEmpty()) {
                Text(stringResource(R.string.rank_confirmed_friends_empty))
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        items(sorted, key = { it }) { invitee ->
                            val contact = contactById[invitee]
                            val displayName = contact?.displayName?.ifBlank { null } ?: shortNodeId(invitee)
                            val isVip = isVipNode(invitee, vipNodeIds)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onOpenProfile(
                                            ConfirmedFriendProfile(
                                                nodeId = invitee,
                                                name = displayName,
                                                username = contact?.username.orEmpty(),
                                            )
                                        )
                                    }
                                    .padding(vertical = 6.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    // Знак VIP стоит рядом с именем, а не вместо
                                    // него: имя должно читаться в первую очередь.
                                    Text(
                                        displayName,
                                        fontWeight = FontWeight.Bold,
                                        // База — тот же стиль, что и у обычной строки
                                        // (LocalTextStyle), VIP лишь добавляет золото.
                                        style = apuVipNameStyle(LocalTextStyle.current, isVip),
                                        color = if (isVip) Color(0xFF8A5F00) else Color.Unspecified,
                                    )
                                    if (isVip) {
                                        Spacer(Modifier.width(6.dp))
                                        ApuVipBadge(compact = true)
                                    }
                                }
                                val at = creditedAt[invitee]
                                if (at != null) {
                                    Text(
                                        stringResource(
                                            R.string.rank_confirmed_at,
                                            dateFormat.format(Date(at)),
                                        ),
                                        color = HintBubbleMutedColor,
                                    )
                                }
                            }
                            ApuSettingsDivider()
                        }
                    }
                    if (hasUndated) {
                        Text(
                            stringResource(R.string.rank_confirmed_dates_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = HintBubbleMutedColor,
                        )
                    }
                }
            }
        },
        confirmButton = {
            ApuTextAction(label = stringResource(R.string.action_close), onClick = onDismiss)
        },
    )
}

/** Короткий вид адреса узла, когда имени в адресной книге нет. */
private fun shortNodeId(nodeId: String): String =
    if (nodeId.length > 12) nodeId.take(8) + "…" + nodeId.takeLast(4) else nodeId
