package com.vladimir.messenger.ui.components

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatDateSeparatorTest {
    private fun instant(zone: TimeZone, year: Int, month: Int, day: Int, hour: Int, minute: Int = 0): Long =
        Calendar.getInstance(zone).apply {
            clear(); set(year, month - 1, day, hour, minute)
        }.timeInMillis

    @Test fun localMidnightAndYearBoundaryAreCalendarDays() {
        val zone = TimeZone.getTimeZone("Europe/Moscow")
        val now = instant(zone, 2026, 1, 1, 0, 5)
        assertEquals(ChatDayLabel.TODAY, chatDayLabel(now, now, zone))
        assertEquals(ChatDayLabel.YESTERDAY, chatDayLabel(instant(zone, 2025, 12, 31, 23, 59), now, zone))
        assertEquals(ChatDayLabel.DATE, chatDayLabel(instant(zone, 2025, 12, 30, 23, 59), now, zone))
        assertFalse(sameChatDay(now, instant(zone, 2025, 12, 31, 23, 59), zone))
    }

    @Test fun daylightSavingAndTimezoneUseLocalCalendarNotElapsedHours() {
        val ny = TimeZone.getTimeZone("America/New_York")
        val now = instant(ny, 2026, 3, 9, 0, 5)
        val previousDay = instant(ny, 2026, 3, 8, 0, 5)
        assertEquals(ChatDayLabel.YESTERDAY, chatDayLabel(previousDay, now, ny))
        val utc = TimeZone.getTimeZone("UTC")
        val a = instant(utc, 2026, 6, 1, 23, 30)
        val b = instant(utc, 2026, 6, 2, 0, 30)
        assertFalse(sameChatDay(a, b, utc))
        assertTrue(sameChatDay(a, b, TimeZone.getTimeZone("Europe/Moscow")))
    }
}
