package com.vladimir.messenger.service

/** Limits only the periodic safety sweep; user actions and peer events bypass it. */
internal class StoryPeriodicCadence {
    private var lastSweepMs: Long? = null

    fun shouldRun(serverMode: Boolean, nowMs: Long): Boolean {
        // Режим сервера раньше возвращал `true` всегда. Отчёт 2026-12-06 12:59
        // (OnePlus, роль сервера включена): `истории=163716 мс (350 раз, макс
        // 4013 мс)` и `op=story_pump · max_ms=81158` при 5 часах сессии —
        // круг досылки историй не успевал закончиться, как начинался снова,
        // и каждый круг держал `coreWorkWakeLock`. Серверу тоже не нужно
        // чаще раза в минуту: пакет истории живёт в очереди ядра, а не в этом
        // круге, и от частоты обхода его доставка не ускоряется.
        val last = lastSweepMs
        if (last != null && nowMs >= last && nowMs - last < intervalMs(serverMode)) return false
        lastSweepMs = nowMs
        return true
    }

    private fun intervalMs(serverMode: Boolean): Long =
        if (serverMode) SERVER_INTERVAL_MS else CLIENT_INTERVAL_MS

    companion object {
        const val CLIENT_INTERVAL_MS = 5 * 60_000L

        /**
         * Шаг серверного обхода историй, мс. Не «без паузы»: круг поднимает
         * wake-lock и обходит базу, поэтому частый пустой круг — чистая
         * работа ради нуля. Минута оставляет доставку отзывчивой (пакет
         * уходит следующим циклом), но не превращает обход в занятость.
         */
        const val SERVER_INTERVAL_MS = 60_000L
    }
}
