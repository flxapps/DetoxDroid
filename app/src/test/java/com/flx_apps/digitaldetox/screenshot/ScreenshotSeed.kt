package com.flx_apps.digitaldetox.screenshot

import android.app.Application
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.graphics.drawable.GradientDrawable
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.flx_apps.digitaldetox.DetoxDroidApplication
import com.flx_apps.digitaldetox.data.DailyAppUsage
import com.flx_apps.digitaldetox.data.DailyAppUsageDao
import com.flx_apps.digitaldetox.data.DailyGrayscaleStats
import com.flx_apps.digitaldetox.data.DailyGrayscaleStatsDao
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.feature_types.FeatureScheduleRule
import com.flx_apps.digitaldetox.features.DoNotDisturbFeature
import com.flx_apps.digitaldetox.features.PauseButtonFeature
import com.flx_apps.digitaldetox.rules.RuleGroups
import com.flx_apps.digitaldetox.websites.Websites
import com.flx_apps.digitaldetox.premium.PremiumManager
import com.flx_apps.digitaldetox.system_integration.DetoxDroidAccessibilityService
import com.flx_apps.digitaldetox.system_integration.DetoxDroidState
import com.flx_apps.digitaldetox.ui.screens.usage_stats.UsageStatsSettings
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowUsageStatsManager
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Deterministic seed data for the store screenshots: a handful of believable "installed" apps with
 * screen-time, plus today's [UsageStatsManager] buckets (for the home donut) and ~14 days of Room
 * history (for the usage-stats charts).
 */
object ScreenshotSeed {

    /** package name -> display label, in rough descending screen-time order. */
    private val apps = listOf(
        "org.thoughtcrime.securesms" to "Signal",
        "com.instagram.android" to "Instagram",
        "com.google.android.youtube" to "YouTube",
        "com.android.chrome" to "Chrome",
        "com.whatsapp" to "WhatsApp",
        "com.google.android.apps.maps" to "Maps",
        "com.spotify.music" to "Spotify",
    )

    /** Today's foreground minutes per app (index-aligned with [apps]) for the home donut. */
    private val todayMinutes = listOf(38, 27, 22, 16, 11, 7, 5)

    /** A plain round icon per app (index-aligned with [apps]), so the lists show something. */
    private val iconColors = listOf(0xFF3B82F6, 0xFFE0457B, 0xFFEF4444, 0xFF10B981, 0xFF22C55E, 0xFF14B8A6, 0xFF8B5CF6)

    /**
     * Makes DetoxDroid appear "running" with two groups and a few features enabled, so the home
     * screen shows the green "Running" state, the group cards and green feature indicators.
     */
    /** The group the rule screenshot shows, created by [seedActiveState]. */
    lateinit var feedsGroupId: String

    /** The night group that shares apps with [feedsGroupId], created by [seedActiveState]. */
    private lateinit var nightsGroupId: String

    fun seedActiveState() {
        DetoxDroidAccessibilityService.state.value = DetoxDroidState.Active
        // the steps need the overlay permission; without it the group screen opens on a warning
        ShadowSettings.setCanDrawOverlays(true)
        val context = DetoxDroidApplication.appContext
        if (RuleGroups.all.isEmpty()) {
            RuleGroups.create {
                name = context.getString(R.string.ruleGroups_template_feeds)
                appExceptions = setOf(
                    "com.instagram.android", "com.google.android.youtube",
                    Websites.entryOfSite("reddit.com"), Websites.entryOfSite("x.com")
                )
                budgetMs = 30 * 60_000L
                grayAfterMs = 20 * 60_000L
                locks = true
                scrollBreakAfterMs = 3 * 60_000L
                scheduleRules = setOf(
                    FeatureScheduleRule(
                        listOf(
                            DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
                            DayOfWeek.THURSDAY, DayOfWeek.FRIDAY
                        ),
                        LocalTime.of(10, 0), LocalTime.of(22, 0)
                    )
                )
            }
            RuleGroups.create {
                name = context.getString(R.string.ruleGroups_template_nightsOff)
                appExceptions = setOf("com.instagram.android", "com.google.android.youtube", "com.spotify.music")
                locks = true
                scheduleRules = setOf(
                    FeatureScheduleRule(emptyList(), LocalTime.of(22, 0), LocalTime.of(7, 0))
                )
            }
        }
        feedsGroupId = RuleGroups.all.first { it.hasBudget }.id
        nightsGroupId = RuleGroups.all.first { !it.hasBudget }.id
        DoNotDisturbFeature.isActivated = true
        PauseButtonFeature.isActivated = true
        // Unlock premium so the usage-stats timeframe selector shows without lock badges.
        PremiumManager.unlock()
        // Give the opt-in "value of your time" reframing a rate, so the In Perspective card shows an
        // actual amount (in the locale's currency) instead of the setup prompt.
        UsageStatsSettings.hourlyRate = 25
    }

    /**
     * Names the groups the way a new group from the template is named in the language of
     * [context]. The groups are created once, in the first locale, and a German screenshot that
     * shows "Social feeds" and "Nights off" shows names a German user never sees.
     */
    fun nameGroups(context: Context) {
        RuleGroups.get(feedsGroupId)?.name = context.getString(R.string.ruleGroups_template_feeds)
        RuleGroups.get(nightsGroupId)?.name = context.getString(R.string.ruleGroups_template_nightsOff)
    }

    /** Registers the fake apps with the package manager so their labels resolve to real names. */
    fun installFakeApps(context: Context) {
        val pm = context.packageManager
        apps.forEach { (pkg, label) ->
            val appInfo = ApplicationInfo().apply {
                packageName = pkg
                name = label
                nonLocalizedLabel = label
                flags = ApplicationInfo.FLAG_INSTALLED
            }
            val packageInfo = PackageInfo().apply {
                packageName = pkg
                applicationInfo = appInfo
            }
            shadowOf(pm).installPackage(packageInfo)
        }
        apps.forEachIndexed { index, (pkg, _) ->
            val icon = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(iconColors[index].toInt())
                setSize(96, 96)
            }
            shadowOf(pm).setApplicationIcon(pkg, icon)
        }
    }

    /**
     * Seeds today's [UsageStatsManager] records: the event log the home screen and the
     * notification add up (one session per app, back to back, ending a few minutes ago) and the
     * daily buckets older code paths read.
     */
    fun seedTodayUsageStats(context: Context) {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val shadow = shadowOf(usm)
        val zone = ZoneId.systemDefault()
        val dayStart = LocalDate.now().atStartOfDay(zone).toInstant().toEpochMilli()
        val now = System.currentTimeMillis()
        val totalMs = todayMinutes.sum() * 60_000L + apps.size * 60_000L
        var t = (now - totalMs - 5 * 60_000L).coerceAtLeast(dayStart)
        apps.forEachIndexed { index, (pkg, _) ->
            fun event(type: Int, at: Long) = ShadowUsageStatsManager.EventBuilder.buildEvent()
                .setTimeStamp(at).setPackage(pkg).setEventType(type).build()
            shadow.addEvent(event(UsageEvents.Event.ACTIVITY_RESUMED, t))
            t += todayMinutes[index] * 60_000L
            shadow.addEvent(event(UsageEvents.Event.ACTIVITY_PAUSED, t))
            t += 60_000L
        }
        apps.forEachIndexed { index, (pkg, _) ->
            val fgMs = todayMinutes[index] * 60_000L
            val stats = ShadowUsageStatsManager.UsageStatsBuilder.newBuilder()
                .setPackageName(pkg)
                .setFirstTimeStamp(dayStart)
                .setLastTimeStamp(now)
                .setLastTimeUsed(now - index * 60_000L)
                .setTotalTimeInForeground(fgMs)
                .build()
            shadow.addUsageStats(UsageStatsManager.INTERVAL_DAILY, stats)
        }
    }

    /** Seeds ~14 days of Room history for the usage-stats screen charts. */
    suspend fun seedHistory(dao: DailyAppUsageDao, grayscaleDao: DailyGrayscaleStatsDao) {
        val today = LocalDate.now()
        for (dayOffset in 0 until 14) {
            val date = today.minusDays(dayOffset.toLong())
            // ~45–80 min of grayscale time per day, so the "In Grayscale" detox impact is non-zero.
            val grayscaleMinutes = 45 + (dayOffset * 17) % 36
            grayscaleDao.upsert(DailyGrayscaleStats(date, grayscaleMinutes * 60_000L))
        }
        val rows = buildList {
            for (dayOffset in 0 until 14) {
                val date = today.minusDays(dayOffset.toLong())
                // A gentle weekly rhythm so the bar/line charts look natural (weekends heavier).
                val dayFactor = if (date.dayOfWeek.value >= 6) 1.4 else 1.0
                apps.forEachIndexed { index, (pkg, _) ->
                    val baseMinutes = todayMinutes[index]
                    // Deterministic pseudo-variation without RNG (keeps screenshots byte-stable).
                    val wobble = ((dayOffset * 7 + index * 13) % 11) - 5
                    val minutes = ((baseMinutes + wobble) * dayFactor).toInt().coerceAtLeast(1)
                    val launches = (minutes / 4).coerceAtLeast(1)
                    val scrolls = if (index <= 2) minutes * 6 else minutes
                    add(
                        DailyAppUsage(
                            rowId = DailyAppUsage.createRowId(date, pkg),
                            date = date,
                            packageName = pkg,
                            totalTimeMs = minutes * 60_000L,
                            sessionCount = launches,
                            launchCount = launches,
                            scrollCount = scrolls,
                            scrollDistancePx = scrolls * 1700,
                            breakCount = if (index == 1) dayOffset % 3 else 0,
                            blockCount = 0,
                        )
                    )
                }
            }
        }
        dao.upsertAll(rows)
    }

    /** Sets the static app context that DetoxDroid's singletons read from. */
    fun seedAppContext(application: Application) {
        DetoxDroidApplication.appContext = application
    }
}
