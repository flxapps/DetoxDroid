package com.flx_apps.digitaldetox

import com.flx_apps.digitaldetox.feature_types.FeatureScheduleRule
import com.flx_apps.digitaldetox.rules.BudgetPeriod
import com.flx_apps.digitaldetox.rules.BudgetWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * A budget counts from the moment its window opens. For a window that spans midnight, the early
 * morning belongs to the window that opened the evening before; a window that started at the
 * morning's own date, or at midnight, would hand out a fresh budget at 00:00 and look right.
 */
class BudgetWindowTest {
    @Test
    fun `the morning half of a night window started the evening before`() {
        val nights = setOf(FeatureScheduleRule(emptyList(), LocalTime.of(22, 0), LocalTime.of(7, 0)))
        val tuesdayThreeAm = LocalDateTime.of(2026, 10, 20, 3, 0)
        assertEquals(
            LocalDateTime.of(2026, 10, 19, 22, 0),
            BudgetWindow.startOf(nights, BudgetPeriod.DAY, tuesdayThreeAm)
        )
    }

    @Test
    fun `a day window starts when it opens, not at midnight`() {
        val weekdays = setOf(
            FeatureScheduleRule(
                listOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY), LocalTime.of(10, 0), LocalTime.of(22, 0)
            )
        )
        val tuesdayNoon = LocalDateTime.of(2026, 10, 20, 12, 0)
        assertEquals(
            LocalDateTime.of(2026, 10, 20, 10, 0),
            BudgetWindow.startOf(weekdays, BudgetPeriod.DAY, tuesdayNoon)
        )
    }

    @Test
    fun `a window that opens while another is still on continues its stretch`() {
        val overlapping = setOf(
            FeatureScheduleRule(emptyList(), LocalTime.of(8, 0), LocalTime.of(12, 30)),
            FeatureScheduleRule(emptyList(), LocalTime.of(12, 0), LocalTime.of(18, 0)),
        )
        val afterTheHandover = LocalDateTime.of(2026, 10, 20, 12, 31)
        assertEquals(
            LocalDateTime.of(2026, 10, 20, 8, 0),
            BudgetWindow.startOf(overlapping, BudgetPeriod.DAY, afterTheHandover)
        )
    }

    @Test
    fun `windows of a few hours are counted from when the night window opened`() {
        // 22:00, 01:00, 04:00; counted from midnight it would be 00:00 to 03:00
        val nights = setOf(FeatureScheduleRule(emptyList(), LocalTime.of(22, 0), LocalTime.of(7, 0)))
        val tuesdayHalfPastTwo = LocalDateTime.of(2026, 10, 20, 2, 30)
        assertEquals(
            LocalDateTime.of(2026, 10, 20, 1, 0),
            BudgetWindow.startOf(nights, BudgetPeriod.HOUR, tuesdayHalfPastTwo, hours = 3)
        )
        assertEquals(
            LocalDateTime.of(2026, 10, 20, 4, 0),
            BudgetWindow.nextChangeAfter(nights, BudgetPeriod.HOUR, tuesdayHalfPastTwo, hours = 3)
        )
    }

    @Test
    fun `a stretch longer than a day starts over a day after it began, not at a midnight`() {
        // Friday 22:00 to Monday 07:00 without a break
        val nightsAndWeekends = setOf(
            FeatureScheduleRule(emptyList(), LocalTime.of(22, 0), LocalTime.of(7, 0)),
            FeatureScheduleRule(
                listOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), LocalTime.MIDNIGHT, LocalTime.MIDNIGHT
            ),
        )
        val saturdayEleven = LocalDateTime.of(2026, 12, 5, 23, 0)
        assertEquals(
            LocalDateTime.of(2026, 12, 5, 22, 0),
            BudgetWindow.startOf(nightsAndWeekends, BudgetPeriod.DAY, saturdayEleven)
        )
    }

    @Test
    fun `the day after a flight west is a new one, the way back into the same day is not`() {
        fun ms(zone: String, at: LocalDateTime) = at.atZone(ZoneId.of(zone)).toInstant().toEpochMilli()
        val ninth = LocalDateTime.of(2027, 1, 9, 0, 0)
        val tenth = LocalDateTime.of(2027, 1, 10, 0, 0)
        assertTrue(BudgetWindow.ledBackOverMidnight(ninth, tenth))

        // from Tokyo on the 10th at 01:11 to Honolulu, where it is the 9th, 06:11
        val left = ms("Asia/Tokyo", LocalDateTime.of(2027, 1, 10, 1, 11))
        assertFalse(BudgetWindow.isSameDayAgain(tenth, ninth, ms("Pacific/Honolulu", tenth), left))
        assertTrue(BudgetWindow.isSameDayAgain(tenth, ninth, ms("Asia/Tokyo", tenth), left))
    }
}
