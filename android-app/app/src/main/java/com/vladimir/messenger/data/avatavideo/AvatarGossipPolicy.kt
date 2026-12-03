package com.vladimir.messenger.data.avatavideo

// =============================================================================
// AVATARGOSSIPPOLICY.KT — когда служебный обмен видеоаватара берётся за работу
// =============================================================================
// Владелец, 2026-11-24: «найти, почему телефон нагружен, и сделать так, чтобы
// даже на слабом телефоне приложение работало спокойно».
//
// Отчёт `apu-diag/6` (v11.74.564, 1 ч 23 мин, экран включён, переписки в этой
// сессии не было): `CPU 105.6 %` одного ядра и в разделе «[видеоаватары]»
// «объявления: принято 13083, не ушло сразу 35300». Каждый ВХОДЯЩИЙ служебный
// кадр вызывал полный обход всех контактов: запрос контактов из базы, проверку
// ключа шифрования на контакт, запись настроек на каждую неудачную попытку и
// запрос привязки. Обход не приносит новых данных, если ничего не изменилось, —
// значит, его частота должна быть ограничена, а не привязана к чужому трафику.
//
// Здесь только числа и решения (чистый Kotlin, проверяется JVM-тестом); сам
// обмен остаётся в `AvatarVideoCoordinator` и `PeerVideoAvatarStore`.
// =============================================================================

object AvatarGossipPolicy {
    /** Periodic safety sweep only; explicit changes and incoming events stay immediate. */
    fun periodicRetryMs(serverMode: Boolean, foreground: Boolean): Long =
        if (!serverMode && !foreground) 10L * 60_000L else 5L * 60_000L


    /**
     * Обход контактов ради своего объявления — не чаще раза в 5 минут.
     *
     * Штатный повтор и так идёт лестницей (30 минут на контакт), поэтому более
     * частый обход ничего не ускоряет: он повторяет те же «ещё рано».
     */
    const val SWEEP_MIN_INTERVAL_MS = 5L * 60 * 1000

    /**
     * Запрос привязки (файловый HELLO) без ключа шифрования — не чаще раза в
     * 10 минут на собеседника.
     *
     * Ключ приносит ремонт привязки, а не частота просьб; в отчёте 35300
     * «не ушло сразу» — это в том числе повторные HELLO на каждый кадр.
     */
    const val BINDING_ASK_MIN_INTERVAL_MS = 10L * 60 * 1000

    /**
     * Перезапись записи «чего ждём» при том же ролике — не чаще раза в минуту.
     *
     * Обновлять нужно только `lastSeen`, а он интересен с точностью до минуты;
     * повторные объявления одного и того же sha не требуют записи файла настроек.
     */
    const val META_REWRITE_MIN_INTERVAL_MS = 60L * 1000

    /** Счётчики отчёта сбрасываются в настройки пачкой, не чаще раза в 30 секунд. */
    const val COUNTER_FLUSH_MS = 30L * 1000

    /**
     * Пора ли снова обойти контакты ради своего объявления.
     *
     * `lastSweepAtMs <= 0` — обхода ещё не было (холодный старт).
     * `nowMs < lastSweepAtMs` — часы перевели назад: считаем, что пора, иначе
     * обход не случится до перевода часов обратно.
     */
    fun sweepDue(nowMs: Long, lastSweepAtMs: Long): Boolean =
        intervalPassed(nowMs, lastSweepAtMs, SWEEP_MIN_INTERVAL_MS)

    /** Пора ли снова просить привязку у этого собеседника. */
    fun bindingAskDue(nowMs: Long, lastAskedAtMs: Long): Boolean =
        intervalPassed(nowMs, lastAskedAtMs, BINDING_ASK_MIN_INTERVAL_MS)

    /**
     * Нужно ли переписать запись объявления: ролик сменился — да; тот же
     * ролик — только если `lastSeen` устарел на [META_REWRITE_MIN_INTERVAL_MS].
     */
    fun metaRewriteNeeded(nowMs: Long, sameVideo: Boolean, lastSeenMs: Long): Boolean =
        !sameVideo || intervalPassed(nowMs, lastSeenMs, META_REWRITE_MIN_INTERVAL_MS)

    /** Пора ли сбросить накопленные счётчики отчёта в настройки. */
    fun counterFlushDue(nowMs: Long, lastFlushAtMs: Long): Boolean =
        intervalPassed(nowMs, lastFlushAtMs, COUNTER_FLUSH_MS)

    /**
     * Сколько минут прошло с прошлого отчёта; снимка нет или часы назад — 0.
     *
     * Нужно, чтобы рядом с числами «за всё время» стояло окно, к которому они
     * НЕ относятся: в отчёте `apu-diag/6` (2026-11-24) владелец прочитал
     * накопленные 49 356 «не ушло сразу» как 49 356 новых повторов за 13
     * минут, тогда как за эти 13 минут прибавилось два.
     */
    fun reportWindowMinutes(nowMs: Long, previousAtMs: Long): Long =
        if (previousAtMs <= 0L || nowMs < previousAtMs) 0L else (nowMs - previousAtMs) / 60_000L

    /**
     * Прирост счётчика с прошлого отчёта.
     *
     * Отрицательный прирост не показываем: настройки могли сбросить, и «−2000»
     * читалось бы как поломка обмена, которой не было.
     */
    fun deltaSince(current: Long, previous: Long): Long = (current - previous).coerceAtLeast(0L)

    private fun intervalPassed(nowMs: Long, atMs: Long, intervalMs: Long): Boolean =
        atMs <= 0L || nowMs < atMs || nowMs - atMs >= intervalMs
}
