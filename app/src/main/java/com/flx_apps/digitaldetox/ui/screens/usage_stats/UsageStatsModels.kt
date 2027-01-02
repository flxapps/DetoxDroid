package com.flx_apps.digitaldetox.ui.screens.usage_stats

import com.flx_apps.digitaldetox.rules.GroupId
import com.flx_apps.digitaldetox.rules.Step
import com.flx_apps.digitaldetox.websites.Websites
import java.time.LocalDate

/**
 * One app's numbers over the selected period, or one website's: for a website [packageName] is
 * its entry ("web:youtube.com", see [Websites]), [label] the site, and [launchCount] and
 * [sessionCount] both its visits.
 */
data class AppUsageStat(
    val packageName: String,
    val label: String,
    val totalTimeMs: Long,
    val launchCount: Int,
    val sessionCount: Int,
    val scrollEventCount: Int,
    val scrollIntensityScore: Float,
    val scrollsPerMinute: Float,
    /** Physical scroll distance (the app's share of the scroll odometer). */
    val scrollDistanceMeters: Double,
    /** The groups that do something to it, see [GroupBadge]. */
    val groups: List<GroupBadge>
) {
    val isWebsite: Boolean get() = Websites.isWebsite(packageName)
}

/**
 * One group that covers an app or website and has a step for it, for the chip on its row.
 * @param step the strongest of the group's steps that reach it, which colors the chip
 */
data class GroupBadge(val groupId: GroupId, val name: String, val step: Step)

data class DailyUsage(
    val date: LocalDate,
    val totalTimeMs: Long
)

data class DetoxImpactData(
    val colorScreenTimeRemainingMs: Long?,
    val grayscaleTimeMs: Long?,
    val doomScrollBreakCount: Int?,
    val appsBlockedCount: Int?
)

/**
 * Per-app stats aggregated over a period, independent of whether the source was the OS
 * UsageStatsManager (today / recent days) or the Room history (longer ranges).
 */
data class AggregatedAppStats(
    val packageName: String,
    val totalTimeMs: Long,
    val launchCount: Int,
    val sessionCount: Int,
    val scrollCount: Int,
    val scrollDistancePx: Long
)

/**
 * An app category with usage in the selected period, and whether the screen counts it.
 * [categoryId] is the OS-assigned [android.content.pm.ApplicationInfo.category].
 */
data class UsageCategoryFilter(
    val categoryId: Int,
    val label: String,
    val totalTimeMs: Long,
    val isExcluded: Boolean
)

/** Everything the usage stats screen renders, emitted as one consistent snapshot. */
data class UsageStatsUiState(
    val timeFrame: TimeFrame = TimeFrame.TODAY,
    val customStart: LocalDate = LocalDate.now().minusDays(7),
    val customEnd: LocalDate = LocalDate.now().minusDays(1),
    val availableHistoryDays: Int = 0,
    val earliestHistoryDate: LocalDate? = null,
    val totalScreenTime: Long = 0L,
    val totalDelta: Long? = null,
    val topApps: List<AppUsageStat> = emptyList(),
    val byDay: List<DailyUsage> = emptyList(),
    val hourBuckets: IntArray = IntArray(24),
    val unlockCount: Int = 0,
    val unlockDelta: Int? = null,
    val unlockHourBuckets: IntArray = IntArray(24),
    val categoryDistribution: Map<String, Long> = emptyMap(),
    val weekdayAverages: FloatArray = FloatArray(7),
    val detoxImpact: DetoxImpactData? = null,
    val selectedDay: LocalDate? = null,
    /** Whether a pull to refresh is being answered; the loads the screen starts itself don't spin. */
    val isRefreshing: Boolean = false,
    /** Whether the numbers have been read once: before that, empty lists mean nothing yet. */
    val hasLoaded: Boolean = false,
    /** Number of calendar days in the selected period (1 for [TimeFrame.TODAY]). */
    val effectiveDays: Int = 1,
    /** Total physical scroll distance in the period (the "scroll odometer"). */
    val scrollDistanceMeters: Double = 0.0,
    /** Self-declared value of an hour, in local currency (0 = life-cost reframing disabled). */
    val hourlyRate: Int = 0,
    /**
     * The apps the user named to be left out, so they can be brought back. Built from the stored
     * selection rather than from the period, because an app with no usage in the period would
     * otherwise be impossible to un-exclude.
     */
    val excludedApps: List<AppUsageStat> = emptyList(),
    /** Every category with usage in the period, counted or not. */
    val categories: List<UsageCategoryFilter> = emptyList(),
    /**
     * Whether these numbers are DetoxDroid's own measurement rather than the system's, which it
     * falls back to where usage access cannot be granted.
     */
    val isSelfMeasured: Boolean = false,
    /** The sites with time on them in the period, while the user has websites counted. */
    val topWebsites: List<AppUsageStat> = emptyList(),
    /** Whether the time on websites is counted, see [UsageStatsSettings.countWebsites]. */
    val countsWebsites: Boolean = false,
    /** The browsers the time on websites can be counted in, by name; null until known. */
    val readableBrowsers: List<String>? = null
) {
    /** Whether [other] has the same period and the same day in it selected. */
    fun hasSameSelection(other: UsageStatsUiState): Boolean =
        timeFrame == other.timeFrame && customStart == other.customStart &&
                customEnd == other.customEnd && selectedDay == other.selectedDay
}
