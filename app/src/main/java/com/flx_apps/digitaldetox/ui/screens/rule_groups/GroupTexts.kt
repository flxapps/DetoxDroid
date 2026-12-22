package com.flx_apps.digitaldetox.ui.screens.rule_groups

import android.content.Context
import android.icu.text.ListFormatter
import androidx.annotation.ColorRes
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.SwipeVertical
import androidx.compose.ui.graphics.vector.ImageVector
import com.flx_apps.digitaldetox.DetoxDroidApplication
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.feature_types.AppExceptionListType
import com.flx_apps.digitaldetox.feature_types.FeatureScheduleRule
import com.flx_apps.digitaldetox.feature_types.SupportsAppExceptionsFeature
import com.flx_apps.digitaldetox.rules.BudgetPeriod
import com.flx_apps.digitaldetox.rules.RuleGroup
import com.flx_apps.digitaldetox.rules.Step
import com.flx_apps.digitaldetox.ui.screens.schedule.dayRangesText
import com.flx_apps.digitaldetox.util.TimeOfDay
import com.flx_apps.digitaldetox.util.appLabel
import com.flx_apps.digitaldetox.util.textLocale
import com.flx_apps.digitaldetox.util.toHrMinString
import com.flx_apps.digitaldetox.websites.Websites
import java.time.DayOfWeek
import java.time.LocalTime
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/** How a step is named and drawn wherever the groups show it. */
val Step.titleRes: Int
    @StringRes get() = when (this) {
        Step.WAIT -> R.string.ruleGroups_step_wait
        Step.GRAY -> R.string.ruleGroups_step_gray
        Step.SCROLL_BREAK -> R.string.ruleGroups_step_scrollBreak
        Step.LOCK -> R.string.ruleGroups_step_lock
    }

val Step.icon: ImageVector
    get() = when (this) {
        Step.WAIT -> Icons.Default.HourglassTop
        Step.GRAY -> Icons.Default.Contrast
        Step.SCROLL_BREAK -> Icons.Default.SwipeVertical
        Step.LOCK -> Icons.Default.Lock
    }

/** The color each step has throughout the app, the usage statistics' badges included. */
val Step.colorRes: Int
    @ColorRes get() = when (this) {
        Step.WAIT -> R.color.yellow
        Step.GRAY -> R.color.purple
        Step.SCROLL_BREAK -> R.color.orange
        Step.LOCK -> R.color.pink
    }

/**
 * The words the groups are described in: what a group covers, how much it allows, when, and what
 * happens, in the form each screen needs. Everything here reads the group as it is, so the
 * screens stay in step with each other.
 */
object GroupTexts {
    /** How many named apps are spelled out before the rest become "and 3 more". */
    private const val NAMED_APPS = 3

    /** How many websites are named before they become "4 websites". */
    private const val NAMED_SITES = 2

    /** A group without a name, which the setup allows. */
    fun name(context: Context, group: RuleGroup): String =
        group.name.ifBlank { context.getString(R.string.ruleGroups_unnamed) }

    /**
     * What a group covers (or another list of apps and websites, like the brake's own), as the
     * subject of a sentence: "Instagram, TikTok and 4 websites", "All apps except Camera and Maps",
     * "Every app and website". Null when the list is empty.
     * @return the text and how many things it names, for the verb that follows it: a group of
     * everything-but counts as many
     */
    fun scope(context: Context, list: SupportsAppExceptionsFeature): Pair<String, Int>? {
        val apps = Websites.appsOf(list.appExceptions).filter { context.isInstalled(it) }
        val websites = Websites.websitesOf(list.appExceptions)
        val appNames = apps.map { context.appLabel(it) }.sortedBy { it.lowercase(Locale.getDefault()) }
        val allApps = list.appExceptionListType == AppExceptionListType.NOT_LIST
        val allWebsites = list.websiteListType == AppExceptionListType.NOT_LIST
        // a group of all apps but a few covers the browsers anyway, so sites it lists on top add
        // nothing to its subject and would read as if they were left out with the apps
        val siteNames = if (allApps && !allWebsites) emptyList() else websiteNames(context, websites)
        // a short list reads as one: "Instagram, TikTok, reddit.com and x.com", or with many sites
        // "Instagram, TikTok and 4 websites". A long one names a few apps, counts the rest, and
        // adds the websites after that. Either way no "and" meets another.
        val websitesText = when {
            siteNames.isEmpty() -> null
            siteNames.size <= NAMED_SITES -> joinNatural(siteNames)
            else -> context.resources.getQuantityString(
                R.plurals.websites_count_sites, siteNames.size, siteNames.size
            )
        }
        val listedText = when {
            appNames.isEmpty() -> websitesText
            appNames.size <= NAMED_APPS && siteNames.size <= NAMED_SITES -> joinNatural(appNames + siteNames)
            appNames.size <= NAMED_APPS -> joinNatural(appNames + listOfNotNull(websitesText))
            websitesText == null -> namedList(context, appNames)
            else -> context.getString(
                R.string.ruleGroups_scope_plusWebsites, namedList(context, appNames), websitesText
            )
        }
        val listed = listOfNotNull(listedText)
        return when {
            allApps && listed.isEmpty() -> context.getString(
                if (allWebsites) R.string.ruleGroups_scope_everything else R.string.ruleGroups_scope_allApps
            ) to 2

            allApps -> context.getString(R.string.ruleGroups_scope_allExcept, listedText) to 2
            listed.isEmpty() && allWebsites -> context.getString(R.string.ruleGroups_scope_allWebsites) to 2
            listed.isEmpty() -> null
            allWebsites -> context.getString(
                R.string.ruleGroups_scope_andAllWebsites, listedText
            ) to 2

            else -> listedText.orEmpty() to apps.size + websites.size
        }
    }

    /** "Instagram, TikTok and 3 more apps": the first few names, then a count. */
    private fun namedList(context: Context, names: List<String>): String {
        if (names.size <= NAMED_APPS) return joinNatural(names)
        val shown = names.take(NAMED_APPS - 1)
        val more = names.size - shown.size
        return context.resources.getQuantityString(
            R.plurals.ruleGroups_scope_moreApps, more, shown.joinToString(", "), more
        )
    }

    /** The websites as the user reads them, "reddit.com", "youtube.com/shorts", sorted. */
    private fun websiteNames(context: Context, websites: Set<String>): List<String> =
        websites.map { Websites.displayName(context, it) }.sorted()

    /** "30 minutes per day", "20 minutes every 3 hours", null without a budget. */
    fun budget(context: Context, group: RuleGroup): String? {
        if (!group.hasBudget) return null
        val amount = duration(context, group.budgetMs)
        return when (group.budgetPeriod) {
            BudgetPeriod.DAY -> context.getString(R.string.ruleGroups_budget_perDay, amount)
            BudgetPeriod.HOUR -> context.resources.getQuantityString(
                R.plurals.ruleGroups_budget_perHours, group.budgetHours, amount, group.budgetHours
            )
        }
    }

    /**
     * When the group counts, as the tail of a sentence: "on weekdays from 10:00 to 22:00", "every
     * day from 22:00 to 07:00", "on weekends". Null without a schedule.
     */
    fun schedule(context: Context, rules: Collection<FeatureScheduleRule>): String? {
        if (rules.isEmpty() || rules.singleOrNull()?.isAlways() == true) return null
        if (rules.size > 1) {
            return context.resources.getQuantityString(
                R.plurals.ruleGroups_schedule_windows, rules.size, rules.size
            )
        }
        val rule = rules.first()
        val days = daysPhrase(context, rule.daysOfWeek)
        if (rule.start == rule.end) return days
        val formatter = TimeOfDay.formatter(context)
        return context.getString(
            R.string.ruleGroups_schedule_window,
            days, formatter.format(rule.start), formatter.format(rule.end)
        )
    }

    /** "every day", "on weekdays", "on weekends", "on Mon, Wed and Fri". */
    fun daysPhrase(context: Context, days: List<DayOfWeek>): String {
        val set = days.toSet()
        val weekend = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
        return when {
            set.isEmpty() || set.size == 7 -> context.getString(R.string.ruleGroups_schedule_everyDay)
            set == DayOfWeek.entries.toSet() - weekend ->
                context.getString(R.string.ruleGroups_schedule_weekdays)

            set == weekend -> context.getString(R.string.ruleGroups_schedule_weekends)
            else -> context.getString(
                R.string.ruleGroups_schedule_onDays, dayRangesText(set, context.textLocale())
            )
        }
    }

    /** "Weekdays, 10:00 to 22:00" for a card line, "Always" without a schedule. */
    fun scheduleShort(context: Context, rules: Collection<FeatureScheduleRule>): String {
        if (rules.isEmpty() || rules.singleOrNull()?.isAlways() == true) {
            return context.getString(R.string.ruleGroups_schedule_always)
        }
        if (rules.size > 1) {
            return context.resources.getQuantityString(
                R.plurals.ruleGroups_schedule_windowsShort, rules.size, rules.size
            )
        }
        val rule = rules.first()
        val days = daysPhrase(context, rule.daysOfWeek).replaceFirstChar { it.titlecase(context.textLocale()) }
        if (rule.start == rule.end) return days
        val formatter = TimeOfDay.formatter(context)
        return context.getString(
            R.string.ruleGroups_schedule_windowShort,
            days, formatter.format(rule.start), formatter.format(rule.end)
        )
    }

    /** Every day, all day: a rule that says what no rule says. */
    private fun FeatureScheduleRule.isAlways(): Boolean =
        start == end && (daysOfWeek.isEmpty() || daysOfWeek.toSet().size == 7)

    /**
     * What the lock step's row says while it is on with a budget: when the lock takes hold and
     * how long it stays, which depends on what ends the budget's window.
     */
    fun lockOn(
        context: Context, budgetMs: Long, period: BudgetPeriod, scheduled: Boolean, hours: Int = 1
    ): String = when {
        period == BudgetPeriod.HOUR -> context.resources.getQuantityString(
            R.plurals.ruleGroups_step_lock_on_hours, hours, minutes(context, budgetMs), hours
        )

        else -> context.getString(
            if (scheduled) R.string.ruleGroups_step_lock_on else R.string.ruleGroups_step_lock_on_day,
            minutes(context, budgetMs)
        )
    }

    /**
     * The step of [group] that holds its apps, or with [isWebsite] its websites, back hardest, or
     * null for a group without a step for them. What a chip for the group is colored by.
     */
    fun strongestStep(group: RuleGroup, isWebsite: Boolean): Step? =
        listOf(Step.LOCK, Step.GRAY, Step.SCROLL_BREAK, Step.WAIT).firstOrNull { step ->
            group.hasStep(step) &&
                    (isWebsite || group.canHoldBackApps || step != Step.LOCK && step != Step.WAIT)
        }

    /** [name] in the quotation marks of the user's language, for a step named mid-sentence. */
    fun quoted(context: Context, name: String): String =
        context.getString(R.string.ruleGroups_quotedName, name)

    /** "10 s", "5 min": a step's value as a short amount. */
    fun seconds(context: Context, ms: Long): String =
        context.getString(R.string.duration_seconds_short, (ms / 1000L).toInt())

    fun minutes(context: Context, ms: Long): String = duration(context, ms)

    /**
     * "45 min", "1 h", "1 h 30 min": a budget or a threshold, whole minutes, without a "0 min"
     * behind full hours.
     */
    fun duration(context: Context, ms: Long): String {
        val minutes = ms.milliseconds.inWholeMinutes
        return when {
            minutes >= 60 && minutes % 60 == 0L -> context.getString(R.string.duration_hours, minutes / 60)
            else -> minutes.minutes.toHrMinString(context)
        }
    }

    /** The time of day [time] as the user reads it. */
    fun time(time: LocalTime): String = TimeOfDay.format(time)

    /** "A, B and C" in the language of the sentence it goes into, see [textLocale]. */
    fun joinNatural(items: List<String>): String = when (items.size) {
        0 -> ""
        1 -> items.first()
        else -> ListFormatter.getInstance(DetoxDroidApplication.appContext.textLocale()).format(items)
    }

    /** Whether [packageName] is still installed; the lists outlive the apps they name. */
    private fun Context.isInstalled(packageName: String): Boolean =
        runCatching { packageManager.getApplicationInfo(packageName, 0) }.isSuccess
}
