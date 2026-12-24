package com.vladimir.messenger.data

import android.content.Context
import android.util.Log
import com.vladimir.messenger.data.diagnostics.ServiceStartupDiagnostics
import com.vladimir.messenger.data.diagnostics.ServiceStartupProgress.EnginePhase
import com.vladimir.messenger.data.receipt.DeliveryAckWire
import com.vladimir.messenger.data.security.MessageSealer
import com.vladimir.messenger.data.security.OutgoingPayloadPolicy
import com.vladimir.messenger.data.security.IdentitySigningKeyStore
import kotlinx.coroutines.launch
import uniffi.p2p_core.ChatFfi
import uniffi.p2p_core.CoreEventFfi
import uniffi.p2p_core.MessageFfi
import uniffi.p2p_core.P2pCoreHandle
import uniffi.p2p_core.createEngine
import uniffi.p2p_core.createEngineDurable
import uniffi.p2p_core.createEngineWithKeys
import uniffi.p2p_core.getVersion
import uniffi.p2p_core.initializeCore

object RustBridge {

    private const val TAG = "RustBridge"
    private const val MAX_RELAY_WAKE_WINDOW_MILLIS = 30_000L

    private val engineSlot = CoreEngineSlot<P2pCoreHandle>(
        publicationLock = IdentitySigningKeyStore,
        stop = { it.stop() },
        recordFailure = { Log.e(TAG, "Native engine cleanup failed; a second engine is refused", it) },
    )
    private val engine: P2pCoreHandle? get() = engineSlot.active()

    /** Запомненная политика пути доставки (см. `setNetworkPathPolicy`). */
    @Volatile
    private var pathPolicy: PathPolicy? = null

    @Volatile
    private var engineRunning: Boolean = false

    // Captured from this engine before publication. Unlike cachedNodeId, this is
    // never changed by the mirror shadow; identity checks fail closed if absent.
    @Volatile
    private var signingEngineNodeId: String? = null

    @Volatile
    private var cachedNodeId: String? = null

    @Volatile
    private var cachedPublicKey: String? = null

    @Volatile
    private var cachedNetworkStatus: String = "offline"

    @Volatile
    private var cachedConnectedPeers: Long = 0L

    @Volatile
    private var coreInitialized: Boolean = false

    private val lifecycle = CoreLifecycleQueue { message, error -> Log.e(TAG, message, error) }
    private val relayWakeYield = RelayWakeYield()

    private fun isMainThread(): Boolean {
        val mainLooper = android.os.Looper.getMainLooper() ?: return false
        return android.os.Looper.myLooper() === mainLooper
    }

    private fun rejectMainThreadCall(operation: String): Boolean {
        if (!isMainThread()) return false
        Log.w(TAG, "$operation refused on the main thread", Throwable("main-thread native call"))
        return true
    }

    private fun <T> onLifecycleThread(block: () -> T): T = lifecycle.call(block)

    private fun enqueueLifecycle(block: () -> Unit) = lifecycle.enqueue(block)

    /**
     * Контекст приложения для шифрования переписки. Точка отправки не suspend
     * и вызывается из многих мест, поэтому контекст ставится один раз на
     * старте сервиса, а не протаскивается через каждый вызов.
     */
    @Volatile
    private var appContext: Context? = null

    /** Свой поток для подтверждений: они не должны тормозить приём. */
    private val ackScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob()
    )

    /**
     * р226: инициализировать ядро БЕЗ движка и сети. Нужно зеркалу: там
     * движок намеренно не запускается (сеть ведёт партнёр), но шифрование
     * зеркальных кадров (MessageSealer) зовёт функции ядра.
     */
    fun ensureCoreOnly() {
        if (coreInitialized) return
        if (isMainThread()) {
            Log.w(TAG, "ensureCoreOnly queued off the main thread")
            enqueueLifecycle { ensureCoreOnlyLocked() }
            return
        }
        try {
            onLifecycleThread { ensureCoreOnlyLocked() }
        } catch (ex: Exception) {
            Log.e(TAG, "ensureCoreOnly error", ex)
        }
    }

    private fun ensureCoreOnlyLocked() {
        if (coreInitialized) return
        try {
            val initResult = initializeCore()
            Log.i(TAG, "initializeCore() [mirror-only]: $initResult")
            coreInitialized = true
        } catch (ex: Exception) {
            Log.e(TAG, "ensureCoreOnly error", ex)
        }
    }

    fun attachContext(context: Context) {
        appContext = context.applicationContext
    }

    private val helperRefreshQueued = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Политики, которые зависят от обстановки, а не от переписки: помощник
     * роя и посредничество для чужих сообщений.
     *
     * Обе снимаются с телефона (работы, режим раздачи, зарядка, тариф), поэтому
     * обновляются одним проходом в одном месте. Имя прежнее — `refreshOnlineHelperPolicy`
     * — чтобы не ломать вызовы, но второй политики теперь тоже касается.
     */
    fun refreshOnlineHelperPolicy() {
        if (!helperRefreshQueued.compareAndSet(false, true)) return
        enqueueLifecycle {
            // Clear before reading preferences so a concurrent change schedules a follow-up.
            helperRefreshQueued.set(false)
            val current = engine ?: return@enqueueLifecycle
            runCatching { applyOnlineHelperPolicy(current) }
                .onFailure { Log.w(TAG, "Online helper policy update failed", it) }
            runCatching { applyForeignTransitPolicy(current) }
                .onFailure { Log.w(TAG, "Foreign transit policy update failed", it) }
        }
    }

    /**
     * Брать ли ЧУЖИЕ сообщения на хранение и пересылку.
     *
     * Владелец 2026-11-25: чужое — только по выключателю «Я сервер» в настройках,
     * поверх него — бюджет самоконтроля. Зарядка и Wi-Fi роль не включают:
     * отчёт CUBOT KINGKONG X (07:25, 4 ч 02 мин, зарядка 100 %, Wi-Fi, роль
     * выкл) показал 115,8 % ядра и 199 128 входящих кадров брокера без единой
     * своей отправки. Своя переписка флагом не затрагивается.
     */
    fun setForeignTransitAllowed(allowed: Boolean) {
        val changed = foreignTransitAllowed != allowed
        foreignTransitAllowed = allowed
        val core = engine ?: return
        if (!changed) return
        runCatching { core.setForeignTransitAllowed(allowed) }
            .onFailure { Log.w(TAG, "setForeignTransitAllowed failed: ${it.message}") }
    }

    /** Что ядру сказано про посредничество (для диагностики и тестов). */
    fun isForeignTransitAllowed(): Boolean = foreignTransitAllowed

    /** По умолчанию НЕ берём: роль сервера выключена (`ServerModePolicy`). */
    @Volatile
    private var foreignTransitAllowed: Boolean = false

    private fun applyForeignTransitPolicy(core: P2pCoreHandle) {
        val context = appContext
        // Нет контекста — нет оснований брать чужое: роль по умолчанию выключена.
        val allowed = context?.let {
            com.vladimir.messenger.data.swarm.ForeignTransitSettings.allowedNow(it)
        } ?: false
        foreignTransitAllowed = allowed
        runCatching { core.setForeignTransitAllowed(allowed) }
            .onFailure { Log.w(TAG, "setForeignTransitAllowed failed: ${it.message}") }
    }

    private fun applyOnlineHelperPolicy(current: P2pCoreHandle) {
        val context = appContext
        val limits = context?.let { com.vladimir.messenger.data.swarm.OnlineHelperSettings.limits(it) }
            ?: com.vladimir.messenger.data.swarm.OnlineHelperLimits(false, 0, 0, 0)
        check(current.configureOnlineHelper(limits.enabled, limits.routes.toUInt(),
            limits.bytesPerMinute.toUInt(), limits.relaysPerMinute.toUInt()))
    }

    /**
     * р228: адрес личности для устройства-зеркала. Движка у тени нет (сеть
     * ведёт партнёр), но личность та же, поэтому без этого `nodeId()` вернул
     * бы null и групповые конверты не применялись бы (проверка «я участник»).
     * Ставится только сервисом в режиме зеркала.
     */
    @Volatile
    private var shadowNodeId: String? = null

    fun setShadowNodeId(nodeId: String) {
        if (nodeId.isNotBlank()) {
            shadowNodeId = nodeId
            cachedNodeId = nodeId
        }
    }

    /**
     * M8-C: [relayDbPath] — собственный SQLite-файл durable encrypted relay
     * custody (app-private). Передаётся только после того, как
     * [com.vladimir.messenger.data.security.RelayAtRestMasterKey.installIntoCore]
     * попытался установить at-rest ключ: установленный ключ + путь =
     * durable-encrypted режим; без ключа движок честно уйдёт в RAM-only.
     */
    fun initialize(
        displayName: String,
        existingPublicKey: String? = null,
        existingPrivateKey: String? = null,
        relayDbPath: String? = null,
        serviceStartupToken: Any? = null, serviceOwner: Any? = null, startupAllowed: (() -> Boolean)? = null,
    ): Boolean {
        if (rejectMainThreadCall("initialize")) return false
        // Signal before joining the serialized queue. Never interrupt native lifecycle calls.
        requestRelayWakeYield()
        val ticket = serviceStartupToken?.let { ServiceStartupDiagnostics.progress.lifecycleQueued(it) }
        return try {
            lifecycle.start(serviceOwner, startupAllowed) {
                ServiceStartupDiagnostics.progress.lifecycleEntered(ticket)
                val previous = engine
                val started = try {
                    initializeLocked(displayName, existingPublicKey, existingPrivateKey, relayDbPath, ticket)
                } finally { ServiceStartupDiagnostics.progress.engineReturned(ticket) }
                CoreLifecycleQueue.StartResult(started, engine !== previous, engine != null)
            }
        } catch (ex: Exception) {
            Log.e(TAG, "Failed to initialize engine", ex)
            false
        }
    }

    /**
     * A sidecar change and engine publication share this monitor. The route is
     * captured during startup, so this check never waits for native code while
     * holding it. An unavailable route on a live handle fails closed.
     */
    internal fun signingRouteCompatible(expected: String): Boolean = synchronized(IdentitySigningKeyStore) {
        if (expected.isBlank() || engineSlot.unsettled()) return@synchronized false
        if (engine == null) return@synchronized true
        expected == signingEngineNodeId
    }

    /** Lifecycle is serialized; the slot reserves against sidecar changes without holding its lock over FFI. */
    private fun initializeLocked(
        displayName: String,
        existingPublicKey: String?,
        existingPrivateKey: String?,
        relayDbPath: String?,
        startupTicket: Any? = null,
    ): Boolean {
        fun note(stage: EnginePhase) = ServiceStartupDiagnostics.progress.engineStage(startupTicket, stage)
        if (engineSlot.unsettled()) {
            // A previous failure may have left an inaccessible handle without
            // a service owner. Retry once on the lifecycle queue before startup.
            note(EnginePhase.CLEANING_PREVIOUS)
            Log.w(TAG, "Retrying unresolved native engine cleanup")
            if (!engineSlot.stop()) return false
            note(EnginePhase.CHECKING_EXISTING)
        }
        val current = engine
        if (current != null) {
            val running = try { current.isRunning() } catch (error: Exception) {
                Log.e(TAG, "Cannot determine existing engine state; refusing a second engine", error)
                return false
            }
            if (running) {
                engineRunning = true
                val actual = runCatching { current.nodeId() }.getOrNull()
                if (!com.vladimir.messenger.data.security.ExistingRoutingIdentity.matchesRunning(existingPublicKey, actual)) {
                    Log.e(TAG, "Running engine has a different routing identity; refusing to reuse it")
                    return false
                }
                Log.w(TAG, "Engine already initialized")
                return true
            }
            engineRunning = false
            note(EnginePhase.CLEANING_PREVIOUS)
            if (!engineSlot.stop()) return false
        }
        engineRunning = false
        var startedNodeId: String? = null
        note(EnginePhase.RESERVING_SLOT)
        return engineSlot.startNew(
            allow = {
                val matches = IdentitySigningKeyStore.matchesInstalledRoute(existingPublicKey)
                if (!matches) Log.e(TAG, "Installed signing sidecar does not match the requested routing identity")
                matches
            },
            create = {
                note(EnginePhase.PREPARING_CORE)
                if (!coreInitialized) {
                    val initResult = initializeCore()
                    Log.i(TAG, "initializeCore(): $initResult")
                    coreInitialized = true
                }
                Log.i(TAG, "Rust version: ${getVersion()}")
                com.vladimir.messenger.data.pairing.DevicePairingController.prepareLocal()
                note(EnginePhase.CREATING_ENGINE)
                if (!relayDbPath.isNullOrBlank()) {
                    Log.i(TAG, "Creating durable engine, relayDbPath=$relayDbPath")
                    createEngineDurable(displayName, existingPublicKey ?: "", existingPrivateKey ?: "", relayDbPath)
                } else if (!existingPublicKey.isNullOrEmpty()) {
                    Log.i(TAG, "Restoring engine with key: ${existingPublicKey.take(16)}")
                    createEngineWithKeys(displayName, existingPublicKey, existingPrivateKey ?: "")
                } else {
                    Log.i(TAG, "Creating engine without existing keys")
                    createEngine(displayName)
                }
            },
            prepareAndStart = { e ->
                // Consent and path policy must precede native start/binding sockets.
                note(EnginePhase.APPLYING_POLICY)
                applyOnlineHelperPolicy(e)
                applyPathPolicy(e)
                note(EnginePhase.STARTING_ENGINE)
                if (!e.start()) {
                    note(EnginePhase.ABORTING)
                    Log.e(TAG, "Engine.start() returned false")
                    false
                } else {
                    note(EnginePhase.READING_NODE)
                    startedNodeId = runCatching { e.nodeId() }.getOrNull()
                    val matches = com.vladimir.messenger.data.security.ExistingRoutingIdentity
                        .matchesRunning(existingPublicKey, startedNodeId)
                    if (!matches) {
                        note(EnginePhase.ABORTING)
                        Log.e(TAG, "Started engine has a different routing identity; stopping it")
                    }
                    matches
                }
            },
            beforePublish = { e ->
                // Complete the potentially blocking FFI read before changing
                // any caches; the provisional handle is still unavailable.
                note(EnginePhase.READING_PUBLIC_KEY)
                val publicKey = runCatching { e.publicKey() }.getOrNull()
                Log.i(TAG, "Engine started. NodeId: $startedNodeId")
                shadowNodeId = null
                cachedNetworkStatus = "offline"
                cachedConnectedPeers = 0L
                cachedNodeId = startedNodeId
                cachedPublicKey = publicKey
                signingEngineNodeId = startedNodeId
                engineRunning = true
                // Optional custody/SQLite diagnostics are queried by the report,
                // not synchronously on the critical startup path.
            },
            recordFailure = { error ->
                note(EnginePhase.ABORTING)
                engineRunning = false
                Log.e(TAG, "Failed to initialize engine", error)
            },
        )
    }

    /**
     * A service stop is requested on the Android main thread. Queue the actual native stop so
     * onDestroy never waits for a QUIC/relay call holding the engine's internal mutex.
     */
    /** End a worker-owned wait early; engine ownership stays on the lifecycle executor. */
    internal fun requestRelayWakeYield() = relayWakeYield.request()

    fun shutdown() {
        if (isMainThread()) {
            shutdownAsync()
            return
        }
        requestRelayWakeYield()
        try {
            onLifecycleThread { shutdownLocked() }
        } catch (ex: Exception) {
            Log.e(TAG, "Error stopping engine", ex)
        }
    }

    fun shutdownAsync() {
        requestRelayWakeYield()
        enqueueLifecycle { shutdownLocked() }
    }

    internal fun shutdownServiceAsync(owner: Any) {
        requestRelayWakeYield()
        lifecycle.stopIfOwned(owner) { shutdownLocked() }
    }

    private fun shutdownLocked() {
        lifecycle.clearOwner()
        engineRunning = false
        cachedNetworkStatus = "offline"
        cachedConnectedPeers = 0L
        if (engineSlot.stop()) Log.i(TAG, "Engine cleanup completed")
    }

    /** Результат одного ограниченного M8-E wake-окна. */
    data class RelayWakeResult(
        val engineStartedByWorker: Boolean,
        val gossipTriggered: Boolean,
        val custodyMode: String,
        val quarantineCount: Long,
    )

    /**
     * M8-E slice 1: одно bounded receive-only окно для WorkManager.
     *
     * The wake remains one serialized lifecycle task. Service startup/stop can
     * shorten only the optional waiting window; worker-owned shutdown still
     * completes before the next lifecycle task can use an engine.
     */
    fun runBoundedRelayWake(
        displayName: String,
        existingPublicKey: String?,
        existingPrivateKey: String?,
        relayDbPath: String,
        activeWindowMillis: Long,
    ): RelayWakeResult {
        require(activeWindowMillis in 1_000L..MAX_RELAY_WAKE_WINDOW_MILLIS) {
            "relay wake window must be 1s..${MAX_RELAY_WAKE_WINDOW_MILLIS}ms"
        }
        if (rejectMainThreadCall("runBoundedRelayWake")) {
            return RelayWakeResult(false, false, "disabled", 0L)
        }

        val yieldToken = relayWakeYield.snapshot()
        return try {
            onLifecycleThread {
                val current = engine
                if (relayWakeYield.requestedSince(yieldToken)) {
                    RelayWakeResult(false, false, "yielded", 0L)
                } else if (current != null && runCatching { current.isRunning() }.getOrDefault(false)) {
                    engineRunning = true
                    val actual = runCatching { current.nodeId() }.getOrNull()
                    if (!com.vladimir.messenger.data.security.ExistingRoutingIdentity.matchesRunning(existingPublicKey, actual)) {
                        Log.e(TAG, "Relay wake rejected a running engine with a different routing identity")
                        RelayWakeResult(false, false, "identity_mismatch", 0L)
                    } else {
                        RelayWakeResult(
                            engineStartedByWorker = false,
                            gossipTriggered = triggerGossipDiscovery(),
                            custodyMode = relayCustodyMode(),
                            quarantineCount = relayQuarantineCount(),
                        )
                    }
                } else if (!initializeLocked(
                        displayName,
                        existingPublicKey,
                        existingPrivateKey,
                        relayDbPath,
                    )
                ) {
                    RelayWakeResult(false, false, "disabled", 0L)
                } else {
                    try {
                        if (relayWakeYield.requestedSince(yieldToken)) return@onLifecycleThread RelayWakeResult(true, false, "yielded", 0L)
                        val gossipTriggered = triggerGossipDiscovery()
                        val yielded = relayWakeYield.await(yieldToken, activeWindowMillis)
                        if (yielded) Log.i(TAG, "Relay wake yielded its wait to a lifecycle request")
                        RelayWakeResult(
                            engineStartedByWorker = true,
                            gossipTriggered = gossipTriggered,
                            custodyMode = if (yielded) "yielded" else relayCustodyMode(),
                            quarantineCount = if (yielded) 0L else relayQuarantineCount(),
                        )
                    } finally {
                        shutdownLocked()
                    }
                }
            }
        } catch (ex: Exception) {
            if (ex is InterruptedException) throw ex
            Log.e(TAG, "Bounded relay wake failed", ex)
            RelayWakeResult(false, false, "disabled", 0L)
        }
    }

    /** Event consumers must not wait for an unrelated native lifecycle or network call. */
    fun isRunningCached(): Boolean = engineRunning && engine != null

    /** Diagnostics must distinguish an unreadable native state from a confirmed stop. */
    internal fun runningForDiagnostics(): Boolean? {
        val current = engine ?: return if (engineSlot.unsettled()) null else false
        return try { current.isRunning() } catch (error: Exception) {
            Log.w(TAG, "Native engine state is unavailable for diagnostics", error)
            null
        }
    }

    /** Main-thread reads are cache-only; a native state check can wait on the engine lock. */
    fun isRunning(): Boolean {
        if (isMainThread()) return isRunningCached()
        val current = engine
        if (current == null) return false
        val running = runCatching { current.isRunning() }.getOrDefault(false)
        // A late check of an old handle must not overwrite a replacement's
        // status. Publication and this short cache update use the same lock.
        if (!engineSlot.ifActive(current) { engineRunning = running }) return false
        return running && engine === current
    }

    /**
     * Раунд 171: есть ли у телефона хоть какой-то сетевой интерфейс (LAN
     * тоже считается). Сети нет вовсе - тяжелые синхронизации каталогов
     * пропускаем: иначе каждый send офлайн жжёт до 5-10 секунд на
     * QUIC-таймаутах и копит очередь за блокировкой движка.
     */
    fun isNetworkUp(): Boolean {
        val context = appContext ?: return true
        return runCatching {
            val cm = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
                as? android.net.ConnectivityManager ?: return true
            cm.activeNetwork != null
        }.getOrDefault(true)
    }

    /**
     * Строка сборки ядра («p2p_core 0.1.0 · сборка v11.70.23 · 2 брокера»)
     * для экрана «О приложении». Первая функция моста, добавленная после
     * того, как CI начал перегенерировать `p2p_core.kt` из `lib.udl`: если
     * она видна на телефоне - ядро больше не заморожено.
     */
    fun coreBuildInfo(): String = try {
        // Полное имя: одноимённая функция объекта иначе вызвала бы саму себя.
        uniffi.p2p_core.coreBuildInfo()
    } catch (e: Throwable) {
        Log.w(TAG, "coreBuildInfo failed: ${e.message}")
        "недоступно"
    }

    /**
     * Машинная строка о прямом канале: `DIRECT: bind=… public=… lan_v6=…
     * relay=…`. Слова собирает [com.vladimir.messenger.data.diagnostics.DirectChannelText].
     * Пусто/`недоступно` — ядро ещё не поднято: карточка тогда просто молчит.
     */
    fun directChannelStatus(): String = try {
        // Метод живёт на ручке ядра (`direct_channel_status` в lib.udl), а не
        // в namespace: у namespace только функции модуля вроде coreBuildInfo().
        engine?.directChannelStatus() ?: ""
    } catch (e: Throwable) {
        Log.w(TAG, "directChannelStatus failed: ${e.message}")
        ""
    }

    /**
     * Kill-switch IPv6: `false` — приложение ходит только по IPv4. Ядро
     * хранит флаг на процесс (выбор адресов, публикация, привязка сокетов),
     * поэтому одного вызова при старте службы и при переключении достаточно.
     */
    fun setIpv6Enabled(enabled: Boolean) {
        pathPolicy = currentPathPolicy().copy(ipv6 = enabled)
        this.engine?.let { applyPathPolicy(it) }
    }

    /**
     * Политика пути доставки: «только через relay» и «экономия трафика на
     * мобильной». Применяется сразу (`set_network_path_policy` в ядре), без
     * перезапуска службы. Ошибку глотаем с логом: без ядра настройка просто
     * подействует после его старта.
     */
    fun setNetworkPathPolicy(relayOnly: Boolean, saveTraffic: Boolean, metered: Boolean) {
        // Значение запоминаем даже без ядра: `NetworkMonitor` узнаёт о сети
        // раньше, чем служба поднимает движок, и настройка не должна потеряться.
        pathPolicy = currentPathPolicy().copy(
            relayOnly = relayOnly,
            saveTraffic = saveTraffic,
            metered = metered,
        )
        this.engine?.let { applyPathPolicy(it) }
    }

    /**
     * Свой MQTT-брокер в том виде, в каком его ждёт ядро.
     *
     * `null` — «не трогали»: тогда ядро остаётся с тем, что записано в его
     * конфиге (переменная сборки `APU_MQTT_BROKER`). Пустая строка — это
     * осознанное «только публичные брокеры».
     */
    @Volatile
    private var ownBroker: String? = null

    /**
     * Задать свой брокер. `false` — ядро не разобрало адрес; в этом случае
     * значение не запоминается, чтобы опечатка не выключила рабочую настройку.
     */
    fun setOwnBroker(text: String): Boolean {
        val core = this.engine
        if (core == null) {
            // Ядра ещё нет (старт приложения): запомним и применим при старте.
            ownBroker = text
            return true
        }
        val accepted = try {
            core.setOwnBroker(text)
        } catch (e: Throwable) {
            Log.w(TAG, "setOwnBroker failed: ${e.message}")
            false
        }
        if (accepted) ownBroker = text
        return accepted
    }

    /**
     * Отвечает ли брокер по адресу прямо сейчас. Блокирующая (до 6 с) —
     * вызывать из фоновой нитки; в приложении это IO-диспетчер.
     */
    fun probeOwnBroker(text: String): Boolean {
        val core = this.engine ?: return false
        return try {
            core.probeOwnBroker(text)
        } catch (e: Throwable) {
            Log.w(TAG, "probeOwnBroker failed: ${e.message}")
            false
        }
    }

    /** Настройки пути доставки, которые надо применить к новому движку. */
    private data class PathPolicy(
        val relayOnly: Boolean = false,
        val saveTraffic: Boolean = false,
        val metered: Boolean = false,
        val ipv6: Boolean = true,
    )

    private fun currentPathPolicy(): PathPolicy = pathPolicy ?: PathPolicy()

    /**
     * Применить запомненную политику к живому движку. Ошибки только в лог:
     * настройка пути не должна мешать старту ядра.
     */
    private fun applyPathPolicy(core: P2pCoreHandle) {
        val policy = currentPathPolicy()
        // Kill-switch IPv6 — до `start()`: он влияет на привязку сокетов.
        runCatching { core.setIpv6Enabled(policy.ipv6) }
            .onFailure { Log.w(TAG, "setIpv6Enabled failed: ${it.message}") }
        // Свой брокер — тоже до `start()`: список брокеров читается, когда
        // поднимается MQTT-сессия.
        ownBroker?.let { saved ->
            runCatching { core.setOwnBroker(saved) }
                .onFailure { Log.w(TAG, "setOwnBroker failed: ${it.message}") }
        }
        runCatching {
            core.setNetworkPathPolicy(
                relayOnly = policy.relayOnly,
                saveTraffic = policy.saveTraffic,
                metered = policy.metered,
            )
        }.onFailure { Log.w(TAG, "setNetworkPathPolicy failed: ${it.message}") }
        // Посредничество для чужих сообщений — тоже до `start()`: иначе первые
        // входящие кадры успели бы лечь на диск раньше, чем политика применена.
        runCatching { applyForeignTransitPolicy(core) }
            .onFailure { Log.w(TAG, "foreign transit policy failed: ${it.message}") }
    }

    /** Прямой канал сейчас запрещён настройкой (для диагностики). */
    fun directChannelBlocked(): Boolean = try {
        engine?.directChannelBlocked() ?: false
    } catch (e: Throwable) {
        Log.w(TAG, "directChannelBlocked failed: ${e.message}")
        false
    }

    fun nodeId(): String? {
        // Identity is stable for an engine lifetime and is cached at start; avoid taking the
        // native mutex on every keystroke, message, file packet, or Room invalidation.
        (cachedNodeId ?: shadowNodeId)?.let { return it }
        if (isMainThread()) return null
        return engine?.let { runCatching { it.nodeId() }.getOrNull() }
            ?.takeIf { it.isNotBlank() }
            ?.also { cachedNodeId = it }
    }

    fun publicKey(): String? {
        cachedPublicKey?.let { return it }
        if (isMainThread()) return null
        return engine?.let { runCatching { it.publicKey() }.getOrNull() }
            ?.takeIf { it.isNotBlank() }
            ?.also { cachedPublicKey = it }
    }

    fun observedPublicIp(): String? {
        if (isMainThread()) return null
        return engine?.let { runCatching { it.observedPublicIp() }.getOrNull() }
    }

    fun networkStatus(): String {
        if (isMainThread()) return cachedNetworkStatus
        val liveStatus = engine?.let { runCatching { it.networkStatus() }.getOrNull() }
        if (liveStatus != null) cachedNetworkStatus = liveStatus
        return liveStatus ?: cachedNetworkStatus
    }

    fun connectedPeers(): Long {
        if (isMainThread()) return cachedConnectedPeers
        val livePeers = engine?.let { runCatching { it.connectedPeers().toLong() }.getOrNull() }
        if (livePeers != null) cachedConnectedPeers = livePeers
        // Живой замер «на связи» пишет суточный пик онлайна (2026-12-24); диск — только при росте пика.
        return (livePeers ?: cachedConnectedPeers).also { com.vladimir.messenger.data.diagnostics.NetworkOnlineDays.noteConnected(it, System.currentTimeMillis()) }
    }

    /** Counts only an open QUIC session with a signed/bound APUX1 response.
     * Queries that might authorize network I/O must run off the UI thread. */
    fun hasLiveSwarmPeer(): Boolean {
        if (isMainThread()) return false
        return engine?.let { runCatching { it.hasLiveSwarmPeer() }.getOrNull() } ?: false
    }

    fun liveSwarmPeerIds(): List<String> {
        if (isMainThread()) return emptyList()
        return engine?.let { runCatching { it.liveSwarmPeerIds() }.getOrNull() } ?: emptyList()
    }

    /** Call on IO for an authoritative answer; a UI-thread cache is never an
     * authorization to open an external connection. */
    fun externalTransportAllowed(): Boolean {
        if (isMainThread()) return false
        return engine?.let { runCatching { it.externalTransportAllowed() }.getOrNull() } ?: false
    }

    fun triggerGossipDiscovery(): Boolean {
        return try {
            engine?.triggerGossipDiscovery() ?: false
        } catch (e: Exception) {
            android.util.Log.w(TAG, "triggerGossipDiscovery failed: ${e.message}")
            false
        }
    }

    fun onForegroundRecovery(): Boolean = try {
        engine?.onForegroundRecovery() ?: false
    } catch (e: Exception) {
        Log.w(TAG, "onForegroundRecovery failed: ${e.message}")
        false
    }

    /**
     * K4-1 / docs/ADDRESS_BOOK.md: «свои» для личного presence. Движок в
     * первую же минуту стучит этим узлам сохранённым адресам, а
     * онлайн-ответившие возвращают свежий адрес — азбука адресов
     * актуализируется. Возвращает сколько движок реально удержал (лимит
     * 256); ошибка или отсутствие движка — 0.
     */
    fun setPresenceAudience(ids: List<String>): UInt = try {
        setPresenceAudienceOrThrow(ids)
    } catch (e: Exception) {
        android.util.Log.w(TAG, "setPresenceAudience failed: ${e.message}")
        0u
    }

    /** The service's retry loop must distinguish a real empty audience from failure. */
    internal fun setPresenceAudienceOrThrow(ids: List<String>): UInt {
        val current = checkNotNull(engine) { "engine is unavailable" }
        val taken = current.setPresenceAudience(ids)
        android.util.Log.i(TAG, "Presence audience: ${ids.size} passed, $taken kept")
        return taken
    }

    /** Owner-decrypted backup enters the live core without racing its disk writer. */
    fun importAddressBookJson(json: String): Int {
        if (rejectMainThreadCall("importAddressBookJson")) return -1
        return try { engine?.importAddressBookJson(json) ?: -1 }
        catch (e: Exception) {
            Log.w(TAG, "importAddressBookJson failed: ${e.message}")
            -1
        }
    }

    fun onNetworkAvailable() {
        try { engine?.onNetworkAvailable() }
        catch (ex: Exception) { Log.e(TAG, "onNetworkAvailable error", ex) }
    }

    fun onNetworkLost() {
        try { engine?.onNetworkLost() }
        catch (ex: Exception) { Log.e(TAG, "onNetworkLost error", ex) }
    }

    fun sendMessage(
        messageId: String,
        chatId: String,
        recipientId: String,
        text: String
    ): Boolean {
        // Native send may wait several seconds while holding the engine mutex. Refuse it on
        // main as a final safety net; all production callers must dispatch through IO first.
        if (rejectMainThreadCall("sendMessage(chat=$chatId)")) return false
        // Отправка - это активность: ближайшие секунды шина событий опрашивается
        // коротким шагом, и ответ собеседника не ждёт полного цикла.
        com.vladimir.messenger.service.DeliveryCadence.touch()
        return try {
            // Rust owns the persistent direct/offline mesh send path. A false result means the
            // message remains phone-owned QUEUED_OFFLINE; do not create a transient MQTT session
            // or claim SENT merely because a local publish request was accepted.
            // ШИФРОВАНИЕ: наружу уходит запечатанный конверт, а не открытый
            // текст. Прямой QUIC защищён TLS, но путь через ретранслятор идёт
            // по чужому брокеру, где открытый текст читается кем угодно.
            val payload = sealOutgoing(recipientId, text) ?: return false
            val sentDirectly = engine?.sendMessage(com.vladimir.messenger.data.security.EphemeralControl.transportId(messageId, recipientId, text), chatId, recipientId, payload) == true
            Log.i(TAG, "Rust send result: direct=$sentDirectly sealed=${payload !== text}")
            sentDirectly
        } catch (ex: Exception) {
            Log.e(TAG, "sendMessage error", ex)
            false
        }
    }

    /** User-requested resend: refreshes Rust relay retention without changing the message ID. */
    fun retryMessage(
        messageId: String,
        chatId: String,
        recipientId: String,
        text: String,
    ): Boolean {
        if (rejectMainThreadCall("retryMessage(chat=$chatId)")) return false
        return try {
            val payload = sealOutgoing(recipientId, text) ?: return false
            // Тот же признак служебного кадра, что и у первой отправки: иначе
            // повтор ушёл бы под СВОИМ UUID, и для ядра это стало бы второй
            // записью той же команды - резерв пересылки рос бы от повторов.
            val sentDirectly = engine?.retryMessage(com.vladimir.messenger.data.security.EphemeralControl.transportId(messageId, recipientId, text), chatId, recipientId, payload) == true
            Log.i(TAG, "Rust explicit retry result: direct=$sentDirectly sealed=${payload !== text}")
            sentDirectly
        } catch (ex: Exception) {
            Log.e(TAG, "retryMessage error", ex)
            false
        }
    }

    /**
     * Fail closed for private data: Rust persists and may relay whatever text it receives.
     * If the peer binding or our Keystore identity is unavailable, leave the phone-owned
     * message queued instead of silently leaking it over the external relay.
     */
    private fun sealOutgoing(recipientId: String, text: String): String? {
        return OutgoingPayloadPolicy.prepare(recipientId, text) {
            appContext?.let { MessageSealer.seal(it, recipientId, text) }
        }.also { payload ->
            if (payload == null) {
                com.vladimir.messenger.data.diagnostics.OperationalDiagnostics.tracker.count(com.vladimir.messenger.data.diagnostics.OperationalCounter.SEAL_DEFERRED)
                Log.w(TAG, "Private outbound payload deferred: sealing unavailable")
            }
        }
    }

    fun receiveMessage(
        messageId: String,
        chatId: String,
        senderId: String,
        encryptedText: String,
        timestamp: Long
    ) {
        try {
            engine?.receiveMessage(messageId, chatId, senderId, encryptedText, timestamp)
        } catch (ex: Exception) {
            Log.e(TAG, "receiveMessage error", ex)
        }
    }

    fun markMessageRead(messageId: String): Boolean {
        return try {
            engine?.markMessageRead(messageId) == true
        } catch (ex: Exception) {
            Log.e(TAG, "markMessageRead error", ex)
            false
        }
    }

    fun createChat(chatId: String): Boolean {
        return try {
            engine?.createChat(chatId) == true
        } catch (ex: Exception) {
            Log.e(TAG, "createChat error", ex)
            false
        }
    }

    fun addContact(userId: String, displayName: String): Boolean {
        if (rejectMainThreadCall("addContact")) return false
        return try {
            engine?.addContact(userId, displayName) == true
        } catch (ex: Exception) {
            Log.e(TAG, "addContact error", ex)
            false
        }
    }

    fun generateInvite(): String {
        if (rejectMainThreadCall("generateInvite")) return ""
        return engine?.generateInvite() ?: ""
    }

    fun connectViaInvite(link: String): Boolean {
        if (rejectMainThreadCall("connectViaInvite")) return false
        android.util.Log.i("RustBridge", "connectViaInvite: $link")
        val result = engine?.connectViaInvite(link) ?: false
        android.util.Log.i("RustBridge", "connectViaInvite result: $result")
        return result
    }
    fun getChats(): List<ChatFfi> {
        return try {
            engine?.getChats() ?: emptyList()
        } catch (ex: Exception) {
            Log.e(TAG, "getChats error", ex)
            emptyList()
        }
    }

    fun getMessages(chatId: String, limit: Int = 50): List<MessageFfi> {
        return try {
            engine?.getMessages(chatId, limit.toULong()) ?: emptyList()
        } catch (ex: Exception) {
            Log.e(TAG, "getMessages error", ex)
            emptyList()
        }
    }

    fun pollEvent(): CoreEventFfi? {
        return try {
            engine?.pollEvent()
        } catch (ex: Exception) {
            Log.e(TAG, "pollEvent error", ex)
            null
        }
    }

    fun drainEvents(): List<CoreEventFfi> {
        return try {
            engine?.drainEvents() ?: emptyList()
        } catch (ex: Exception) {
            Log.e(TAG, "drainEvents error", ex)
            emptyList()
        }
    }

    fun pendingEvents(): Long = engine?.pendingEvents()?.toLong() ?: 0L

    /**
     * Спать до события ядра или таймаута; возвращает число событий в очереди.
     * Поток паркуется на Condvar в Rust и не тратит CPU в простое. Вызывать
     * только из фонового потока (служба ядра), не с главного.
     */
    fun awaitEvents(timeoutMs: Long): Long {
        if (rejectMainThreadCall("awaitEvents")) return 0L
        return try {
            engine?.awaitEvents(timeoutMs.coerceAtLeast(0L).toULong())?.toLong() ?: 0L
        } catch (ex: Exception) {
            Log.e(TAG, "awaitEvents error", ex)
            0L
        }
    }

    // The event pump catches and logs native failures itself; do not turn an
    // immediate FFI error into a busy loop. Each poll removes just one event.
    fun awaitMainEvent(timeoutMs: Long): Boolean {
        if (rejectMainThreadCall("awaitMainEvent")) return false
        return engine?.awaitMainEvent(timeoutMs.coerceAtLeast(0L).toULong()) ?: false
    }

    fun pollMainEvent(preferInteractive: Boolean): CoreEventFfi? = engine?.pollMainEvent(preferInteractive)

    fun awaitFileEvent(timeoutMs: Long): Boolean {
        if (rejectMainThreadCall("awaitFileEvent")) return false
        return engine?.awaitFileEvent(timeoutMs.coerceAtLeast(0L).toULong()) ?: false
    }

    fun pollFileEvent(): CoreEventFfi? = engine?.pollFileEvent()

    /** M8-C: честный режим relay custody ("durable-encrypted" / "ram-only" / "disabled"). */
    fun relayCustodyMode(): String = try {
        engine?.relayCustodyMode() ?: "disabled"
    } catch (e: Exception) {
        Log.w(TAG, "relayCustodyMode failed: ${e.message}")
        "unknown"
    }

    /**
     * «Любая сеть»: направить все MQTT-соединения движка через SOCKS5-прокси.
     * Глобальная функция (работает и без engine — применится при следующем подключении).
     */
    fun setMqttSocks5Proxy(host: String, port: Int, username: String, password: String): Boolean =
        try {
            uniffi.p2p_core.setMqttSocks5Proxy(host, port.toUShort(), username, password)
            Log.i(TAG, "MQTT SOCKS5 proxy set: $host:$port")
            true
        } catch (e: Exception) {
            Log.w(TAG, "setMqttSocks5Proxy failed: ${e.message}")
            false
        }

    /**
     * Параллельный QUIC-поток для файлов: отправка напрямую БЕЗ relay queue.
     * true = QUIC-доставка удалась; false = получатель недоступен напрямую.
     */
    /**
     * P3 pairing: one packet to one device of the account. Not sealed here: the pairing protocol
     * carries its own MAC and AEAD. The core picks the LAN endpoint by device id, or the broker.
     */
    fun sendPairingPayload(recipientNodeId: String, targetDeviceId: ByteArray, payload: String): Boolean {
        if (rejectMainThreadCall("sendPairingPayload")) return false
        return try {
            engine?.sendPairingPayload(recipientNodeId, targetDeviceId, payload) ?: false
        } catch (e: Exception) {
            Log.w(TAG, "sendPairingPayload failed: ${e.message}")
            false
        }
    }

    /** Publish the retained short-code rendezvous offer. Must run off the main thread. */
    fun publishPairingCode(code: String, payload: String): Boolean {
        if (rejectMainThreadCall("publishPairingCode")) return false
        return try {
            engine?.publishPairingCode(code, payload) ?: false
        } catch (e: Exception) {
            Log.w(TAG, "publishPairingCode failed: ${e.message}")
            false
        }
    }

    /** Keep a bounded WSS listener alive while SwarmFirst may pause persistent MQTT. */
    fun listenPairingCode(code: String): Boolean {
        if (rejectMainThreadCall("listenPairingCode")) return false
        return try {
            engine?.listenPairingCode(code) ?: false
        } catch (e: Exception) {
            Log.w(TAG, "listenPairingCode failed: ${e.message}")
            false
        }
    }

    fun sendDirectPayload(recipientId: String, payload: String): Boolean {
        if (rejectMainThreadCall("sendDirectPayload")) return false
        return try {
            val handle = engine
            if (handle != null) {
                // Прямой путь уже под TLS 1.3, но обычные control/data payloads
                // запечатываем: тот же кадр при смене маршрута может уйти через
                // ретранслятор. Сначала пробуем запечатать и ACK. Если входящее
                // сообщение только что открылось, но sender pin всё ещё не был
                // сохранён (старый клиент/ошибка bootstrap), raw `ack|id` —
                // безопасный control fallback: в нём нет текста переписки, а
                // QUIC peer-auth и MQTT backup сохраняются. Это не даёт raw
                // fallback обычным сообщениям.
                val sealed = if (DeliveryAckWire.isPacket(payload)) {
                    sealOutgoing(recipientId, payload)
                } else {
                    val sealed = sealOutgoing(recipientId, payload) ?: return false
                    sealed
                }
                val wire = sealed ?: payload
                handle.sendDirectPayload(recipientId, wire)
            } else {
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "sendDirectPayload failed: ${e.message}")
            false
        }
    }

    /**
     * K3: бинарный кусок файла по прямому QUIC-каналу. Ядро собирает APUF-кадр
     * и уезжает им одним стримом с приоритетом данных.
     *
     * В отличие от [sendDirectPayload] содержимое НЕ запечатывается
     * MessageSealer: байты уже зашифрованы ключом передачи (AES-GCM, ключ
     * зашит в конверт получателю), двойное запечатывание кадр сломало бы.
     *
     * @param ciphertextChunkLen полная длина зашифрованного куска (с тегом)
     * @param ciphertext диапазон внутри куска, начиная с [chunkOffset]
     * @return true = получатель подтвердил приём стрима;
     *         false = недоступен напрямую (ждём следующего цикла)
     */
    fun sendFileChunk(
        recipientId: String,
        transferIdHex: String,
        chunkIndex: Long,
        chunkOffset: Int,
        ciphertextChunkLen: Int,
        ciphertext: ByteArray,
    ): Boolean {
        if (rejectMainThreadCall("sendFileChunk")) return false
        return try {
            val handle = engine ?: return false
            handle.sendFileChunk(
                recipientId,
                transferIdHex,
                chunkIndex,
                chunkOffset.toUInt(),
                ciphertextChunkLen.toUInt(),
                ciphertext,
            )
        } catch (e: Throwable) {
            // Полный catch (Throwable): мост может быть перегенерирован CI под
            // старое ядро — тогда метод физически отсутствует, и файл должен
            // уехать текстовым путём, а не ронять передачу.
            Log.w(TAG, "sendFileChunk failed: ${e.message}")
            false
        }
    }

    /** «Любая сеть»: MQTT снова напрямую. */
    fun clearMqttSocks5Proxy() = try {
        uniffi.p2p_core.clearMqttSocks5Proxy()
        Log.i(TAG, "MQTT SOCKS5 proxy cleared")
    } catch (e: Exception) {
        Log.w(TAG, "clearMqttSocks5Proxy failed: ${e.message}")
    }

    /** M8-C: число relay-записей в карантине (диагностика честной потери custody). */
    fun relayQuarantineCount(): Long = try {
        engine?.relayQuarantineCount()?.toLong() ?: 0L
    } catch (e: Exception) {
        Log.w(TAG, "relayQuarantineCount failed: ${e.message}")
        0L
    }

    fun sendMessageMqtt(toNodeId: String, payload: String): Boolean {
        if (rejectMainThreadCall("sendMessageMqtt")) return false
        return try {
            engine?.sendMessageMqtt(toNodeId, payload) ?: false
        } catch (e: Exception) {
            android.util.Log.w("RustBridge", "MQTT send failed: ${e.message}")
            false
        }
    }

    /**
     * Подтверждение доставки. Уходит в ФОН и не задерживает обработку.
     *
     * Раньше вызов был синхронным: при недоступном брокере он удерживал поток
     * до нескольких секунд, а очередь входящих в это время стояла. Телефон
     * показывал «Приложение не отвечает» и грелся. Отправителю всё равно, на
     * какой миллисекунде ушло подтверждение, поэтому ждать здесь нечего.
     */
    /** Snapshot and cleanup are bound to the same engine lifetime. */
    internal fun relayCustodySnapshot(): com.vladimir.messenger.data.repository.CustodySnapshot? {
        val captured = engine ?: return null
        return try {
            com.vladimir.messenger.data.repository.CustodySnapshot(captured.ownRelayMessageIds()) { id ->
                scheduleRelayConfirmation(captured, id)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Relay reconciliation snapshot failed: ${e.javaClass.simpleName}")
            null
        }
    }

    /** Room has committed an outgoing delivery ACK; release native relay custody off the UI thread. */
    fun confirmMessageDelivered(messageId: String) {
        val captured = engine ?: return
        scheduleRelayConfirmation(captured, messageId)
    }

    private fun scheduleRelayConfirmation(captured: P2pCoreHandle, messageId: String) {
        ackScope.launch {
            try {
                if (engine === captured) captured.confirmMessageDelivered(messageId)
            } catch (e: Exception) {
                Log.w(TAG, "Confirmed relay cleanup failed: ${e.javaClass.simpleName}")
            }
        }
    }

    fun sendDeliveryAck(messageId: String, recipientId: String, roomCommitted: Boolean = false): Boolean {
        // Direct QUIC and the persistent MQTT command run independently: a
        // slow direct dial must not delay an already connected broker. Both
        // use the existing compatible ACK; duplicate ACKs are idempotent.
        val payload = "ack|$messageId"
        ackScope.launch {
            try {
                if (sendDirectPayload(recipientId, payload)) Log.i(TAG, "direct delivery ACK sent for $messageId")
            } catch (e: Exception) {
                Log.w(TAG, "direct delivery ACK failed: ${e.message}")
            }
        }
        ackScope.launch {
            try {
                // The marker is internal to Rust; the legacy on-wire ACK stays
                // unchanged. Its caller must have stored the row and matched
                // the opened sender node; that is not a verified contact pin.
                engine?.sendMessageMqtt(recipientId, if (roomCommitted) "ack-room|$messageId" else payload)
            } catch (e: Exception) {
                Log.w(TAG, "MQTT delivery ACK failed: ${e.message}")
            }
        }
        return true
    }

}
