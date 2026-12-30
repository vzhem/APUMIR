package com.vladimir.messenger.ui.navigation

import com.vladimir.messenger.R
// =============================================================================
// NAVGRAPH.KT вЂ” РќР°РІРёРіР°С†РёРѕРЅРЅС‹Р№ РіСЂР°С„ РїСЂРёР»РѕР¶РµРЅРёСЏ
// =============================================================================
// РђСЂС…РёС‚РµРєС‚СѓСЂР° РЅР°РІРёРіР°С†РёРё:
//   - РСЃРїРѕР»СЊР·СѓРµРј Jetpack Navigation Compose
//   - Р•РґРёРЅС‹Р№ NavHost РЅР° СѓСЂРѕРІРЅРµ MainActivity
//   - РњР°СЂС€СЂСѓС‚С‹ РѕРїСЂРµРґРµР»РµРЅС‹ С‡РµСЂРµР· sealed class (С‚РёРїРѕР±РµР·РѕРїР°СЃРЅРѕСЃС‚СЊ)
//   - Deep Links РѕР±СЂР°Р±Р°С‚С‹РІР°СЋС‚СЃСЏ Р·РґРµСЃСЊ Р¶Рµ
//
// РњР°СЂС€СЂСѓС‚С‹:
//   Onboarding в†’ ChatList (РµСЃР»Рё РїСЂРѕС„РёР»СЊ СЃРѕР·РґР°РЅ)
//   ChatList в†’ ChatDetail
//   ChatList в†’ AddContact
//   ChatList в†’ Settings
// =============================================================================

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.navigation.navDeepLink
import com.vladimir.messenger.ui.screens.saved.SavedScreen
import com.vladimir.messenger.ui.screens.onboarding.OnboardingScreen
import com.vladimir.messenger.ui.screens.chat.ChatListScreen
import com.vladimir.messenger.ui.screens.chat.ChatDetailScreen
import com.vladimir.messenger.ui.screens.contacts.AddContactScreen
import com.vladimir.messenger.ui.components.ApuMainTabBar
import com.vladimir.messenger.ui.components.ApuTab
import com.vladimir.messenger.ui.components.ApuTabActions
import com.vladimir.messenger.ui.components.PetCompanionOverlay
import com.vladimir.messenger.ui.screens.contacts.ContactsScreen
import com.vladimir.messenger.ui.screens.contacts.RenameContactScreen
import com.vladimir.messenger.ui.screens.settings.SettingsScreen
import com.vladimir.messenger.ui.screens.settings.IdentityBackupScreen
import com.vladimir.messenger.ui.screens.settings.ProfileBackupScreen
import com.vladimir.messenger.ui.screens.settings.PeerRatingScreen
import com.vladimir.messenger.ui.screens.settings.RankBenefitsScreen
import com.vladimir.messenger.ui.screens.settings.PetScreen
import com.vladimir.messenger.ui.screens.support.SupportScreen
import com.vladimir.messenger.ui.screens.feedback.FeedbackScreen
import com.vladimir.messenger.ui.screens.mtproxy.MtProxyListScreen
import com.vladimir.messenger.ui.screens.share.ShareProfileScreen
import com.vladimir.messenger.ui.screens.qr.QrScannerScreen
import com.vladimir.messenger.ui.screens.devices.DevicesScreen
import com.vladimir.messenger.data.pairing.DevicePairingController
import com.vladimir.messenger.data.pairing.DevicePairingWire
import com.vladimir.messenger.ui.screens.groups.GroupsScreen
import com.vladimir.messenger.ui.screens.groups.MyJoinRequestsScreen
import com.vladimir.messenger.ui.screens.groups.GroupChatScreen
import com.vladimir.messenger.ui.screens.groups.GroupAdminScreen
import com.vladimir.messenger.ui.screens.channels.ChannelScreen
import com.vladimir.messenger.data.group.GroupInviteLinks
import com.vladimir.messenger.util.InviteLinkParser
import com.vladimir.messenger.data.link.LinkShortenerEntryPoint
import com.vladimir.messenger.data.link.ShortLinks
import com.vladimir.messenger.data.link.ApuOpenLinks
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.vladimir.messenger.data.call.CallManager
import com.vladimir.messenger.data.call.CallStateMachine
import com.vladimir.messenger.ui.screens.call.CallScreen
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle

// =============================================================================
// РњРђР РЁР РЈРўР«
// =============================================================================

// Sealed class РґР»СЏ С‚РёРїРѕР±РµР·РѕРїР°СЃРЅРѕР№ РЅР°РІРёРіР°С†РёРё
// РљР°Р¶РґС‹Р№ РѕР±СЉРµРєС‚ = РѕРґРёРЅ СЌРєСЂР°РЅ
sealed class Screen(val route: String) {

    // РћРЅР±РѕСЂРґРёРЅРі (РїРµСЂРІС‹Р№ Р·Р°РїСѓСЃРє)
    data object Onboarding : Screen("onboarding")

    // РЎРїРёСЃРѕРє С‡Р°С‚РѕРІ (РіР»Р°РІРЅС‹Р№ СЌРєСЂР°РЅ)
    data object ChatList : Screen("chat_list")

    // Р”РµС‚Р°Р»СЊРЅС‹Р№ СЌРєСЂР°РЅ С‡Р°С‚Р°
    // {chatId} Рё {contactName} вЂ” РїР°СЂР°РјРµС‚СЂС‹ РјР°СЂС€СЂСѓС‚Р°
    data object ChatDetail : Screen("chat/{chatId}?contactName={contactName}&contactId={contactId}&targetMsg={targetMsg}") {
        // Кодируем ВСЕ три части, а не только имя. Контакт, добавленный из
        // вставленного целиком сообщения, получал в идентификатор перенос
        // строки и «?» - маршрут разваливался, и приложение падало при
        // открытии такого чата.
        fun createRoute(chatId: String, contactName: String, contactId: String, targetMsg: String? = null): String =
            "chat/${java.net.URLEncoder.encode(chatId, "UTF-8")}?contactName=${java.net.URLEncoder.encode(contactName, "UTF-8")}&contactId=${java.net.URLEncoder.encode(contactId, "UTF-8")}" +
                if (targetMsg.isNullOrBlank()) "" else "&targetMsg=${java.net.URLEncoder.encode(targetMsg, "UTF-8")}"
    }

    // Р”РѕР±Р°РІР»РµРЅРёРµ РєРѕРЅС‚Р°РєС‚Р°
    data object AddContact : Screen("add_contact?inviteLink={inviteLink}&displayName={displayName}") {
        // inviteLink optional for the ordinary Add Contact screen/deep links.
        fun createRoute(inviteLink: String? = null) =
            if (inviteLink != null) "add_contact?inviteLink=$inviteLink"
            else "add_contact"

        fun createPeerRoute(peerId: String, peerName: String) =
            "add_contact?inviteLink=${android.net.Uri.encode(peerId)}&displayName=${android.net.Uri.encode(peerName)}"
    }

    // РќР°СЃС‚СЂРѕР№РєРё
    data object Settings : Screen("settings")

    /** Папки с чатами: вкладки главного списка в стиле Telegram. */
    data object ChatFolders : Screen("chat_folders")

    /**
     * Профиль. Отдельный маршрут, а не вкладка внутри настроек: на него ведёт
     * кнопка нижней панели, и «Назад» должен возвращать туда, откуда пришли.
     */
    data object Profile : Screen("profile")

    // MTProto прокси
    data object MtProxy : Screen("mtproxy")

    data object RankBenefits : Screen("rank_benefits")
    data object Pet : Screen("pet")
    data object PeerRating : Screen("peer_rating")
    data object IdentityBackup : Screen("identity_backup")
    /** Полная резервная копия профиля в файл и восстановление из него. */
    data object ProfileBackup : Screen("profile_backup")

    /** Раунд 219: «Поддержать разработчика» (черновик; реквизиты - из сервиса). */
    data object Support : Screen("support")

    /** «Написать разработчику»: письмо с логами и скриншотом экрана. */
    data object Feedback : Screen("feedback")

    // Избранное - личное хранилище абонента
    data object Saved : Screen("saved")

    /**
     * Медиатека телефона: фото, видео и файлы, уже лежащие на устройстве
     * (владелец, 2026-12-27). Без groupId — всего приложения, с ним — одной
     * группы. Ходить по [route] нельзя: там шаблон "{groupId}".
     */
    data object MediaLibrary : Screen("media_library?groupId={groupId}") {
        const val plain: String = "media_library"

        fun createRoute(groupId: String): String =
            "media_library?groupId=" + java.net.URLEncoder.encode(groupId, "UTF-8")
    }

    // Поделиться профилем
    data object ShareProfile : Screen("share_profile")

    // Список контактов
    data object Contacts : Screen("contacts")

    // Переименование контакта
    data object RenameContact : Screen("rename_contact/{contactId}/{currentName}") {
        fun createRoute(contactId: String, currentName: String): String {
            val encodedId = java.net.URLEncoder.encode(contactId, "UTF-8")
            val encodedName = java.net.URLEncoder.encode(currentName, "UTF-8")
            return "rename_contact/$encodedId/$encodedName"
        }
    }

    // QR-сканер для добавления контакта
    data object QrScanner : Screen("qr_scanner")
    data object Devices : Screen("devices")
    data object DevicePairScan : Screen("device_pair_scan")

    // Раздел «Группы»
    data object Groups : Screen("groups?joinLink={joinLink}&create={create}") {
        /**
         * Обычный вход в раздел, без ссылки.
         *
         * Ходить по Screen.Groups.route нельзя: в нём стоит шаблон
         * "{joinLink}", и навигация подставит его как ЕСТЬ - экран получит
         * строку "{joinLink}" и покажет «это не ссылка-приглашение».
         */
        const val plain: String = "groups"

        fun createJoinRoute(link: String): String =
            "groups?joinLink=" + java.net.URLEncoder.encode(link, "UTF-8")

        /** Из меню кнопки-карандаша: сразу открыть диалог создания группы/канала. */
        fun createCreateRoute(create: String): String =
            "groups?create=" + java.net.URLEncoder.encode(create, "UTF-8")
    }

    data object GroupChat : Screen("group_chat/{groupId}?topicId={topicId}&msgId={msgId}") {
        fun createRoute(groupId: String): String =
            "group_chat/" + java.net.URLEncoder.encode(groupId, "UTF-8")

        /**
         * Вход сразу в нужную тему: так канал открывает комментарии
         * конкретного поста, а не первую тему подряд.
         */
        fun createTopicRoute(groupId: String, topicId: String): String =
            "group_chat/" + java.net.URLEncoder.encode(groupId, "UTF-8") +
                "?topicId=" + java.net.URLEncoder.encode(topicId, "UTF-8")

        fun createOpenRoute(groupId: String, topicId: String?, msgId: String?): String =
            "group_chat/" + java.net.URLEncoder.encode(groupId, "UTF-8") + listOfNotNull(topicId?.takeIf { it.isNotBlank() }?.let { "topicId=" + java.net.URLEncoder.encode(it, "UTF-8") }, msgId?.takeIf { it.isNotBlank() }?.let { "msgId=" + java.net.URLEncoder.encode(it, "UTF-8") }).joinToString("&", prefix = if (topicId.isNullOrBlank() && msgId.isNullOrBlank()) "" else "?")
    }

    // Лента канала: посты и комментарии под ними
    data object Channel : Screen("channel/{channelId}?postId={postId}") {
        fun createRoute(channelId: String): String =
            "channel/" + java.net.URLEncoder.encode(channelId, "UTF-8")

        fun createPostRoute(channelId: String, postId: String?): String =
            "channel/" + java.net.URLEncoder.encode(channelId, "UTF-8") + if (postId.isNullOrBlank()) "" else "?postId=" + java.net.URLEncoder.encode(postId, "UTF-8")
    }

    data object GroupAdmin : Screen("group_admin/{groupId}") {
        fun createRoute(groupId: String): String =
            "group_admin/" + java.net.URLEncoder.encode(groupId, "UTF-8")
    }

    /** «Мои заявки»: отдельно для групп и отдельно для каналов. */
    data object MyJoinRequests : Screen("my_join_requests/{kind}") {
        fun createRoute(channels: Boolean): String =
            "my_join_requests/" + if (channels) "channels" else "groups"
    }

    // Экран звонка: peerId заполнен = исходящий, пустой = нас позвали на входящий.
    data object Call : Screen("call?peerId={peerId}&peerName={peerName}&video={video}") {
        const val incoming: String = "call"

        fun createOutgoing(peerId: String, peerName: String, video: Boolean = false): String =
            "call?peerId=" + java.net.URLEncoder.encode(peerId, "UTF-8") +
                "&peerName=" + java.net.URLEncoder.encode(peerName, "UTF-8") +
                "&video=" + if (video) "1" else "0"
    }
}

/** Доступ к синглтону звонков из навигации (входящий звонок → экран звонка сам). */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface NavCallEntryPoint {
    fun callManager(): CallManager
}

/** Базы и уведомления для тапа по уведомлению о сообщении. */
@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
interface ChatLinkEntryPoint {
    fun groupDao(): com.vladimir.messenger.data.local.dao.GroupDao
    fun chatDao(): com.vladimir.messenger.data.local.dao.ChatDao
    fun notificationHelper(): com.vladimir.messenger.service.NotificationHelper
}

// =============================================================================
// Р“Р›РђР’РќР«Р™ NAV HOST
// =============================================================================

@Composable
fun MessengerNavGraph(
    navController: NavHostController = rememberNavController(),
    // Определяется в MainActivity: onboarding или chat_list
    startDestination: String,
    /**
     * Ссылка-приглашение, с которой приложение открыли извне (тап по ссылке,
     * QR, Telegram). Не null — сразу ведём в раздел «Группы» и пробуем войти.
     */
    initialGroupInvite: String? = null,
    /**
     * Тап по уведомлению о сообщении: (chatId, topicId) - ведём ТОЧНО туда,
     * где написано сообщение: личный чат, тема группы или пост канала.
     */
    pendingChatLink: Pair<String, String?>? = null,
    onChatLinkConsumed: () -> Unit = {},
    pendingOpenLink: ApuOpenLinks.Target? = null, onOpenLinkConsumed: () -> Unit = {}, // задача 78
    /** Тап по напоминанию «Поддержать APU»: открыть экран поддержки. */
    pendingOpenSupport: Boolean = false,
    onSupportLinkConsumed: () -> Unit = {},
) {
    // Р”Р»РёС‚РµР»СЊРЅРѕСЃС‚СЊ Р°РЅРёРјР°С†РёРё РїРµСЂРµС…РѕРґРѕРІ (РјСЃ)
    val transitionDuration = if (com.vladimir.messenger.ui.motion.animationPreferences().transitions) 300 else 0

    // Приложение открыли по ссылке-приглашению в группу — ведём в «Группы».
    LaunchedEffect(initialGroupInvite) {
        val link = initialGroupInvite
        if (!link.isNullOrBlank()) {
            navController.navigate(Screen.Groups.createJoinRoute(link))
        }
    }

    // Раунд 219: тап по напоминанию «Поддержать APU» - открываем экран
    // поддержки и гасим флаг, чтобы поворот экрана не открывал снова.
    LaunchedEffect(pendingOpenSupport) {
        if (pendingOpenSupport) {
            navController.navigate(Screen.Support.route)
            onSupportLinkConsumed()
        }
    }

    // Тап по уведомлению: по базам решаем, что это (личный чат или группа/
    // канал), и ведём в место сообщения. Android снимает нажатое уведомление.
    val navLinkContext = LocalContext.current.applicationContext
    LaunchedEffect(pendingChatLink) {
        val link = pendingChatLink ?: return@LaunchedEffect
        val (chatId, topicId) = link
        if (chatId.isBlank()) {
            onChatLinkConsumed()
            return@LaunchedEffect
        }
        val entry = EntryPointAccessors.fromApplication(
            navLinkContext, ChatLinkEntryPoint::class.java
        )
        val group = runCatching { entry.groupDao().getGroupById(chatId) }.getOrNull()
        val routes = if (group != null) {
            // У канала посты и комментарии находятся на разных экранах.
            // Положить ленту первым маршрутом, чтобы Back из комментария
            // возвращал к постам канала, а следующий Back — домой.
            notificationCommunityRoutes(chatId, topicId, group.isChannel)
        } else {
            val chat = runCatching { entry.chatDao().getChatById(chatId) }.getOrNull()
            if (chat == null) {
                onChatLinkConsumed()
                return@LaunchedEffect
            }
            listOf(
                Screen.ChatDetail.createRoute(
                    chatId = chat.id,
                    contactName = chat.contactName.ifBlank { chat.contactId.take(8) },
                    contactId = chat.contactId,
                ),
            )
        }
        // Do not cancel the entire chat here: the tapped post auto-cancels,
        // while the visible screen marks its actual chat/topic read under the
        // notification gate. This keeps other topics' alerts and avoids an
        // unsynchronized cancel racing a post or clearing before navigation.
        routes.forEach { route -> navController.navigate(route) { launchSingleTop = true } }
        // Раунд 140: сброс был ПЕРВОЙ строкой - он обнулял ключ этого
        // LaunchedEffect, корутина отменялась на первом же запросе к базе,
        // и навигация не успевала случиться: тап по уведомлению вёл на
        // главный экран (владелец, 2026-09-23). Теперь сброс - последним:
        // после него в эффекте нет suspend-вызовов, отменять нечего.
        onChatLinkConsumed()
    }

    // Входящий звонок: экран звонка показывается сам, где бы ни был пользователь.
    // Звонок глобальный (CallManager-синглтон), уведомление из фона возвращает
    // в MainActivity — этот эффект доводит до экрана.
    val navAppContext = LocalContext.current.applicationContext
    val callManager = remember {
        EntryPointAccessors.fromApplication(navAppContext, NavCallEntryPoint::class.java)
            .callManager()
    }
    val callUiState by callManager.uiState.collectAsStateWithLifecycle()
    val currentBackStack by navController.currentBackStackEntryAsState()
    LaunchedEffect(callUiState.phase, callUiState.callId) {
        if (callUiState.phase == CallStateMachine.Phase.INCOMING &&
            currentBackStack?.destination?.route != Screen.Call.route
        ) {
            navController.navigate(Screen.Call.incoming) { launchSingleTop = true }
        }
    }

    // Задача 78: ссылка «открыть место в APU» ведёт точно в место, откуда её расшарили наружу.
    LaunchedEffect(pendingOpenLink) {
        val target = pendingOpenLink ?: return@LaunchedEffect
        val route = when (target.kind) { "chat" -> Screen.ChatDetail.createRoute(target.id, "", target.id, target.messageId); "group" -> Screen.GroupChat.createOpenRoute(target.id, target.topicId, target.messageId); else -> Screen.Channel.createPostRoute(target.id, target.messageId) }
        navController.navigate(route) { launchSingleTop = true }
        onOpenLinkConsumed()
    }

    // Раунд 202 (владелец: «при переходе мелькает белая полоса»): под
    // переходами экранов просвечивал ДЕФОЛТНЫЙ белый фон окна. Обои APU
    // под NavHost - постоянная подложка: на каком бы кадре слайда ни
    // остановилась анимация, снизу всегда свой фон, а не белый.
    val cameoRoute = currentBackStack?.destination?.route
    // Второе объявление обновления после скачивания (задача 69): окно «можно обновить» над NavHost.
    UpdateReadyPrompt()
    PetCompanionOverlay(
        // The dedicated Pet screen already hosts its own walk-and-return showcase.
        visible = cameoRoute != null && cameoRoute != Screen.Pet.route,
    ) {
    CallAwareNavContainer(
        phase = callUiState.phase,
        onCallScreen = currentBackStack?.destination?.route == Screen.Call.route,
        onReturn = { navController.navigate(Screen.Call.incoming) { launchSingleTop = true } },
    ) { navModifier ->
    NavHost(
        navController    = navController,
        startDestination = startDestination,
        modifier = navModifier,
        // РЎС‚Р°РЅРґР°СЂС‚РЅС‹Рµ Р°РЅРёРјР°С†РёРё: РІС…РѕРґ/РІС‹С…РѕРґ С‡РµСЂРµР· slide + fade
        enterTransition = {
            slideIntoContainer(
                towards   = AnimatedContentTransitionScope.SlideDirection.Start,
                animationSpec = tween(transitionDuration)
            ) + fadeIn(tween(transitionDuration))
        },
        exitTransition = {
            slideOutOfContainer(
                towards   = AnimatedContentTransitionScope.SlideDirection.Start,
                animationSpec = tween(transitionDuration)
            ) + fadeOut(tween(transitionDuration))
        },
        popEnterTransition = {
            slideIntoContainer(
                towards   = AnimatedContentTransitionScope.SlideDirection.End,
                animationSpec = tween(transitionDuration)
            ) + fadeIn(tween(transitionDuration))
        },
        popExitTransition = {
            slideOutOfContainer(
                towards   = AnimatedContentTransitionScope.SlideDirection.End,
                animationSpec = tween(transitionDuration)
            ) + fadeOut(tween(transitionDuration))
        }
    ) {

        // ------------------------------------------------------------------
        // РћРќР‘РћР Р”РРќР“
        // ------------------------------------------------------------------
        composable(route = Screen.Onboarding.route) {
            OnboardingScreen(
                onRestoreFromFile = { navController.navigate(Screen.ProfileBackup.route) },
                onJoinByInvite = { pasted ->
                    // Раунд 204: приглашение друга из онбординга - личная ссылка
                    // ведёт в добавление контакта (атрибуция и ранг - сами),
                    // ссылка на группу - в карточку «Вступить».
                    if (com.vladimir.messenger.data.group.GroupInviteLinks.parseTarget(pasted) != null) {
                        navController.navigate(Screen.Groups.createJoinRoute(pasted))
                    } else {
                        navController.navigate(Screen.AddContact.createRoute(android.net.Uri.encode(pasted)))
                    }
                },
                onNicknameResolved = { inviterId ->
                    // Раунд 207: пригласивший найден по @никнейму — открываем его контакт.
                    navController.navigate(Screen.AddContact.createRoute(android.net.Uri.encode(inviterId)))
                },
                onProfileCreated = {
                    // РџРѕСЃР»Рµ СЃРѕР·РґР°РЅРёСЏ РїСЂРѕС„РёР»СЏ в†’ РіР»Р°РІРЅС‹Р№ СЌРєСЂР°РЅ
                    // clearBackStack: РЅРµР»СЊР·СЏ РІРµСЂРЅСѓС‚СЊСЃСЏ РЅР°Р·Р°Рґ Рє РѕРЅР±РѕСЂРґРёРЅРіСѓ
                    // Restart CoreServerService with new displayName
                    val ctx = navController.context
                    val svcIntent = android.content.Intent(ctx, com.vladimir.messenger.service.CoreServerService::class.java)
                    ctx.stopService(svcIntent)
                    androidx.core.content.ContextCompat.startForegroundService(ctx, svcIntent)
                    navController.navigate(Screen.ChatList.route) {
                        popUpTo(Screen.Onboarding.route) { inclusive = true }
                    }
                }
            )
        }

        // ------------------------------------------------------------------
        // РЎРџРРЎРћРљ Р§РђРўРћР’ (РіР»Р°РІРЅС‹Р№ СЌРєСЂР°РЅ)
        // ------------------------------------------------------------------
        composable(route = Screen.ChatList.route) {
            ChatListScreen(
                onChatClick = { chatId, contactName, contactId ->
                    navController.navigate(
                        Screen.ChatDetail.createRoute(chatId, contactName, contactId)
                    )
                },
                onAddContactClick = {
                    navController.navigate(Screen.AddContact.createRoute())
                },
                onAddContactPeer = { peerId, peerName ->
                    navController.navigate(Screen.AddContact.createPeerRoute(peerId, peerName))
                },
                onCreateGroupClick = {
                    navController.navigate(Screen.Groups.createCreateRoute("group"))
                },
                onCreateChannelClick = {
                    navController.navigate(Screen.Groups.createCreateRoute("channel"))
                },
                onRankClick = {
                    navController.navigate(Screen.RankBenefits.route)
                },
                onSavedClick = {
                    navController.navigate(Screen.Saved.route)
                },
                onProfileClick = {
                    navController.navigate(Screen.Profile.route)
                },
                onContactsClick = {
                    navController.navigate(Screen.Contacts.route)
                },
                onGroupsClick = {
                    navController.navigate(Screen.Groups.plain)
                },
                onSettingsClick = {
                    navController.navigate(Screen.Settings.route)
                },
                onFoldersClick = {
                    navController.navigate(Screen.ChatFolders.route)
                },
                onScanQrClick = {
                    navController.navigate(Screen.QrScanner.route)
                },
                onShowMyQrClick = {
                    navController.navigate(Screen.ShareProfile.route)
                },
                onGroupClick = { groupId ->
                    navController.navigate(Screen.GroupChat.createRoute(groupId))
                },
                onGroupAdminClick = { groupId ->
                    navController.navigate(Screen.GroupAdmin.createRoute(groupId))
                },
                onChannelClick = { channelId ->
                    navController.navigate(Screen.Channel.createRoute(channelId))
                },
                onCallClick = { cId, cName ->
                    navController.navigate(Screen.Call.createOutgoing(cId, cName))
                },
                onVideoCallClick = { cId, cName ->
                    navController.navigate(Screen.Call.createOutgoing(cId, cName, video = true))
                },
                // Плашка «ключ этого телефона не читается» ведёт туда, где
                // личность возвращается целиком: в восстановление профиля из файла.
                onRestoreProfileClick = {
                    navController.navigate(Screen.ProfileBackup.route)
                },
            )
        }

        // ------------------------------------------------------------------
        // Р§РђРў (РґРµС‚Р°Р»СЊРЅС‹Р№ СЌРєСЂР°РЅ)
        // ------------------------------------------------------------------
        composable(
            route = Screen.ChatDetail.route,
            arguments = listOf(
                navArgument("chatId") {
                    type = NavType.StringType
                },
                navArgument("contactName") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("contactId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = ""
                },
                navArgument("targetMsg") { type = NavType.StringType; nullable = true; defaultValue = null }
            )
        ) { backStackEntry ->
            val chatId = backStackEntry.arguments?.getString("chatId") ?: return@composable
            val contactName = backStackEntry.arguments?.getString("contactName")?.let {
                try { java.net.URLDecoder.decode(it, "UTF-8") } catch (_: Exception) { it }
            } ?: "Unknown"
            val contactId = backStackEntry.arguments?.getString("contactId") ?: ""

            ChatDetailScreen(
                chatId      = chatId,
                contactId   = contactId,
                contactName = contactName,
                targetMsgId = backStackEntry.arguments?.getString("targetMsg"),
                onBackClick = { navController.popBackStack() },
                onRenameClick = { cId, cName ->
                    navController.navigate(Screen.RenameContact.createRoute(cId, cName))
                },
                onCallClick = { cId, cName ->
                    navController.navigate(Screen.Call.createOutgoing(cId, cName))
                },
                onVideoCallClick = { cId, cName ->
                    navController.navigate(Screen.Call.createOutgoing(cId, cName, video = true))
                },
                onAddContactInvite = { link ->
                    navController.navigate(Screen.AddContact.createRoute(android.net.Uri.encode(link)))
                },
                onAddPeerContact = { peerId, peerName ->
                    navController.navigate(Screen.AddContact.createPeerRoute(peerId, peerName))
                },
                onOpenChat = { cId, cName, cContact ->
                    navController.navigate(Screen.ChatDetail.createRoute(cId, cName, cContact))
                },
                onOpenGroup = { gId, tId ->
                    if (tId != null) {
                        navController.navigate(Screen.GroupChat.createTopicRoute(gId, tId))
                    } else {
                        navController.navigate(Screen.GroupChat.createRoute(gId))
                    }
                },
                onJoinByLink = { link ->
                    navController.navigate(Screen.Groups.createJoinRoute(link))
                },
            )
        }

        // ------------------------------------------------------------------
        // ЗВОНОК (исходящий и входящий — один экран)
        // ------------------------------------------------------------------
        composable(
            route = Screen.Call.route,
            arguments = listOf(
                navArgument("peerId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = ""
                },
                navArgument("peerName") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = ""
                },
                navArgument("video") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "0"
                },
            ),
        ) {
            CallScreen(
                onLeaveCall = { navController.popBackStack() },
            )
        }

        // ------------------------------------------------------------------
        // Р”РћР‘РђР’Р›Р•РќРР• РљРћРќРўРђРљРўРђ
        // ------------------------------------------------------------------
        composable(
            route = Screen.AddContact.route,
            arguments = listOf(
                navArgument("inviteLink") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("displayName") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            ),
            // Deep Link: p2p://invite/BASE64...
            deepLinks = listOf(
                navDeepLink {
                    uriPattern = "p2p://invite/{inviteLink}"
                }
            )
        ) { backStackEntry ->
            val inviteLink = backStackEntry.arguments?.getString("inviteLink")
            val initialDisplayName = backStackEntry.arguments?.getString("displayName")

            AddContactScreen(
                initialInviteLink = inviteLink,
                initialDisplayName = initialDisplayName,
                onContactAdded    = {
                    navController.popBackStack()
                },
                onBackClick       = { navController.popBackStack() },
                onScanQrClick     = {
                    navController.navigate(Screen.QrScanner.route)
                },
            )
        }

        // ------------------------------------------------------------------
        // РќРђРЎРўР РћР™РљР
        // ------------------------------------------------------------------
        composable(route = Screen.Devices.route) {
            val manualContext = androidx.compose.ui.platform.LocalContext.current
            val manualScope = androidx.compose.runtime.rememberCoroutineScope()
            DevicesScreen(
                onBackClick = { navController.popBackStack() },
                onScanClick = { navController.navigate(Screen.DevicePairScan.route) },
                onManualCode = { code ->
                    // Camera path and text path now share the same state machine. A full QR line
                    // remains accepted for compatibility, while the normal manual path uses only
                    // the six-digit rendezvous code shown beside the QR on the other phone.
                    val qr = DevicePairingWire.parseQr(code)
                    val rendezvousCode = DevicePairingWire.normalizePairingCode(code)
                    if (qr != null || rendezvousCode != null) {
                        manualScope.launch(Dispatchers.IO) {
                            val started = runCatching {
                                if (qr != null) DevicePairingController.startJoin(code)
                                else DevicePairingController.startJoinByCode(rendezvousCode.orEmpty())
                            }.getOrDefault(false)
                            if (!started) {
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        manualContext,
                                        manualContext.getString(com.vladimir.messenger.R.string.devices_pairing_start_failed),
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            }
                        }
                    } else {
                        Toast.makeText(
                            manualContext,
                            manualContext.getString(com.vladimir.messenger.R.string.devices_not_pairing_qr),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                },
            )
        }

        composable(route = Screen.DevicePairScan.route) {
            val scanContext = androidx.compose.ui.platform.LocalContext.current
            val scanScope = androidx.compose.runtime.rememberCoroutineScope()
            QrScannerScreen(
                onBackClick = { navController.popBackStack() },
                onQrScanned = { qr ->
                    if (DevicePairingWire.parseQr(qr) != null) {
                        scanScope.launch(kotlinx.coroutines.Dispatchers.IO) { DevicePairingController.startJoin(qr) }
                        navController.popBackStack()
                    } else {
                        android.widget.Toast.makeText(scanContext, scanContext.getString(com.vladimir.messenger.R.string.devices_not_pairing_qr), android.widget.Toast.LENGTH_LONG).show()
                    }
                },
            )
        }

        composable(route = Screen.Settings.route) {
            SettingsScreen(
                bottomBar = {
                    ApuMainTabBar(ApuTab.Settings, mainTabActions(navController))
                },
                onProfileClick = { navController.navigate(Screen.Profile.route) },
                onBackClick = { navController.popBackStack() },
                onShareProfileClick = { navController.navigate(Screen.ShareProfile.route) },
                onMtProxyClick = { navController.navigate(Screen.MtProxy.route) },
                onRankBenefitsClick = { navController.navigate(Screen.RankBenefits.route) },
                onPeerRatingClick = { navController.navigate(Screen.PeerRating.route) },
                onIdentityBackupClick = { navController.navigate(Screen.IdentityBackup.route) },
                onDevicesClick = { navController.navigate(Screen.Devices.route) },
                onProfileBackupClick = { navController.navigate(Screen.ProfileBackup.route) },
                onSupportClick = { navController.navigate(Screen.Support.route) },
                onFeedbackClick = { navController.navigate(Screen.Feedback.route) },
                onFoldersClick = { navController.navigate(Screen.ChatFolders.route) },
                onOpenMediaLibrary = { navController.navigate(Screen.MediaLibrary.plain) },
                onOpenChat = { chatId, contactName, contactId ->
                    navController.navigate(Screen.ChatDetail.createRoute(chatId, contactName, contactId))
                },
                onAddContact = { peerId, peerName ->
                    navController.navigate(Screen.AddContact.createPeerRoute(peerId, peerName))
                },
            )
        }

        composable(route = Screen.ChatFolders.route) {
            com.vladimir.messenger.ui.screens.chat.ChatFoldersScreen(
                onBackClick = { navController.popBackStack() },
            )
        }

        // Профиль: тот же экран, открытый сразу на профиле.
        composable(route = Screen.Profile.route) {
            SettingsScreen(
                bottomBar = {
                    ApuMainTabBar(ApuTab.Profile, mainTabActions(navController))
                },
                showProfile = true,
                onOpenMediaLibrary = { navController.navigate(Screen.MediaLibrary.plain) },
                onOpenChat = { chatId, contactName, contactId ->
                    navController.navigate(Screen.ChatDetail.createRoute(chatId, contactName, contactId))
                },
                onAddContact = { peerId, peerName ->
                    navController.navigate(Screen.AddContact.createPeerRoute(peerId, peerName))
                },
                onBackClick = { navController.popBackStack() },
                onSupportClick = { navController.navigate(Screen.Support.route) },
                onFeedbackClick = { navController.navigate(Screen.Feedback.route) },
                onShareProfileClick = { navController.navigate(Screen.ShareProfile.route) },
                onMtProxyClick = { navController.navigate(Screen.MtProxy.route) },
                onRankBenefitsClick = { navController.navigate(Screen.RankBenefits.route) },
                onPeerRatingClick = { navController.navigate(Screen.PeerRating.route) },
                onIdentityBackupClick = { navController.navigate(Screen.IdentityBackup.route) },
                onProfileBackupClick = { navController.navigate(Screen.ProfileBackup.route) },
            )
        }

        composable(route = Screen.IdentityBackup.route) {
            IdentityBackupScreen(onBackClick = { navController.popBackStack() })
        }
        composable(route = Screen.ProfileBackup.route) {
            ProfileBackupScreen(onBackClick = { navController.popBackStack() })
        }
        composable(route = Screen.PeerRating.route) {
            PeerRatingScreen(onBackClick = { navController.popBackStack() })
        }

        composable(route = Screen.RankBenefits.route) {
            RankBenefitsScreen(
                onBackClick = { navController.popBackStack() },
                onOpenPet = { navController.navigate(Screen.Pet.route) },
                // Полная карточка приглашённого друга (задача 67): чат и добавление в контакты.
                onOpenPeerChat = { chatId, contactName, contactId ->
                    navController.navigate(Screen.ChatDetail.createRoute(chatId, contactName, contactId))
                },
                onAddPeerContact = { peerId, peerName ->
                    navController.navigate(Screen.AddContact.createPeerRoute(peerId, peerName))
                },
            )
        }
        composable(route = Screen.Pet.route) {
            PetScreen(onBackClick = { navController.popBackStack() })
        }

        // Раунд 219: «Поддержать разработчика» (черновик).
        composable(route = Screen.Support.route) {
            SupportScreen(onBackClick = { navController.popBackStack() })
        }

        composable(route = Screen.Feedback.route) {
            FeedbackScreen(onBackClick = { navController.popBackStack() })
        }

        // ------------------------------------------------------------------
        // MTPROTO ПРОКСИ
        // ------------------------------------------------------------------
        // ------------------------------------------------------------------
        // МЕДИАТЕКА ТЕЛЕФОНА
        // ------------------------------------------------------------------
        composable(
            route = Screen.MediaLibrary.route,
            arguments = listOf(
                navArgument("groupId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) {
            com.vladimir.messenger.ui.screens.library.MediaLibraryScreen(
                onBackClick = { navController.popBackStack() },
            )
        }

        // ------------------------------------------------------------------
        // ИЗБРАННОЕ
        // ------------------------------------------------------------------
        composable(route = Screen.Saved.route) {
            SavedScreen(
                bottomBar = {
                    // «Избранное» больше не кнопка панели, поэтому ни один
                    // раздел здесь не подсвечен - панель работает как переход.
                    ApuMainTabBar(null, mainTabActions(navController))
                },
                onBackClick = { navController.popBackStack() },
                // Возврат к оригиналу: личный чат, тема группы или лента канала.
                onOpenOrigin = { item ->
                    val route = when (item.originKind) {
                        "CHAT" -> Screen.ChatDetail.createRoute(
                            item.originId,
                            item.originName,
                            item.originContactId,
                        )
                        "GROUP" -> if (item.originTopicId.isNotBlank()) {
                            Screen.GroupChat.createTopicRoute(item.originId, item.originTopicId)
                        } else {
                            Screen.GroupChat.createRoute(item.originId)
                        }
                        "CHANNEL" -> Screen.Channel.createRoute(item.originId)
                        else -> null
                    }
                    if (route != null) navController.navigate(route)
                },
            )
        }

        composable(route = Screen.MtProxy.route) {
            MtProxyListScreen(
                onBackClick = { navController.popBackStack() }
            )
        }


        // ------------------------------------------------------------------
        // ПОДЕЛИТЬСЯ ПРОФИЛЕМ
        // ------------------------------------------------------------------
        composable(route = Screen.Contacts.route) {
            ContactsScreen(
                bottomBar = {
                    ApuMainTabBar(ApuTab.Contacts, mainTabActions(navController))
                },
                onNavigateBack = { navController.popBackStack() },
                onAddContactClick = { navController.navigate(Screen.AddContact.createRoute()) },
                onContactClick = { chatId, contact ->
                    navController.navigate(
                        Screen.ChatDetail.createRoute(
                            // chatId приходит найденным: раньше сюда шёл
                            // contact.id, и открывался пустой чат-двойник.
                            chatId = chatId,
                            contactName = contact.displayName,
                            contactId = contact.id,
                        )
                    )
                },
                onRenameContactClick = { cId, cName ->
                    navController.navigate(Screen.RenameContact.createRoute(cId, cName))
                },
                onCallContactClick = { cId, cName ->
                    navController.navigate(Screen.Call.createOutgoing(cId, cName))
                },
                onVideoCallContactClick = { cId, cName ->
                    navController.navigate(Screen.Call.createOutgoing(cId, cName, video = true))
                },
            )
        }
        composable(route = Screen.ShareProfile.route) {
            ShareProfileScreen(
                onBackClick = { navController.popBackStack() }
            )
        }

        // ------------------------------------------------------------------
        // QR-СКАНЕР
        // ------------------------------------------------------------------
        composable(
            route = Screen.RenameContact.route,
            arguments = listOf(
                androidx.navigation.navArgument("contactId") { type = androidx.navigation.NavType.StringType },
                androidx.navigation.navArgument("currentName") { type = androidx.navigation.NavType.StringType },
            ),
        ) {
            RenameContactScreen(
                onRenamed = { navController.popBackStack() },
                onBackClick = { navController.popBackStack() },
            )
        }

        // ------------------------------------------------------------------
        // Группы: список, чат с темами, административный кабинет
        // ------------------------------------------------------------------
        composable(
            route = Screen.Groups.route,
            arguments = listOf(
                navArgument("joinLink") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("create") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) { entry ->
            GroupsScreen(
                bottomBar = {
                    ApuMainTabBar(ApuTab.Groups, mainTabActions(navController))
                },
                onGroupClick = { groupId ->
                    navController.navigate(Screen.GroupChat.createRoute(groupId))
                },
                onChannelClick = { channelId ->
                    navController.navigate(Screen.Channel.createRoute(channelId))
                },
                onOpenPost = { channelId, topicId ->
                    // Ссылка вела к записи. Под неё кладём ленту канала:
                    // «Назад» из поста ведёт ко всем постам, а не обратно в
                    // раздел с окном входа (владелец, 2026-09-08). Оба
                    // перехода в одном кадре - лента не мелькает, а
                    // собирается только когда до неё дойдут.
                    navController.navigate(Screen.Channel.createRoute(channelId))
                    navController.navigate(Screen.GroupChat.createTopicRoute(channelId, topicId))
                },
                onGroupMediaClick = { groupId ->
                    navController.navigate(Screen.MediaLibrary.createRoute(groupId))
                },
                onBackClick = { navController.popBackStack() },
                onGroupAdminClick = { groupId ->
                    navController.navigate(Screen.GroupAdmin.createRoute(groupId))
                },
                onMyRequestsClick = { channels ->
                    navController.navigate(Screen.MyJoinRequests.createRoute(channels))
                },
                joinLink = entry.arguments?.getString("joinLink"),
                create = entry.arguments?.getString("create"),
            )
        }

        composable(
            route = Screen.MyJoinRequests.route,
            arguments = listOf(
                navArgument("kind") { type = NavType.StringType },
            ),
        ) { entry ->
            MyJoinRequestsScreen(
                channels = entry.arguments?.getString("kind") == "channels",
                onBackClick = { navController.popBackStack() },
                onOpenCommunity = { groupId, isChannel ->
                    navController.navigate(
                        if (isChannel) Screen.Channel.createRoute(groupId) else Screen.GroupChat.createRoute(groupId),
                    )
                },
            )
        }

        composable(
            route = Screen.GroupChat.route,
            arguments = listOf(
                navArgument("groupId") { type = NavType.StringType },
                navArgument("topicId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("msgId") { type = NavType.StringType; nullable = true; defaultValue = null },
            ),
        ) { backStackEntry ->
            GroupChatScreen(
                msgId = backStackEntry.arguments?.getString("msgId"),
                onOpenAdmin = { groupId ->
                    navController.navigate(Screen.GroupAdmin.createRoute(groupId))
                },
                onBackClick = { navController.popBackStack() },
                // Значок другой группы в левой колонке: подменяем текущий
                // экран чата, чтобы «Назад» не вёл по цепочке старых групп.
                onSwitchGroup = { groupId ->
                    navController.navigate(Screen.GroupChat.createRoute(groupId)) {
                        popUpTo(Screen.GroupChat.route) { inclusive = true }
                    }
                },
                onSwitchChannel = { channelId ->
                    navController.navigate(Screen.Channel.createRoute(channelId)) {
                        popUpTo(Screen.GroupChat.route) { inclusive = true }
                    }
                },
                onOpenChat = { cId, cName, cContact ->
                    navController.navigate(Screen.ChatDetail.createRoute(cId, cName, cContact))
                },
                onOpenGroup = { gId, tId ->
                    if (tId != null) {
                        navController.navigate(Screen.GroupChat.createTopicRoute(gId, tId))
                    } else {
                        navController.navigate(Screen.GroupChat.createRoute(gId))
                    }
                },
                onJoinByLink = { link ->
                    navController.navigate(Screen.Groups.createJoinRoute(link))
                },
                onAddContact = { peerId, peerName ->
                    navController.navigate(Screen.AddContact.createPeerRoute(peerId, peerName))
                },
            )
        }

        composable(
            route = Screen.Channel.route,
            arguments = listOf(
                navArgument("channelId") { type = NavType.StringType },
                navArgument("postId") { type = NavType.StringType; nullable = true; defaultValue = null },
            ),
        ) { backStackEntry ->
            ChannelScreen(
                postId = backStackEntry.arguments?.getString("postId"),
                onOpenComments = { channelId, topicId ->
                    navController.navigate(Screen.GroupChat.createTopicRoute(channelId, topicId))
                },
                onOpenAdmin = { channelId ->
                    navController.navigate(Screen.GroupAdmin.createRoute(channelId))
                },
                onBackClick = { navController.popBackStack() },
                onOpenChat = { chatId, contactName, contactId ->
                    navController.navigate(Screen.ChatDetail.createRoute(chatId, contactName, contactId))
                },
                onAddContact = { peerId, peerName ->
                    navController.navigate(Screen.AddContact.createPeerRoute(peerId, peerName))
                },
            )
        }

        composable(
            route = Screen.GroupAdmin.route,
            arguments = listOf(
                navArgument("groupId") { type = NavType.StringType },
            ),
        ) {
            GroupAdminScreen(
                onBackClick = { navController.popBackStack() },
                // Управление могло быть открыто прямо из чатов или уведомления.
                onLeftGroup = { returnAfterLeavingCommunity(navController) },
            )
        }

        composable(route = Screen.QrScanner.route) {
            val scanContext = LocalContext.current
            val scanScope = rememberCoroutineScope()
            // Сканер отдаёт весь прочитанный текст, разбор здесь.
            // InviteLinkParser понимает и p2p://invite/pk_... — именно такой
            // QR приложение показывает в профиле, раньше он уходил в тост
            // «Это не ссылка APU». В навигацию отдаём ВЕСЬ текст: в ссылке
            // есть имя контакта, без него карточка контакта беднее.
            val routeScanned: (String) -> Unit = { rawQr ->
                // QR «Мой код» - адрес сайта с кодом контакта в параметре
                // (`https://apu.clan.su/?apu=a/<узел>`). Камера без APU
                // открывает такой код как страницу установки, а установивший
                // APU наводит на тот же код сканером - здесь параметр снова
                // становится обычной ссылкой на контакт.
                val qrContent = com.vladimir.messenger.util.OfficialSite.contactFromQr(rawQr) ?: rawQr
                when {
                    GroupInviteLinks.parseTarget(qrContent) != null ->
                        navController.navigate(Screen.Groups.createJoinRoute(qrContent)) {
                            popUpTo(Screen.QrScanner.route) { inclusive = true }
                        }

                    InviteLinkParser.parse(qrContent) != null ->
                        navController.navigate(Screen.AddContact.createRoute(qrContent)) {
                            popUpTo(Screen.QrScanner.route) { inclusive = true }
                        }

                    else -> {
                        Toast.makeText(
                            scanContext,
                            scanContext.getString(R.string.qr_not_apu, qrContent.take(64)),
                            Toast.LENGTH_LONG,
                        ).show()
                        navController.popBackStack()
                    }
                }
            }
            QrScannerScreen(
                onBackClick = { navController.popBackStack() },
                onQrScanned = { qrContent ->
                    if (ShortLinks.isShortLink(qrContent)) {
                        // Короткая ссылка /s/<код> (её печатают на афишах и
                        // визитках): что за ней - группа, пост или контакт -
                        // знает только сервис. Спрашиваем и ведём по ответу.
                        scanScope.launch {
                            val full = withContext(Dispatchers.IO) {
                                runCatching {
                                    EntryPointAccessors
                                        .fromApplication(
                                            scanContext.applicationContext,
                                            LinkShortenerEntryPoint::class.java,
                                        )
                                        .linkShortener()
                                        .expandIfShort(qrContent)
                                }.getOrNull()
                            }
                            if (full == null || full == qrContent) {
                                Toast.makeText(
                                    scanContext,
                                    scanContext.getString(R.string.acvm_link_failed),
                                    Toast.LENGTH_LONG,
                                ).show()
                                navController.popBackStack()
                            } else {
                                routeScanned(full)
                            }
                        }
                    } else {
                        routeScanned(qrContent)
                    }
                }
            )
        }
    }
    }
    }
}

/**
 * Куда ведут кнопки нижней панели разделов.
 *
 * Собрано в одном месте: панель обязана вести себя одинаково на всех экранах,
 * а маршруты знает только навигация. `launchSingleTop` не даёт накапливать
 * копии одного раздела при перескоках туда-обратно; чаты - корень, поэтому на
 * них возвращаемся, а не кладём сверху ещё один экран.
 */
private fun mainTabActions(navController: NavHostController) = ApuTabActions(
    onChats = {
        navController.popBackStack(Screen.ChatList.route, inclusive = false)
    },
    onContacts = {
        navController.navigate(Screen.Contacts.route) { launchSingleTop = true }
    },
    onGroups = {
        navController.navigate(Screen.Groups.plain) { launchSingleTop = true }
    },
    onProfile = {
        navController.navigate(Screen.Profile.route) { launchSingleTop = true }
    },
    onSettings = {
        navController.navigate(Screen.Settings.route) { launchSingleTop = true }
    },
)
