package com.flx_apps.digitaldetox.rules

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.flx_apps.digitaldetox.DetoxDroidApplication
import com.flx_apps.digitaldetox.feature_types.Feature
import com.flx_apps.digitaldetox.feature_types.NeedsPermissionsFeature
import com.flx_apps.digitaldetox.features.DisableAppsFeature
import com.flx_apps.digitaldetox.features.EmergencyBrakeFeature
import com.flx_apps.digitaldetox.features.FeaturesProvider
import com.flx_apps.digitaldetox.features.GrayscaleAppsFeature
import com.flx_apps.digitaldetox.features.PauseButtonFeature
import com.flx_apps.digitaldetox.system_integration.DetoxDroidAccessibilityService
import com.flx_apps.digitaldetox.system_integration.DetoxDroidState
import com.flx_apps.digitaldetox.system_integration.ScreenTimeSurfaces
import com.flx_apps.digitaldetox.util.RulesClock
import com.flx_apps.digitaldetox.websites.WebPage
import com.flx_apps.digitaldetox.websites.Websites
import com.flx_apps.digitaldetox.workers.ServiceReliabilityScheduler
import timber.log.Timber
import java.time.LocalDateTime

/**
 * Where the groups meet the features. The service tells it what is in front ([onForeground]); the
 * step features ask it what to do with that ([lockDecision], [grayDecision], [scrollBreak]).
 *
 * Several groups can cover one app, and each answer takes all of them into account: an app locks
 * when any covering group locks it, waits for the longest wait, turns gray when any group says so,
 * and gets its scroll break at the shortest time. "Everything else" (a group of all apps but a
 * few) therefore keeps covering an app that is also in a group of its own, which is also exactly
 * what the feature lists did before there were groups.
 */
object Rules {
    /** One group that covers what is in front, and the list entry it covers it under. */
    class Coverage(val group: RuleGroup, val entry: String)

    /**
     * What is in front and who covers it.
     * @param subject what the step features are told is in front: the app, or for a website the
     * most specific entry any group lists it under (or the page's own site under "every website
     * except"). An identity for waits, cooldowns and block screens, nothing more.
     * @param covering the groups whose schedule is open
     * @param closed the groups that cover it too, but are outside their schedule
     * @param braked the groups a running brake makes gray or locks it for, whatever their
     * schedule; none without a brake
     * @param brake what a running brake does to it: the strictest [RuleGroup.brakeMode] of every
     * switched-on group that covers it, or for what no group covers,
     * [EmergencyBrakeFeature.graysOthers]
     */
    class Foreground(
        val app: String,
        val page: WebPage?,
        val subject: String,
        val covering: List<Coverage>,
        val closed: List<Coverage>,
        val braked: List<Coverage>,
        val brake: BrakeMode,
    ) {
        fun groups(): List<RuleGroup> = covering.map { it.group }

        /** Whether it is gray only as one of the apps no group covers, see [brake]. */
        val brakedAsOther: Boolean get() = brake != BrakeMode.AS_USUAL && braked.isEmpty()
    }

    sealed interface LockDecision {
        /** No active group locks or delays this. */
        data object NotCovered : LockDecision

        /** Every open waits [waitMs] first. */
        data class Wait(val waitMs: Long) : LockDecision

        /** It may be used; [exhaustedInMs] says how long until a covering group locks it. */
        data class Open(val exhaustedInMs: Long?) : LockDecision

        /** [group] keeps it out of reach. */
        data class Locked(val group: RuleGroup) : LockDecision
    }

    sealed interface GrayDecision {
        /** No active group turns this gray. */
        data object NotCovered : GrayDecision

        /** In color for now; [grayInMs] says how long until a covering group turns it gray. */
        data class Color(val grayInMs: Long?) : GrayDecision

        data object Gray : GrayDecision
    }

    /** A scroll break after [afterMs] of sustained scrolling, from the strictest covering group. */
    data class ScrollBreak(val afterMs: Long)

    @Volatile
    private var current: Foreground? = null

    /** The app that plays on in a small window over the one in front, see [onPictureInPicture]. */
    @Volatile
    private var pictureInPicture: String? = null

    private val ownPackage: String by lazy { DetoxDroidApplication.appContext.packageName }

    /** What the service last said was in front, or null before the first app switch. */
    val foreground: Foreground? get() = current

    /**
     * Works out who covers [app] showing [page] at [now], without remembering it. A website is
     * matched the way each group's own list sees it, see [Websites.foregroundEntry]. Every
     * switched-on group that covers it has a say in what a running brake does, the ones set to
     * "as usual" included: they keep their apps out of what the brake does to all other apps.
     */
    fun resolve(app: String, page: WebPage?, now: LocalDateTime = RulesClock.now()): Foreground {
        // DetoxDroid holds the settings for everything else: a group that named it would lock the
        // user out of the one place where it can be undone
        if (app == ownPackage) {
            return Foreground(app, page, app, emptyList(), emptyList(), emptyList(), BrakeMode.AS_USUAL)
        }
        val members = RuleGroups.enabled().mapNotNull { group ->
            val entry = if (page != null) {
                Websites.foregroundEntry(group, page) ?: app
            } else {
                app
            }
            if (group.appliesTo(entry)) Coverage(group, entry) else null
        }
        val (covering, closed) = members.partition { it.group.isActiveAt(now) }
        val braking = EmergencyBrakeFeature.isBraking()
        val braked = if (braking) members.filter { it.group.brakeMode != BrakeMode.AS_USUAL } else emptyList()
        val brake = when {
            !braking -> BrakeMode.AS_USUAL
            members.isNotEmpty() -> members.maxOf { it.group.brakeMode }
            EmergencyBrakeFeature.graysOther(app, page) -> BrakeMode.GRAY
            else -> BrakeMode.AS_USUAL
        }
        val subject = if (page != null) {
            // the most specific website entry anyone listed wins over the browser itself
            Websites.bestMatch((covering + braked).map { it.entry }, page) ?: app
        } else {
            app
        }
        return Foreground(app, page, subject, covering, closed, braked, brake)
    }

    /**
     * The service hands over what came to the front. Budgets start and stop counting here, before
     * any feature acts on the answer.
     */
    fun onForeground(app: String, page: WebPage?): Foreground {
        val foreground = resolve(app, page)
        current = foreground
        countBudgets()
        return foreground
    }

    /**
     * [app] plays on in a small window over whatever is in front, or none does. Its groups' time
     * runs as if it filled the screen; a group that covers both counts once.
     */
    fun onPictureInPicture(app: String?) {
        if (app == null && pictureInPicture == null) return
        pictureInPicture = app
        countBudgets()
    }

    private fun countBudgets() {
        val groups = current?.groups().orEmpty() +
                pictureInPicture?.let { resolve(it, null).groups() }.orEmpty()
        GroupBudgets.onForeground(groups.distinctBy { it.id }.filter(::countsThroughPause))
    }

    /**
     * Whether [group]'s budget counts now. A pause suspends the steps, and the time under one is
     * not counted against a budget either, unless a step that hangs on the budget keeps running
     * through it: a lock or a gray-after-a-while whose feature the pause leaves alone would
     * otherwise judge against a count that stands still, for as many pauses as the user takes.
     */
    private fun countsThroughPause(group: RuleGroup): Boolean {
        if (!PauseButtonFeature.isPausing()) return true
        val locksOnBudget = group.locks && !PauseButtonFeature.isFeaturePaused(DisableAppsFeature)
        val graysOnBudget = group.grays && !group.graysFromStart &&
                !PauseButtonFeature.isFeaturePaused(GrayscaleAppsFeature)
        return locksOnBudget || graysOnBudget
    }

    /** A pause began: the budgets it suspends stop, the ones it leaves alone go on. */
    fun onPauseChanged() {
        if (current == null && pictureInPicture == null) return
        countBudgets()
    }

    /**
     * Works out what is in front again for the same app and page, after the brake changed without
     * an app switch. The budgets are left alone: they count by schedule, which a brake does not
     * touch.
     */
    fun refreshForeground() {
        current = current?.let { resolve(it.app, it.page) }
    }

    /** Nothing is in front: the screen went off, DetoxDroid paused or stopped. */
    fun onNothingInFront() {
        current = null
        pictureInPicture = null
        GroupBudgets.stopAll()
    }

    /**
     * The groups covering [subject]. For what is in front that is the last answer; for anything
     * else (a test, a check on an app that is not open) it is worked out as if the app came to the
     * front now.
     */
    fun coverage(subject: String): List<Coverage> = foregroundOf(subject).covering

    /**
     * What a running brake does to [subject], worked out the way [coverage] is: for what is in
     * front from the app and page it was resolved from.
     */
    fun brakeMode(subject: String): BrakeMode = foregroundOf(subject).brake

    /** Whether [subject] is gray only as one of the apps no group covers, see [Foreground.brakedAsOther]. */
    fun brakesAsOther(subject: String): Boolean = foregroundOf(subject).brakedAsOther

    private fun foregroundOf(subject: String): Foreground =
        current?.takeIf { it.subject == subject } ?: resolve(subject, null)

    /**
     * What the lock and the wait make of [subject]. A website is held back by every group that
     * lists it; an app, and a website a group only covers through its browser, by groups that name
     * their apps, see [RuleGroup.canHoldBackApps]. Under a brake a group set to lock holds it back
     * whatever its steps, schedule and budget say.
     */
    fun lockDecision(subject: String): LockDecision {
        lockingGroups(subject).firstOrNull()?.let { return LockDecision.Locked(it) }
        val holding = holdingGroups(foregroundOf(subject))
        val locking = holding.filter { it.locks }
        val waitMs = holding.filter { it.waits }.maxOfOrNull { it.waitBeforeOpeningMs } ?: 0L
        if (waitMs > 0L) return LockDecision.Wait(waitMs)
        if (locking.isEmpty()) return LockDecision.NotCovered
        return LockDecision.Open(locking.mapNotNull { GroupBudgets.leftMs(it) }.minOrNull())
    }

    /**
     * Every group that keeps [subject] locked right now, a brake's first, the way [lockDecision]
     * weighs them.
     */
    fun lockingGroups(subject: String): List<RuleGroup> {
        val foreground = foregroundOf(subject)
        val braked = foreground.braked.filter { it.group.brakeMode == BrakeMode.LOCK }.map { it.group }
        val own = holdingGroups(foreground)
            .filter { it.locks && (!it.hasBudget || GroupBudgets.isExhausted(it)) }
        return (braked + own).distinct()
    }

    /**
     * The groups that will keep [subject] locked at [at] by their schedule alone: the ones that
     * lock without a budget. How much of a budget is left by then nobody knows.
     */
    fun scheduledLocksAt(subject: String, at: LocalDateTime): List<RuleGroup> {
        val foreground = foregroundOf(subject)
        return holdingGroups(resolve(foreground.app, foreground.page, at)).filter { it.locks && !it.hasBudget }
    }

    /** The groups covering [foreground] that can hold it back, see [lockDecision]. */
    private fun holdingGroups(foreground: Foreground): List<RuleGroup> = foreground.covering
        .filter { Websites.isWebsite(it.entry) || it.group.canHoldBackApps }
        .map { it.group }

    /**
     * The first lock that takes hold on [subject] if it stays in front, of the groups that let it
     * through for now: a budget that runs out, or a schedule that opens on a group which locks
     * from its first minute. Null when nothing ahead locks it. A group whose schedule opens on a
     * fresh budget is not looked at before it has opened.
     */
    fun upcomingLock(subject: String, now: LocalDateTime = RulesClock.now()): LockForecast.Upcoming? {
        val foreground = foregroundOf(subject)
        val nowMs = RulesClock.epochMsOf(now)
        fun locks(coverage: Coverage) = coverage.group.locks &&
                (Websites.isWebsite(coverage.entry) || coverage.group.canHoldBackApps)
        val onBudget = foreground.covering.filter(::locks).mapNotNull { coverage ->
            val leftMs = GroupBudgets.leftMs(coverage.group, nowMs) ?: return@mapNotNull null
            LockForecast.onBudget(coverage.group, leftMs, now)?.copy(entry = coverage.entry)
        }
        val onOpening = foreground.closed.filter { locks(it) && !it.group.hasBudget }
            .mapNotNull { coverage -> LockForecast.onOpening(coverage.group, now)?.copy(entry = coverage.entry) }
        return (onBudget + onOpening).minByOrNull { it.at }
    }

    /** What the gray step makes of [subject]. */
    fun grayDecision(subject: String): GrayDecision {
        val graying = coverage(subject).map { it.group }.filter { it.grays }
        if (graying.isEmpty()) return GrayDecision.NotCovered
        if (graying.any { GroupBudgets.isGrayReached(it) }) return GrayDecision.Gray
        val grayInMs = graying
            .filter { it.hasBudget && !it.graysFromStart }
            .minOfOrNull { (it.grayAfterMs - GroupBudgets.usedMs(it)).coerceAtLeast(0L) }
        return GrayDecision.Color(grayInMs)
    }

    /**
     * The scroll break [subject] gets, or null when no covering group has the step. A group the
     * brake makes gray has its scroll break outside its schedule too.
     */
    fun scrollBreak(subject: String): ScrollBreak? {
        val foreground = foregroundOf(subject)
        return (foreground.covering + foreground.braked).map { it.group }.filter { it.breaksScrolling }
            .minOfOrNull { it.scrollBreakAfterMs }?.let { ScrollBreak(it) }
    }

    /**
     * The apps that a group locks right now: named apps of groups whose lock has taken hold, and
     * under a brake those of the groups set to lock. Websites are not in it, they are held back by
     * the block screen when shown.
     */
    fun lockedApps(now: LocalDateTime = RulesClock.now()): Set<String> {
        val braking = EmergencyBrakeFeature.isBraking()
        return RuleGroups.enabled()
            .filter { it.canHoldBackApps }
            .filter { group ->
                val holds = group.locks && group.isActiveAt(now) &&
                        (!group.hasBudget || GroupBudgets.isExhausted(group))
                holds || (braking && group.brakeMode == BrakeMode.LOCK)
            }
            .flatMapTo(mutableSetOf()) { Websites.appsOf(it.appExceptions) }
            .apply { remove(ownPackage) }
    }

    /**
     * Whether [feature] has anything to do right now: a switched-on group uses one of its steps, or
     * a running brake locks or grays something with it.
     */
    fun usesFeature(feature: Feature): Boolean =
        RuleGroups.enabled().any { it.usesFeature(feature) } || brakeUses(feature)

    private fun brakeUses(feature: Feature): Boolean =
        EmergencyBrakeFeature.isBraking() && brakeSteps().any { it.feature == feature }

    /**
     * The steps a running brake takes beyond the groups' own: gray where it turns things gray, the
     * lock for the groups set to lock. What it locks needs no gray on top.
     */
    private fun brakeSteps(): Set<Step> {
        val modes = RuleGroups.enabled().map { it.brakeMode }
        return buildSet {
            if (EmergencyBrakeFeature.graysOthers || BrakeMode.GRAY in modes) add(Step.GRAY)
            if (BrakeMode.LOCK in modes) add(Step.LOCK)
        }
    }

    /** The steps a running brake takes that miss a permission, see [stepsMissingPermission]. */
    fun brakeStepsMissingPermission(context: Context): Set<Step> =
        missingPermission(context, brakeSteps())

    /**
     * The steps of [group] (or of every switched-on group) whose feature is missing a permission
     * and so does nothing yet: the block screens need the overlay permission, gray needs the
     * system filter or the screen filter switched on.
     */
    fun stepsMissingPermission(context: Context, group: RuleGroup? = null): Set<Step> {
        val groups = group?.let { listOf(it) } ?: RuleGroups.enabled()
        return missingPermission(context, groups.flatMap { it.steps }.toSet())
    }

    private fun missingPermission(context: Context, steps: Set<Step>): Set<Step> =
        steps.filterTo(mutableSetOf()) { step ->
            val feature = step.feature
            feature is NeedsPermissionsFeature && !feature.hasPermissions(context)
        }

    /**
     * Judges the app in front again without a window event: a budget ran out, a group's window
     * opened or closed, a group was edited. On the main thread, where the service and the
     * features keep their state; the workers call from theirs.
     */
    fun reevaluateForeground() = onMain {
        DetoxDroidAccessibilityService.instance?.redispatchForegroundApp()
    }

    /** The active groups the last time [onGroupsChanged] or a schedule reload looked. */
    @Volatile
    private var lastActiveGroupIds: Set<GroupId> = emptySet()

    /** The budget windows of the groups that have one, as of the same look. */
    @Volatile
    private var lastBudgetWindows: Map<GroupId, LocalDateTime> = emptyMap()

    private fun budgetWindows(now: LocalDateTime = RulesClock.now()): Map<GroupId, LocalDateTime> =
        RuleGroups.enabled().filter { it.hasBudget }
            .associate { it.id to BudgetWindow.startOf(it.scheduleRules, it.budgetPeriod, now, it.budgetHours) }

    /**
     * A schedule boundary passed: if it opened or closed a group, or began a new budget window
     * that hands the locked apps back, the app in front is judged again and the locks are brought
     * in line. Called from the features' periodic reload and the schedule worker, so an idle phone
     * picks it up as well.
     * @return whether anything changed
     */
    fun applyScheduleTransitions(): Boolean {
        val now = RulesClock.now()
        val active = RuleGroups.active(now).mapTo(mutableSetOf()) { it.id }
        val windows = budgetWindows(now)
        if (active == lastActiveGroupIds && windows == lastBudgetWindows) return false
        lastActiveGroupIds = active
        lastBudgetWindows = windows
        // during a pause as well: a feature exempt from it still runs, and resuming leaves it alone.
        // The ones the pause suspends are left out further down
        if (DetoxDroidAccessibilityService.updateState() != DetoxDroidState.Inactive) {
            reevaluateForeground()
            onMain { DisableAppsFeature.onLocksChanged(DetoxDroidApplication.appContext) }
        }
        return true
    }

    /** Runs [block] on the main thread: now when already there, else posted. */
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block()
        else Handler(Looper.getMainLooper()).post(block)
    }

    /**
     * A group was added, edited or removed. The features whose steps gained or lost work start or
     * stop, the app in front is judged again, and everything that shows the groups is told.
     */
    fun onGroupsChanged() {
        // the service and the surfaces expect the main thread; the usage screen edits off it
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { onGroupsChanged() }
            return
        }
        val context = DetoxDroidApplication.appContext
        runCatching {
            val activeBefore = FeaturesProvider.activeFeatures
            FeaturesProvider.reloadActiveFeatures()
            val activeAfter = FeaturesProvider.activeFeatures
            val state = DetoxDroidAccessibilityService.updateState()
            // during a pause as well: a feature exempt from it still runs and has to be stopped
            if (state != DetoxDroidState.Inactive) {
                activeBefore.filter { it !in activeAfter }.forEach { it.onPause(context) }
            }
            if (state == DetoxDroidState.Active) {
                activeAfter.filter { it !in activeBefore }.forEach { it.onStart(context) }
            }
            lastActiveGroupIds = RuleGroups.active().mapTo(mutableSetOf()) { it.id }
            lastBudgetWindows = budgetWindows()
            reevaluateForeground()
            // a group that was edited away or switched off hands its suspended or hidden apps back
            DisableAppsFeature.onLocksChanged(context)
            DetoxDroidAccessibilityService.instance?.updateForegroundNotification()
        }.onFailure { Timber.w(it, "Could not apply the changed groups to the running features") }
        runCatching { ScreenTimeSurfaces.invalidate(context) }
        runCatching { ServiceReliabilityScheduler.scheduleNextScheduleBoundary(context) }
            .onFailure { Timber.w(it, "Could not arm the next schedule boundary") }
    }
}
