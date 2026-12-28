package com.vladimir.messenger.data.diagnostics

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AtomicFile
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Сторож главного потока: раз в секунду постит пинг на главный лопер и меряет,
 * как долго пинг ждал обработки. Задержка дольше порога — главный поток завис:
 * пишем на диск время, длительность и верх стека главного потока на момент
 * обнаружения (поток сторожа при этом жив, стек главного ещё показывает блокер).
 *
 * Зачем (диаг 2026-12-28, @server7): нажатие видеозвонка повесило интерфейс,
 * дальше — ANR и перезагрузка телефона; следов не осталось, потому что
 * [CrashTrace] ловит только падения с исключением, а зависание исключением не
 * является. Этот файл переживает и перезагрузку: следующее зависание придёт
 * со стеком, по которому видно, кто держал главный поток.
 *
 * Приватность: только метки времени, длительности и имена классов/методов —
 * ни текста, ни идентификаторов.
 */
object MainStallWatchdog {

    private const val PING_EVERY_MS = 1_000L
    private const val STALL_THRESHOLD_MS = 2_500L
    private const val FILE_NAME = "main-stalls-v1.txt"
    private const val MAX_LINES = 20

    @Volatile private var installed = false
    @Volatile private var atomicFile: AtomicFile? = null
    @Volatile private var cachedReport: String = NO_STALLS_LINE

    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "apu-stall-watch").apply { isDaemon = true }
    }

    fun install(context: Context) {
        if (installed) return
        installed = true
        val file = AtomicFile(File(context.noBackupFilesDir, FILE_NAME))
        atomicFile = file
        runCatching {
            file.baseFile.takeIf { it.exists() }?.let { source ->
                val text = source.inputStream().use { readBoundedDiagnosticText(it, 32_768) }
                cachedReport = summarizeStalls(text, System.currentTimeMillis())
            }
        }
        val handler = Handler(Looper.getMainLooper())
        // Цикл живёт на СОБСТВЕННОМ потоке: писатель занят только записями на
        // диск, иначе поставленная из цикла запись встанет в очередь за ним.
        Thread({ loop(handler) }, "apu-stall-watch").apply { isDaemon = true }.start()
    }

    /** Одна строка для отчёта «Логи» (кэш в памяти, без чтения диска). */
    fun reportLine(): String = cachedReport

    private fun loop(handler: Handler) {
        while (!Thread.currentThread().isInterrupted) {
            val postedAt = SystemClock.elapsedRealtime()
            val ranAt = AtomicLong(-1L)
            val done = CountDownLatch(1)
            handler.post {
                ranAt.set(SystemClock.elapsedRealtime())
                done.countDown()
            }
            // Ждём не дольше порога+пинга: если главный поток мёртв, мы всё
            // равно пишем запись (длительность — нижняя оценка, стек — живой).
            val executed = done.await(PING_EVERY_MS + STALL_THRESHOLD_MS, TimeUnit.MILLISECONDS)
            val delay = if (executed && ranAt.get() >= 0L) {
                ranAt.get() - postedAt
            } else {
                PING_EVERY_MS + STALL_THRESHOLD_MS
            }
            if (delay > STALL_THRESHOLD_MS) {
                recordStall(delay)
            }
            val remaining = PING_EVERY_MS - (SystemClock.elapsedRealtime() - postedAt)
            if (remaining > 0L) {
                runCatching { Thread.sleep(remaining) }
            }
        }
    }

    private fun recordStall(stallMs: Long) {
        val line = formatStallLine(System.currentTimeMillis(), stallMs, topFrames())
        writer.execute {
            val file = atomicFile ?: return@execute
            runCatching {
                val previous = file.baseFile.takeIf { it.exists() }?.let { source ->
                    source.inputStream().use { readBoundedDiagnosticText(it, 32_768) }
                }.orEmpty()
                val trimmed = trimStalls(previous + line + "\n", MAX_LINES)
                // Протокол AtomicFile (как OperationalDiagnostics): startWrite +
                // finishWrite/failWrite обязательны, просто закрыть поток —
                // temp-файл останется, базовый не обновится.
                val output = file.startWrite()
                try {
                    file.baseFile.parentFile?.mkdirs()
                    output.write(trimmed.toByteArray(Charsets.UTF_8))
                    file.finishWrite(output)
                } catch (error: Exception) {
                    file.failWrite(output)
                    throw error
                }
                cachedReport = summarizeStalls(trimmed, System.currentTimeMillis())
            }
        }
    }

    /** Верх стека главного потока: первые содержательные кадры одним куском. */
    private fun topFrames(): String {
        val frames = runCatching { Looper.getMainLooper().thread.stackTrace }.getOrNull()
            ?: return "стек главного потока недоступен"
        val picked = frames
            .map { frame -> "${frame.className}.${frame.methodName}" }
            .filterNot { name ->
                name.startsWith("java.lang.Thread") ||
                    name.startsWith("android.os.Looper") ||
                    name.startsWith("android.os.Handler") ||
                    name.startsWith("android.os.MessageQueue")
            }
            .take(4)
        return if (picked.isEmpty()) "стек главного потока пуст" else picked.joinToString(" <- ")
    }

    private const val NO_STALLS_LINE = "зависаний главного потока не записано"

    internal fun formatStallLine(atMs: Long, stallMs: Long, top: String): String =
        "$atMs stallMs=$stallMs top=${top.replace('\n', ' ').take(220)}"

    internal fun trimStalls(text: String, maxLines: Int = MAX_LINES): String {
        val lines = text.lineSequence().filter { it.isNotBlank() }.toList()
        return if (lines.size <= maxLines) {
            text
        } else {
            lines.takeLast(maxLines).joinToString("\n") + "\n"
        }
    }

    internal fun summarizeStalls(text: String, nowMs: Long): String {
        val lines = text.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return NO_STALLS_LINE
        val last = lines.last()
        val atMs = last.substringBefore(' ').toLongOrNull() ?: return NO_STALLS_LINE
        val stallMs = Regex("""stallMs=(\d+)""").find(last)?.groupValues?.get(1)?.toLongOrNull()
        val top = Regex("""top=(.*)$""").find(last)?.groupValues?.get(1).orEmpty()
        val ago = DiagnosticsReport.formatDuration((nowMs - atMs).coerceAtLeast(0L))
        return "зависаний главного потока записано=${lines.size} · последнее ${ago} назад" +
            " на ${stallMs ?: -1} мс · верх стека: ${top.ifBlank { "нет данных" }}"
    }
}
