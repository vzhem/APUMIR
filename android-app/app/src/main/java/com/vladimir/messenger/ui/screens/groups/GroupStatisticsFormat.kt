package com.vladimir.messenger.ui.screens.groups

import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Formatting only; day keys remain the UTC dates calculated by the repository. */
internal object GroupStatisticsFormat {
    fun count(value: Number, locale: Locale): String = NumberFormat.getIntegerInstance(locale).format(value)
    fun decimal(value: Double, locale: Locale): String = String.format(locale, "%.1f", value)
    fun longDay(key: String, locale: Locale): String =
        runCatching { LocalDate.parse(key).format(DateTimeFormatter.ofPattern("d MMMM", locale)) }.getOrDefault(key)
}
