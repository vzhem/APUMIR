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
import com.vladimir.messenger.data.push.PushTokenRegistrar
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The job that turns a provider token into registered mailbox routes.
 *
 * The token itself is never put into WorkManager input data: the worker asks
 * the SDK again, so a stale token in a persisted request cannot be replayed, and
 * the token never appears in a database, a log or a backup. The journal then
 * compares fingerprints. An ordinary unchanged-token pass refreshes only old
 * routes; a reconcile pass (startup, restored network, rejected mailbox access)
 * confirms every route because a fresh local timestamp is not proof that the
 * server still has it.
 *
 * Every outcome except `REGISTERED` / `ALREADY_CURRENT` is treated as a retry;
 * nothing here ever reports a notification or a delivered message.
 */
@HiltWorker
class PushTokenWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        if (!PushServiceLocator.enabled(app)) return@withContext Result.success()
        // Причина отказа должна дожить до отчёта даже если рабочий процесс
        // поднят системой раньше, чем кто-либо установил счётчики.
        com.vladimir.messenger.data.push.PushDiagnostics.install(app)
        val registrar = PushServiceLocator.registrar(app) ?: return@withContext Result.success()
        val reconcile = inputData.getBoolean(KEY_RECONCILE, false)
        try {
            val outcome = runMutex.withLock {
                if (reconcile) registrar.reconcile() else registrar.run()
            }
            com.vladimir.messenger.data.push.PushDiagnostics.noteRegistration(
                when (outcome) {
                    PushTokenRegistrar.Outcome.Disabled ->
                        com.vladimir.messenger.data.diagnostics.PushPhase.DISABLED
                    PushTokenRegistrar.Outcome.NotConfigured ->
                        com.vladimir.messenger.data.diagnostics.PushPhase.NOT_CONFIGURED
                    PushTokenRegistrar.Outcome.NoPlayServices ->
                        com.vladimir.messenger.data.diagnostics.PushPhase.NO_PLAY_SERVICES
                    PushTokenRegistrar.Outcome.Registered,
                    PushTokenRegistrar.Outcome.AlreadyCurrent ->
                        com.vladimir.messenger.data.diagnostics.PushPhase.REGISTERED
                    PushTokenRegistrar.Outcome.Partial ->
                        com.vladimir.messenger.data.diagnostics.PushPhase.PARTIAL
                    PushTokenRegistrar.Outcome.Failed ->
                        com.vladimir.messenger.data.diagnostics.PushPhase.FAILED
                    // Not a failure of the service: there was simply nobody to
                    // register yet. A distinct phase keeps the report honest.
                    PushTokenRegistrar.Outcome.NoTargets ->
                        com.vladimir.messenger.data.diagnostics.PushPhase.NO_TARGETS
                },
            )
            when (outcome) {
                PushTokenRegistrar.Outcome.Disabled,
                PushTokenRegistrar.Outcome.NotConfigured,
                PushTokenRegistrar.Outcome.NoPlayServices,
                // Retrying cannot help: the peer set is empty until a contact
                // exists, and a retry loop would only burn battery.
                PushTokenRegistrar.Outcome.NoTargets -> Result.success()
                PushTokenRegistrar.Outcome.AlreadyCurrent,
                PushTokenRegistrar.Outcome.Registered -> {
                    // A newly registered (or rotated) epoch is useless until the
                    // peers know it; this is a best-effort announcement, not a
                    // delivery claim, so its result does not change ours.
                    com.vladimir.messenger.data.push.PushEpochPublish.noteAllRegistered(app)
                    // The network just worked, so this is the honest moment to ask
                    // /health: the report stops showing a stale startup failure.
                    com.vladimir.messenger.data.push.PushServiceLocator.probeEndpoint(app)
                    // The provider wake may have expired while this phone was
                    // offline (FCM keeps it for a bounded time). Now that the
                    // server has accepted the route again, read the mailbox
                    // instead of waiting for a signal that will never arrive.
                    com.vladimir.messenger.worker.PushWakeRecoveryWorker.enqueueRecoveryPass(app)
                    Result.success()
                }
                PushTokenRegistrar.Outcome.Partial -> {
                    // Announce the batch that succeeded now while backoff retries the rest.
                    com.vladimir.messenger.data.push.PushEpochPublish.noteAllRegistered(app)
                    Result.retry()
                }
                PushTokenRegistrar.Outcome.Failed -> Result.retry()
            }
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            com.vladimir.messenger.data.push.PushDiagnostics.noteError("token registration")
            Log.w(TAG, "token registration failed")
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "PushTokenWorker"
        internal const val UNIQUE_NAME = "apu_push_token_registration_v1"
        internal const val UNIQUE_PEER_NAME = "apu_push_peer_registration_v1"
        internal const val UNIQUE_REFRESH_NAME = "apu_push_registration_refresh_v1"
        internal const val UNIQUE_RECONCILE_NAME = "apu_push_registration_reconcile_v1"
        internal const val KEY_RECONCILE = "reconcile_routes"
        private const val PEER_DEBOUNCE_SECONDS = 3L
        private const val REFRESH_INTERVAL_HOURS = 24L
        private val runMutex = Mutex()

        /**
         * Unique work: repeated provider callbacks must coalesce into one
         * registration attempt instead of racing each other.
         */
        fun enqueue(context: Context) {
            try {
                val request = OneTimeWorkRequest.Builder(PushTokenWorker::class.java)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(UNIQUE_NAME, ExistingWorkPolicy.REPLACE, request)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                Log.w(TAG, "registration request not scheduled")
            }
        }

        /**
         * Periodic keep-alive for server-side routes.
         *
         * The mailbox service expires a registration after 30 days, while the
         * FCM token can remain unchanged for months. A process can also outlive
         * that TTL (the app has a foreground service), so startup and token
         * callbacks alone cannot guarantee a refresh. The worker itself is
         * cheap when every route is fresh: it reads the token and local
         * timestamps, and performs no registration network call.
         */
        fun enqueuePeriodicRefresh(context: Context) {
            try {
                val request = PeriodicWorkRequest.Builder(
                    PushTokenWorker::class.java, REFRESH_INTERVAL_HOURS, TimeUnit.HOURS,
                )
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniquePeriodicWork(UNIQUE_REFRESH_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                Log.w(TAG, "periodic registration refresh not scheduled")
            }
        }

        /**
         * Force a server-side confirmation even when the local route index looks
         * fresh. Used after process start, network recovery and a mailbox 403.
         *
         * `REPLACE` здесь намеренно заменён на `KEEP`. Отчёт 2026-12-06 13:47
         * (HONOR, v11.74.585): `восстановление маршрута=22 раз` и
         * `pushtoken=112618 мс (19 раз)` при шести стартах процесса. Триггеров
         * три (старт, восстановление сети, 403), и каждый шёл с `REPLACE`:
         * новый запрос ОТМЕНЯЛ уже идущий обход. Отмена посреди сетевого
         * `register` не откатывает уже подтверждённые маршруты, а следующий
         * запуск начинал их заново — `op=worker cancelled=11`. `KEEP` этого не
         * делает: идущий обход доводит дело до конца, а новый запрос
         * становится его естественным продолжением. Тот же приём, что уже
         * применён к периодическому обновлению выше.
         */
        fun enqueueReconcile(context: Context) {
            try {
                val request = OneTimeWorkRequest.Builder(PushTokenWorker::class.java)
                    .setInputData(Data.Builder().putBoolean(KEY_RECONCILE, true).build())
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(UNIQUE_RECONCILE_NAME, ExistingWorkPolicy.KEEP, request)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                Log.w(TAG, "registration reconcile not scheduled")
            }
        }

        /**
         * Debounced pass for newly pinned peers (direct, group or channel).
         * Separate unique slot from [enqueue] so a burst of TOFU pins never
         * cancels a provider token rotation, and serialized via [runMutex].
         */
        fun enqueueIncremental(context: Context) {
            try {
                val request = OneTimeWorkRequest.Builder(PushTokenWorker::class.java)
                    .setInitialDelay(PEER_DEBOUNCE_SECONDS, TimeUnit.SECONDS)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(UNIQUE_PEER_NAME, ExistingWorkPolicy.REPLACE, request)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                Log.w(TAG, "incremental registration not scheduled")
            }
        }
    }
}
