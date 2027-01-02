package com.flx_apps.digitaldetox.system_integration

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Browser
import android.provider.Settings
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.flx_apps.digitaldetox.DetoxDroidApplication
import com.flx_apps.digitaldetox.MainActivity
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.data.repository.UsageStatsRepository
import com.flx_apps.digitaldetox.feature_types.Feature
import com.flx_apps.digitaldetox.feature_types.OnAppOpenedSubscriptionFeature
import com.flx_apps.digitaldetox.feature_types.OnScrollEventSubscriptionFeature
import com.flx_apps.digitaldetox.feature_types.SupportsAppExceptionsFeature
import com.flx_apps.digitaldetox.features.BreakDoomScrollingFeature
import com.flx_apps.digitaldetox.features.CommitmentPasswordFeature
import com.flx_apps.digitaldetox.features.DisableAppsFeature
import com.flx_apps.digitaldetox.features.DoNotDisturbFeature
import com.flx_apps.digitaldetox.features.EmergencyBrakeFeature
import com.flx_apps.digitaldetox.features.FeaturesProvider
import com.flx_apps.digitaldetox.features.LockHeadsUp
import com.flx_apps.digitaldetox.features.GrayscaleAppsFeature
import com.flx_apps.digitaldetox.features.PauseButtonFeature
import com.flx_apps.digitaldetox.features.UsageStatsTracker
import com.flx_apps.digitaldetox.rules.NewApps
import com.flx_apps.digitaldetox.rules.RuleGroup
import com.flx_apps.digitaldetox.rules.RuleGroups
import com.flx_apps.digitaldetox.rules.Rules
import com.flx_apps.digitaldetox.ui.screens.device_admin_revoked.DeviceAdminRevokedWarningActivity
import com.flx_apps.digitaldetox.ui.screens.rule_groups.GroupTexts
import com.flx_apps.digitaldetox.ui.screens.usage_stats.UsageStatsSettings
import com.flx_apps.digitaldetox.util.AccessibilityEventUtil
import com.flx_apps.digitaldetox.util.appLabel
import com.flx_apps.digitaldetox.util.toHrMinString
import com.flx_apps.digitaldetox.websites.BrowserAddressBars
import com.flx_apps.digitaldetox.websites.StrandedPages
import com.flx_apps.digitaldetox.websites.WebPage
import com.flx_apps.digitaldetox.websites.WebsiteCollections
import com.flx_apps.digitaldetox.websites.WebsiteMonitor
import com.flx_apps.digitaldetox.websites.Websites
import com.flx_apps.digitaldetox.workers.ServiceReliabilityScheduler
import com.flx_apps.digitaldetox.system_integration.DetoxDroidAccessibilityService.Companion.instance
import com.flx_apps.digitaldetox.system_integration.DetoxDroidAccessibilityService.Companion.state
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.MutableStateFlow
import timber.log.Timber
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds

@EntryPoint
@InstallIn(SingletonComponent::class)
interface UsageStatsSnapshotEntryPoint {
    fun repository(): UsageStatsRepository
}

enum class DetoxDroidState {
    /**
     * The service is currently running.
     */
    Active,

    /**
     * The service is currently running, but a pause is in effect.
     */
    Paused,

    /**
     * The service is currently not running.
     */
    Inactive
}

/**
 * The [DetoxDroidAccessibilityService] is the main service of DetoxDroid. It receives all
 * accessibility events and forwards them to the [features] for processing. It also handles
 * scroll events and forwards them to the [features].
 */
open class DetoxDroidAccessibilityService : AccessibilityService() {
    companion object {
        /** Whether the service is handing the app in front to the features again right now. */
        val isRedispatching: Boolean get() = instance?.redispatching == true

        /**
         * How long after going back from a website its page is judged again. Long enough for the
         * browser to have shown the page before, short enough that a site that is held back as
         * well does not get to show much of itself.
         */
        private const val LEAVE_WEBSITE_RECHECK_MS = 600L

        /**
         * How long the windows have to hold still before the app holding the focus is looked at,
         * see [checkLockedAppInFront]. An app switch or the way home moves several windows in a
         * burst, and the focus is only worth reading once it has come to rest.
         */
        private const val FOCUS_CHECK_DELAY_MS = 400L

        /** How often a small window is looked for while its app's budget counts. */
        private const val SMALL_WINDOW_CHECK_MS = 2000L

        /** How long after an unlock or a service start the app in front is looked at once more. */
        private const val REEVALUATE_RETRY_MS = 500L

        /** The window changes that can move the focus to another app. */
        private const val FOCUS_WINDOW_CHANGES = AccessibilityEvent.WINDOWS_CHANGE_ADDED or
                AccessibilityEvent.WINDOWS_CHANGE_REMOVED or
                AccessibilityEvent.WINDOWS_CHANGE_FOCUSED or
                AccessibilityEvent.WINDOWS_CHANGE_ACTIVE or
                AccessibilityEvent.WINDOWS_CHANGE_LAYER or
                AccessibilityEvent.WINDOWS_CHANGE_PIP

        /**
         * The current instance of the [DetoxDroidAccessibilityService]. This is set in
         * [onCreate] and unset in [onDestroy]. It is guaranteed by Android that only one instance
         * of the service exists at a time, so out of simplicity, we can use a static variable here
         * for easy access.
         */
        @JvmStatic
        var instance: DetoxDroidAccessibilityService? = null

        /**
         * The current state of the service. This is used to determine whether the service is
         * currently active, paused or inactive. It is a [MutableStateFlow], so it can be observed
         * by other components.
         * @see DetoxDroidState
         */
        val state: MutableStateFlow<DetoxDroidState> = MutableStateFlow(DetoxDroidState.Inactive)

        /**
         * Updates the [state] of the service (and returns it).
         */
        fun updateState(): DetoxDroidState {
            state.value = when {
                instance == null -> DetoxDroidState.Inactive
                PauseButtonFeature.isPausing() -> DetoxDroidState.Paused
                else -> DetoxDroidState.Active
            }
            return state.value
        }

        /**
         * Ensures the logging exception handler is only chained once per process, no matter how
         * often the service is recreated.
         */
        private var exceptionHandlerInstalled = false
    }

    /**
     * Decides which app is in front, so that the features downstream all read one answer instead
     * of interpreting raw window events for themselves.
     */
    private val foregroundAppMonitor by lazy { ForegroundAppMonitor(packageName) }

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Publishes a switch that had to wait out the settle window, unless something has cancelled it
     * in the meantime.
     */
    private val settleForegroundApp = Runnable {
        val focused = if (foregroundAppMonitor.isLauncherSettling) focusedApp() else null
        val decision = foregroundAppMonitor.settle(SystemClock.uptimeMillis(), focused)
        if (decision != null) dispatchForegroundApp(decision)
        checkLockedAppInFront()
    }

    /** Looks at the app holding the focus, see [checkLockedAppInFront]. */
    private val judgeFocusedApp = Runnable { judgeFocusedApp() }

    /** Looks at the small window again for as long as there is one. */
    private val judgePictureInPicture = Runnable {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) clearCache()
        judgeFocusedApp()
    }

    /**
     * The package that is currently in front ("" before the first window event). Features that
     * re-evaluate when they (re)start without a fresh window event read [foregroundFor] instead,
     * which knows about websites.
     */
    val currentForegroundPackage: String get() = foregroundAppMonitor.currentPackage

    /**
     * The page of the browser in front, for the features that have websites in their lists.
     */
    private val websiteMonitor by lazy {
        WebsiteMonitor(
            addressBarIds = { BrowserAddressBars.idsFor(this, it) },
            readRoot = { rootInActiveWindow },
            onPageChanged = ::dispatchWebsiteChange
        )
    }

    /** The websites going back could not leave, see [leaveWebsite]. */
    private val strandedPages = StrandedPages()

    /**
     * What the features were last told is in front: an app, or for a website the entry the groups
     * list it under (see [Rules.Foreground.subject]). A new page only reaches the features when it
     * changes this.
     */
    private var dispatchedSubject: String? = null

    /**
     * What [feature] is told is in front right now, for a feature that re-evaluates without a fresh
     * window event (resuming from a pause, a brake starting): the subject the groups resolved for
     * the last app switch, or the app itself before any.
     */
    fun foregroundFor(@Suppress("UNUSED_PARAMETER") feature: Feature): String =
        Rules.foreground?.subject ?: foregroundAppMonitor.currentPackage

    /**
     * The event for a feature that is told of the app in front again without a new window: it says
     * whether the window that is there covers the screen, as that app's own event did.
     */
    fun foregroundEvent(): AccessibilityEvent =
        AccessibilityEventUtil.createEvent(isFullScreen = !foregroundAppMonitor.isCurrentPartial)

    /** The page the browser in front shows, or null when no readable browser is in front. */
    private fun pageInFront(app: String): WebPage? =
        websiteMonitor.page?.takeIf { app == websiteMonitor.browserPackage }

    /**
     * The site the browser in front shows, the way it would be typed ("youtube.com"), or null when
     * no browser DetoxDroid can read is in front. For naming a website that one of DetoxDroid's
     * screens holds back where the list only says "Porn sites".
     */
    fun currentWebsiteName(): String? {
        if (foregroundAppMonitor.currentPackage != websiteMonitor.browserPackage) return null
        return websiteMonitor.page?.let(Websites::siteOf)
    }

    /**
     * Goes back in the browser in front, the way out of a website one of DetoxDroid's screens held
     * back. Going home would leave the browser on that page, and opening the browser again would
     * end on the same screen. It goes back once per call and never on its own: if the page before
     * is held back as well, it gets its screen again, and the user decides again.
     *
     * A page that going back could not leave last time, because its tab had nothing to go back to
     * (see [StrandedPages]), gets an empty page put in front of it instead.
     */
    fun leaveWebsite() {
        if (dispatchedSubject?.let(Websites::isWebsite) == true) dispatchedSubject = null
        val browser = websiteMonitor.browserPackage
        val page = websiteMonitor.page
        // a screen left over from the browser must not send Back into the app that is in front now
        if (browser != null && foregroundAppMonitor.currentPackage != browser) return
        if (browser != null && page != null) {
            if (!strandedPages.isStranded(browser, page) || !openEmptyPage(browser)) {
                strandedPages.onWentBack(browser, page, SystemClock.elapsedRealtime())
                performGlobalAction(GLOBAL_ACTION_BACK)
            }
        } else {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
        // the page before can be on the same site and leave the address bar as it was
        websiteMonitor.recheck(LEAVE_WEBSITE_RECHECK_MS)
    }

    /**
     * Opens an empty page in [browser], in front of the page it shows. Chrome opens it in a tab of
     * its own, marked as DetoxDroid's, and reuses that tab the next time instead of adding another.
     * The tab the user was in stays as it was: no app can navigate it from outside. False when the
     * browser does not open the page.
     */
    private fun openEmptyPage(browser: String): Boolean = runCatching {
        startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("about:blank"))
                .setPackage(browser)
                .putExtra(Browser.EXTRA_APPLICATION_ID, packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }.onFailure { Timber.w(it, "%s did not open an empty page", browser) }.isSuccess

    /**
     * Drops the remembered foreground package, so the next window event counts as an app switch
     * even if it names the same app. Used when the screen turns off: features tear their effects
     * down for the lock screen and need a chance to put them back on the way in.
     */
    fun forgetForegroundPackage() {
        mainHandler.removeCallbacks(settleForegroundApp)
        foregroundAppMonitor.forget()
        websiteMonitor.reset()
        dispatchedSubject = null
        updateWebsiteEvents(false)
    }

    /**
     * Runs the app-opened features against whatever is in front right now instead of waiting for a
     * window event. The screen coming back on needs this: features drop what they were showing
     * while it was off, and an app that was already in the foreground when the screen went off does
     * not have to send another window event when it comes back.
     */
    fun reevaluateForegroundApp(retry: Boolean = false) {
        mainHandler.removeCallbacks(reevaluateAgain)
        EmergencyBrakeFeature.settle(this)
        PauseButtonFeature.settle()
        val packageName = kotlin.runCatching { rootInActiveWindow?.packageName?.toString() }
            .onFailure { Timber.w(it, "Could not read the foreground app") }
            .getOrNull().orEmpty()
        if (packageName == this.packageName) return
        val decision = foregroundAppMonitor.publishNow(
            packageName, isFullScreen = true, nowMs = SystemClock.uptimeMillis()
        )
        if (decision is ForegroundDecision.Changed) {
            mainHandler.removeCallbacks(settleForegroundApp)
            dispatchForegroundApp(decision)
        } else if (retry && packageName != foregroundAppMonitor.currentPackage) {
            // the lock screen on its way out, or a window that cannot be read yet: one more look
            mainHandler.postDelayed(reevaluateAgain, REEVALUATE_RETRY_MS)
        }
        // a video in a small window is not the app in front
        checkLockedAppInFront()
    }

    private val reevaluateAgain = Runnable { reevaluateForegroundApp() }

    /**
     * The launcher passes through the foreground on the way from one app to the next under gesture
     * navigation, and the keyboards do it whenever one opens. Neither is an app the user switched
     * to.
     */
    private fun registerTransientPackages() {
        val keyboards = (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .enabledInputMethodList.map { it.packageName }
        foregroundAppMonitor.ignoreKeyboardsOf(keyboards)
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val launchers = kotlin.runCatching {
            // The system settings hold a stand-in for the time before the first unlock, with a
            // priority below zero. They are an app like any other.
            packageManager.queryIntentActivities(homeIntent, 0).filter { it.priority >= 0 }
                .map { it.activityInfo.packageName }
        }.onFailure { Timber.w(it, "Could not read the installed launchers") }.getOrDefault(emptyList())
        foregroundAppMonitor.settleForPackages(launchers)
    }

    /**
     * Hears of every app that is installed or updated while the service runs. It may be a
     * launcher, so [registerTransientPackages] runs again, and one that is new joins the groups
     * that take new apps in, see [NewApps].
     */
    private val installedAppsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            registerTransientPackages()
            // an update is announced as added as well, with this extra
            if (intent.action != Intent.ACTION_PACKAGE_ADDED ||
                intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
            ) return
            val packageName = intent.data?.schemeSpecificPart ?: return
            kotlin.runCatching {
                announceNewApp(packageName, NewApps.onPackageAdded(context, packageName))
            }.onFailure { Timber.w(it, "Could not put %s into its groups", packageName) }
        }
    }

    /** Says which group the app that was just installed went into, where it went into any. */
    private fun announceNewApp(packageName: String, groups: List<RuleGroup>) {
        if (groups.isEmpty()) return
        val text = if (groups.size == 1) {
            getString(
                R.string.ruleGroups_newApps_added,
                appLabel(packageName), GroupTexts.name(this, groups.first())
            )
        } else {
            resources.getQuantityString(
                R.plurals.ruleGroups_newApps_addedToGroups,
                groups.size, appLabel(packageName), groups.size
            )
        }
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    /**
     * Has the groups that take in new apps look at what was installed while the service was not
     * there to hear of it. Reading every installed app takes a while, so not on the main thread.
     */
    private fun catchUpOnNewApps() {
        if (!NewApps.isWanted()) return
        thread(name = "NewApps") {
            val installed = NewApps.installedUserApps(this) ?: return@thread
            mainHandler.post {
                kotlin.runCatching { NewApps.catchUp(this, installed) }
                    .onFailure { Timber.w(it, "Could not catch up on new apps") }
            }
        }
    }

    /** The same for a keyboard, which only counts once it is switched on in the system settings. */
    private val enabledKeyboardsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) = registerTransientPackages()
    }

    private var screenTurnedOffReceiver = ScreenTurnedOffReceiver()
    private var screenTurnedOnReceiver = ScreenTurnedOnReceiver()
    private val commitmentPasswordTamperGuard by lazy {
        CommitmentPasswordTamperGuard(this)
    }

    var onKeyEventListener: ((KeyEvent) -> Boolean)? = null
        set(value) {
            field = value
            updateKeyEventFiltering()
        }

    /**
     * Requests hardware-key filtering only while it is actually needed — a configured pause key,
     * or the settings dialog listening for one. With the flag set, *every* hardware key press on
     * the device does a binder round-trip through [onKeyEvent], so it must not stay on for the
     * majority of users who never configure a key. The flag is declared in the service XML (so a
     * failure here degrades to today's behavior) and switched off as soon as the service connects.
     */
    fun updateKeyEventFiltering() {
        val info = serviceInfo ?: return
        val needed =
            onKeyEventListener != null || PauseButtonFeature.hardwareKey != KeyEvent.KEYCODE_UNKNOWN
        val hasFlag =
            info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS != 0
        if (needed == hasFlag) return
        info.flags = if (needed) {
            info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        } else {
            info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS.inv()
        }
        kotlin.runCatching { serviceInfo = info }
            .onFailure { Timber.w(it, "Could not update key event filtering") }
    }

    /**
     * The view model/logic holder for the [DetoxDroidAccessibilityService].
     * (Note: AccessibilityService is not a typical place for Hilt injection, but if you need dependencies
     * you might need to use @AndroidEntryPoint on the Service)
     */

    override fun onCreate() {
        Timber.i("DetoxDroidAccessibilityService: onCreate")
        super.onCreate()
        instance = this

        // Hook into uncaught exceptions (once per process — service recreation must not chain
        // another wrapper around the previous one)
        if (!exceptionHandlerInstalled) {
            exceptionHandlerInstalled = true
            val defaultExceptionHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                Timber.e(
                    throwable,
                    "DetoxDroidAccessibilityService: Uncaught Exception on thread ${thread.name}"
                )
                defaultExceptionHandler?.uncaughtException(thread, throwable)
            }
        }

        registerReceiver(screenTurnedOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        registerReceiver(screenTurnedOnReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        })

        registerTransientPackages()
        registerReceiver(installedAppsReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        })
        catchUpOnNewApps()
        kotlin.runCatching {
            contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ENABLED_INPUT_METHODS),
                false,
                enabledKeyboardsObserver
            )
        }.onFailure { Timber.w(it, "Could not watch the enabled keyboards") }

        // a brake outlives the process, and the features below start under it
        EmergencyBrakeFeature.restore(this)

        // Reload before starting anything, so the periodic reload cannot take a feature that is
        // being started here for one whose schedule just opened and start it a second time.
        FeaturesProvider.reloadActiveFeatures()
        if (DoNotDisturbFeature in FeaturesProvider.activeFeatures && ForceStopRecovery.wasRunning(this)) {
            runCatching { DoNotDisturbFeature.claimUnrecorded(this) }
        }
        FeaturesProvider.activeFeatures.forEach { it.onStart(this) }
        EmergencyBrakeFeature.reapply(this)
        // Only a feature that is starting gets to hand the system's display settings back, and a
        // feature outside its schedule never starts. The daltonizer and extra dim are secure
        // settings, so they survive a reboot, and so does our record of having set them: without
        // this the screen stays gray until the schedule next opens and closes again.
        if (!FeaturesProvider.activeFeatures.contains(GrayscaleAppsFeature)) {
            runCatching { GrayscaleAppsFeature.restoreSystemFilters(this) }.onFailure {
                Timber.w(it, "Could not restore the display filters on service start")
            }
        }
        // the same for a Do Not Disturb whose window closed while the service was down
        if (!FeaturesProvider.activeFeatures.contains(DoNotDisturbFeature)) {
            runCatching { DoNotDisturbFeature.restoreIfStopped(this) }
        }
        updateState()

        UsageStatsTracker.init(this)
    }

    override fun onServiceConnected() {
        Timber.i("DetoxDroidAccessibilityService: onServiceConnected")
        super.onServiceConnected()

        updateKeyEventFiltering()
        updateForegroundNotification()
        // The watchdog is only scheduled while there is something to watch, and this is the one
        // place every way of switching DetoxDroid on passes through, including the system settings.
        ServiceReliabilityScheduler.schedule(this)
        ServiceReliabilityScheduler.scheduleNextScheduleBoundary(this)
        ForceStopRecovery.recordRunning(this, true)
        DetoxDroidDeviceAdminReceiver.allowSystemBackups(this)
        // the app in front when the service (re)starts sends no window event of its own: without
        // this it is neither counted nor locked until it opens another window
        updateWindowEvents(watchesFocus())
        reevaluateForegroundApp(retry = true)
    }

    /**
     * A core method of the [AccessibilityService]. It is called whenever an accessibility event
     * occurs. It forwards the event to the [FeaturesProvider.activeFeatures] for processing.
     */
    override fun onAccessibilityEvent(accessibilityEvent: AccessibilityEvent) {
        if (accessibilityEvent.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            // only asked for while a browser is in front, see updateWebsiteEvents
            websiteMonitor.onContentChanged(accessibilityEvent.packageName)
            return
        }
        if (accessibilityEvent.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            // every read of the source hands out a fresh copy of the node, and scrolling sends up
            // to ten events a second, so it is read once here and recycled (which still frees
            // native memory below API 33). Without a source the event says too little to count.
            val source = accessibilityEvent.source ?: return
            if (AccessibilityEventUtil.isTextFieldScrollEvent(source)) {
                source.recycle()
                return
            }
            // the window is only looked up for what is not the app in front, a keyboard never is
            if (accessibilityEvent.packageName?.toString() != foregroundAppMonitor.currentPackage &&
                AccessibilityEventUtil.isKeyboardScrollEvent(source)
            ) {
                source.recycle()
                return
            }
            // the short-video pager a known app scrolls inside of counts as the surface, where
            // there is one, so a break on it is scoped to it (see ScrollSurfaces). Only looked
            // for while a group breaks up scrolling at all: the look costs calls into the app.
            val viewIdResourceName = ScrollSurfaces.surfaceOf(
                this, accessibilityEvent.packageName?.toString(), source,
                climb = BreakDoomScrollingFeature in FeaturesProvider.activeFeatures
            )
            source.recycle()
            // usage statistics are pure measurement and keep counting during a pause —
            // a pause only suspends the interventions below
            if (accessibilityEvent.packageName != null) {
                UsageStatsTracker.onScrollEvent(accessibilityEvent)
            }
            // per-feature pause gating happens inside handleScrollEvent
            handleScrollEvent(accessibilityEvent, viewIdResourceName)
            return
        }

        if (accessibilityEvent.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            // the tamper guard runs through a pause, which needs no passphrase and must not open
            // a way to switch DetoxDroid off; per-feature pause gating for the interventions
            // happens inside handleAppOpenedEvent
            if (commitmentPasswordTamperGuard.handleTamperAttempt(accessibilityEvent)) return
            handleAppOpenedEvent(accessibilityEvent)
            return
        }
        if (accessibilityEvent.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            // only asked for while a group is on, see updateWindowEvents
            val moved = Build.VERSION.SDK_INT < Build.VERSION_CODES.P ||
                    accessibilityEvent.windowChanges and FOCUS_WINDOW_CHANGES != 0
            if (moved) checkLockedAppInFront()
            return
        }
    }

    /**
     * Looks at the app that holds the focus once the windows have held still, and puts it in front
     * when the window events missed it. A window event only says that a window opened. A
     * screenshot preview or an edge panel of a package of its own becomes the app in front, and
     * closing it brings the app underneath back without an event: its budget would stop counting
     * and its lock would not come, and a block screen the panel took down would stay down. Coming
     * back from the home screen or the recent apps before either has counted as in front looks to
     * [ForegroundAppMonitor] as if the app had never left, and an app's own window event can be
     * swallowed by a keyboard's that follows within the service's notification timeout. An app
     * swiped back to can announce a small window of its own and stay silent about the one that
     * covers the screen. The system's list of windows says which app has the focus in all of these.
     */
    fun checkLockedAppInFront() {
        mainHandler.removeCallbacks(judgeFocusedApp)
        mainHandler.postDelayed(judgeFocusedApp, FOCUS_CHECK_DELAY_MS)
    }

    /**
     * Whether the windows are worth watching: a group is on, so what is in front decides whether
     * a budget counts, or a lock can hold something back.
     */
    private fun watchesFocus(): Boolean =
        DisableAppsFeature.watchesFocus() || RuleGroups.enabled().isNotEmpty()

    private fun judgeFocusedApp() {
        if (!watchesFocus() || !isScreenOn()) return
        val smallWindowApp = judgePictureInPicture()
        DisableAppsFeature.onWindowsChanged()
        // DetoxDroid's own screens included: the app before can send a last window event after they
        // came up, and its block screen would stay over them
        val app = focusedApp()
        val fillsScreen = focusedWindowCoversScreen()
        if (app == null) {
            // the system keeps some windows to itself, a permission question among them
            if (focusedWindow() != null && !fillsScreen) judgeDialog()
            return
        }
        if (DisableAppsFeature.isLeaving(app)) {
            checkLockedAppInFront()
            return
        }
        val inFront = app == foregroundAppMonitor.currentPackage
        foregroundAppMonitor.onFocused(app)
        val hasPassedLauncher = foregroundAppMonitor.hasPassedLauncher
        if (inFront) foregroundAppMonitor.onAppStillFocused()
        if (inFront && foregroundAppMonitor.isCurrentPartial && !fillsScreen) {
            judgeDialog(app, hasPassedLauncher)
        }
        val missed = if (inFront) {
            foregroundAppMonitor.isCurrentPartial && fillsScreen
        } else {
            foregroundAppMonitor.mayPublishFocused(
                app, SystemClock.uptimeMillis(), smallWindowApp
            )
        }
        if (missed) {
            Timber.i("%s has the focus without a window event saying so", app)
            val decision = foregroundAppMonitor.publishNow(
                app, isFullScreen = true, nowMs = SystemClock.uptimeMillis()
            )
            if (decision is ForegroundDecision.Changed) {
                mainHandler.removeCallbacks(settleForegroundApp)
                dispatchForegroundApp(decision)
            }
            return
        }
        if (!DisableAppsFeature.needsJudging(app)) return
        Timber.i("%s has the focus without a window event saying so, judging it again", app)
        val decision = foregroundAppMonitor.publishNow(
            app, isFullScreen = true, nowMs = SystemClock.uptimeMillis()
        )
        if (decision is ForegroundDecision.Changed) {
            mainHandler.removeCallbacks(settleForegroundApp)
            dispatchForegroundApp(decision)
        } else if (foregroundAppMonitor.currentPackage == app) {
            redispatchForegroundApp()
        }
    }

    /**
     * A window that does not fill the screen holds the focus, [app]'s or that of nobody known. An
     * app that is still starting behind such a window is not in the list of windows; if the one
     * before was left, the window speaks for itself.
     */
    private fun judgeDialog(
        app: String? = null,
        hasPassedLauncher: Boolean = foregroundAppMonitor.hasPassedLauncher,
    ) {
        val behind = appFillingScreen()
        Timber.d("dialog of $app over $behind in front, launcher passed=$hasPassedLauncher")
        GrayscaleAppsFeature.onDialogSettled(this, behind ?: app, behind != null || hasPassedLauncher)
    }

    /**
     * Hands the app that plays on in a small window (picture-in-picture) to the budgets, and closes
     * the window once the app is locked: no block screen can go over it, since it is not the app in
     * front. The system offers screen readers a way to close such a window, and that is the one
     * taken here. Returns the app in the small window.
     */
    private fun judgePictureInPicture(): String? {
        mainHandler.removeCallbacks(judgePictureInPicture)
        val root = kotlin.runCatching {
            windows.firstOrNull { it.isInPictureInPictureMode }?.root
        }.onFailure { Timber.w(it, "Could not read the small window") }.getOrNull()
        val app = root?.packageName?.toString()
        Rules.onPictureInPicture(app)
        // a window that is swiped away can still be listed at its last event
        if (root != null) mainHandler.postDelayed(judgePictureInPicture, SMALL_WINDOW_CHECK_MS)
        if (app == null || app !in DisableAppsFeature.blockedApps()) return app
        val closed = root.performAction(AccessibilityNodeInfo.ACTION_DISMISS)
        Timber.i("%s is locked, closing its small window: %b", app, closed)
        if (closed) DisableAppsFeature.onSmallWindowClosed(this, app)
        return app
    }

    /**
     * Whether [app] is on the screen without the window with [windowId], which belongs over it.
     * Null when the app is not to be seen either: the list leaves out what is covered, so under
     * the notification shade both are missing, and it is empty while windows are not watched. A
     * dialog or panel of the app hides its own screen from the list too, and then holds the focus.
     */
    fun isKeptOffScreen(windowId: Int, app: String): Boolean? = kotlin.runCatching {
        val shown = windows
        when {
            windowId < 0 -> null
            shown.any { it.id == windowId } -> false
            shown.any {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                        (it.isFocused || coversScreen(it)) &&
                        it.root?.packageName?.toString() == app
            } -> true
            else -> null
        }
    }.onFailure { Timber.w(it, "Could not look for the block screen") }.getOrNull()

    /** The app whose window fills the screen, the topmost one, whatever lies over it. */
    private fun appFillingScreen(): String? = kotlin.runCatching {
        windows.firstOrNull {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && coversScreen(it)
        }?.root?.packageName?.toString()
    }.onFailure { Timber.w(it, "Could not read the window behind the dialog") }.getOrNull()

    /**
     * The app whose window has the input focus, or null when no app's window has it (the
     * notification shade, the lock screen) or the windows cannot be read.
     */
    private fun focusedApp(): String? = kotlin.runCatching {
        val window = focusedWindow() ?: return@runCatching null
        val root = window.root ?: return@runCatching null
        root.packageName?.toString().also { root.recycle() }
    }.onFailure { Timber.w(it, "Could not read the focused window") }.getOrNull()

    private fun isScreenOn(): Boolean = getSystemService(PowerManager::class.java).isInteractive

    private fun focusedWindow(): AccessibilityWindowInfo? = windows.firstOrNull {
        it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused
    }

    private fun focusedWindowCoversScreen(): Boolean = kotlin.runCatching {
        focusedWindow()?.let(::coversScreen)
    }.onFailure { Timber.w(it, "Could not measure the focused window") }.getOrNull() ?: false

    /**
     * Whether [window] takes up the screen, give or take the system bars and a camera cutout. A
     * dialog, a tall panel or a half of a split screen does not.
     */
    private fun coversScreen(window: AccessibilityWindowInfo): Boolean {
        val bounds = Rect().also { window.getBoundsInScreen(it) }
        val screen = Point()
        @Suppress("DEPRECATION")
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            .getRealSize(screen)
        return bounds.width().toLong() * bounds.height() >= screen.x.toLong() * screen.y * 85 / 100
    }

    /**
     * Asks for window changes, and for the list of windows they come with, only while a group is
     * on, see [watchesFocus]. Not declared in the service XML for that reason: if this fails, what
     * is in front is known from the window events alone.
     */
    private fun updateWindowEvents(needed: Boolean) {
        val info = serviceInfo ?: return
        val windowsChanged = AccessibilityEvent.TYPE_WINDOWS_CHANGED
        val interactiveWindows = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        val asked = info.eventTypes and windowsChanged != 0
        val listed = info.flags and interactiveWindows != 0
        if (asked == needed && listed == needed) return
        if (needed) {
            info.eventTypes = info.eventTypes or windowsChanged
            info.flags = info.flags or interactiveWindows
        } else {
            info.eventTypes = info.eventTypes and windowsChanged.inv()
            info.flags = info.flags and interactiveWindows.inv()
            mainHandler.removeCallbacks(judgeFocusedApp)
            mainHandler.removeCallbacks(judgePictureInPicture)
        }
        kotlin.runCatching { serviceInfo = info }
            .onFailure { Timber.w(it, "Could not update the window change events") }
    }

    /**
     * Called when the service is interrupted. This is not used by DetoxDroid (however, [onDestroy]
     * is used to handle all cleanup operations).
     */
    override fun onInterrupt() {
        Timber.w("DetoxDroidAccessibilityService: onInterrupt")
    }

    /**
     * Encourages the system to restart the service if it is killed.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Timber.i("DetoxDroidAccessibilityService: onStartCommand flags=$flags startId=$startId")
        return START_STICKY
    }

    /**
     * The system lets go of the service when it leaves the list of enabled ones, switched off in
     * the system settings or by a phone's security app. [AccessibilityServiceController.activate]
     * also starts it, and a started service outlives that: it would hear of no app any more while
     * DetoxDroid still says it runs, and what it suspended would stay suspended. So it stops
     * itself, which ends in [onDestroy] like every other way of switching it off.
     */
    override fun onUnbind(intent: Intent?): Boolean {
        Timber.i("DetoxDroidAccessibilityService: onUnbind")
        stopSelf()
        return super.onUnbind(intent)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        Timber.i("DetoxDroidAccessibilityService: onTaskRemoved")
        super.onTaskRemoved(rootIntent)
    }

    override fun onLowMemory() {
        Timber.w("DetoxDroidAccessibilityService: onLowMemory")
        super.onLowMemory()
    }

    override fun onTrimMemory(level: Int) {
        Timber.w("DetoxDroidAccessibilityService: onTrimMemory level=$level")
        super.onTrimMemory(level)
    }

    /**
     * Called whenever a hardware button is pressed. This is used to detect the pause button (if
     * configured) and pause the service if it is pressed for more than 2 seconds.
     * @see PauseButtonFeature.hardwareKey
     */
    override fun onKeyEvent(event: KeyEvent?): Boolean {
        event?.let {
            onKeyEventListener?.let { listener ->
                if (listener(event)) {
                    return true // event was handled by listener, consume it
                }
            }
        }
        if (event?.keyCode == PauseButtonFeature.hardwareKey && event.eventTime - event.downTime > 2000) {
            // TODO this currently waits until the key is released, then checks if it was pressed for more than 2 seconds;
            //   it would be better to check if the key is still pressed after 2 seconds and then pause,
            //   but that would need a background thread and come with some resource overhead
            PauseButtonFeature.togglePause(this)
        }
        return super.onKeyEvent(event)
    }

    /**
     * Called when an app is opened. If some conditions are met, it forwards the event to the
     * intersection of [FeaturesProvider.activeFeatures] and [FeaturesProvider.onAppOpenedFeatures].
     */
    private fun handleAppOpenedEvent(accessibilityEvent: AccessibilityEvent) {
        // The timer for the end of a brake does not run while the phone sleeps, so the end is
        // caught here. Before the monitor hears of the new window: releasing the brake re-evaluates
        // the app that was in front, and the new one then arrives once, with its own event. The
        // end of a pause is caught the same way.
        EmergencyBrakeFeature.settle(this)
        PauseButtonFeature.settle()
        // An app can send a last window event after the screen went off. It would count as in front
        // until the screen comes back, which is when what is in front is read anyway.
        if (!isScreenOn()) return
        val signal = WindowSignal(
            packageName = accessibilityEvent.packageName?.toString().orEmpty(),
            className = accessibilityEvent.className?.toString().orEmpty(),
            isFullScreen = accessibilityEvent.isFullScreen,
            isAppWindow = isAppWindow(accessibilityEvent),
        )
        when (val decision = foregroundAppMonitor.onWindow(signal, SystemClock.uptimeMillis())) {
            ForegroundDecision.Unchanged -> {}

            ForegroundDecision.Cancelled -> {
                mainHandler.removeCallbacks(settleForegroundApp)
                // an app that was just left can send one more window event: the focus settles it
                checkLockedAppInFront()
            }

            is ForegroundDecision.Changed -> {
                mainHandler.removeCallbacks(settleForegroundApp)
                dispatchAppOpened(decision.packageName, accessibilityEvent)
                checkLockedAppInFront()
            }

            is ForegroundDecision.Settling -> {
                mainHandler.removeCallbacks(settleForegroundApp)
                mainHandler.postDelayed(settleForegroundApp, decision.delayMs)
            }
        }
    }

    /**
     * Whether the window [event] came from is an app's, going by the list of windows. A volume
     * panel is a window of the system's, but where it comes from a package other than the system
     * UI's and fills the screen, it would pass for an app switch: the screen filter would follow it,
     * and a browser coming back while the panel is still the active window would be read without
     * its page. The list is only there while the windows are watched (see [updateWindowEvents]).
     * Without it, and for a window it does not hold, the event counts as an app's.
     */
    private fun isAppWindow(event: AccessibilityEvent): Boolean {
        if (!watchesFocus()) return true
        val window = kotlin.runCatching { windows.firstOrNull { it.id == event.windowId } }
            .onFailure { Timber.w(it, "Could not read the windows") }
            .getOrNull() ?: return true
        if (window.type == AccessibilityWindowInfo.TYPE_APPLICATION) return true
        Timber.d("%s opened a window of type %d, no app switch", event.packageName, window.type)
        return false
    }

    /**
     * Hands a settled foreground app to the features. The window event it came from is long gone by
     * then, so the features get one that carries what they read off it.
     */
    private fun dispatchForegroundApp(decision: ForegroundDecision.Changed) {
        dispatchAppOpened(
            decision.packageName,
            AccessibilityEventUtil.createEvent(isFullScreen = decision.isFullScreen)
        )
    }

    /**
     * Hands an app that came to the front to the active [OnAppOpenedSubscriptionFeature]s, minus
     * the ones a running pause suspends. For a browser, each feature hears about the website it
     * shows where that is in its list, see [foregroundFor].
     */
    private fun dispatchAppOpened(packageName: String, accessibilityEvent: AccessibilityEvent) {
        if (packageName == this.packageName) {
            CommitmentPasswordFeature.onBackInDetoxDroid()
        } else {
            CommitmentPasswordFeature.onLeftDetoxDroid()
        }
        // usage statistics are pure measurement and keep counting during a pause —
        // a pause only suspends the interventions below. They count apps, never websites.
        UsageStatsTracker.onForegroundApp(packageName)
        // the app that was left has its time booked now, and going home is when the widget is seen
        ScreenTimeSurfaces.requestRefresh(this)
        strandedPages.onAppSwitch(packageName, SystemClock.elapsedRealtime())
        watchWebsites(packageName)
        websiteMonitor.browserPackage?.let { strandedPages.onPageShown(it, websiteMonitor.page) }
        UsageStatsTracker.onWebsite(countedSite(packageName))
        val foreground = Rules.onForeground(packageName, pageInFront(packageName))
        dispatchedSubject = foreground.subject
        dispatchToFeatures(foreground.subject, accessibilityEvent)
        updateWindowEvents(watchesFocus())
    }

    /** Hands [subject] to the active [OnAppOpenedSubscriptionFeature]s a pause does not suspend. */
    private fun dispatchToFeatures(subject: String, accessibilityEvent: AccessibilityEvent) {
        FeaturesProvider.activeFeatures.intersect(FeaturesProvider.onAppOpenedFeatures).forEach {
            if (PauseButtonFeature.isFeaturePaused(it as Feature)) return@forEach
            (it as OnAppOpenedSubscriptionFeature).onAppOpened(this, subject, accessibilityEvent)
        }
    }

    /**
     * Judges the app in front again without a window event: a budget ran out, a group's window
     * opened or closed, a group was edited, a pause ended. The budgets and the features see it as
     * if the app had just come to the front, the usage statistics do not.
     */
    fun redispatchForegroundApp() {
        if (watchesFocus() && isScreenOn()) judgePictureInPicture()
        val app = foregroundAppMonitor.currentPackage
        if (app.isEmpty()) return
        watchWebsites(app)
        val foreground = Rules.onForeground(app, pageInFront(app))
        dispatchedSubject = foreground.subject
        whileRedispatching { dispatchToFeatures(foreground.subject, foregroundEvent()) }
        updateWindowEvents(watchesFocus())
    }

    /**
     * Runs [block], which hands the app in front to the features once more. They can tell it from
     * an app being opened by [isRedispatching].
     */
    fun whileRedispatching(block: () -> Unit) {
        redispatching = true
        try {
            block()
        } finally {
            redispatching = false
        }
    }

    /** True while [whileRedispatching] hands the app in front to the features once more. */
    @Volatile
    private var redispatching = false

    /**
     * The browser in front shows another page. The budgets hear of it either way; the features
     * only when it changes what they are told is in front, otherwise they are still in the same
     * browser.
     */
    private fun dispatchWebsiteChange() {
        val app = foregroundAppMonitor.currentPackage
        if (app != websiteMonitor.browserPackage) return
        strandedPages.onPageShown(app, websiteMonitor.page)
        UsageStatsTracker.onWebsite(countedSite(app))
        val foreground = Rules.onForeground(app, websiteMonitor.page)
        if (dispatchedSubject == foreground.subject) {
            LockHeadsUp.onPageChanged()
            return
        }
        dispatchedSubject = foreground.subject
        dispatchToFeatures(foreground.subject, AccessibilityEventUtil.createEvent(isFullScreen = true))
    }

    /**
     * The site the browser [app] shows, for the time on websites in the usage stats, or null when
     * [app] shows none or the user does not have websites counted.
     */
    private fun countedSite(app: String): String? {
        if (!UsageStatsSettings.countWebsites || app != websiteMonitor.browserPackage) return null
        return websiteMonitor.page?.let(Websites::siteOf)
    }

    /**
     * Follows the websites of [app] when it is a browser and websites matter to some active group
     * (see [Websites.matterTo]), or the user has the time on them counted. Otherwise the address
     * bar is never read and no content change is asked for. Under a brake every switched-on
     * group counts, as what it lists decides what the brake does, and so does the brake's own
     * list.
     */
    private fun watchWebsites(app: String) {
        val braking = EmergencyBrakeFeature.isBraking()
        val brake = EmergencyBrakeFeature.takeIf { braking && it.graysOthers }
        val counting = if (braking) RuleGroups.enabled() else RuleGroups.active()
        val groups = (counting + listOfNotNull<SupportsAppExceptionsFeature>(brake))
            .filter(Websites::matterTo)
        val collections = groups
            .flatMap { it.appExceptions.mapNotNull(Websites::collectionOf) }
            .toSet()
        if (collections.isNotEmpty()) {
            // a collection that is still loading cannot match yet, so the page is judged again
            // once it is in
            WebsiteCollections.prefetch(collections) {
                mainHandler.post { websiteMonitor.recheck(0L) }
            }
        }
        websiteMonitor.onForegroundApp(
            app, watch = groups.isNotEmpty() || UsageStatsSettings.countWebsites
        )
        updateWebsiteEvents(websiteMonitor.browserPackage != null)
    }

    /**
     * Asks for window content changes only while a browser whose websites matter is in front. They
     * are by far the busiest event type, and nothing else here needs them. Not declared in the
     * service XML for that reason: if this fails, websites go unrecognised and nothing else changes.
     */
    private fun updateWebsiteEvents(needed: Boolean) {
        val info = serviceInfo ?: return
        val contentChanged = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        if ((info.eventTypes and contentChanged != 0) == needed) return
        info.eventTypes = if (needed) {
            info.eventTypes or contentChanged
        } else {
            info.eventTypes and contentChanged.inv()
        }
        kotlin.runCatching { serviceInfo = info }
            .onFailure { Timber.w(it, "Could not update the content change events") }
    }

    /**
     * Called when a scroll event is detected. It does some calculations to detect whether the event
     * is relevant and does some preprocessing before forwarding it to the intersection of
     * [FeaturesProvider.activeFeatures] and [FeaturesProvider.onScrollEventFeatures].
     */
    private fun handleScrollEvent(
        accessibilityEvent: AccessibilityEvent, viewIdResourceName: String?
    ) {
        val scrollViewSize = when {
            accessibilityEvent.itemCount > 0 -> accessibilityEvent.itemCount
            else -> accessibilityEvent.maxScrollY
        }

        // dispose scroll events that contain too less information
        if (scrollViewSize == -1 ||
            accessibilityEvent.className == null || accessibilityEvent.packageName == null
        ) {
            return
        }

        val scrollViewId =
            OnScrollEventSubscriptionFeature.calculateScrollViewId(
                accessibilityEvent, viewIdResourceName
            )

        val app = accessibilityEvent.packageName.toString()
        // a scroll in a browser is a scroll in the website the groups list it under, like a switch
        val subject = if (app == foregroundAppMonitor.currentPackage) {
            dispatchedSubject ?: app
        } else {
            app
        }
        FeaturesProvider.activeFeatures.intersect(FeaturesProvider.onScrollEventFeatures).forEach {
            if (PauseButtonFeature.isFeaturePaused(it as Feature)) return@forEach
            (it as OnScrollEventSubscriptionFeature).onScrollEvent(
                this,
                subject,
                scrollViewId,
                scrollViewSize = scrollViewSize,
                viewIdResourceName = viewIdResourceName,
                accessibilityEvent = accessibilityEvent
            )
        }
    }

    /**
     * Called when the service is destroyed. It pauses all features and unregisters the screen
     * turned off receiver, then sets the [instance] to null and updates the [state].
     *
     * If the Commitment Password feature is active, triggers the accessibility disabled warning
     * to prevent the user from bypassing their commitment.
     */
    override fun onDestroy() {
        Timber.i("DetoxDroidAccessibilityService: onDestroy")
        super.onDestroy()

        UsageStatsTracker.shutdown()
        ForceStopRecovery.recordRunning(this, false)

        mainHandler.removeCallbacks(settleForegroundApp)
        mainHandler.removeCallbacks(judgeFocusedApp)
        mainHandler.removeCallbacks(judgePictureInPicture)
        mainHandler.removeCallbacks(reevaluateAgain)
        websiteMonitor.reset()
        // pausing stops the budgets as well: nothing is in front of a service that is gone
        PauseButtonFeature.pauseFeatures(this, stop = true)
        kotlin.runCatching { unregisterReceiver(screenTurnedOffReceiver) }
        kotlin.runCatching { unregisterReceiver(screenTurnedOnReceiver) }
        kotlin.runCatching { unregisterReceiver(installedAppsReceiver) }
        contentResolver.unregisterContentObserver(enabledKeyboardsObserver)

        val cpRequiresWarning = kotlin.runCatching {
            CommitmentPasswordFeature.isActivated && !CommitmentPasswordFeature.isSessionUnlocked()
        }.getOrDefault(false)
        if (cpRequiresWarning) {
            DeviceAdminRevokedWarningActivity.requireAccessibilityWarning(this)
            DeviceAdminRevokedWarningActivity.launch(
                this, DeviceAdminRevokedWarningActivity.WarningReason.ACCESSIBILITY_DISABLED
            )
        }

        instance = null
        updateState()
    }

    private var isInForeground = false

    private fun startForegroundService() {
        val isPausing = PauseButtonFeature.isPausing()
        val isBraking = EmergencyBrakeFeature.isBraking()
        // the notification being there says that DetoxDroid runs; only a pause or a brake has
        // something to say below the title, namely when it ends
        val stateText = when {
            isBraking -> getString(R.string.home_state_braking, EmergencyBrakeFeature.endsAtText())
            // the actual end of the pause instead of a bare "Paused"
            isPausing -> getString(R.string.home_state_paused, PauseButtonFeature.endsAtText())
            else -> null
        }
        // Reading the usage records blocks, so they are read off the main thread and the refresh
        // comes back through updateForegroundNotification(). Until then the title is the app name.
        val today = ScreenTimeSurfaces.today
        if (today == null) ScreenTimeSurfaces.refreshIfStale(this)
        val title = today?.let {
            getString(
                R.string.app_notification_screenTime,
                it.screenTimeMs.milliseconds.toHrMinString(this)
            )
        } ?: getString(R.string.app_displayName)
        // below the title: the state, then what is left of each budget. One line collapsed, all
        // of them expanded. Which apps the time went to is for the statistics screen it opens.
        val lines = listOfNotNull(stateText) + today?.budgets.orEmpty().map {
            getString(R.string.app_notification_budget, it.name, it.leftText(this))
        }

        fun NotificationCompat.Builder.withStatus(text: String?) = apply {
            setContentTitle(title)
            text?.let { setContentText(it) }
            setSmallIcon(R.drawable.ic_pause)
            // the timestamp of the last refresh says nothing, a countdown does
            setShowWhen(isBraking || isPausing)
            if (isBraking || isPausing) {
                // live countdown to the end of the brake or the pause in the collapsed notification
                setWhen(
                    if (isBraking) EmergencyBrakeFeature.endsAtWallClock()
                    else PauseButtonFeature.pauseUntil
                )
                setUsesChronometer(true)
                setChronometerCountDown(true)
            }
        }

        val builder = NotificationCompat.Builder(this, DetoxDroidApplication.SERVICE_CHANNEL_ID)
            .withStatus(lines.firstOrNull())
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            // the title changes with every refresh, which must not make a sound each time
            .setOnlyAlertOnce(true)
            .setContentIntent(MainActivity.openUsageStatsIntent(this))
            // a lock screen that hides notification content still gets the total and the state,
            // just not the groups
            .setPublicVersion(
                NotificationCompat.Builder(this, DetoxDroidApplication.SERVICE_CHANNEL_ID)
                    .withStatus(stateText).build()
            )
        if (lines.size > 1) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
        }
        if (EmergencyBrakeFeature.canUndo()) {
            builder.addAction(
                R.drawable.ic_brake,
                getString(R.string.feature_brake_undo),
                EmergencyBrakeReceiver.undoIntent(this)
            )
        }
        // Only offer the pause/resume action when the Pause feature is actually enabled, and not
        // under a brake, which refuses a pause.
        if (PauseButtonFeature.isActivated && !isBraking) {
            val pauseIntent = Intent(this, PauseInteractionService::class.java).apply {
                action = "com.flx_apps.digitaldetox.ACTION_PAUSE"
            }
            val pausePendingIntent = android.app.PendingIntent.getService(
                this,
                0,
                pauseIntent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                R.drawable.ic_pause,
                getString(
                    if (isPausing) R.string.app_notification_action_resume
                    else R.string.app_notification_action_pause
                ),
                pausePendingIntent
            )
        }

        val notification: Notification = builder.build()
        try {
            // ID 101 is an arbitrary constant; the specialUse type matches the manifest declaration
            // (required on targetSdk >= 34, ignored on older devices).
            ServiceCompat.startForeground(
                this, 101, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
            // the screen time refreshes repost the notification every minute or so
            if (!isInForeground) Timber.i("Service moved to foreground")
            isInForeground = true
        } catch (e: Exception) {
            Timber.e(e, "Failed to start foreground service")
        }
    }

    /**
     * Whether the service runs in the foreground with its notification: when the user opted into
     * the keepalive, while the Pause feature is on (its notification carries the pause action), or
     * under a brake. Otherwise it stays a plain bound service.
     */
    val showsNotification: Boolean
        get() = ReliabilitySettings.keepServiceAliveEnabled || PauseButtonFeature.isActivated ||
                EmergencyBrakeFeature.isBraking()

    /**
     * Updates the foreground notification (e.g., when pause state changes)
     */
    fun updateForegroundNotification() {
        if (showsNotification) {
            startForegroundService()
        } else {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            isInForeground = false
        }
    }
}
