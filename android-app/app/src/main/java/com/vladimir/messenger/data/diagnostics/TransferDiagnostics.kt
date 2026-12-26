package com.vladimir.messenger.data.diagnostics

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.StatFs
import android.util.Log
import com.vladimir.messenger.data.RustBridge
import com.vladimir.messenger.data.local.dao.FileTransferDao
import com.vladimir.messenger.data.swarm.OnlineHelperSettings
import com.vladimir.messenger.data.swarm.ServerMode
import com.vladimir.messenger.data.swarm.ServerModePolicy
import com.vladimir.messenger.data.swarm.SwarmSettings
import com.vladimir.messenger.service.CoreStatus
import com.vladimir.messenger.service.UpdateDiagnosticsStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.ArrayDeque
import java.util.Locale

/**
 * Безопасный журнал событий и отчёт для проверки на телефоне.
 *
 * Зачем: Android не даёт обычному приложению читать весь logcat, а владельцу
 * нужно не «голословно», а по делу показать, что происходит внутри. Поэтому
 * важные решения (ядро, сеть, F4-переходы, передачи файлов) пишутся в
 * ограниченный журнал этого процесса, а по кнопке собирается отчёт: состояние
 * сети/ядра/брокера/очереди передач + журнал + строки системного журнала.
 *
 * Чего в отчёте НЕТ и не будет: текста переписки, имён файлов, ключей,
 * шифротекста, contact ID, UUID сообщений и сетевых адресов — всё проходит через [redact], а
 * вызывающие обязаны передавать только служебные факты.
 *
 * Текст отчёта собирает [DiagnosticsReport] (чистый Kotlin, проверяется
 * JVM-тестами на runner), здесь — только сбор фактов с телефона.
 */
object TransferDiagnostics {
    private const val TAG = "ApuDiagnostics"

    /** Сколько записей журнала держим в памяти: хватает на несколько передач. */
    private const val MAX_EVENTS = 400

    /** Сколько строк системного журнала добавляем в отчёт. */
    private const val MAX_LOGCAT_LINES = 120

    /** Сколько строк журнала процесса читать (последние, самые свежие). */
    private const val LOGCAT_LINE_LIMIT = 40_000

    /** Сколько ждать чтение журнала процесса, прежде чем собрать отчёт без него. */
    private const val LOGCAT_BUDGET_MS = 2_500L
    /** A failing KeyMint must not stall the first, immediately visible report snapshot. */
    private const val KEY_MODE_BUDGET_MS = 1_500L

    /** Snapshot of bounded pre-engine installs; read-only mode alone can change AFTER core init. */
    private data class CryptoBootState(
        val signingInstall: String = "unknown",
        val fileExchangeInstall: String = "unknown",
        val signingMatchesCoreRouting: Boolean? = null,
    )
    @Volatile private var cryptoBootState = CryptoBootState()

    fun noteCryptoBootstrap(signingInstall: String, fileExchangeInstall: String, signingMatchesCoreRouting: Boolean?) {
        cryptoBootState = CryptoBootState(signingInstall, fileExchangeInstall, signingMatchesCoreRouting)
    }

    /**
     * Строка вместо раздела журнала процесса, пока он читается: в быстрой
     * части отчёта честнее сказать «читается», чем «строк нет».
     */
    private const val LOGCAT_PENDING_LINE =
        "журнал процесса читается — раздел обновится сам (секунда-две)"

    /** Сколько записей журнала показывать списком в окне «Логи» (свежие сверху). */
    private const val EVENT_ROWS = 40

    /** Этапы сбора — их словами показывает окно «Логи». */
    const val STAGE_DEVICE = "читаю состояние телефона…"
    const val STAGE_LOGCAT = "читаю журнал процесса…"
    const val STAGE_REPORT = "собираю текст отчёта…"

    private val lock = Any()
    private val journal = ArrayDeque<DiagnosticsJournalEntry>(MAX_EVENTS)

    /** Счётчики сессии: растут от событий, никогда не спамят журнал. */
    private val counters = LinkedHashMap<String, Long>()

    /** Когда процесс приложения запустился: по этой отметке считается сессия. */
    private val sessionStartedAtMs = System.currentTimeMillis()

    // ── Публичные операции ─────────────────────────────────────────────

    /** Обычное событие (успех/ход процесса). Только короткий служебный факт! */
    fun record(area: String, detail: String) = append(DiagnosticsLevel.INFO, area, detail)

    /** Внимание: объясняет поведение, но ещё не поломка. */
    fun recordWarning(area: String, detail: String) = append(DiagnosticsLevel.WARN, area, detail)

    /** Поломка: передача/связь/ядро не работают. */
    fun recordFailure(area: String, detail: String) = append(DiagnosticsLevel.BAD, area, detail)

    /** Успешный итог: удобно видеть в журнале отдельно от «просто событий». */
    fun recordSuccess(area: String, detail: String) = append(DiagnosticsLevel.OK, area, detail)

    /** Увеличить счётчик сессии (в журнал не пишется). */
    fun count(key: String, delta: Long = 1L) {
        if (delta == 0L) return
        synchronized(lock) { counters[key] = (counters[key] ?: 0L) + delta }
    }

    /**
     * Поставить значение-«стрелку», а не счётчик: сколько соседей телефон
     * считает в сети ПРЯМО СЕЙЧАС. Счётчик тут врёт (он только растёт), а
     * владельцу 2026-11-17 нужно было видеть текущее состояние: «не
     * показывает, что друзья на связи».
     */
    fun gauge(key: String, value: Long) {
        synchronized(lock) { counters[key] = value }
    }

    /** Read-only seam for JVM regression tests of event counters. */
    internal fun counterValueForTests(key: String): Long =
        synchronized(lock) { counters[key] ?: 0L }

    /** Увеличить счётчик и узнать новое значение — для «первое и каждое N-е». */
    private fun bump(key: String, delta: Long = 1L): Long {
        synchronized(lock) {
            val next = (counters[key] ?: 0L) + delta
            counters[key] = next
            return next
        }
    }

    // ── Переписка: направления, подтверждения и потери ──────────────────
    // Отдельно от счётчиков держим «когда это было»: по свежести входящих
    // видно, идут ли сообщения от собеседника, — владельцу не нужно
    // сопоставлять числа со временем в журнале.
    //
    // Владелец 2026-10-07: «мои сообщения до него доходят, а от него ко мне
    // нет». Тихую потерю входящего (конверт не вскрылся) раньше в отчёте не
    // было видно вовсе — теперь это предупреждение в журнале и число в
    // разделе [сообщения].

    @Volatile private var lastIncomingAtMs = 0L
    @Volatile private var lastOutgoingAtMs = 0L
    @Volatile private var lastAckAtMs = 0L

    /** Когда собеседник в последний раз присылал новый ключ (переустановка). */
    @Volatile private var peerKeyChangedAtMs = 0L

    /** Входящее сообщение легло в переписку. */
    fun noteMessageIncoming() {
        lastIncomingAtMs = System.currentTimeMillis()
        val total = bump(Counters.MSG_IN)
        // В журнал — первое и каждое двадцатое: иначе долгая переписка
        // вытеснила бы из журнала всё остальное.
        if (total == 1L || total % 20L == 0L) {
            append(DiagnosticsLevel.OK, "msg", "входящие доходят: в переписку легло $total-е сообщение")
        }
    }

    /** Исходящее сообщение отправлено с этого телефона. */
    fun noteMessageOutgoing() {
        lastOutgoingAtMs = System.currentTimeMillis()
        val total = bump(Counters.MSG_OUT)
        if (total == 1L || total % 20L == 0L) {
            append(DiagnosticsLevel.INFO, "msg", "исходящее отправлено: с этого телефона ушло $total")
        }
    }

    /**
     * Отправка не удалась. Передаём только ВИД ошибки (имя класса исключения),
     * а не её текст: в тексте бывают идентификаторы узла, а отчёт должен
     * оставаться без чужих данных. Вид ошибки достаточно, чтобы отличить «нет
     * сети» от «узел отказал».
     */
    fun noteMessageSendFailed(kind: String) {
        val total = bump(Counters.MSG_SEND_FAILED)
        if (total == 1L || total % 5L == 0L) {
            append(
                DiagnosticsLevel.WARN,
                "msg",
                "исходящее не ушло ($total-е): " + kind.take(40),
            )
        }
    }

    /** Попытка оставлена в очереди; повтор требует связи И доступных ключей. Не доставка. */
    fun noteMessageQueuedOffline() {
        val total = bump(Counters.MSG_QUEUED_OFFLINE)
        if (total == 1L || total % 10L == 0L) {
            append(
                DiagnosticsLevel.INFO,
                "msg",
                "исходящее ожидает условий ($total-я постановка в очередь): нужны связь и доступные ключи; доставка не подтверждена",
            )
        }
    }

    /** Подтверждение доставки: «вторая галочка» на своём сообщении. */
    fun noteDeliveryAck() {
        lastAckAtMs = System.currentTimeMillis()
        bump(Counters.MSG_ACK)
        // В журнал не пишем: подтверждений много, а числа есть в отчёте.
    }

    /**
     * Explain `changed=false` without logging message IDs. The target lookup is
     * deliberately performed immediately before the guarded DAO update, so the
     * next diagnostic report can distinguish an unknown transport ID from an
     * already-terminal row or a row owned by the other side.
     */
    fun noteDeliveryAckTarget(kind: String) {
        val key = when (kind) {
            "matched" -> Counters.MSG_ACK_TARGET_MATCHED
            "not_mine" -> Counters.MSG_ACK_TARGET_NOT_MINE
            "terminal" -> Counters.MSG_ACK_TARGET_TERMINAL
            "service" -> Counters.MSG_ACK_TARGET_SERVICE
            "foreign_service" -> Counters.MSG_ACK_TARGET_FOREIGN_SERVICE
            else -> Counters.MSG_ACK_TARGET_UNKNOWN
        }
        bump(key)
    }

    /**
     * Failed opens count attempts, not unique messages or confirmed peer-key changes. A relay
     * may hand us someone else's ciphertext. Only a separately verified HELLO pin mismatch
     * is evidence of a changed peer binding.
     */
    fun noteSealedNotOpened(
        senderKeyKnown: Boolean,
        staleKeyCopy: Boolean = false,
        localIdentityUnavailable: Boolean = false,
    ) {
        if (localIdentityUnavailable) {
            val attempts = bump(Counters.MSG_IN_NOT_OPENED)
            bump(Counters.MSG_IN_LOCAL_CRYPTO_UNAVAILABLE)
            if (attempts == 1L || attempts % 25L == 0L) {
                append(DiagnosticsLevel.WARN, "msg", "конверт не открылся ($attempts-я попытка); локальные ключи при старте были недоступны, адресат пакета не установлен")
            }
            return
        }
        if (staleKeyCopy) {
            // Recently successful open: usually a delayed/foreign copy, not proof of a broken chat.
            bump(Counters.MSG_IN_NOT_OPENED_STALE)
            return
        }
        val attempts = bump(Counters.MSG_IN_NOT_OPENED)
        if (attempts == 1L || attempts % 25L == 0L) {
            append(
                DiagnosticsLevel.WARN,
                "msg",
                "конверт не открылся ($attempts-я попытка); " +
                    if (senderKeyKnown) "ключ отправителя известен, но адресат и причина не подтверждены"
                    else "ключ отправителя не известен, адресат и причина не подтверждены",
            )
        }
    }

    /** Где именно обнаружилось расхождение ключа: это разные поломки. */
    enum class KeyChangedPath { HELLO, OPENED, UNKNOWN }

    /**
     * Собеседник прислал новый ключ обмена, а у нас закреплён старый (он
     * переустановил приложение или восстановил профиль). Переписка с ним
     * ломается в обе стороны — и именно так выглядит жалоба «от него ко мне не
     * приходят», хотя внешне ничего не сломано. Пишем предупреждением один раз
     * и каждое пятое: подсказка «отсканируйте QR заново» должна быть на виду.
     *
     * [path] называет, ГДЕ поймали расхождение: `hello` — файловый обмен
     * ключами, `opened` — ключ из уже вскрытого сообщения. Без этого отчёт
     * говорил «ключ не совпал», хотя сообщения от собеседника при этом
     * открывались, и понять, какая из двух дорог сломана, было нельзя
     * (владелец 2026-11-14: «этот телефон у кого-то не видит VIP-статус»).
     */
    fun notePeerKeyChanged(path: KeyChangedPath = KeyChangedPath.UNKNOWN) {
        peerKeyChangedAtMs = System.currentTimeMillis()
        when (path) {
            KeyChangedPath.HELLO -> helloKeyMismatch = (helloKeyMismatch ?: 0L) + 1L
            KeyChangedPath.OPENED -> openedKeyMismatch = (openedKeyMismatch ?: 0L) + 1L
            KeyChangedPath.UNKNOWN -> Unit
        }
        val total = bump(Counters.MSG_PEER_KEY_CHANGED)
        if (total == 1L || total % 5L == 0L) {
            append(
                DiagnosticsLevel.WARN,
                "msg",
                "подписанный HELLO не совпал с закреплённым ключом собеседника" +
                    when (path) {
                        KeyChangedPath.HELLO -> " (проверка HELLO)"
                        KeyChangedPath.OPENED -> " (ключ из вскрытого сообщения)"
                        KeyChangedPath.UNKNOWN -> ""
                    } +
                    "; проверьте его личность по другому каналу, прежде чем обновлять QR",
            )
        }
    }

    /** Почему запрос ранга собеседнику не ушёл. Причина, а не «молча нет». */
    enum class RankRefusalReason {
        /** Суточный гейт частоты ещё не отпустил: запрос намеренно не повторялся. */
        GATE_DAILY,
        /** Чата с этим собеседником на телефоне нет — отправлять запрос некуда. */
        NO_CHAT,
        /** Ядро отказало: письмо не ушло и не легло в офлайн-очередь. */
        NO_OWN_NODE,
    }

    /**
     * Запрос ранга не ушёл. Раньше отказ был молчаливым: значок VIP не
     * появлялся, и по отчёту нельзя было понять, почему — суточный гейт,
     * отсутствие чата или отказ ядра (владелец 2026-11-14: «этот телефон у
     * кого-то не видит VIP-статус»). Причина считается и называется: числа
     * видны в разделе `[сессия]`, первая и каждая двадцатая — в журнале,
     * чтобы часто спрашиваемый чат не заливал его строками.
     */
    fun noteRankRefusal(reason: RankRefusalReason) {
        val key = when (reason) {
            RankRefusalReason.GATE_DAILY -> "rank_refused_gate_daily"
            RankRefusalReason.NO_CHAT -> "rank_refused_no_chat"
            RankRefusalReason.NO_OWN_NODE -> "rank_refused_no_own_node"
        }
        val total = bump(key)
        if (total == 1L || total % 20L == 0L) {
            append(
                DiagnosticsLevel.WARN,
                "rank",
                when (reason) {
                    RankRefusalReason.GATE_DAILY ->
                        "ранг собеседника не запрошен: ещё не прошёл суточный интервал между запросами"
                    RankRefusalReason.NO_CHAT ->
                        "ранг собеседника не запрошен: чата с ним на этом телефоне нет"
                    RankRefusalReason.NO_OWN_NODE ->
                        "ранг собеседника не запрошен: ядро отказало, в офлайн-очередь письмо не легло"
                } + " (попыток с начала сессии: $total)",
            )
        }
    }

    /** Сколько расхождений поймано на каждой дороге; null — таких не было. */
    @Volatile
    var helloKeyMismatch: Long? = null
        private set
    @Volatile
    var openedKeyMismatch: Long? = null
        private set

    /** Пакет без узла-отправителя: обрывок служебной строки, в переписку нельзя. */
    fun noteBadSender() {
        val total = bump(Counters.MSG_IN_BAD_SENDER)
        if (total == 1L || total % 5L == 0L) {
            append(DiagnosticsLevel.WARN, "msg", "пакет без узла-отправителя отброшен ($total-й)")
        }
    }

    /**
     * Ход длинного процесса: счётчик растёт всегда, а в журнал попадает лишь
     * каждое [everyN]-е событие (и самое первое) — иначе передача файла
     * вытеснила бы из журнала всё остальное.
     */
    fun recordProgress(key: String, everyN: Int, area: String, detail: () -> String) {
        val total = synchronized(lock) {
            val next = (counters[key] ?: 0L) + 1L
            counters[key] = next
            next
        }
        if (total == 1L || everyN <= 1 || total % everyN == 0L) {
            append(DiagnosticsLevel.INFO, area, detail())
        }
    }

    fun sessionUptimeMs(): Long = System.currentTimeMillis() - sessionStartedAtMs

    // ── Сбор отчёта ────────────────────────────────────────────────────

    /** Готовый отчёт и строки сводки для окна «Логи». */
    data class Snapshot(
        val statusLines: List<DiagnosticsLine>,
        val report: String,
        val createdAtMs: Long,
        val journalSize: Int,
        /** WARN-записи журнала текущего процесса, не исторические строки logcat. */
        val warnCount: Int,
        /** BAD-записи журнала текущего процесса, не исторические строки logcat. */
        val badCount: Int,
        val uptimeMs: Long,
        /** Версия приложения для шапки окна «Логи» («v11.74.194 (11074194)»). */
        val appVersion: String = "",
        /**
         * Последние записи журнала — свежие сверху. Владелец 2026-10-07:
         * «нет логов списка вообще» — список событий теперь виден в окне
         * отдельным блоком, а не только внутри текста отчёта.
         */
        val events: List<DiagnosticsJournalEntry> = emptyList(),
    )

    /**
     * Собирает всё, что нужно для отчёта. Обязательно вне главного потока:
     * здесь вызовы ядра, база и отдельный процесс `logcat -d`.
     *
     * Сбор идёт в два захода, и это принципиально (владелец 2026-10-07:
     * «кнопки не работают и нет логов списка вообще, всё на паузе»):
     *  * сначала быстрая часть — телефон, сеть, база, ядро; её итог сразу
     *    отдаётся в окно через [onPartial], поэтому окно никогда не пустует;
     *  * затем журнал процесса — самая долгая часть; она ограничена по числу
     *    строк и по времени (см. [scanLogcat]), и её результат уточняет отчёт.
     *
     * [onStage] называет текущий шаг словами — по нему видно, что сбор идёт,
     * а не «всё на паузе».
     */
    suspend fun collect(
        context: Context,
        onStage: ((String) -> Unit)? = null,
        onPartial: ((Snapshot) -> Unit)? = null,
    ): Snapshot = withContext(Dispatchers.IO) {
        val createdAtMs = System.currentTimeMillis()
        val journalSnapshot = synchronized(lock) {
            journal.toList() to counters.toMap()
        }
        // Publish a copyable partial before potentially blocking native/Room probes.
        onPartial?.invoke(InitialDiagnosticsSnapshot.create(createdAtMs, sessionStartedAtMs, journalSnapshot.first))
        onStage?.invoke(STAGE_DEVICE)
        val thermalCpu = ThermalCpuDiagnostics.report(context.applicationContext)
        val quickFacts = RuntimeDiagnostics.measure(DiagnosticOperation.REPORT_FACTS) {
            gatherFacts(context.applicationContext, createdAtMs, journalSnapshot.second, LogcatScan.EMPTY)
        }
        onPartial?.invoke(
            snapshotOf(quickFacts.copy(operationalDetails = thermalCpu + ApplicationStartupDiagnostics.report() + ServiceStartupDiagnostics.report()), journalSnapshot.first, listOf(LOGCAT_PENDING_LINE), createdAtMs),
        )
        onStage?.invoke(STAGE_LOGCAT)
        val logcat = RuntimeDiagnostics.measure(DiagnosticOperation.LOGCAT_READ) { scanLogcat() }
        // Из журнала процесса в факты попадают только агрегаты: уровни W/E,
        // исходы STUN, состояние очереди и сигналы ядра. Сырые строки отдельно
        // фильтруются/редактируются; телефон второй раз не опрашиваем.
        val logcatFacts = if (logcat.isEmpty) {
            quickFacts
        } else {
            quickFacts.copy(
                coreMessageSignals = logcat.coreMessageSignals,
                relayQueueFull = logcat.relayQueueFull,
                relayQueueOwn = logcat.queueOwn,
                relayQueueForeign = logcat.queueForeign,
                relayQueueOwnSignals = logcat.queueOwnSignals,
                relayQueueRecipients = logcat.queueRecipients,
                relayQueueOwnLimit = logcat.queueOwnLimit,
                relayQueueOwnOldestSecs = logcat.queueOwnOldestSecs,
                relayQueueByClass = logcat.queueByClass,
                relayQueueOwnEvictions = logcat.queueOwnEvictions,
                relayQueueOwnDrained = logcat.queueOwnDrained,
                relayQueueOwnEvictionsAreCumulative = logcat.queueOwnEvictionsAreCumulative,
                stunFailedCycles = logcat.stunFailedCycles,
                stunSuccessfulBindings = logcat.stunSuccessfulBindings,
                stunLastAttemptFailed = logcat.stunLastAttemptFailed,
                helperRoutes = logcat.helperRoutes,
                logcatWarnings = logcat.severities.warnings,
                logcatErrors = logcat.severities.errors,
            )
        }
        // Опрос ядра перекрывает logcat-выборку там, где ядро токены шлёт:
        // очередь/отбросы становятся снимком момента, а не счастьем хвоста.
        val directStatusNow = runCatching { RustBridge.directChannelStatus() }.getOrNull()
        val facts = logcatFacts
            .withRelayQueueCoreFacts(RelayQueueCoreFacts.parse(directStatusNow))
            .withCoreExtendedFacts(CoreExtendedFacts.parse(directStatusNow))
        onStage?.invoke(STAGE_REPORT)
        // On-demand storage inspection runs AFTER the immediately visible partial report.
        // No background polling, no cleanup, no identity/key-store access.
        val storage = runCatching {
            RuntimeDiagnostics.measure(DiagnosticOperation.STORAGE_AUDIT) { RelayStorageInspector.collect(context.applicationContext) }
        }
            .getOrDefault(RelayStorageDiagnostics(status = "unavailable"))
        val health = runCatching { RuntimeDiagnostics.snapshot(context.applicationContext) }
            .getOrDefault(RuntimeHealthSnapshot())
        val details = thermalCpu + ApplicationStartupDiagnostics.report() +
            ServiceStartupDiagnostics.report(logcat.engineStartBreakdown) +
            OperationalDiagnostics.storageTrend(storage) + OperationalDiagnostics.journalReport() +
            OperationalDiagnostics.wakeReport() + com.vladimir.messenger.service.IncomingAckDeduplicator.reportLine() + "\n" +
            powerBreakdown(context.applicationContext, createdAtMs, if (logcat.powerActivity.nativePresent) logcat.powerActivity else parsePolledPower(runCatching { RustBridge.directChannelStatus() }.getOrNull()) ?: logcat.powerActivity, health.operations) +
            logcat.relayCleanup.render() +
            com.vladimir.messenger.data.story.DurableStorySender.report(context.applicationContext) +
            com.vladimir.messenger.data.avatavideo.PeerVideoAvatarStore.report(context.applicationContext) +
            com.vladimir.messenger.data.story.StoryFeedbackStore.report(context.applicationContext) +
            com.vladimir.messenger.data.maintenance.AutomaticMaintenance.report(context.applicationContext) +
            com.vladimir.messenger.data.schedule.ScheduledSendStore.cancelDiagnostics() +
            CrashTrace.report(context.applicationContext)
        snapshotOf(facts.copy(relayStorage = storage, runtimeHealth = health,
            operationalHealth = OperationalDiagnostics.tracker.snapshot().withPreviousGoodput(OperationalDiagnostics.lastGoodput(true), OperationalDiagnostics.lastGoodput(false), System.currentTimeMillis()), operationalDetails = details,
            push = facts.push ?: pushSnapshot(context.applicationContext)),
            journalSnapshot.first, logcat.lines, createdAtMs)
    }

    private fun powerBreakdown(
        context: Context,
        nowMs: Long,
        power: PowerActivitySnapshot,
        operations: List<OperationHealth>,
    ): String {
        val batteryManager = runCatching { context.getSystemService(BatteryManager::class.java) }.getOrNull()
        val chargeUah = runCatching {
            batteryManager?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
                ?.takeIf { it != Long.MIN_VALUE && it > 0L }
        }.getOrNull()
        val currentNowUa = runCatching {
            batteryManager?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                ?.takeIf { it != Long.MIN_VALUE }
        }.getOrNull()
        val uid = Process.myUid()
        val rxBytes = runCatching {
            TrafficStats.getUidRxBytes(uid).takeIf { it >= 0L }
        }.getOrNull()
        val txBytes = runCatching {
            TrafficStats.getUidTxBytes(uid).takeIf { it >= 0L }
        }.getOrNull()
        val piggyback = com.vladimir.messenger.service.OutgoingPiggybackCoordinator.policy.snapshot(nowMs)
        return power.render(
            piggyback = piggyback,
            operations = operations,
            // 8, а не 5: рядом с типами событий теперь стоят подшаги
            // `message_received` (`msg_open`, `msg_canseal`, `msg_bind`), и при
            // прежнем потолке самый дорогой подшаг мог не попасть в отчёт.
            coreEventDetails = RuntimeDiagnostics.operations.detailSnapshot(DiagnosticOperation.CORE_EVENTS, limit = 8),
            workerDetails = RuntimeDiagnostics.operations.detailSnapshot(DiagnosticOperation.WORKER, limit = 8),
            chargeCounterUah = chargeUah,
            currentNowUa = currentNowUa,
            rxBytesUid = rxBytes,
            txBytesUid = txBytes,
            loadGovernor = runCatching {
                val governor = com.vladimir.messenger.data.swarm.ForeignTransitGovernor.snapshot()
                PowerActivitySnapshot.LoadGovernorLine(
                    serverMode = runCatching { com.vladimir.messenger.data.swarm.ServerMode.isEnabled(context) }
                        .getOrDefault(false),
                    budgetPercent = governor.budgetPercent,
                    loadPercent = governor.loadPercent,
                    throttled = governor.throttled,
                    reason = governor.reason,
                    yields = governor.yields,
                )
            }.getOrNull(),
        )
    }

    /**
     * Read-only push state. Never constructs the push runtime, so a report taken
     * in a build with the gate closed costs nothing and cannot create journals.
     */
    private fun pushSnapshot(context: Context): PushSnapshot? = runCatching {
        val gate = com.vladimir.messenger.data.push.PushServiceLocator.enabled(context)
        val receive = com.vladimir.messenger.data.push.PushServiceLocator.receiving(context)
        val endpoint = com.vladimir.messenger.data.push.PushServiceLocator.endpoint(context) != null
        com.vladimir.messenger.data.push.PushDiagnostics.snapshot(context, gate, receive, endpoint)
    }.getOrNull()

    private fun snapshotOf(
        facts: DiagnosticsFacts,
        entries: List<DiagnosticsJournalEntry>,
        logcatLines: List<String>,
        createdAtMs: Long,
    ): Snapshot = Snapshot(
        statusLines = DiagnosticsReport.summaryLines(facts),
        report = DiagnosticsReport.render(facts, entries, logcatLines),
        createdAtMs = createdAtMs,
        journalSize = entries.size,
        // Эти индикаторы — события текущей сессии; выборка logcat показана отдельно.
        warnCount = entries.count { it.level == DiagnosticsLevel.WARN },
        badCount = entries.count { it.level == DiagnosticsLevel.BAD },
        uptimeMs = (createdAtMs - sessionStartedAtMs).coerceAtLeast(0L),
        appVersion = facts.appVersion,
        events = entries.asReversed().take(EVENT_ROWS),
    )

    // ── Факты с телефона ───────────────────────────────────────────────

    private suspend fun gatherFacts(
        context: Context,
        createdAtMs: Long,
        counters: Map<String, Long>,
        logcat: LogcatScan,
    ): DiagnosticsFacts {
        val battery = batteryFacts(context)
        val network = networkFacts(context)
        val database = databaseFacts(context)
        val coreBuild = safeNative { RustBridge.coreBuildInfo() }
        val mqttSeparator = " · MQTT: "
        val mqttAt = coreBuild.indexOf(mqttSeparator)
        val coreLine = if (mqttAt >= 0) coreBuild.take(mqttAt) else coreBuild
        val mqttLine = if (mqttAt >= 0) {
            "MQTT: " + coreBuild.substring(mqttAt + mqttSeparator.length)
        } else {
            ""
        }
        // Read-only key modes: neither creates a seed nor serializes a binding into the report.
        // Do not infer the cause of a failed open from a known sender binding alone.
        val keyModes = DiagnosticKeyProbe.read(context, KEY_MODE_BUDGET_MS)
        val signingSeedMode = keyModes.first
        val fileExchangeMode = keyModes.second
        val installedSigningMode = safeNative { uniffi.p2p_core.identitySigningMode() }
        val boot = cryptoBootState
        val runningState = runCatching { RustBridge.runningForDiagnostics() }.getOrNull()
        val running = runningState == true
        val liveDirect = if (running) runCatching { RustBridge.liveSwarmPeerIds().size }.getOrNull() else null
        // Опрос ядра сейчас (диаг 2026-12-26, пп. A/B): очередь и отбросы —
        // фактом, а не счастьем хвоста logcat. Старое ядро токенов не шлёт — null.
        val directStatusNow = if (running) runCatching { RustBridge.directChannelStatus() }.getOrNull() else null
        val coreQueueFacts = RelayQueueCoreFacts.parse(directStatusNow)
        val coreExtendedFacts = CoreExtendedFacts.parse(directStatusNow)
        val externalAllowed = if (running) runCatching { RustBridge.externalTransportAllowed() }.getOrNull() else null
        // Полное имя java.lang.Runtime: иначе песочница, где нет JDK, видит
        // «Runtime» как имя без объявления (ложное срабатывание проверки).
        val runtime = java.lang.Runtime.getRuntime()
        // Состояние push читается без побочных эффектов: гейт и приём — из
        // сборки и настроек SDK, остальное — счётчики, уже записанные runtime.
        val pushSnapshot: PushSnapshot? = pushSnapshot(context)
        return DiagnosticsFacts(
            createdAtMs = createdAtMs,
            sessionStartedAtMs = sessionStartedAtMs,
            appVersion = appVersion(context),
            androidRelease = Build.VERSION.RELEASE ?: "?",
            androidSdk = Build.VERSION.SDK_INT,
            device = "${Build.MANUFACTURER.take(40)} ${Build.MODEL.take(40)}".trim(),
            ownerLabel = OwnerIdentity.label(context),
            abis = Build.SUPPORTED_ABIS.take(3).joinToString(","),
            locale = Locale.getDefault().toString(),
            memoryUsedMb = (runtime.totalMemory() - runtime.freeMemory()) / MEBIBYTE,
            memoryLimitMb = runtime.maxMemory() / MEBIBYTE,
            storageFreeMb = runCatching {
                StatFs(context.filesDir.absolutePath).availableBytes / MEBIBYTE
            }.getOrDefault(-1L),
            networkAvailable = network.available,
            networkTransport = network.transport,
            networkInternet = network.internet,
            networkMetered = network.metered,
            networkVpn = network.vpn,
            networkValidated = network.validated,
            networkCaptivePortal = network.captivePortal,
            privateDnsActive = network.privateDns,
            dataSaverStatus = network.dataSaver,
            backgroundRestricted = runCatching {
                if (Build.VERSION.SDK_INT >= 28) (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).isBackgroundRestricted else null
            }.getOrNull(),
            linkDownKbps = network.downKbps,
            linkUpKbps = network.upKbps,
            notificationsAllowed = notificationsAllowed(context),
            // Пункт скрыт — в отчёте честно «выключен», даже если в prefs
            // остался старый выбор: туннель в этом случае не поднимается.
            proxyTunnel = com.vladimir.messenger.data.settings.ProxyFeature.AVAILABLE &&
                context.getSharedPreferences("p2p_prefs", Context.MODE_PRIVATE)
                    .getBoolean("proxy_tunnel_enabled", true),
            swarmMode = runCatching {
                SwarmSettings.init(context)
                SwarmSettings.mode.value.title
            }.getOrDefault("неизвестно"),
            onlineHelperParticipationEnabled = runCatching {
                OnlineHelperSettings.init(context)
                OnlineHelperSettings.enabled.value
            }.getOrNull(),
            signingSeedMode = signingSeedMode,
            signingModeReason = com.vladimir.messenger.data.security.IdentitySigningKeyStore.lastModeReason,
            exchangeModeReason = com.vladimir.messenger.data.file.FileExchangeKeyStore.lastModeReason,
            installedSigningMode = installedSigningMode,
            fileExchangeMode = fileExchangeMode,
            signingInstallBeforeCore = boot.signingInstall,
            fileExchangeInstallBeforeCore = boot.fileExchangeInstall,
            signingMatchesCoreRouting = boot.signingMatchesCoreRouting,
            liveDirectSwarmPeers = liveDirect,
            externalTransportAllowed = externalAllowed,
            updateDiagnostics = runCatching {
                UpdateDiagnosticsStore.snapshot(context)
            }.getOrDefault(com.vladimir.messenger.data.diagnostics.UpdateDiagnosticFacts.EMPTY),
            serverMode = runCatching { ServerMode.isEnabled(context) }
                .getOrDefault(ServerModePolicy.DEFAULT_ENABLED),
            batteryPercent = battery.percent,
            batteryCharging = battery.charging,
            powerSave = battery.powerSave,
            batteryExempt = battery.exempt,
            deviceIdle = battery.idle,
            coreRunning = running,
            coreRunningKnown = runningState != null,
            coreBuild = coreLine.ifBlank { "недоступно" },
            coreStage = runCatching { CoreStatus.stage.value }.getOrDefault(""),
            coreReady = runCatching { CoreStatus.ready.value }.getOrDefault(false),
            coreRestarts = counters[Counters.CORE_STARTS] ?: 0L,
            networkStatus = safeNative { RustBridge.networkStatus() },
            connectedPeers = safeNative { RustBridge.connectedPeers().toString() }.toLongOrNull() ?: 0L,
            pendingEvents = safeNative { RustBridge.pendingEvents().toString() }.toLongOrNull() ?: 0L,
            relayCustody = safeNative { RustBridge.relayCustodyMode() },
            relayQuarantine = safeNative { RustBridge.relayQuarantineCount().toString() }.toLongOrNull() ?: 0L,
            mqttLine = mqttLine,
            transferStates = database.states,
            failureCodes = database.failureCodes,
            lastFailureAtMs = database.lastFailureAtMs,
            custodyBytes = database.custodyBytes,
            counters = counters,
            lastIncomingAtMs = lastIncomingAtMs,
            lastOutgoingAtMs = lastOutgoingAtMs,
            lastAckAtMs = lastAckAtMs,
            peerKeyChangedAtMs = peerKeyChangedAtMs,
            helloKeyMismatch = helloKeyMismatch,
            openedKeyMismatch = openedKeyMismatch,
            coreMessageSignals = logcat.coreMessageSignals,
            relayQueueFull = coreQueueFacts?.droppedFullForeign ?: logcat.relayQueueFull,
            relayQueueFullCumulative = coreQueueFacts != null,
            relayQueueDroppedOwnFull = coreQueueFacts?.droppedFullOwn ?: 0L,
            relayQueueDroppedPersonal = coreQueueFacts?.droppedPersonal,
            relayQueueDroppedWake = coreQueueFacts?.droppedWake,
            relayQueueOwnAtLimit = coreQueueFacts?.ownAtLimit,
            relayQueueForeignAtLimit = coreQueueFacts?.foreignAtLimit,
            coreExtended = coreExtendedFacts,
            relayQueuePolled = coreQueueFacts != null,
            relayQueueOwn = coreQueueFacts?.own ?: logcat.queueOwn,
            relayQueueForeign = coreQueueFacts?.foreign ?: logcat.queueForeign,
            relayQueueOwnSignals = coreQueueFacts?.ownTransients ?: logcat.queueOwnSignals,
            relayQueueRecipients = coreQueueFacts?.recipients ?: logcat.queueRecipients,
            relayQueueOwnLimit = coreQueueFacts?.ownLimit ?: logcat.queueOwnLimit,
            relayQueueOwnOldestSecs = coreQueueFacts?.ownOldestSecs?.takeIf { it >= 0L } ?: logcat.queueOwnOldestSecs,
            relayQueueByClass = coreQueueFacts?.byClass ?: logcat.queueByClass,
            relayQueueOwnEvictions = coreQueueFacts?.ownEvictions ?: logcat.queueOwnEvictions,
            relayQueueOwnEvictionsAreCumulative = coreQueueFacts != null || logcat.queueOwnEvictionsAreCumulative,
        )
    }

    /**
     * Итог чтения системного журнала: отфильтрованные строки и безопасные
     * агрегаты (уровни, STUN, очередь, сигналы). Сырые ID не переносятся в
     * агрегаты, а сами строки перед показом проходят редактирование.
     */
    private data class LogcatScan(
        val relayCleanup: RelayCleanupWindow = RelayCleanupWindow(),
        val powerActivity: PowerActivitySnapshot = PowerActivitySnapshot(),
        val lines: List<String>,
        val coreMessageSignals: Long,
        val relayQueueFull: Long,
        /**
         * Последняя сводка очереди из журнала ядра: «Relay-очередь: своих=N
         * чужих=M». null — ядро такой строки ещё не писало (очередь пуста).
         * Владелец 2026-10-07: «нужно разделить свои и чужие».
         */
        val queueOwn: Long?,
        val queueForeign: Long?,
        /**
         * Сколько из «своих» — служебное: сигналы транспорта (NAT-пробивание,
         * «печатает…») и пакеты файловой передачи. Владелец 2026-10-07: в отчёте
         * было «своё ждёт получателя=1000», и по нему нельзя было понять, что
         * внутри сплошь сигналы, вытеснявшие переписку. Теперь это видно.
         */
        val queueOwnSignals: Long?,
        val queueRecipients: Long?,
        /** Предел своего резерва и возраст старейшей своей записи из той же строки. */
        val queueOwnLimit: Long?,
        val queueOwnOldestSecs: Long?,
        /**
         * Разбивка резерва по важности из той же строки:
         * `по-важности=[пробуждение 10, личное 323, прочее 54]`.
         *
         * Ядро печатает её с 2026-11-17, а отчёт не читал — и в серии
         * 2026-11-22 (`сервер7`, `своё ждёт получателя=500`) нельзя было
         * установить, чем занят резерв. Без этой разбивки правку вытеснения
         * нечем проверить: она видна только как падение доли `пробуждение` и
         * рост доли `личное` при той же сумме.
         */
        val queueByClass: String?,
        val queueOwnEvictions: Long,
        val queueOwnEvictionsAreCumulative: Boolean,
        /** «снято-по-ACK» из той же сводки: очередь не просто стоит. */
        val queueOwnDrained: Long?,
        val stunFailedCycles: Long,
        val stunSuccessfulBindings: Long,
        val stunLastAttemptFailed: Boolean?,
        val severities: DiagnosticsLogcatLevels,
        val helperRoutes: HelperRouteDiagnostics,
        /** Раскладка запуска ядра; читается из ПОЛНОЙ выборки журнала, не из отобранных строк. */
        val engineStartBreakdown: EngineStartBreakdown? = null,
    ) {
        /** Журнал процесса ещё не читали или прочитать не удалось. */
        val isEmpty: Boolean
            get() = lines.isEmpty() && coreMessageSignals == 0L && relayQueueFull == 0L &&
                queueOwn == null && queueForeign == null && queueOwnSignals == null &&
                queueRecipients == null && queueOwnLimit == null && queueOwnOldestSecs == null &&
                queueByClass == null &&
                queueOwnEvictions == 0L && !queueOwnEvictionsAreCumulative &&
                stunFailedCycles == 0L &&
                stunSuccessfulBindings == 0L && stunLastAttemptFailed == null &&
                severities.warnings == 0L && severities.errors == 0L &&
                helperRoutes == HelperRouteDiagnostics.EMPTY && !powerActivity.nativePresent

        companion object {
            val EMPTY = LogcatScan(
                lines = emptyList(),
                coreMessageSignals = 0L,
                relayQueueFull = 0L,
                queueOwn = null,
                queueForeign = null,
                queueOwnSignals = null,
                queueRecipients = null,
                queueOwnLimit = null,
                queueOwnOldestSecs = null,
                queueByClass = null,
                queueOwnEvictions = 0L,
                queueOwnEvictionsAreCumulative = false,
                queueOwnDrained = null,
                stunFailedCycles = 0L,
                stunSuccessfulBindings = 0L,
                stunLastAttemptFailed = null,
                severities = DiagnosticsLogcatLevels(0L, 0L),
                helperRoutes = HelperRouteDiagnostics.EMPTY,
            )
        }
    }

    private data class BatteryFacts(
        val percent: Int,
        val charging: Boolean,
        val powerSave: Boolean,
        val exempt: Boolean,
        val idle: Boolean,
    )

    private fun batteryFacts(context: Context): BatteryFacts {
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val power = runCatching {
            context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        }.getOrNull()
        return BatteryFacts(
            percent = if (level >= 0 && scale > 0) level * 100 / scale else -1,
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL,
            powerSave = runCatching { power?.isPowerSaveMode == true }.getOrDefault(false),
            exempt = runCatching {
                power?.isIgnoringBatteryOptimizations(context.packageName) == true
            }.getOrDefault(false),
            idle = runCatching { power?.isDeviceIdleMode == true }.getOrDefault(false),
        )
    }

    private data class NetworkFacts(
        val available: Boolean,
        val transport: String,
        val internet: Boolean,
        val metered: Boolean,
        val vpn: Boolean,
        val validated: Boolean? = null,
        val captivePortal: Boolean? = null,
        val privateDns: Boolean? = null,
        val dataSaver: Int? = null,
        val downKbps: Int? = null,
        val upKbps: Int? = null,
    )

    private fun networkFacts(context: Context): NetworkFacts {
        val manager = runCatching {
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        }.getOrNull() ?: return NetworkFacts(false, "неизвестно", false, false, false)
        val network = manager.activeNetwork
            ?: return NetworkFacts(false, "нет сети", false, false, false)
        val caps = manager.getNetworkCapabilities(network)
            ?: return NetworkFacts(true, "неизвестно", false, false, false)
        val transport = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "мобильная сеть"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "Bluetooth"
            else -> "другая"
        }
        return NetworkFacts(
            available = true,
            transport = transport,
            internet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
            vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            captivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
            privateDns = runCatching { if (Build.VERSION.SDK_INT >= 28) manager.getLinkProperties(network)?.isPrivateDnsActive else null }.getOrNull(),
            dataSaver = runCatching { manager.restrictBackgroundStatus }.getOrNull(),
            downKbps = caps.linkDownstreamBandwidthKbps.takeIf { it > 0 },
            upKbps = caps.linkUpstreamBandwidthKbps.takeIf { it > 0 },
        )
    }

    private fun notificationsAllowed(context: Context): Boolean = runCatching {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }.getOrDefault(true)

    private data class DatabaseFacts(
        val states: Map<String, Long>,
        val custodyBytes: Long,
        val failureCodes: List<TransferErrorLine>,
        val lastFailureAtMs: Long?,
    )

    /**
     * Очередь передач из базы: сколько в работе, что ждёт получателя, что
     * лежит на хранении. Читаем через Hilt-точку входа; любая ошибка (например,
     * база ещё закрыта) не должна ломать отчёт — вернём пустые значения.
     */
    private fun databaseFacts(context: Context): DatabaseFacts = runCatching {
        val dao = EntryPointAccessors
            .fromApplication(context, DiagnosticsEntryPoint::class.java)
            .fileTransferDao()
        val states = runBlocking { dao.transferStateCounts() }
            .associate { it.state to it.total }
        val custody = runBlocking { dao.custodyHeldBytes() }
        val failures = runBlocking { dao.transferErrorCounts() }
            .mapNotNull { row ->
                val code = row.errorCode?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                TransferErrorLine(code = code, count = row.total.toLong())
            }
        val lastFailure = runBlocking { dao.lastFailureAtMs() }
        DatabaseFacts(
            states = states,
            custodyBytes = custody,
            failureCodes = failures,
            lastFailureAtMs = lastFailure,
        )
    }.getOrDefault(DatabaseFacts(emptyMap(), 0L, emptyList(), null))

    private fun appVersion(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        "${info.versionName ?: "unknown"} ($versionCode)"
    }.getOrDefault("unknown")

    private fun safeNative(value: () -> String): String = redact(runCatching(value).getOrDefault("unavailable"))

    // ── Журнал ─────────────────────────────────────────────────────────

    private fun append(level: DiagnosticsLevel, area: String, detail: String) {
        val safeArea = area.replace(AREA_SANITIZER, "_").take(24)
        val safeDetail = redact(detail).replace('\n', ' ').take(220)
        val entry = DiagnosticsJournalEntry(
            atMs = System.currentTimeMillis(),
            level = level,
            area = safeArea,
            detail = safeDetail,
        )
        synchronized(lock) {
            while (journal.size >= MAX_EVENTS) journal.removeFirst()
            journal.addLast(entry)
        }
        Log.i(TAG, "${DiagnosticsReport.clock(entry.atMs)} ${level.name} $safeArea: $safeDetail")
    }

    /**
     * `--pid` делает выборку ограниченной своим процессом. Часть старых
     * Android такой аргумент не понимает: пустой раздел безопаснее, чем
     * неограниченный logcat со всем телефоном.
     *
     * Чтение журнала процесса — самая долгая часть сбора, поэтому оно
     * ограничено с двух сторон (владелец 2026-10-07: «кнопки не работают…
     * всё на паузе»):
     *
     *  * `-t` — берём только последние [LOGCAT_LINE_LIMIT] строк. Прежде
     *    читался весь буфер телефона (десятки тысяч строк), и разбор каждой
     *    строки регэкспами занимал минуты: окно «Логи» всё это время стояло
     *    пустым, а кнопки выглядели мёртвыми;
     *  * [LOGCAT_BUDGET_MS] — сколько ждём читателя, и `destroy()` в любом
     *    случае: даже зависший `logcat` больше не держит окно.
     *
     * Приватность та же: в отчёт попадают только отобранные строки после
     * [redact] и [DiagnosticsPrivacy.hidePayloadBodies], а числа (сигналы ядра,
     * отказы пересылки) считаются по необработанному списку — это быстрее и
     * ничего лишнего в отчёт не выносит.
     */
    private fun scanLogcat(budgetMs: Long = LOGCAT_BUDGET_MS): LogcatScan = runCatching {
        val process = ProcessBuilder(
            "logcat",
            // main+system+crash: краш-буфер переживает смерть процесса и
            // показывает последние ошибки до падения (диаг 2026-12-26, п. E).
            "-b", "main,system,crash",
            "-d",
            "-t", LOGCAT_LINE_LIMIT.toString(),
            "-v",
            "threadtime",
            "--pid=${Process.myPid()}",
            "*:V",
        ).redirectErrorStream(true).start()
        val raw = java.util.Collections.synchronizedList(mutableListOf<String>())
        val reader = Thread {
            runCatching {
                // take(), а не break: break внутри лямбды поддерживают не все
                // версии Kotlin, а этот файл обязан собираться как есть.
                process.inputStream.bufferedReader().useLines { sequence ->
                    sequence.take(LOGCAT_LINE_LIMIT).forEach { line -> raw.add(line) }
                }
            }
        }
        reader.isDaemon = true
        reader.start()
        reader.join(budgetMs)
        if (reader.isAlive) {
            Log.w(TAG, "logcat: чтение не уложилось в ${budgetMs}мс, отчёт собран из прочитанного")
        }
        process.destroy()
        val all = synchronized(raw) { raw.toList() }
        val evictionScan = DiagnosticsPrivacy.parseRelayQueueOwnEvictions(all)
        LogcatScan(
            relayCleanup = RelayCleanupWindow.parse(all),
            engineStartBreakdown = EngineStartBreakdown.parse(all),
            powerActivity = PowerActivitySnapshot.parseLatest(all),
            // Свежие строки важнее старых: logcat отдаёт их по времени вперёд.
            lines = DiagnosticsPrivacy.prioritizeLogcatErrors(
                all.filter(::isRelevantProcessLog)
                    .map { DiagnosticsPrivacy.clipLogcatLine(DiagnosticsPrivacy.hidePayloadBodies(redact(it))) },
                limit = MAX_LOGCAT_LINES,
            ),
            coreMessageSignals = all.count { it.contains(CORE_MESSAGE_SIGNAL) }.toLong(),
            relayQueueFull = all.count { it.contains(RELAY_QUEUE_FULL) }.toLong(),
            queueOwn = queueStat(all, "своих="),
            queueForeign = queueStat(all, "чужих="),
            queueOwnSignals = queueStat(all, "сигналов="),
            queueRecipients = queueStat(all, "получателей="),
            // Новые поля: старые сборки ядра их не печатают, тогда null — и в
            // отчёте просто нет этих уточнений (никаких выдуманных нулей).
            queueOwnLimit = queueStat(all, "предел-своих="),
            queueOwnOldestSecs = queueStat(all, "старейшее-своё="),
            queueByClass = parseRelayQueueByClass(all),
            queueOwnEvictions = evictionScan.count,
            queueOwnDrained = relayQueueOwnDrained(all),
            queueOwnEvictionsAreCumulative = evictionScan.cumulative,
            stunFailedCycles = all.count { it.contains(STUN_ALL_SERVERS_FAILED) }.toLong(),
            stunSuccessfulBindings = all.count(::isStunSuccess).toLong(),
            stunLastAttemptFailed = all.lastOrNull(::isStunOutcome)?.contains(STUN_ALL_SERVERS_FAILED),
            severities = DiagnosticsPrivacy.countLogcatSeverities(all),
            helperRoutes = HelperRouteDiagnosticsParser.parse(all),
        )
    }.getOrDefault(LogcatScan.EMPTY)

    /**
     * Число из последней строки «Relay-очередь: своих=N чужих=M». Берём именно
     * последнюю: она самая свежая, а старые строки остаются в журнале после
     * того, как очередь уже разошлась.
     */
    private fun queueStat(lines: List<String>, marker: String): Long? {
        for (line in lines.asReversed()) {
            val at = line.indexOf(RELAY_QUEUE_STATS)
            if (at < 0) continue
            val start = line.indexOf(marker, at)
            if (start < 0) continue
            val digits = line.substring(start + marker.length)
                .takeWhile { it.isDigit() }
            // Пустой хвост маркера — это напечатанное «нет» («старейшее-своё=нет»),
            // а не пропуск поля. Возвращаем null и НЕ идём к более старым строкам:
            // их число относится к уже разошедшейся очереди и выдало бы «нет» за
            // возраст (владелец 2026-10-15).
            return digits.toLongOrNull()
        }
        return null
    }

    private val safeErrorLogTags = setOf(
        "p2p_core",
        "ApuDiagnostics",
        "NetworkMonitor",
        "NetworkChange",
        "CoreServerService",
        "ProxyAutopilot",
    )

    private val knownLogTags = listOf(
        "p2p_core",
        "FileTransfer",
        "ApuDiagnostics",
        "NetworkMonitor",
        "NetworkChange",
        "CoreServerService",
        "ProxyAutopilot",
        // Обмен ключами и отказы по ключу: без этого тега строки «File HELLO …
        // REJECTED: exchange key changed» в отчёт не попадали бы, а это ровно
        // та причина, по которой переписка молчит после переустановки.
        "FileTransferReceiver",
        "FileTransferRouter",
        "File HELLO",
    )

    /**
     * Приметы строк о переписке: их раньше в отчёт не пускал ни один фильтр,
     * а именно они объясняют «сообщения не доходят».
     */
    private val relevantLogWords = listOf(
        "Saved incoming message",
        "Sealed envelope NOT opened",
        "CF sealed envelope not opened",
        "Dropped message with non-node sender",
        "MessageReceived EMITTED",
        "Delivery ACK sent",
        "delivery ACK",
        "Relay-очередь получателя переполнена",
        "Relay-очередь: своих=",
        "запас своих",
        "own_capacity_evictions=",
        // Раскладка запуска ядра по шагам. Без этой строки она писалась в
        // logcat и тут же отбрасывалась отбором по `relevantLogWords`, поэтому
        // владелец её в отчёте не видел. Отчёт 2026-12-25 14:12 показал
        // `starting_engine:5556`, более ранние — 9514 и 9502; назвать виновника
        // можно только по этой строке.
        "ENGINE START BREAKDOWN",
        "вытеснено-своих=",
        "СВОЁ сообщение не удержано",
        "File HELLO",
        "exchange key changed",
        // Присутствие собеседника: если он «выходит в сеть» каждые 10–30 с,
        // связь с ним рвётся, и это объясняет пропажу встречных сообщений.
        "peer online",
        "CROSS-BROKER DUPLICATE DROPPED",
        "F4",
        "STUN",
        "FCAP",
        "APUF",
        "file_chunk_received",
        "MQTT",
        "ONLINE_HELPER",
        "APU_POWER",
        "Engine",
        "мертв", // «движок мёртв» — от ядра о потере связи
        "error",
        "Error",
        "fail",
        "Fail",
        "timeout",
        "Timeout",
        "reconnect",
    )

    private fun isRelevantProcessLog(line: String): Boolean {
        if (knownLogTags.none { line.contains(it) }) return false
        val severity = DiagnosticsPrivacy.logcatSeverity(line)
        val safeErrorTag = safeErrorLogTags.any { line.contains(it) }
        // Keep process E/F diagnostics even when their message has no keyword
        // match, but only for network/core tags (not file-name-bearing transfer
        // logs). redact() and payload scrubbing still run before selection.
        if ((severity == "E" || severity == "F") && safeErrorTag) return true
        return relevantLogWords.any { line.contains(it) }
    }

    private fun isStunSuccess(line: String): Boolean =
        line.contains(STUN_SUCCESS) ||
            (line.contains("STUN(7777):") && line.contains(" sees us as "))

    private fun isStunOutcome(line: String): Boolean =
        line.contains(STUN_ALL_SERVERS_FAILED) || isStunSuccess(line)

    // ── Приватность ────────────────────────────────────────────────────

    private val AREA_SANITIZER = Regex("[^A-Za-z0-9_-]")

    /**
     * Редактор обязан скрывать contact/message IDs и адреса до копирования
     * отчёта. Сами правила — в `DiagnosticsPrivacy` (чистый Kotlin): их
     * проверяют JVM-тесты на runner.
     */
    internal fun redact(text: String): String = DiagnosticsPrivacy.redact(text)

    private const val STUN_ALL_SERVERS_FAILED = "STUN: all servers failed"
    private const val STUN_SUCCESS = "STUN: получен внешний адрес"

    /** Строка ядра: сообщение дошло до EventBus, то есть передано приложению. */
    private const val CORE_MESSAGE_SIGNAL = "MessageReceived EMITTED"

    /** Строка ядра: пересылка не смогла сохранить пакет — очередь получателя полна. */
    private const val RELAY_QUEUE_FULL = "Relay-очередь получателя переполнена"

    /** Минутная сводка ядра: «Relay-очередь: своих=N чужих=M всего=T». */
    private const val RELAY_QUEUE_STATS = "Relay-очередь: своих="

    private const val MEBIBYTE = 1024L * 1024L
}

/** Hilt-точка входа для чтения очереди передач в фоне. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface DiagnosticsEntryPoint {
    fun fileTransferDao(): FileTransferDao
}
