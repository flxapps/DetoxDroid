package com.flx_apps.digitaldetox.rules

import com.flx_apps.digitaldetox.feature_types.FeatureScheduleRule
import com.flx_apps.digitaldetox.feature_types.isScheduled
import com.flx_apps.digitaldetox.feature_types.nextTransitionAfter
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/**
 * Looks ahead for a lock: when a group that lets something through for now is going to hold it
 * back if it stays in front, and when a budget starts over. Arithmetic on the rules and on what is
 * left of a budget, so it can be checked without a phone.
 */
object LockForecast {
    /**
     * [group]'s lock takes hold at [at].
     * @param window what tells this lock from the group's next one: when the budget that runs out
     * starts over, or for a group that locks from its first minute the opening itself
     * @param entry what of the group's lists it locks: a website entry, or the app, null where the
     * caller has not said
     */
    data class Upcoming(
        val group: RuleGroup, val at: LocalDateTime, val window: LocalDateTime?, val entry: String? = null
    )

    /**
     * The lock [group] puts on something that stays in front from [now], with [leftMs] of its
     * budget to go, or null when the budget does not run out this time, see [budgetRunsOutAt].
     */
    fun onBudget(group: RuleGroup, leftMs: Long, now: LocalDateTime): Upcoming? {
        val at = budgetRunsOutAt(
            group.scheduleRules, group.budgetPeriod, leftMs, now, group.budgetHours
        ) ?: return null
        return Upcoming(group, at, nextBudgetWindow(group, now))
    }

    /**
     * The lock [group] puts on everything it covers when its schedule next opens, for a group
     * that locks without a budget and is outside its schedule at [now]. Null when it never opens.
     */
    fun onOpening(group: RuleGroup, now: LocalDateTime): Upcoming? =
        opensAt(group.scheduleRules, now)?.let { Upcoming(group, it, it) }

    /**
     * When [group]'s budget starts over with nothing used, null without a budget or when it never
     * does.
     */
    fun nextBudgetWindow(group: RuleGroup, now: LocalDateTime): LocalDateTime? =
        if (group.hasBudget) {
            nextBudgetWindow(group.scheduleRules, group.budgetPeriod, now, group.budgetHours)
        } else {
            null
        }

    /**
     * When a budget with [leftMs] to go is used up by something that stays in front from [now],
     * or null when it does not get that far: the budget starts over first, or the schedule closes
     * and takes the lock with it. [hours] is how long an hourly window lasts.
     */
    fun budgetRunsOutAt(
        rules: Collection<FeatureScheduleRule>,
        period: BudgetPeriod,
        leftMs: Long,
        now: LocalDateTime,
        hours: Int = 1,
    ): LocalDateTime? {
        val at = now.plus(leftMs, ChronoUnit.MILLIS)
        val over = listOfNotNull(nextBudgetWindow(rules, period, now, hours), closesAt(rules, now)).minOrNull()
        return at.takeIf { over == null || it.isBefore(over) }
    }

    /** When [rules] that are off at [now] next switch on. Null while they are on, or if never. */
    fun opensAt(rules: Collection<FeatureScheduleRule>, now: LocalDateTime): LocalDateTime? =
        if (rules.isScheduled(now)) null else nextScheduleChange(rules, now)

    /** When [rules] that are on at [now] next switch off. Null while they are off, or if never. */
    fun closesAt(rules: Collection<FeatureScheduleRule>, now: LocalDateTime): LocalDateTime? =
        if (rules.isScheduled(now)) nextScheduleChange(rules, now) else null

    /**
     * The next moment after [now] at which [rules] go from on to off or back. Not every boundary
     * [nextTransitionAfter] names is one: a rule for weekdays has its times on a Sunday too, and
     * one rule can end while another is still on.
     */
    private fun nextScheduleChange(
        rules: Collection<FeatureScheduleRule>, now: LocalDateTime
    ): LocalDateTime? {
        val on = rules.isScheduled(now)
        val horizon = now.plusWeeks(1)
        var at = now
        while (true) {
            val next = rules.nextTransitionAfter(at)?.takeIf { !it.isAfter(horizon) } ?: return null
            if (rules.isScheduled(next) != on) return next
            at = next
        }
    }

    /**
     * The window does not change at every moment [BudgetWindow.nextChangeAfter] names (a day's
     * budget whose schedule runs past midnight goes on across it), so each one is checked.
     */
    private fun nextBudgetWindow(
        rules: Collection<FeatureScheduleRule>, period: BudgetPeriod, now: LocalDateTime, hours: Int
    ): LocalDateTime? {
        val current = BudgetWindow.startOf(rules, period, now, hours)
        var at = now
        repeat(MAX_WINDOW_CANDIDATES) {
            val next = BudgetWindow.nextChangeAfter(rules, period, at, hours) ?: return null
            if (BudgetWindow.startOf(rules, period, next, hours) != current) return next
            at = next
        }
        return null
    }

    /** Enough for every boundary of a week of rules, which then repeat. */
    private const val MAX_WINDOW_CANDIDATES = 64
}
