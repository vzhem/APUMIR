package com.vladimir.messenger.data.diagnostics

import android.content.Context
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.Executor

// =============================================================================
// MEASUREDWORKERFACTORY.KT — имя фоновой задачи вместо `WM.task-N`
// =============================================================================
// Отчёт `apu-diag/6` (2026-11-24, 1 ч 26 мин): `background_cpu_ms=5 526 776`
// при `background_cpu_percent=107.9`, и четыре потока `WM.task-1..4` по
// 1.2–1.35 млн мс. `WM.task-N` — это пул потоков WorkManager: по такой строке
// не видно, ЧТО работает, а значит нельзя выбрать правку.
//
// Завод оборачивает задачи в одно место, а не в четырнадцать файлов: каждая
// задача при запуске получает измерение `WORKER` с меткой своего имени
// (`pushwake`, `maintenance`, …), и отчёт показывает сумму и число запусков по
// имени. Ничего не передаётся задаче и не пишется в её журнал.
//
// Ограничение, которое охраняет `scripts/ci/check-worker-progress.py`: обёртка
// НЕ пересылает обновление прогресса изнутри задачи (обновление ставит
// WorkManager на тот объект, который он держит, — то есть на обёртку). Поэтому
// ни одна фоновая задача не должна звать `setProgress`/`setForeground`:
// предупреждённый гейт краснеет раньше, чем прогресс молча потеряется.
// =============================================================================

/** Завод, который называет каждый запуск задачи и ничего не меняет в её работе. */
class MeasuredWorkerFactory(
    private val delegate: WorkerFactory,
) : WorkerFactory() {

    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ListenableWorker? {
        val worker = delegate.createWorker(appContext, workerClassName, workerParameters) ?: return null
        return MeasuredWorker(worker, WorkLoadLabels.shortName(workerClassName))
    }
}

/**
 * Та же задача, плюс одно измерение на запуск.
 *
 * Возвращается `ListenableFuture` ВНУТРЕННЕЙ задачи: WorkManager видит тот же
 * результат, ту же отмену и тот же прогресс-адрес, что и без обёртки.
 */
private class MeasuredWorker(
    private val inner: ListenableWorker,
    private val label: String,
) : ListenableWorker(inner.applicationContext, inner.workerParameters) {

    // Один билет на запуск: завершаем его ровно один раз, чем бы задача ни
    // кончилась (результат, отмена, остановка WorkManager'ом).
    @Volatile private var ticket: OperationHealthTracker.Ticket? = null
    @Volatile private var finished = false

    override fun startWork(): ListenableFuture<Result> {
        val startedTicket = RuntimeDiagnostics.operations.begin(DiagnosticOperation.WORKER, label)
        ticket = startedTicket
        val future = inner.startWork()
        future.addListener(
            {
                finish(if (future.isCancelled) DiagnosticOutcome.CANCELLED else DiagnosticOutcome.OK)
            },
            DIRECT,
        )
        return future
    }

    override fun stop() {
        inner.stop()
    }

    override fun onStopped() {
        // Задача остановлена без результата: билет закрывается, иначе он навсегда
        // остался бы «висящим» в отчёте.
        finish(DiagnosticOutcome.CANCELLED)
        inner.onStopped()
    }

    override fun getForegroundInfoAsync(): ListenableFuture<ForegroundInfo> = inner.getForegroundInfoAsync()

    private fun finish(outcome: DiagnosticOutcome) {
        if (finished) return
        finished = true
        RuntimeDiagnostics.operations.finish(ticket, outcome)
    }

    private companion object {
        private val DIRECT = Executor { command -> command.run() }
    }
}
