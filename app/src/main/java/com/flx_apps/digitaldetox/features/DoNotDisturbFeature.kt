package com.flx_apps.digitaldetox.features

import android.app.NotificationManager
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import androidx.compose.runtime.Composable
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.data.DataStore
import com.flx_apps.digitaldetox.data.DataStoreProperty
import com.flx_apps.digitaldetox.data.loadValue
import com.flx_apps.digitaldetox.feature_types.Feature
import com.flx_apps.digitaldetox.feature_types.FeatureTexts
import com.flx_apps.digitaldetox.feature_types.LockableFeature
import com.flx_apps.digitaldetox.feature_types.PausableFeature
import com.flx_apps.digitaldetox.feature_types.NeedsPermissionsFeature
import com.flx_apps.digitaldetox.feature_types.OnAppOpenedSubscriptionFeature
import com.flx_apps.digitaldetox.feature_types.SupportsScheduleFeature
import com.flx_apps.digitaldetox.ui.screens.feature.do_not_disturb.DoNotDisturbFeatureSettingsSection
import com.flx_apps.digitaldetox.ui.screens.nav_host.NavViewModel
import com.flx_apps.digitaldetox.util.NavigationUtil
import timber.log.Timber

val DoNotDisturbFeatureId = Feature.createId(DoNotDisturbFeature::class.java)

/**
 * This feature can enable the zen mode (do not disturb mode) on the device depending on the
 * schedule. It is enabled frequently, as the user might have disabled it manually.
 */
object DoNotDisturbFeature : Feature(), OnAppOpenedSubscriptionFeature, NeedsPermissionsFeature,
    SupportsScheduleFeature by SupportsScheduleFeature.Impl(DoNotDisturbFeatureId), LockableFeature,
    PausableFeature {
    override val texts: FeatureTexts = FeatureTexts(
        title = R.string.feature_doNotDisturb,
        subtitle = R.string.feature_doNotDisturb_subtitle,
        description = R.string.feature_doNotDisturb_description,
    )
    override val iconRes: Int = R.drawable.ic_do_not_disturb
    override val settingsContent: @Composable () -> Unit = { DoNotDisturbFeatureSettingsSection() }

    private val ZenAppliedKey get() = booleanPreferencesKey("${id}_zenApplied")

    /**
     * The interruption filter that was active before the feature switched Do Not Disturb on, so
     * [onPause] can restore exactly what the user had (e.g. "alarms only" instead of blindly "all").
     * Kept on disk with [zenApplied]: after a restart inside the window, the filter in place is the
     * one the feature set itself, and remembering that one would leave Do Not Disturb on for good.
     */
    private var filterBeforeZen: Int by DataStoreProperty(
        intPreferencesKey("${id}_zenFilterBefore"), NotificationManager.INTERRUPTION_FILTER_ALL
    )

    /** Whether the feature switched Do Not Disturb on and still owes [filterBeforeZen] back. */
    private var zenApplied: Boolean by DataStoreProperty(ZenAppliedKey, false)

    /**
     * On start, we save the current interruption filter, unless the feature set it itself, and
     * then enable the zen mode.
     */
    override fun onStart(context: Context) {
        if (!zenApplied) {
            filterBeforeZen = notificationManager(context).currentInterruptionFilter.takeIf {
                it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
            } ?: NotificationManager.INTERRUPTION_FILTER_ALL
        }
        setZenMode(context, enabled = true, forceSetting = true)
    }

    /**
     * On pause, we restore the interruption filter that was active before the feature started.
     * Nothing to do when the feature never switched Do Not Disturb on.
     */
    override fun onPause(context: Context) {
        if (!zenApplied) return
        setZenMode(context, enabled = false, forceSetting = true)
        // with the access taken away, the filter is the user's own again either way
        zenApplied = false
    }

    /**
     * Hands back a Do Not Disturb that the feature switched on in a window that closed while
     * DetoxDroid was not running, so nothing was there to stop it.
     */
    fun restoreIfStopped(context: Context) = onPause(context)

    /**
     * Takes over a Do Not Disturb the feature switched on in a version that did not write down
     * that it had. Only to be called when the service was running until the process ended and the
     * feature is on again: the filter in place is then its own, and [onStart] would take it for
     * the user's and never switch it off.
     */
    fun claimUnrecorded(context: Context) {
        if (DataStore.loadValue<Boolean>(ZenAppliedKey) != null) return
        if (notificationManager(context).currentInterruptionFilter !=
            NotificationManager.INTERRUPTION_FILTER_PRIORITY
        ) return
        filterBeforeZen = NotificationManager.INTERRUPTION_FILTER_ALL
        zenApplied = true
    }

    /**
     * We use [onAppOpened] to enable the zen mode frequently, as the user might have disabled it
     * manually.
     */
    override fun onAppOpened(
        context: Context, packageName: String, accessibilityEvent: AccessibilityEvent
    ) {
        setZenMode(context, true)
    }

    /**
     * Sets the zen mode to the given value. Disabling restores the filter saved in [onStart].
     * Returns whether the filter was set.
     */
    private fun setZenMode(
        context: Context, enabled: Boolean, forceSetting: Boolean = false
    ): Boolean {
        val notificationManager = notificationManager(context)
        // Query the real system state to avoid stale cache drift
        val actuallyEnabled =
            notificationManager.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY
        if (actuallyEnabled == enabled && !forceSetting) {
            return false
        }

        // Do Not Disturb access can be taken away in the system settings after the feature was
        // switched on. The call then throws, and it runs on every app switch inside the service;
        // the feature screen shows the missing permission instead.
        if (!notificationManager.isNotificationPolicyAccessGranted) return false
        return try {
            notificationManager.setInterruptionFilter(
                if (enabled) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                else filterBeforeZen
            )
            if (enabled) zenApplied = true
            true
        } catch (e: SecurityException) {
            Timber.w(e, "Do Not Disturb access refused")
            false
        }
    }

    private fun notificationManager(context: Context) =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /**
     * Checks whether the user has granted the app the permission to change the zen mode.
     */
    override fun hasPermissions(context: Context): Boolean {
        val notificationManager: NotificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return notificationManager.isNotificationPolicyAccessGranted
    }

    /**
     * Opens the system settings to grant the permission to change the zen mode.
     */
    override fun requestPermissions(context: Context, navViewModel: NavViewModel) {
        NavigationUtil.openDoNotDisturbSystemSettings(context)
    }
}