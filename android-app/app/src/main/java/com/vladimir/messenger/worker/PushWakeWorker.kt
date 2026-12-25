package com.vladimir.messenger.worker

import android.content.Context
import android.util.Log
import com.vladimir.messenger.data.push.PushStageTimeline.Stage
import com.vladimir.messenger.data.push.PushStageTimeline.note
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.vladimir.messenger.data.push.PushServiceLocator
import com.vladimir.messenger.data.push.PushWakeEngine
import com.vladimir.messenger.data.push.PushWakeDrainPolicy
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One bounded receive pass triggered by a provider signal, a startup resume or
 * a retry.
 *
 * It does nothing unless the whole feature is enabled in *this build*
 * (`PushServiceLocator.enabled`, i.e. verified Firebase client configuration +
 * explicit test-build flag + approved endpoint host). With the shipped defaults
 * that is false, so the worker returns success immediately without touching a
 * journal, the network or the scheduler.
 *
 * When enabled, a pass may: claim leased hints from the encrypted inbox,
 * re-derive each route from the live pin and registration, run a bounded
 * mailbox window, commit authenticated messages to Room, and ACK only what was
 * durably committed. It never posts a notification and never claims delivery.
 * `RETRY` keeps the lease and lets WorkManager back off; it does not enqueue a
 * second request of its own, so one failing pass can never double the chain.
 */
@HiltWorker
class PushWakeWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        note(Stage.MAILBOX_STARTED)
        if (!PushServiceLocator.enabled(app)) {
            note(Stage.MAILBOX_DISABLED)
            return@withContext Result.success()
        }
        val engine = PushWakeEngine.create(app) ?: run {
            note(Stage.MAILBOX_NOT_READY)
            return@withContext Result.success()
        }
        try {
            when (engine.runWithOutcome()) {
                // Повтор — только лестницей WorkManager'а (`Result.retry()` +
                // backoff 15 с). Раньше здесь стоял ещё и `enqueue(app)`:
                // каждая неудачная попытка ставила НОВЫЙ независимый запрос, и
                // оба конца цепочки снова заканчивались этой же ветвью. Число
                // запусков удваивалось на каждом круге, а держали его четыре
                // потока `WM.task-1..4` — в отчёте `apu-diag/6` (2026-11-24)
                // это ≈85 минут CPU. Сигнал провайдера по-прежнему ставит
                // независимый запрос через `PushWakeWorkManager.enqueue`; здесь
                // самоповтора нет.
                PushWakeEngine.Outcome.RETRY -> { note(Stage.MAILBOX_RETRY); Result.retry() }
                PushWakeEngine.Outcome.UNAVAILABLE -> { note(Stage.MAILBOX_UNAVAILABLE); Result.retry() }
                PushWakeEngine.Outcome.COMPLETED -> {
                    // Not "a message arrived": only "the window finished". The
                    // ordinary local sweep is a no-op unless a committed row is
                    // still marked pending, so no notification is invented here.
                    note(Stage.MAILBOX_COMPLETED)
                    IncomingNotificationRecoveryWorker.enqueue(app)
                    Result.success()
                }
            }
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            // Never log routes, payloads, tokens or exception text.
            note(Stage.MAILBOX_ERROR)
            Log.w(TAG, "wake pass failed")
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "PushWakeWorker"

        /**
         * Имя единственной цепочки запросов пробуждения.
         *
         * Своего `enqueue` здесь больше нет: единственным его вызывающим была
         * ветка повтора ниже, то есть цепочка сама себя порождала. Сигнал
         * провайдера ставит запрос через `PushWakeWorkManager.enqueue` — одна
         * дорога вместо двух. Само имя теперь живёт в [PushWakeDrainPolicy]:
         * по нему WorkManager и находит уже существующую цепочку.
         */
        internal const val WORK_NAME = PushWakeDrainPolicy.UNIQUE_NAME
    }
}
