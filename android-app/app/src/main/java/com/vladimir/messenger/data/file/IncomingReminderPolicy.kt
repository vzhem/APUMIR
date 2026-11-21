package com.vladimir.messenger.data.file

/**
 * Как часто напоминать отправителю о недособранной входящей передаче.
 *
 * Вынесено из `FileTransferReceiver` по правилу god-файлов (AGENTS.md п. 8).
 *
 * Зачем шаг вообще растёт. Первые полчаса — десять секунд: обрыв прямого
 * канала должен лечиться сразу. Дальше шаг удваивается до [MAX_INTERVAL_MS].
 * Иначе передача, брошенная отправителем (`сервер1`, 2026-11-21:
 * `state.TRANSFERRING=4`, `приёмов начато=4`, `завершено=0`), продолжает слать
 * ACK каждые десять секунд сутки: это кадр в брокер и пробуждение радио без
 * единого шанса на успех.
 */
internal object IncomingReminderPolicy {

    /** Шаг напоминаний в первые [GRACE_MS] жизни передачи. */
    const val INTERVAL_MS = 10_000L

    /** Сколько передача может молчать, прежде чем напоминания начнут редеть. */
    const val GRACE_MS = 30 * 60 * 1000L

    /** Потолок шага: раз в десять минут вместо раза в десять секунд. */
    const val MAX_INTERVAL_MS = 10 * 60 * 1000L

    /** Сколько удвоений допускаем, прежде чем упереться в [MAX_INTERVAL_MS]. */
    private const val MAX_SHIFTS = 8L

    /** Шаг напоминания для передачи возрастом [ageMs] (от последнего изменения строки). */
    fun intervalMs(ageMs: Long): Long {
        val age = ageMs.coerceAtLeast(0L)
        if (age <= GRACE_MS) return INTERVAL_MS
        val steps = ((age - GRACE_MS) / GRACE_MS).coerceAtMost(MAX_SHIFTS)
        return (INTERVAL_MS shl steps.toInt()).coerceAtMost(MAX_INTERVAL_MS)
    }

    /**
     * Пора ли напоминать отправителю: да, если об этой передаче ещё не
     * напоминали или с прошлого раза прошёл её текущий шаг.
     */
    fun due(nowMs: Long, updatedAtMs: Long, lastRemindedAtMs: Long?): Boolean {
        if (lastRemindedAtMs == null) return true
        return nowMs - lastRemindedAtMs >= intervalMs(nowMs - updatedAtMs)
    }
}
