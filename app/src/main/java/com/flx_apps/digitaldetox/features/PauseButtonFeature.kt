package com.flx_apps.digitaldetox.features

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.flx_apps.digitaldetox.DetoxDroidApplication
import com.flx_apps.digitaldetox.OneMinuteInMs
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.data.DataStoreProperty
import com.flx_apps.digitaldetox.feature_types.Feature
import com.flx_apps.digitaldetox.feature_types.FeatureId
import com.flx_apps.digitaldetox.feature_types.FeatureTexts
import com.flx_apps.digitaldetox.feature_types.LockableFeature
import com.flx_apps.digitaldetox.feature_types.PausableFeature
import com.flx_apps.digitaldetox.features.PauseButtonFeature.hardwareKey
import com.flx_apps.digitaldetox.rules.Rules
import com.flx_apps.digitaldetox.system_integration.DetoxDroidAccessibilityService
import com.flx_apps.digitaldetox.system_integration.PauseInteractionService
import com.flx_apps.digitaldetox.system_integration.PauseTileService
import com.flx_apps.digitaldetox.ui.screens.feature.pause_button.PauseButtonFeatureSettingsSection
import com.flx_apps.digitaldetox.util.TrustedClock
import com.flx_apps.digitaldetox.util.clockText
import timber.log.Timber
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * The [PauseButtonFeature] can be used to pause DetoxDroid for a defined amount of time. It will
 * call [Feature.onPause] for all active features and DetoxDroid will ignore all accessibility
 * events until the pause is over.
 *
 * The user can pause DetoxDroid:
 *
 * - by long-pressing the hardware key defined in [hardwareKey] for 2 seconds (see
 * [DetoxDroidAccessibilityService.onKeyEvent],
 *
 * - by clicking the pause button in the quick settings tile (see [PauseTileService]), or
 *
 * - by setting DetoxDroid as default assistant app (see [PauseInteractionService]).
 */
object PauseButtonFeature : Feature(), LockableFeature {
    override val texts: FeatureTexts = FeatureTexts(
        title = R.string.feature_pause,
        subtitle = R.string.feature_pause_subtitle,
        description = R.string.feature_pause_description,
    )
    override val iconRes: Int = R.drawable.ic_pause
    override val settingsContent: @Composable () -> Unit = {
        PauseButtonFeatureSettingsSection()
    }

    /**
     * The duration of the pause in milliseconds.
     */
    var pauseDuration: Long by DataStoreProperty(
        longPreferencesKey("${id}_pauseDuration"), TimeUnit.MINUTES.toMillis(3)
    )

    /**
     * The minimum time that has to pass between two pauses in milliseconds.
     * If the user pauses the app before this time has passed, the pause will be ignored.
     * This is useful to prevent the user from pausing the app and immediately unpausing it again
     * (and thereby tricking themselves).
     */
    var timeBetweenPausesDuration: Long by DataStoreProperty(
        longPreferencesKey("${id}_timeBetweenPausesDuration"), TimeUnit.MINUTES.toMillis(0)
    )

    /**
     * The hardware key that can be used to pause DetoxDroid by long-pressing it for 2 seconds.
     */
    var hardwareKey: Int by DataStoreProperty(
        intPreferencesKey("${id}_hardwareKey"), KeyEvent.KEYCODE_UNKNOWN
    )

    /**
     * The ids of the [PausableFeature]s that a pause should *not* affect (i.e. features that keep
     * running through a pause). Stored as an exclusion set so the default — an empty set — means "a
     * pause affects every pausable feature", and features added in future are pausable by default.
     * @see pausableFeatures
     * @see isFeaturePaused
     */
    var pauseExemptFeatureIds: Set<FeatureId> by DataStoreProperty(
        stringSetPreferencesKey("${id}_exemptFeatureIds"), setOf()
    )

    /** All features a pause can suspend, i.e. every [PausableFeature], in UI order. */
    val pausableFeatures: List<Feature>
        get() = FeaturesProvider.featureList.filter { it is PausableFeature }

    /**
     * Whether [feature] is currently suspended by an active pause — true only while a pause is
     * running, for pausable features the user has not exempted. Consulted by the accessibility
     * service before dispatching events to a feature.
     */
    fun isFeaturePaused(feature: Feature): Boolean =
        isPausing() && feature is PausableFeature && feature.id !in pauseExemptFeatureIds

    /**
     * When the running pause ends, in [SystemClock.elapsedRealtime], 0 without one. No date or
     * time setting moves it, and a pause does not outlive the process that started it.
     */
    private var pauseEndsAtElapsed = 0L

    /**
     * When the last pause ended, or is going to, on [TrustedClock]. Kept across restarts, so the
     * time between pauses holds after a reboot, and written when a pause starts already, so a
     * process that dies in the middle of one does not skip it either.
     */
    private var lastPauseEndsAt: Long by DataStoreProperty(
        longPreferencesKey("${id}_lastPauseEndsAt"), 0L
    )

    /** How much of the running pause is left, 0 without one. */
    private fun remainingMs(): Long =
        (pauseEndsAtElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

    /** When the running pause ends on the clock the user reads, 0 without one. */
    val pauseUntil: Long
        get() = if (isPausing()) System.currentTimeMillis() + remainingMs() else 0L

    /** The end of the running pause as a time of day, e.g. "21:30". */
    fun endsAtText(): String =
        Instant.ofEpochMilli(pauseUntil).atZone(ZoneId.systemDefault()).toLocalTime()
            .clockText(DetoxDroidApplication.appContext)

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    /**
     * Fires when the pause expires on its own, so features restart and the notification/tile stop
     * claiming a pause is still running (previously the stale "Resume" action would silently start
     * a new pause).
     */
    private val autoResumeRunnable: Runnable = object : Runnable {
        override fun run() {
            kotlin.runCatching {
                // the handler's clock stands still in deep sleep, so it never fires early, but
                // come back for the rest in case it ever does
                if (isPausing()) mainHandler.postDelayed(this, remainingMs() + 250)
                else resume()
            }.onFailure { Timber.e(it, "Could not end the pause") }
        }
    }

    /**
     * Called when the feature itself is deactivated or paused as a feature (NOT when the user
     * presses the pause button — that is [beginPause]). A running pause must not survive the
     * feature being switched off, otherwise DetoxDroid would stay paused with no way to resume.
     */
    override fun onPause(context: Context) {
        if (isPausing()) resume() else mainHandler.removeCallbacks(autoResumeRunnable)
    }

    /**
     * Starts a user-initiated pause: all active features are suspended until [pauseUntil].
     */
    private fun beginPause(context: Context) {
        pauseEndsAtElapsed = SystemClock.elapsedRealtime() + pauseDuration
        lastPauseEndsAt = TrustedClock.now() + pauseDuration
        mainHandler.removeCallbacks(autoResumeRunnable)
        mainHandler.postDelayed(autoResumeRunnable, pauseDuration + 250)
        val pauseMinutes = TimeUnit.MILLISECONDS.toMinutes(pauseDuration).toInt()
        Toast.makeText(
            context, context.resources.getQuantityString(
                R.plurals.app_quickSettingsTile_paused, pauseMinutes, pauseMinutes
            ), Toast.LENGTH_SHORT
        ).show()

        // Update the foreground notification to reflect paused state
        DetoxDroidAccessibilityService.instance?.updateForegroundNotification()
    }

    fun togglePause(context: Context) {
        if (!isActivated) return
        // a pause that ran out unnoticed still says "Resume" on the notification and the tile
        if (settle()) return
        if (isPausing()) {
            resume()
            return
        }
        if (EmergencyBrakeFeature.isBraking()) {
            // a pause would undo the brake with one tap, which is the tap it was pulled against
            Toast.makeText(
                context,
                context.getString(R.string.feature_brake_noPause, EmergencyBrakeFeature.endsAtText()),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val timeSincePauseEnd = TrustedClock.now() - lastPauseEndsAt
        if (timeBetweenPausesDuration > 0 && timeSincePauseEnd < timeBetweenPausesDuration) {
            // ignore pause and tell the user how long they have to wait (rounded up)
            val minutesUntilNextPause =
                (timeBetweenPausesDuration - timeSincePauseEnd + OneMinuteInMs - 1) / OneMinuteInMs
            Toast.makeText(
                context,
                context.resources.getQuantityString(
                    R.plurals.app_quickSettingsTile_noPause,
                    minutesUntilNextPause.toInt(), minutesUntilNextPause
                ),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        pauseFeatures(context)
    }

    fun pauseFeatures(context: Context, stop: Boolean = false) {
        if (!isActivated && !stop) return
        // a user pause; a stop just suspends the features, and ends a running pause with them, or
        // DetoxDroid would come up paused when it is started again
        if (stop) endPause() else beginPause(context)
        FeaturesProvider.featureList.forEach {
            // call onPause() only for active features; this feature manages itself via beginPause
            if (it == this || !it.isActive()) return@forEach
            // a user pause leaves exempt features running; a full stop suspends everything
            if (!stop && it.id in pauseExemptFeatureIds) return@forEach
            it.onPause(context)
        }
        // a stopped DetoxDroid sees no app switches that could end a budget's session later; a
        // pause stops the budgets whose steps it pauses, see Rules.countsThroughPause
        if (stop) Rules.onNothingInFront() else Rules.onPauseChanged()
        DetoxDroidAccessibilityService.updateState()
    }

    private fun endPause() {
        // the "minimum time between pauses" counts from the actual end of the pause, an early
        // one included
        if (isPausing()) lastPauseEndsAt = TrustedClock.now()
        pauseEndsAtElapsed = 0L
        mainHandler.removeCallbacks(autoResumeRunnable)
    }

    fun resume() {
        endPause()
        DetoxDroidAccessibilityService.instance?.let { service ->
            // restart the features the pause suspended; exempt features were never paused
            FeaturesProvider.activeFeatures.forEach {
                if (it.id in pauseExemptFeatureIds) return@forEach
                it.onStart(service)
            }
            // Update the foreground notification to reflect resumed state
            service.updateForegroundNotification()
        }
        DetoxDroidAccessibilityService.updateState()
        // the app in front counts again, and the features judge it as if it had just come up
        Rules.reevaluateForeground()
    }

    /**
     * Ends a pause whose time is up. Its timer stands still while the phone sleeps, so this is
     * asked again whenever the phone is picked up or an app is opened.
     * @return whether there was one to end
     */
    fun settle(): Boolean {
        if (pauseEndsAtElapsed == 0L || isPausing()) return false
        resume()
        return true
    }

    fun isPausing(): Boolean = SystemClock.elapsedRealtime() < pauseEndsAtElapsed
}