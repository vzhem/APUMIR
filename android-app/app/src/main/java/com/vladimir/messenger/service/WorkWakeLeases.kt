package com.vladimir.messenger.service

/**
 * Serializes lease accounting with the platform wake-lock transitions. Closing
 * the service is terminal: an in-flight coroutine cannot reacquire afterward.
 * All platform callbacks are invoked under the same monitor as the counters.
 *
 * Зачем «удержание» отдельно от «аренды». Ядро отдаёт события потоком: в
 * отчёте `сервер7` (2026-11-21) их было 25 086 за 1 ч 45 мин, и каждое
 * обрабатывалось в собственной аренде замка. Старая политика снимала замок
 * сразу после последнего обработчика и брала его снова на следующее событие:
 * `core_wake_acquisitions=24 646` при 2 546 с суммарного удержания — то есть
 * чаще раза в секунду, с полным циклом acquire/release на каждое. Это не
 * энергия полезной работы, а накладные расходы на вход в сон и выход из него.
 *
 * Теперь замок, взятый под работу, остаётся взят ещё [holdTailMs] после
 * последней аренды (но не дольше платформенного таймаута [maxHoldMs]). Пока
 * окно живо, аренды платформу не трогают вовсе; когда оно истекло, служба
 * снимает замок через [releaseIfIdleExpired]. Поток событий, пришедший пачкой,
 * стоит ОДНОГО acquire вместо сотни — при том же покрытии работы.
 */
internal class WorkWakeLeases(
    private val platformIsHeld: () -> Boolean,
    private val platformAcquire: () -> Unit,
    private val platformRelease: () -> Unit,
    private val recordFailure: (String, Exception) -> Unit,
    /** Сколько держать замок после последней аренды, чтобы не перевзводить его. */
    private val holdTailMs: Long = DEFAULT_HOLD_TAIL_MS,
    /** Верхняя граница одного удержания: совпадает с таймаутом платформенного замка. */
    private val maxHoldMs: Long = DEFAULT_MAX_HOLD_MS,
    /** Монотонное время в миллисекундах; в тестах подменяется. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val monitor = Any()
    private var holders = 0
    private var stopped = false
    /** До этого момента замок удерживаем мы (0 — мы его не держим). */
    private var holdUntilMs = 0L
    /** Когда платформа снимет замок сама (таймаут `acquire`). */
    private var platformDeadlineMs = 0L

    fun acquire(): AutoCloseable = synchronized(monitor) {
        if (stopped) return@synchronized InactiveLease
        val now = clock()
        // Замок берётся только тогда, когда мы его действительно не держим:
        // истекло наше окно или платформа сняла его по таймауту. Пока окно
        // живо, пачка событий проходит без единого обращения к платформе.
        if (!platformIsHeld() || holdUntilMs == 0L) {
            try {
                platformAcquire()
            } catch (error: Exception) {
                recordFailure("acquire", error)
                holdUntilMs = 0L
                if (holders == 0) releasePlatform()
                return@synchronized InactiveLease
            }
            // Платформа отпустит замок сама через maxHoldMs, но нам он нужен
            // только на короткий хвост вокруг работы: держать CPU пять минут
            // после одного события — это и есть перерасход из отчётов.
            platformDeadlineMs = now + maxHoldMs
            holdUntilMs = (now + holdTailMs).coerceAtMost(platformDeadlineMs)
        } else {
            // Работа идёт: продлеваем окно, но не за платформенный потолок.
            holdUntilMs = (now + holdTailMs).coerceAtMost(platformDeadlineMs)
        }
        holders++
        Lease()
    }

    fun releaseAll() = synchronized(monitor) {
        if (stopped) return@synchronized
        stopped = true
        holders = 0
        holdUntilMs = 0L
        platformDeadlineMs = 0L
        releasePlatform()
    }

    /**
     * Снять замок, если работы нет и окно удержания истекло.
     *
     * Зовётся службой по таймеру: без этого замок жил бы до платформенного
     * таймаута (5 минут) даже когда событий нет вовсе.
     */
    fun releaseIfIdleExpired() = synchronized(monitor) {
        if (stopped || holders > 0) return@synchronized
        if (holdUntilMs == 0L || clock() < holdUntilMs) return@synchronized
        holdUntilMs = 0L
        platformDeadlineMs = 0L
        if (platformIsHeld()) releasePlatform()
    }

    /** Сколько аренд сейчас: нужно таймеру и тестам. */
    fun activeLeases(): Int = synchronized(monitor) { holders }

    private fun releasePlatform() {
        try {
            platformRelease()
        } catch (error: Exception) {
            recordFailure("release", error)
        }
    }

    private inner class Lease : AutoCloseable {
        private var closed = false

        override fun close() = synchronized(monitor) {
            if (closed) return@synchronized
            closed = true
            // releaseAll already accounted for every lease. In particular, a
            // late close must never affect work started by a replacement service.
            if (stopped) return@synchronized
            check(holders > 0) { "wake lease accounting underflow" }
            holders--
            // Замок здесь НЕ снимается: его держит окно [holdUntilMs], иначе
            // следующее событие снова взводило бы платформу (см. класс).
            // Когда окно истечёт, замок снимет [releaseIfIdleExpired].
            if (holders == 0 && holdUntilMs == 0L) releasePlatform()
        }
    }

    private object InactiveLease : AutoCloseable { override fun close() = Unit }

    companion object {
        /** Хвост удержания после последней аренды: пачка событий — один acquire. */
        const val DEFAULT_HOLD_TAIL_MS = 20_000L

        /** Потолок одного удержания: тот же таймаут, что у платформенного замка. */
        const val DEFAULT_MAX_HOLD_MS = 5 * 60 * 1000L
    }
}
