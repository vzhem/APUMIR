package com.vladimir.messenger.worker

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.vladimir.messenger.data.push.PushServiceLocator
import com.vladimir.messenger.data.push.PushWakeEngine
import com.vladimir.messenger.data.push.PushWakePeriodicRecovery
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Independent periodic repair, roughly every fifteen minutes.
 *
 * It exists because a provider callback can be lost between Google and the app,
 * or between the local inbox commit and the one-off scheduling. Every tick
 * ensures a durable route-free marker and then runs a bounded pass directly —
 * even if the in-memory gate still believes another worker is scheduled.
 *
 * Like the one-off worker it exits immediately, touching nothing, while the
 * feature is disabled in this build. WorkManager may delay a periodic request;
 * the interval is not a delivery deadline and a tick is not proof that anything
 * arrived.
 */
@HiltWorker
class PushWakeRecoveryWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        val oneOff = inputData.getBoolean(KEY_ONE_OFF_RECOVERY, false)
        // The periodic scan remains a server-mode feature. A one-off recovery
        // pass is allowed for ordinary clients too: after a long offline period
        // the provider wake may have expired and the mailbox may hold the only
        // evidence that something arrived.
        if (!oneOff && !com.vladimir.messenger.data.swarm.ServerMode.isEnabled(app)) {
            return@withContext Result.success()
        }
        if (!PushServiceLocator.enabled(app)) return@withContext Result.success()
        val engine = PushWakeEngine.create(app) ?: return@withContext Result.success()
        try {
            when (engine.runRecovery {
                    if (PushServiceLocator.enabled(app) &&
                        (oneOff || com.vladimir.messenger.data.swarm.ServerMode.isEnabled(app))
                    ) {
                        PushWakePeriodicRecovery.Admission.ALLOW
                    } else {
                        PushWakePeriodicRecovery.Admission.DISABLED
                    }
                }) {
                PushWakePeriodicRecovery.Result.TASK_SUCCESS -> Result.success()
                PushWakePeriodicRecovery.Result.DISABLED -> Result.success()
                // The next periodic tick is the retry; no tight loop.
                PushWakePeriodicRecovery.Result.RETRY -> Result.retry()
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            Log.w(TAG, "recovery pass failed")
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "PushWakeRecovery"
        const val UNIQUE_NAME = "apu_push_wake_periodic_v1"
        const val UNIQUE_ONE_OFF_NAME = "apu_push_wake_recovery_once_v1"
        private const val KEY_ONE_OFF_RECOVERY = "one_off_recovery"
        const val INTERVAL_MINUTES = 15L
        const val ONE_OFF_BACKOFF_MINUTES = 15L

        /**
         * Installs (once) the periodic request. Only reached after the feature
         * gate is open; a released build never enqueues this work.
         */
        fun install(context: Context) {
            try {
                val request = PeriodicWorkRequest.Builder(
                    PushWakeRecoveryWorker::class.java, INTERVAL_MINUTES, TimeUnit.MINUTES,
                )
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                    .addTag(UNIQUE_NAME)
                    .build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Log.w(TAG, "periodic request not scheduled")
            }
        }

        /**
         * One bounded mailbox scan after process start, network restoration or
         * route re-registration. Unlike [install], this also runs in ordinary
         * client mode: a wake that expired during a multi-day offline period
         * must not leave the mailbox unread until the next provider signal.
         */
        fun enqueueRecoveryPass(context: Context) {
            try {
                val request = OneTimeWorkRequest.Builder(PushWakeRecoveryWorker::class.java)
                    .setInputData(Data.Builder().putBoolean(KEY_ONE_OFF_RECOVERY, true).build())
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    // A failed mailbox scan is secondary recovery, not a chat-send
                    // retry. Avoid waking every 30s when the endpoint is unavailable.
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, ONE_OFF_BACKOFF_MINUTES, TimeUnit.MINUTES)
                    .build()
                WorkManager.getInstance(context.applicationContext)
                    // Network/process/token events can cluster. Do not cancel an
                    // in-flight scan and reset its backoff for every new trigger.
                    .enqueueUniqueWork(UNIQUE_ONE_OFF_NAME, ExistingWorkPolicy.KEEP, request)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Log.w(TAG, "one-off recovery request not scheduled")
            }
        }

        /** Client mode handles only actual signals and never runs a periodic mailbox scan. */
        fun cancel(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_NAME)
            }.onFailure { Log.w(TAG, "periodic request cancellation failed") }
        }
    }
}
