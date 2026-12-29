package com.vladimir.messenger

import android.app.Application
import android.util.Log
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.launch
import com.vladimir.messenger.data.security.DeviceIdentityMarker
import com.vladimir.messenger.data.diagnostics.ApplicationStartupDiagnostics
import com.vladimir.messenger.data.diagnostics.ApplicationStartupProgress
import com.vladimir.messenger.data.file.FileTransferRankPolicy
import com.vladimir.messenger.data.referral.ReferralRankStore
import com.vladimir.messenger.worker.ProxyCollectorWorker
import com.vladimir.messenger.worker.RelayWakeWorker
import com.vladimir.messenger.worker.UpdateCheckWorker
import androidx.work.WorkManager
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.NetworkType
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.Constraints
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class MessengerApplication : Application(), coil.ImageLoaderFactory, androidx.work.Configuration.Provider {
    @javax.inject.Inject lateinit var workerFactory: androidx.hilt.work.HiltWorkerFactory
    @javax.inject.Inject lateinit var obsoleteSameDeviceRegistrationCleanup:
        com.vladimir.messenger.data.security.ObsoleteSameDeviceRegistrationCleanup
    /** Обмен видеоаватарами с контактами: анонсы, просьбы, повторы. */
    @javax.inject.Inject lateinit var avatarVideos:
        com.vladimir.messenger.data.avatavideo.AvatarVideoCoordinator
    /** Привязка профиля к физическому устройству и автоотзыв дублей после переустановки. */
    @javax.inject.Inject lateinit var deviceIdentities:
        com.vladimir.messenger.data.security.DeviceIdentityCoordinator
    /** Записи о завершённых звонках в личных чатах (кто звонил, длительность, пропущенные). */
    @javax.inject.Inject lateinit var callHistory:
        com.vladimir.messenger.data.call.CallHistoryRecorder

    /**
     * Задачи WorkManager идут через обёртку, которая называет каждый запуск.
     *
     * Отчёт `apu-diag/6` (2026-11-24) показал ≈85 минут CPU в четырёх потоках
     * `WM.task-1..4` — это пул, а не задача, поэтому виновника по отчёту было не
     * назвать. `MeasuredWorkerFactory` даёт измерению имя класса задачи
     * (`pushwake`, `maintenance`, …), сама работа не меняется.
     */
    override val workManagerConfiguration: androidx.work.Configuration
        get() = androidx.work.Configuration.Builder()
            .setWorkerFactory(
                com.vladimir.messenger.data.diagnostics.MeasuredWorkerFactory(workerFactory),
            )
            .build()

    /**
     * Общий ImageLoader Coil С декодером GIF: без него AsyncImage рисует
     * только первый кадр. Гифки в темах групп (v11.74.14) оживают сами.
     */
    override fun newImageLoader(): coil.ImageLoader =
        coil.ImageLoader.Builder(this)
            // Coil downloads GIF catalog previews independently of BotApi.
            // Intercept before DNS/connect, not at an already-connected socket;
            // deny redirects so they cannot escape the same gate.
            .okHttpClient {
                okhttp3.OkHttpClient.Builder()
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .addInterceptor { chain ->
                        // Image URLs in messages/catalogs are untrusted. A host
                        // spelling like "10.evil.example" must not pass as a
                        // LAN address, and resolving names here would itself
                        // leak DNS. Local pictures use file/content/byte data,
                        // not HTTP; refuse *all* automatic HTTP previews while
                        // an authenticated swarm route exists.
                        if (!com.vladimir.messenger.data.RustBridge.externalTransportAllowed()) {
                            throw java.io.IOException("swarm-first: automatic HTTP image deferred")
                        }
                        chain.proceed(chain.request())
                    }
                    .build()
            }
            .components {
                // API 28+: системный декодер (GIF и анимированный WebP);
                // младше: встроенный декодер GIF (minSdk 26-27).
                if (android.os.Build.VERSION.SDK_INT >= 28) {
                    add(coil.decode.ImageDecoderDecoder.Factory())
                }
                add(coil.decode.GifDecoder.Factory())
            }
            .build()


    override fun onCreate() {
        ApplicationStartupDiagnostics.progress.start()
        com.vladimir.messenger.data.diagnostics.ThermalCpuDiagnostics.setForeground(false)
        super.onCreate()
        com.vladimir.messenger.data.swarm.ServerMode.init(this)
        // Чёрный список — до службы: отсечения на приёме сообщений читают его с первых минут.
        com.vladimir.messenger.data.block.BlocklistStore.init(this)
        ApplicationStartupDiagnostics.progress.advance(ApplicationStartupProgress.Phase.PREPARING)
        // Политика пути доставки и kill-switch IPv6 — ДО старта службы: ядро
        // применяет запомненное в момент привязки сокетов, а не после первого
        // колбэка сети. Иначе выключенный IPv6 успевал подняться на `[::]`
        // до того, как `NetworkMonitor` узнает о сети.
        com.vladimir.messenger.data.swarm.NetworkPathSettings.applyToCore(this)
        // Свой брокер — тоже до старта службы: список брокеров читается, когда
        // поднимается MQTT-сессия, и опоздавшее значение не применилось бы до
        // перезапуска приложения.
        com.vladimir.messenger.data.swarm.BrokerSettings.applyToCore(this)
        // Пользовательский IPv6-прокси из раздела «Сеть» — тоже до старта службы.
        com.vladimir.messenger.data.swarm.Ipv6NetworkSettings.applyToCore(this)
        com.vladimir.messenger.data.pairing.DevicePairingController.attach(this)
        // Сегментер кадра поднимает ML Kit сам (провайдер из манифеста удалён),
        // поэтому контекст нужен ему до первого кадра звонка или истории.
        com.vladimir.messenger.data.background.PersonSegmenter.attach(this)
        com.vladimir.messenger.data.story.StoryStore.attach(this)
        // Суточные пики онлайна сети для «Логов» (владелец 2026-12-24).
        com.vladimir.messenger.data.diagnostics.NetworkOnlineDays.attach(this.filesDir)
        // Видеоаватары собеседников: догоняющие просьбы, анонс своего, уборка.
        avatarVideos.start()
        // Якорь физического устройства и синхронизация подсказки профиля в APU_VAULT.
        deviceIdentities.start()
        // История звонков: наблюдатель завершённых звонков пишет записи в личные чаты.
        callHistory.start()
        // Отклики на истории (значки и комментарии) живут своим снимком и
        // поднимаются вместе с лентой: до attach книга откликов пуста.
        com.vladimir.messenger.data.story.StoryFeedbackStore.attach(this)
        // Отметка в журнале «Логов»: владелец видит, с какого момента
        // собраны события, и не путает свежий запуск со старым.
        com.vladimir.messenger.data.diagnostics.TransferDiagnostics.record(
            "app",
            "процесс приложения запущен",
        )
        ApplicationStartupDiagnostics.progress.advance(ApplicationStartupProgress.Phase.RESTORING)
        // Резервная копия, подготовленная к восстановлению, ложится на место
        // здесь - до Room, сервисов и воркеров, пока базу никто не открыл.
        if (com.vladimir.messenger.data.backup.ProfileBackup.applyStagedIfAny(applicationContext)) {
            Log.i("MessengerApp", "Profile restored from backup on startup")
        }
        // Must run before Room/services/workers can observe restored stale state.
        DeviceIdentityMarker.discardIfRestored(applicationContext)
        ApplicationStartupDiagnostics.progress.advance(ApplicationStartupProgress.Phase.IDENTITY_HISTORY)
        // Backfill the same-device identity ledger for profiles created before
        // this feature.  The raw id remains in ordinary prefs only while the
        // current profile is active; the history marker is a Keystore alias.
        runCatching {
            val currentNode = getSharedPreferences("p2p_prefs", MODE_PRIVATE)
                .getString("node_id", null)
            if (!currentNode.isNullOrBlank()) {
                com.vladimir.messenger.data.security.DeviceIdentityHistory
                    .remember(applicationContext, currentNode)
            }
        }.onFailure { Log.w("MessengerApp", "identity history backfill skipped", it) }
        ApplicationStartupDiagnostics.progress.advance(ApplicationStartupProgress.Phase.OBSOLETE_CLEANUP)
        // On an app update, remove every obsolete identity proven to have been
        // created by this installation before the core can receive old gossip.
        // The Keystore owner marker makes this idempotent and survives logout.
        runCatching {
            val result = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                obsoleteSameDeviceRegistrationCleanup.runForCurrentBuild()
            }
            if (result.removedOwners > 0 || result.failedOwners > 0) {
                Log.i(
                    "MessengerApp",
                    "same-device obsolete identity cleanup: " +
                        "removed=${result.removedOwners}, failed=${result.failedOwners}",
                )
            }
        }.onFailure { Log.w("MessengerApp", "same-device identity cleanup skipped", it) }
        ApplicationStartupDiagnostics.progress.advance(ApplicationStartupProgress.Phase.AFTER_CLEANUP)
        com.vladimir.messenger.data.diagnostics.OperationalDiagnostics.install(this)
        // Сторож главного потока: зависание интерфейса (ANR без падения)
        // оставляет след со стеком — CrashTrace такое не ловит (диаг 2026-12-28).
        com.vladimir.messenger.data.diagnostics.MainStallWatchdog.install(this)
        // Мёртвый провал прошлого процесса (убили/выключили/остановили, а
        // сторож не поднял): долговечный счётчик для отчёта «Логи».
        com.vladimir.messenger.data.diagnostics.OperationalDiagnostics.noteSurvivalCheck(
            com.vladimir.messenger.service.DeliveryAssurance.lastAliveMs(this),
            com.vladimir.messenger.service.DeliveryAssurance.plannedStopMs(this),
            System.currentTimeMillis(),
        )
        com.vladimir.messenger.data.diagnostics.RuntimeDiagnostics.install(this)
        // След последнего падения: рано, чтобы поймать падение любого экрана.
        com.vladimir.messenger.data.diagnostics.CrashTrace.install(this)
        // р236: черновики сообщений (недописанный текст поля ввода).
        com.vladimir.messenger.data.draft.DraftStore.attach(applicationContext)
        createNotificationChannels()
        com.vladimir.messenger.service.UpdateNotifier(applicationContext).ensureChannel()
        // Recover a user-requested APK if DownloadManager finished while our process was gone.
        com.vladimir.messenger.worker.OfficialUpdateMonitor.restore(applicationContext)
        scheduleUpdateChecks()
        scheduleBoundedRelayWake()
        // Local Room notification work must not depend on the core service being allowed to start.
        runCatching { com.vladimir.messenger.worker.IncomingNotificationRecoveryWorker.schedule(applicationContext) }
            .onFailure { Log.w("MessengerApp", "Local notification recovery scheduling deferred", it) }
        scheduleServiceWatchdog()
        scheduleGroupInfoResync()
        // Самоконтроль нагрузки: раз в минуту сравниваем трату CPU с бюджетом и,
        // если телефон занят больше позволенного, уступаем посредничество.
        // Решение уходит тем же флагом, что уже знает ядро, — новых путей нет.
        com.vladimir.messenger.data.swarm.ForeignTransitGovernor.install(applicationContext)
        // Замер «чем заняты самые горячие потоки» — раз в минуту, чтобы в отчёте
        // было не случайное состояние, а то, что повторялось всю сессию.
        com.vladimir.messenger.data.diagnostics.HotspotSampler.install()
        runCatching { com.vladimir.messenger.data.maintenance.AutomaticMaintenance.schedule(this) }
            .onFailure { Log.w("MessengerApp", "Maintenance scheduling deferred", it) }
        // Restore work after a crash between committing a hidden letter and enqueueing its timer.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
            runCatching {
                com.vladimir.messenger.worker.ScheduledSendWorker.restore(applicationContext)
                com.vladimir.messenger.data.schedule.DeferredInboxStore.pending(applicationContext).forEach { (key, at) ->
                    com.vladimir.messenger.worker.DeferredRevealWorker.enqueue(applicationContext, key, at)
                }
            }.onFailure { Log.w("MessengerApp", "Deferred work recovery failed", it) }
        }
        // Раунд 260: ядро стартует как можно раньше, но только после того,
        // как на этой установке действительно создана identity. Раньше этот
        // безусловный старт поднимал Anonymous-движок прямо на экране
        // онбординга. CreateIdentityUseCase затем видел уже работающий движок,
        // забирал его временный адрес и launcher получал другую/пустую identity
        // вместо аккаунта телефона.
        val identityPrefs = getSharedPreferences("p2p_prefs", MODE_PRIVATE)
        val localIdentityReady = identityPrefs.getBoolean("identity_created", false) &&
            DeviceIdentityMarker.isPresent(applicationContext)
        if (localIdentityReady && (com.vladimir.messenger.data.swarm.ServerMode.isEnabled(applicationContext) ||
                !com.vladimir.messenger.service.ClientPushReceiveAvailability.isReady(applicationContext))
        ) {
            // Server mode always stays online; clients keep the core until a
            // configured push path can replace persistent background delivery.
            runCatching {
                val coreIntent = android.content.Intent(this, com.vladimir.messenger.service.CoreServerService::class.java)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    startForegroundService(coreIntent)
                } else {
                    startService(coreIntent)
                }
            }.onFailure { android.util.Log.w("MessengerApp", "early server core start skipped: ${it.message}") }
        } else if (!localIdentityReady) {
            android.util.Log.i("MessengerApp", "early core start deferred: local identity is not ready")
        } else {
            android.util.Log.i("MessengerApp", "early core start deferred: ordinary client waits for foreground or push")
        }

        // Remove old self-enqueued wake jobs even if identity is not ready.
        com.vladimir.messenger.data.push.DisabledPushWorkCleanup.onStartup(applicationContext)

        // Remote push: a no-op in every released build. Only a build that is
        // Firebase-configured, explicitly marked as a push test build *and* has
        // a reviewed endpoint host installs the periodic repair job and asks for
        // a registration attempt here. Nothing below runs while it is disabled,
        // and the call never starts a network request by itself.
        if (localIdentityReady) {
            com.vladimir.messenger.data.push.PushServiceLocator.onStartup(applicationContext)
        }

        // Automatic collection is an Organizer (20 qualified referrals) entitlement.
        try {
            val qualified = ReferralRankStore.qualifiedDirectCount(applicationContext)
            val workManager = WorkManager.getInstance(applicationContext)
            if (com.vladimir.messenger.data.settings.ProxyFeature.AVAILABLE &&
                FileTransferRankPolicy.canUseAutomaticProxy(qualified)) {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val collectRequest = PeriodicWorkRequestBuilder<ProxyCollectorWorker>(6, TimeUnit.HOURS)
                    .setConstraints(constraints)
                    .build()
                workManager.enqueueUniquePeriodicWork(
                    ProxyCollectorWorker.WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    collectRequest
                )
                Log.i("MessengerApp", "Rank-entitled proxy collector scheduled")
            } else {
                workManager.cancelUniqueWork(ProxyCollectorWorker.WORK_NAME)
                Log.i("MessengerApp", "Automatic proxy collector disabled or locked below rank 20")
            }
        } catch (e: Exception) {
            Log.e("MessengerApp", "Failed to apply proxy collector entitlement", e)
        }
        ApplicationStartupDiagnostics.progress.finish()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        com.vladimir.messenger.data.diagnostics.RuntimeDiagnostics.memoryTrim(level)
    }

    /** Background update checks are a server-mode convenience; clients check on foreground open. */
    private fun scheduleUpdateChecks() {
        try {
            val workManager = WorkManager.getInstance(applicationContext)
            if (!com.vladimir.messenger.data.swarm.ServerMode.isEnabled(applicationContext)) {
                workManager.cancelUniqueWork(com.vladimir.messenger.worker.UpdateCheckWorker.WORK_NAME)
                Log.i("MessengerApp", "periodic update check cancelled: clients check on foreground open")
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(
                12L,
                TimeUnit.HOURS,
                3L,
                TimeUnit.HOURS,
            )
                .setInitialDelay(15L, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            workManager.enqueueUniquePeriodicWork(
                UpdateCheckWorker.WORK_NAME,
                // Не перестраиваем отсчёт при каждом холодном старте: иначе
                // телефон, который открывают часто и ненадолго, мог бы вечно
                // не дойти до фоновой проверки.
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        } catch (error: Exception) {
            Log.e("MessengerApp", "Failed to schedule update checks", error)
        }
    }

    /** M8-E slice 1: OS-managed bounded wake, без exact alarm/вечного foreground. */
    private fun scheduleBoundedRelayWake() {
        try {
            val workManager = WorkManager.getInstance(applicationContext)
            if (!com.vladimir.messenger.data.swarm.ServerMode.isEnabled(applicationContext) &&
                com.vladimir.messenger.service.ClientPushReceiveAvailability.isReady(applicationContext)
            ) {
                // A verified client push path replaces periodic relay polling.
                workManager.cancelUniqueWork(com.vladimir.messenger.worker.RelayWakeWorker.WORK_NAME)
                Log.i("MessengerApp", "periodic relay wake cancelled: ordinary client is push-triggered")
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<RelayWakeWorker>(
                RelayWakeWorker.REPEAT_HOURS,
                TimeUnit.HOURS,
                RelayWakeWorker.FLEX_HOURS,
                TimeUnit.HOURS,
            )
                .setInitialDelay(RelayWakeWorker.INITIAL_DELAY_MINUTES, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()

            workManager.enqueueUniquePeriodicWork(
                RelayWakeWorker.WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
            Log.i(
                "MessengerApp",
                "M8 bounded relay wake scheduled: every ${RelayWakeWorker.REPEAT_HOURS}h " +
                    "flex=${RelayWakeWorker.FLEX_HOURS}h window=${RelayWakeWorker.ACTIVE_WINDOW_MS}ms"
            )
        } catch (error: Exception) {
            Log.e("MessengerApp", "Failed to schedule M8 bounded relay wake", error)
        }
    }

    /**
     * Досылка «карточка группы, темы и состав» тем, кто её пропустил: кнопка
     * «Разослать темы и состав заново» больше не требует ручного нажатия.
     *
     * Только в серверном режиме, раз в шесть часов и при сети/нормальном
     * заряде; обычный клиент откладывает эту вторичную синхронизацию до работы
     * с приложением.
     */
    private fun scheduleGroupInfoResync() {
        try {
            val workManager = WorkManager.getInstance(applicationContext)
            if (!com.vladimir.messenger.data.swarm.ServerMode.isEnabled(applicationContext)) {
                workManager.cancelUniqueWork(com.vladimir.messenger.worker.GroupInfoResyncWorker.WORK_NAME)
                Log.i("MessengerApp", "periodic group resync cancelled: ordinary client defers secondary sync")
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<com.vladimir.messenger.worker.GroupInfoResyncWorker>(
                6L,
                TimeUnit.HOURS,
                2L,
                TimeUnit.HOURS,
            )
                .setInitialDelay(30L, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            workManager.enqueueUniquePeriodicWork(
                com.vladimir.messenger.worker.GroupInfoResyncWorker.WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        } catch (error: Exception) {
            Log.e("MessengerApp", "Failed to schedule group info resync", error)
        }
    }

    /** Keep the core watchdog for servers and clients until a usable push path exists. */
    private fun scheduleServiceWatchdog() {
        try {
            val workManager = WorkManager.getInstance(applicationContext)
            if (!com.vladimir.messenger.data.swarm.ServerMode.isEnabled(applicationContext) &&
                com.vladimir.messenger.service.ClientPushReceiveAvailability.isReady(applicationContext)
            ) {
                workManager.cancelUniqueWork(com.vladimir.messenger.worker.ServiceWatchdogWorker.WORK_NAME)
                Log.i("MessengerApp", "service watchdog cancelled: configured client push replaces persistent core")
                return
            }
            val request = PeriodicWorkRequestBuilder<com.vladimir.messenger.worker.ServiceWatchdogWorker>(
                com.vladimir.messenger.worker.ServiceWatchdogWorker.REPEAT_MINUTES,
                TimeUnit.MINUTES,
            )
                .setConstraints(
                    Constraints.Builder()
                        .setRequiresBatteryNotLow(true)
                        .build(),
                )
                .build()
            workManager.enqueueUniquePeriodicWork(
                com.vladimir.messenger.worker.ServiceWatchdogWorker.WORK_NAME,
                // UPDATE, а не KEEP: интервал сторожа — часть поведения
                // доставки, и после обновления приложения он должен
                // применяться сразу, а не через старый период.
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
            Log.i("MessengerApp", "delivery watchdog scheduled every " +
                com.vladimir.messenger.worker.ServiceWatchdogWorker.REPEAT_MINUTES + " min")
        } catch (error: Exception) {
            Log.e("MessengerApp", "Failed to schedule delivery watchdog", error)
        }
    }

    /** Reconcile periodic service/network wakes immediately after a role toggle. */
    internal fun refreshServerBackgroundWork() {
        scheduleUpdateChecks()
        scheduleGroupInfoResync()
        scheduleServiceWatchdog()
        scheduleBoundedRelayWake()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            // Сообщения: высокий приоритет - всплывают и звучат.
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Сообщения",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Уведомления о новых сообщениях"
                setShowBadge(true)
            }
            manager.createNotificationChannel(channel)
            // Владелец 2026-11-17: «если приходит всплывающее сообщение, телефон
            // должен вибрировать на вибрации и подавать звук на громкой, и то и
            // то, если так выбрано». На Android 8+ звук и вибрация принадлежат
            // КАНАЛУ, а настройки уже созданного канала код изменить не может:
            // общий канал появился раньше и мог остаться без звука. Поэтому у
            // сообщений свой канал с явными звуком и вибрацией — дальше режим
            // звонка решает система: «громкая» даёт звук, «вибрация» — вибрацию.
            val messages = NotificationChannel(
                CHANNEL_MESSAGES_ID,
                "Сообщения",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Новые сообщения: всплывают, звучат и вибрируют"
                setShowBadge(true)
                setSound(
                    android.provider.Settings.System.DEFAULT_NOTIFICATION_URI,
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 250, 200, 250)
                enableLights(true)
            }
            manager.createNotificationChannel(messages)
            // Тихие сообщения (префикс в тексте) — отдельный канал: «тихое»
            // значит без звука и вибрации, а на современном Android это решает
            // именно канал, а не флаг уведомления.
            val quiet = NotificationChannel(
                CHANNEL_MESSAGES_QUIET_ID,
                "Сообщения без звука",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Тихие сообщения: без звука и вибрации"
                setShowBadge(true)
                setSound(null, null)
                enableVibration(false)
            }
            manager.createNotificationChannel(quiet)
            // Звук и вибрация по разделам (владелец 2026-11-17): на каждый
            // раздел — четыре канала, потому что менять сигнал существующего
            // канала код не может. Выбор человека живёт в NotificationAlertStore.
            com.vladimir.messenger.data.notification.NotificationAlertChannels.ensure(this, manager)
            // Раунд 142: служебная плашка «на связи» - МИНИМАЛЬНАЯ важность:
            // без иконки в статус-баре, без звука, в самом низу шторки
            // (владелец: «это уведомление нужно спрятать от абонента, нужны
            // только уведомления о сообщениях»). 2026-12-22: плашку можно и
            // полностью скрыть в настройках — у служебного канала есть скрытый
            // двойник (IMPORTANCE_NONE), оба заводит ServiceStatusNotifications.
            com.vladimir.messenger.data.notification.ServiceStatusNotifications.ensureChannels(this)
            // SOS: тревожные сообщения из групп. Отдельный канал с сигналом
            // будильника и длинной вибрацией - тревога обязана разбудить
            // телефон, а не прозвучать как обычное сообщение. Звук и
            // вибрация на новых Android принадлежат каналу, поэтому каналу
            // и задаём тревожный характер.
            val sos = NotificationChannel(
                CHANNEL_SOS_ID,
                "SOS — тревога в группах",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Тревожные сообщения SOS: звучат даже при выключенном звуке группы"
                setShowBadge(true)
                setSound(
                    android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)
                        ?: android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION),
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_ALARM)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 700, 250, 700, 250, 700)
                // Если владелец сам даст приложению доступ сквозь «Не
                // беспокоить» - тревога пройдёт и сквозь него.
                setBypassDnd(true)
            }
            manager.createNotificationChannel(sos)
        }
    }

    companion object {
        const val CHANNEL_ID = "p2p_messenger_service"

        /** Раунд 142: отдельный тихий канал для плашки фоновой службы. */
        const val CHANNEL_SERVICE_ID = "apu_service_status"

        /** Тревожные сообщения SOS из групп: отдельный громкий канал. */
        const val CHANNEL_SOS_ID = "apu_sos_alerts"

        /**
         * Сообщения: собственный канал со звуком и вибрацией.
         *
         * Идентификатор новый намеренно. Настройки канала после создания код
         * изменить не может, а прежний общий канал (`CHANNEL_ID`) успел
         * появиться без звука — и остался таким на телефонах владельца.
         */
        const val CHANNEL_MESSAGES_ID = "apu_messages_v2"

        /** Тихие сообщения: без звука и вибрации (важность LOW, без сигнала). */
        const val CHANNEL_MESSAGES_QUIET_ID = "apu_messages_quiet_v1"
    }


}
