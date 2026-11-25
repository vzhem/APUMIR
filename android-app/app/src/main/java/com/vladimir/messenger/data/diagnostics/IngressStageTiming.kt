package com.vladimir.messenger.data.diagnostics

// =============================================================================
// INGRESSSTAGETIMING.KT — из чего состоят 519 мс одного `message_received`
// =============================================================================
// Отчёт от 2026-11-24 14:59 (v11.74.566, 13 мин 48 с): `message_received` —
// 74 775 мс на 144 кадра, ~519 мс на кадр (в отчёте `apu-diag/6` на час с
// лишним — 778 мс на 2310 кадров). Дороже всех остальных событий ядра вместе.
//
// Общий таймер называет событие, но не говорит, ГДЕ эти полсекунды. Поэтому
// самые подозрительные шаги обработчика меряются отдельными метками в ТОМ ЖЕ
// измерении `CORE_EVENTS`: в разбивке отчёта рядом с `message_received` видны
// `msg_open` (вскрытие конверта), `msg_canseal` (есть ли ключ собеседника) и
// `msg_bind` (запоминание привязки). Остаток считается вычитанием — и по
// следующему отчёту выбирается правка, а не догадка.
//
// Ничего не логируется и не пишется: те же счётчики, что у остальных меток.
// =============================================================================

/**
 * Отметить подшаг обработчика отдельной меткой измерения [DiagnosticOperation.CORE_EVENTS].
 *
 * `inline`, чтобы не заводить лямбду на каждом входящем кадре: обработчик
 * вызывается на каждый пакет сети, и аллокация здесь была бы насмешкой над
 * самим измерением. Метка чистится в `OperationHealthTracker.begin` — как и
 * все прочие, поэтому в отчёт попадают только `[a-z0-9_]`.
 */
inline fun <T> ingressStage(name: String, block: () -> T): T {
    val ticket = RuntimeDiagnostics.operations.begin(DiagnosticOperation.CORE_EVENTS, name)
    var outcome = DiagnosticOutcome.OK
    try {
        return block()
    } catch (error: Throwable) {
        outcome = DiagnosticOutcome.FAILED
        throw error
    } finally {
        RuntimeDiagnostics.operations.finish(ticket, outcome)
    }
}

/**
 * Та же метка для подшага, который приостанавливается.
 *
 * Отчёт CUBOT KINGKONG 9 (2026-11-25 03:15): `msg_group` — 60 204 мс на 255
 * кадров, 236 мс на кадр и 43 % всего времени событий ядра, при одном
 * отправленном сообщении. Что из этого разбор конверта, а что запись в базу,
 * по общему таймеру не видно. Обработчик группового пакета пишет в Room,
 * поэтому обычная [ingressStage] с ним не работает: лямбда должна уметь
 * приостанавливаться.
 *
 * Не `inline`: вызовов немного (единицы в минуту), а инлайновая приостановка
 * внутри `try`/`finally` компилируется хрупко.
 */
suspend fun <T> ingressStageSuspend(name: String, block: suspend () -> T): T {
    val ticket = RuntimeDiagnostics.operations.begin(DiagnosticOperation.CORE_EVENTS, name)
    var outcome = DiagnosticOutcome.OK
    try {
        return block()
    } catch (error: Throwable) {
        outcome = DiagnosticOutcome.FAILED
        throw error
    } finally {
        RuntimeDiagnostics.operations.finish(ticket, outcome)
    }
}
