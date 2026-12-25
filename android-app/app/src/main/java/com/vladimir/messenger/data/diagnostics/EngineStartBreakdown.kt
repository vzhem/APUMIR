package com.vladimir.messenger.data.diagnostics

/**
 * Раскладка запуска ядра по шагам, вынутая из журнала процесса.
 *
 * Зачем. Владелец с октября видит в отчёте `starting_engine:9514`, потом
 * `9502`, потом `5556`, `6102` — от пяти до десяти секунд на запуск движка, — и
 * понять, куда они уходят, было нельзя: под `Engine::start()` живут и
 * восстановление склада (в отчёте 2026-12-25 10:49 это `restored 7651/8068`
 * записей, из них `чужих 7591`), и запуск сети.
 *
 * Ядро с v11.74.626 печатает строку
 * `ENGINE START BREAKDOWN: restore=…ms save_user=…ms network=…ms runtime=…ms total=…ms`,
 * но до владельца она не доходила дважды подряд. Сначала её отбрасывал отбор
 * строк для раздела `[лог процесса]`. Потом слово добавили в этот отбор — но
 * владелец присылает отчёт БЕЗ раздела `[лог процесса]` вовсе, и строки там
 * просто нет. Поэтому число читается здесь из ПОЛНОЙ выборки журнала (её
 * отбор не касается) и печатается прямо в разделе `[запуск службы]`, который
 * владелец присылает всегда.
 */
internal data class EngineStartBreakdown(
    val restoreMs: Long,
    val saveUserMs: Long,
    val networkMs: Long,
    val runtimeMs: Long,
    val totalMs: Long,
) {
    fun render(): String =
        "core_start_breakdown=склад:$restoreMs,запись_узла:$saveUserMs,сеть:$networkMs,runtime:$runtimeMs,всего:$totalMs\n" +
            "Раскладка приходит из самого ядра (Engine::start). «склад» — восстановление " +
            "записей пересылки из зашифрованного хранилища, «сеть» — поднятие транспорта.\n"

    companion object {
        private const val MARKER = "ENGINE START BREAKDOWN:"

        /** Последняя такая строка в выборке журнала, либо null, если её не было. */
        fun parse(lines: List<String>): EngineStartBreakdown? {
            val line = lines.lastOrNull { it.contains(MARKER) } ?: return null
            val tail = line.substringAfter(MARKER)
            fun value(name: String): Long? =
                Regex("$name=(\\\\d+)ms").find(tail)?.groupValues?.get(1)?.toLongOrNull()
            return EngineStartBreakdown(
                restoreMs = value("restore") ?: return null,
                saveUserMs = value("save_user") ?: return null,
                networkMs = value("network") ?: return null,
                runtimeMs = value("runtime") ?: return null,
                totalMs = value("total") ?: return null,
            )
        }
    }
}
