package com.vladimir.messenger.service

/**
 * A client can sleep the persistent core only after a configured push receive
 * path exists. Without it, delivery assurance retains the original always-on
 * transport; server mode and live calls always keep the core active.
 */
internal object ClientBackgroundTransportPolicy {
    fun shouldStopCore(
        serverMode: Boolean,
        appForeground: Boolean,
        callActive: Boolean,
        pushReceiveAvailable: Boolean,
    ): Boolean = pushReceiveAvailable && !serverMode && !appForeground && !callActive
}

/** Build gates alone do not imply a usable route; require both tested push and its endpoint. */
internal object ClientPushReceiveAvailability {
    // Registration and a token do not prove real delivery on this installation.
    // Until end-to-end push is verified, retain the ordinary receive transport.
    private const val VERIFIED_PUSH_REPLACES_TRANSPORT = false

    fun isReady(context: android.content.Context): Boolean {
        if (!VERIFIED_PUSH_REPLACES_TRANSPORT) return false
        if (com.vladimir.messenger.BuildConfig.DEBUG) return false
        val enabled = com.vladimir.messenger.data.push.PushServiceLocator.enabled(context)
        val endpoint = com.vladimir.messenger.data.push.PushServiceLocator.endpoint(context) != null
        val receiving = com.vladimir.messenger.data.push.PushServiceLocator.receiving(context)
        if (!enabled || !endpoint || !receiving) return false
        val snapshot = com.vladimir.messenger.data.push.PushDiagnostics.snapshot(
            context, gateOpen = enabled, receiveEnabled = receiving, endpointConfigured = endpoint,
        )
        return snapshot.tokenRecorded &&
            snapshot.phase == com.vladimir.messenger.data.diagnostics.PushPhase.REGISTERED
    }
}
