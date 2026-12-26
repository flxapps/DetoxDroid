package com.flx_apps.digitaldetox.ui.screens.home

import android.app.Application
import android.content.Intent
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import com.flx_apps.digitaldetox.features.CommitmentPasswordFeature
import com.flx_apps.digitaldetox.features.DisableAppsFeature
import com.flx_apps.digitaldetox.features.EmergencyBrakeFeature
import com.flx_apps.digitaldetox.system_integration.AccessibilityServiceController
import com.flx_apps.digitaldetox.system_integration.AppSuspender
import com.flx_apps.digitaldetox.system_integration.DetoxDroidAccessibilityService
import com.flx_apps.digitaldetox.system_integration.DetoxDroidDeviceAdminReceiver
import com.flx_apps.digitaldetox.system_integration.DetoxDroidState
import com.flx_apps.digitaldetox.util.NavigationUtil
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import timber.log.Timber
import javax.inject.Inject

/**
 * The state of the snackbar on the home screen.
 */
enum class HomeScreenSnackbarState {
    Hidden, ShowStartAcccessibilityServiceManually, CommitmentPasswordLocked, BrakeRunning
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val application: Application
) : AndroidViewModel(application) {
    /**
     * The current state of the accessibility service. This is a [StateFlow], so it can be observed
     * by other components.
     * @see DetoxDroidAccessibilityService.state
     */
    val detoxDroidState: StateFlow<DetoxDroidState> = DetoxDroidAccessibilityService.state

    private val _snackbarState = MutableStateFlow(HomeScreenSnackbarState.Hidden)
    val snackbarState: StateFlow<HomeScreenSnackbarState> = _snackbarState

    /**
     * Toggles the state of the accessibility service.
     * Returns null when blocked by the Commitment Password.
     * @param justAgreed whether the user agreed to the accessibility disclosure a moment ago. A
     * service DetoxDroid cannot switch on by itself then opens the accessibility settings directly,
     * rather than asking once more in a snackbar.
     * @return the new state of the accessibility service or null if the (de-)activation failed
     * @see DetoxDroidAccessibilityService
     * @see DetoxDroidState
     */
    fun toggleDetoxDroidIsRunning(justAgreed: Boolean = false): DetoxDroidState? {
        Timber.d("state = ${detoxDroidState.value}")

        // a paused DetoxDroid is running too: the button stops it, and the password guards that
        val shouldBeRunning = detoxDroidState.value == DetoxDroidState.Inactive

        // Block stopping DetoxDroid while Commitment Password is active and locked
        if (!shouldBeRunning
            && CommitmentPasswordFeature.isActivated
            && !CommitmentPasswordFeature.isSessionUnlocked()
        ) {
            setSnackbarState(HomeScreenSnackbarState.CommitmentPasswordLocked)
            return null
        }

        // stopping DetoxDroid would end a brake on the spot
        if (!shouldBeRunning && EmergencyBrakeFeature.isBraking()) {
            setSnackbarState(HomeScreenSnackbarState.BrakeRunning)
            return null
        }

        kotlin.runCatching {
            if (shouldBeRunning && AccessibilityServiceController.activate(application)) {
                return DetoxDroidState.Active
            } else if (!shouldBeRunning && AccessibilityServiceController.deactivate(application)) {
                return DetoxDroidState.Inactive
            }
        }

        if (shouldBeRunning && justAgreed) {
            NavigationUtil.openAccessibilitySettings(application)
            return null
        }
        setSnackbarState(HomeScreenSnackbarState.ShowStartAcccessibilityServiceManually)
        return null
    }

    fun setSnackbarState(state: HomeScreenSnackbarState) {
        _snackbarState.value = state
    }

    /**
     * Stops DetoxDroid and all running features, revokes the device admin permission and uninstalls.
     * Blocked whenever Commitment Password is active.
     */
    fun uninstallDetoxDroid(): Boolean {
        if (CommitmentPasswordFeature.isActivated) {
            setSnackbarState(HomeScreenSnackbarState.CommitmentPasswordLocked)
            return false
        }
        if (EmergencyBrakeFeature.isBraking()) {
            setSnackbarState(HomeScreenSnackbarState.BrakeRunning)
            return false
        }
        // switched off the regular way, so the system tears the service down itself: calling its
        // onDestroy from here would leave it bound and half torn down if the uninstall is cancelled
        kotlin.runCatching { AccessibilityServiceController.deactivate(application) }
        // The service stops later, and by then device owner is gone, which showing hidden apps
        // again needs. Suspensions outlive the uninstall as well, so both are handed back first.
        kotlin.runCatching { DisableAppsFeature.reactivateAllApps(application) }
        kotlin.runCatching { AppSuspender.releaseAll() }
        kotlin.runCatching { DetoxDroidDeviceAdminReceiver.revokePermission(application) }
        val intent = Intent(Intent.ACTION_DELETE)
        intent.data = "package:${application.packageName}".toUri()
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        application.startActivity(intent)
        return true
    }
}