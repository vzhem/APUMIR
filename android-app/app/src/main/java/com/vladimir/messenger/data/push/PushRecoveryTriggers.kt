package com.vladimir.messenger.data.push

import android.content.Context
import com.vladimir.messenger.worker.PushTokenWorker
import com.vladimir.messenger.worker.PushWakeRecoveryWorker

/**
 * Best-effort recovery triggers for a push route that the server may have
 * forgotten while this phone was away.
 *
 * The local registration index is only a hint. The server expires a route 30
 * days after the last accepted `register`, FCM keeps a wake for a limited time,
 * and a mailbox can hold ciphertext that no signal will ever announce after a
 * long offline period. A non-empty local index and an unchanged FCM token are
 * therefore not proof that the route or the pending mail is reachable.
 *
 * Three events reconcile that state: process start, a restored network and a
 * mailbox access rejection. Network flaps are throttled, while an explicit
 * server rejection bypasses the registration throttle: a 403 is evidence, not
 * a guess.
 */
internal object PushRecoveryTriggers {
    private const val PREFS = "apu_push_recovery_v1"
    private const val KEY_LAST_RECONCILE = "last_reconcile_at"
    private const val KEY_LAST_SCAN = "last_scan_at"
    private const val KEY_LAST_REJECT_RECONCILE = "last_reject_reconcile_at"

    /** Enough for a returning phone to heal, without a registration on every network flap. */
    internal const val RECONCILE_INTERVAL_MS = 6L * 60 * 60 * 1000

    /** A full mailbox pass is bounded, but not free; coalesce transport changes. */
    internal const val SCAN_INTERVAL_MS = 15L * 60 * 1000

    /**
     * A 403 is direct evidence, so it bypasses [RECONCILE_INTERVAL_MS]. It is
     * still throttled separately: an unrecoverable 403 (a bad clock or a
     * rejected signature) must not turn into a register/scan tight loop.
     */
    internal const val REJECT_RECONCILE_INTERVAL_MS = 5L * 60 * 1000

    /** Process start: reconcile and look for mail the provider may not announce — but not more often than the shared windows. */
    fun onProcessStart(context: Context) {
        val app = context.applicationContext
        if (!PushServiceLocator.enabled(app)) return
        val now = System.currentTimeMillis()
        val store = prefs(app)
        // Владелец 2026-12-22: «восстановление маршрута=222 раз», почти всё —
        // «запуск приложения». Каждый старт подтверждал ВСЕ маршруты по сети
        // (22 штуки) и ставил полный почтовый проход, хотя сервер держит строку
        // 30 дней. Теперь старт пользуется теми же окнами, что и восстановление
        // сети: 6 часов на сверку маршрутов, 15 минут на скан ящика. Долгий
        // отъезд окна переживает (отсчёт в prefs), а 403 всё равно чинит связь
        // немедленно — см. [onMailboxAccessRejected].
        val reconcileDue = due(store.getLong(KEY_LAST_RECONCILE, 0L), now, RECONCILE_INTERVAL_MS)
        val scanDue = due(store.getLong(KEY_LAST_SCAN, 0L), now, SCAN_INTERVAL_MS)
        if (!reconcileDue && !scanDue) return
        val editor = store.edit()
        if (reconcileDue) editor.putLong(KEY_LAST_RECONCILE, now)
        if (scanDue) editor.putLong(KEY_LAST_SCAN, now)
        editor.apply()
        if (reconcileDue) {
            PushDiagnostics.noteRecoveryTrigger(TRIGGER_START)
            PushTokenWorker.enqueueReconcile(app)
        }
        if (scanDue) {
            PushWakeRecoveryWorker.enqueueRecoveryPass(app)
        }
    }

    /** A default network came back: retry registration and mailbox if the throttle allows it. */
    fun onNetworkAvailable(context: Context) {
        val app = context.applicationContext
        if (!PushServiceLocator.enabled(app)) return
        val now = System.currentTimeMillis()
        val store = prefs(app)
        if (due(store.getLong(KEY_LAST_RECONCILE, 0L), now, RECONCILE_INTERVAL_MS)) {
            store.edit().putLong(KEY_LAST_RECONCILE, now).apply()
            PushDiagnostics.noteRecoveryTrigger(TRIGGER_NETWORK)
            PushTokenWorker.enqueueReconcile(app)
        }
        if (due(store.getLong(KEY_LAST_SCAN, 0L), now, SCAN_INTERVAL_MS)) {
            store.edit().putLong(KEY_LAST_SCAN, now).apply()
            PushWakeRecoveryWorker.enqueueRecoveryPass(app)
        }
    }

    /**
     * The mailbox rejected our signature because the server has no ACTIVE
     * registration for this route. This is direct evidence that the local
     * index is stale, so do not wait for the periodic refresh.
     */
    fun onMailboxAccessRejected(context: Context) {
        val app = context.applicationContext
        if (!PushServiceLocator.enabled(app)) return
        val now = System.currentTimeMillis()
        val store = prefs(app)
        if (!due(store.getLong(KEY_LAST_REJECT_RECONCILE, 0L), now, REJECT_RECONCILE_INTERVAL_MS)) return
        store.edit()
            .putLong(KEY_LAST_REJECT_RECONCILE, now)
            .putLong(KEY_LAST_RECONCILE, now)
            .apply()
        PushDiagnostics.noteRecoveryTrigger(TRIGGER_MAILBOX_REJECTED)
        PushTokenWorker.enqueueReconcile(app)
    }

    /**
     * Fixed trigger names for the report. They answer "why did recovery run",
     * which is the difference between a healed route and a report that only
     * says `registered` while the server forgot the route a month ago.
     */
    private const val TRIGGER_START = "start"
    private const val TRIGGER_NETWORK = "network"
    private const val TRIGGER_MAILBOX_REJECTED = "mailbox_403"

    /** True for a first run, a clock rollback, or an elapsed interval. */
    internal fun due(lastAtMs: Long, nowMs: Long, intervalMs: Long): Boolean =
        lastAtMs <= 0L || nowMs < lastAtMs || nowMs - lastAtMs >= intervalMs

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
