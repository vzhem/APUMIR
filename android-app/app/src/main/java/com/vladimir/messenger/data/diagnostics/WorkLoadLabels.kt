package com.vladimir.messenger.data.diagnostics

// =============================================================================
// WORKLOADLABELS.KT — как фоновая задача WorkManager называется в отчёте
// =============================================================================
// Отчёт `apu-diag/6` (2026-11-24, 1 ч 26 мин, CUBOT KINGKONG X) дал
// `background_cpu_ms=5 526 776` при `background_cpu_percent=107.9` и четыре
// потока `WM.task-1..4` по 1.2–1.35 млн мс — вместе ≈85 минут CPU. Но
// `WM.task-N` это ПУЛ потоков WorkManager, а не задача: по такой строке нельзя
// понять, что именно работает, и нельзя выбрать правку. Поэтому измерение
// называется по классу задачи, а метка приводится к простому виду здесь —
// чистым кодом без Android, чтобы правило проверялось JVM-тестом.
//
// Здесь только имена и строка отчёта; само измерение — `MeasuredWorkerFactory`.
// =============================================================================

object WorkLoadLabels {

    /** Суффикс класса, который в отчёте не нужен: `PushWakeWorker` → `pushwake`. */
    private const val WORKER_SUFFIX = "Worker"

    /** Потолок метки: столько же, сколько у остальных меток измерений. */
    private const val MAX_LABEL = 24

    /**
     * Имя задачи для отчёта: простое имя класса без суффикса `Worker`.
     *
     * `com.vladimir.messenger.worker.PushWakeWorker` → `pushwake`,
     * `MaintenanceWorker` → `maintenance`, пустое имя → `worker`.
     * Пустое имя не должно давать пустую метку: измерение без метки не
     * попадает в разбивку по именам, и в отчёте снова было бы только `WM.task`.
     */
    fun shortName(workerClassName: String): String {
        val simple = workerClassName.substringAfterLast('.')
        val stripped = simple.removeSuffix(WORKER_SUFFIX).ifEmpty { simple }
        val clean = stripped.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }
            .take(MAX_LABEL)
        return clean.ifEmpty { "worker" }
    }

    /**
     * Строка отчёта «фоновые задачи по именам»; `null` — измерений ещё не было.
     *
     * Формат тот же, что у разбивки `события_ядра`: имя, сумма, число запусков и
     * самый долгий запуск. Сумма — за всё время процесса и включает ожидание
     * внутри задачи, поэтому рядом стоит тот же дисклеймер, что у `топ фоновых
     * задач` (иначе 1.3 млн мс читаются как «одна задача шла 22 минуты»).
     */
    fun reportLine(details: List<OperationDetailHealth>, limit: Int = 6): String? {
        val rows = details.filter { it.completed > 0 }.sortedByDescending { it.totalMs }.take(limit)
        if (rows.isEmpty()) return null
        return rows.joinToString(", ") { detail ->
            "${detail.detail}=${detail.totalMs}мс (${detail.completed} раз, макс ${detail.maxMs}мс)"
        }
    }
}
