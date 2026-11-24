package com.vladimir.messenger.data.diagnostics

import android.util.Log

/**
 * Где именно горит самый занятый поток процесса.
 *
 * Зачем. Отчёт CUBOT KINGKONG X от 2026-11-24 21:04 (v11.74.567): четыре потока
 * `WM.task-1..4` вместе ≈83 минуты CPU за 1 ч 24 мин, `background_cpu_percent
 * =120.0`, а разбивка фоновых задач показала 29 мс — то есть это НЕ тела наших
 * задач WorkManager. Имя потока (`WM.task-4`) — это пул, а не работа: сколько ни
 * называй задачу, виновника внутри пула так не увидеть.
 *
 * Здесь берётся ограниченный снимок стека ТОЛЬКО у самых занятых потоков: имя
 * потока и до [MAX_FRAMES] кадров, уже очищенных от чисел (в именах кадров
 * бывают в том числе адреса и хэши). Никаких ссылок на объекты, текста и
 * идентификаторов: снимок стоит 1–2 мс раз в отчёт и служит единственной
 * цели — назвать функцию.
 *
 * Почему не полноценный профайлер: `Debug.startMethodTracing` пишет файл и
 * заметно тормозит процесс, а нам нужен один ответ — «кто», а не отчёт на
 * минуту.
 */
internal object ThreadHotspot {

    private const val TAG = "ThreadHotspot"

    /** Сколько потоков подписывать: первый обычно и есть виновник. */
    const val REPORT_THREADS = 2

    /** Кадров на поток: десяти хватает, чтобы увидеть цикл или вызов ядра. */
    const val MAX_FRAMES = 8

    /** Длина имени кадра в отчёте: длиннее не читается. */
    const val MAX_FRAME_CHARS = 80

    /**
     * Снимок для потоков из [topNames] (имена, уже посчитанные `ProcessThreadCpu`).
     *
     * Возвращает строку вида `WM.task-4: java.util.concurrent.ThreadPoolExecutor.run
     * <- androidx.work.impl...`; пустая строка — стеков не получить (система
     * запрещает), и тогда в отчёт не пишется ничего выдуманного.
     */
    fun describe(topNames: List<String>, top: Int = REPORT_THREADS): String {
        if (topNames.isEmpty()) return ""
        val wanted = topNames.take(top.coerceAtLeast(1)).toSet()
        val stacks = try {
            Thread.getAllStackTraces()
        } catch (failure: Exception) {
            // Снимок — удобство разбора, а не работа: без него отчёт остаётся
            // годным. Но причина обязана быть видна, иначе «пусто» не отличить
            // от «система запретила».
            Log.w(TAG, "stack snapshot unavailable: " + failure.javaClass.simpleName)
            return ""
        }
        val parts = ArrayList<String>(wanted.size)
        for (entry in stacks.entries) {
            val threadName = entry.key.name
            val stack = entry.value
            if (threadName !in wanted || stack.isEmpty()) continue
            val frames = stack.asSequence()
                .map { cleanFrame(it) }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(MAX_FRAMES)
                .joinToString(" <- ")
            if (frames.isNotEmpty()) parts += "$threadName: $frames"
        }
        return parts.joinToString(" · ")
    }

    /**
     * Кадр без чисел и без путей к файлам: `java.lang.Thread.run(Thread.java:1012)`
     * → `java.lang.Thread.run`. Числа и имена файлов — единственное место, где
     * в стеке могло бы оказаться лишнее; класс и метод безвредны.
     */
    fun cleanFrame(frame: StackTraceElement): String {
        val type = frame.className.substringAfterLast('.').ifEmpty { frame.className }
        val method = frame.methodName
        if (type.isEmpty() || method.isEmpty()) return ""
        // Обфусцированные внутренности библиотек (`zzz`, `zza$a`) ничего не
        // называют, поэтому в отчёте им делать нечего: они только вытесняют
        // полезные кадры за предел [MAX_FRAMES].
        if (type.count { it == 'z' } >= 2) return ""
        return "$type.$method".take(MAX_FRAME_CHARS)
    }
}
