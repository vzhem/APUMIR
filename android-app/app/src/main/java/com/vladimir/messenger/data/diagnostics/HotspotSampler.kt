package com.vladimir.messenger.data.diagnostics

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Чем заняты самые горячие потоки — по замерам, а не по снимку в момент отчёта.
 *
 * Зачем. Отчёт CUBOT KINGKONG 9 (2026-11-24 23:39, 5 ч 13 мин, Wi-Fi, на
 * зарядке): `background_cpu_ms=20 136 431` (109 % одного ядра в фоне ВСЮ
 * сессию), из них 18 471 690 мс — четыре потока `WM.task-1..4`. При этом
 * измеренные задачи WorkManager за сессию — 3 запуска и 23 мс. То есть пул
 * занят чем-то, что не является телом нашей задачи, и по имени потока этого не
 * видно. Один снимок стека в момент отчёта может застать поток уже свободным,
 * поэтому здесь снимок берётся раз в минуту: за сессию набирается несколько
 * десятков замеров, и в отчёт попадает то, что повторялось, а не случайность.
 *
 * Цена: одно перечисление потоков и один снимок стека в минуту (единицы
 * миллисекунд). Ничего не пишется на диск, кроме счётчиков в памяти, и ничего
 * не читается из переписки: в отчёт идут только имена потоков и кадров.
 */
internal object HotspotSampler {

    /** Как часто снимать. Минута — компромисс между точностью и ценой. */
    const val PERIOD_MS = 60_000L

    /** Сколько разных «поток: кадр» держим: больше не читается в отчёте. */
    const val MAX_KEYS = HotspotSummary.MAX_LINES * 8

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var installed = false

    private val counts = LinkedHashMap<String, Int>()
    private var samples = 0

    fun install() {
        if (installed) return
        installed = true
        scope.launch {
            while (isActive) {
                delay(PERIOD_MS)
                runCatching { sample() }
            }
        }
    }

    /**
     * Один замер: найти самый занятый поток процесса и запомнить его верхний
     * кадр. Самый занятый — по НАКОПЛЕННОМУ CPU (см. [ProcessThreadCpu]: он
     * читает по файлу `stat` на каждый поток): поток, который держал ядро всю
     * сессию, остаётся в топе и тогда, когда в этот момент коротко спит.
     */
    private fun sample() {
        // `topThreads` возвращает список по убыванию накопленного CPU.
        val hottest = ProcessThreadCpu.snapshot().firstOrNull() ?: return
        val frame = highestFrameOf(hottest.name)
        if (frame.isEmpty()) return
        // Имя потока важно: без него строка не отвечает на вопрос «где».
        val key = "${hottest.name}: $frame".take(HotspotSummary.MAX_KEY_CHARS)
        synchronized(counts) {
            val next = (counts[key] ?: 0) + 1
            counts.remove(key)
            counts[key] = next
            if (counts.size > MAX_KEYS) {
                // Выбрасываем самый редкий: он и назовёт меньше всего.
                counts.entries.minByOrNull { it.value }?.let { counts.remove(it.key) }
            }
            samples++
        }
    }

    /** Верхний (самый внутренний) кадр именованного потока, без чисел. */
    private fun highestFrameOf(threadName: String): String {
        val stack = try {
            Thread.getAllStackTraces()
        } catch (failure: Exception) {
            android.util.Log.w("HotspotSampler", "stack snapshot unavailable: " + failure.javaClass.simpleName)
            return ""
        }
        val frames = stack.entries.firstOrNull { it.key.name == threadName }?.value ?: return ""
        // Не самый внутренний кадр, а «чей это код»: в отчёте 25.11 03:15
        // верхним кадром оказался `SQLiteConnection.nativeExecuteForCursorWindow`
        // — он говорит «здесь SQL», но не говорит, кто его запустил.
        return HotspotSummary.pickFrame(frames.toList())
    }

    /** Итог для отчёта: повторявшиеся кадры с числом замеров. */
    fun summary(): String {
        val snapshot: Map<String, Int>
        val total: Int
        synchronized(counts) {
            snapshot = LinkedHashMap(counts)
            total = samples
        }
        return HotspotSummary.render(snapshot, total)
    }
}

/**
 * Форматирование итога замера — чистый Kotlin без Android и корутин.
 *
 * Отдельный объект, чтобы правило проверялось JVM-тестом: сам [HotspotSampler]
 * держит корутину и читает `/proc`.
 */
internal object HotspotSummary {

    /** Сколько строк печатать в отчёте. */
    const val MAX_LINES = 2

    /** Длина строки отчёта: две по 160 символов — предел читаемости. */
    const val MAX_LINE_CHARS = 160

    /** Потолок ключа «поток: кадр» — чтобы в счётчике не жили простыни. */
    const val MAX_KEY_CHARS = 120

    /**
     * Классы, которые ничего не объясняют: платформа, JDBC-обёртки и корутины.
     *
     * Отчёт CUBOT KINGKONG 9 (2026-11-25 03:15): верхним кадром горячего потока
     * был `SQLiteConnection.nativeExecuteForCursorWindow`, снимок в момент
     * отчёта — `LinkedBlockingQueue.take`. Оба кадра правдивы и бесполезны:
     * первый говорит «здесь SQL», второй — «поток ждёт». Нужен кадр, который
     * называет ЗАДАЧУ.
     */
    private val SKIP_PREFIXES = listOf(
        "java.", "javax.", "jdk.", "sun.", "dalvik.", "libcore.",
        "android.", "androidx.sqlite", "androidx.room", "com.android.",
        "kotlin.", "kotlinx.", "org.sqlite", "org.jetbrains.",
    )

    /** Кто именно запустил работу: сначала свои и WorkManager, потом остальные. */
    private val PREFERRED_PREFIXES = listOf("com.vladimir.messenger", "androidx.work")

    /**
     * Выбрать из стека кадр, который называет задачу.
     *
     * Порядок: сначала ищем ближайший к ВЕРШИНЕ (то есть к вызывающему) кадр из
     * нашего кода или WorkManager — он называет работу; если такого нет, берём
     * ближайший к вершине кадр вне платформы. Пусто — если стек целиком
     * платформенный: тогда честнее промолчать.
     */
    fun pickFrame(frames: List<StackTraceElement>): String {
        if (frames.isEmpty()) return ""
        val outermostFirst = frames.asReversed()
        for (prefix in PREFERRED_PREFIXES) {
            outermostFirst
                .firstOrNull { it.className.startsWith(prefix) }
                ?.let { return ThreadHotspot.cleanFrame(it) }
        }
        return outermostFirst
            .firstOrNull { frame -> SKIP_PREFIXES.none { frame.className.startsWith(it) } }
            ?.let { ThreadHotspot.cleanFrame(it) }
            ?: ""
    }

    /**
     * Строка отчёта по счётчикам.
     *
     * Пусто — если замеров не было: выдумывать «всё чисто» запрещено.
     */
    fun render(counts: Map<String, Int>, samples: Int): String {
        if (samples <= 0 || counts.isEmpty()) return ""
        return counts.entries
            .sortedByDescending { it.value }
            .take(MAX_LINES)
            .joinToString(" · ") { (key, count) -> "$key ($count из $samples)" }
            .take(MAX_LINE_CHARS * MAX_LINES)
    }
}
