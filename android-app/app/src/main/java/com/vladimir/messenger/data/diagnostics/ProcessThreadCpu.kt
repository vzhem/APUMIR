package com.vladimir.messenger.data.diagnostics

import android.util.Log
import java.io.File

/**
 * Сколько CPU съел каждый поток процесса — по `/proc/self/task/<tid>/stat`.
 *
 * Зачем. Отчёт `apu-diag/6` (v11.74.564, 2026-11-24) показал
 * `foreground_cpu_percent_one_core=105.6` — это НЕ артефакт измерения:
 * `android.os.Process.getElapsedCpuTime()` в AOSP считается как
 * `clock_gettime(CLOCK_PROCESS_CPUTIME_ID)`, то есть настоящее время CPU
 * процесса (сумма по потокам). Значит, процесс действительно непрерывно
 * занимал ядро, но по счётчикам отчёта этого не объяснить: события ядра
 * `total_ms` 1 427 725, насосы 2.8–5.1 с, вход 87 456 кадров.
 *
 * Один целый ядро без учтённой работы — это либо чужой поток (рендер,
 * декодер, tokio), либо цикл, который наши счётчики не видят. Поэтому нужен
 * ответ на вопрос «какой ИМЕННО поток», а не «сколько всего».
 *
 * Что здесь есть и чего нет: читаются только имена потоков и время CPU
 * (utime+stime) своего процесса. Нет ни адресов, ни стека, ни данных
 * переписки, ни чужих процессов; чтение `stat` разрешено без прав.
 *
 * Единица времени: ядро отдаёт тики; на Android `CLK_TCK` = 100 (проверено
 * `sysconf(_SC_CLK_TCK)` на всех поддерживаемых версиях), поэтому один тик —
 * 10 мс. Это приближение, но не догадка: ошибка не больше шага тика.
 */
internal object ProcessThreadCpu {

    /** Сколько потоков показывать в отчёте: длиннее строка не читается. */
    const val REPORT_TOP = 6

    /** Миллисекунд в одном тике `utime`/`stime` (CLK_TCK = 100). */
    const val MS_PER_TICK = 10L

    data class ThreadCpu(val name: String, val cpuMs: Long)

    /**
     * Разбор одной строки `stat`: `pid (comm) state ... utime stime ...`.
     *
     * `comm` в скобках и МОЖЕТ содержать пробелы и скобки (например,
     * `RenderThread` или `pool-1-thread-2`), поэтому границу ищем по
     * последней `)`, а не по первой: иначе имя и поля разъезжаются и в
     * отчёт попадает чужое число.
     */
    fun parse(line: String): ThreadCpu? {
        val nameEnd = line.lastIndexOf(')')
        if (nameEnd <= 0) return null
        val nameStart = line.indexOf('(')
        if (nameStart < 0 || nameStart > nameEnd) return null
        val name = line.substring(nameStart + 1, nameEnd).ifBlank { "?" }
        // После ") " идут поля с 3-го: state — индекс 0, значит utime — 11.
        val fields = line.substring(nameEnd + 1).trim().split(' ')
        if (fields.size <= 12) return null
        val userTicks = fields[11].toLongOrNull() ?: return null
        val systemTicks = fields[12].toLongOrNull() ?: return null
        return ThreadCpu(name = name, cpuMs = (userTicks + systemTicks) * MS_PER_TICK)
    }

    /** Свернуть потоки с одинаковым именем (у tokio их несколько) и взять верх. */
    fun topThreads(entries: List<ThreadCpu>, top: Int = REPORT_TOP): List<ThreadCpu> =
        entries.groupBy { it.name }
            .map { (name, list) -> ThreadCpu(name, list.sumOf { it.cpuMs }) }
            .sortedWith(compareByDescending<ThreadCpu> { it.cpuMs }.thenBy { it.name })
            .take(top.coerceAtLeast(1))

    /** Снимок по всем потокам процесса; недоступный `/proc` даёт пустой список. */
    fun snapshot(top: Int = REPORT_TOP): List<ThreadCpu> = try {
        val tasks = File("/proc/self/task").listFiles()
        if (tasks == null) {
            emptyList()
        } else {
            val entries = ArrayList<ThreadCpu>(tasks.size)
            for (task in tasks) {
                val line = File(task, "stat").readText()
                parse(line)?.let { entries.add(it) }
            }
            topThreads(entries, top)
        }
    } catch (failure: Exception) {
        // Отчёт не должен падать из-за диагностики: пустой список честнее
        // выдуманных чисел, а причина видна в системном журнале.
        Log.w("ProcessThreadCpu", "thread CPU snapshot failed", failure)
        emptyList()
    }
}
