package com.vladimir.messenger.worker

import androidx.hilt.work.HiltWorker
import com.vladimir.messenger.data.backup.ProfileSyncWorker
import com.vladimir.messenger.data.support.SupportReminderWorker
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * MeasuredWorkerFactory wraps the Hilt factory. A Worker without @HiltWorker
 * falls through to WorkManager's reflection fallback and bypasses per-worker
 * CPU/wall-time attribution, so keep every production Worker on the measured
 * factory path. Add new Worker classes to this list and annotate them too.
 */
class WorkerDiagnosticsCoverageTest {
    @Test
    fun `every production worker is created through the measured Hilt factory`() {
        val workers = listOf(
            AutoBackupWorker::class.java,
            DeferredRevealWorker::class.java,
            GroupInfoResyncWorker::class.java,
            IncomingNotificationRecoveryWorker::class.java,
            MaintenanceWorker::class.java,
            OfficialUpdateMonitorWorker::class.java,
            ProxyCollectorWorker::class.java,
            ProfileSyncWorker::class.java,
            PushTokenWorker::class.java,
            PushWakeRecoveryWorker::class.java,
            PushWakeWorker::class.java,
            RelayWakeWorker::class.java,
            ScheduledSendWorker::class.java,
            ServiceWatchdogWorker::class.java,
            SupportReminderWorker::class.java,
            UpdateCheckWorker::class.java,
        )

        workers.forEach { worker ->
            assertNotNull(
                "${worker.simpleName} must be measured by HiltWorkerFactory",
                worker.getAnnotation(HiltWorker::class.java),
            )
        }
    }
}
