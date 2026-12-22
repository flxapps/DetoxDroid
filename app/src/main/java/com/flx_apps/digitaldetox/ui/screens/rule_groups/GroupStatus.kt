package com.flx_apps.digitaldetox.ui.screens.rule_groups

import android.content.Context
import androidx.annotation.ColorRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SwipeVertical
import androidx.compose.ui.graphics.vector.ImageVector
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.features.EmergencyBrakeFeature
import com.flx_apps.digitaldetox.rules.BrakeMode
import com.flx_apps.digitaldetox.rules.BudgetWindow
import com.flx_apps.digitaldetox.rules.GroupBudgets
import com.flx_apps.digitaldetox.rules.RuleGroup
import com.flx_apps.digitaldetox.ui.screens.schedule.ScheduleStatus
import com.flx_apps.digitaldetox.ui.screens.schedule.momentText
import com.flx_apps.digitaldetox.ui.screens.schedule.scheduleStatus
import com.flx_apps.digitaldetox.ui.theme.BrandTone
import com.flx_apps.digitaldetox.util.RulesClock
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * What a group is doing right now, for the chip on its card: off, off until its window opens,
 * how much is left, or what its steps do while it has no budget.
 * @param strong whether the chip stands out: something is being held back right now
 * @param colorRes the color of what is being held back, see [BrandTone]; null for the theme's own
 */
class GroupStatus(
    val text: String,
    val icon: ImageVector?,
    val strong: Boolean,
    @ColorRes val colorRes: Int? = null,
) {
    companion object {
        fun of(context: Context, group: RuleGroup, now: LocalDateTime = RulesClock.now()): GroupStatus {
            if (!group.isEnabled) {
                return GroupStatus(context.getString(R.string.state_off), Icons.Default.PauseCircle, false)
            }
            // a brake that locks or grays the group does so whatever its schedule says
            if (EmergencyBrakeFeature.isBraking() && group.brakeMode != BrakeMode.AS_USUAL) {
                val icon = if (group.brakeMode == BrakeMode.LOCK) Icons.Default.Lock else Icons.Default.Contrast
                return GroupStatus(
                    context.getString(R.string.feature_brake_shortcut), icon, true, R.color.blue
                )
            }
            if (!group.isActiveAt(now)) {
                val until = (scheduleStatus(group.scheduleRules, now) as? ScheduleStatus.InactiveUntil)?.until
                val text = if (until != null) {
                    context.getString(
                        R.string.ruleGroups_status_offUntil, momentText(until, now, Locale.getDefault())
                    )
                } else {
                    context.getString(R.string.state_off)
                }
                return GroupStatus(text, Icons.Default.Schedule, false)
            }
            if (group.hasBudget) {
                val leftMs = GroupBudgets.leftMs(group) ?: 0L
                if (leftMs > 0L) {
                    val leftMinutes = (leftMs + 59_999L) / 60_000L
                    val grayReached = GroupBudgets.isGrayReached(group)
                    return GroupStatus(
                        context.getString(R.string.today_budget_left, GroupTexts.duration(context, leftMinutes * 60_000L)),
                        if (grayReached) Icons.Default.Contrast else null,
                        strong = grayReached,
                        colorRes = if (grayReached) R.color.purple else null
                    )
                }
                return when {
                    group.locks && group.canHoldBackApps -> locked(context, group, now)

                    group.grays -> GroupStatus(
                        context.getString(R.string.ruleGroups_status_gray), Icons.Default.Contrast, true, R.color.purple
                    )

                    else -> GroupStatus(context.getString(R.string.ruleGroups_status_usedUp), null, false)
                }
            }
            return when {
                group.locks && group.canHoldBackApps -> locked(context, group, now)

                group.grays -> GroupStatus(
                    context.getString(R.string.ruleGroups_status_gray), Icons.Default.Contrast, true, R.color.purple
                )

                group.waits -> GroupStatus(
                    context.getString(
                        R.string.ruleGroups_status_wait, GroupTexts.seconds(context, group.waitBeforeOpeningMs)
                    ),
                    Icons.Default.HourglassTop, true, R.color.yellow
                )

                group.breaksScrolling -> GroupStatus(
                    context.getString(R.string.ruleGroups_status_scrollBreaks), Icons.Default.SwipeVertical, true,
                    R.color.orange
                )

                else -> GroupStatus(context.getString(R.string.ruleGroups_status_noSteps), null, false)
            }
        }

        /** "Locked", and until when, as far as that is known. */
        private fun locked(context: Context, group: RuleGroup, now: LocalDateTime): GroupStatus {
            val text = lockLiftsAt(group, now)?.let {
                context.getString(R.string.ruleGroups_status_lockedUntil, liftText(context, it, now))
            } ?: context.getString(R.string.ruleGroups_status_locked)
            return GroupStatus(text, Icons.Default.Lock, true, R.color.pink)
        }

        /**
         * When [group] stops keeping its apps locked, or null when nothing ahead lifts it: a lock
         * without a budget and a schedule that never closes. Its own lock lifts when its schedule
         * closes or, with its budget used up, when the budget's next window begins; a lock the brake
         * put on lifts with the brake, unless the group's own holds on past it.
         */
        fun lockLiftsAt(group: RuleGroup, now: LocalDateTime = RulesClock.now()): LocalDateTime? {
            val ownLock = group.locks && group.isActiveAt(now) &&
                    (!group.hasBudget || GroupBudgets.isExhausted(group))
            val ownLift = if (ownLock) {
                val scheduleEnd = (scheduleStatus(group.scheduleRules, now) as? ScheduleStatus.ActiveUntil)?.until
                listOfNotNull(scheduleEnd, nextBudgetWindow(group, now)).minOrNull()
            } else {
                null
            }
            if (!EmergencyBrakeFeature.isBraking() || group.brakeMode != BrakeMode.LOCK) return ownLift
            val brakeEnd = now.plus(EmergencyBrakeFeature.remainingMs(), ChronoUnit.MILLIS)
            if (!ownLock) return brakeEnd
            return ownLift?.let { maxOf(it, brakeEnd) }
        }

        /**
         * When [group]'s budget starts over with nothing used, null without a budget. The window
         * does not change at every moment [BudgetWindow.nextChangeAfter] names (a day's budget whose
         * schedule runs past midnight goes on across it), so each one is checked.
         */
        private fun nextBudgetWindow(group: RuleGroup, now: LocalDateTime): LocalDateTime? {
            if (!group.hasBudget) return null
            val rules = group.scheduleRules
            val current = BudgetWindow.startOf(rules, group.budgetPeriod, now)
            var at = now
            repeat(MAX_WINDOW_CANDIDATES) {
                val next = BudgetWindow.nextChangeAfter(rules, group.budgetPeriod, at) ?: return null
                if (BudgetWindow.startOf(rules, group.budgetPeriod, next) != current) return next
                at = next
            }
            return null
        }

        /** Enough for every boundary of a week of rules, which then repeat. */
        private const val MAX_WINDOW_CANDIDATES = 64

        /** A moment a lock lifts at, as the tail of "until …": "18:00", "Tue 10:00", "midnight". */
        fun liftText(context: Context, at: LocalDateTime, now: LocalDateTime): String =
            if (at == now.toLocalDate().plusDays(1).atStartOfDay()) {
                context.getString(R.string.feature_disableApps_overlay_midnight)
            } else {
                momentText(at, now, Locale.getDefault())
            }
    }
}
