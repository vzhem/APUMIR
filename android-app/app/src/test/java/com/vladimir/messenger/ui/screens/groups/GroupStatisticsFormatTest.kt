package com.vladimir.messenger.ui.screens.groups

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class GroupStatisticsFormatTest {
    @Test fun formatsNumbersAndDatesInTheChosenLocale() {
        val en = Locale.ENGLISH
        val ru = Locale.forLanguageTag("ru")
        assertEquals("1.5", GroupStatisticsFormat.decimal(1.5, en))
        assertEquals("1,5", GroupStatisticsFormat.decimal(1.5, ru))
        assertEquals("15 January", GroupStatisticsFormat.longDay("2026-01-15", en))
        assertEquals("15 января", GroupStatisticsFormat.longDay("2026-01-15", ru))
        assertEquals("invalid", GroupStatisticsFormat.longDay("invalid", en))
    }
}
