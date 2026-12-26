package com.flx_apps.digitaldetox

import com.flx_apps.digitaldetox.ui.screens.usage_stats.DateInputFormat
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

class DateInputFormatTest {
    @Test
    fun `a typed date is read in the order of the locale`() {
        val may12 = LocalDate.of(2026, 5, 12)
        val december5 = LocalDate.of(2026, 12, 5)
        assertEquals(may12, DateInputFormat(Locale.US).parse("5/12/2026"))
        assertEquals(december5, DateInputFormat(Locale.UK).parse("5/12/2026"))
        assertEquals(december5, DateInputFormat(Locale.GERMANY).parse("5.12.2026"))
        assertEquals(december5, DateInputFormat(Locale.US).parse("2026-12-05"))
        assertEquals(december5, DateInputFormat(Locale.JAPAN).parse("2026/12/5"))
        assertEquals(null, DateInputFormat(Locale.US).parse("31/12/2026"))
        assertEquals(null, DateInputFormat(Locale.UK).parse("31/2/2026"))
    }
}
