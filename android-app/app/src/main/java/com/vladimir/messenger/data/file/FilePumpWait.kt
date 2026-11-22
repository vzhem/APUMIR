package com.vladimir.messenger.data.file

import com.vladimir.messenger.data.diagnostics.DiagnosticOperation
import com.vladimir.messenger.data.diagnostics.RuntimeDiagnostics

/**
 * Ожидание очереди круга насоса файлов — отдельно от работы.
 *
 * Зачем отдельный файл. `FileTransferRouter.kt` уже на потолке god-файла
 * (`check-god-files.py`), а `[файлы]` в отчёте считается как
 * `measure { pumpOutgoing() }`: вызовов насоса много (служба, экран чата, рой
 * групп), и каждый ждал общий мьютекс. Ожидание попадало в то же измерение,
 * что и передача, поэтому сумма росла от ЧАСТОТЫ вызовов, а не от объёма.
 * У `сервер7` (2026-11-22) это дало `файлы` 69 889 411 мс при передачах,
 * которые на самом деле стояли.
 *
 * Здесь только измерение: короткое ожидание (меньше NOTICE_MS) не пишется
 * вовсе, чтобы отчёт не зашумился строкой на каждый вызов.
 */
internal object FilePumpWait {
    /**
     * Дождаться [block] (это `Mutex.lock()`, а он suspend) и записать время
     * ожидания. Именно suspend-параметр, а не inline-лямбда: так вызывающий
     * ждёт здесь же, порядок блокировок не меняется, и компилятор не ругается
     * на suspend-вызов внутри лямбды.
     */
    suspend fun around(block: suspend () -> Unit) {
        val startedAt = System.currentTimeMillis()
        block()
        record(System.currentTimeMillis() - startedAt)
    }

    /** Короче этого — обычная мгновенная блокировка, событием не считается. */
    const val NOTICE_MS = 100L

    /** Записать ожидание, если оно того заслуживает. Не бросает. */
    fun record(waitedMs: Long) {
        if (waitedMs < NOTICE_MS) return
        RuntimeDiagnostics.noteWait(DiagnosticOperation.FILE_PUMP_WAIT, waitedMs)
    }
}
