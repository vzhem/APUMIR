package com.vladimir.messenger.ui.components

import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.R
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

import com.vladimir.messenger.ui.theme.AvatarStore

/** Тёплый красный: сердечко должно быть заметно и на светлой карточке. */
private val HeartColor = Color(0xFFE0245E)
/** Цвет анти-рейтинга (жалобы на профиль). */
private val AntiRatingColor = ApuSettingsDangerColor

/**
 * Карточка профиля собеседника — открывается тапом по его имени в переписке.
 *
 * Показывает то, что телефон уже знает о человеке: аватар, имя, @никнейм,
 * в сети он или нет, сердечки и анти-рейтинг, и его узел в сети. Ничего не
 * запрашивает по сети — только то, что уже лежит рядом с чатом, поэтому
 * карточка открывается мгновенно.
 *
 * Идентификатор узла можно скопировать: он нужен, чтобы позвать человека в
 * группу или разобраться, почему сообщения не идут.
 */
@Composable
fun PeerProfileSheet(
    name: String,
    contactId: String,
    isOnline: Boolean,
    onDismiss: () -> Unit,
    /** @никнейм без собаки; пусто - строки не будет. */
    username: String = "",
    /** Сколько человек отметили профиль сердечком. */
    heartCount: Int = 0,
    /** Стоит ли МОЁ сердечко: значок закрашен. */
    heartMine: Boolean = false,
    /** Нажатие на сердечко; null - показываем только счётчик. */
    onHeartClick: (() -> Unit)? = null,
    /** Сколько человек поставили профилю анти-рейтинг (жалобу). */
    antiRatingCount: Int = 0,
    /**
     * Действует ли временное предупреждение: жалоб пришло много и сразу за
     * короткое время. Одиночные отметки 👎 его не включают.
     */
    antiRatingWarning: Boolean = false,
    /** До какого времени идёт предупреждение (0 - не показываем срок). */
    antiRatingUntilMs: Long = 0,
    /** Стоит ли МОЙ анти-рейтинг этому профилю. */
    antiRatingMine: Boolean = false,
    /** Собеседник из элиты: знак VIP у имени и золотое кольцо у аватарки. */
    vip: Boolean = false,
    /**
     * Что телефон знает о ранге собеседника: число подтверждённых
     * приглашённых из его конверта; null вместе с showRankLine=false -
     * строки о ранге нет (вызывающий не знает контекста).
     */
    rankQualified: Int? = null,
    /** Показывать ли строку о ранге (её даёт экран личной переписки). */
    showRankLine: Boolean = false,
    /** Нажатие на кнопку анти-рейтинга; null - показываем только счётчик. */
    onAntiRatingClick: (() -> Unit)? = null,
    onRename: (() -> Unit)? = null,
    onCall: (() -> Unit)? = null,
    onCopyId: (() -> Unit)? = null,
    /** Открыть историю собеседника; null - кнопки нет (историй нет). */
    onStoryClick: (() -> Unit)? = null,
    /** Добавить собеседника, найденного в группе/канале. */
    onAddContact: (() -> Unit)? = null,
    /** Открыть личную переписку; кнопка доступна только для контакта по умолчанию. */
    onMessage: (() -> Unit)? = null,
    isContact: Boolean = false,
    /** Уже находимся в личном чате — можно написать, даже если peer ещё не в контактах. */
    messageEnabled: Boolean = isContact,
    /** Это мой собственный профиль: кнопку «Общие группы и каналы» не показываем. */
    isSelf: Boolean = false,
) {
    val avatars by AvatarStore.avatars.collectAsState()
    // Чёрный список: состояние этого собеседника живёт в BlocklistStore;
    // профиль лишь отражает его и даёт переключить (владелец, 2026-12-28).
    val blocklistIds by com.vladimir.messenger.data.block.BlocklistStore.blockedIds.collectAsState()
    val peerBlocked = !isSelf && contactId.isNotBlank() && contactId in blocklistIds
    val blockContext = androidx.compose.ui.platform.LocalContext.current
    var confirmBlock by remember { mutableStateOf(false) }
    val viewedStories by com.vladimir.messenger.data.story.StoryStore.seen.collectAsState()
    val profileStories by com.vladimir.messenger.data.story.StoryStore.items.collectAsState()
    val unseenStory = profileStories.any {
        it.authorId == contactId && !it.mine && it.id !in viewedStories &&
            System.currentTimeMillis() - it.createdAtMs < com.vladimir.messenger.data.story.StoryStore.LIFETIME_MS
    }

    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            ApuTextAction(label = stringResource(R.string.action_close), onClick = onDismiss)
        },
        title = null,
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Аватар: присланная картинка, иначе буквы имени на круге.
                // У элиты вокруг него объёмное золотое кольцо — то же, что в
                // списке чатов и в сообщениях групп.
                val avatarPhoto = avatars[contactId]
                val hasPhoto = AvatarBitmaps.rememberAvatar(avatarPhoto) != null
                AvatarPhotoPreview(avatarPhoto.takeIf { hasPhoto }) { previewTap ->
                    val storyTap = if (!hasPhoto && onStoryClick != null) {
                        Modifier.clickable(onClickLabel = stringResource(R.string.story_open), onClick = onStoryClick)
                    } else Modifier
                    PeerAvatar(
                        name = name,
                        avatarB64 = avatarPhoto,
                        vip = vip,
                        size = 88.dp,
                        peerId = contactId,
                        playVideo = true,
                        modifier = previewTap.then(
                            if (onStoryClick != null) {
                                Modifier.border(3.dp, if (unseenStory) Color(0xFFE6BE70) else Color(0xFF84909F), CircleShape)
                                    .then(storyTap)
                                    .padding(5.dp)
                            } else if (vip) {
                                Modifier
                            } else {
                                Modifier.border(
                                    width = 2.dp,
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
                                    shape = CircleShape,
                                )
                            },
                        ),
                    )
                }

                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        name,
                        style = apuVipNameStyle(MaterialTheme.typography.titleMedium, vip),
                        fontWeight = FontWeight.Bold,
                        color = if (vip) Color(0xFF8A5F00) else ApuBubbleTextColor,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // Порядок владельца: имя, затем значок VIP, затем
                    // эмодзи-статус.
                    if (vip) {
                        Spacer(Modifier.width(6.dp))
                        ApuVipBadge()
                    }
                    com.vladimir.messenger.ui.components.EmojiStatusBadge(
                        contactId,
                        Modifier.padding(start = 6.dp),
                    )
                }
                if (username.isNotBlank()) {
                    Text(
                        "@" + username.removePrefix("@"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                // Счётчик приглашений показываем только если значка VIP нет:
                // на VIP-карточке он дублировал уже видимый ранг.
                if (showRankLine && !vip) {
                    Text(
                        when {
                            rankQualified == null -> stringResource(R.string.pps_rank_unknown)
                            else -> stringResource(R.string.pps_rank_known, rankQualified)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = ApuBubbleMutedColor,
                    )
                }
                Text(
                    stringResource(if (isOnline) R.string.pps_online_short else R.string.pps_offline_short),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isOnline) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        ApuBubbleMutedColor
                    },
                )

                if (peerBlocked) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.blocklist_badge),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                if (onAddContact != null || (onMessage != null && !peerBlocked)) {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (onAddContact != null) {
                            ApuPremiumContentButton(
                                onClick = onAddContact,
                                modifier = Modifier.weight(1f),
                                style = DiagnosticsActionStyle.PRIMARY,
                                enabled = !isContact,
                            ) {
                                Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    stringResource(if (isContact) R.string.pps_contact_added else R.string.chat_add_contact),
                                    maxLines = 2,
                                )
                            }
                        }
                        if (onMessage != null && !peerBlocked) {
                            ApuPremiumContentButton(
                                onClick = onMessage,
                                modifier = Modifier.weight(1f),
                                style = DiagnosticsActionStyle.GLASS,
                                enabled = messageEnabled,
                            ) {
                                Icon(Icons.Default.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(5.dp))
                                Text(stringResource(R.string.pps_message_contact), maxLines = 2)
                            }
                        }
                    }
                    if (!isContact && !messageEnabled) {
                        Text(
                            stringResource(R.string.pps_add_contact_before_message),
                            style = MaterialTheme.typography.labelSmall,
                            color = ApuBubbleMutedColor,
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                // Владелец 2026-12-24: «добавить кнопку через которую можно было
                // зайти и посмотреть общий список групп и каналов в котором я и
                // он состоим одновременно». В своём профиле кнопки нет.
                PeerCommonGroupsButton(contactId = contactId, contactName = name, isSelf = isSelf, onBeforeNavigate = onDismiss)

                Spacer(Modifier.height(12.dp))

                // Сердечки (❤️) и анти-рейтинг (👎): один человек = один голос.
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(
                                if (heartMine) HeartColor.copy(alpha = 0.14f) else Color(0xFFF0EFEA),
                                RoundedCornerShape(20.dp),
                            )
                            .border(
                                width = 1.dp,
                                color = if (heartMine) HeartColor.copy(alpha = 0.45f) else ApuBubbleAccentColor.copy(alpha = 0.25f),
                                shape = RoundedCornerShape(20.dp),
                            )
                            .then(
                                if (onHeartClick != null) {
                                    Modifier.clickable(onClick = onHeartClick)
                                } else {
                                    Modifier
                                }
                            )
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = if (heartMine) {
                                Icons.Filled.Favorite
                            } else {
                                Icons.Filled.FavoriteBorder
                            },
                            contentDescription = stringResource(if (heartMine) R.string.pps_heart_remove else R.string.pps_heart_add),
                            tint = HeartColor,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            heartCount.toString(),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = ApuBubbleTextColor,
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(
                                if (antiRatingMine || antiRatingWarning) {
                                    AntiRatingColor.copy(alpha = 0.14f)
                                } else {
                                    Color(0xFFF0EFEA)
                                },
                                RoundedCornerShape(20.dp),
                            )
                            .border(
                                width = 1.dp,
                                color = if (antiRatingMine || antiRatingCount > 0) {
                                    AntiRatingColor.copy(alpha = 0.45f)
                                } else {
                                    ApuBubbleAccentColor.copy(alpha = 0.25f)
                                },
                                shape = RoundedCornerShape(20.dp),
                            )
                            .then(
                                if (onAntiRatingClick != null) {
                                    Modifier.clickable(onClick = onAntiRatingClick)
                                } else {
                                    Modifier
                                }
                            )
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = "\uD83D\uDC4E",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = antiRatingCount.toString(),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (antiRatingMine || antiRatingCount > 0) {
                                AntiRatingColor
                            } else {
                                ApuBubbleTextColor
                            },
                        )
                    }
                }

                if (antiRatingCount > 0) {
                    Spacer(Modifier.height(10.dp))
                    val isWarning = antiRatingWarning
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (isWarning) {
                                    AntiRatingColor.copy(alpha = 0.12f)
                                } else {
                                    Color(0xFF9A5B13).copy(alpha = 0.10f)
                                },
                                RoundedCornerShape(12.dp),
                            )
                            .border(
                                width = 1.dp,
                                color = if (isWarning) {
                                    AntiRatingColor.copy(alpha = 0.38f)
                                } else {
                                    Color(0xFF9A5B13).copy(alpha = 0.30f)
                                },
                                shape = RoundedCornerShape(12.dp),
                            )
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = if (isWarning) {
                                val clock = if (antiRatingUntilMs > 0) {
                                    " " + stringResource(R.string.pps_warn_until, warningClockTime(antiRatingUntilMs))
                                } else {
                                    " " + stringResource(R.string.pps_warn_temp)
                                }
                                stringResource(R.string.pps_warn_head, antiRatingCount) +
                                    " " + stringResource(R.string.pps_warn_tail) + clock
                            } else {
                                stringResource(R.string.pps_anti_rating_note, antiRatingCount)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = if (isWarning) AntiRatingColor else Color(0xFF9A5B13),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Адрес узла спрятан за строкой «Показать».
                //
                // Человеку он не нужен: собеседника добавляют по QR или ссылке,
                // а не переписыванием сорока символов. При этом длинный набор
                // букв и цифр занимал половину карточки и выглядел как
                // техническая ошибка. Оставляем возможность раскрыть его -
                // адрес нужен, когда разбираются, почему сообщения не идут.
                if (contactId.isNotBlank()) {
                    val peerCallsign = remember(contactId) {
                        com.vladimir.messenger.util.ProfileCallsign.of(contactId)
                    }
                    val peerClipboard = androidx.compose.ui.platform.LocalClipboardManager.current
                    val peerContext = androidx.compose.ui.platform.LocalContext.current
                    if (!peerCallsign.isNullOrBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(ApuBubbleAccentColor.copy(alpha = 0.09f))
                                .clickable {
                                    peerClipboard.setText(androidx.compose.ui.text.AnnotatedString(peerCallsign))
                                    android.widget.Toast.makeText(
                                        peerContext,
                                        peerContext.getString(R.string.dpb_callsign_copied, peerCallsign),
                                        android.widget.Toast.LENGTH_SHORT,
                                    ).show()
                                }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.dpb_callsign_value_tpl, peerCallsign),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = ApuBubbleAccentColor,
                            )
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = stringResource(R.string.action_copy),
                                tint = ApuBubbleAccentColor,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    var idShown by remember { mutableStateOf(false) }
                    if (!idShown) {
                        ApuTextAction(label = stringResource(R.string.pp_show_addr), onClick = { idShown = true })
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                // Владелец 2026-10-07: карточка профиля — та же
                                // премиальная поверхность, что и остальные разделы.
                                .apuPremiumLift(5.dp, RoundedCornerShape(14.dp))
                                .apuBubbleSurface(shape = RoundedCornerShape(14.dp))
                                .apuPremiumThread(shape = RoundedCornerShape(14.dp), inset = 14.dp)
                                .apuPremiumGloss(RoundedCornerShape(14.dp), intensity = 0.4f, topFraction = 0.55f)
                                .then(
                                    if (onCopyId != null) {
                                        Modifier.clickable(onClick = onCopyId)
                                    } else {
                                        Modifier
                                    }
                                )
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        stringResource(R.string.pps_node_address_hint),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFF5A6472),
                                    )
                                    Text(
                                        contactId,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFF1E2430),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (onCopyId != null) {
                                    Icon(
                                        Icons.Default.ContentCopy,
                                        contentDescription = stringResource(R.string.action_copy),
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                if (onRename != null || onCall != null || onStoryClick != null || !isSelf) {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        if (onStoryClick != null && !peerBlocked) {
                            ApuTextAction(
                                label = stringResource(R.string.story_open),
                                onClick = onStoryClick,
                                icon = Icons.Default.Star,
                            )
                        }
                        if (onCall != null && !peerBlocked) {
                            ApuTextAction(
                                label = stringResource(R.string.menu_call),
                                onClick = onCall,
                                icon = Icons.Default.Call,
                            )
                        }
                        if (onRename != null) {
                            ApuTextAction(
                                label = stringResource(R.string.chat_rename),
                                onClick = onRename,
                                icon = Icons.Default.Edit,
                            )
                        }
                    }
                }

                // Чёрный список — отдельной строкой на всю ширину: в общем
                // ряду с «Позвонить»/«Переименовать» кнопка уезжала за правый
                // край диалога и не была видна (владелец, 2026-12-28).
                // blocked — «убрать» одним нажатием, block — сначала подтверждение.
                if (!isSelf && contactId.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        ApuTextAction(
                            label = stringResource(if (peerBlocked) R.string.blocklist_unblock else R.string.blocklist_block),
                            onClick = {
                                if (peerBlocked) {
                                    com.vladimir.messenger.data.block.BlocklistStore.unblock(blockContext, contactId)
                                } else {
                                    confirmBlock = true
                                }
                            },
                            icon = Icons.Default.Block,
                        )
                    }
                }
            }
        },
    )

    // Подтверждение блокировки: действие меняет доставку, а не только вид.
    if (confirmBlock) {
        ApuSettingsDialog(
            onDismissRequest = { confirmBlock = false },
            title = { Text(stringResource(R.string.blocklist_confirm_title)) },
            text = { Text(stringResource(R.string.blocklist_confirm_body)) },
            confirmButton = {
                ApuTextAction(
                    label = stringResource(R.string.blocklist_block),
                    onClick = {
                        com.vladimir.messenger.data.block.BlocklistStore.block(blockContext, contactId, name)
                        confirmBlock = false
                    },
                )
            },
            dismissButton = {
                ApuTextAction(label = stringResource(R.string.action_close), onClick = { confirmBlock = false })
            },
        )
    }
}

/** Время окончания предупреждения по-человечески: «14:35». */
private fun warningClockTime(untilMs: Long): String =
    java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
        .format(java.util.Date(untilMs))
