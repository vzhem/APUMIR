package com.vladimir.messenger.data.swarm

import android.content.Context
import android.util.Log

/**
 * Снимает обстановку с телефона и говорит, брать ли чужие сообщения.
 *
 * Отдельный маленький объект, чтобы сервис и мост не обрастали логикой: мост
 * лишь спрашивает решение и передаёт его ядру.
 */
object ForeignTransitSettings {
    private const val TAG = "ForeignTransit"

    /** Что решили в прошлый раз: журнал пишется на переходе, а не на каждом опросе. */
    @Volatile
    private var lastAllowed: Boolean? = null

    /**
     * Решение прямо сейчас (без обращения к ядру).
     *
     * Переход «взяли зарядку и Wi-Fi» / «ушли на мобильную» пишется в журнал
     * отчёта: иначе в следующем снимке не видно, что посредничество
     * выключалось, и разбор снова начнётся с догадки.
     */
    fun allowedNow(context: Context): Boolean {
        val allowed = ForeignTransitPolicy.allowed(
            charging = SwarmSettings.isCharging(context),
            metered = SwarmSettings.isMetered(context),
        )
        val previous = lastAllowed
        if (previous != allowed) {
            lastAllowed = allowed
            Log.i(TAG, "foreign transit: allowed=$allowed")
            com.vladimir.messenger.data.diagnostics.TransferDiagnostics.record(
                "транзит",
                if (allowed) {
                    "чужие сообщения снова берём: телефон на зарядке и в Wi-Fi"
                } else {
                    "чужие сообщения не берём: нужен заряд и Wi-Fi"
                },
            )
        }
        return allowed
    }
}
