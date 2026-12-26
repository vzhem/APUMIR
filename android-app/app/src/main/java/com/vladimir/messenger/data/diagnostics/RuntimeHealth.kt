package com.vladimir.messenger.data.diagnostics

/** Fixed-cardinality metrics: never accept a path, ID, exception message or user text as a label. */
enum class DiagnosticOperation {
    CORE_EVENTS, FILE_PUMP, GROUP_FILE_PUMP, APK_PUMP, DIRECT_DELETE_PUMP, GROUP_DELETE_PUMP,
    CHAT_RETRY_PUMP, STORY_PUMP, REPORT_FACTS, LOGCAT_READ, STORAGE_AUDIT, KEY_MODE_PROBE,
    FEATURE_PACK_PUMP, OUTBOX_PUMP, UNCONFIRMED_OUTBOX_PUMP, CUSTODY_RECONCILE,
    DEFERRED_DELIVERY_PUMP, PIGGYBACK_FLUSH,
    /**
     * Одна попутная задача (стикеры, адресная книга, профиль) в своём бюджете.
     *
     * Отдельно от [PIGGYBACK_FLUSH]: то измерение — весь список разом, и
     * именно его общий таймер 12 с и обрезал (отчёты `v11.74.559`,
     * 2026-11-22). Здесь видно, какая задача сколько заняла.
     */
    PIGGYBACK_TASK,
    /**
     * Круг насоса файлов, который ждал своей очереди, а не работал.
     *
     * Отчёт `сервер7` (2026-11-22): `файлы` 69 889 411 мс при передачах,
     * которые на самом деле стояли. Причина арифметики: `[файлы]` — это
     * `measure { pumpOutgoing() }`, а `pumpOutgoing` берёт общий мьютекс и
     * ждёт, пока предыдущий круг закончит. Ожидание попадало в то же
     * измерение, что и работа, поэтому сумма росла от частоты вызовов, а не
     * от объёма передачи. Теперь ожидание видно отдельной строкой.
     */
    FILE_PUMP_WAIT,
    /**
     * Поиск собеседников, которым нужен обмен ключами для файлов.
     *
     * Отчёт владельца 2026-12-25 16:22 (CUBOT KINGKONG X, v11.74.628):
     * `файлы=10949 мс (4 раз, макс 5427 мс)` — самая большая оставшаяся цифра,
     * а разложить её было нечем: `pumpOutgoing()` меряется целиком. Теперь этот
     * проход виден сам по себе, и следующий отчёт прямо скажет, он ли съел
     * пять секунд или что-то ещё внутри насоса.
     */
    HELLO_SWEEP,
    /**
     * Один запуск фоновой задачи WorkManager — от `onStartJob` до результата.
     *
     * Отчёт `apu-diag/6` (2026-11-24, 1 ч 26 мин) показал `background_cpu_percent
     * =107.9` и четыре потока `WM.task-1..4` общей суммой ≈85 минут CPU, но
     * имена задач нигде не было видно: `WM.task-N` — это пул потоков
     * WorkManager, а не задача. Здесь измерение называется по классу задачи
     * (`pushwake`, `maintenance`, …), поэтому видно, какая именно держит пул.
     * Метка чистится общим правилом: только строчные латинские и цифры.
     */
    WORKER,
}

enum class DiagnosticOutcome { OK, FAILED, CANCELLED }

data class OperationHealth(
    val operation: DiagnosticOperation,
    val completed: Long,
    val failed: Long,
    val cancelled: Long,
    val lastMs: Long,
    val maxMs: Long,
    val inFlight: Int,
    val oldestInFlightMs: Long?,
    val lastFinishedAgoMs: Long?,
    val totalMs: Long = 0,
    /**
     * Метка самого старого висящего измерения — того, что стоит дольше всех.
     *
     * Отчёт `сервер1` (2026-11-22): `in_flight=1 · oldest=1162 с` без ответа,
     * НА ЧЁМ стоит полоса. Теперь здесь тип события (`message_received`, …)
     * или место вызова насоса (`periodic`, …) — фиксированный набор, ни ID,
     * ни текстов (см. [StuckOperationWatch.coerceDetail]).
     */
    val oldestInFlightDetail: String? = null,
    /**
     * Сколько завершений попало на паузу процесса (заморозка фонового
     * приложения системой), а не на работу обработчика.
     *
     * Без этого поля отчёт `сервер21` (2026-11-22) показывал
     * `op=core_events · max_ms=2819954` — 47 минут «в одном событии», из-за
     * чего искали зависший обработчик. Обработчик не висел: процесс заморозили,
     * монотонные часы продолжали идти, и разница легла в max_ms.
     */
    val paused: Long = 0,
    /** Наибольшая пауза, попавшая в это измерение; в [maxMs] не входит. */
    val pausedMaxMs: Long = 0,
)

/**
 * Сколько времени ушло на КАЖДЫЙ тип события внутри одной операции.
 *
 * Отчёт CUBOT KINGKONG 9 (2026-11-23, 3 ч 23 мин): `события_ядра` = 26 927
 * кругов и 3 052 285 мс — треть окна, но по числу не видно, какой именно тип
 * события это время съел, и следующая правка делалась бы по догадке. Метка —
 * фиксированный набор (`StuckOperationWatch.coerceDetail`), не ID, не путь и не
 * текст сообщения, поэтому кардинальность ограничена на входе.
 */
data class OperationDetailHealth(
    val operation: DiagnosticOperation,
    val detail: String,
    val completed: Long,
    val totalMs: Long,
    val maxMs: Long,
)

/**
 * Тайминги операций по монотонным часам, с отделением паузы процесса от работы.
 *
 * [cpuClock] — время CPU процесса в миллисекундах (на телефоне
 * `Process.getElapsedCpuTime()`). Монотонные часы не останавливаются, когда
 * система замораживает фоновое приложение (cgroup freezer, Doze, AppFreezer),
 * поэтому одно «событие» ровно после пробуждения выглядит как 47 минут работы.
 * Признак паузы проверяемый: прошло много времени, а CPU почти не потрачен.
 *
 * Правило намеренно узкое. Порог [PAUSE_MIN_MS] — две минуты: один обработчик
 * события в этом приложении не работает так долго (у него есть свои таймауты),
 * поэтому всё, что дольше, — либо пауза, либо настоящий дефект. Дефект
 * остаётся в [OperationHealth.maxMs], если CPU действительно горел: тогда
 * соотношение CPU/время велико и это видно. Пауза уходит в
 * [OperationHealth.paused] и не выдаёт себя за работу.
 */
class OperationHealthTracker(
    private val clock: () -> Long,
    private val cpuClock: () -> Long = { 0L },
) {
    data class Ticket internal constructor(internal val id: Long, internal val operation: DiagnosticOperation)
    private data class Running(val ticket: Ticket, val at: Long, val cpuAt: Long, val detail: String?)
    private data class Totals(var completed: Long = 0, var failed: Long = 0, var cancelled: Long = 0,
        var last: Long = 0, var max: Long = 0, var total: Long = 0, var finished: Long? = null,
        var paused: Long = 0, var pausedMax: Long = 0)
    private val active = LinkedHashMap<Long, Running>()
    private val totals = LinkedHashMap<DiagnosticOperation, Totals>()
    /** Разбивка по типам событий: ключ — (операция, чистая метка). */
    private val detailTotals = LinkedHashMap<Pair<DiagnosticOperation, String>, Totals>()
    private var sequence = 0L
    @Volatile var dropped: Long = 0L
        private set

    /** Сколько меток не попало в разбивку из-за потолка (видно, что данные урезаны). */
    @Volatile var droppedDetails: Long = 0L
        private set

    /**
     * @param detail метка висящего измерения (тип события, место вызова).
     *        Чистится здесь же — единая точка, все вызывающие под защитой.
     */
    @Synchronized fun begin(operation: DiagnosticOperation, detail: String? = null): Ticket? {
        if (active.size >= 32) { dropped++; return null }
        val ticket = Ticket(++sequence, operation)
        active[ticket.id] = Running(ticket, clock(), cpuClock(), StuckOperationWatch.coerceDetail(detail))
        return ticket
    }

    /**
     * @param durationMs известная длительность, когда измеряется не «от начала
     *        до сейчас», а готовое число (ожидание очереди). `null` — считать
     *        по часам, как обычно.
     */
    @Synchronized fun finish(ticket: Ticket?, outcome: DiagnosticOutcome, durationMs: Long? = null) {
        if (ticket == null) return
        val candidate = active[ticket.id] ?: return
        if (candidate.ticket !== ticket) return
        val running = active.remove(ticket.id) ?: return
        val now = clock()
        val duration = durationMs?.coerceAtLeast(0) ?: (now - running.at).coerceAtLeast(0)
        // Готовое число — это уже отделённое ожидание: делить его на «работу и
        // паузу» нечего, иначе двухминутная очередь выглядела бы как пауза.
        val (worked, pausedMs) = if (durationMs != null) {
            duration to 0L
        } else {
            split(duration, (cpuClock() - running.cpuAt).coerceAtLeast(0))
        }
        val total = totals.getOrPut(running.ticket.operation) { Totals() }
        total.completed++
        if (outcome == DiagnosticOutcome.FAILED) total.failed++
        if (outcome == DiagnosticOutcome.CANCELLED) total.cancelled++
        total.last = worked
        total.max = maxOf(total.max, worked)
        total.total = (total.total + worked).coerceAtLeast(total.total)
        if (pausedMs > 0) {
            total.paused++
            total.pausedMax = maxOf(total.pausedMax, pausedMs)
        }
        total.finished = now
        // Разбивка по типу события — только когда метка есть (тип события у
        // `события_ядра`, место вызова у насосов). Число меток ограничено:
        // фиксированный набор на входе плюс потолок на выходе.
        running.detail?.let { detail ->
            val key = running.ticket.operation to detail
            val bucket = detailTotals[key]
            if (bucket == null && detailTotals.size >= MAX_DETAILS) {
                droppedDetails++
            } else {
                val current = bucket ?: Totals().also { detailTotals[key] = it }
                current.completed++
                current.last = worked
                current.max = maxOf(current.max, worked)
                current.total = (current.total + worked).coerceAtLeast(current.total)
                if (outcome == DiagnosticOutcome.FAILED) current.failed++
            }
        }
    }

    /**
     * Разбивка одной операции по типам событий, самая дорогая — первой.
     *
     * Нужна для `события_ядра`: по ней видно, что именно держит полосу
     * (например, `message_received` против `peer_discovered`), а не только итог.
     */
    @Synchronized fun detailSnapshot(operation: DiagnosticOperation, limit: Int = 5): List<OperationDetailHealth> =
        detailTotals.entries
            .filter { it.key.first == operation }
            .map { (key, value) ->
                OperationDetailHealth(operation, key.second, value.completed, value.total, value.max)
            }
            .sortedWith(compareByDescending<OperationDetailHealth> { it.totalMs }.thenByDescending { it.completed })
            .take(limit)

    /**
     * Разделить измерение на работу и паузу.
     *
     * Признак заморозки: измерение дольше [PAUSE_MIN_MS], а CPU за это время
     * почти не тратился — меньше [PAUSE_CPU_RATIO_PERCENT] от прошедшего. Так
     * выглядит именно заморозка: таймер идёт, поток стоит. Горячий цикл того же
     * размера даст высокое CPU и останется в `max_ms` как настоящая проблема.
     *
     * Неизвестное CPU (0 в начале процесса или счётчик недоступен) не считается
     * доказательством паузы: длинное измерение тогда честно остаётся в max_ms.
     *
     * @return (сколько работали, сколько стояли)
     */
    private fun split(durationMs: Long, cpuMs: Long): Pair<Long, Long> {
        if (durationMs < PAUSE_MIN_MS || cpuMs <= 0) return durationMs to 0L
        if (cpuMs * 100 > durationMs * PAUSE_CPU_RATIO_PERCENT) return durationMs to 0L
        // В паузе работа — это потраченный CPU, а не ноль: обработчик
        // действительно работал эти миллисекунды, и ноль сделал бы max_ms
        // бесполезным для каждого измерения, попавшего на заморозку.
        return cpuMs.coerceAtMost(durationMs) to durationMs
    }

    @Synchronized fun snapshot(): List<OperationHealth> {
        val now = clock()
        return DiagnosticOperation.entries.mapNotNull { operation ->
            val running = active.values.filter { it.ticket.operation == operation }
            val total = totals[operation]
            if (total == null && running.isEmpty()) return@mapNotNull null
            val oldest = running.minByOrNull { it.at }
            OperationHealth(operation, total?.completed ?: 0, total?.failed ?: 0, total?.cancelled ?: 0,
                total?.last ?: 0, total?.max ?: 0, running.size,
                oldest?.let { (now - it.at).coerceAtLeast(0) },
                total?.finished?.let { (now - it).coerceAtLeast(0) }, total?.total ?: 0,
                paused = total?.paused ?: 0, pausedMaxMs = total?.pausedMax ?: 0,
                oldestInFlightDetail = oldest?.detail)
        }
    }

    private companion object {
        /** Короче двух минут обработчик одного события в этом приложении не живёт. */
        const val PAUSE_MIN_MS = 120_000L

        /** Меньше 5% CPU от прошедшего времени — процесс стоял, а не работал. */
        const val PAUSE_CPU_RATIO_PERCENT = 5L

        /** Потолок разбивки: типов событий десятки, а не тысячи. */
        const val MAX_DETAILS = 64
    }
}

data class UiResponsiveness(val active: Boolean, val samples: Long, val lateCompleted: Long,
    val overdueProbes: Long, val maxCompletedLagMs: Long, val pendingAgeMs: Long?)

/** Uptime clock + visibility gate: screen-off/background time is not called an ANR. */
class UiResponsivenessTracker {
    private var active = false
    private var sequence = 0L
    private var pending: Pair<Long, Long>? = null
    private var reported = false
    private var samples = 0L
    private var late = 0L
    private var overdue = 0L
    private var maxLag = 0L

    @Synchronized fun visible(value: Boolean) {
        if (active != value) { active = value; pending = null; reported = false }
    }
    @Synchronized fun begin(now: Long): Long? {
        if (!active || pending != null) return null
        val id = ++sequence
        pending = id to now
        reported = false
        return id
    }
    @Synchronized fun complete(id: Long, now: Long) {
        val current = pending ?: return
        if (!active || id != current.first) return
        val lag = (now - current.second).coerceAtLeast(0)
        samples++
        if (lag >= LATE_MS) late++
        maxLag = maxOf(maxLag, lag)
        pending = null
    }
    @Synchronized fun checkOverdue(now: Long): Long? {
        val current = pending ?: return null
        val age = (now - current.second).coerceAtLeast(0)
        if (!active || reported || age < LATE_MS) return null
        reported = true
        overdue++
        return age
    }
    @Synchronized fun snapshot(now: Long) = UiResponsiveness(active, samples, late, overdue, maxLag,
        pending?.let { (now - it.second).coerceAtLeast(0) })

    companion object {
        const val LATE_MS = 1500L
    }
}

data class RuntimeHealthSnapshot(
    val ui: UiResponsiveness? = null,
    val operations: List<OperationHealth> = emptyList(),
    val droppedTimings: Long = 0,
    val nativeHeapBytes: Long? = null,
    val pssKiB: Int? = null,
    val trimCallbacks: Long = 0,
    val lastTrimLevel: Int? = null,
    val exitHistory: List<PreviousProcessExit> = emptyList(),
    val exitStatus: ExitHistoryStatus = ExitHistoryStatus.UNAVAILABLE,
    /**
     * Ограниченный дамп потоков — непустой, только если в [operations] есть
     * затык (см. [StuckOperationWatch]). Снимается один раз при построении
     * снимка, а не при отрисовке, чтобы не снимать дважды.
     */
    val stuckStacks: List<StuckThread> = emptyList(),
) {
    fun render(): String = buildString {
        appendLine("[отзывчивость и работа служб]")
        appendLine("UI: foreground/screen-on probes, uptime clock; задержка не является доказательством ANR.")
        val state = ui
        appendLine("ui_probe_active=${state?.active ?: false} · completed=${state?.samples ?: 0} · late_completed=${state?.lateCompleted ?: 0} · overdue_probes=${state?.overdueProbes ?: 0}")
        appendLine("ui_max_completed_lag_ms=${state?.maxCompletedLagMs ?: -1} · ui_pending_age_ms=${state?.pendingAgeMs ?: -1}")
        appendLine("late_completed и overdue_probes могут относиться к одной пробе; не складывать.")
        appendLine("native_heap_bytes=${nativeHeapBytes ?: -1} · process_pss_kib=${pssKiB ?: -1}")
        appendLine("memory_trim_callbacks=$trimCallbacks · last_trim_level=${lastTrimLevel ?: -1} (включает уход UI в фон, не только нехватку памяти)")
        appendLine("operation_timing_dropped=$droppedTimings")
        for (op in operations) {
            // Суффикс только при висящем измерении с меткой: обычные строки
            // отчёта остаются байт в байт прежними.
            val stuckSuffix = if (op.inFlight > 0 && op.oldestInFlightDetail != null) {
                " · stuck_detail=${op.oldestInFlightDetail}"
            } else {
                ""
            }
            appendLine("op=${op.operation.name.lowercase()} · completed=${op.completed} · failed=${op.failed} · cancelled=${op.cancelled} · total_ms=${op.totalMs} · last_ms=${op.lastMs} · max_ms=${op.maxMs} · in_flight=${op.inFlight} · oldest_in_flight_ms=${op.oldestInFlightMs ?: -1} · last_finished_ago_ms=${op.lastFinishedAgoMs ?: -1} · paused=${op.paused} · paused_max_ms=${op.pausedMaxMs}$stuckSuffix")
        }
        appendLine("Время операции включает ожидание IO/очередей; задержка не доказывает причину и не подтверждает доставку.")
        appendLine("paused — измерения, попавшие на заморозку процесса (время шло, CPU нет); в max_ms они не входят, иначе пауза выглядит как зависший обработчик.")
        appendLine("file_pump_wait — время ОЖИДАНИЯ очереди круга насоса файлов, а не работы; в файлы не входит, чтобы не удваивать сумму.")
        // Сумма `файлы` включает ожидание мьютекса: её считает обрамляющий
        // `measure`, а ждал вызов, а не передача. Здесь вычитание, иначе
        // 69 889 411 мс у `сервер7` (2026-11-22) читались как «19 часов
        // передачи». Обе величины — из одного снимка, гонки нет.
        val pump = operations.firstOrNull { it.operation == DiagnosticOperation.FILE_PUMP }
        val pumpWait = operations.firstOrNull { it.operation == DiagnosticOperation.FILE_PUMP_WAIT }
        if (pump != null && pumpWait != null && pumpWait.totalMs > 0L) {
            appendLine(
                "файлы: сумма=${pump.totalMs}мс · ожидание_очереди=${pumpWait.totalMs}мс · " +
                    "работа=${(pump.totalMs - pumpWait.totalMs).coerceAtLeast(0L)}мс",
            )
        }
        // Затык — после всех штатных строк: обычные отчёты его не содержат
        // вовсе (null), а в отчёте с затыком он идёт целым разделом.
        StuckOperationWatch.renderSection(operations, stuckStacks)?.let { append(it) }
        appendLine("[предыдущие завершения]")
        appendLine("os_exit_history=${exitStatus.name.lowercase()}")
        for (exit in exitHistory.take(3)) appendLine("reason=${exit.reason.name.lowercase()} · ago_ms=${exit.agoMs} · importance=${exit.importance}")
        appendLine("Это сведения Android, не полный журнал падений; описания, трассы, PID и имена процессов не копируются.")
    }
}

enum class ExitHistoryStatus { READY, UNAVAILABLE, UNSUPPORTED }

/** Android's public ApplicationExitInfo reason codes, mapped to fixed labels only. */
enum class ProcessExitReason {
    UNKNOWN, EXIT_SELF, SIGNALED, LOW_MEMORY, CRASH, NATIVE_CRASH, ANR,
    INITIALIZATION_FAILURE, PERMISSION_CHANGE, EXCESSIVE_RESOURCE_USAGE,
    USER_REQUESTED, USER_STOPPED, DEPENDENCY_DIED, OTHER, FREEZER,
    PACKAGE_STATE_CHANGE, PACKAGE_UPDATED;

    companion object {
        fun fromAndroidReason(reason: Int): ProcessExitReason = when (reason) {
            0 -> UNKNOWN
            1 -> EXIT_SELF
            2 -> SIGNALED
            3 -> LOW_MEMORY
            4 -> CRASH
            5 -> NATIVE_CRASH
            6 -> ANR
            7 -> INITIALIZATION_FAILURE
            8 -> PERMISSION_CHANGE
            9 -> EXCESSIVE_RESOURCE_USAGE
            10 -> USER_REQUESTED
            11 -> USER_STOPPED
            12 -> DEPENDENCY_DIED
            14 -> FREEZER
            15 -> PACKAGE_STATE_CHANGE
            16 -> PACKAGE_UPDATED
            else -> OTHER // Includes Android's REASON_OTHER=13 and future/OEM codes.
        }
    }
}
data class PreviousProcessExit(val reason: ProcessExitReason, val agoMs: Long, val importance: Int)
