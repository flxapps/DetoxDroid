package com.flx_apps.digitaldetox.features

import android.os.SystemClock
import com.flx_apps.digitaldetox.DetoxDroidApplication
import com.flx_apps.digitaldetox.OneMinuteInMs
import com.flx_apps.digitaldetox.feature_types.Feature
import com.flx_apps.digitaldetox.feature_types.FeatureId
import com.flx_apps.digitaldetox.feature_types.OnAppOpenedSubscriptionFeature
import com.flx_apps.digitaldetox.feature_types.OnScreenTurnedOffSubscriptionFeature
import com.flx_apps.digitaldetox.feature_types.OnScrollEventSubscriptionFeature
import com.flx_apps.digitaldetox.rules.RuleGroups
import com.flx_apps.digitaldetox.rules.Rules
import com.flx_apps.digitaldetox.system_integration.DetoxDroidAccessibilityService
import com.flx_apps.digitaldetox.system_integration.DetoxDroidState

/**
 * A helper class that provides access to the features of the app. It provides methods to get a
 * feature by its id and to get features by specific properties (e.g. all currently active features,
 * all features that react to scroll events, etc.) to reduce the number of filter operations.
 *
 * It is a singleton object that is held in memory as long as the app is running, as it is used
 * everywhere in the app.
 */
object FeaturesProvider {
    /**
     * A list of all features of the app. This list is used to display the features in the UI and to
     * iterate over them when an app event occurs. The order of the features in this list is the
     * order in which they are displayed in the UI.
     */
    val featureList = listOf(
        GrayscaleAppsFeature,
        DoNotDisturbFeature,
        BreakDoomScrollingFeature,
        DisableAppsFeature,
        PauseButtonFeature,
        EmergencyBrakeFeature,
        CommitmentPasswordFeature
    )

    /**
     * A map of all features of the app. This map is used to get a feature by its id.
     */
    private val featureMap = featureList.associateBy { it.id }

    /**
     * The last time the active features have been reloaded. This is used to reduce the number of
     * calls to [Feature.isActive] for performance reasons. In [SystemClock.elapsedRealtime], so a
     * date set back does not put the next reload off; null before the first one.
     */
    private var lastActiveFeaturesReload: Long? = null

    private var _activeFeatures = setOf<Feature>()

    /**
     * A list of all currently active features. This list is reloaded only every minute to reduce the
     * number of calls to [Feature.isActive] for performance reasons.
     * @see Feature.isActive
     * @see lastActiveFeaturesReload
     */
    val activeFeatures: Set<Feature>
        get() {
            // reload active features every minute to reduce the number of calls to isActive()
            // for performance reasons
            val lastReload = lastActiveFeaturesReload
            if (lastReload == null || SystemClock.elapsedRealtime() - lastReload > OneMinuteInMs) {
                reload(notifyTransitions = true)
            }
            return _activeFeatures
        }

    /**
     * Forces a reload of the active features. This is useful if the active state of a feature is
     * known to have changed (e.g. when the user has changed the schedule), but the active features
     * have not been reloaded yet. The callers of this know what they changed and start or stop the
     * affected feature themselves, so this reload stays quiet.
     */
    fun reloadActiveFeatures() = reload(notifyTransitions = false)

    /**
     * Applies a schedule boundary that has been crossed, starting and stopping the features it
     * affects. [activeFeatures] already does this when it is read, but only a read makes it happen,
     * and on a phone nobody touches the next read can be an hour late. Do Not Disturb is the case
     * that shows: left on past the end of its window, it silences calls until the user next picks
     * the phone up and something happens to ask which features are active.
     */
    fun applyScheduleTransitions() = reload(notifyTransitions = true)

    private fun reload(notifyTransitions: Boolean) {
        val previouslyActive = _activeFeatures
        _activeFeatures = featureList.filter { it.isActive() }.toSet()
        lastActiveFeaturesReload = SystemClock.elapsedRealtime()
        // the new set is in place before any callback runs: onStart/onPause read activeFeatures
        // themselves, and would otherwise walk straight back into another reload
        if (notifyTransitions) {
            notifyScheduleTransitions(previouslyActive, _activeFeatures)
            // a group's window opening or closing changes nothing about which features are
            // active, only what they do with the app in front
            Rules.applyScheduleTransitions()
        }
    }

    /**
     * Starts and stops the features whose schedule just opened or closed. Every other way a feature
     * changes its active state runs through someone who can start or stop it on the spot; a
     * schedule boundary is passed with nobody watching, and a feature that is not started applies
     * none of its effects until the next app switch happens to reach it.
     */
    private fun notifyScheduleTransitions(previouslyActive: Set<Feature>, active: Set<Feature>) {
        val state = DetoxDroidAccessibilityService.updateState()
        if (state == DetoxDroidState.Inactive) return
        previouslyActive.forEach {
            if (it !in active) it.onPause(DetoxDroidApplication.appContext)
        }
        // a pause is supposed to leave everything off; PauseButtonFeature.resume() starts the
        // features that are active by then
        if (state != DetoxDroidState.Active) return
        active.forEach {
            if (it !in previouslyActive) it.onStart(DetoxDroidApplication.appContext)
        }
    }

    /**
     * Starts or stops the given feature. This is used when the user toggles the active state of a
     * feature in the UI.
     * @param feature The feature to start or stop.
     * @see Feature.isActive
     * @see Feature.onStart
     * @see Feature.onPause
     */
    fun startOrStopFeature(feature: Feature) {
        reloadActiveFeatures()
        val state = DetoxDroidAccessibilityService.updateState()
        // if DetoxDroid is running, call onStart() or onPause() for the feature. A pause only keeps
        // it from starting: one that is exempt from pauses still runs and has to be stopped
        if (feature.isActive()) {
            if (state == DetoxDroidState.Active) feature.onStart(DetoxDroidApplication.appContext)
        } else if (state != DetoxDroidState.Inactive) {
            feature.onPause(DetoxDroidApplication.appContext)
        }
        // the Pause feature decides whether the notification shows and whether it offers a pause
        DetoxDroidAccessibilityService.instance?.updateForegroundNotification()
    }

    /**
     * Returns all features that implement the [OnScrollEventSubscriptionFeature] interface.
     */
    val onScrollEventFeatures =
        featureList.filterIsInstance<OnScrollEventSubscriptionFeature>().toSet()

    /**
     * Returns all features that implement the [OnAppOpenedSubscriptionFeature] interface.
     */
    val onAppOpenedFeatures = featureList.filterIsInstance<OnAppOpenedSubscriptionFeature>().toSet()

    /**
     * Returns all features that implement the [OnScreenTurnedOffSubscriptionFeature] interface.
     */
    val onScreenTurnedOffFeatures =
        featureList.filterIsInstance<OnScreenTurnedOffSubscriptionFeature>().toSet()

    /**
     * Returns the feature with the given id or null if no feature with this id exists.
     * @see Feature.id
     */
    fun getFeatureById(id: String): Feature? {
        return featureMap[id]
    }

    /**
     * Whether the settings of the feature or group with [id] can't be changed right now, because
     * the commitment password protects them or a running brake does. [RuleGroups.LOCK_ID] asks
     * about the groups as a whole.
     */
    fun areSettingsLocked(id: String): Boolean =
        CommitmentPasswordFeature.isFeatureLocked(id) || EmergencyBrakeFeature.locksSettings(id)
}

