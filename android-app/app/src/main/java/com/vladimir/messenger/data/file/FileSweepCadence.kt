package com.vladimir.messenger.data.file

import android.content.Context

/**
 * Когда в последний раз искали, кому нужен обмен ключами для файлов.
 *
 * Зачем хранить это на диске, а не в памяти.
 *
 * Отчёт владельца 2026-12-25 16:22 (CUBOT KINGKONG X, v11.74.628, сессия 37 с):
 * `файлы=10949 мс (4 раз, макс 5427 мс)` — самая большая оставшаяся цифра. А в
 * журнале фаз того же отчёта — десятки `process_start`: система перезапускает
 * процесс постоянно, и живёт он десятки секунд.
 *
 * `FileTransferRouter.sendHelloHandshakes` начинался с нуля в каждом новом
 * процессе (`lastHelloSweepAt = 0L`), и оговорка в коде это закрепляла:
 * «первый проход после запуска выполняем ВСЕГДА». На бумаге «запуск» — это
 * когда человек открыл приложение. На деле процесс убивают и поднимают заново
 * по многу раз в час, и каждый такой подъём заново перебирал все чаты, все
 * контакты, все группы и всех их участников, а потом рассылал `File HELLO`
 * каждому, у кого ещё нет ключа, — каждый со своей попыткой пути. Отсюда и
 * пять секунд, и `file_route=lan · attempts=2 · failed=2` при работе через
 * мобильную сеть, где локальной сети нет вовсе.
 *
 * Теперь отметка переживает перезапуск. Смысл оговорки сохранён: если с
 * прошлого прохода прошло больше [HELLO_SWEEP_INTERVAL_MS] — например,
 * приложение действительно открыли впервые за долгое время, — проход идёт
 * сразу, как и раньше. А вот подъём процесса через полминуты после прошлого
 * прохода больше не повторяет всю работу заново.
 */
internal object FileSweepCadence {

    private const val PREFS = "apu_file_sweep_cadence"
    private const val KEY_LAST_HELLO_SWEEP_AT = "last_hello_sweep_at"

    /**
     * Пора ли искать, кому нужен обмен ключами.
     *
     * [inProcessAt] — отметка в памяти текущего процесса, [now] и
     * [intervalMs] — текущее время и тот же пятиминутный промежуток, что и был.
     */
    fun helloSweepDue(context: Context, inProcessAt: Long, now: Long, intervalMs: Long): Boolean =
        helloSweepDueFor(lastHelloSweepAtMs(context), inProcessAt, now, intervalMs)

    /**
     * То же правило без обращения к диску — чтобы его можно было проверить
     * обычным JVM-тестом, без телефона.
     */
    fun helloSweepDueFor(storedAtMs: Long, inProcessAtMs: Long, nowMs: Long, intervalMs: Long): Boolean {
        if (inProcessAtMs > 0L && nowMs - inProcessAtMs < intervalMs) return false
        if (storedAtMs <= 0L) return true
        // Часы, ушедшие назад, не должны запрещать проход навсегда.
        if (nowMs < storedAtMs) return true
        return nowMs - storedAtMs >= intervalMs
    }

    /** Запомнить проход так, чтобы он пережил перезапуск процесса. */
    fun noteHelloSweep(context: Context, now: Long) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_LAST_HELLO_SWEEP_AT, now).apply()
        }
    }

    /** Забыть отметку: следующий проход пойдёт сразу, как при первом запуске. */
    fun forget(context: Context) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_LAST_HELLO_SWEEP_AT).apply()
        }
    }

    private fun lastHelloSweepAtMs(context: Context): Long = runCatching {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_HELLO_SWEEP_AT, 0L)
    }.getOrDefault(0L)
}
