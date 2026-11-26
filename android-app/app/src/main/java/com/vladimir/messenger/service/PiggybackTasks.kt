package com.vladimir.messenger.service

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Попутные (фоновые) задачи после человеческой отправки — параллельно, каждая
 * в своём бюджете.
 *
 * Зачем: отчёты `v11.74.559` (2026-11-22). `piggyback_flush` показывал 12 045 /
 * 13 836 мс (`сервер1`) и 17 286 мс (`сервер21`) при бюджете
 * `FLUSH_BUDGET_MS = 12 000`, а сразу за ним шли строки
 * `sticker catalog bootstrap failed: Timed out waiting for 12000 ms` и
 * `AddressBook backup failed`. Это была не поломка стикеров и не поломка
 * адресной книги: весь список шёл последовательной цепочкой под ОДНИМ общим
 * таймером, таймер выбирался целиком, а хвост списка получал чужой текст отказа.
 *
 * Здесь: список задач даёт вызывающий (сами вызовы остаются в
 * `CoreServerService`, на который смотрят контрактные проверки CI), а этот
 * класс только разносит их по своим бюджетам и не даёт одному шагу задержать
 * остальные.
 */
internal class PiggybackTasks(
    private val budgetMs: Long = TASK_BUDGET_MS,
    private val conversation: ConversationActivity = ConversationActivity.shared,
    private val defer: () -> Unit = OutgoingPiggybackCoordinator::deferInterruptedFlush,
    /**
     * Замер шага. По умолчанию — счётчики `RuntimeDiagnostics`, но это удобство
     * отчёта, а не условие работы: в JVM-тесте их нет вовсе, и тогда шаг должен
     * исполняться без замера.
     */
    private val measure: suspend (suspend () -> Unit) -> Unit = { block ->
        // В JVM-тесте счётчиков нет вовсе (они поднимают Handler главного
        // потока), и обращение к ним бросает. Это не повод не выполнять шаг:
        // сначала проверяем сам счётчик, потом уже замеряем.
        val counters = runCatching {
            com.vladimir.messenger.data.diagnostics.RuntimeDiagnostics.operations
        }.getOrNull()
        if (counters == null) {
            block()
        } else {
            com.vladimir.messenger.data.diagnostics.RuntimeDiagnostics.measure(
                com.vladimir.messenger.data.diagnostics.DiagnosticOperation.PIGGYBACK_TASK,
            ) { block() }
        }
    },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var running: Job? = null

    /**
     * Запустить набор. Повторный вызов во время работы ничего не делает: окно
     * попутной активности 15 секунд, второй набор там всё равно не успеет и
     * только отнял бы процессор у входящих.
     */
    @Synchronized
    fun launch(tasks: List<Pair<String, suspend () -> Unit>>) {
        if (running?.isActive == true) return
        running = scope.launch {
            val current = currentCoroutineContext().job
            val unregister = conversation.listen {
                defer()
                current.cancel()
            }
            try {
                // Register first, then check: an event between the two cannot
                // start optional work in an active conversation.
                if (conversation.isActive()) {
                    defer()
                    return@launch
                }
                coroutineScope {
                    tasks.map { (name, block) -> launch { runOne(name, block) } }
                        .forEach { job -> job.join() }
                }
            } finally {
                unregister()
            }
        }
    }

    /** Одна задача: свой бюджет, своя строка в журнале, соседей не задевает. */
    private suspend fun runOne(name: String, block: suspend () -> Unit) {
        try {
            val finished = withTimeoutOrNull(budgetMs) {
                measure(block)
                true
            }
            if (finished == null) {
                // Раньше это выглядело как поломка самой задачи: «sticker catalog
                // bootstrap failed: Timed out waiting for 12000 ms» — стикеры тут
                // ни при чём. Теперь сказано прямо: не уложилась в отведённое.
                Log.i(TAG, "Piggyback task $name exceeded ${budgetMs}ms; next window will retry")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            // Одна задача не отменяет соседние: падение здесь ничего не решает
            // ни для доставки, ни для остального списка.
            Log.w(TAG, "Piggyback task $name failed: ${error.javaClass.simpleName}")
        }
    }

    /** Тест/диагностика: набор ещё идёт. */
    fun isRunning(): Boolean = running?.isActive == true

    internal companion object {
        private const val TAG = "PiggybackTasks"

        /**
         * Потолок одной задачи.
         *
         * Было 12 000 мс на ВЕСЬ последовательный список — и ровно этим он и
         * выбирался. Одна задача получает больше, потому что теперь она одна и
         * не ждёт соседей.
         */
        const val TASK_BUDGET_MS: Long = 25_000L
    }
}
