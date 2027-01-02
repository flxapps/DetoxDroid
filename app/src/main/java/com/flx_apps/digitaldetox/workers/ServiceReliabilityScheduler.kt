package com.flx_apps.digitaldetox.workers

import android.content.Context
import com.flx_apps.digitaldetox.feature_types.SupportsScheduleFeature
import com.flx_apps.digitaldetox.feature_types.nextTransitionAfter
import com.flx_apps.digitaldetox.features.FeaturesProvider
import com.flx_apps.digitaldetox.features.EmergencyBrakeFeature
import com.flx_apps.digitaldetox.rules.BudgetWindow
import com.flx_apps.digitaldetox.rules.RuleGroups
import com.flx_apps.digitaldetox.system_integration.AccessibilityServiceController
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.flx_apps.digitaldetox.system_integration.AppSuspender
import com.flx_apps.digitaldetox.util.RulesClock
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit

/**
 * Central place for (re-)scheduling the [ServiceWatchdogWorker]. Called on app start and again from
 * [com.flx_apps.digitaldetox.system_integration.BootCompletedReceiver] after a reboot / app update.
 */
object ServiceReliabilityScheduler {
    private const val CHECK_NOW_WORK = "service_watchdog_now"

    /**
     * Enqueues the periodic health check, or cancels it again on a device where DetoxDroid was
     * never started. There is nothing to watch over until the user switches it on once, and a
     * quarter-hourly wake-up on a phone whose owner has moved on is pure cost.
     *
     * WorkManager persists the schedule across process death and reboots;
     * [ExistingPeriodicWorkPolicy.KEEP] makes repeated calls idempotent.
     */
    fun schedule(context: Context) {
        val workManager = WorkManager.getInstance(context)
        // the check is also what hands suspended apps back once Shizuku is up again, so it stays
        // for as long as any are left, DetoxDroid switched off or not
        if (!AccessibilityServiceController.isEnabledInSettings(context) &&
            !AppSuspender.hasSuspendedApps
        ) {
            workManager.cancelUniqueWork(ServiceWatchdogWorker.WORK_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<ServiceWatchdogWorker>(
            15, TimeUnit.MINUTES
        ).build()
        workManager.enqueueUniquePeriodicWork(
            ServiceWatchdogWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    /**
     * Arms a wake-up for the next moment any feature's or group's schedule opens or closes, so a
     * boundary passed while nobody is using the phone still takes effect. The end of a running
     * brake is such a boundary as well, and so is the start of a budget's next window: a lock that
     * lifts with it has to hand suspended apps back. Re-armed by the worker itself after every run,
     * and whenever the schedules change.
     */
    fun scheduleNextScheduleBoundary(context: Context) {
        val workManager = WorkManager.getInstance(context)
        // the rules' own clock, so that a date set by hand does not move the wake-up either
        val now = RulesClock.now()
        val brakeEnd = EmergencyBrakeFeature.remainingMs().takeIf { it > 0L }?.let {
            now.plus(it, ChronoUnit.MILLIS)
        }
        val groups = RuleGroups.enabled()
        val rules = FeaturesProvider.featureList.filterIsInstance<SupportsScheduleFeature>()
            .flatMap { it.scheduleRules } + groups.flatMap { it.scheduleRules }
        val budgetWindows = groups.filter { it.hasBudget }.mapNotNull {
            BudgetWindow.nextChangeAfter(it.scheduleRules, it.budgetPeriod, now, it.budgetHours)
        }
        val next = (listOfNotNull(rules.nextTransitionAfter(now), brakeEnd) + budgetWindows)
            .minOrNull()
        if (next == null || !AccessibilityServiceController.isEnabledInSettings(context)) {
            workManager.cancelUniqueWork(ScheduleBoundaryWorker.WORK_NAME)
            return
        }
        // in real time: on the night the clocks change, local times an hour apart can be two
        // hours or none apart. The brake's end is a span from now already.
        val untilNextMs = if (next == brakeEnd) {
            EmergencyBrakeFeature.remainingMs()
        } else {
            RulesClock.epochMsOf(next) - RulesClock.nowMs()
        }
        val delayMs = untilNextMs.coerceAtLeast(0L)
        val request = OneTimeWorkRequestBuilder<ScheduleBoundaryWorker>().setInitialDelay(
            delayMs, TimeUnit.MILLISECONDS
        ).build()
        workManager.enqueueUniqueWork(
            ScheduleBoundaryWorker.WORK_NAME, ExistingWorkPolicy.REPLACE, request
        )
    }

    /**
     * Applies the schedules to the current time and arms the wake-up for the next boundary anew,
     * for when the clock or the time zone has changed under both.
     */
    fun applyScheduleBoundariesNow(context: Context) {
        if (!AccessibilityServiceController.isEnabledInSettings(context)) return
        WorkManager.getInstance(context).enqueueUniqueWork(
            ScheduleBoundaryWorker.WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<ScheduleBoundaryWorker>().build()
        )
    }

    /** Runs a one-off health check now (e.g. right after boot). */
    fun runCheckNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<ServiceWatchdogWorker>().build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            CHECK_NOW_WORK,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }
}
