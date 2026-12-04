package com.vladimir.messenger.data.push

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.util.logging.Logger

/**
 * Process-lifetime hook for a network that came back after an offline period.
 *
 * The core service has its own [com.vladimir.messenger.service.NetworkMonitor],
 * but an ordinary push client is not required to keep that service alive. FCM
 * wakes are only retained for a bounded time, so a phone that returns after a
 * few days must also reconcile its route and read the mailbox when connectivity
 * reappears, even if its process survived without the core service.
 *
 * The callback is installed only while the push gate is open. Work is coalesced
 * by [PushRecoveryTriggers], and the workers themselves are network-constrained
 * and idempotent.
 */
internal object PushNetworkRecovery {
    private val LOCK = Any()

    @Volatile
    private var installed = false

    private var callback: ConnectivityManager.NetworkCallback? = null

    fun install(context: Context) {
        val app = context.applicationContext
        if (!PushServiceLocator.enabled(app)) return
        synchronized(LOCK) {
            if (installed) return
            val manager = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val next = object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    ) {
                        PushRecoveryTriggers.onNetworkAvailable(app)
                    }
                }
            }
            try {
                manager.registerDefaultNetworkCallback(next)
                callback = next
                installed = true
            } catch (_: Exception) {
                // The core service's NetworkMonitor may still observe the path;
                // process start and mailbox 403 remain independent triggers.
                Logger.getLogger("PushNetworkRecovery").fine("Network recovery callback not installed")
            }
        }
    }
}