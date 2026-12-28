package com.vladimir.messenger.ui.components

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.MainActivity
import com.vladimir.messenger.R
import com.vladimir.messenger.data.group.GroupInviteRequestWire
import com.vladimir.messenger.data.group.GroupRepository
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.dao.InvitableGroupForPeer
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.repository.ChatRepository
import com.vladimir.messenger.service.NotificationHelper
import com.vladimir.messenger.ui.screens.chat.MAX_CHAT_COMMUNITY_INVITES
import com.vladimir.messenger.ui.screens.chat.toggleCommunitySelection
import com.vladimir.messenger.util.OwnInvite
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import javax.inject.Inject

/**
 * Общие группы и каналы с собеседником — владелец 2026-12-24: «нужно в
 * профиле сделать чтобы можно было видеть в каких общих группах или каналах
 * мы состоим… добавить кнопку через которую можно было зайти и посмотреть
 * общий список групп и каналов в котором я и он состоим одновременно».
 *
 * Только то, что телефон уже знает: список моих групп лежит в базе, состав
 * каждой группы — тоже. Сетевых запросов нет.
 */
@HiltViewModel
internal class PeerCommonGroupsViewModel @Inject constructor(
    private val groupDao: GroupDao,
    private val chatRepository: ChatRepository,
    private val groupRepository: GroupRepository,
) : ViewModel() {

    /**
     * Группы и каналы, где мы состоим одновременно: я — активный участник
     * (isLeft = 0 и сам не забанен), собеседник — активный участник.
     * Nullable-тип потока — ради начального null в collectAsStateWithLifecycle
     * («ещё грузится»); сам поток null не отдаёт.
     */
    fun commonWith(myNodeId: String, peerId: String): Flow<List<GroupEntity>?> =
        groupDao.observeCommonWith(myNodeId.trim(), peerId.trim()).flowOn(Dispatchers.IO)

    /**
     * Мои группы и каналы, куда можно позвать этого человека: строки с
     * peerIsMember = true («уже состоит») диалог показывает серыми.
     */
    fun invitableFor(peerId: String): Flow<List<InvitableGroupForPeer>?> =
        groupDao.observeInvitableFor(peerId.trim()).flowOn(Dispatchers.IO)

    /**
     * Пригласить человека в выбранные сообщества — тем же конвертом, что
     * «Пригласить в группу» из контактов: получатель видит карточки
     * «Вступить»/«Подписаться». Чат создаётся, если его ещё нет. Группы,
     * где человек уже состоит, молча пропускаются — состав мог измениться,
     * пока диалог был открыт.
     */
    fun sendInvites(
        contactId: String,
        contactName: String,
        ids: List<String>,
        onResult: (Boolean) -> Unit,
    ) {
        if (ids.isEmpty() || contactId.isBlank()) {
            onResult(false)
            return
        }
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                val invitable = ids.filter { groupDao.getMember(it, contactId) == null }
                if (invitable.isEmpty()) return@withContext false
                val invites = runCatching { groupRepository.inviteRefsFor(invitable) }
                    .getOrDefault(emptyList())
                if (invites.isEmpty()) return@withContext false
                val envelope = GroupInviteRequestWire.build(invites) ?: return@withContext false
                val chat = chatRepository.getOrCreateChat(contactId, contactName)
                chatRepository.sendMessage(chat.id, contactId, envelope).isSuccess
            }
            onResult(ok)
        }
    }
}

/**
 * Кнопка «Общие группы и каналы» в карточке профиля: с числом общих, если
 * они есть, и со списком по нажатию. В своём профиле кнопки нет.
 *
 * [onBeforeNavigate] закрывает карточку профиля, когда человек нажал строку
 * списка и мы уходим в группу или канал (владелец 2026-12-24: «чтобы когда
 * нажимаешь на группу или канал чтобы переходил в группу или канал»).
 */
@Composable
internal fun PeerCommonGroupsButton(
    contactId: String,
    contactName: String,
    isSelf: Boolean,
    onBeforeNavigate: () -> Unit = {},
) {
    if (isSelf || contactId.isBlank()) return
    val vm: PeerCommonGroupsViewModel = hiltViewModel()
    val context = LocalContext.current
    val myNodeId = remember { OwnInvite.nodeId(context) }
    val groups by remember(contactId) { vm.commonWith(myNodeId, contactId) }
        .collectAsStateWithLifecycle<List<GroupEntity>?>(null)
    var open by remember { mutableStateOf(false) }
    var inviteOpen by remember { mutableStateOf(false) }

    Spacer(Modifier.height(10.dp))
    ApuPremiumContentButton(
        onClick = { open = true },
        modifier = Modifier.fillMaxWidth(),
        style = DiagnosticsActionStyle.GLASS,
    ) {
        Icon(Icons.Default.Group, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(5.dp))
        val count = groups?.size ?: 0
        Text(
            if (count > 0) {
                stringResource(R.string.pps_common_groups_count, count)
            } else {
                stringResource(R.string.pps_common_groups)
            },
            maxLines = 2,
        )
    }

    if (open) {
        ApuSettingsDialog(
            onDismissRequest = { open = false },
            title = { Text(stringResource(R.string.pps_common_groups)) },
            text = {
                val list = groups
                when {
                    list == null -> Text(stringResource(R.string.chat_invite_loading))
                    list.isEmpty() -> Text(
                        stringResource(R.string.pps_common_groups_empty),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                        items(list, key = { it.id }) { group ->
                            // Владелец 2026-12-24: «чтобы когда нажимаешь на
                            // группу или канал чтобы переходил в группу или
                            // канал». Список и профиль закрываются, экран
                            // группы или канала открывается поверх.
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable {
                                        open = false
                                        onBeforeNavigate()
                                        openCommunity(context, group.id)
                                    }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        group.title.ifBlank {
                                            stringResource(if (group.isChannel) R.string.contacts_channel else R.string.contacts_group)
                                        },
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = ApuBubbleTextColor,
                                    )
                                    Text(
                                        (if (group.isChannel) stringResource(R.string.contacts_channel) else stringResource(R.string.contacts_group)) +
                                            " • " + stringResource(R.string.contacts_members_tpl, group.memberCount),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ApuBubbleMutedColor,
                                    )
                                }
                                Icon(
                                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = ApuBubbleMutedColor,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
                // Владелец 2026-12-24: «Нужно добавить кнопку пригласить в
                // сообщество» — и когда общих нет, и когда они есть.
                Spacer(Modifier.height(10.dp))
                ApuPremiumContentButton(
                    onClick = { open = false; inviteOpen = true },
                    modifier = Modifier.fillMaxWidth(),
                    style = DiagnosticsActionStyle.PRIMARY,
                ) {
                    Icon(Icons.Default.GroupAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(stringResource(R.string.pps_invite_community), maxLines = 2)
                }
            },
            confirmButton = {
                ApuTextAction(label = stringResource(R.string.action_close), onClick = { open = false })
            },
        )
    }

    if (inviteOpen) {
        ProfileCommunityInviteDialog(
            peerId = contactId,
            peerName = contactName,
            onDismiss = { inviteOpen = false },
        )
    }
}

/**
 * Выбор сообществ для приглашения человека из карточки профиля: мои группы
 * и каналы со ссылкой-приглашением, «уже состоит» — серые и не выбираются.
 */
@Composable
private fun ProfileCommunityInviteDialog(
    peerId: String,
    peerName: String,
    onDismiss: () -> Unit,
) {
    val vm: PeerCommonGroupsViewModel = hiltViewModel()
    val context = LocalContext.current
    val groups by remember(peerId) { vm.invitableFor(peerId) }
        .collectAsStateWithLifecycle<List<InvitableGroupForPeer>?>(null)
    var selected by remember { mutableStateOf(emptyList<String>()) }
    var sending by remember { mutableStateOf(false) }

    ApuSettingsDialog(
        onDismissRequest = { if (!sending) onDismiss() },
        title = { Text(stringResource(R.string.pps_invite_community)) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.chat_invite_selection_count, selected.size, MAX_CHAT_COMMUNITY_INVITES),
                    modifier = Modifier.padding(vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
                val list = groups
                when {
                    list == null -> Text(stringResource(R.string.chat_invite_loading))
                    list.isEmpty() -> Text(
                        stringResource(R.string.contacts_no_invite_groups),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                        items(list, key = { it.group.id }) { row ->
                            val group = row.group
                            val member = row.peerIsMember
                            // Уже состоит — серая галочка, а не пустой квадрат (v653).
                            val checked = member || group.id in selected
                            val enabled = !sending && !member &&
                                (checked || selected.size < MAX_CHAT_COMMUNITY_INVITES)
                            val toggle = { if (!member) selected = toggleCommunitySelection(selected, group.id) }
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .clickable(enabled = enabled, onClick = toggle)
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ApuPremiumCheckbox(checked, { toggle() }, enabled = enabled)
                                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                                    Text(
                                        group.title.ifBlank {
                                            stringResource(if (group.isChannel) R.string.contacts_channel else R.string.contacts_group)
                                        },
                                        color = if (member) ApuBubbleMutedColor else ApuBubbleTextColor,
                                    )
                                    Text(
                                        if (member) {
                                            stringResource(R.string.chat_invite_already_member)
                                        } else {
                                            stringResource(if (group.isChannel) R.string.contacts_channel else R.string.contacts_group) +
                                                " • " + stringResource(R.string.contacts_members_tpl, group.memberCount)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ApuBubbleMutedColor,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            ApuTextAction(
                label = stringResource(R.string.contacts_send_in_apu),
                enabled = !sending && selected.isNotEmpty(),
                onClick = {
                    sending = true
                    vm.sendInvites(peerId, peerName, selected) { ok ->
                        sending = false
                        Toast.makeText(
                            context,
                            context.getString(if (ok) R.string.cvm_invite_sent else R.string.cvm_invite_failed),
                            Toast.LENGTH_SHORT,
                        ).show()
                        if (ok) onDismiss()
                    }
                },
            )
        },
        dismissButton = {
            ApuTextAction(label = stringResource(R.string.action_cancel), onClick = onDismiss, enabled = !sending)
        },
    )
}

/**
 * Открыть группу или канал по идентификатору — тем же путём, что тап по
 * уведомлению: MainActivity объявлена singleTask, получает onNewIntent с
 * extra_chat_id, а NavGraph по базе сам решает, группа это или канал, и
 * открывает нужный экран. Отдельного колбэка через все экраны не нужно.
 */
private fun openCommunity(context: Context, communityId: String) {
    runCatching {
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .putExtra(NotificationHelper.EXTRA_CHAT_ID, communityId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
