package com.flx_apps.digitaldetox

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.flx_apps.digitaldetox.features.DisableAppsFeature
import com.flx_apps.digitaldetox.features.DoNotDisturbFeature
import com.flx_apps.digitaldetox.features.UsageStatsTracker
import com.flx_apps.digitaldetox.ui.theme.AppearanceSettings
import com.flx_apps.digitaldetox.features.GrayscaleAppsFeature
import com.flx_apps.digitaldetox.rules.RuleGroupsMigration
import com.flx_apps.digitaldetox.premium.PremiumSupport
import com.flx_apps.digitaldetox.system_integration.AccessibilityServiceController
import com.flx_apps.digitaldetox.system_integration.ForceStopRecovery
import com.flx_apps.digitaldetox.system_integration.ScreenTimeSurfaces
import com.flx_apps.digitaldetox.util.AppLanguage
import com.flx_apps.digitaldetox.util.DebugLog
import com.flx_apps.digitaldetox.util.DebugLogTree
import com.flx_apps.digitaldetox.util.RulesClock
import com.flx_apps.digitaldetox.util.TrustedClock
import com.flx_apps.digitaldetox.widgets.minimal_launcher.MinimalLauncherWidgetProvider
import com.flx_apps.digitaldetox.workers.ServiceReliabilityScheduler
import com.flx_apps.digitaldetox.workers.UsageStatsSnapshotWorker
import dagger.hilt.android.HiltAndroidApp
import timber.log.Timber
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * The main application class. It is used to initialize the dependency injection framework.
 * Implements [Configuration.Provider] to support [androidx.hilt.work.HiltWorker] with Hilt.
 */
@HiltAndroidApp
class DetoxDroidApplication : Application(), Configuration.Provider {
    companion object {
        lateinit var appContext: Application
        const val SERVICE_CHANNEL_ID = "detox_droid_service_channel"

        /**
         * Separate from [SERVICE_CHANNEL_ID], which is deliberately silent because it carries an
         * ongoing status notification. Something the user has to act on cannot share a channel
         * whose whole point is to stay out of the way.
         */
        const val ALERT_CHANNEL_ID = "detox_droid_alert_channel"
    }

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            // WorkManager throws when its database cannot be opened, which would take the app down
            // on every start; without it only the background checks are missing
            .setInitializationExceptionHandler { Timber.e(it, "WorkManager could not start") }
            .build()

    override fun onCreate() {
        super.onCreate()
        appContext = this
        AppLanguage.apply(this)

        // release builds keep warnings and errors in logcat and drop the verbose event chatter (the
        // accessibility service logs on every scroll/window event otherwise)
        val logcatPriority = if (BuildConfig.DEBUG) Log.VERBOSE else Log.WARN
        if (isMainProcess()) {
            // the debug log only in the main process: a second process (see the `:interactor`
            // voice-interaction service) must not fight over its file
            DebugLog.init(this)
            Timber.plant(DebugLogTree(logcatPriority))
            Timber.i(
                "Started DetoxDroid %s (%s, %d) on Android %s (API %d), %s %s",
                BuildConfig.VERSION_NAME, BuildConfig.FLAVOR, BuildConfig.VERSION_CODE,
                Build.VERSION.RELEASE, Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL
            )

            val defaultExceptionHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                if (DebugLog.isEnabled) {
                    Timber.e(throwable, "Uncaught exception on thread ${thread.name}")
                    DebugLog.flush()
                }
                defaultExceptionHandler?.uncaughtException(thread, throwable)
            }
        } else {
            Timber.plant(object : Timber.DebugTree() {
                override fun isLoggable(tag: String?, priority: Int): Boolean =
                    priority >= logcatPriority
            })
        }

        createNotificationChannel()

        // Everything below must only run in the main process. The `:interactor` process hosting
        // the voice-interaction shell would otherwise open DataStore/Room a second time (both are
        // single-process) and double-schedule WorkManager.
        if (!isMainProcess()) return

        // anchors the clock the waits run on before the date settings can be reached; without it
        // a date set forward right after a reboot would count until the first brake or recovery
        TrustedClock.sync()
        RulesClock.sync()
        scheduleUsageStatsSnapshot()
        // before anything reads the secure setting as "DetoxDroid is off"
        ForceStopRecovery.onAppStart(this)
        // the rules the features used to carry become groups, before anything reads either
        RuleGroupsMigration.runIfNeeded(this)
        ServiceReliabilityScheduler.schedule(this)
        restoreSystemStateIfStopped()
        UsageStatsTracker.init(this)
        AppearanceSettings.preload()
        // Flavor seam: no-op in FOSS; the Google Play flavor connects Play Billing and restores
        // the premium entitlement here.
        PremiumSupport.initialize(this)
        // Re-render all widgets on startup — after a process kill (e.g. hot restart) the system
        // may have reset them to the initial layout, which is an empty frame. From then on both
        // follow what they show for as long as the process lives.
        MinimalLauncherWidgetProvider.start(this)
        ScreenTimeSurfaces.start(this)
    }

    /** A new configuration of the phone's comes with the phone's language, see [AppLanguage]. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        AppLanguage.apply(this)
        super.onConfigurationChanged(newConfig)
    }

    private fun isMainProcess(): Boolean {
        val processName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getProcessName()
        } else {
            val myPid = android.os.Process.myPid()
            (getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager)
                .runningAppProcesses?.firstOrNull { it.pid == myPid }?.processName
        }
        return processName == null || processName == packageName
    }

    private fun scheduleUsageStatsSnapshot() {
        val snapshotRequest = PeriodicWorkRequestBuilder<UsageStatsSnapshotWorker>(
            15, TimeUnit.MINUTES
        ).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "usage_stats_snapshot",
            ExistingPeriodicWorkPolicy.KEEP,
            snapshotRequest
        )
    }

    /**
     * Hands the system's display settings and Do Not Disturb back when DetoxDroid is not running. Force-stopping an app
     * disables its accessibility service and puts the package in the stopped state, where it
     * receives no broadcasts at all: neither BOOT_COMPLETED nor the watchdog reaches it, not even
     * across a reboot. Opening the app is the only thing left that runs our code, and a user whose
     * screen is stuck gray and dimmed is going to open the app that did it.
     */
    private fun restoreSystemStateIfStopped() {
        if (AccessibilityServiceController.isEnabledInSettings(this)) return
        Thread {
            runCatching { GrayscaleAppsFeature.restoreSystemFilters(this) }
                .onFailure { Timber.w(it, "Could not restore the display filters on start") }
            runCatching { DoNotDisturbFeature.restoreIfStopped(this) }
                .onFailure { Timber.w(it, "Could not switch Do Not Disturb off on start") }
            // the same goes for suspended apps, where Shizuku is running to hand them back
            runCatching { DisableAppsFeature.releaseSuspendedAppsIfEntitled() }
                .onFailure { Timber.w(it, "Could not release the suspended apps on start") }
        }.start()
    }

    /**
     * Creates the notification channels: the silent one carrying the foreground service's ongoing
     * status, and the one used for alerts the user is meant to notice.
     */
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = getString(R.string.app_notification_channelName)
            val descriptionText = getString(R.string.app_notification_channelDescription)
            val importance = NotificationManager.IMPORTANCE_LOW
            val channel = NotificationChannel(SERVICE_CHANNEL_ID, name, importance).apply {
                description = descriptionText
            }
            val alertChannel = NotificationChannel(
                ALERT_CHANNEL_ID,
                getString(R.string.app_notification_alertChannelName),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = getString(R.string.app_notification_alertChannelDescription) }
            val notificationManager: NotificationManager =
                getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(alertChannel)
            notificationManager.createNotificationChannel(channel)
        }
    }
}