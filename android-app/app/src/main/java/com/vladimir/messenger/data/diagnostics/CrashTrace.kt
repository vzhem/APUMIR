package com.vladimir.messenger.data.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File

/**
 * След последнего падения процесса: трасса сохраняется приложением самим.
 *
 * Зачем отдельно от [RuntimeDiagnostics]. Та диагностика намеренно ограничена
 * метриками без стеков и данных переписки. А падение экрана (владелец
 * 2026-11-06: «Записать видео» роняло и видеоаватар, и видеоистории) после
 * смерти процесса не оставляет НИЧЕГО разбираемого: системный журнал пишет
 * `FATAL EXCEPTION` от имени уже мёртвого процесса, а отчёт «Логи» читает
 * logcat только текущего PID. Здесь два источника одного служебного файла:
 *
 *  1) обработчик непойманных исключений пишет трассу ДО смерти процесса;
 *  2) на Android 11+ система хранит трассы последних выходов процесса в
 *     `ApplicationExitInfo` — при старте она переписывается в этот файл, если
 *     его ещё нет. Это читает и падение СТАРОЙ сборки: человек обновился и
 *     сразу видит, на чём падало до исправления.
 *
 * Файл один, ограничен по размеру, в отчёте показывается секцией
 * «[последнее падение]» с той же обрезкой и редактированием строк, что у
 * строк logcat. Данные переписки в трассу не попадают: это стек кода
 * приложения.
 */
object CrashTrace {
    private const val TAG = "CrashTrace"
    private const val FILE_NAME = "last-crash-trace.txt"
    private const val MAX_BYTES = 24 * 1024
    private const val REPORT_HEADER = "[последнее падение]"
    private const val REPORT_LINES = 48

    /** Поставить рано, до первого окна: падение может случиться где угодно. */
    fun install(context: Context) {
        val app = context.applicationContext
        runCatching { captureSystemTrace(app) }
            .onFailure { Log.w(TAG, "Cannot read the system crash trace", it) }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                write(
                    app,
                    "${thread.name}: ${error.javaClass.name}: ${error.message}\n" +
                        Log.getStackTraceString(error),
                )
            }.onFailure { Log.w(TAG, "Cannot write the crash trace", it) }
            // Системе отдаём падение как есть: диалог «приложение остановлено»
            // и запись в истории выходов должны остаться штатными.
            previous?.uncaughtException(thread, error)
        }
    }

    /**
     * Секция для отчёта «Логи»; пусто, пока падений не записано.
     *
     * Время в заголовке обязательно. Файл переживает обновления: он хранит
     * след, снятый ещё СТАРОЙ сборкой, и в отчёте без даты выглядел как
     * свежее падение. Владелец 2026-11-19 прислал отчёт, где
     * «[последнее падение]» показывало давно исправленный
     * `libface_detector_v2_jni.so` (лечение — v11.74.489), а в истории
     * выходов Android за ту сессию были только `package_updated`. Дата
     * снимает догадки: старое видно сразу.
     */
    fun report(context: Context): String {
        val file = File(context.applicationContext.filesDir, FILE_NAME)
        val text = runCatching { file.takeIf { it.isFile }?.readText() }.getOrNull()
        // Причина завершения прошлого процесса — даже без падения: на
        // агрессивных оболочках (CUBOT/DuraSpeed) процесс убивают пачками,
        // и без этой строки непонятно, краш это, ANR или внешнее убийство.
        val exitLine = lastExitLine(context)
        if (text.isNullOrBlank()) return if (exitLine.isEmpty()) "" else "$exitLine\n"
        // Старый след старше недели не показываем целиком: в каждом отчёте
        // владельца ездила полная трасса Compose-падения от 2026-11-19, не
        // имеющая отношения к текущей сборке (диаг 2026-12-28). Заголовок с
        // датой и первая строка остаются; свежее падение — по-прежнему целиком.
        val ageMs = System.currentTimeMillis() - file.lastModified()
        val clipped = text.lineSequence()
            .map { DiagnosticsPrivacy.clipLogcatLine(DiagnosticsPrivacy.redact(it)) }
        val body = if (traceIsFresh(ageMs)) {
            clipped.take(REPORT_LINES).joinToString("\n")
        } else {
            clipped.firstOrNull().orEmpty() +
                "\n(след старше 7 дней — полная трасса скрыта; свежее падение будет показано целиком)"
        }
        val stamp = runCatching {
            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(file.lastModified()))
        }.getOrNull()
        val header = if (stamp.isNullOrBlank()) REPORT_HEADER else "$REPORT_HEADER (след от $stamp)"
        return header + "\n" + body + (if (exitLine.isEmpty()) "" else "\n$exitLine") + "\n"
    }

    /** Последняя запись истории выходов Android: категория причины и давность, без деталей. */
    private fun lastExitLine(context: Context): String {
        if (Build.VERSION.SDK_INT < 30) return ""
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return ""
        val exit = runCatching {
            manager.getHistoricalProcessExitReasons(context.packageName, 0, 8)
                .maxByOrNull { it.timestamp }
        }.getOrNull() ?: return ""
        val label = when (exit.reason) {
            ApplicationExitInfo.REASON_EXIT_SELF -> "завершён самим приложением"
            ApplicationExitInfo.REASON_SIGNALED -> "убит системой (сигнал)"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "нехватка памяти"
            ApplicationExitInfo.REASON_CRASH -> "падение (crash)"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "падение native-кода"
            ApplicationExitInfo.REASON_ANR -> "ANR (не отвечал)"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "остановлен пользователем"
            ApplicationExitInfo.REASON_USER_STOPPED -> "остановлен пользователем"
            ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "умер зависимый процесс"
            else -> "причина ${exit.reason}"
        }
        val agoMs = (System.currentTimeMillis() - exit.timestamp).coerceAtLeast(0L)
        val agoText = when {
            agoMs < 60_000L -> "${agoMs / 1000} с назад"
            agoMs < 3_600_000L -> "${agoMs / 60_000} мин назад"
            else -> "${agoMs / 3_600_000} ч назад"
        }
        return "прошлый выход процесса: $label ($agoText)"
    }

    private fun write(context: Context, text: String) {
        File(context.filesDir, FILE_NAME).writeText(text.take(MAX_BYTES))
    }

    /**
     * Трасса последнего падения из системной истории выходов (Android 11+).
     * Пишется только в пустой файл: след от обработчика новее и точнее.
     */
    private fun captureSystemTrace(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        val file = File(context.filesDir, FILE_NAME)
        if (file.isFile && file.length() > 0) return
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        val crash = manager.getHistoricalProcessExitReasons(context.packageName, 0, 8)
            .firstOrNull { it.reason == ApplicationExitInfo.REASON_CRASH } ?: return
        val trace = runCatching {
            crash.traceInputStream?.bufferedReader()?.use { reader -> reader.readText() }
        }.getOrNull()
        if (!trace.isNullOrBlank()) write(context, trace)
    }
}

/** Порог свежести следа падения в отчёте: старше — только заголовок и первая строка. */
internal const val TRACE_FRESH_MS = 7L * 24 * 60 * 60 * 1000

/** Свежий ли след заданного возраста; отрицательный возраст (перевод часов) — свежий. */
internal fun traceIsFresh(ageMs: Long): Boolean = ageMs <= TRACE_FRESH_MS
