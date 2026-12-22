package com.flx_apps.digitaldetox

import com.flx_apps.digitaldetox.ui.screens.usage_stats.dateRangeText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.util.Locale
import java.util.TimeZone

/**
 * A range of days names its last day in every time zone. Chile's clocks go from midnight straight
 * to 01:00 on the first Sunday of September, so the day after 5 September 2026 has no midnight.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DateRangeTextTest {
    private val realZone = TimeZone.getDefault()
    private val realLocale = Locale.getDefault()

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Santiago"))
        Locale.setDefault(Locale.US)
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(realZone)
        Locale.setDefault(realLocale)
    }

    @Test
    fun `a range that ends on the eve of a day without midnight ends on that eve`() {
        val text = dateRangeText(
            RuntimeEnvironment.getApplication(), LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 5)
        )
        assertEquals(listOf("1", "5"), Regex("\\d+").findAll(text).map { it.value }.take(2).toList())
    }
}
