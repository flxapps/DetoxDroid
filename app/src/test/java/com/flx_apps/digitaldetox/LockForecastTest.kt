package com.flx_apps.digitaldetox

import com.flx_apps.digitaldetox.feature_types.FeatureScheduleRule
import com.flx_apps.digitaldetox.rules.BudgetPeriod
import com.flx_apps.digitaldetox.rules.LockForecast
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * A lock is announced ahead of time, so the moment it takes hold has to be the one the rules
 * arrive at. "Now plus what is left" looks right and is wrong wherever the count starts over or
 * the schedule closes first, and the next boundary of a schedule is not always where it opens.
 */
class LockForecastTest {
    private val minute = 60_000L
    private val nights = setOf(FeatureScheduleRule(emptyList(), LocalTime.of(22, 0), LocalTime.of(7, 0)))

    @Test
    fun `an hourly budget that outlasts its hour does not lock`() {
        val twoToTen = LocalDateTime.of(2026, 10, 19, 21, 58)
        assertNull(LockForecast.budgetRunsOutAt(emptySet(), BudgetPeriod.HOUR, 4 * minute, twoToTen))
        assertEquals(
            LocalDateTime.of(2026, 10, 19, 21, 59),
            LockForecast.budgetRunsOutAt(emptySet(), BudgetPeriod.HOUR, 1 * minute, twoToTen)
        )
    }

    @Test
    fun `a budget that outlasts its schedule does not lock`() {
        val daytime = setOf(FeatureScheduleRule(emptyList(), LocalTime.of(10, 0), LocalTime.of(22, 0)))
        val twoToTen = LocalDateTime.of(2026, 10, 19, 21, 58)
        assertNull(LockForecast.budgetRunsOutAt(daytime, BudgetPeriod.DAY, 3 * minute, twoToTen))
    }

    @Test
    fun `a night's budget runs out after midnight, where a day's would have started over`() {
        val mondayTwoToMidnight = LocalDateTime.of(2026, 10, 19, 23, 58)
        assertEquals(
            LocalDateTime.of(2026, 10, 20, 0, 2),
            LockForecast.budgetRunsOutAt(nights, BudgetPeriod.DAY, 4 * minute, mondayTwoToMidnight)
        )
        assertNull(
            LockForecast.budgetRunsOutAt(emptySet(), BudgetPeriod.DAY, 4 * minute, mondayTwoToMidnight)
        )
    }

    @Test
    fun `weeknights open on Monday when asked on a Saturday evening`() {
        val weeknights = setOf(
            FeatureScheduleRule(
                listOf(
                    DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY,
                    DayOfWeek.FRIDAY
                ),
                LocalTime.of(22, 0), LocalTime.of(7, 0)
            )
        )
        val saturdayEvening = LocalDateTime.of(2026, 10, 24, 21, 56)
        assertEquals(LocalDateTime.of(2026, 10, 26, 22, 0), LockForecast.opensAt(weeknights, saturdayEvening))
        // Friday's night is still on at three on Saturday morning, and ends at seven
        val saturdayNight = LocalDateTime.of(2026, 10, 24, 3, 0)
        assertNull(LockForecast.opensAt(weeknights, saturdayNight))
        assertEquals(LocalDateTime.of(2026, 10, 24, 7, 0), LockForecast.closesAt(weeknights, saturdayNight))
    }

    @Test
    fun `a schedule that is always on neither opens nor closes`() {
        val monday = LocalDateTime.of(2026, 10, 19, 12, 0)
        assertNull(LockForecast.opensAt(emptySet(), monday))
        assertNull(LockForecast.closesAt(emptySet(), monday))
    }
}
