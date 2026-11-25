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
        val serverMode = ServerMode.isEnabled(context)
        val throttled = ForeignTransitGovernor.throttled()
        // Зарядка и Wi-Fi здесь больше не условия: отчёт 2026-11-25 07:25 снят
        // на зарядке 100 % в Wi-Fi, где телефон держал 116 % ядра на чужой
        // работе, а своей переписки не было. Чужое берём только по выключателю
        // «Я сервер» в настройках.
        val allowed = ForeignTransitPolicy.allowed(
            serverMode = serverMode,
            throttled = throttled,
        )
        val previous = lastAllowed
        if (previous != allowed) {
            lastAllowed = allowed
            Log.i(TAG, "foreign transit: allowed=$allowed server=$serverMode throttled=$throttled")
            com.vladimir.messenger.data.diagnostics.TransferDiagnostics.record(
                "транзит",
                when {
                    allowed -> "чужие сообщения берём: включён режим «Я сервер»"
                    throttled -> "чужие сообщения не берём: самоконтроль нагрузки уступил"
                    else -> "чужие сообщения не берём: роль сервера выключена"
                },
            )
        }
        return allowed
    }
}
