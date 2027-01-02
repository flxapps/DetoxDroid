package com.flx_apps.digitaldetox.features

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import androidx.compose.runtime.Composable
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.flx_apps.digitaldetox.DetoxDroidApplication
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.data.DataStoreProperty
import com.flx_apps.digitaldetox.data.DataStorePropertyTransformer
import com.flx_apps.digitaldetox.feature_types.Feature
import com.flx_apps.digitaldetox.feature_types.FeatureTexts
import com.flx_apps.digitaldetox.feature_types.PausableFeature
import com.flx_apps.digitaldetox.feature_types.LockableFeature
import com.flx_apps.digitaldetox.feature_types.NeedsPermissionsFeature
import com.flx_apps.digitaldetox.feature_types.NeedsWriteSecureSettingsPermission
import com.flx_apps.digitaldetox.feature_types.OnAppOpenedSubscriptionFeature
import com.flx_apps.digitaldetox.feature_types.OnScreenTurnedOffSubscriptionFeature
import com.flx_apps.digitaldetox.features.GrayscaleAppsFeature.onAppOpened
import com.flx_apps.digitaldetox.rules.Rules
import com.flx_apps.digitaldetox.system_integration.DetoxDroidAccessibilityService
import com.flx_apps.digitaldetox.system_integration.ScreenFilterOverlay
import com.flx_apps.digitaldetox.system_integration.ScreenFilterSpec
import com.flx_apps.digitaldetox.ui.screens.feature.grayscale_apps.GrayscaleAppsFeatureSettingsSection
import com.flx_apps.digitaldetox.ui.screens.nav_host.NavViewModel
import com.flx_apps.digitaldetox.util.AccessibilityEventUtil
import com.flx_apps.digitaldetox.util.RecentEvents
import com.flx_apps.digitaldetox.util.ShizukuUtils
import timber.log.Timber
import java.util.concurrent.Executors

const val DISPLAY_DALTONIZER_ENABLED = "accessibility_display_daltonizer_enabled"
const val DISPLAY_DALTONIZER = "accessibility_display_daltonizer"
const val EXTRA_DIM = "reduce_bright_colors_activated"

/**
 * When the [ScreenFilterOverlay] is used instead of (or on top of) the system grayscale filter.
 * [AUTO] picks it exactly when the real filter is out of reach, so the feature does something
 * useful on a phone that never saw an adb cable, and stays out of the way on one that did.
 */
enum class ScreenFilterMode {
    AUTO, ON, OFF
}

/**
 * Which halves of the screen filter run. Kept as the two switches it maps to rather than as its own
 * stored value, so a preference survives a device that cannot blur.
 */
enum class ScreenFilterEffects {
    SHADE, BLUR, SHADE_AND_BLUR
}

/** Below this the wash is invisible, so the picker starts here rather than at 0. */
const val MinScreenFilterIntensity = 10

/** Blur radius in dp at full intensity: a feed reduced to shapes, headlines still guessable. */
const val MaxScreenFilterBlurDp = 3.5f

/** The most blur an app gets that is gray only because of a brake: a haze, every word readable. */
const val SoftenedBlurDp = 1f

val GrayscaleAppsFeatureId = Feature.createId(GrayscaleAppsFeature::class.java)

/**
 * Runs the gray step of the groups (see [com.flx_apps.digitaldetox.rules.Step]): takes the color
 * out of the app in front while a group says so, with the system color filter, extra dim, the
 * screen filter, or a mix of them. Which apps, when and after how much use is the groups'
 * business; how gray looks is decided here.
 *
 * The feature is on whenever a switched-on group turns something gray.
 */
object GrayscaleAppsFeature : Feature(), OnAppOpenedSubscriptionFeature,
    OnScreenTurnedOffSubscriptionFeature, NeedsPermissionsFeature, LockableFeature,
    PausableFeature {
    override val texts: FeatureTexts = FeatureTexts(
        R.string.feature_grayscale,
        R.string.feature_grayscale_subtitle,
        R.string.feature_grayscale_description,
    )
    override val iconRes: Int = R.drawable.ic_contrast
    override val settingsContent: @Composable () -> Unit = { GrayscaleAppsFeatureSettingsSection() }

    /** On while any switched-on group turns something gray; the groups are the switch. */
    override var isActivated: Boolean
        get() = Rules.usesFeature(this)
        set(@Suppress("UNUSED_PARAMETER") value) {}

    /**
     * Represents, whether the feature's effects (system grayscale and/or the screen filter) are
     * currently applied. We use this variable in order to avoid unnecessary calls to the system
     * settings and to the window manager. The time in grayscale runs while it is set, see
     * [trackGrayscaleTime].
     */
    private var areEffectsActive: Boolean = false
        set(value) {
            field = value
            trackGrayscaleTime()
        }

    /**
     * Tells the usage statistics which app the screen is gray for. With every effect switched off
     * or out of reach [areEffectsActive] is set all the same, but the screen stays in color and no
     * time may run.
     */
    private fun trackGrayscaleTime() {
        val isGray = areEffectsActive && hasPermissions(DetoxDroidApplication.appContext)
        UsageStatsTracker.onGrayscale(if (isGray) grayApp else null)
    }

    /**
     * Whether *we* currently hold the system color filter in grayscale. Tracked apart from
     * [areEffectsActive], because the feature can be busy filtering the screen while the
     * daltonizer is not in use at all.
     *
     * Persisted, because the setting outlives the process. The accessibility service can be killed
     * without [onPause] ever running, and the filter it left behind would then have nothing left to
     * switch it off: the screen stays gray until someone finds the toggle in the system settings.
     */
    private var isDaltonizerApplied: Boolean by DataStoreProperty(
        booleanPreferencesKey("${id}_daltonizerApplied"), false
    )

    /**
     * Delegate for the WRITE_SECURE_SETTINGS permission. The feature no longer stands or falls
     * with it: without the permission it runs the [ScreenFilterOverlay] instead of the system
     * grayscale filter, so [hasPermissions] only fails when the user turned that off as well.
     */
    private val writeSecureSettingsPermission = NeedsWriteSecureSettingsPermission()

    /**
     * The package DetoxDroid itself runs in. Its own screens are never filtered: the filter is
     * configured on them, and a washed-out, blurred settings screen is both hard to read and hard
     * to get back out of.
     */
    private const val OwnPackage = "com.flx_apps.digitaldetox"

    /**
     * We use this for people who use a color filter for color blindness. If the user has a color
     * filter enabled, we want to save the current filter and restore it when the grayscale filter
     * is turned off.
     * -1 means that the user does not have a color filter enabled. Persisted alongside
     * [isDaltonizerApplied], so a process death cannot lose the setting we owe the user back.
     */
    private var defaultDaltonizer: Int by DataStoreProperty(
        intPreferencesKey("${id}_defaultDaltonizer"), -1
    )

    /**
     * We use this to check whether the daltonizer was enabled before we turned on the grayscale
     * filter. If it was not enabled, we want to disable it again when the grayscale filter is
     * turned off. Persisted for the same reason as [defaultDaltonizer].
     */
    private var defaultDaltonizerEnabled: Int by DataStoreProperty(
        intPreferencesKey("${id}_defaultDaltonizerEnabled"), 0
    )

    /**
     * Represents, whether the extra dim filter is currently active.
     * We use this variable in order to avoid unnecessary calls to the system settings.
     *
     * Persisted, and the only record there is: since Android 12 [EXTRA_DIM] cannot be read back by
     * an app targeting above S, so a fresh process has no way to ask the system whether extra dim
     * is on. An in-memory flag starting at false would report "already off" and skip the write that
     * would actually switch it off, leaving the screen dimmed for good.
     */
    private var isCurrentlyExtraDim: Boolean by DataStoreProperty(
        booleanPreferencesKey("${id}_extraDimApplied"), false
    )

    /**
     * The [Build.FINGERPRINT] of the system that refused to write [EXTRA_DIM], or empty. Some
     * builds (Samsung's One UI 9 on Android 17) apply the read restriction on hidden settings to
     * writes as well, WRITE_SECURE_SETTINGS or not. Kept per build, so a system update gets one
     * more try instead of extra dim staying off for good.
     */
    internal var extraDimRefusedOnBuild: String by DataStoreProperty(
        stringPreferencesKey("${id}_extraDimRefusedOnBuild"), ""
    )

    /** Whether this system refuses DetoxDroid's own writes to [EXTRA_DIM]. */
    private val isExtraDimWriteRefused: Boolean
        get() = extraDimRefusedOnBuild == Build.FINGERPRINT

    /**
     * Whether extra dim is out of reach: the system refuses DetoxDroid's own writes, and there is
     * no Shizuku to make them as the shell, which the same systems still let switch it.
     */
    val isExtraDimRefused: Boolean
        get() = isExtraDimWriteRefused && !ShizukuUtils.canExecuteCommandsSilently()

    /**
     * Whether the extra dim filter should be turned on when the grayscale filter is active.
     */
    var extraDim: Boolean by DataStoreProperty(
        booleanPreferencesKey("${id}_extraDim"), true
    )

    /**
     * Whether the system color filter is switched to grayscale. Needs WRITE_SECURE_SETTINGS, and
     * is what the feature did exclusively before the screen filter existed, hence the default.
     */
    var systemGrayscale: Boolean by DataStoreProperty(
        booleanPreferencesKey("${id}_systemGrayscale"), true
    )

    /**
     * Whether the screen filter overlay is used instead of the system grayscale filter.
     * @see ScreenFilterMode
     */
    var screenFilterMode: ScreenFilterMode by DataStoreProperty(
        key = stringPreferencesKey("${id}_screenFilterMode"),
        defaultValue = ScreenFilterMode.AUTO,
        dataTransformer = DataStorePropertyTransformer.EnumStorePropertyTransformer(
            ScreenFilterMode::class.java
        )
    )

    /**
     * How strong the screen filter is, in percent. Drives both the gray wash and the blur radius,
     * so there is one knob instead of three.
     */
    var screenFilterIntensity: Int by DataStoreProperty(
        intPreferencesKey("${id}_screenFilterIntensity"), 60
    )

    /**
     * Whether the screen filter also blurs what is behind it. Requires Android 12 or newer and a
     * device that supports cross-window blurs or, on One UI, Samsung's own blur; where neither
     * works, the wash runs on its own.
     */
    var screenFilterBlur: Boolean by DataStoreProperty(
        booleanPreferencesKey("${id}_screenFilterBlur"), true
    )

    /**
     * Whether the screen filter washes the color out of what is behind it.
     */
    var screenFilterShade: Boolean by DataStoreProperty(
        booleanPreferencesKey("${id}_screenFilterShade"), true
    )

    /**
     * The two switches above as the single choice the settings screen offers.
     */
    var screenFilterEffects: ScreenFilterEffects
        get() = when {
            screenFilterShade && screenFilterBlur -> ScreenFilterEffects.SHADE_AND_BLUR
            screenFilterBlur -> ScreenFilterEffects.BLUR
            else -> ScreenFilterEffects.SHADE
        }
        set(value) {
            screenFilterShade = value != ScreenFilterEffects.BLUR
            screenFilterBlur = value != ScreenFilterEffects.SHADE
        }

    /**
     * Whether the grayscale filter should be ignored when the current app is not in full screen mode.
     * This is the case for example when the keyboard, sound controls or the notification bar are
     * shown.
     */
    var ignoreNonFullScreenApps: Boolean by DataStoreProperty(
        booleanPreferencesKey("${id}_ignoreNonFullScreenApps"), true
    )

    /** How long the screen was gray today, for the usage statistics. */
    fun currentGrayscaleTimeMs(): Long =
        UsageStatsTracker.grayscaleTimeRecorder.snapshot().values.sumOf { it.foregroundMs }

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    /**
     * Watches the system color filter while the feature runs. The filter is an ordinary system
     * setting with a switch of its own (Settings, Accessibility, Color correction, which the
     * settings search leads straight to), and switching it off there is otherwise only noticed
     * when the next app that is not meant to be gray has come and gone.
     */
    private val systemFilterObserver by lazy {
        object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                kotlin.runCatching { reassertSystemFilter(DetoxDroidApplication.appContext) }
                    .onFailure { Timber.w(it, "Could not check the system color filter") }
            }
        }
    }

    /**
     * How often the filter was put back lately. Something that keeps switching it off faster than
     * a person could is not a person, and is not worth a tug of war over a system setting.
     */
    private val recentReassertions = RecentEvents()

    /**
     * On start, we trigger [onAppOpened] once to turn the grayscale filter on or off depending on
     * the current app. We also read the actual system state to initialize cached filter state, so
     * saved defaults are not overwritten if the service (re-)starts while filters are active.
     */
    override fun onStart(context: Context) {
        // a filter left over from an earlier run of the service would never be removed: the state
        // below starts out "off", so the first evaluation that also says "off" changes nothing
        ScreenFilterOverlay.apply(context, null)
        // Hand the system settings back before anything else, so the evaluation below starts from a
        // known-clean screen.
        reclaimStrandedFilters(context)
        restoreSystemFilters(context)
        areEffectsActive = false
        context.applicationContext.contentResolver.let {
            it.unregisterContentObserver(systemFilterObserver)
            it.registerContentObserver(
                Settings.Secure.getUriFor(DISPLAY_DALTONIZER_ENABLED), false, systemFilterObserver
            )
            it.registerContentObserver(
                Settings.Secure.getUriFor(DISPLAY_DALTONIZER), false, systemFilterObserver
            )
        }
        val accessibilityEvent = DetoxDroidAccessibilityService.instance?.foregroundEvent()
            ?: AccessibilityEventUtil.createEvent()
        // Evaluate against the actual foreground app when the service knows it: after a resume
        // (or feature toggle) no new window event arrives while the user stays inside the current
        // app, so dispatching the synthetic event's own package would leave the filter off until
        // the next app switch. In a browser that is the website, if it is listed.
        val foregroundPackage =
            DetoxDroidAccessibilityService.instance?.foregroundFor(this)?.takeIf { it.isNotEmpty() }
                ?: accessibilityEvent.packageName.toString()
        onAppOpened(context, foregroundPackage, accessibilityEvent)
    }

    /**
     * On a pause, turn the grayscale filter off.
     */
    override fun onPause(context: Context) {
        context.applicationContext.contentResolver.unregisterContentObserver(systemFilterObserver)
        recentReassertions.clear()
        setEffectsActive(context, false)
    }

    /**
     * If an app is opened, turn the grayscale filter on or off depending on the app that is
     * currently in the foreground.
     */
    override fun onAppOpened(
        context: Context, packageName: String, accessibilityEvent: AccessibilityEvent
    ) {
        if (ignoreNonFullScreenApps && !accessibilityEvent.isFullScreen) {
            // we are not in full screen mode, so we do not want to interfere with the app
            Timber.d("grayscale: $packageName skipped, window is not full screen")
            return
        }
        // the effects should be on while a group has the app in front gray: from the start, or
        // once its budget has reached the gray threshold. Under a brake every app it grays or
        // locks is gray, whatever the group's own gray step says.
        val braking = EmergencyBrakeFeature.covers(this, packageName)
        val decision = Rules.grayDecision(packageName)
        val shouldApplyEffects =
            packageName != OwnPackage && (braking || decision == Rules.GrayDecision.Gray)
        // Every report of grayscale applying to the wrong app comes down to one of three things:
        // which package the service decided was in front, what the groups make of it (or a brake
        // overriding them), and what the filter state already was. None of them is visible from
        // the outside, and the answer that arrives with a bug report is a screen that
        // "sometimes" stays gray.
        Timber.d(
            "grayscale: $packageName decision=$decision active=$areEffectsActive braking=$braking"
        )

        if (decision is Rules.GrayDecision.Color && !braking) {
            // color for now; also lift a still-active filter (right after a window opened again
            // or the budget was raised). The groups come back through reevaluateForeground when
            // the threshold is reached, no window event arrives while the user stays in the app.
            if (areEffectsActive) setEffectsActive(context, false)
            return
        }

        // an app that no group covers is only gray because of the brake, and gets the light
        // version of the blur
        val softened = braking && Rules.brakesAsOther(packageName)
        if (shouldApplyEffects) grayApp = Rules.foreground?.app ?: packageName
        if (shouldApplyEffects != areEffectsActive) {
            // only touch the system settings and the window manager if the state should change
            isScreenFilterSoftened = softened
            setEffectsActive(context, shouldApplyEffects)
            areEffectsActive = shouldApplyEffects
        } else {
            if (areEffectsActive) trackGrayscaleTime()
            if (areEffectsActive && softened != isScreenFilterSoftened) {
                // gray stays, only the filter changes strength between a listed app and the rest
                isScreenFilterSoftened = softened
                ScreenFilterOverlay.apply(context, currentScreenFilterSpec(context))
            }
            // nothing else to change as far as we know, which is the case the observer is there
            // for; this catches what it missed
            reassertSystemFilter(context)
        }
    }

    /** The app the effects were last wanted for, while they are on. */
    private var grayApp: String? = null

    /**
     * A window that does not fill the screen came to rest in front. [app] is the app that fills it,
     * or else the one the window belongs to, null when neither is known, and [isElsewhere] whether
     * it may be another than before. Such a window leaves the effects as they are, but one
     * that was open over an app the user has come back to keeps that app from being announced, and
     * the gray of the app before would stay for as long as the question goes unanswered.
     */
    fun onDialogSettled(context: Context, app: String?, isElsewhere: Boolean) {
        if (!areEffectsActive || !ignoreNonFullScreenApps) return
        if (!isElsewhere || app == grayApp) return
        val staysGray = when (app) {
            null -> EmergencyBrakeFeature.isBraking()
            OwnPackage -> false
            else -> EmergencyBrakeFeature.covers(this, app) ||
                    Rules.grayDecision(app) == Rules.GrayDecision.Gray
        }
        if (!staysGray) setEffectsActive(context, false)
    }

    /**
     * Whether the screen filter is on an app the brake alone made gray. Such an app is one the
     * user needs (maps, the phone, the bank), so it gets the wash but only a haze of the blur:
     * [SoftenedBlurDp] keeps text readable while the screen still looks like it is under a brake.
     * The listed apps keep the blur as set.
     */
    internal var isScreenFilterSoftened = false
        private set

    /**
     * Puts the system color filter back to grayscale if it was changed from outside while the
     * feature holds it there. What was saved of the user's own color correction is left alone: it
     * was read before the filter went on, and the state found here is not one to return to.
     * @return whether the filter had to be put back
     */
    fun reassertSystemFilter(context: Context): Boolean {
        if (!areEffectsActive || !isDaltonizerApplied || !systemGrayscale) return false
        if (!writeSecureSettingsPermission.hasPermissions(context)) return false
        val contentResolver = context.contentResolver
        val enabled = getSecureInt(contentResolver, DISPLAY_DALTONIZER_ENABLED, 1)
        val mode = getSecureInt(contentResolver, DISPLAY_DALTONIZER, 0)
        if (enabled == 1 && mode == 0) return false
        val now = SystemClock.elapsedRealtime()
        if (recentReassertions.record(now, ReassertionWindowMs) > MaxReassertionsPerWindow) {
            Timber.w("grayscale: the system filter keeps being changed, leaving it alone for now")
            return false
        }
        Timber.i("grayscale: system filter was changed from outside (enabled=$enabled mode=$mode), putting it back")
        putSecureInt(contentResolver, DISPLAY_DALTONIZER, 0)
        putSecureInt(contentResolver, DISPLAY_DALTONIZER_ENABLED, 1)
        return true
    }

    private const val ReassertionWindowMs = 10_000L
    private const val MaxReassertionsPerWindow = 5

    /**
     * When the screen is turned off, the filter comes off with it.
     */
    override fun onScreenTurnedOff(context: Context?) {
        // The lock screen is not the app the filter was meant for, and it is the first thing the
        // user sees on the way back. DetoxDroidAccessibilityService forgets the foreground package
        // at the same time, so the window event that arrives after unlocking re-evaluates even when
        // it comes from the app that was already open.
        context?.let { if (areEffectsActive) setEffectsActive(it, false) }
    }

    /**
     * Function to turn the feature's effects on or off.
     * The screen filter runs on any device. The system grayscale filter is a system-wide setting
     * and additionally needs the WRITE_SECURE_SETTINGS permission, which can be granted by running
     * `adb shell pm grant com.flx_apps.digitaldetox android.permission.WRITE_SECURE_SETTINGS`.
     * @param context The context.
     * @param active Whether the effects should be turned on.
     * @return Whether the operation was successful.
     */
    private fun setEffectsActive(
        context: Context, active: Boolean
    ): Boolean {
        Timber.d(
            "grayscale: effects -> $active (systemGrayscale=$systemGrayscale extraDim=$extraDim " + "screenFilter=$screenFilterMode)"
        )
        ScreenFilterOverlay.apply(context, if (active) currentScreenFilterSpec(context) else null)
        areEffectsActive = active

        if (!writeSecureSettingsPermission.hasPermissions(context)) {
            // without the permission the daltonizer cannot be written at all (it would throw), so
            // the screen filter is the whole effect and there is nothing left to do here
            return true
        }

        // each effect only goes on when the user asked for it, but both always come back off — so
        // switching one off in the settings cannot leave it stuck until the next app switch
        val grayscale = active && systemGrayscale
        val dim = active && extraDim && !isExtraDimRefused
        var success = true

        if (grayscale != isDaltonizerApplied) {
            val contentResolver = context.contentResolver
            if (grayscale) {
                // save the current color correction state (enabled + mode)
                // Only do this when currently not in grayscale, to not save grayscale as a default.
                defaultDaltonizerEnabled = getSecureInt(
                    contentResolver, DISPLAY_DALTONIZER_ENABLED, 0
                )
                defaultDaltonizer = getSecureInt(
                    contentResolver, DISPLAY_DALTONIZER, -1
                )
            }

            // enable/disable grayscale or restore previous state
            val enabledWritten = putSecureInt(
                contentResolver,
                DISPLAY_DALTONIZER_ENABLED,
                if (grayscale) 1 else defaultDaltonizerEnabled
            )
            val modeWritten = putSecureInt(
                contentResolver, DISPLAY_DALTONIZER, if (grayscale) 0 else defaultDaltonizer
            )
            if (enabledWritten && modeWritten) isDaltonizerApplied = grayscale else success = false
        }

        // no-op unless the extra dim state actually differs, so this is cheap to call every time
        if (!setExtraDim(context, dim)) success = false
        return success
    }

    /**
     * Drops whatever is currently applied. Called after a settings change, so an effect the user
     * just switched off disappears right away instead of surviving until the next app switch. The
     * next window event puts back whatever is still switched on.
     */
    fun refreshEffects(context: Context) {
        if (areEffectsActive || isDaltonizerApplied) setEffectsActive(context, false)
    }

    /**
     * Claims filters an earlier run left behind but did not record, so [restoreSystemFilters] can
     * hand them back. Two cases need it, and neither can be recognised from our own state.
     *
     * A build that kept the applied-state in memory only (and any process killed before it could
     * write) leaves the daltonizer switched on with nothing saying DetoxDroid owns it. Monochromacy
     * is what this feature writes and close to nothing else does, so while the feature is on we take
     * it as ours.
     *
     * Extra dim cannot be read back at all since Android 12, so on a fresh start there is no way to
     * ask whether it is on. Writing it off costs one setting write and is the difference between a
     * usable screen and one the user cannot fix from inside the app. The evaluation right after this
     * puts it back if it is supposed to be on. A system that refuses the write cannot have extra dim
     * on because of us either, so there is nothing to claim there.
     */
    private fun reclaimStrandedFilters(context: Context) {
        if (!writeSecureSettingsPermission.hasPermissions(context)) return
        val contentResolver = context.contentResolver
        if (!isDaltonizerApplied && getSecureInt(
                contentResolver, DISPLAY_DALTONIZER_ENABLED, 0
            ) == 1 && getSecureInt(contentResolver, DISPLAY_DALTONIZER, -1) == 0
        ) {
            isDaltonizerApplied = true
        }
        if (!isExtraDimRefused) isCurrentlyExtraDim = true
    }

    /**
     * Puts the system's own display settings back the way the user had them, and forgets that we
     * ever touched them. Safe to call when nothing is applied and safe to call while DetoxDroid is
     * not running at all, which is the point:
     * [com.flx_apps.digitaldetox.workers.ServiceWatchdogWorker] calls it whenever it finds the
     * accessibility service switched off, so a device whose service was killed mid-filter does not
     * stay gray and dimmed with no way back from inside the app.
     */
    fun restoreSystemFilters(context: Context) {
        if (!writeSecureSettingsPermission.hasPermissions(context)) return
        val contentResolver = context.contentResolver
        if (isDaltonizerApplied) {
            putSecureInt(contentResolver, DISPLAY_DALTONIZER_ENABLED, defaultDaltonizerEnabled)
            putSecureInt(contentResolver, DISPLAY_DALTONIZER, defaultDaltonizer)
            isDaltonizerApplied = false
        }
        // a write that did not go through keeps the record, so the next chance tries again
        if (isCurrentlyExtraDim && writeExtraDim(context, false)) isCurrentlyExtraDim = false
    }

    /**
     * Function to turn the extra dim filter on or off.
     * The extra dim filter is a system-wide setting. In order for it to work, the app needs to
     * have the WRITE_SECURE_SETTINGS permission. This can be granted by running
     * `adb shell pm grant com.flx_apps.digitaldetox android.permission.WRITE_SECURE_SETTINGS`.
     * @param context The context.
     * @param extraDim Whether the extra dim filter should be turned on.
     * @return Whether the operation was successful.
     */
    private fun setExtraDim(
        context: Context, extraDim: Boolean
    ): Boolean {
        if (isCurrentlyExtraDim == extraDim) return true
        val result = writeExtraDim(context, extraDim)
        if (result) isCurrentlyExtraDim = extraDim
        return result
    }

    /**
     * Writes [EXTRA_DIM], and records it when the system refuses (see [extraDimRefusedOnBuild]).
     * A permission taken away a moment ago throws the same [SecurityException], but says nothing
     * about the system, so that case is left out of the record. Where the system refuses, the write
     * goes through Shizuku if it can, see [writeExtraDimAsShell].
     */
    private fun writeExtraDim(context: Context, on: Boolean): Boolean {
        if (!isExtraDimWriteRefused) {
            try {
                return Settings.Secure.putInt(context.contentResolver, EXTRA_DIM, if (on) 1 else 0)
            } catch (e: SecurityException) {
                Timber.w(e, "grayscale: the system refuses to switch extra dim")
                if (!writeSecureSettingsPermission.hasPermissions(context)) return false
                extraDimRefusedOnBuild = Build.FINGERPRINT
            }
        }
        return writeExtraDimAsShell(on)
    }

    /**
     * Writes run one after the other here, see [writeExtraDimAsShell]. The thread only starts with
     * the first of them.
     */
    private val extraDimShell by lazy { Executors.newSingleThreadExecutor() }

    /** The extra dim state last handed to [extraDimShell]. */
    @Volatile
    private var extraDimShellTarget: Boolean? = null

    /**
     * Writes [EXTRA_DIM] as the shell, through Shizuku. A command takes a moment and app switches
     * do not wait for it, so the writes queue up on [extraDimShell], and one that a newer write has
     * overtaken by the time its turn comes is dropped: only the last state asked for has to reach
     * the system. True once the write is queued.
     *
     * A write that fails leaves the screen in a state nobody knows, and it is taken as dimmed then,
     * so the next switch-off tries again instead of being skipped as already done.
     */
    private fun writeExtraDimAsShell(on: Boolean): Boolean {
        if (!ShizukuUtils.canExecuteCommandsSilently()) return false
        extraDimShellTarget = on
        extraDimShell.execute {
            if (extraDimShellTarget != on) return@execute
            if (ShizukuUtils.runCommandBlocking("settings put secure $EXTRA_DIM ${if (on) 1 else 0}")) {
                return@execute
            }
            Timber.w("grayscale: Shizuku could not switch extra dim %s", if (on) "on" else "off")
            mainHandler.post { if (extraDimShellTarget == on) isCurrentlyExtraDim = true }
        }
        return true
    }

    /**
     * Whether the [ScreenFilterOverlay] should be used, resolving [ScreenFilterMode.AUTO] against
     * the WRITE_SECURE_SETTINGS permission.
     */
    fun isScreenFilterEnabled(context: Context): Boolean = when (screenFilterMode) {
        ScreenFilterMode.ON -> true
        ScreenFilterMode.OFF -> false
        ScreenFilterMode.AUTO -> !writeSecureSettingsPermission.hasPermissions(context)
    }

    /**
     * The filter to apply right now, or null while the screen filter is switched off. One
     * intensity value drives both the wash and the blur, capped at
     * [ScreenFilterOverlay.MAX_WASH_ALPHA] so touches still reach the app below.
     */
    private fun currentScreenFilterSpec(context: Context): ScreenFilterSpec? {
        if (!isScreenFilterEnabled(context)) return null
        val intensity =
            screenFilterIntensity.coerceIn(MinScreenFilterIntensity, 100) / 100f
        val blur = screenFilterBlur && ScreenFilterOverlay.isBlurEffective(context)
        // blur alone on a screen that is not blurring would leave the filter switched on and doing
        // nothing at all, so the wash stands in. Battery saver is the common case: it switches
        // cross-window blurs off system-wide, on a device that supports them perfectly well.
        val shade = screenFilterShade || !blur
        return ScreenFilterSpec(
            washAlpha = if (shade) intensity * ScreenFilterOverlay.MAX_WASH_ALPHA else 0f,
            // linear, now that the ceiling is low enough for the top of the slider to still be
            // worth reaching. Legibility drops off within the first few pixels of radius, so the
            // whole usable range sits between roughly one and ten of them.
            blurDp = when {
                !blur -> 0f
                isScreenFilterSoftened -> minOf(intensity * MaxScreenFilterBlurDp, SoftenedBlurDp)
                else -> intensity * MaxScreenFilterBlurDp
            }
        )
    }

    // region NeedsPermissionsFeature

    /**
     * The feature works either way: with WRITE_SECURE_SETTINGS it drives the system grayscale
     * filter and extra dim, without it the screen filter. It can only be switched on while at
     * least one of those is actually going to do something.
     */
    override fun hasPermissions(context: Context): Boolean =
        isSystemFilterEnabled(context) || isScreenFilterEnabled(context)

    /**
     * Whether one of the two secure settings effects (grayscale, extra dim) can run right now.
     */
    private fun isSystemFilterEnabled(context: Context): Boolean =
        writeSecureSettingsPermission.hasPermissions(context) &&
                (systemGrayscale || (extraDim && !isExtraDimRefused))

    /**
     * With the permission in hand, activation can only be blocked by every effect being switched
     * off, and there is nothing to grant in that case.
     */
    override fun activationBlockedMessage(context: Context): Int =
        if (writeSecureSettingsPermission.hasPermissions(context)) {
            R.string.feature_grayscale_noEffects
        } else {
            R.string.feature_grayscale_noEffects_noPermission
        }

    override fun activationBlockedHasAction(context: Context): Boolean =
        !writeSecureSettingsPermission.hasPermissions(context)

    /**
     * Only the system grayscale filter can be unlocked by a permission, so this always routes to
     * the WRITE_SECURE_SETTINGS instructions.
     */
    override fun requestPermissions(context: Context, navViewModel: NavViewModel) =
        writeSecureSettingsPermission.requestPermissions(context, navViewModel)

    // endregion

    /**
     * Reads a secure settings key, falling back to [default] if the key is not readable.
     * Since Android 12, hidden settings keys that are not explicitly marked as readable (such as
     * [EXTRA_DIM]) cannot be read by third-party apps and throw a [SecurityException] instead —
     * even if the app holds the WRITE_SECURE_SETTINGS permission. Writing them still works.
     */
    private fun getSecureInt(contentResolver: ContentResolver, key: String, default: Int): Int =
        try {
            Settings.Secure.getInt(contentResolver, key, default)
        } catch (e: SecurityException) {
            default
        }

    /**
     * Writes a secure settings key, false where the system refuses it. These writes run when the
     * accessibility service starts, and an exception there takes the service down, and the app
     * with it, since both run in one process.
     */
    private fun putSecureInt(contentResolver: ContentResolver, key: String, value: Int): Boolean =
        try {
            Settings.Secure.putInt(contentResolver, key, value)
        } catch (e: SecurityException) {
            Timber.w(e, "grayscale: the system refuses to write $key")
            false
        }
}
