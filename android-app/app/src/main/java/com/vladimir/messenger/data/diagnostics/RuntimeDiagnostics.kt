package com.vladimir.messenger.data.diagnostics

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Process-local bounded health metrics. No message/identity data or stack traces. */
object RuntimeDiagnostics {
    /** Проба главного потока в простое: раз в 5 с, а не каждую секунду. */
    private const val UI_PROBE_INTERVAL_MS = 5_000L
    /**
     * Часы для таймингов: монотонное время и время CPU процесса.
     *
     * Второе нужно, чтобы отличить работу от заморозки: у замороженного
     * приложения время идёт, а CPU нет, и без этого `core_events max_ms`
     * показывал 47 минут «в одном событии» (отчёт `сервер21`, 2026-11-22).
     * Недоступный счётчик CPU возвращает 0 — тогда пауза не вычитается и
     * длинное измерение честно остаётся в max_ms.
     */
    val operations = OperationHealthTracker(
        clock = { SystemClock.uptimeMillis() },
        cpuClock = { runCatching { android.os.Process.getElapsedCpuTime() }.getOrDefault(0L) },
    )
    private val ui = UiResponsivenessTracker()
    private val main = Handler(Looper.getMainLooper())
    private val probeToken = Any()
    private val timer = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "apu-ui-health").apply { isDaemon = true }
    }
    private val trimCount = AtomicLong()
    @Volatile private var trimLevel: Int? = null
    private var installed = false

    @Synchronized fun install(app: Application) {
        if (installed) return
        installed = true
        val started = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())
        val power = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val gate = Any()
        val generation = AtomicLong()
        var scheduled: ScheduledFuture<*>? = null
        var lastWarningAt = 0L
        fun stop() {
            val wasStarted = scheduled != null
            scheduled?.cancel(false)
            scheduled = null
            synchronized(gate) {
                generation.incrementAndGet()
                ui.visible(false)
                OperationalDiagnostics.tracker.visible(false)
                if (wasStarted) OperationalDiagnostics.phase(DiagnosticPhase.BACKGROUND)
                main.removeCallbacksAndMessages(probeToken)
            }
        }
        fun update() {
            if (started.isEmpty()) { stop(); return }
            if (scheduled != null) return
            OperationalDiagnostics.tracker.visible(true)
            if (com.vladimir.messenger.service.CoreStatus.engineStarted.value && com.vladimir.messenger.data.RustBridge.isRunningCached()) {
                OperationalDiagnostics.tracker.coreReady()
            }
            OperationalDiagnostics.phase(DiagnosticPhase.FOREGROUND)
            val epoch = generation.incrementAndGet()
            scheduled = timer.scheduleWithFixedDelay({
                runCatching {
                    val interactive = power?.isInteractive == true
                    val now = SystemClock.uptimeMillis()
                    val overdue = synchronized(gate) {
                        if (generation.get() != epoch) return@runCatching
                        ui.visible(interactive)
                        if (!interactive) {
                            main.removeCallbacksAndMessages(probeToken)
                            return@runCatching
                        }
                        val overdue = ui.checkOverdue(now)
                        val id = ui.begin(now)
                        if (id != null && !main.postAtTime({ ui.complete(id, SystemClock.uptimeMillis()) }, probeToken, now)) ui.visible(false)
                        overdue
                    }
                    if (overdue != null && (lastWarningAt == 0L || now - lastWarningAt >= 60_000L)) {
                        lastWarningAt = now
                        TransferDiagnostics.recordWarning("health", "главный поток не ответил на пробу ${overdue}мс; это не подтверждённый ANR")
                    }
                }
            }, 0, UI_PROBE_INTERVAL_MS, TimeUnit.MILLISECONDS)
        }
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                started.add(activity)
                // Единственный признак «в этом процессе был экран». До него ML Kit
                // не поднимаем: иначе его собственный провайдер, установленный
                // позже, роняет процесс на `MlKitContext is already initialized`
                // (см. data/mlkit/MlKitGate.kt) — и вместе с процессом теряется
                // входящий сигнал.
                com.vladimir.messenger.data.mlkit.MlKitGate.noteScreen()
                update()
            }
            override fun onActivityStopped(activity: Activity) { started.remove(activity); update() }
            override fun onActivityDestroyed(activity: Activity) { started.remove(activity); update() }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        })
    }

    fun memoryTrim(level: Int) { trimCount.incrementAndGet(); trimLevel = level }

    /**
     * Записать ожидание, которое НЕ было работой (например, очередь к мьютексу
     * насоса файлов). Отдельная операция в отчёте, а не прибавка к `[файлы]`:
     * иначе сумма растёт от частоты вызовов, а не от объёма передачи — ровно
     * так и появились 69 889 411 мс у `сервер7` (2026-11-22).
     */
    fun noteWait(operation: DiagnosticOperation, ms: Long) {
        if (ms <= 0L) return
        val ticket = operations.begin(operation) ?: return
        operations.finish(ticket, DiagnosticOutcome.OK, durationMs = ms)
    }

    suspend fun <T> measure(
        operation: DiagnosticOperation,
        detail: String? = null,
        block: suspend () -> T,
    ): T {
        val ticket = operations.begin(operation, detail)
        var outcome = DiagnosticOutcome.OK
        try {
            return block()
        } catch (cancelled: CancellationException) {
            outcome = DiagnosticOutcome.CANCELLED
            throw cancelled
        } catch (error: Throwable) {
            outcome = DiagnosticOutcome.FAILED
            throw error
        } finally {
            operations.finish(ticket, outcome)
        }
    }

    fun snapshot(context: Context): RuntimeHealthSnapshot {
        val exits = if (Build.VERSION.SDK_INT >= 30) runCatching {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            manager.getHistoricalProcessExitReasons(context.packageName, 0, 3).map { info ->
                val reason = ProcessExitReason.fromAndroidReason(info.reason)
                PreviousProcessExit(reason, (System.currentTimeMillis() - info.timestamp).coerceAtLeast(0), info.importance)
            }
        }.getOrNull() else null
        val memory = runCatching { Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss }.getOrNull()
        val ops = operations.snapshot()
        // Дамп потоков — только при затыке: в обычном отчёте ему делать нечего,
        // а снятие стоит прохода по всем потокам процесса.
        val stacks = if (ops.any { StuckOperationWatch.isStuck(it.oldestInFlightMs) }) {
            StuckOperationWatch.captureStacks()
        } else {
            emptyList()
        }
        return RuntimeHealthSnapshot(
            ui = ui.snapshot(SystemClock.uptimeMillis()),
            operations = ops,
            droppedTimings = operations.dropped,
            nativeHeapBytes = runCatching { Debug.getNativeHeapAllocatedSize() }.getOrNull(),
            pssKiB = memory,
            trimCallbacks = trimCount.get(),
            lastTrimLevel = trimLevel,
            exitHistory = exits.orEmpty(),
            exitStatus = if (Build.VERSION.SDK_INT < 30) ExitHistoryStatus.UNSUPPORTED
                else if (exits == null) ExitHistoryStatus.UNAVAILABLE else ExitHistoryStatus.READY,
            stuckStacks = stacks,
        )
    }
}
