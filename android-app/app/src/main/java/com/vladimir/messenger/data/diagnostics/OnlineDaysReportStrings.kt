package com.vladimir.messenger.data.diagnostics

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Раздел `[онлайн за сутки]` отчёта «Логи».
 *
 * Владелец 2026-12-24: «В логах надо добавить чтобы фиксировал максимальное
 * онлайн подключёных в эти сутки. Не общее количество а самая большая цифра
 * в эти сутки. Чтобы с логов можно было статистику снять хотя бы за последний
 * месяц хотя можно и чтобы за всё время копились данные».
 *
 * Зачем отдельный файл: [DiagnosticsReport] — god-файл под храповиком строк
 * (`scripts/ci/check-god-files.py`), поэтому новый раздел живёт здесь, как и
 * [PresenceReportStrings].
 *
 * Раздел печатает ПИК за местные сутки по двум датчикам (см.
 * [NetworkOnlineDays]): «в сети» (PresenceRecovery) и «на связи»
 * (connected_peers ядра), максимумы за всё время наблюдения и строку «по
 * дням» за последний месяц — по ней статистику можно снять прямо из лога.
 * Сутки в копилке не удаляются никогда; в отчёт попадают последние
 * [OnlineDaysBook.RECENT_DAYS].
 */
object OnlineDaysReportStrings {

    /**
     * Блок `[онлайн за сутки]` без завершающего перевода строки:
     * [DiagnosticsReport] добавляет его сам.
     */
    fun appendOnlineDaysLine(snapshot: OnlineDaysSnapshot, nowMs: Long): String {
        val clock = SimpleDateFormat("HH:mm", Locale.US)
        val out = StringBuilder()
        out.append("[онлайн за сутки]")
        if (snapshot.totalDays == 0) {
            out.append(
                "\n  пока пусто: копится с этого обновления; первый пик появится " +
                    "в течение минуты",
            )
            return out.toString()
        }
        val today = snapshot.today
        if (today == null) {
            out.append("\n  максимум за сегодня: данных ещё не было")
        } else {
            out.append(
                "\n  максимум за сегодня (${today.dayKey}, сутки не полные): " +
                    "«в сети» ${today.presenceMax}${atTime(today.presenceAtMs, clock)} · " +
                    "«на связи» ${today.connectedMax}${atTime(today.connectedAtMs, clock)}",
            )
        }
        val since = snapshot.firstDayKey ?: snapshot.todayKey
        out.append("\n  за всё время (копится с $since): ")
        val presencePeak = snapshot.allTimePresence
        val connectedPeak = snapshot.allTimeConnected
        out.append(
            "«в сети» до ${presencePeak?.presenceMax ?: 0}" +
                (presencePeak?.let { " (${it.dayKey})" } ?: "") +
                " · «на связи» до ${connectedPeak?.connectedMax ?: 0}" +
                (connectedPeak?.let { " (${it.dayKey})" } ?: "") +
                " · суток в копилке: ${snapshot.totalDays}",
        )
        out.append("\n  по дням («в сети»/«на связи», пик за местные сутки):")
        val shown = snapshot.recent.joinToString(" · ") { day ->
            val short = day.dayKey.substring(5) // «2026-12-24» -> «12-24»
            val marker = if (day.dayKey == snapshot.todayKey) " (сегодня)" else ""
            "$short: ${day.presenceMax}/${day.connectedMax}$marker"
        }
        out.append(" $shown")
        val hidden = snapshot.totalDays - snapshot.recent.size
        if (hidden > 0) {
            out.append(" … и ещё $hidden сут в копилке (в телефоне хранятся всё время)")
        }
        out.append(
            "\n  ↳ пик — самая большая цифра за сутки, не общее количество; " +
                "новые сутки начинаются в полночь по времени телефона " +
                "(${TimeZone.getDefault().id})",
        )
        return out.toString()
    }

    private fun atTime(atMs: Long, clock: SimpleDateFormat): String =
        if (atMs <= 0L) "" else " (в ${clock.format(Date(atMs))})"
}
