package com.vladimir.messenger.service

import android.content.Context
import android.util.Log
import com.vladimir.messenger.data.call.CallManager
import com.vladimir.messenger.data.call.CallStateMachine
import com.vladimir.messenger.data.swarm.ServerMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Stops a client's core after a grace period only when configured push can replace it. */
internal object ClientBackgroundTransportMonitor {
    private const val TAG = "ClientBackgroundMonitor"
    private const val BACKGROUND_GRACE_MS = 30_000L

    fun start(
        scope: CoroutineScope,
        callManager: CallManager,
        context: Context,
        onIdleInBackground: () -> Unit,
    ) {
        val app = context.applicationContext
        scope.launch {
            var stopJob: Job? = null
            combine(DeliveryCadence.foregroundChanges, ServerMode.enabled, callManager.uiState) {
                    foreground, serverMode, call ->
                ClientBackgroundTransportPolicy.shouldStopCore(
                    serverMode, foreground, call.phase.isActive(), ClientPushReceiveAvailability.isReady(app),
                )
            }.distinctUntilChanged().collect { shouldStop ->
                stopJob?.cancel()
                stopJob = if (shouldStop) launch {
                    delay(BACKGROUND_GRACE_MS)
                    val stillIdle = ClientBackgroundTransportPolicy.shouldStopCore(
                        serverMode = ServerMode.isEnabled(app),
                        appForeground = DeliveryCadence.isForeground(),
                        callActive = callManager.uiState.value.phase.isActive(),
                        pushReceiveAvailable = ClientPushReceiveAvailability.isReady(app),
                    )
                    if (stillIdle) {
                        Log.i(TAG, "ordinary client idle in background; stopping persistent core")
                        onIdleInBackground()
                    }
                } else null
            }
        }
    }

    private fun CallStateMachine.Phase.isActive(): Boolean =
        this != CallStateMachine.Phase.IDLE && this != CallStateMachine.Phase.ENDED
}
