package com.vladimir.messenger.data.diagnostics


/**
 * Сторож зависшего обработчика: называет, НА ЧЁМ стоит операция.
 *
 * Отчёт `сервер1` (2026-11-22, v11.74.560): `op=core_events · in_flight=1 ·
 * oldest_in_flight_ms=1162952` при CPU 105% — главная полоса событий стояла
 * 19 минут на одном обработчике (полоса серийная: один встал — встали все),
 * очередь ядра выросла до 1262, а рядом 19 минут стоял круг насоса файлов.
 * Какой именно обработчик и какой замок — из отчёта понять было нельзя:
 * in-flight не нёс ни типа события, ни стека.
 *
 * Теперь висящее измерение несёт метку ([OperationHealth.oldestInFlightDetail]:
 * для событий ядра — тип события, для насоса файлов — место вызова), а если
 * простой старше [STUCK_AFTER_MS], в отчёт ложится ограниченный дамп потоков
 * ([captureStacks]): только потоки с нашими кадрами, старшие кадры первыми.
 * В дампе нет ни текстов, ни имён, ни ключей — только классы/методы/строки,
 * как в уже существующем разделе `[последнее падение]`.
 */
internal object StuckOperationWatch {

    /**
     * Простой дольше этого — уже не «медленный обработчик», а затык.
     *
     * Тот же порог, что у [OperationHealthTracker] для паузы процесса: один
     * обработчик события в этом приложении так долго не живёт (у него есть
     * свои таймауты), поэтому всё, что дольше, — либо пауза, либо дефект.
     */
    const val STUCK_AFTER_MS = 120_000L

    /** Больше потоков в отчёт не кладём: затык один, остальные — шум. */
    const val MAX_THREADS = 8

    /** Кадров на поток: верхушка стека, где и сидит ожидание. */
    const val MAX_FRAMES = 20

    /** Имя потока длиннее этого обрезается: оно служебное, не данные. */
    const val MAX_THREAD_NAME = 64

    /** Метка висящего измерения длиннее этого обрезается. */
    const val MAX_DETAIL = 32

    /** Кадры только наших пакетов: чужие потоки назвать виновника не могут. */
    private val OUR_FRAME_PREFIXES = listOf("com.vladimir.", "uniffi.")

    /**
     * Кадры, которые прямо называют затык: обработчик событий и круг насоса.
     * Потоки с ними идут в дампе первыми — владелец читает сверху вниз.
     */
    private val PRIME_SUSPECT_FRAMES = listOf("handleEvent", "pumpOutgoing")

    /**
     * Привести метку к безопасному виду: только латиница/цифры/подчёркивание.
     *
     * Метрика фиксированной кардинальности (см. [DiagnosticOperation]): сюда
     * нельзя передавать ни путь, ни ID, ни текст пользователя. Типы событий
     * ядра (`message_received`, …) и места вызова насоса (`periodic`, …) этому
     * уже соответствуют; чистка — пояс на будущее, если метку передаст кто-то
     * ещё. Пустое и мусор дают null — как будто метки не было.
     */
    fun coerceDetail(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val clean = raw.lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }
            .take(MAX_DETAIL)
        return clean.ifEmpty { null }
    }

    /** Простой уже тянет на затык (для снимка: дамп снимается только тогда). */
    fun isStuck(ageMs: Long?): Boolean = ageMs != null && ageMs >= STUCK_AFTER_MS

    /**
     * Снять ограниченный дамп потоков. Запрет политики безопасности даёт
     * пустой дамп (сторож, который роняет отчёт, хуже отсутствия дампа);
     * неожиданные ошибки пропускаются наверх — их надо чинить, а не прятать.
     */
    fun captureStacks(): List<StuckThread> {
        val all = try {
            Thread.getAllStackTraces()
        } catch (denied: SecurityException) {
            // Пустой дамп уже говорит, что потоки снять не удалось; файл
            // чистый Kotlin без android.util.Log (его собирает и JVM-харнесс).
            return emptyList()
        }
        return selectThreads(all)
    }

    /**
     * Чистый отбор: только потоки с нашими кадрами, подозреваемые первыми.
     * Отдельно от [captureStacks], чтобы отбор проверялся JVM-тестом без
     * живых потоков.
     */
    fun selectThreads(all: Map<Thread, Array<StackTraceElement>>): List<StuckThread> {
        return all.entries.mapNotNull { (thread, frames) ->
            val ours = frames.filter { frame ->
                OUR_FRAME_PREFIXES.any { prefix -> frame.className.startsWith(prefix) }
            }
            if (ours.isEmpty()) return@mapNotNull null
            val prime = ours.any { frame ->
                PRIME_SUSPECT_FRAMES.any { suspect -> frame.methodName.contains(suspect) }
            }
            // Имя потока — служебное (пулы, служба): длиннее не нужно.
            val name = thread.name.take(MAX_THREAD_NAME)
            // Верхушка стека: глубже — уже не ожидание, а история вызова.
            val top = ours.take(MAX_FRAMES).map { it.toString() }
            prime to StuckThread(name, thread.state.name, top)
        }
            .sortedWith(compareBy({ !it.first }, { it.second.name }))
            .take(MAX_THREADS)
            .map { it.second }
    }

    /**
     * Раздел отчёта о затыке — или null, если стоять нечему.
     *
     * Чистая функция от снимка и уже снятого дампа: сам раздел дамп не
     * снимает, чтобы его не снимали дважды (снимок и отрисовка).
     */
    fun renderSection(operations: List<OperationHealth>, stacks: List<StuckThread>): String? {
        val stuck = operations.filter { isStuck(it.oldestInFlightMs) && it.inFlight > 0 }
        if (stuck.isEmpty()) return null
        return buildString {
            appendLine("[зависший обработчик]")
            for (op in stuck) {
                val ageSec = (op.oldestInFlightMs ?: 0L) / 1000L
                val detail = op.oldestInFlightDetail ?: "без метки"
                appendLine("стоит ${op.operation.name.lowercase()}: $detail, уже ${ageSec} с (порог ${STUCK_AFTER_MS / 1000L} с)")
            }
            appendLine("Ниже — где именно стоят потоки (только наши кадры, верхушка стека):")
            if (stacks.isEmpty()) {
                appendLine("дамп потоков недоступен")
            }
            for (thread in stacks) {
                appendLine("поток ${thread.name} (${thread.state}):")
                for (frame in thread.frames) appendLine("  at $frame")
            }
        }
    }
}

/**
 * Один поток из ограниченного дампа: имя, состояние и верхушка стека.
 *
 * Публичный: его несёт публичный [RuntimeHealthSnapshot]. Инвариантов нет —
 * это просто данные для отрисовки, логика отбора — в [StuckOperationWatch].
 */
data class StuckThread(
    val name: String,
    val state: String,
    val frames: List<String>,
)
