package com.flx_apps.digitaldetox.features

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.flx_apps.digitaldetox.DetoxDroidApplication
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.data.DataStoreProperty
import com.flx_apps.digitaldetox.data.DataStorePropertyTransformer
import com.flx_apps.digitaldetox.feature_types.BrakeAwareFeature
import com.flx_apps.digitaldetox.feature_types.Feature
import com.flx_apps.digitaldetox.feature_types.FeatureTexts
import com.flx_apps.digitaldetox.feature_types.LockableFeature
import com.flx_apps.digitaldetox.feature_types.NeedsDrawOverlayPermissionFeature
import com.flx_apps.digitaldetox.feature_types.NeedsPermissionsFeature
import com.flx_apps.digitaldetox.feature_types.OnAppOpenedSubscriptionFeature
import com.flx_apps.digitaldetox.feature_types.OnScreenTurnedOffSubscriptionFeature
import com.flx_apps.digitaldetox.feature_types.PausableFeature
import com.flx_apps.digitaldetox.rules.BrakeMode
import com.flx_apps.digitaldetox.rules.RuleGroups
import com.flx_apps.digitaldetox.rules.Rules
import com.flx_apps.digitaldetox.system_integration.AppSuspender
import com.flx_apps.digitaldetox.system_integration.DetoxDroidAccessibilityService
import com.flx_apps.digitaldetox.system_integration.DetoxDroidDeviceAdminReceiver
import com.flx_apps.digitaldetox.system_integration.OverlayService
import com.flx_apps.digitaldetox.ui.screens.feature.disable_apps.AppDisabledOverlayService
import com.flx_apps.digitaldetox.ui.screens.feature.disable_apps.DisableAppsFeatureSettingsSection
import com.flx_apps.digitaldetox.ui.screens.feature.disable_apps.WaitBeforeOpeningActivity
import com.flx_apps.digitaldetox.ui.screens.feature.disable_apps.WaitBeforeOpeningOverlayService
import com.flx_apps.digitaldetox.ui.screens.feature.disable_apps.lockNotice
import com.flx_apps.digitaldetox.util.DailyAppCounter
import com.flx_apps.digitaldetox.websites.Websites
import timber.log.Timber

/**
 * How a locked app is kept out of reach.
 *
 * [BLOCK] draws a screen over it and needs the overlay permission, which anyone can grant.
 * [DEACTIVATE] hides it outright and needs device owner, which a phone with any account on it
 * cannot give, so for most people it is not an option at all. [SUSPEND] sits between the two: the
 * app is greyed out in the launcher and refuses to start, and all it needs is Shizuku.
 * @see NeedsPermissionsFeature
 * @see android.Manifest.permission.SYSTEM_ALERT_WINDOW
 * @see android.Manifest.permission.BIND_DEVICE_ADMIN
 * @see AppSuspender
 */
enum class DisableAppsMode {
    DEACTIVATE, BLOCK, SUSPEND,
}

val DisableAppsFeatureId = Feature.createId(DisableAppsFeature::class.java)

/**
 * Runs the wait and the lock steps of the groups (see [com.flx_apps.digitaldetox.rules.Step]).
 * Which apps and websites, when, and after how much use is the groups' business; what happens then
 * is decided here: a wait screen before an open, and once a group's lock has taken hold a block
 * screen, a suspension or a hidden launcher icon, depending on [operationMode].
 *
 * The feature is on whenever a switched-on group uses one of its steps.
 */
object DisableAppsFeature : Feature(), OnAppOpenedSubscriptionFeature,
    OnScreenTurnedOffSubscriptionFeature,
    NeedsPermissionsFeature by NeedsDrawOverlayPermissionFeature(),
    LockableFeature, PausableFeature, BrakeAwareFeature {
    override val texts: FeatureTexts = FeatureTexts(
        title = R.string.feature_disableApps,
        subtitle = R.string.feature_disableApps_subtitle,
        description = R.string.feature_disableApps_description,
    )
    override val iconRes: Int = R.drawable.ic_disable_app
    override val settingsContent: @Composable () -> Unit = {
        DisableAppsFeatureSettingsSection()
    }

    /** On while any switched-on group waits or locks; the groups are the switch. */
    override var isActivated: Boolean
        get() = Rules.usesFeature(this)
        set(@Suppress("UNUSED_PARAMETER") value) {}

    /**
     * The apps the user has sat out the wait for since the screen last turned on. They open right
     * away until then, so switching back and forth between apps doesn't cost a wait every time,
     * while picking the phone up again does.
     */
    private val waitedForApps = mutableSetOf<String>()

    /**
     * Lets [packageName] open without a wait until the screen turns off. Called when the user has
     * waited and chooses to open the app.
     */
    fun skipWaitUntilScreenOff(packageName: String) {
        waitedForApps += packageName
    }

    /**
     * A website the user chose not to wait for. Leaving the wait screen returns to the browser, and
     * when the browser shows that website again right then, it goes back from it instead of
     * starting the wait over.
     */
    private var leavingWebsite: String? = null

    /** Called when the user leaves the wait for the website [entry], see [leavingWebsite]. */
    fun leaveWebsiteOnReturn(entry: String) {
        leavingWebsite = entry
    }

    /**
     * How a locked app is kept out of reach. By default [DisableAppsMode.BLOCK], because
     * [DisableAppsMode.DEACTIVATE] requires the DEVICE_ADMIN permission, which has to be granted by
     * the user from the computer using adb.
     * @see DisableAppsMode
     */
    var operationMode: DisableAppsMode by DataStoreProperty(
        key = stringPreferencesKey("${id}_disableAppsMode"),
        DisableAppsMode.BLOCK,
        dataTransformer = DataStorePropertyTransformer.EnumStorePropertyTransformer(DisableAppsMode::class.java)
    )

    /**
     * Whether a lock that is about to take hold on what is in front is announced a few minutes
     * ahead, see [LockHeadsUp].
     */
    var warnsBeforeLock: Boolean by DataStoreProperty(
        booleanPreferencesKey("${id}_warnsBeforeLock"), true
    )

    /**
     * Per-app count of app-open blocks triggered today. Resets automatically at midnight and is
     * persisted into the usage-stats database by the snapshot worker.
     */
    val blockCounter = DailyAppCounter()

    /**
     * The apps this feature has hidden through device admin and not shown again. Persisted: a
     * hidden app stays hidden across a restart and has to be found again to be shown.
     */
    private var hiddenApps: Set<String> by DataStoreProperty(
        stringSetPreferencesKey("${id}_hiddenApps"), emptySet()
    )

    /** How long the block screen gets to turn up on the screen, and how often that is looked at. */
    private const val HIDDEN_CHECK_MS = 300L
    private const val HIDDEN_LOOKS = 2
    private const val UNCLEAR_LOOKS = 10

    /** The subject the block screen was last put over, while it may still be up. */
    private var blockScreenOver: String? = null

    /**
     * How long the way home from a locked app takes at most. The app keeps the focus for a moment
     * and can send a last window event, and a block screen for either would come up over the home
     * screen.
     */
    private const val LEAVING_MS = 1500L

    private var leavingApp: String? = null
    private var leavingSinceMs = 0L

    /** The block screen over [app] was closed, and the home screen is on its way. */
    fun onLeavingApp(app: String) {
        leavingApp = app
        leavingSinceMs = SystemClock.elapsedRealtime()
    }

    /** Whether [app] is still on its way off the screen, see [LEAVING_MS]. */
    fun isLeaving(app: String): Boolean = app == leavingApp &&
            SystemClock.elapsedRealtime() - leavingSinceMs < LEAVING_MS

    /** Whether locks are enforced right now: DetoxDroid runs and the feature is neither off nor paused. */
    private fun isEnforcing(): Boolean = DetoxDroidAccessibilityService.instance != null &&
            isActive() && !PauseButtonFeature.isFeaturePaused(this)

    /**
     * The apps that are locked right now: named by a group whose lock has taken hold. Opening one
     * ends on the block screen, or finds it deactivated or suspended. None while DetoxDroid is not
     * running or the feature is paused.
     */
    fun blockedApps(): Set<String> = if (isEnforcing()) Rules.lockedApps() else emptySet()

    /**
     * Whether the app in front is worth checking beyond what the window events say, see
     * [needsJudging]: some group can lock an app.
     */
    fun watchesFocus(): Boolean = isEnforcing() && lockableApps().isNotEmpty()

    /**
     * Whether [app], which holds the focus according to the system's list of windows, has to be
     * judged again although no window event named it. Either it is locked and no block screen is
     * up, because the block screen came down for a window that has gone again (a screenshot
     * preview, an edge panel, the home screen on the way back) and the app did not announce its
     * return. Or a block screen is still up over another app while [app] is not locked. A website's
     * block screen is left alone: the browser holds the focus under it either way.
     */
    fun needsJudging(app: String): Boolean {
        if (!isEnforcing()) return false
        val locked = app in Rules.lockedApps()
        if (!AppDisabledOverlayService.isUp) return locked
        val over = blockScreenOver ?: return false
        return !locked && over != app && !Websites.isWebsite(over)
    }

    /**
     * The block screen left the screen. Whatever took it down, the app in front is looked at once
     * the windows hold still, see [needsJudging]. Not when it never made it onto the screen (no
     * overlay permission): trying again would only fail again.
     */
    fun onBlockScreenGone(wasShown: Boolean) {
        val over = blockScreenOver
        if (!AppDisabledOverlayService.isUp) blockScreenOver = null
        if (wasShown) {
            DetoxDroidAccessibilityService.instance?.checkLockedAppInFront()
            return
        }
        // it could not be drawn at all, which must not leave the locked app open: out of it, the
        // way its Close button would have taken
        val service = DetoxDroidAccessibilityService.instance ?: return
        if (over == null || !isEnforcing()) return
        if (Websites.isWebsite(over)) {
            service.leaveWebsite()
        } else if (over in Rules.lockedApps()) {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        }
    }

    /**
     * Every app a switched-on group can lock, whether its lock has taken hold or not, and the
     * apps of the groups a brake locks.
     */
    private fun lockableApps(): Set<String> = RuleGroups.enabled()
        .filter { (it.locks || it.brakeMode == BrakeMode.LOCK) && it.canHoldBackApps }
        .flatMapTo(mutableSetOf()) { Websites.appsOf(it.appExceptions) }

    /**
     * A brake takes the locked apps away the moment it is pulled, where the mode can do that
     * without one of them being opened first, and its end hands back what is no longer locked.
     * Blocking has nothing to do here: its screen goes up when a locked app is opened.
     */
    override fun onBrakeChanged(context: Context) {
        syncHeldBackApps(context)
    }

    /**
     * Whether an app may be held back by the wait right now. Not over the lock screen, where the
     * wait screen cannot show: an app there is nearly always taking a call, and the lock screen
     * would cover it. Not while the phone rings or is in a call either, whose screen must never
     * end up behind a wait.
     */
    private fun mayHoldBack(context: Context): Boolean {
        val keyguardLocked =
            context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        val audioMode =
            context.getSystemService(AudioManager::class.java)?.mode ?: AudioManager.MODE_NORMAL
        when {
            keyguardLocked -> Timber.i("No wait over the lock screen")
            audioMode != AudioManager.MODE_NORMAL -> Timber.i("No wait in audio mode %d", audioMode)
            else -> return true
        }
        return false
    }

    /**
     * Nothing may be held back while the feature is not enforcing, so a suspension left over from
     * an earlier run is handed back here. The budget that was used up when it was made has reset
     * in the meantime, or the schedule that justified it has closed, or the mode has changed.
     */
    override fun onStart(context: Context) {
        releaseSuspendedAppsIfEntitled()
        // hidden apps are not looked at again until a schedule changes something, and one that
        // closed while DetoxDroid was not running would keep them hidden until it opens and
        // closes once more
        if (operationMode == DisableAppsMode.DEACTIVATE) syncHeldBackApps(context)
    }

    override fun onPause(context: Context) {
        waitedForApps.clear()
        LockHeadsUp.cancel()
        WaitBeforeOpeningOverlayService.stop(context)
        // nothing takes a block screen down while the feature is paused or has nothing left to
        // lock (a brake that ends), and it would stay over an app nothing locks any more
        if (blockScreenOver != null) {
            blockScreenOver = null
            context.stopService(Intent(context, AppDisabledOverlayService::class.java))
        }
        if (operationMode == DisableAppsMode.DEACTIVATE) {
            // whatever is hidden comes back when DetoxDroid is paused
            setAppsDeactivated(context, lockableApps() + hiddenApps, false)
        }
        AppSuspender.releaseAll()
    }

    /**
     * Hands back anything that is still suspended but should not be. A suspension outlives our
     * process and the Shizuku session that made it, and nothing in the system lifts it on its own,
     * so every path that could have ended the enforcement calls this and the periodic service
     * check calls it again, for the case where Shizuku was gone when it happened.
     */
    fun releaseSuspendedAppsIfEntitled() {
        if (!AppSuspender.hasSuspendedApps) return
        // enforcing, not just switched on: DetoxDroid switched off, paused or not running holds
        // nothing back, whatever the groups would lock
        val stillLocked = if (isEnforcing() && operationMode == DisableAppsMode.SUSPEND) {
            Rules.lockedApps()
        } else {
            emptySet()
        }
        AppSuspender.releaseAllExcept(stillLocked)
    }

    /**
     * What the groups lock changed without an app being opened: a window opened or closed, a new
     * budget window began, a group was edited, switched off or deleted. The modes that keep apps
     * away without a block screen are brought in line; the block screen needs nothing, it goes up
     * when a locked app is opened.
     */
    fun onLocksChanged(context: Context) {
        if (!isActive() || PauseButtonFeature.isFeaturePaused(this)) return
        syncHeldBackApps(context)
    }

    /**
     * Brings the suspended and hidden apps in line with what the groups lock right now, for the
     * modes that keep apps away without a block screen.
     */
    private fun syncHeldBackApps(context: Context) {
        when (operationMode) {
            DisableAppsMode.BLOCK -> {}
            DisableAppsMode.SUSPEND -> {
                val locked = Rules.lockedApps()
                AppSuspender.releaseAllExcept(locked)
                AppSuspender.suspend(locked)
            }

            DisableAppsMode.DEACTIVATE -> {
                val locked = Rules.lockedApps()
                setAppsDeactivated(context, hiddenApps - locked, false)
                setAppsDeactivated(context, locked, true)
            }
        }
    }

    /**
     * When an app or website comes to the front, the groups say whether it waits, opens or is
     * locked. The wait comes first, unless the app has been waited for since the screen last came
     * on; a lock that has taken hold wins over the wait. A block screen that is still up over
     * something no longer locked comes down: the page under it changed, or the budget reset.
     */
    override fun onAppOpened(
        context: Context, packageName: String, accessibilityEvent: AccessibilityEvent
    ) {
        // whatever was let through before is no longer what is in front, or is judged again
        LockHeadsUp.cancel()
        // a wait drawn over the app before must not stay over this one
        if (!WaitBeforeOpeningOverlayService.isUpOver(packageName)) {
            WaitBeforeOpeningOverlayService.stop(context)
        }
        val leaving = leavingWebsite
        leavingWebsite = null
        if (packageName == leaving) {
            DetoxDroidAccessibilityService.instance?.leaveWebsite()
            return
        }
        val decision = Rules.lockDecision(packageName)
        if (decision !is Rules.LockDecision.Wait) WaitBeforeOpeningOverlayService.stop(context)
        if (decision !is Rules.LockDecision.Locked && blockScreenOver != null) {
            blockScreenOver = null
            context.stopService(Intent(context, AppDisabledOverlayService::class.java))
        }
        when (decision) {
            Rules.LockDecision.NotCovered -> {
                // a suspended app cannot report its own window events, so a budget that reset
                // or a window that closed reaches the locked apps on the next other app
                releaseSuspendedAppsIfEntitled()
                // a group outside its schedule covers nothing yet, and one that locks from its
                // first minute takes the app in front with it when it opens
                LockHeadsUp.watch(packageName)
            }

            is Rules.LockDecision.Wait -> {
                // not on a re-evaluation: the app is in front already, and the wait is for an open
                val opening = !DetoxDroidAccessibilityService.isRedispatching
                if (opening && packageName !in waitedForApps && mayHoldBack(context)) {
                    WaitBeforeOpeningActivity.start(
                        context, packageName, decision.waitMs,
                        label = DetoxDroidAccessibilityService.instance?.currentWebsiteName()
                            ?.takeIf { Websites.isWebsite(packageName) }
                    )
                } else {
                    LockHeadsUp.watch(packageName)
                }
            }

            is Rules.LockDecision.Open -> {
                // the groups count the time and come back through reevaluateForeground when the
                // budget runs out; until then the lock is announced as it comes near
                LockHeadsUp.watch(packageName)
            }

            is Rules.LockDecision.Locked -> if (isLeaving(packageName)) {
                // judged again until the way home is over, in case the app is there to stay
                DetoxDroidAccessibilityService.instance?.checkLockedAppInFront()
            } else {
                enforceOn(context, packageName)
            }
        }
    }

    /**
     * Applies the configured [operationMode] to [packageName]: shows the blocking overlay or takes
     * the locked apps away through device admin or Shizuku. A website cannot be deactivated or
     * suspended, so it gets the block screen in every mode. So does an app while Shizuku is not
     * running, which it is not after every reboot until started again: a lock that cannot suspend
     * blocks rather than letting the app through.
     *
     * A suspension does not close an app that is open already: the system only stops it from
     * being started again. So in that mode the app in front gets the block screen as well, or,
     * without the overlay permission, the home screen. A suspended app cannot come to the front,
     * so this only happens when its lock took hold while it was open, or the suspension did not.
     */
    private fun enforceOn(context: Context, packageName: String) {
        blockCounter.increment(packageName)
        val mode = when {
            Websites.isWebsite(packageName) -> DisableAppsMode.BLOCK
            operationMode == DisableAppsMode.SUSPEND && !AppSuspender.isAvailable -> DisableAppsMode.BLOCK
            // hiding needs device owner, which a restored settings file or a cancelled uninstall
            // can leave the mode without
            operationMode == DisableAppsMode.DEACTIVATE &&
                    !DetoxDroidDeviceAdminReceiver.isGranted(context) -> DisableAppsMode.BLOCK
            else -> operationMode
        }
        when (mode) {
            DisableAppsMode.BLOCK -> showBlockScreen(context, packageName)
            DisableAppsMode.DEACTIVATE -> syncHeldBackApps(context)
            DisableAppsMode.SUSPEND -> {
                syncHeldBackApps(context)
                // a block screen that cannot be drawn sends the user home, see onBlockScreenGone
                showBlockScreen(context, packageName)
            }
        }
    }

    private fun showBlockScreen(context: Context, packageName: String) {
        blockScreenOver = packageName
        val intent = Intent(context, AppDisabledOverlayService::class.java).apply {
            putExtra(OverlayService.EXTRA_RUNNING_APP_PACKAGE_NAME, packageName)
        }
        // refused while the phone is not fully awake: out of the locked app all the same
        if (!OverlayService.start(context, intent)) {
            onBlockScreenGone(wasShown = false)
            return
        }
        lookForBlockScreen()
    }

    /** What lay over the locked app may be gone now, such as the notification shade. */
    fun onWindowsChanged() {
        if (blockScreenOver != null && !hiddenCheckPending) lookForBlockScreen()
    }

    private fun lookForBlockScreen() {
        hiddenLooks = 0
        unclearLooks = 0
        lookAgain()
    }

    private fun lookAgain() {
        mainHandler.removeCallbacks(hiddenCheck)
        hiddenCheckPending = true
        mainHandler.postDelayed(hiddenCheck, HIDDEN_CHECK_MS)
    }

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    /** How often in a row the block screen was not found on the screen, see [leaveIfHidden]. */
    private var hiddenLooks = 0

    /** How often it could not be told, which ends the looking until the windows change. */
    private var unclearLooks = 0

    private var hiddenCheckPending = false

    private val hiddenCheck = Runnable { leaveIfHidden() }

    /**
     * An app can have the system keep every other app's window off its own screens. The Android
     * settings do, and the block screen over them is there without being seen. Where it does not
     * turn up, the lock leads home instead and says why in a toast.
     */
    private fun leaveIfHidden() {
        hiddenCheckPending = false
        val over = blockScreenOver ?: return
        when (AppDisabledOverlayService.isHidden()) {
            false -> return
            null -> {
                hiddenLooks = 0
                if (++unclearLooks < UNCLEAR_LOOKS) lookAgain()
                return
            }
            true -> if (++hiddenLooks < HIDDEN_LOOKS) {
                lookAgain()
                return
            }
        }
        Timber.i("%s keeps the block screen off its own screen, going home", over)
        val context = DetoxDroidApplication.appContext
        val notice = lockNotice(context, over)
        AppDisabledOverlayService.leaveHidden()
        Toast.makeText(context, notice, Toast.LENGTH_LONG).show()
    }

    /** The small window [app] was still playing in is closed because the app is locked. */
    fun onSmallWindowClosed(context: Context, app: String) {
        blockCounter.increment(app)
        Toast.makeText(context, lockNotice(context, app), Toast.LENGTH_LONG).show()
    }

    /**
     * Coming back to the phone counts as a new open, so every app has to be waited for again.
     */
    override fun onScreenTurnedOff(context: Context?) {
        waitedForApps.clear()
        leavingWebsite = null
        LockHeadsUp.cancel()
        // leaving the phone abandons the wait, the app gets a new one when the screen is back on
        context?.let(WaitBeforeOpeningOverlayService::stop)
        releaseSuspendedAppsIfEntitled()
    }

    /**
     * Hides [apps] from the launcher, or shows them again, using the [DevicePolicyManager].
     * "Deactivated" means that the apps are not visible in the launcher anymore and cannot be
     * opened or used in any way.
     * @see DevicePolicyManager.setApplicationHidden
     */
    fun setAppsDeactivated(context: Context, apps: Set<String>, deactivated: Boolean) {
        if (apps.isEmpty() || !DetoxDroidDeviceAdminReceiver.isGranted(context)) return
        Timber.d("Setting apps deactivated: $deactivated for $apps")
        val devicePolicyManager =
            (context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager)
        apps.forEach {
            val appDeactivated = devicePolicyManager.setApplicationHidden(
                ComponentName(context, DetoxDroidDeviceAdminReceiver::class.java), it, deactivated
            )
            Timber.d("Operation on $it was successful: $appDeactivated")
        }
        hiddenApps = if (deactivated) hiddenApps + apps else hiddenApps - apps
    }

    /** Shows every app this feature hid again, whatever the groups say. */
    fun reactivateAllApps(context: Context) {
        setAppsDeactivated(context, lockableApps() + hiddenApps, false)
    }
}
