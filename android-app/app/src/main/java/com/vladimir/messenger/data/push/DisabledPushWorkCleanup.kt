package com.vladimir.messenger.data.push

import android.content.Context
import android.util.Log
import androidx.work.WorkManager
import com.vladimir.messenger.worker.PushWakeWorker
import java.util.concurrent.Executor

/** Cancel legacy drain jobs left by the former self-enqueue bug, but only when
 * this build cannot receive push. WorkManager adds the worker class name as a
 * tag even to old requests without our explicit tag. The durable inbox is not
 * touched, so enabling push in a future build can resume its pending signals.
 */
internal object DisabledPushWorkCleanup {
    fun onStartup(context: Context) {
        if (PushServiceLocator.enabled(context.applicationContext)) return
        try {
            cancel(WorkManager.getInstance(context.applicationContext))
        } catch (error: Exception) {
            Log.w("DisabledPushCleanup", "could not request legacy work cancellation")
        }
    }

    internal fun cancel(manager: WorkManager) {
        val result = manager.cancelAllWorkByTag(PushWakeWorker::class.java.name).result
        result.addListener({
            try {
                result.get()
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                Log.w("DisabledPushCleanup", "legacy work cancellation interrupted")
            } catch (error: Exception) {
                Log.w("DisabledPushCleanup", "legacy work cancellation failed")
            }
        }, Executor { it.run() })
    }
}
