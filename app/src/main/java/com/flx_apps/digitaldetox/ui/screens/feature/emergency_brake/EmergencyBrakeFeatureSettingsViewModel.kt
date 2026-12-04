package com.flx_apps.digitaldetox.ui.screens.feature.emergency_brake

import android.app.Application
import android.os.Build
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.lifecycle.AndroidViewModel
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.features.CommitmentPasswordFeature
import com.flx_apps.digitaldetox.features.EmergencyBrakeFeature
import com.flx_apps.digitaldetox.rules.BrakeMode
import com.flx_apps.digitaldetox.rules.GroupId
import com.flx_apps.digitaldetox.rules.RuleGroups
import com.flx_apps.digitaldetox.system_integration.EmergencyBrakeTileService
import com.flx_apps.digitaldetox.system_integration.PullBrakeActivity
import com.flx_apps.digitaldetox.util.offerQuickSettingsTile
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * The possible dialogs that can be shown.
 * We use an enum, as only one dialog can be shown at a time.
 */
enum class EmergencyBrakeDialog {
    NONE, DURATION, END_EARLY, AUTO_PULL_BREAKS, AUTO_PULL_WINDOW, AUTO_PULL_DURATION,
    GROUP_BRAKE_MODE, OTHERS_BRAKE_MODE
}

/**
 * The view model for the emergency brake settings. The running brake is not in here: it changes
 * from the outside as well (the tile, the notification, its own end), so the screen reads it off
 * [EmergencyBrakeFeature.stateToken].
 */
@HiltViewModel
class EmergencyBrakeFeatureSettingsViewModel @Inject constructor(application: Application) :
    AndroidViewModel(application) {
    /** The duration picked for the next brake, in minutes. */
    private val _duration = MutableStateFlow(
        TimeUnit.MILLISECONDS.toMinutes(EmergencyBrakeFeature.lastDuration).toInt()
    )
    val duration = _duration.asStateFlow()

    private val _visibleDialog = MutableStateFlow(EmergencyBrakeDialog.NONE)
    val visibleDialog = _visibleDialog.asStateFlow()

    private val _autoPull = MutableStateFlow(EmergencyBrakeFeature.autoPull)
    val autoPull = _autoPull.asStateFlow()

    private val _autoPullBreaks = MutableStateFlow(EmergencyBrakeFeature.autoPullBreaks)
    val autoPullBreaks = _autoPullBreaks.asStateFlow()

    /** In minutes. */
    private val _autoPullWindow = MutableStateFlow(
        TimeUnit.MILLISECONDS.toMinutes(EmergencyBrakeFeature.autoPullWindow).toInt()
    )
    val autoPullWindow = _autoPullWindow.asStateFlow()

    /** In minutes. */
    private val _autoPullDuration = MutableStateFlow(
        TimeUnit.MILLISECONDS.toMinutes(EmergencyBrakeFeature.autoPullDuration).toInt()
    )
    val autoPullDuration = _autoPullDuration.asStateFlow()

    private val _graysOthers = MutableStateFlow(EmergencyBrakeFeature.graysOthers)
    val graysOthers = _graysOthers.asStateFlow()

    /** The group whose [GROUP_BRAKE_MODE][EmergencyBrakeDialog.GROUP_BRAKE_MODE] is being picked. */
    private val _brakeModeGroupId = MutableStateFlow<GroupId?>(null)
    val brakeModeGroupId = _brakeModeGroupId.asStateFlow()

    fun setDuration(minutes: Int) {
        _duration.value = minutes
    }

    fun setVisibilityOfDialog(dialog: EmergencyBrakeDialog) {
        _visibleDialog.value = dialog
    }

    /** Pulls the brake for the picked duration. */
    fun pull() {
        EmergencyBrakeFeature.pull(getApplication(), pickedDurationMs())
    }

    /** Makes the running brake last the picked duration longer. */
    fun extend() {
        EmergencyBrakeFeature.extend(getApplication(), pickedDurationMs())
    }

    private fun pickedDurationMs(): Long = TimeUnit.MINUTES.toMillis(_duration.value.toLong())

    fun undo() {
        EmergencyBrakeFeature.undo(getApplication())
    }

    fun requestEnd() {
        EmergencyBrakeFeature.requestEnd(getApplication())
        setVisibilityOfDialog(EmergencyBrakeDialog.NONE)
    }

    fun withdrawEndRequest() {
        EmergencyBrakeFeature.withdrawEndRequest(getApplication())
    }

    fun pickBrakeMode(groupId: GroupId) {
        _brakeModeGroupId.value = groupId
        setVisibilityOfDialog(EmergencyBrakeDialog.GROUP_BRAKE_MODE)
    }

    fun setBrakeMode(groupId: GroupId, mode: BrakeMode) {
        val group = RuleGroups.get(groupId) ?: return
        if (CommitmentPasswordFeature.isFeatureLocked(groupId) && mode < group.brakeMode) return
        group.brakeMode = mode
        RuleGroups.onChanged()
        setVisibilityOfDialog(EmergencyBrakeDialog.NONE)
    }

    fun setGraysOthers(grays: Boolean) {
        EmergencyBrakeFeature.graysOthers = grays
        _graysOthers.value = grays
        setVisibilityOfDialog(EmergencyBrakeDialog.NONE)
    }

    fun toggleAutoPull() {
        EmergencyBrakeFeature.autoPull = !EmergencyBrakeFeature.autoPull
        _autoPull.value = EmergencyBrakeFeature.autoPull
    }

    fun setAutoPullBreaks(breaks: Int) {
        EmergencyBrakeFeature.autoPullBreaks = breaks
        _autoPullBreaks.value = breaks
    }

    fun setAutoPullWindow(minutes: Int) {
        EmergencyBrakeFeature.autoPullWindow = TimeUnit.MINUTES.toMillis(minutes.toLong())
        _autoPullWindow.value = minutes
    }

    fun setAutoPullDuration(minutes: Int) {
        EmergencyBrakeFeature.autoPullDuration = TimeUnit.MINUTES.toMillis(minutes.toLong())
        _autoPullDuration.value = minutes
    }

    /** A launcher that takes no shortcuts from apps still offers it on the long-pressed icon. */
    fun requestHomeScreenIcon() {
        val context = getApplication<Application>()
        if (!PullBrakeActivity.requestHomeScreenIcon(context)) {
            Toast.makeText(
                context, R.string.feature_brake_fromHomeScreen_unsupported, Toast.LENGTH_LONG
            ).show()
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun requestAddQuickSettingsTile() = offerQuickSettingsTile(
        getApplication(),
        EmergencyBrakeTileService::class.java,
        R.string.feature_brake,
        R.drawable.ic_brake,
        R.string.feature_brake_fromQuickSettings_alreadyAdded
    )
}
