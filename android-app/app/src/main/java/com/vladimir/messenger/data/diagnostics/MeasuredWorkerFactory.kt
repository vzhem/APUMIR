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
// имени.
//
// Почему обёртка безопасна для самой задачи: обновление прогресса и переход в
// foreground живут в `WorkerParameters` (`setProgressAsync` → `mWorkerParams
// .getProgressUpdater()`, `setForegroundAsync` → `getForegroundUpdater()`), а
// обёртка передаёт внутренней задаче ТОТ ЖЕ объект параметров — прогресс и
// foreground работают как раньше. Остановку WorkManager выполняет, отменяя
// future, который вернула обёртка (это future внутренней задачи), поэтому
// сопрограмма задачи отменяется штатно.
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
        return MeasuredWorker(worker, workerParameters, WorkLoadLabels.shortName(workerClassName))
    }
}

/**
 * Та же задача, плюс одно измерение на запуск.
 *
 * Возвращается `ListenableFuture` ВНУТРЕННЕЙ задачи: WorkManager видит тот же
 * результат и ту же отмену, что и без обёртки.
 */
private class MeasuredWorker(
    private val inner: ListenableWorker,
    params: WorkerParameters,
    private val label: String,
) : ListenableWorker(inner.applicationContext, params) {

    // Один билет на запуск: закрываем его ровно один раз — результатом задачи,
    // её отменой или остановкой WorkManager'ом.
    @Volatile private var ticket: OperationHealthTracker.Ticket? = null
    @Volatile private var finished = false

    override fun startWork(): ListenableFuture<ListenableWorker.Result> {
        val started = RuntimeDiagnostics.operations.begin(DiagnosticOperation.WORKER, label)
        ticket = started
        val future = inner.startWork()
        future.addListener(
            {
                finish(if (future.isCancelled) DiagnosticOutcome.CANCELLED else DiagnosticOutcome.OK)
            },
            DIRECT,
        )
        return future
    }

    override fun onStopped() {
        // Задача остановлена без результата: билет закрывается, иначе он навсегда
        // остался бы «висящим» в отчёте. Саму задачу останавливает отмена её
        // future, которую делает WorkManager.
        finish(DiagnosticOutcome.CANCELLED)
        super.onStopped()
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
