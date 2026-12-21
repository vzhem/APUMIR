package com.vladimir.messenger.ui.screens.groups

// =============================================================================
// GROUPADMINSCREEN.KT — административный кабинет группы
// =============================================================================
// Вкладки: Обзор, Участники (с поиском), Заявки, Ссылки (текст + QR),
// Статистика, Разрешения.
// =============================================================================

import com.vladimir.messenger.R
import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.ui.components.ApuFormTextField
import com.vladimir.messenger.ui.components.ApuPremiumButton
import com.vladimir.messenger.ui.components.ApuPremiumChip
import com.vladimir.messenger.ui.components.ApuPremiumNoticeDialog
import com.vladimir.messenger.ui.components.DiagnosticsActionStyle
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.ExpandLess
import com.vladimir.messenger.ui.components.ApuHeaderBubble
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuSettingsDivider
import com.vladimir.messenger.ui.components.ApuTextAction
import com.vladimir.messenger.ui.components.PeerAvatar
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import com.vladimir.messenger.ui.components.ChatWallpaper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import com.vladimir.messenger.ui.components.ApuBubble
import com.vladimir.messenger.ui.components.ApuTabBar
import com.vladimir.messenger.ui.components.ApuBubbleAccentColor
import com.vladimir.messenger.ui.components.ApuBubbleMutedColor
import com.vladimir.messenger.ui.components.ApuBubbleTextColor
import com.vladimir.messenger.ui.components.AvatarPickerDialog
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import com.vladimir.messenger.data.group.GroupPermissions
import com.vladimir.messenger.data.group.GroupRepository
import com.vladimir.messenger.data.group.GroupRole
import com.vladimir.messenger.data.group.JoinRequestSummary
import com.vladimir.messenger.data.group.MemberSummary
import com.vladimir.messenger.data.textcolor.TextColorPalette
import com.vladimir.messenger.data.textcolor.TextColorSettingsStore
import com.vladimir.messenger.ui.components.ApuPremiumSwitch

/**
 * Вкладки админ-кабинета.
 *
 * Обычному участнику показываются только «Обзор» (без полей редактирования) и
 * «Участники»: раньше он видел все вкладки и мог создавать и удалять ссылки.
 */
private enum class AdminTab(@androidx.annotation.StringRes val titleRes: Int) {
    Overview(R.string.ga_tab_overview),
    Admins(R.string.ga_tab_admins),
    Members(R.string.ga_tab_members),
    Requests(R.string.ga_tab_requests),
    Invites(R.string.ga_tab_invites),
    Stats(R.string.ga_tab_stats),
    Permissions(R.string.ga_tab_permissions),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupAdminScreen(
    onBackClick: () -> Unit,
    onLeftGroup: () -> Unit,
    viewModel: GroupAdminViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, viewModel) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.refreshOwnership()
                delay(60_000L)
            }
        }
    }
    val visibleTabs = if (uiState.isAdmin) {
        AdminTab.entries.filterNot {
            ((it == AdminTab.Requests || it == AdminTab.Invites) && !uiState.canManageInvites) || (it == AdminTab.Permissions && !uiState.canChangeInfo)
        }
    } else {
        listOf(AdminTab.Overview, AdminTab.Members)
    }
    var tab by remember { mutableStateOf(AdminTab.Overview) }
    // Права могли измениться (сняли администратора) - уходим на доступную вкладку.
    LaunchedEffect(visibleTabs) {
        if (tab !in visibleTabs) tab = AdminTab.Overview
    }

    // Выбранная вкладка и страница листалки ходят парой: тап по вкладке листает
    // страницу анимацией, а остановившаяся страница выбирает вкладку.
    val pagerState = rememberPagerState(
        initialPage = visibleTabs.indexOf(tab).coerceAtLeast(0),
        pageCount = { visibleTabs.size.coerceAtLeast(1) },
    )
    // Листание по тапу запускается из обработчика нажатия, а не отсюда: иначе
    // смена страницы на середине анимации перезапускала бы этот эффект и
    // отменяла его же анимацию - метка застревала между вкладками.
    val pagerScope = rememberCoroutineScope()
    LaunchedEffect(pagerState, visibleTabs) {
        snapshotFlow { pagerState.settledPage }.collect { page ->
            visibleTabs.getOrNull(page)?.let { if (it != tab) tab = it }
        }
    }
    LaunchedEffect(tab, visibleTabs) {
        val target = visibleTabs.indexOf(tab)
        if (target >= 0 && target != pagerState.currentPage && !pagerState.isScrollInProgress) {
            pagerState.scrollToPage(target)
        }
    }
    // Просмотры могут измениться без изменения карточки группы/канала.
    LaunchedEffect(tab) {
        if (tab == AdminTab.Stats) viewModel.refreshStats()
    }

    // Подложка на весь экран, в том числе под верхней панелью.
    Box(modifier = Modifier.fillMaxSize()) {
        ChatWallpaper()
        Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        topBar = {
            TopAppBar(
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(
                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    // Прокрутка НЕ должна красить панель: под ней обои APU.
                    scrolledContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                ),
                title = {
                    ApuHeaderBubble {
                        Text(
                            uiState.group?.title
                                ?: if (uiState.group?.isChannel == true) stringResource(R.string.contacts_channel) else stringResource(R.string.contacts_group),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = { ApuTextAction(label = stringResource(R.string.action_back), onClick = onBackClick) },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
        ) {

            (uiState.error ?: uiState.notice)?.let { message ->
                val version = uiState.messageVersion
                ApuBubble(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text(message, color = if (uiState.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                    ApuTextAction(label = stringResource(R.string.action_close), onClick = { viewModel.dismissMessages(version) })
                }
            }

            ApuTabBar(
                titles = visibleTabs.map { stringResource(it.titleRes) },
                selectedIndex = pagerState.currentPage,
                offsetFraction = pagerState.currentPageOffsetFraction,
                onSelect = { index -> pagerScope.launch { pagerState.animateScrollToPage(index) } },
            )

            // Вкладки листаются пальцем так же, как разделы на главной:
            // страницы едут за пальцем, в движении видно сразу две.
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                key = { page -> visibleTabs.getOrNull(page)?.name ?: page.toString() },
                pageSize = PageSize.Fill,
                beyondViewportPageCount = 1,
            ) { page ->
            when (visibleTabs.getOrNull(page) ?: AdminTab.Overview) {
                AdminTab.Overview -> OverviewTab(
                    groupId = uiState.groupId,
                    title = uiState.group?.title.orEmpty(),
                    about = uiState.group?.about.orEmpty(),
                    isPublic = uiState.group?.isPublic == true,
                    isChannel = uiState.group?.isChannel == true,
                    isOwner = uiState.isOwner,
                    ownership = uiState.ownership,
                    onClaimOwnership = viewModel::claimOwnership,
                    canChangeInfo = uiState.canChangeInfo,
                    canChangeVisibility = uiState.canChangeVisibility,
                    canManageOtherSettings = uiState.isAdmin,
                    topicsEnabled = uiState.group?.topicsEnabled == true,
                    // р250: медленный режим - сколько секунд участник ждёт
                    // между сообщениями (0 - выключен).
                    slowModeSeconds = uiState.group?.slowModeSeconds ?: 0,
                    // Кнопка SOS: показывать ли, сколько тревог за нажатие и
                    // кто вправе нажимать. В каналах кнопки нет.
                    sosEnabled = uiState.group?.sosEnabled != false,
                    sosMessageCount = uiState.group?.sosMessageCount ?: 3,
                    sosPressRole = uiState.group?.sosPressRole ?: "ALL",
                    onSetSosSettings = viewModel::setSosSettings,
                    sosText = uiState.group?.sosText.orEmpty(),
                    onSetSosText = viewModel::setSosText,
                    onSetAvatar = viewModel::setGroupAvatar,
                    onSave = viewModel::updateProfile,
                    onTogglePublic = viewModel::setPublic,
                    onEnableTopics = viewModel::enableTopics,
                    onSetSlowMode = viewModel::setSlowMode,
                    quietHours = uiState.group?.quietHours.orEmpty(),
                    onSetQuietHours = viewModel::setQuietHours,
                    memberListVisible = uiState.group?.memberListVisible != false,
                    onSetMemberListVisible = viewModel::setMemberListVisible,
                    onOpenAdmins = { tab = AdminTab.Admins },
                    onLeave = { viewModel.leaveGroup(onLeftGroup) },
                    onDeleteGroup = { viewModel.deleteGroup(onLeftGroup) },
                )

                AdminTab.Admins -> AdminsTab(
                    members = uiState.members,
                    isOwner = uiState.isOwner,
                    ownership = uiState.ownership,
                    onToggleAdmin = viewModel::toggleAdmin,
                    onTogglePermission = viewModel::setAdminPermission,
                    onTransferOwnership = viewModel::transferOwnership,
                    onClaimOwnership = viewModel::claimOwnership,
                )

                AdminTab.Members -> if (uiState.group?.memberListVisible == false && !uiState.isAdmin) {
                    ApuBubble { Text(stringResource(R.string.group_members_hidden_by_admin)) }
                } else MembersTab(
                    isOwner = uiState.isOwner,
                    allMembers = uiState.members,
                    members = uiState.searchResults,
                    vipNodeIds = uiState.vipNodeIds,
                    query = uiState.searchQuery,
                    onQueryChange = viewModel::onSearchQueryChanged,
                    onToggleAdmin = viewModel::toggleAdmin,
                    onTogglePermission = viewModel::setAdminPermission,
                    onBlock = viewModel::blockMember,
                    onResync = viewModel::resyncMembers,
                    lastResyncLabel = uiState.lastResyncLabel,
                )

                AdminTab.Requests -> RequestsTab(requests = uiState.requests, deciding = uiState.decidingRequests, onDecide = viewModel::decideRequest)

                AdminTab.Invites -> InvitesTab(
                    invites = uiState.invites,
                    groupId = uiState.groupId,
                    groupTitle = uiState.group?.title.orEmpty(),
                    isChannel = uiState.group?.isChannel == true,
                    isPublic = uiState.group?.isPublic == true,
                    canManage = uiState.canManageInvites,
                    onCreate = viewModel::createInvite,
                    onRevoke = viewModel::revokeInvite,
                    onDelete = viewModel::deleteInvite,
                )

                AdminTab.Stats -> GroupStatisticsTab(
                    stats = uiState.stats,
                    topics = uiState.topics,
                    isChannel = uiState.group?.isChannel == true,
                    isRefreshing = uiState.isStatsRefreshing,
                    onRefresh = viewModel::refreshStats,
                )

                AdminTab.Permissions -> PermissionsTab(
                    mask = uiState.memberPermissions,
                    onToggle = viewModel::setMemberPermission,
                )
            }
            }
        }
    }
    }
}

@Composable
private fun OverviewTab(
    groupId: String,
    title: String,
    about: String,
    isPublic: Boolean,
    /** Канал или группа: от этого зависят все подписи на экране. */
    isChannel: Boolean,
    isOwner: Boolean,
    ownership: GroupRepository.OwnershipState?,
    onClaimOwnership: () -> Unit,
    canChangeInfo: Boolean,
    canChangeVisibility: Boolean,
    canManageOtherSettings: Boolean,
    /** Раунд 153: у группы темы выключены - предлагаем включить. */
    topicsEnabled: Boolean,
    /** р250: медленный режим, секунд (0 - выключен). */
    slowModeSeconds: Int,
    /** Кнопка SOS: показывать ли её в группе. */
    sosEnabled: Boolean,
    /** Сколько тревожных сообщений уходит за одно нажатие SOS (3..5). */
    sosMessageCount: Int,
    /** Кто вправе нажимать SOS: ALL / ADMINS / OWNER. */
    sosPressRole: String,
    /** Сохранить настройки SOS (видно, количество, кто нажимает). */
    onSetSosSettings: (Boolean, Int, String) -> Unit,
    /** Свой текст тревожного сообщения; пусто - текст по умолчанию. */
    sosText: String,
    /** Сохранить свой текст тревоги (пустым - вернуть умолчание). */
    onSetSosText: (String) -> Unit,
    onSetAvatar: (android.net.Uri) -> Unit,
    onSave: (String, String) -> Unit,
    onTogglePublic: (Boolean) -> Unit,
    onEnableTopics: () -> Unit,
    /** р250: включить или выключить медленный режим. */
    onSetSlowMode: (Int) -> Unit,
    quietHours: String,
    onSetQuietHours: (String) -> Unit,
    memberListVisible: Boolean,
    onSetMemberListVisible: (Boolean) -> Unit,
    onOpenAdmins: () -> Unit,
    onLeave: () -> Unit,
    onDeleteGroup: () -> Unit,
) {
    // Ключи в remember обязательны: без них черновики запоминали пустые строки
    // с первой композиции, когда группа ещё не загрузилась, и название с
    // описанием появлялись только после переключения вкладок туда-сюда.
    var titleDraft by remember(title) { mutableStateOf(title) }
    var aboutDraft by remember(about) { mutableStateOf(about) }
    // Черновик своего текста SOS: ключ - сохранённый текст, чтобы чужая
    // правка с другого телефона не затирала набранное на полуслове.
    var sosTextDraft by remember(sosText) { mutableStateOf(sosText) }
    var showSosDefaultDone by remember { mutableStateOf(false) }
    var showLeaveConfirm by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    // Раунд 42: аватар группы/канала.
    var showAvatarPicker by remember { mutableStateOf(false) }
    val context = LocalContext.current
    // Что сейчас обрезают под аватар группы. null - окна выбора области нет.
    var groupAvatarToCrop by remember { mutableStateOf<android.graphics.Bitmap?>(null) }

    val galleryPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        // Не ставим сразу: сперва человек выбирает область, как в профиле.
        if (uri != null) {
            groupAvatarToCrop = com.vladimir.messenger.util.AvatarFiles.readForCrop(context, uri)
        }
    }

    // Снимок для аватара группы: тот же путь, что и в профиле.
    var pendingGroupPhoto by remember { mutableStateOf<android.net.Uri?>(null) }
    val groupPhotoTaker = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture(),
    ) { ok ->
        val shot = pendingGroupPhoto
        if (ok && shot != null) {
            groupAvatarToCrop = com.vladimir.messenger.util.AvatarFiles.readForCrop(context, shot)
        }
        pendingGroupPhoto = null
    }
    val groupCameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            val target = com.vladimir.messenger.util.AvatarFiles.captureTarget(context)
            pendingGroupPhoto = target
            groupPhotoTaker.launch(target)
        }
    }
    val groupAvatars by com.vladimir.messenger.ui.theme.AvatarStore.avatars
        .collectAsState()
    // Общий кэш вместо разбора в отрисовке: base64 раскодируется в фоне.
    val groupAvatarBitmap = com.vladimir.messenger.ui.components.AvatarBitmaps
        .rememberAvatar(groupAvatars["g:$groupId"])

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        GroupOwnershipClaimCard(ownership, onClaimOwnership)
        // Каждый блок настроек - в своём светлом пузыре: экран рисуется поверх
        // обоев, и голый текст на тёмной подложке не читался.
        ApuBubble {
        if (canChangeInfo) {
            // Поля внутри светлого пузыря: цвета ФИКСИРОВАННЫЕ, из темы брать
            // нельзя - в тёмной теме поле красилось в белый и на светлой
            // подложке «Название» и «Описание» пропадали (жалоба владельца).
            ApuFormTextField(
                value = titleDraft,
                onValueChange = { titleDraft = it },
                label = stringResource(R.string.groups_name),
                modifier = Modifier.fillMaxWidth(),
            )
            ApuFormTextField(
                value = aboutDraft,
                onValueChange = { aboutDraft = it },
                label = stringResource(R.string.groups_desc),
                singleLine = false,
                modifier = Modifier.fillMaxWidth(),
            )
            ApuPremiumButton(
                label = stringResource(R.string.admin_save),
                onClick = { onSave(titleDraft, aboutDraft) },
                style = DiagnosticsActionStyle.PRIMARY,
            )
        } else {
            // Без права менять информацию показываем только текст: поля и
            // кнопка «Сохранить» обещали правку, которой на самом деле нет -
            // сохранение молча отклонялось.
            Text(stringResource(R.string.groups_name), style = MaterialTheme.typography.labelLarge)
            Text(title.ifBlank { "—" })
            Text(stringResource(R.string.groups_desc), style = MaterialTheme.typography.labelLarge)
            Text(about.ifBlank { "—" }, style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(R.string.admin_name_hint),
                style = MaterialTheme.typography.bodySmall,
                color = ApuBubbleMutedColor,
            )
        }
        }

        // Аватар группы/канала: меняют те же, кто название и описание.
        if (canChangeInfo) {
            ApuBubble {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (groupAvatarBitmap != null) {
                    Image(
                        bitmap = groupAvatarBitmap.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.size(52.dp).clip(CircleShape),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Icon(
                        Icons.Filled.Groups,
                        contentDescription = null,
                        modifier = Modifier.size(40.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (isChannel) stringResource(R.string.admin_avatar_channel) else stringResource(R.string.admin_avatar_group),
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        stringResource(R.string.admin_avatar_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = ApuBubbleMutedColor,
                    )
                }
                ApuPremiumButton(label = stringResource(R.string.admin_change), onClick = { showAvatarPicker = true }, style = DiagnosticsActionStyle.GLASS)
            }
            }
        }

        ApuBubble {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (isChannel) stringResource(R.string.groups_public_channel) else stringResource(R.string.groups_public_group),
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        if (isPublic) stringResource(R.string.groups_join_no_approval) else stringResource(R.string.admin_join_approval_only),
                        style = MaterialTheme.typography.bodySmall,
                        color = ApuBubbleMutedColor,
                    )
                }
                if (canChangeVisibility) {
                    ApuPremiumSwitch(checked = isPublic, onCheckedChange = onTogglePublic)
                }
            }
        }

        // Раунд 153: перевод «без тем» -> «с темами» (владелец: «нужно
        // в настройках переводить»). Односторонний: после включения
        // переключатель исчезает - темы уже есть.
        if (!isChannel && !topicsEnabled) {
            ApuBubble {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.admin_topics_title), fontWeight = FontWeight.Medium)
                        Text(
                            stringResource(R.string.admin_topics_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = ApuBubbleMutedColor,
                        )
                    }
                    ApuPremiumSwitch(checked = false, onCheckedChange = { onEnableTopics() })
                }
            }
        }

        ApuBubble {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.group_show_members_title))
                    Text(stringResource(R.string.group_show_members_hint),
                        style = MaterialTheme.typography.bodySmall, color = ApuBubbleMutedColor)
                }
                ApuPremiumSwitch(checked = memberListVisible,
                    enabled = canChangeInfo && canManageOtherSettings,
                    onCheckedChange = onSetMemberListVisible)
            }
        }

        GroupQuietHoursSettings(quietHours, canChangeInfo && canManageOtherSettings, onSetQuietHours)

        // р250: медленный режим. Блок видят все - режим заметен в чате, и
        // скрывать его нет смысла; переключают только те, кто вправе менять
        // информацию о группе (как название и описание).
        ApuBubble {
            Column {
                Text(stringResource(R.string.admin_slow_mode), fontWeight = FontWeight.Medium)
                Text(
                    if (slowModeSeconds > 0) {
                        stringResource(R.string.admin_slow_note, slowModeLabel(slowModeSeconds)) + " " +
                            stringResource(R.string.admin_no_pause)
                    } else {
                        stringResource(R.string.admin_slow_off)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = ApuBubbleMutedColor,
                )
                Spacer(modifier = Modifier.height(8.dp))
                // Чипы в одну строку с прокруткой: шесть вариантов не переносят
                // подписи («15 / мин») и не сжимаются на узком экране.
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                ) {
                    com.vladimir.messenger.data.group.GroupWire.SLOW_MODE_CHOICES.forEach { seconds ->
                        ApuPremiumChip(
                            label = slowModeShort(seconds),
                            selected = seconds == slowModeSeconds,
                            enabled = canChangeInfo,
                            onClick = { onSetSlowMode(seconds) },
                        )
                    }
                }
                if (!canChangeInfo) {
                    Text(
                        stringResource(R.string.admin_mode_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = ApuBubbleMutedColor,
                    )
                }
            }
        }

        // Красная кнопка SOS (только группы, не каналы): одно нажатие шлёт
        // всей группе сразу несколько тревожных сообщений, которые звучат
        // даже на телефонах без звука. Здесь кнопку можно скрыть, выбрать
        // число сообщений (3-5) и кто вправе нажимать.
        if (!isChannel) {
            ApuBubble {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.sos_settings_title), fontWeight = FontWeight.Medium)
                            Text(
                                stringResource(R.string.sos_settings_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = ApuBubbleMutedColor,
                            )
                        }
                        ApuPremiumSwitch(
                            checked = sosEnabled,
                            enabled = canChangeInfo,
                            onCheckedChange = { onSetSosSettings(it, sosMessageCount, sosPressRole) },
                        )
                    }
                    if (sosEnabled) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            stringResource(R.string.sos_count_label),
                            style = MaterialTheme.typography.bodySmall,
                            color = ApuBubbleMutedColor,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            com.vladimir.messenger.data.group.GroupSos.COUNT_CHOICES.forEach { count ->
                                ApuPremiumChip(
                                    label = count.toString(),
                                    selected = count == sosMessageCount,
                                    enabled = canChangeInfo,
                                    onClick = { onSetSosSettings(true, count, sosPressRole) },
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            stringResource(R.string.sos_who_label),
                            style = MaterialTheme.typography.bodySmall,
                            color = ApuBubbleMutedColor,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                        ) {
                            ApuPremiumChip(
                                label = stringResource(R.string.sos_who_all),
                                selected = sosPressRole == "ALL",
                                enabled = canChangeInfo,
                                onClick = { onSetSosSettings(true, sosMessageCount, "ALL") },
                            )
                            ApuPremiumChip(
                                label = stringResource(R.string.sos_who_admins),
                                selected = sosPressRole == "ADMINS",
                                enabled = canChangeInfo,
                                onClick = { onSetSosSettings(true, sosMessageCount, "ADMINS") },
                            )
                            ApuPremiumChip(
                                label = stringResource(R.string.sos_who_owner),
                                selected = sosPressRole == "OWNER",
                                enabled = canChangeInfo,
                                onClick = { onSetSosSettings(true, sosMessageCount, "OWNER") },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.sos_text_label),
                        style = MaterialTheme.typography.bodySmall,
                        color = ApuBubbleMutedColor,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    if (canChangeInfo) {
                        // Поле и «Сохранить», как у названия и описания:
                        // черновик не должен уезжать группе на каждый знак.
                        ApuFormTextField(
                            value = sosTextDraft,
                            onValueChange = { sosTextDraft = it },
                            label = stringResource(R.string.sos_text_label),
                            singleLine = false,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            stringResource(R.string.sos_text_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = ApuBubbleMutedColor,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        ApuPremiumButton(
                            label = stringResource(R.string.admin_save),
                            onClick = {
                                onSetSosText(sosTextDraft)
                                if (sosTextDraft.trim().isEmpty()) showSosDefaultDone = true
                            },
                            style = DiagnosticsActionStyle.PRIMARY,
                            enabled = sosTextDraft.trim() != sosText,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        // Без права менять информацию - только текущий текст.
                        Text(
                            com.vladimir.messenger.data.group.GroupSos.effectiveText(sosText),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    if (!canChangeInfo) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            stringResource(R.string.admin_mode_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = ApuBubbleMutedColor,
                        )
                    }
                }
            }
        }

        ApuBubble {
            if (isOwner) {
                Text(stringResource(R.string.ga_owner_leave_requires_transfer), style = MaterialTheme.typography.bodySmall)
                ApuPremiumButton(
                    label = stringResource(R.string.ga_owner_open_admins),
                    onClick = onOpenAdmins,
                    style = DiagnosticsActionStyle.GLASS,
                )
            } else {
                ApuPremiumButton(
                    label = if (isChannel) stringResource(R.string.admin_unsubscribe_channel) else stringResource(R.string.admin_leave_group),
                    onClick = { showLeaveConfirm = true },
                    style = DiagnosticsActionStyle.DANGER,
                )
            }

            if (isOwner) {
                ApuSettingsDivider(startPadding = 16.dp)
                Text(
                    if (isChannel) {
                        stringResource(R.string.admin_delete_channel_hint)
                    } else {
                        stringResource(R.string.admin_delete_group_hint)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                ApuPremiumButton(
                    label = if (isChannel) stringResource(R.string.menu_delete_channel) else stringResource(R.string.menu_delete_group),
                    onClick = { showDeleteConfirm = true },
                    style = DiagnosticsActionStyle.DANGER,
                )
            }
        }
    }

    if (showLeaveConfirm) {
        ApuSettingsDialog(
            onDismissRequest = { showLeaveConfirm = false },
            title = { Text(if (isChannel) stringResource(R.string.groups_unsubscribe_channel_q) else stringResource(R.string.admin_leave_group_q)) },
            text = {
                Text(
                    if (isChannel) {
                        stringResource(R.string.admin_leave_channel_body)
                    } else {
                        stringResource(R.string.admin_leave_group_body)
                    }
                )
            },
            confirmButton = {
                ApuTextAction(
                    label = if (isChannel) stringResource(R.string.menu_unsubscribe) else stringResource(R.string.admin_leave),
                    onClick = {
                        showLeaveConfirm = false
                        onLeave()
                    },
                )
            },
            dismissButton = {
                ApuTextAction(label = stringResource(R.string.action_cancel), onClick = { showLeaveConfirm = false })
            },
        )
    }

    if (showDeleteConfirm) {
        DeleteGroupDialog(
            expectedTitle = title,
            isChannel = isChannel,
            onDismiss = { showDeleteConfirm = false },
            onConfirm = {
                showDeleteConfirm = false
                onDeleteGroup()
            },
        )
    }

    if (showAvatarPicker) {
        AvatarPickerDialog(
            context = context,
            onPickUri = { uri ->
                showAvatarPicker = false
                onSetAvatar(android.net.Uri.parse(uri))
            },
            onPickGallery = {
                showAvatarPicker = false
                galleryPicker.launch("image/*")
            },
            onTakePhoto = {
                showAvatarPicker = false
                val granted = androidx.core.content.ContextCompat.checkSelfPermission(
                    context,
                    android.Manifest.permission.CAMERA,
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                if (granted) {
                    val target = com.vladimir.messenger.util.AvatarFiles.captureTarget(context)
                    pendingGroupPhoto = target
                    groupPhotoTaker.launch(target)
                } else {
                    groupCameraPermission.launch(android.Manifest.permission.CAMERA)
                }
            },
            onDismiss = { showAvatarPicker = false },
        )
    }

    // Выбор области для аватара группы: и для снимка, и для картинки из
    // галереи. Раньше окно было только в профиле, а здесь кадр брался целиком.
    groupAvatarToCrop?.let { source ->
        com.vladimir.messenger.ui.components.AvatarCropDialog(
            source = source,
            onConfirm = { cropped ->
                com.vladimir.messenger.util.AvatarFiles.saveCropped(context, cropped)
                    ?.let { onSetAvatar(android.net.Uri.parse(it)) }
                groupAvatarToCrop = null
            },
            onDismiss = { groupAvatarToCrop = null },
        )
    }
    if (showSosDefaultDone) {
        ApuPremiumNoticeDialog(
            title = stringResource(R.string.sos_text_default_done_title),
            message = stringResource(R.string.sos_text_default_done_body),
            onDismiss = { showSosDefaultDone = false },
            icon = Icons.Default.CheckCircle,
        )
    }
}

/** р250: подпись выбранной паузы словами (для пояснения в настройках). */
@Composable
private fun slowModeLabel(seconds: Int): String = when (seconds) {
    10 -> stringResource(R.string.pause_10s)
    30 -> stringResource(R.string.pause_30s)
    60 -> stringResource(R.string.pause_1m)
    300 -> stringResource(R.string.pause_5m)
    900 -> stringResource(R.string.pause_15m)
    else -> stringResource(R.string.pause_secs, seconds)
}

/** р250: короткая подпись на кнопке выбора паузы. */
@Composable
private fun slowModeShort(seconds: Int): String = when (seconds) {
    0 -> stringResource(R.string.pause_off)
    10 -> stringResource(R.string.pause_short_10s)
    30 -> stringResource(R.string.pause_short_30s)
    60 -> stringResource(R.string.pause_short_1m)
    300 -> stringResource(R.string.pause_short_5m)
    900 -> stringResource(R.string.pause_short_15m)
    else -> stringResource(R.string.pause_secs, seconds)
}

/**
 * Защита от случайного удаления: кроме нажатия кнопки нужно ввести название
 * группы. Если названия нет, просим ввести слово УДАЛИТЬ.
 */
@Composable
private fun DeleteGroupDialog(
    expectedTitle: String,
    isChannel: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val expected = expectedTitle.trim().ifBlank { stringResource(R.string.admin_delete_word) }
    var typed by remember { mutableStateOf("") }

    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isChannel) stringResource(R.string.admin_delete_channel_q) else stringResource(R.string.admin_delete_group_q)) },
        text = {
            Column {
                Text(
                    if (isChannel) {
                        stringResource(R.string.admin_delete_channel_text)
                    } else {
                        stringResource(R.string.admin_delete_group_text)
                    },
                )
                Spacer(Modifier.height(12.dp))
                ApuFormTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    label = stringResource(R.string.admin_type_prompt, expected),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            ApuTextAction(
                label = stringResource(R.string.action_delete),
                onClick = onConfirm,
                enabled = typed.trim() == expected,
                danger = true,
            )
        },
        dismissButton = {
            ApuTextAction(label = stringResource(R.string.action_cancel), onClick = onDismiss)
        },
    )
}

/** Вкладка «Администраторы»: кто управляет группой и с какими правами. */
@Composable
private fun AdminsTab(
    members: List<MemberSummary>,
    isOwner: Boolean,
    ownership: GroupRepository.OwnershipState?,
    onToggleAdmin: (String, Boolean) -> Unit,
    onTogglePermission: (String, Long, Boolean) -> Unit,
    onTransferOwnership: (String) -> Unit,
    onClaimOwnership: () -> Unit,
) {
    val admins = members.filter { it.role == GroupRole.OWNER || it.role == GroupRole.ADMIN }
    // Передача владения - шаг серьёзный: спрашиваем подтверждение по имени.
    var transferTarget by remember { mutableStateOf<MemberSummary?>(null) }

    val memberAvatars by com.vladimir.messenger.ui.theme.AvatarStore.avatars.collectAsState()
    val textColorRevision by TextColorSettingsStore.revision.collectAsState()
    val textColorContext = LocalContext.current
    LaunchedEffect(Unit) { TextColorSettingsStore.initialize(textColorContext) }
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (ownership?.canClaim == true) {
            item { GroupOwnershipClaimCard(ownership, onClaimOwnership) }
        }
        item {
            ApuBubble {
                Text(
                    stringResource(R.string.admin_assign_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = ApuBubbleMutedColor,
                )
            }
        }
        if (admins.isEmpty()) {
            item { ApuBubble { Text(stringResource(R.string.admin_no_admins)) } }
        }
        items(admins, key = { it.nodeId }) { admin ->
            val adminNameColor = remember(admin.nodeId, textColorRevision) {
                TextColorPalette.colorOr(
                    TextColorSettingsStore.peerNameColor(textColorContext, admin.nodeId),
                    ApuBubbleTextColor,
                )
            }
            ApuBubble {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PeerAvatar(
                            name = admin.displayName.ifBlank { admin.nodeId },
                            avatarB64 = memberAvatars[admin.nodeId],
                            size = 40.dp, peerId = admin.nodeId,
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                admin.displayName.ifBlank { admin.nodeId },
                                fontWeight = FontWeight.Medium,
                                color = adminNameColor,
                            )
                            Text(
                                if (admin.role == GroupRole.OWNER) stringResource(R.string.admin_owner_rights) else stringResource(R.string.admin_role_admin),
                                style = MaterialTheme.typography.bodySmall,
                                color = ApuBubbleMutedColor,
                            )
                        }
                    }
                    if (admin.role == GroupRole.ADMIN) {
                        // Разрешения занимают пол-экрана, поэтому список сворачивается:
                        // нажал на строку - развернулось, нажал ещё раз - свернулось.
                        var expanded by remember(admin.nodeId) { mutableStateOf(false) }
                        ApuSettingsDivider(startPadding = 16.dp)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { expanded = !expanded }
                                .padding(vertical = 4.dp),
                        ) {
                            Text(
                                if (expanded) {
                                    stringResource(R.string.admin_perms_collapse)
                                } else {
                                    stringResource(R.string.admin_perms_expand)
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = ApuBubbleAccentColor,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = null,
                                tint = ApuBubbleAccentColor,
                            )
                        }
                        if (expanded) {
                            GroupPermissions.Admin.entries.forEach { entry ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(entry.title)
                                        Text(
                                            entry.hint,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ApuBubbleMutedColor,
                                        )
                                    }
                                    ApuPremiumSwitch(
                                        checked = GroupPermissions.has(admin.permissions, entry.flag),
                                        enabled = GroupAdminPolicy.canTogglePermission(isOwner, members, admin, entry.flag),
                                        onCheckedChange = { onTogglePermission(admin.nodeId, entry.flag, it) },
                                    )
                                }
                            }
                        }
                        if (GroupAdminPolicy.canEditAdmin(isOwner, members, admin)) {
                            ApuPremiumButton(
                                label = stringResource(R.string.admin_remove_admin),
                                onClick = { onToggleAdmin(admin.nodeId, false) },
                                style = DiagnosticsActionStyle.DANGER,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        // Передача владения: только владелец и только другому
                        // администратору (наследование после удаления владельца
                        // работает и без этой кнопки).
                        if (GroupAdminPolicy.canTransferOwnership(isOwner, members, admin.nodeId)) {
                            ApuPremiumButton(
                                label = stringResource(R.string.admin_transfer_ownership),
                                onClick = { transferTarget = admin },
                                style = DiagnosticsActionStyle.GLASS,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }

    transferTarget?.let { target ->
        ApuSettingsDialog(
            onDismissRequest = { transferTarget = null },
            title = { Text(stringResource(R.string.admin_transfer_q)) },
            text = { Text(stringResource(R.string.ga_owner_transfer_note, target.displayName.ifBlank { target.nodeId }, target.nodeId)) },
            confirmButton = {
                ApuTextAction(
                    label = stringResource(R.string.admin_transfer),
                    enabled = GroupAdminPolicy.canTransferOwnership(isOwner, members, target.nodeId),
                    onClick = {
                        if (GroupAdminPolicy.canTransferOwnership(isOwner, members, target.nodeId)) {
                            transferTarget = null
                            onTransferOwnership(target.nodeId)
                        }
                    },
                )
            },
            dismissButton = {
                ApuTextAction(label = stringResource(R.string.action_cancel), onClick = { transferTarget = null })
            },
        )
    }
}

@Composable
private fun RequestsTab(requests: List<JoinRequestSummary>, deciding: Set<String>, onDecide: (String, Boolean) -> Unit) {
    if (requests.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            ApuBubble(modifier = Modifier.padding(24.dp)) { Text(stringResource(R.string.admin_no_requests)) }
        }
        return
    }
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(requests, key = { it.nodeId }) { request ->
            ApuBubble {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val applicantAvatars by com.vladimir.messenger.ui.theme.AvatarStore.avatars
                            .collectAsState()
                        PeerAvatar(
                            name = request.displayName.ifBlank { request.nodeId.take(8) },
                            avatarB64 = applicantAvatars[request.nodeId],
                            size = 44.dp, peerId = request.nodeId,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            request.displayName.ifBlank { request.nodeId },
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (request.note.isNotBlank()) {
                        Text(
                            request.note,
                            style = MaterialTheme.typography.bodySmall,
                            color = ApuBubbleMutedColor,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ApuPremiumButton(
                            label = stringResource(R.string.admin_approve),
                            enabled = request.nodeId !in deciding,
                            onClick = { onDecide(request.nodeId, true) },
                            style = DiagnosticsActionStyle.PRIMARY,
                            modifier = Modifier.weight(1f),
                        )
                        ApuPremiumButton(
                            label = stringResource(R.string.admin_reject),
                            enabled = request.nodeId !in deciding,
                            onClick = { onDecide(request.nodeId, false) },
                            style = DiagnosticsActionStyle.DANGER,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionsTab(mask: Long, onToggle: (Long, Boolean) -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
    ) {
        ApuBubble {
            Text(stringResource(R.string.admin_member_perms), fontWeight = FontWeight.Medium)
            Text(
                stringResource(R.string.admin_member_perms_hint),
                style = MaterialTheme.typography.bodySmall,
                color = ApuBubbleMutedColor,
            )
        }
        Spacer(Modifier.height(8.dp))
        GroupPermissions.Member.entries.forEach { entry ->
            ApuBubble(modifier = Modifier.padding(vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(entry.title)
                        Text(
                            entry.hint,
                            style = MaterialTheme.typography.bodySmall,
                            color = ApuBubbleMutedColor,
                        )
                    }
                    ApuPremiumSwitch(
                        checked = GroupPermissions.has(mask, entry.flag),
                        onCheckedChange = { onToggle(entry.flag, it) },
                    )
                }
            }
        }
    }
}
