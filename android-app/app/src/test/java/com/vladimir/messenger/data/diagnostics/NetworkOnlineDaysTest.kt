package com.vladimir.messenger.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * Учёт онлайна: пик за сутки, не сумма; местные сутки; копилка за всё время.
 *
 * Тест чистый (без Android и без диска) — его гоняет JVM-сборка до выпуска.
 * Время фиксированное, зона фиксированная: сутки детерминированы.
 */
class NetworkOnlineDaysTest {

    private val moscow = TimeZone.getTimeZone("Europe/Moscow")

    /** 2026-12-21 10:00 по Москве — день рекорда владельца. */
    private fun ms2026dec21(hour: Int, minute: Int = 0): Long {
        val calendar = Calendar.getInstance(moscow)
        calendar.clear()
        calendar.set(2026, Calendar.DECEMBER, 21, hour, minute, 0)
        return calendar.timeInMillis
    }

    private fun ms2026dec24(hour: Int, minute: Int = 0): Long {
        val calendar = Calendar.getInstance(moscow)
        calendar.clear()
        calendar.set(2026, Calendar.DECEMBER, 24, hour, minute, 0)
        return calendar.timeInMillis
    }

    @Test
    fun `peak keeps the largest number of the day and ignores smaller samples`() {
        val book = OnlineDaysBook(moscow)
        assertTrue(book.recordPresence(12, ms2026dec21(10)))
        assertTrue(book.recordPresence(19, ms2026dec21(20, 15)))
        // Меньшее и равное число пик не меняют — и записи на диск не просят.
        assertFalse(book.recordPresence(7, ms2026dec21(21)))
        assertFalse(book.recordPresence(19, ms2026dec21(22)))
        val snapshot = book.snapshot(ms2026dec21(23))
        assertEquals(19L, snapshot.today?.presenceMax)
        assertEquals(ms2026dec21(20, 15), snapshot.today?.presenceAtMs)
        assertEquals("2026-12-21", snapshot.todayKey)
        assertEquals(1, snapshot.totalDays)
    }

    @Test
    fun `presence and connected peaks are tracked independently`() {
        val book = OnlineDaysBook(moscow)
        book.recordPresence(19, ms2026dec21(20))
        book.recordConnected(12, ms2026dec21(9))
        book.recordConnected(14, ms2026dec21(18))
        val today = book.snapshot(ms2026dec21(23)).today
        assertEquals(19L, today?.presenceMax)
        assertEquals(14L, today?.connectedMax)
        assertEquals(ms2026dec21(18), today?.connectedAtMs)
    }

    @Test
    fun `days split at local midnight and accumulate for all time`() {
        val book = OnlineDaysBook(moscow)
        book.recordPresence(19, ms2026dec21(23, 59))
        book.recordPresence(5, ms2026dec24(0, 1)) // следующие сутки
        val snapshot = book.snapshot(ms2026dec24(12))
        assertEquals("2026-12-24", snapshot.todayKey)
        assertEquals(5L, snapshot.today?.presenceMax)
        assertEquals(2, snapshot.totalDays)
        assertEquals("2026-12-21", snapshot.firstDayKey)
        assertEquals("2026-12-21", snapshot.allTimePresence?.dayKey)
        assertEquals(19L, snapshot.allTimePresence?.presenceMax)
        // Новые сутки сверху.
        assertEquals(listOf("2026-12-24", "2026-12-21"), snapshot.recent.map { it.dayKey })
    }

    @Test
    fun `zero and negative samples are not recorded`() {
        val book = OnlineDaysBook(moscow)
        assertFalse(book.recordPresence(0, ms2026dec21(10)))
        assertFalse(book.recordPresence(-3, ms2026dec21(10)))
        assertFalse(book.recordConnected(0, ms2026dec21(10)))
        assertFalse(book.recordPresence(5, 0L))
        val snapshot = book.snapshot(ms2026dec21(12))
        assertNull(snapshot.today)
        assertEquals(0, snapshot.totalDays)
        assertNull(snapshot.allTimePresence)
        assertNull(snapshot.firstDayKey)
    }

    @Test
    fun `encode decode round trip keeps every day and skips malformed lines`() {
        val book = OnlineDaysBook(moscow)
        book.recordPresence(19, ms2026dec21(20, 15))
        book.recordConnected(12, ms2026dec21(9))
        book.recordPresence(9, ms2026dec24(7, 53))
        val text = book.encode() + "мусор\n2026-99-99|1|2|3|4\n2026-12-20|5|"
        val restored = OnlineDaysBook(moscow)
        assertEquals(2, restored.decodeInto(text))
        val snapshot = restored.snapshot(ms2026dec24(8))
        assertEquals(2, snapshot.totalDays)
        assertEquals(19L, snapshot.allTimePresence?.presenceMax)
        assertEquals(9L, snapshot.today?.presenceMax)
        assertEquals(12L, snapshot.allTimeConnected?.connectedMax)
    }

    @Test
    fun `late decode merges with values already in memory`() {
        val book = OnlineDaysBook(moscow)
        book.recordPresence(4, ms2026dec24(6)) // утренний замер в памяти
        book.decodeInto("2026-12-24|9|${ms2026dec24(7, 53)}|8|${ms2026dec24(7, 53)}\n")
        val today = book.snapshot(ms2026dec24(8)).today
        assertEquals(9L, today?.presenceMax) // максимум из файла победил
        assertEquals(8L, today?.connectedMax)
    }

    @Test
    fun `empty store renders an honest empty state`() {
        val snapshot = OnlineDaysBook(moscow).snapshot(ms2026dec24(8))
        val text = OnlineDaysReportStrings.appendOnlineDaysLine(snapshot, ms2026dec24(8))
        assertTrue(text.startsWith("[онлайн за сутки]"))
        assertTrue(text.contains("пока пусто"))
        assertFalse(text.contains("NaN"))
    }

    @Test
    fun `section shows today all time peaks and daily history`() {
        val book = OnlineDaysBook(moscow)
        book.recordPresence(19, ms2026dec21(20, 15))
        book.recordConnected(14, ms2026dec21(18))
        book.recordPresence(9, ms2026dec24(7, 53))
        book.recordConnected(8, ms2026dec24(7, 53))
        val now = ms2026dec24(8)
        val text = OnlineDaysReportStrings.appendOnlineDaysLine(book.snapshot(now), now)
        assertTrue(text.contains("[онлайн за сутки]"))
        assertTrue(text.contains("максимум за сегодня (2026-12-24, сутки не полные): «в сети» 9"))
        assertTrue(text.contains("«на связи» 8"))
        assertTrue(text.contains("за всё время (копится с 2026-12-21): «в сети» до 19 (2026-12-21)"))
        assertTrue(text.contains("«на связи» до 14 (2026-12-21)"))
        assertTrue(text.contains("суток в копилке: 2"))
        assertTrue(text.contains("по дням («в сети»/«на связи», пик за местные сутки):"))
        assertTrue(text.contains("12-24: 9/8 (сегодня)"))
        assertTrue(text.contains("12-21: 19/14"))
        assertTrue(text.contains("самая большая цифра за сутки, не общее количество"))
    }

    @Test
    fun `history longer than the report window is summarized not dropped`() {
        val book = OnlineDaysBook(moscow)
        // 40 суток подряд с 15 ноября 2026.
        val calendar = Calendar.getInstance(moscow)
        calendar.clear()
        calendar.set(2026, Calendar.NOVEMBER, 15, 12, 0, 0)
        repeat(40) { index ->
            book.recordPresence(index + 1L, calendar.timeInMillis)
            calendar.add(Calendar.DAY_OF_MONTH, 1)
        }
        val now = calendar.timeInMillis // 2026-12-24, следующий день после последней записи
        val text = OnlineDaysReportStrings.appendOnlineDaysLine(book.snapshot(now), now)
        assertTrue(text.contains("суток в копилке: 40"))
        assertTrue(text.contains("и ещё 9 сут в копилке"))
        // В отчёте месяц, а не вся история: первая строка «по дням» — не 11-15.
        assertFalse(text.contains("11-15:"))
        assertTrue(text.contains("12-14:"))
    }
}
