package com.flx_apps.digitaldetox.ui.screens.usage_stats

import java.time.LocalDate
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale

/**
 * How a date is typed in numbers in [locale]: day, month and year in the order it writes them. The
 * separator is the reader's choice, and the year first, "2026-12-5", is understood everywhere. So
 * is day, month, year with another separator than the locale's, where its own order gives no date:
 * "22.12.2026" on a phone that writes "12/22/2026".
 */
internal class DateInputFormat(locale: Locale) {
    private enum class Part { DAY, MONTH, YEAR }

    private val pattern = DateTimeFormatterBuilder.getLocalizedDateTimePattern(
        FormatStyle.SHORT, null, IsoChronology.INSTANCE, locale
    )

    private val order: List<Part> = pattern.mapNotNull {
        when (it) {
            'd' -> Part.DAY
            'M', 'L' -> Part.MONTH
            'y', 'u' -> Part.YEAR
            else -> null
        }
    }.distinct().takeIf { it.size == Part.entries.size } ?: Part.entries

    private val separator = pattern.firstOrNull { it in "./-" }?.toString() ?: "/"

    /** The date [text] stands for, or null when it is none or its year is not written out. */
    fun parse(text: String): LocalDate? {
        // the marks that keep digits in order in a right-to-left language are not typed, but pasted
        val typed = text.filterNot { it in "\u200E\u200F\u061C" }.trim()
        val numbers = TypedDate.matchEntire(typed)?.groupValues?.drop(1) ?: return null
        if (numbers.first().length == 4) {
            return dateOf(numbers, listOf(Part.YEAR, Part.MONTH, Part.DAY))
        }
        return dateOf(numbers, order) ?: dateOf(numbers, Part.entries).takeIf { separator !in typed }
    }

    private fun dateOf(numbers: List<String>, typedOrder: List<Part>): LocalDate? {
        val parts = typedOrder.zip(numbers).toMap()
        if (parts.getValue(Part.YEAR).length != 4) return null
        return runCatching {
            LocalDate.of(
                parts.getValue(Part.YEAR).toInt(),
                parts.getValue(Part.MONTH).toInt(),
                parts.getValue(Part.DAY).toInt()
            )
        }.getOrNull()
    }

    /** [date] the way [parse] reads it. */
    fun format(date: LocalDate): String = order.joinToString(separator) {
        when (it) {
            Part.DAY -> date.dayOfMonth
            Part.MONTH -> date.monthValue
            Part.YEAR -> date.year
        }.toString()
    }

    /** The placeholders in [dayMonthYear], e.g. "dd/mm/yyyy", in the order of the locale. */
    fun hint(dayMonthYear: String): String {
        val placeholders = dayMonthYear.split('/')
        return order.joinToString(separator) { placeholders[it.ordinal] }
    }

    private companion object {
        val TypedDate = Regex("""(\d{1,4})[./\- ]+(\d{1,4})[./\- ]+(\d{1,4})\.?""")
    }
}
