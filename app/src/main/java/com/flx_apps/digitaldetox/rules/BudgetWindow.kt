package com.flx_apps.digitaldetox.rules

import com.flx_apps.digitaldetox.feature_types.FeatureScheduleRule
import com.flx_apps.digitaldetox.feature_types.nextTransitionAfter
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/**
 * The stretch of time a group's budget is counted over. It is not the calendar day: a budget of
 * "30 minutes between 10:00 and 22:00" starts counting at 10:00, so what was used at breakfast,
 * when the group was not even on, does not count against the evening. Pure arithmetic on the
 * rules, so it can be checked without a phone.
 */
object BudgetWindow {
    /**
     * How many hours an hourly budget's window may last. They all go into 24, so without a
     * schedule the last window of a day ends at midnight.
     */
    val HOURS = listOf(1, 2, 3, 4, 6)

    /**
     * When the window that [now] falls in began.
     *
     * [BudgetPeriod.HOUR] begins at the full hour. Over [hours] hours, the windows are counted
     * from the full hour the day's window began in (see below), so a night schedule from 22:00
     * cut into three hours runs 22:00, 01:00, 04:00. [BudgetPeriod.DAY] begins when the group's
     * schedule opened: when the rules were last all off before [now]. A rule that opens while
     * another is still on continues the same stretch, and a rule that spans midnight and is in its
     * early-morning half started yesterday. A stretch longer than a day (the nights running into a
     * weekend) starts over every 24 hours from where it began, never at a midnight inside it.
     * Without rules, or outside every rule (a brake has the group running anyway), it is midnight;
     * so is a stretch that never ends, which is counted per calendar day.
     */
    fun startOf(
        rules: Collection<FeatureScheduleRule>, period: BudgetPeriod, now: LocalDateTime, hours: Int = 1
    ): LocalDateTime {
        if (period == BudgetPeriod.HOUR) {
            val hour = now.truncatedTo(ChronoUnit.HOURS)
            if (hours <= 1) return hour
            val from = startOf(rules, BudgetPeriod.DAY, now).truncatedTo(ChronoUnit.HOURS)
            return from.plusHours(ChronoUnit.HOURS.between(from, hour) / hours * hours)
        }
        val midnight = now.toLocalDate().atStartOfDay()
        var start = rules.mapNotNull { it.startOfActiveStretch(now) }.minOrNull() ?: return midnight
        while (true) {
            val earlier = rules.mapNotNull { it.startOfActiveStretch(start.minusSeconds(1)) }.minOrNull()
            if (earlier == null || !earlier.isBefore(start)) break
            start = earlier
            // the rules repeat every week, so a stretch older than one goes on for ever
            if (!start.isAfter(now.minusWeeks(1))) return midnight
        }
        return start.plusDays(ChronoUnit.DAYS.between(start, now))
    }

    /**
     * Whether a day's budget runs past midnight: the rules keep the group on from one day into the
     * next for less than a whole day, so the window, and the budget with it, does not start over
     * at midnight. What someone who reads "per day" is told about where it applies.
     */
    fun runsPastMidnight(rules: Collection<FeatureScheduleRule>): Boolean {
        if (rules.isEmpty()) return false
        // the rules know weekdays, not dates, so any week will do
        val monday = LocalDate.of(2024, 1, 1)
        return (0L until 7L).any { day ->
            val midnight = monday.plusDays(day).atStartOfDay()
            startOf(rules, BudgetPeriod.DAY, midnight.plusSeconds(1)).isBefore(midnight)
        }
    }

    /**
     * The next moment after [now] at which the window changes, or null when it never does within
     * a week, which no rule can express. Windows of a few [hours] also change where the day's does.
     */
    fun nextChangeAfter(
        rules: Collection<FeatureScheduleRule>, period: BudgetPeriod, now: LocalDateTime, hours: Int = 1
    ): LocalDateTime? {
        if (period == BudgetPeriod.HOUR) {
            val next = startOf(rules, period, now, hours).plusHours(hours.coerceAtLeast(1).toLong())
            if (hours <= 1) return next
            return listOfNotNull(next, nextChangeAfter(rules, BudgetPeriod.DAY, now)).min()
        }
        val midnight = now.toLocalDate().plusDays(1).atStartOfDay()
        return listOfNotNull(rules.nextTransitionAfter(now), midnight).min()
    }

    /**
     * Whether a day's window from [start] is the one before the one from [storedStart]: the time
     * zone led back over midnight, and what was used goes along into the day before. Anything
     * further off is a clock that was wrong.
     */
    fun ledBackOverMidnight(start: LocalDateTime, storedStart: LocalDateTime): Boolean =
        start.toLocalDate() == storedStart.toLocalDate().minusDays(1)

    /**
     * Whether the day after [storedStart]'s is the one that was left when the time zone led back
     * at [ledBackAtMs], so that crossing the border to and fro hands out no second budget. A day
     * that begins ([startMs]) only after that moment is a new one, wherever it is spent.
     */
    fun isSameDayAgain(
        start: LocalDateTime, storedStart: LocalDateTime, startMs: Long, ledBackAtMs: Long
    ): Boolean = start.toLocalDate() == storedStart.toLocalDate().plusDays(1) && startMs <= ledBackAtMs

    /**
     * When this rule's current stretch of activity began, or null while it is not active. An
     * all-day rule (equal times) began at midnight.
     */
    private fun FeatureScheduleRule.startOfActiveStretch(now: LocalDateTime): LocalDateTime? {
        if (!isActive(now)) return null
        val today = now.toLocalDate()
        if (start == end) return today.atStartOfDay()
        val spansMidnight = end.isBefore(start)
        return if (spansMidnight && now.toLocalTime().isBefore(end)) {
            today.minusDays(1).atTime(start)
        } else {
            today.atTime(start)
        }
    }
}
