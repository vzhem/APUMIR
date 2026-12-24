package com.vladimir.messenger.ui.components

import android.content.Context
import android.content.Intent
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.MainActivity
import com.vladimir.messenger.R
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.service.NotificationHelper
import com.vladimir.messenger.util.OwnInvite
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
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
) : ViewModel() {

    /**
     * Группы и каналы, где мы состоим одновременно: я — активный участник
     * (isLeft = 0 и сам не забанен), собеседник — активный участник.
     * Nullable-тип потока — ради начального null в collectAsStateWithLifecycle
     * («ещё грузится»); сам поток null не отдаёт.
     */
    fun commonWith(myNodeId: String, peerId: String): Flow<List<GroupEntity>?> =
        groupDao.observeCommonWith(myNodeId.trim(), peerId.trim()).flowOn(Dispatchers.IO)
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
            },
            confirmButton = {
                ApuTextAction(label = stringResource(R.string.action_close), onClick = { open = false })
            },
        )
    }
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
