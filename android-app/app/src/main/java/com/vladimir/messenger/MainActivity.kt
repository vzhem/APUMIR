package com.vladimir.messenger

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.WindowManager
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.data.group.GroupInviteLinks
import com.vladimir.messenger.data.group.invitePromptFor
import com.vladimir.messenger.data.link.LinkShortener
import com.vladimir.messenger.data.link.ShortLinks
import com.vladimir.messenger.data.link.ApuOpenLinks
import com.vladimir.messenger.data.call.CallIncoming
import com.vladimir.messenger.data.call.CallManager
import com.vladimir.messenger.data.call.CallStateMachine
import com.vladimir.messenger.service.CoreServerService
import com.vladimir.messenger.service.CoreStatus
import com.vladimir.messenger.service.UpdateChecker
import com.vladimir.messenger.service.UpdateDiagnosticsStore
import com.vladimir.messenger.ui.navigation.NavCallEntryPoint
import com.vladimir.messenger.service.UpdateNotifier
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuTextAction
import com.vladimir.messenger.ui.update.UpdateDialog
import com.vladimir.messenger.ui.update.UpdateDownloadMessages
import com.vladimir.messenger.MainViewModel
import com.vladimir.messenger.ui.navigation.Screen
import com.vladimir.messenger.ui.navigation.MessengerNavGraph
import com.vladimir.messenger.ui.components.AppSplash
import com.vladimir.messenger.ui.components.UsernameConflictDialog
import com.vladimir.messenger.ui.theme.P2PMessengerTheme
import com.vladimir.messenger.ui.theme.ThemeModeHolder
import com.vladimir.messenger.ui.theme.AppFontSizeHolder
import com.vladimir.messenger.ui.theme.AvatarHolder
import com.vladimir.messenger.ui.theme.UsernameHolder
import com.vladimir.messenger.ui.theme.WallpaperHolder
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import com.vladimir.messenger.data.repository.ContactRepository
import com.vladimir.messenger.service.BotApi
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.Alignment
import com.vladimir.messenger.data.referral.PendingReferralStore
import com.vladimir.messenger.data.referral.ReferralAttributionStore
import com.vladimir.messenger.data.referral.ReferralWire
import com.vladimir.messenger.util.InviteLinkParser
import com.vladimir.messenger.util.VerifiedReferralInviteLink

@EntryPoint
@InstallIn(SingletonComponent::class)
interface MainActivityEntryPoint {
    fun botApi(): BotApi
    fun contactRepository(): ContactRepository
    fun updateChecker(): UpdateChecker
    fun apkSeeder(): com.vladimir.messenger.data.update.ApkSeeder
    fun updateNotifier(): UpdateNotifier
    fun linkShortener(): LinkShortener
    /** Рассылка своего ранга собеседникам (знак VIP у имени). */
    fun heartGameNetwork(): com.vladimir.messenger.data.heartgame.HeartGameNetwork
    /** Сердечки профиля: карточка участника из таблицы лидеров игры. */
    fun heartRepository(): com.vladimir.messenger.data.heart.HeartRepository
    /** Строки чатов — для настоящего присутствия участника в карточке профиля. */
    fun chatRepository(): com.vladimir.messenger.data.repository.ChatRepository
    fun peerRankBroadcaster(): com.vladimir.messenger.data.rank.PeerRankBroadcaster
    /** Узлы-элита: общая карточка профиля и списки показывают VIP из одного потока. */
    fun peerRankStore(): com.vladimir.messenger.data.rank.PeerRankStore
    /** Запрос подписанного токена приглашения (пакет tokq) после добавления по ссылке. */
    fun referralAttributionSender(): com.vladimir.messenger.data.referral.ReferralAttributionSender
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    // Тактильный отклик на каждое нажатие во всём приложении: короткий «клик»
    // на тап и «долгое нажатие» на удержание. Прокрутка и перетаскивание без
    // отклика: палец заметно сдвинулся. Работает с системной настройкой вибрации.
    private var tapDownX = 0f
    private var tapDownY = 0f
    private var tapDownAt = 0L
    private var tapMoved = false

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tapDownX = ev.x
                tapDownY = ev.y
                tapDownAt = ev.eventTime
                tapMoved = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - tapDownX
                val dy = ev.y - tapDownY
                if (dx * dx + dy * dy > slop * slop) tapMoved = true
            }
            MotionEvent.ACTION_UP -> if (!tapMoved) {
                val held = ev.eventTime - tapDownAt
                window.decorView.performHapticFeedback(
                    if (held >= 450L) HapticFeedbackConstants.LONG_PRESS
                    else HapticFeedbackConstants.CONTEXT_CLICK,
                )
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            Log.i("MainActivity", "Notification permission granted")
            runCatching { com.vladimir.messenger.worker.IncomingNotificationRecoveryWorker.enqueue(applicationContext) }
                .onFailure { Log.w("MainActivity", "Local notification recovery could not be scheduled") }
            retryUpdateNotificationAfterPermission()
        } else {
            Log.w("MainActivity", "Notification permission denied")
        }
    }

    private var pendingContactInfo by mutableStateOf<Triple<String, String, String>?>(null)

    /**
     * Несла ли открытая ссылка подписанный токен приглашения. Короткая ссылка
     * `apu://` токен не несёт: после добавления контакта нужно запросить его
     * у пригласившего (tokq), иначе ранг не начислится.
     */
    private var pendingInviteHasToken by mutableStateOf(false)

    /** Ссылка-приглашение в группу: сначала спрашиваем разрешение, потом ведём в «Группы». */
    private var pendingGroupInviteLink by mutableStateOf<String?>(null)
    // Задача 78: «открыть место в APU» из расшаренного сообщения.
    private var pendingOpenTarget by mutableStateOf<ApuOpenLinks.Target?>(null)

    /**
     * Тап по уведомлению: (chatId, topicId) - куда вести. topicId null -
     * личный чат. Разбирается в NavGraph (там доступ к базам), здесь только
     * читаем extras и забываем их - повторный onCreate не ведёт снова.
     */
    private var pendingChatLink by mutableStateOf<Pair<String, String?>?>(null)

    /** Раунд 219: тап по напоминанию «Поддержать APU» - открыть этот экран. */
    private var pendingOpenSupport by mutableStateOf(false)
    private var pendingGroupInvite by mutableStateOf<String?>(null)
    private var updateRelease by mutableStateOf<UpdateChecker.ReleaseInfo?>(null)

    /** Версия, закрытая «Позже»: в этой сессии не показываем, более новую — покажем. */
    private var dismissedUpdateVersion: String? = null

    /**
     * Кнопка «Скачать» в окне обновления уже нажата и ждёт ответа.
     *
     * Раньше в окно всегда передавалось `isDownloading = false`, поэтому
     * кнопка оставалась живой, и каждое нажатие ставило в DownloadManager
     * новую загрузку — у людей качалось по два-три обновления (владелец,
     * 2026-10-29). Теперь окно блокирует кнопку до ответа, а от повторного
     * нажатия через полминуты защищает UpdateDownloadGate.
     */
    private var updateDownloadPending by mutableStateOf(false)

    /** Момент последней проверки обновления (повтор при возврате — не чаще 5 минут). */
    private var lastUpdateCheckAtMs = 0L

    /** Интервал повторных проверок обновления при возврате в приложение. */
    private val resumeUpdateCheckIntervalMs = 5L * 60 * 1000

    /** Стартовая проверка ждёт готовности ядра, а не стреляет в ещё пустой мост. */
    private var startupUpdateJob: Job? = null

    /** Один сетевой запрос обновления за раз: разрешение/возврат не плодят дубли. */
    private var updateCheckJob: Job? = null

    private var lastHandledInviteUri: String? = null
    private val viewModel: MainViewModel by viewModels()

    /**
     * Нужна ли обложка прямо сейчас. Правило живёт в [SplashSchedule]: первый
     * экран процесса - всегда с обложкой, возврат из фона после долгой паузы -
     * снова с обложкой, поворот экрана - без.
     */
    private val splashWanted = mutableStateOf(false)

    override fun onResume() {
        super.onResume()
        // A return from Android's notification settings may unblock local work.
        runCatching { com.vladimir.messenger.worker.IncomingNotificationRecoveryWorker.enqueue(applicationContext) }
            .onFailure { Log.w("MainActivity", "Local notification recovery could not be scheduled") }
        applyIncomingCallWake(intent)
        handleDeepLinkIntent(intent)
        maybeCheckForUpdates()
    }

    /**
     * Повторная проверка обновления при возврате в приложение. Стартовая
     * проверка (onCreate) одна и молчаливая: если в тот момент сеть ещё не
     * поднялась или GitHub ответил ошибкой (лимит запросов, таймаут),
     * объявление пропадало до перезапуска — телефоны «не видели обновление».
     * Теперь догоняем здесь: не чаще раза в 5 минут (лимит GitHub API —
     * 60 запросов/час), закрытая «Позже» версия в этой сессии не надоедает.
     */
    private fun maybeCheckForUpdates() {
        if (!com.vladimir.messenger.BuildConfig.APU_SELF_UPDATE) return
        if (startupUpdateJob?.isActive == true || updateCheckJob?.isActive == true) return
        val now = System.currentTimeMillis()
        if (now - lastUpdateCheckAtMs < resumeUpdateCheckIntervalMs) return
        lastUpdateCheckAtMs = now
        checkForUpdates()
    }

    /**
     * Холодный старт: ядро поднимается асинхронно. Прежний немедленный
     * авто-запрос видел `RustBridge.isRunning() == false` и молча откладывался,
     * а пятиминутный тормоз не давал повторить проверку при возврате.
     * Теперь ждём сигнал готовности (ограниченно, без опроса в цикле).
     */
    private fun startUpdateCheckAfterCoreReady(trigger: String = "startup") {
        if (!com.vladimir.messenger.BuildConfig.APU_SELF_UPDATE) return
        if (startupUpdateJob?.isActive == true || updateCheckJob?.isActive == true) return
        startupUpdateJob = lifecycleScope.launch {
            val startedAt = android.os.SystemClock.elapsedRealtime()
            val ready = withTimeoutOrNull(STARTUP_CORE_WAIT_MS) {
                CoreStatus.ready.first { it }
            } != null
            val waitedMs = android.os.SystemClock.elapsedRealtime() - startedAt
            UpdateDiagnosticsStore.recordStartupWait(applicationContext, ready, waitedMs)
            if (!ready) {
                Log.i("MainActivity", "Startup update check deferred: core is not ready yet")
                return@launch
            }
            lastUpdateCheckAtMs = System.currentTimeMillis()
            updateCheckJob = coroutineContext[Job]
            performUpdateCheck(manual = false, trigger = trigger)
        }
    }

    /** Разрешение выдали после первой проверки: сохранённая карточка не теряется. */
    private fun retryUpdateNotificationAfterPermission() {
        if (!com.vladimir.messenger.BuildConfig.APU_SELF_UPDATE) return
        val entryPoint = EntryPointAccessors.fromApplication(
            applicationContext,
            MainActivityEntryPoint::class.java,
        )
        val currentVersion = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        }.getOrDefault("")
        val pending = entryPoint.updateNotifier().notifyPendingOfficialRelease(currentVersion)
        if (pending != null) {
            if (pending.version != dismissedUpdateVersion) updateRelease = pending
            return
        }
        startUpdateCheckAfterCoreReady(trigger = "permission")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIncomingCallWake(intent)
        handleNotificationTap(intent)
        handleUpdateNotificationTap(intent)
        broadcastPeerRankIfNeeded()
        handleDeepLinkIntent(intent)
    }

    /**
     * Тап по уведомлению о сообщении: запоминаем, куда вести. Экран разберёт
     * (личный чат / тема группы / пост канала) и сбросит [pendingChatLink].
     */
    private fun handleNotificationTap(intent: Intent?) {
        // Раунд 219: напоминание «Поддержать APU» (без chatId - смотрим свой
        // extra первым и НЕ выходим раньше времени).
        if (intent?.getBooleanExtra(
                com.vladimir.messenger.data.support.SupportReminderNotifier.EXTRA_OPEN_SUPPORT,
                false,
            ) == true
        ) {
            pendingOpenSupport = true
            runCatching {
                intent.removeExtra(
                    com.vladimir.messenger.data.support.SupportReminderNotifier.EXTRA_OPEN_SUPPORT
                )
            }
        }
        val chatId = intent?.getStringExtra(
            com.vladimir.messenger.service.NotificationHelper.EXTRA_CHAT_ID
        ) ?: return
        if (chatId.isBlank()) return
        val topicId = intent.getStringExtra(
            com.vladimir.messenger.service.NotificationHelper.EXTRA_TOPIC_ID
        )?.takeIf { it.isNotBlank() }
        pendingChatLink = chatId to topicId
        // Extras забираем себе: иначе поворот экрана снова вёл бы по старому тапу.
        runCatching {
            intent.removeExtra(com.vladimir.messenger.service.NotificationHelper.EXTRA_CHAT_ID)
            intent.removeExtra(com.vladimir.messenger.service.NotificationHelper.EXTRA_TOPIC_ID)
        }
    }

    /**
     * Свой ранг - собеседникам (знак VIP у имени на их стороне).
     *
     * Рассылка сама решает, нужна ли она сейчас: ранг изменился с прошлого раза
     * или прошла неделя (см. `RankBroadcastPrefs`). Вызов на старте, а не в
     * `Application`: у приложения нет Hilt-инъекции, а этот вход уже есть.
     * Владелец ждёт появления знака у собеседников, поэтому рассылка не должна
     * зависеть от того, открывал ли он уведомление об обновлении.
     */
    private fun broadcastPeerRankIfNeeded() {
        runCatching {
            val entryPoint = EntryPointAccessors.fromApplication(
                applicationContext,
                MainActivityEntryPoint::class.java,
            )
            val broadcaster = entryPoint.peerRankBroadcaster()
            kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
            ).launch {
                runCatching { broadcaster.broadcastIfNeeded() }
                    .onFailure { Log.w(TAG_RANK, "peer rank broadcast failed: ${it.message}") }
            }
        }.onFailure { Log.w(TAG_RANK, "peer rank broadcast unavailable: ${it.message}") }
    }

    /**
     * Тап по системному уведомлению об обновлении. Официальная карточка уже
     * сохранена фоновым worker'ом, поэтому окно скачивания открывается без
     * повторного ожидания сети. Для предложения соседа остаётся понятный путь
     * в раздел обновлений, а параллельно запускаем ручную проверку сайта.
     */
    private fun handleUpdateNotificationTap(intent: Intent?) {
        if (!com.vladimir.messenger.BuildConfig.APU_SELF_UPDATE) return
        if (intent?.getBooleanExtra(UpdateNotifier.EXTRA_OPEN_UPDATE, false) != true) return
        runCatching { intent.removeExtra(UpdateNotifier.EXTRA_OPEN_UPDATE) }
        val entryPoint = EntryPointAccessors.fromApplication(
            applicationContext,
            MainActivityEntryPoint::class.java,
        )
        val currentVersion = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        }.getOrDefault("")
        val savedRelease = entryPoint.updateNotifier().pendingOfficialRelease(currentVersion)
        if (savedRelease != null) {
            updateRelease = savedRelease
            return
        }
        // Роевое объявление хранит файл у соседа, а не URL. Не обещаем
        // автоскачивание: подсказываем честный путь и сразу проверяем сайт.
        android.widget.Toast.makeText(
            applicationContext,
            "Обновление доступно. Откройте Настройки → Обновления, чтобы выбрать способ скачивания.",
            android.widget.Toast.LENGTH_LONG,
        ).show()
        checkForUpdates(manual = true)
    }

    private fun handleDeepLinkIntent(intent: Intent?) {
        val uri: Uri = intent?.data ?: return
        val rawUri = uri.toString()
        if (rawUri == lastHandledInviteUri) return

        // Ссылка-приглашение в группу. Разбираем ДО личных приглашений: у них
        // общая схема p2pmessenger://, различается только host (add / group).
        val groupInvite = GroupInviteLinks.parseTarget(rawUri)
        if (groupInvite != null) {
            lastHandledInviteUri = rawUri
            pendingGroupInviteLink = rawUri
            Log.i("MainActivity", "Group invite link accepted")
            return
        }

        // Задача 78: «открыть место в APU» - прямой переход в чат/тему/пост
        // без окна приглашения (ссылку прислали из чужого мессенджера).
        val openTarget = ApuOpenLinks.parse(rawUri)
        if (openTarget != null) {
            lastHandledInviteUri = rawUri
            pendingOpenTarget = openTarget
            return
        }

        // Короткая ссылка https://<хост>/s/<код>: что за ней - знает только
        // наш сервис. Спрашиваем его и дальше идём как с обычной ссылкой:
        // на канал, пост, группу или контакт.
        if (ShortLinks.isShortLink(rawUri)) {
            lastHandledInviteUri = rawUri
            resolveShortLink(rawUri)
            return
        }

        val verifiedReferral = VerifiedReferralInviteLink.verify(rawUri)
        if (verifiedReferral != null) {
            val pending = PendingReferralStore.saveVerified(applicationContext, verifiedReferral.token)
            if (pending == null) {
                Log.w("MainActivity", "Verified referral could not be persisted")
                return
            }
            // Самой записи в PendingReferralStore мало: отправляет атрибуцию
            // ReferralAttributionStore.sendPending при первом сообщении, а её
            // корневую запись здесь и закладываем. Без этого подписанная
            // HTTPS-ссылка добавляла бы контакт, но ранг не поднимала.
            ReferralAttributionStore.rememberInviter(
                applicationContext,
                pending.inviterNodeId,
                pending.inviterNodeId,
                ReferralWire.encode(pending.token),
            )
            lastHandledInviteUri = rawUri
            Log.i("MainActivity", "Verified referral link accepted")
            // Токен в ссылке есть и проверен: атрибуция уже сохранена,
            // запрос tokq не нужен.
            pendingInviteHasToken = true
            resolveInviteContact(pending.inviterNodeId, null, null)
            return
        }

        val invite = InviteLinkParser.parse(rawUri)
        if (invite == null) {
            Log.w("MainActivity", "Unsupported or invalid invite link")
            return
        }

        lastHandledInviteUri = rawUri
        // Ссылка может нести подписанный токен приглашения (его добавляет
        // OwnInvite.link). Подпись проверяется тем же путём, что и официальный
        // HTTPS-вариант выше; начисление у пригласившего случится после первого
        // отправленного сообщения (ChatRepository -> ReferralAttributionSender).
        rememberReferralToken(invite.nodeId, invite.referralToken)
        Log.i("MainActivity", "Legacy contact invite accepted")
        pendingInviteHasToken = !invite.referralToken.isNullOrBlank()
        resolveInviteContact(invite.nodeId, invite.publicKey, invite.displayName)
    }

    /**
     * Разворачивает короткую ссылку через сервис и передаёт полную ссылку в
     * обычный разбор. Пока идёт запрос, окно «Открыть пост?» не показываем:
     * его слова зависят от того, куда ведёт ссылка.
     */
    private fun resolveShortLink(shortLink: String) {
        lifecycleScope.launch {
            val entryPoint = EntryPointAccessors.fromApplication(
                applicationContext,
                MainActivityEntryPoint::class.java
            )
            val full = try {
                entryPoint.linkShortener().expandIfShort(shortLink)
            } catch (e: Exception) {
                Log.w("MainActivity", "Short link expand failed: ${e.javaClass.simpleName}")
                null
            }
            if (full == null || full == shortLink) {
                android.widget.Toast.makeText(
                    applicationContext,
                    "Не удалось открыть ссылку: нет связи с сервисом APU. Попробуйте позже.",
                    android.widget.Toast.LENGTH_LONG
                ).show()
                // Повторное нажатие той же ссылки должно сработать снова, а
                // onResume с тем же intent - нет: забываем ссылку и там, и там.
                lastHandledInviteUri = null
                intent?.data = null
                return@launch
            }
            Log.i("MainActivity", "Short link expanded")
            val openTarget = ApuOpenLinks.parse(full)
            if (openTarget != null) {
                pendingOpenTarget = openTarget
                return@launch
            }
            if (GroupInviteLinks.parseTarget(full) != null) {
                // Дальше как обычная ссылка на группу: сначала спрашиваем, потом
                // ведём в «Сообщества». Внутрь отдаём полную ссылку, чтобы
                // разбор и вход больше в сеть не ходили.
                pendingGroupInviteLink = full
                return@launch
            }
            val invite = InviteLinkParser.parse(full)
            if (invite == null) {
                Log.w("MainActivity", "Short link leads to an unsupported link")
                return@launch
            }
            rememberReferralToken(invite.nodeId, invite.referralToken)
            pendingInviteHasToken = !invite.referralToken.isNullOrBlank()
            resolveInviteContact(invite.nodeId, invite.publicKey, invite.displayName)
        }
    }

    private fun rememberReferralToken(nodeId: String, encodedToken: String?) {
        if (encodedToken.isNullOrBlank()) return
        val token = ReferralWire.decode(encodedToken)
        if (token == null) {
            Log.w("MainActivity", "Invite token is not valid base64url, attribution skipped")
            return
        }
        val verified = VerifiedReferralInviteLink.verifyToken(token)
        if (verified == null) {
            Log.w("MainActivity", "Invite token failed verification, attribution skipped")
            return
        }
        if (!verified.inviterNodeId.equals(nodeId, ignoreCase = true)) {
            Log.w("MainActivity", "Invite token does not match the node id in the link")
            return
        }
        val pending = PendingReferralStore.saveVerified(applicationContext, verified.token)
        if (pending == null) {
            Log.w("MainActivity", "Verified referral could not be persisted")
            return
        }
        ReferralAttributionStore.rememberInviter(
            applicationContext,
            nodeId,
            verified.inviterNodeId,
            ReferralWire.encode(verified.token),
        )
        Log.i("MainActivity", "Referral token from the invite link accepted")
    }

    private fun resolveInviteContact(nodeId: String, publicKey: String?, displayName: String?) {
        val fallbackName = displayName ?: "Contact ${nodeId.takeLast(6)}"
        pendingContactInfo = Triple(nodeId, publicKey ?: nodeId, fallbackName)

        // Best effort enrichment: registry data can improve display only. It cannot
        // create or upgrade referral attribution, which remains tied to the signed token.
        lifecycleScope.launch {
            try {
                val entryPoint = EntryPointAccessors.fromApplication(
                    applicationContext,
                    MainActivityEntryPoint::class.java
                )
                val nodeInfo = entryPoint.botApi().lookupNode(nodeId)
                if (nodeInfo != null) {
                    Log.i("MainActivity", "Invite registry lookup OK")
                    pendingContactInfo = Triple(
                        nodeInfo.nodeId,
                        nodeInfo.publicKey.ifBlank { publicKey ?: nodeInfo.nodeId },
                        nodeInfo.displayName.ifBlank { fallbackName }
                    )
                } else {
                    Log.i("MainActivity", "Invite registry lookup returned no data")
                }
            } catch (e: Exception) {
                Log.w("MainActivity", "Invite registry lookup failed: ${e.javaClass.simpleName}")
            }
        }
    }

    // Язык интерфейса выбирается в настройках и применяется до создания UI.
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.vladimir.messenger.ui.i18n.AppLanguageHolder.wrap(newBase))
    }

    /**
     * Пока экран перед человеком, запускается клиентское ядро для мгновенного
     * обмена. Фоновая остановка допускается после короткой паузы только когда
     * настроен push; без него ядро сохраняется ради входящих. Серверный режим
     * остаётся постоянно подключённым.
     */
    override fun onStart() {
        super.onStart()
        com.vladimir.messenger.data.diagnostics.ThermalCpuDiagnostics.setForeground(true)
        com.vladimir.messenger.service.DeliveryCadence.setForeground(true)
        startCoreServiceIfIdentityReady()
        com.vladimir.messenger.service.ForegroundRecovery.onForeground(lifecycleScope)
    }

    override fun onStop() {
        com.vladimir.messenger.data.diagnostics.ThermalCpuDiagnostics.setForeground(false)
        com.vladimir.messenger.service.DeliveryCadence.setForeground(false)
        com.vladimir.messenger.service.ForegroundRecovery.onBackground()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Обложка перед входом: показывается при запуске приложения, как в
        // Telegram. Раньше тёплое ядро отменяло её полностью, и на телефонах,
        // где ядро живёт в фоне, обложку не видели вовсе. Поворот экрана её не
        // повторяет - решение принимает SplashGate.
        splashWanted.value =
            com.vladimir.messenger.ui.components.SplashSchedule.gate.onScreenCreated(
                android.os.SystemClock.elapsedRealtime(),
            )
        applyIncomingCallWake(intent)

        requestNotificationPermission()
        requestIgnoreBatteryOptimizations()
        requestFullScreenIntentPermission()
        // The core starts from onStart (foreground UI) for an ordinary client;
        // the Application starts it in the background only for explicit server mode.
        startUpdateCheckAfterCoreReady()
        // Раунд 251: убираем из «Скачанных» наш мусор `.trashed-*APU*` -
        // остатки старых APK обновлений, которые DownloadManager не стирает,
        // а переименовывает. В фоне, на загрузку экрана не влияет.
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            com.vladimir.messenger.data.update.DownloadTrashCleanup.clean(applicationContext)
            // Раунд 265: держим в «Скачанных» максимум один свежий APK -
            // установленные и старые версии удаляются сами при старте.
            com.vladimir.messenger.data.update.DownloadTrashCleanup.cleanOldApks(applicationContext)
        }
        handleNotificationTap(intent)
        handleUpdateNotificationTap(intent)

        ThemeModeHolder.init(this)
        com.vladimir.messenger.data.translate.TranslationSettings.init(this)
        AppFontSizeHolder.init(this)
        WallpaperHolder.init(this)
        com.vladimir.messenger.ui.theme.WallpaperTintHolder.init(this)
        com.vladimir.messenger.data.swarm.SwarmSettings.init(this)
        com.vladimir.messenger.data.swarm.OnlineHelperSettings.init(this)
        com.vladimir.messenger.data.swarm.StorageSettings.init(this)
        com.vladimir.messenger.data.swarm.ServerMode.init(this)
        UsernameHolder.init(this)
        AvatarHolder.init(this)
        com.vladimir.messenger.data.profile.VideoAvatarStore.init(this)
        com.vladimir.messenger.data.profile.ProfileBackgroundStore.init(this)
        // День рождения: своя дата с галочкой видимости и даты друзей,
        // пришедшие роевой рассылкой (`bday`).
        com.vladimir.messenger.data.profile.BirthdayStore.init(this)
        com.vladimir.messenger.data.profile.PeerBirthdayStore.init(this)
        com.vladimir.messenger.data.profile.EmojiStatusStore.init(this)
        com.vladimir.messenger.data.profile.InvitePrivacyStore.init(this)
        com.vladimir.messenger.data.location.MapAppPreferenceStore.initialize(this)
        com.vladimir.messenger.data.notification.FlashlightAlertStore.initialize(this)
        setContent {
            val themeMode by ThemeModeHolder.mode.collectAsStateWithLifecycle()
            // Обложка перед входом. Правило - в SplashGate: первый экран
            // процесса и возврат из фона после долгой паузы показывают её,
            // тёплое ядро больше её не отменяет.
            val showSplash by splashWanted
            // Роевой спор за @имя: система сняла наше имя - просим новое.
            val usernameConflict by UsernameHolder.conflict.collectAsStateWithLifecycle()
            P2PMessengerTheme(themeMode = themeMode) {
                if (usernameConflict) {
                    UsernameConflictDialog()
                }
                // Слой полёта реакций рисуется в самом конце (см. ниже), чтобы
                // значок летел ПОВЕРХ списка и пузырей, а не обрезался ими.
                if (showSplash) {
                    AppSplash(onFinished = { splashWanted.value = false })
                } else {
                val pendingContact = pendingContactInfo
                Log.d("MainActivity", "Checking dialog: pendingContact=${pendingContact != null}")
                
                if (pendingContact != null) {
                    ApuSettingsDialog(
                        onDismissRequest = { pendingContactInfo = null; pendingInviteHasToken = false },
                        title = { androidx.compose.material3.Text("Добавить контакт?") },
                        text = {
                            androidx.compose.material3.Text(
                                "Найдено: ${pendingContact.third}\n\nДобавить в список контактов?"
                            )
                        },
                        confirmButton = {
                            ApuTextAction(
                                label = "Добавить",
                                onClick = {
                                val (nodeId, publicKey, displayName) = pendingContact
                                val inviteHasToken = pendingInviteHasToken
                                pendingContactInfo = null
                                pendingInviteHasToken = false

                                val entryPoint = EntryPointAccessors.fromApplication(
                                    applicationContext,
                                    MainActivityEntryPoint::class.java
                                )
                                val contactRepo = entryPoint.contactRepository()

                                lifecycleScope.launch {
                                    val result = contactRepo.addContact(displayName, nodeId)
                                    val alreadyExists =
                                        result.exceptionOrNull()?.message == "Contact already exists"
                                    if (result.isSuccess) {
                                        Log.i("MainActivity", "Contact added: $displayName")
                                    } else if (!alreadyExists) {
                                        Log.e("MainActivity", "Failed to add contact: ${result.exceptionOrNull()?.message}")
                                    }
                                    // Короткая ссылка токен не несёт: просим
                                    // подпись у пригласившего (tokq), иначе
                                    // ранг не начислится. Тот же путь, что и
                                    // в AddContactViewModel.requestReferralToken;
                                    // повторное открытие ссылки чинит и контакт,
                                    // добавленный раньше без атрибуции.
                                    if (!inviteHasToken && (result.isSuccess || alreadyExists)) {
                                        entryPoint.referralAttributionSender()
                                            .requestToken(nodeId)
                                    }
                                }
                            },
                            )
                        },
                        dismissButton = {
                            ApuTextAction(label = "Отмена", onClick = { pendingContactInfo = null; pendingInviteHasToken = false })
                        }
                    )
                }

                val pendingGroupLink = pendingGroupInviteLink
                if (pendingGroupLink != null) {
                    // Слова зависят от ссылки: пост канала, канал или группа.
                    // Одно окно «Войти в группу?» на всё путало тех, кто
                    // пришёл по пересланной ссылке на пост.
                    val prompt = remember(pendingGroupLink) {
                        invitePromptFor(GroupInviteLinks.parseTarget(pendingGroupLink))
                    }
                    ApuSettingsDialog(
                        onDismissRequest = { pendingGroupInviteLink = null },
                        title = { androidx.compose.material3.Text(prompt.title) },
                        text = { androidx.compose.material3.Text(prompt.body) },
                        confirmButton = {
                            ApuTextAction(
                                label = prompt.confirm,
                                onClick = {
                                pendingGroupInviteLink = null
                                pendingGroupInvite = pendingGroupLink
                            },
                            )
                        },
                        dismissButton = {
                            ApuTextAction(
                                label = "Отмена",
                                onClick = { pendingGroupInviteLink = null },
                            )
                        }
                    )
                }

                // иалог обновления
                val currentUpdate = updateRelease
                if (currentUpdate != null) {
                    UpdateDialog(
                        releaseInfo = currentUpdate,
                        isDownloading = updateDownloadPending,
                        onDownloadClick = {
                            // Второй тап в том же кадре: окно ещё не успело
                            // перерисоваться, и кнопка визуально жива.
                            if (!updateDownloadPending) {
                                updateDownloadPending = true
                                val entryPoint = EntryPointAccessors.fromApplication(
                                    applicationContext,
                                    MainActivityEntryPoint::class.java
                                )
                                val checker = entryPoint.updateChecker()
                                lifecycleScope.launch {
                                    val attempt = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        runCatching {
                                            // An explicit update tap prefers the site, even if a
                                            // neighbour is already offering/receiving the update.
                                            val seeder = entryPoint.apkSeeder()
                                            seeder.cancelDownload()
                                            seeder.cancelPatchDownload()
                                            checker.downloadApk(currentUpdate, preferOfficial = true)
                                        }
                                    }
                                    attempt.onSuccess { id ->
                                        updateRelease = null
                                        android.widget.Toast.makeText(
                                            applicationContext,
                                            UpdateDownloadMessages.forStarted(applicationContext, id),
                                            android.widget.Toast.LENGTH_LONG,
                                        ).show()
                                    }.onFailure { error ->
                                        android.widget.Toast.makeText(
                                            applicationContext,
                                            UpdateDownloadMessages.forError(applicationContext, error),
                                            android.widget.Toast.LENGTH_LONG,
                                        ).show()
                                    }
                                    updateDownloadPending = false
                                }
                            }
                        },
                        onDismissClick = {
                            // Отложили «Позже»: эту версию в этой сессии
                            // больше не показываем (более новую — покажем).
                            dismissedUpdateVersion = currentUpdate.version
                            updateRelease = null
                        }
                    )
                }

                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                if (uiState.isLoading) {
                    androidx.compose.foundation.layout.Box(
                        modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                        contentAlignment = androidx.compose.ui.Alignment.Center
                    ) {
                        androidx.compose.material3.CircularProgressIndicator()
                    }
                } else {
                    MessengerNavGraph(
                        startDestination = if (uiState.hasIdentity)
                            Screen.ChatList.route
                        else
                            Screen.Onboarding.route,
                        initialGroupInvite = pendingGroupInvite,
                        pendingChatLink = pendingChatLink,
                        onChatLinkConsumed = { pendingChatLink = null },
                        pendingOpenLink = pendingOpenTarget,
                        onOpenLinkConsumed = { pendingOpenTarget = null },
                        pendingOpenSupport = pendingOpenSupport,
                        onSupportLinkConsumed = { pendingOpenSupport = false },
                    )
                }
                if (!uiState.isLoading && uiState.hasIdentity) {
                    val heartNetwork = remember { EntryPointAccessors.fromApplication(applicationContext,
                        MainActivityEntryPoint::class.java).heartGameNetwork() }
                    com.vladimir.messenger.ui.components.HeartGameOverlay(heartNetwork)
                }
                }
                // Полёт реакции - самым верхним слоем приложения. Внутри
                // списка значок обрезался бы краем пузыря, а здесь он
                // свободно уходит вверх через весь экран. Слой прозрачен для
                // касаний и появляется только на время полёта.
                com.vladimir.messenger.ui.components.ReactionFlightOverlay()
            }
        }
    }

    private fun startCoreServiceIfIdentityReady() {
        val identityPrefs = getSharedPreferences("p2p_prefs", MODE_PRIVATE)
        if (identityPrefs.getBoolean("identity_created", false) &&
            com.vladimir.messenger.data.security.DeviceIdentityMarker.isPresent(applicationContext)
        ) {
            // A fresh install creates the identity in onboarding, after
            // Application.onCreate skipped push startup. Without this retry the
            // phone could stay unregistered until the next process start.
            com.vladimir.messenger.data.push.PushServiceLocator.onStartup(applicationContext)
            startCoreService()
        } else {
            Log.i("MainActivity", "core start deferred until local identity exists")
        }
    }

    private fun startCoreService() {
        val intent = Intent(this, CoreServerService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun requestIgnoreBatteryOptimizations() {
        try {
            val pm = getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                val intent = android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = android.net.Uri.parse("package:$packageName")
                }
                startActivity(intent)
                Log.i("MainActivity", "Requested ignore battery optimizations")
            } else {
                Log.d("MainActivity", "Already ignoring battery optimizations")
            }
        } catch (e: Exception) {
            Log.w("MainActivity", "Failed to request battery optimization exemption", e)
        }
    }

    private fun checkForUpdates(manual: Boolean = false, trigger: String = if (manual) "manual" else "foreground") {
        if (startupUpdateJob?.isActive == true || updateCheckJob?.isActive == true) return
        lastUpdateCheckAtMs = System.currentTimeMillis()
        updateCheckJob = lifecycleScope.launch {
            performUpdateCheck(manual = manual, trigger = trigger)
        }
    }

    private suspend fun performUpdateCheck(manual: Boolean, trigger: String) {
        try {
            val entryPoint = EntryPointAccessors.fromApplication(
                applicationContext,
                MainActivityEntryPoint::class.java,
            )
            val updateChecker = entryPoint.updateChecker()
            val appVersion = try {
                packageManager.getPackageInfo(packageName, 0).versionName ?: "v0.0.0"
            } catch (_: Exception) {
                // Имя версии нужно только для проверки обновлений:
                // без него запрос уйдёт с "v0.0.0" и всё равно сработает.
                "v0.0.0"
            }
            val release = updateChecker.checkForUpdate(appVersion, manual = manual, trigger = trigger)
            if (release != null) {
                if (release.version == dismissedUpdateVersion) {
                    // Эту версию уже отложили «Позже» в этой сессии —
                    // не показываем окно снова; более новую покажем.
                    Log.d("MainActivity", "Update ${release.version} dismissed earlier this session")
                    return
                }
                // Экранная карточка и системное уведомление — один релиз.
                // Notifier сам отсекает дубли и не «съедает» версию при запрете.
                entryPoint.updateNotifier().notifyOfficialRelease(release)
                Log.i("MainActivity", "New version available: ${release.version}")
                updateRelease = release
            } else {
                Log.d("MainActivity", "App is up to date (or check skipped: no network/limit)")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("MainActivity", "Update check failed: ${e.message}")
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestNotificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /**
     * Входящий звонок поверх блокировки: без этого полноэкранное уведомление
     * на Android 10+ не зажигает экран и не снимает ключ.
     */
    private fun applyIncomingCallWake(intent: Intent?) {
        val launch = CallIncoming.isIncomingLaunch(
            intent?.getStringExtra(CallManager.EXTRA_OPEN_CALL),
            intent?.getBooleanExtra(CallIncoming.EXTRA_ANSWER, false) == true,
        )
        val ringing = runCatching {
            EntryPointAccessors.fromApplication(applicationContext, NavCallEntryPoint::class.java)
                .callManager().uiState.value.phase == CallStateMachine.Phase.INCOMING
        }.getOrDefault(false)
        val on = launch || ringing
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(on)
            setTurnScreenOn(on)
        } else {
            @Suppress("DEPRECATION")
            if (on) {
                window.addFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                        WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                )
            } else {
                window.clearFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                        WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                )
            }
        }
        if (on) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching {
                    getSystemService(KeyguardManager::class.java)
                        ?.requestDismissKeyguard(this, null)
                }
            }
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    /** Android 14+: без этого системного права входящий звонок не выходит на весь экран. */
    private fun requestFullScreenIntentPermission() {
        if (Build.VERSION.SDK_INT < 34) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.canUseFullScreenIntent()) return
        val pm = getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        // Не наслаивать второе системное окно на запрос оптимизации батареи.
        if (!pm.isIgnoringBatteryOptimizations(packageName)) return
        val prefs = getSharedPreferences("p2p_prefs", MODE_PRIVATE)
        if (prefs.getBoolean("fsi_asked", false)) return
        prefs.edit().putBoolean("fsi_asked", true).apply()
        runCatching {
            startActivity(
                Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
                    data = Uri.parse("package:$packageName")
                },
            )
        }.onFailure { Log.w("MainActivity", "full-screen intent settings: ${it.message}") }
    }

    private companion object {
        /** Тег журнала передачи ранга: ищем по нему при разборе на телефоне. */
        const val TAG_RANK = "PeerRank"

        /** Сколько ждём готовности ядра на холодном старте, без вечного ожидания. */
        const val STARTUP_CORE_WAIT_MS = 60_000L
    }
}
