package com.flx_apps.digitaldetox.rules

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.flx_apps.digitaldetox.data.DataStoreProperty
import com.flx_apps.digitaldetox.data.DataStorePropertyTransformer
import com.flx_apps.digitaldetox.feature_types.AppExceptionListType
import com.flx_apps.digitaldetox.feature_types.Feature
import com.flx_apps.digitaldetox.feature_types.SupportsAppExceptionsFeature
import com.flx_apps.digitaldetox.feature_types.SupportsScheduleFeature
import com.flx_apps.digitaldetox.features.BreakDoomScrollingFeature
import com.flx_apps.digitaldetox.features.DisableAppsFeature
import com.flx_apps.digitaldetox.features.GrayscaleAppsFeature
import com.flx_apps.digitaldetox.util.RulesClock
import com.flx_apps.digitaldetox.websites.Websites
import java.time.LocalDateTime

/** The id of a [RuleGroup], see [RuleGroups.isGroupId]. It prefixes every key the group stores. */
typealias GroupId = String

/** What a group's budget is counted against. */
enum class BudgetPeriod {
    /** From the moment the group's window opens, or from midnight without a schedule. */
    DAY,

    /** From every full hour, or every few hours, see [RuleGroup.budgetHours]. */
    HOUR
}

/**
 * What a group does to its apps and websites, in the order the steps take hold. Each step is run
 * by one of the features, which the group screen reaches for the parts that are about the phone
 * rather than about the group.
 */
enum class Step(val feature: Feature) {
    /** Every open waits first, see [RuleGroup.waitBeforeOpeningMs]. */
    WAIT(DisableAppsFeature),

    /** The apps lose their color, from the start or once part of the budget is used. */
    GRAY(GrayscaleAppsFeature),

    /** Sustained scrolling gets a break screen, see [RuleGroup.scrollBreakAfterMs]. */
    SCROLL_BREAK(BreakDoomScrollingFeature),

    /** The apps are kept out of reach once the budget is used, or always without one. */
    LOCK(DisableAppsFeature),
}

/**
 * What a running brake does to the apps and websites of a group, from the mildest up. An app that
 * several groups cover gets the strictest of theirs.
 */
enum class BrakeMode {
    /** The group runs as it does without a brake. */
    AS_USUAL,

    /**
     * Gray from the first minute and the scroll break at its strictest, whatever the schedule.
     * The lock and the wait keep to the schedule and the budget.
     */
    GRAY,

    /** Kept out of reach for the whole brake, see [RuleGroup.canHoldBackApps]. */
    LOCK,
}

/**
 * A rule the user wrote: these apps and websites, at these times, get this much, and this is what
 * happens to them. The apps, websites and times are the same lists the features used to carry on
 * their own, so the screens that edit them work on a group as they did on a feature. The budget and
 * the steps are the group's own.
 *
 * Several groups can cover the same app. Each counts its own time, and for every step the
 * strictest group wins, see [Rules].
 */
class RuleGroup internal constructor(val id: GroupId) :
    SupportsAppExceptionsFeature by SupportsAppExceptionsFeature.Impl(
        id, defaultExceptionListType = AppExceptionListType.ONLY_LIST
    ),
    SupportsScheduleFeature by SupportsScheduleFeature.Impl(id) {

    companion object {
        /** [budgetMs] without a limit. */
        const val NO_BUDGET = -1L

        /** [grayAfterMs] or [scrollBreakAfterMs] for a step that is off. */
        const val STEP_OFF = -1L

        /**
         * Where gray starts when the step is switched on: two thirds into the budget, on a grid of
         * five minutes, so the gray stretch shows before a lock at the end; from the start without
         * a budget.
         */
        fun defaultGrayAfterMs(budgetMs: Long): Long {
            if (budgetMs <= 0L) return 0L
            val fiveMinutes = 5 * 60_000L
            return (budgetMs * 2 / 3 / fiveMinutes * fiveMinutes).coerceIn(0L, budgetMs)
        }
    }

    var name: String by DataStoreProperty(stringPreferencesKey("${id}_name"), "")

    /** A group that is off keeps everything it was told and does nothing. */
    var isEnabled: Boolean by DataStoreProperty(booleanPreferencesKey("${id}_isActivated"), true)

    /**
     * How long the group's apps and websites may be used per [budgetPeriod], together, or
     * [NO_BUDGET]. What happens when it is used up is up to the steps.
     */
    var budgetMs: Long by DataStoreProperty(longPreferencesKey("${id}_budgetMs"), NO_BUDGET)

    var budgetPeriod: BudgetPeriod by DataStoreProperty(
        stringPreferencesKey("${id}_budgetPeriod"),
        BudgetPeriod.DAY,
        dataTransformer = DataStorePropertyTransformer.EnumStorePropertyTransformer(
            BudgetPeriod::class.java
        )
    )

    /** With [BudgetPeriod.HOUR], how many hours a window lasts, one of [BudgetWindow.HOURS]. */
    var budgetHours: Int by DataStoreProperty(intPreferencesKey("${id}_budgetHours"), 1)

    /** How long each open of a listed app waits before it goes through, 0 for no wait. */
    var waitBeforeOpeningMs: Long by DataStoreProperty(longPreferencesKey("${id}_waitMs"), 0L)

    /**
     * After how much of the budget the apps turn gray: 0 from the first minute, [STEP_OFF] never.
     * Without a budget it is either of those two.
     */
    var grayAfterMs: Long by DataStoreProperty(longPreferencesKey("${id}_grayAfterMs"), STEP_OFF)

    /** After how long of sustained scrolling the break screen shows, [STEP_OFF] for never. */
    var scrollBreakAfterMs: Long by DataStoreProperty(
        longPreferencesKey("${id}_scrollBreakAfterMs"), STEP_OFF
    )

    /** Whether the apps are kept out of reach once the budget is used, or always without one. */
    var locks: Boolean by DataStoreProperty(booleanPreferencesKey("${id}_locks"), false)

    /** The [brakeMode] the user picked, blank while they have not. */
    private var brakeModePicked: String by DataStoreProperty(stringPreferencesKey("${id}_brakeMode"), "")

    /**
     * What a running brake does to the group. Until the user picks, it follows the steps: a group
     * that locks is locked, every other one turns gray. Only a group that can hold back its apps
     * is ever locked.
     */
    var brakeMode: BrakeMode
        get() {
            val mode = BrakeMode.entries.firstOrNull { it.name == brakeModePicked }
                ?: if (locks) BrakeMode.LOCK else BrakeMode.GRAY
            return if (mode == BrakeMode.LOCK && !canHoldBackApps) BrakeMode.GRAY else mode
        }
        set(value) {
            brakeModePicked = value.name
        }

    /**
     * Whether apps installed from now on join the group by themselves, see [NewApps]. Only a
     * group of selected apps has a use for it, every other one covers a new app anyway.
     */
    var addsNewApps: Boolean by DataStoreProperty(booleanPreferencesKey("${id}_addsNewApps"), false)

    /**
     * The user apps [NewApps] has shown this group, by package: one outside of them is new to it.
     * Empty until the group has seen the apps of this phone.
     */
    var knownApps: Set<String> by DataStoreProperty(
        stringSetPreferencesKey("${id}_knownApps"), emptySet()
    )

    val hasBudget: Boolean get() = budgetMs > 0L

    val waits: Boolean get() = waitBeforeOpeningMs > 0L

    val grays: Boolean get() = grayAfterMs >= 0L

    /** Gray from the first minute, rather than once part of the budget is used. */
    val graysFromStart: Boolean get() = grayAfterMs == 0L

    val breaksScrolling: Boolean get() = scrollBreakAfterMs > 0L

    /**
     * Whether the lock and the wait reach the group's apps. Only a group of selected apps can hold
     * them back: "every app except a few" would put a block screen over the dialer and the
     * settings. Its websites are held back either way, a browser kept to a few sites is a browser
     * one can still use.
     */
    val canHoldBackApps: Boolean get() = appExceptionListType == AppExceptionListType.ONLY_LIST

    /** Whether the group has websites a lock or a wait can reach: listed ones, or all but a few. */
    val reachesWebsites: Boolean
        get() = websiteListType == AppExceptionListType.NOT_LIST ||
                appExceptions.any(Websites::isWebsite)

    fun hasStep(step: Step): Boolean = when (step) {
        Step.WAIT -> waits
        Step.GRAY -> grays
        Step.SCROLL_BREAK -> breaksScrolling
        Step.LOCK -> locks
    }

    /** The steps that are on, in the order they take hold. */
    val steps: List<Step> get() = Step.entries.filter(::hasStep)

    /**
     * The steps that are on but never get a turn, because the lock comes first: without a budget
     * it holds from the first minute, and a gray step that starts where the lock does never
     * shows. Websites do not count here, a group that cannot hold back its apps has no lock on
     * them.
     */
    val idleSteps: List<Step>
        get() = when {
            !locks || !canHoldBackApps -> emptyList()
            !hasBudget -> steps.filter { it != Step.LOCK }
            grays && !graysFromStart && grayAfterMs >= budgetMs -> listOf(Step.GRAY)
            else -> emptyList()
        }

    /** Whether any of the group's steps is run by [feature]. */
    fun usesFeature(feature: Feature): Boolean = steps.any { it.feature == feature }

    /**
     * Writes this group's rule into [other]: the apps and websites, the times, the budget, the
     * steps and whether it is on. The name and the time used so far stay [other]'s own.
     */
    internal fun copyRuleTo(other: RuleGroup) {
        other.appExceptions = appExceptions
        other.appExceptionListType = appExceptionListType
        other.websiteListType = websiteListType
        other.scheduleRules = scheduleRules
        other.isEnabled = isEnabled
        other.budgetMs = budgetMs
        other.budgetPeriod = budgetPeriod
        other.budgetHours = budgetHours
        other.waitBeforeOpeningMs = waitBeforeOpeningMs
        other.grayAfterMs = grayAfterMs
        other.scrollBreakAfterMs = scrollBreakAfterMs
        other.locks = locks
        other.brakeModePicked = brakeModePicked
        other.addsNewApps = addsNewApps
        other.knownApps = knownApps
    }

    /**
     * Whether the group counts right now: switched on and inside its schedule. What a running
     * brake does on top is up to [brakeMode].
     */
    fun isActiveAt(atDateTime: LocalDateTime = RulesClock.now()): Boolean =
        isEnabled && isScheduled(atDateTime)

    /**
     * Puts the fields back into the shape the rest of the app relies on: a gray threshold is a
     * point inside the budget, without a budget gray means from the start, and only a group of
     * selected apps takes in new ones.
     */
    fun normalize() {
        if (addsNewApps && !canHoldBackApps) {
            // under "all apps except" a new app would join the ones the group spares
            addsNewApps = false
            knownApps = emptySet()
        }
        if (budgetMs <= 0L && budgetMs != NO_BUDGET) budgetMs = NO_BUDGET
        if (grayAfterMs > 0L) {
            val grayAfter = if (hasBudget) grayAfterMs.coerceAtMost(budgetMs) else 0L
            // a write only where something changes: every assignment reaches the store
            if (grayAfter != grayAfterMs) grayAfterMs = grayAfter
        }
        if (waitBeforeOpeningMs < 0L) waitBeforeOpeningMs = 0L
        if (budgetHours !in BudgetWindow.HOURS) budgetHours = 1
    }
}
