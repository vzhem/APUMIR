package com.vladimir.messenger.service

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Multicast-замок Wi-Fi нужен для mDNS-обнаружения соседей в локальной сети,
 * но он не даёт Wi-Fi-радио заснуть. Отчёт `сервер1` (2026-11-21) показал
 * `wifi_multicast_acquisitions=1 · held_ms=5 268 593`: замок взяли один раз и
 * держали 88 минут подряд, пока приложение было на экране. Это ровно та цена,
 * которую владелец видит как «телефон греется и садится».
 *
 * Поиск соседей в LAN — редкое событие: mDNS отвечает за секунды, а новый
 * сосед появляется раз в часы. Поэтому замок теперь работает окнами:
 * [DISCOVERY_WINDOW_MS] поиска раз в [DISCOVERY_PAUSE_MS] тишины. Пока окно
 * открыто, обнаружение идёт как раньше; в паузе уже найденные соседи и брокер
 * продолжают доставку (им multicast не нужен вовсе), а радио может спать.
 *
 * Замок по-прежнему берётся ТОЛЬКО на экране: в фоне искать новых соседей в LAN
 * некому показывать.
 */
class CoreMulticastLock(context: Context) {

    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val lock = wifiManager?.createMulticastLock("P2PMessenger::MdnsLock")?.apply {
        setReferenceCounted(false)
    }
    private var closed = false
    private var pacer: Job? = null
    @Volatile private var onScreen = false

    /** Track visibility immediately instead of waiting for the 30-second pump. */
    fun start(scope: CoroutineScope): Job {
        pacerScope = scope
        return scope.launch {
            DeliveryCadence.foregroundChanges.collect { sync(it) }
        }
    }

    @Synchronized fun sync(visible: Boolean) {
        if (closed) return
        lock ?: return
        onScreen = visible
        if (!visible) {
            pausePacer()
            releaseHeld()
            return
        }
        acquireHeld()
        val scope = pacerScope
        if (scope != null && pacer?.isActive != true) {
            pacer = scope.launch { pace() }
        }
    }

    /**
     * Окна поиска: подержали [DISCOVERY_WINDOW_MS] — отпустили на
     * [DISCOVERY_PAUSE_MS]. Работает, пока экран и служба живы.
     */
    private suspend fun pace() {
        while (kotlinx.coroutines.currentCoroutineContext().isActive && !closed && onScreen) {
            delay(DISCOVERY_WINDOW_MS)
            if (closed || !onScreen) return
            releaseHeld()
            delay(DISCOVERY_PAUSE_MS)
            if (closed || !onScreen) return
            acquireHeld()
        }
    }

    private fun pausePacer() {
        pacer?.cancel()
        pacer = null
    }

    private fun acquireHeld() {
        val l = lock ?: return
        runCatching {
            if (!l.isHeld) {
                l.acquire()
                com.vladimir.messenger.data.diagnostics.OperationalDiagnostics
                    // Верхняя оценка удержания — само окно: замок отпустит
                    // [pace] через [DISCOVERY_WINDOW_MS], и учёт не должен
                    // показывать в отчёте часы multicast на 60-секундное окно.
                    .multicast.acquire(android.os.SystemClock.elapsedRealtime(), DISCOVERY_WINDOW_MS)
                Log.i(TAG, "MulticastLock acquired (foreground discovery window)")
            }
        }.onFailure { Log.w(TAG, "multicast lock acquire failed: ${it.message}") }
    }

    private fun releaseHeld() {
        val l = lock ?: return
        runCatching {
            if (l.isHeld) {
                l.release()
                com.vladimir.messenger.data.diagnostics.OperationalDiagnostics
                    .multicast.release(android.os.SystemClock.elapsedRealtime())
                Log.i(TAG, "MulticastLock released (discovery pause)")
            }
        }.onFailure { Log.w(TAG, "multicast lock release failed: ${it.message}") }
    }

    /** Где живёт таймер окон; задаётся службой при [start]. */
    @Volatile
    private var pacerScope: CoroutineScope? = null

    @Synchronized fun release() {
        // Cancellation is asynchronous: an already-dispatched collector must
        // not reacquire the lock after the service has been destroyed.
        closed = true
        pausePacer()
        releaseHeld()
    }

    companion object {
        private const val TAG = "CoreMulticastLock"

        /** Сколько держим multicast для поиска новых соседей за один заход. */
        const val DISCOVERY_WINDOW_MS = 60_000L

        /** Сколько отдыхаем между окнами поиска: радио может спать. */
        const val DISCOVERY_PAUSE_MS = 4 * 60_000L
    }
}
