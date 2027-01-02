package com.flx_apps.digitaldetox.ui.screens.feature.commitment_password

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.flx_apps.digitaldetox.features.CommitmentPasswordFeature
import com.flx_apps.digitaldetox.rules.RuleGroups
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject

enum class CommitmentPasswordState {
    NOT_SET, SET_AND_LOCKED, SET_AND_UNLOCKED,
}

enum class CommitmentPasswordDialog {
    NONE, WALKTHROUGH, GENERATED_PASSWORD, RECOVERY, RECOVERY_DAYS, UNLOCK_TO_DISABLE,
}

@HiltViewModel
class CommitmentPasswordViewModel @Inject constructor(
    application: Application
) : AndroidViewModel(application) {

    private val context = application.applicationContext

    private val _currentState = MutableStateFlow(CommitmentPasswordState.NOT_SET)
    val currentState: StateFlow<CommitmentPasswordState> = _currentState

    private val _showDialog = MutableStateFlow(CommitmentPasswordDialog.NONE)
    val showDialog: StateFlow<CommitmentPasswordDialog> = _showDialog

    private val _generatedPassword = MutableStateFlow("")
    val generatedPassword: StateFlow<String> = _generatedPassword

    private val _passwordInput = MutableStateFlow("")
    val passwordInput: StateFlow<String> = _passwordInput

    private val _wrongPassphrase = MutableStateFlow(false)
    val wrongPassphrase: StateFlow<Boolean> = _wrongPassphrase

    private val _verifying = MutableStateFlow(false)
    val verifying: StateFlow<Boolean> = _verifying

    private val _isRecoveryInProgress = MutableStateFlow(false)
    val isRecoveryInProgress: StateFlow<Boolean> = _isRecoveryInProgress

    private val _isRecoveryReady = MutableStateFlow(false)
    val isRecoveryReady: StateFlow<Boolean> = _isRecoveryReady

    private val _remainingRecoveryTime = MutableStateFlow(0L)
    val remainingRecoveryTime: StateFlow<Long> = _remainingRecoveryTime

    private val _recoveryDays = MutableStateFlow(CommitmentPasswordFeature.recoveryDays)
    val recoveryDays: StateFlow<Int> = _recoveryDays

    private val _lockableFeatures =
        MutableStateFlow<List<CommitmentPasswordFeature.Lockable>>(emptyList())
    val lockableFeatures: StateFlow<List<CommitmentPasswordFeature.Lockable>> = _lockableFeatures

    private val _selectedFeatureIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedFeatureIds: StateFlow<Set<String>> = _selectedFeatureIds

    init {
        updateState()
        loadLockableFeatures()
        viewModelScope.launch {
            CommitmentPasswordFeature.stateToken.collect {
                updateState()
            }
        }
        // groups come and go and get renamed while this screen is open
        viewModelScope.launch {
            RuleGroups.changes.collect { loadLockableFeatures() }
        }
    }

    fun updateState() {
        val isPasswordSet = CommitmentPasswordFeature.isPasswordSet(context)
        val isLocked =
            CommitmentPasswordFeature.isActivated && !CommitmentPasswordFeature.isSessionUnlocked()

        _currentState.value = when {
            !isPasswordSet -> CommitmentPasswordState.NOT_SET
            isLocked -> CommitmentPasswordState.SET_AND_LOCKED
            else -> CommitmentPasswordState.SET_AND_UNLOCKED
        }

        _isRecoveryInProgress.value = CommitmentPasswordFeature.isRecoveryInProgress()
        _isRecoveryReady.value = CommitmentPasswordFeature.isRecoveryReady()
        _remainingRecoveryTime.value = CommitmentPasswordFeature.getRemainingRecoveryTime()
        _recoveryDays.value = CommitmentPasswordFeature.recoveryDays
        updateSelection(CommitmentPasswordFeature.getLockables(context))
    }

    private fun loadLockableFeatures() {
        val features = CommitmentPasswordFeature.getLockables(context)
        _lockableFeatures.value = features
        updateSelection(features)
    }

    /**
     * As long as nothing was chosen, the defaults are selected: they are what switching the
     * password on locks, see [CommitmentPasswordFeature.initializeLockedFeatures].
     */
    private fun updateSelection(features: List<CommitmentPasswordFeature.Lockable>) {
        _selectedFeatureIds.value = if (CommitmentPasswordFeature.lockedFeatureIds.isEmpty()) {
            features.filter { it.lockedByDefault }.map { it.id }.toSet()
        } else {
            CommitmentPasswordFeature.getConfiguredLockedFeatureIds()
        }
    }

    fun toggleFeatureSelection(featureId: String) {
        val current = _selectedFeatureIds.value.toMutableSet()
        if (current.contains(featureId)) current.remove(featureId) else current.add(featureId)
        _selectedFeatureIds.value = current
        CommitmentPasswordFeature.updateLockedFeatureIds(current)
    }

    fun selectAllFeatures() {
        val allIds = _lockableFeatures.value.map { it.id }.toSet()
        _selectedFeatureIds.value = allIds
        CommitmentPasswordFeature.updateLockedFeatureIds(allIds)
    }

    fun deselectAllFeatures() {
        _selectedFeatureIds.value = emptySet()
        CommitmentPasswordFeature.updateLockedFeatureIds(emptySet())
    }

    fun showWalkthroughDialog() {
        _showDialog.value = CommitmentPasswordDialog.WALKTHROUGH
    }

    fun onWalkthroughAccepted() {
        viewModelScope.launch {
            val password = CommitmentPasswordFeature.generatePassphrase()
            _generatedPassword.value = password
            // BCrypt with work factor 12 takes a few hundred ms — keep it off the main thread
            val passwordSet = withContext(Dispatchers.Default) {
                CommitmentPasswordFeature.setPassword(context, password)
            }
            if (passwordSet) {
                _showDialog.value = CommitmentPasswordDialog.GENERATED_PASSWORD
            } else {
                Timber.e("Failed to set password")
                _showDialog.value = CommitmentPasswordDialog.NONE
            }
        }
    }

    fun onPasswordSaved() {
        CommitmentPasswordFeature.initializeLockedFeatures()
        CommitmentPasswordFeature.lockSession()
        CommitmentPasswordFeature.updateActivationState(true, dispatchLifecycle = true)
        _showDialog.value = CommitmentPasswordDialog.NONE
        updateState()
    }

    fun onPasswordInputChanged(input: String) {
        _passwordInput.value = input
        _wrongPassphrase.value = false
    }

    fun initiateRecovery() {
        CommitmentPasswordFeature.initiateRecovery(context)
        _showDialog.value = CommitmentPasswordDialog.RECOVERY
        updateState()
    }

    fun cancelRecovery() {
        CommitmentPasswordFeature.cancelRecovery(context)
        _showDialog.value = CommitmentPasswordDialog.NONE
        updateState()
    }

    fun showRecoveryDialog() {
        _showDialog.value = CommitmentPasswordDialog.RECOVERY
    }

    fun showRecoveryDaysDialog() {
        _showDialog.value = CommitmentPasswordDialog.RECOVERY_DAYS
    }

    /** The recovery waits the user may pick right now, see [CommitmentPasswordFeature.mayChangeRecoveryDays]. */
    fun selectableRecoveryDays(): List<Int> =
        CommitmentPasswordFeature.RECOVERY_DAYS_RANGE.filter(CommitmentPasswordFeature::mayChangeRecoveryDays)

    fun changeRecoveryDays(days: Int) {
        CommitmentPasswordFeature.changeRecoveryDays(days)
        updateState()
    }

    fun completeRecovery() {
        viewModelScope.launch {
            if (CommitmentPasswordFeature.completeRecovery(context)) {
                // with the recovery used up, its dialog would offer to start another one meanwhile
                _showDialog.value = CommitmentPasswordDialog.NONE
                CommitmentPasswordFeature.updateActivationState(false, dispatchLifecycle = true)
                val password = CommitmentPasswordFeature.generatePassphrase()
                _generatedPassword.value = password
                val passwordSet = withContext(Dispatchers.Default) {
                    CommitmentPasswordFeature.setPassword(context, password)
                }
                if (passwordSet) {
                    _showDialog.value = CommitmentPasswordDialog.GENERATED_PASSWORD
                } else {
                    _showDialog.value = CommitmentPasswordDialog.NONE
                }
                updateState()
            }
        }
    }

    fun showUnlockToDisableDialog() {
        _passwordInput.value = ""
        _wrongPassphrase.value = false
        _showDialog.value = CommitmentPasswordDialog.UNLOCK_TO_DISABLE
    }

    fun verifyAndDisable(onDisabled: () -> Unit) {
        // one check at a time: each one that fails uses up a try
        if (_verifying.value) return
        _verifying.value = true
        viewModelScope.launch {
            val isValid = withContext(Dispatchers.Default) {
                CommitmentPasswordFeature.verifyPassword(context, _passwordInput.value)
            }
            _verifying.value = false
            if (isValid) {
                CommitmentPasswordFeature.clearPasswordData(context)
                CommitmentPasswordFeature.lockSession()
                CommitmentPasswordFeature.updateActivationState(false, dispatchLifecycle = true)
                _showDialog.value = CommitmentPasswordDialog.NONE
                _passwordInput.value = ""
                updateState()
                onDisabled()
            } else {
                _wrongPassphrase.value = true
                updateState()
                if (CommitmentPasswordFeature.isLockedOut()) {
                    _showDialog.value = CommitmentPasswordDialog.NONE
                }
            }
        }
    }

    fun dismissDialog() {
        _showDialog.value = CommitmentPasswordDialog.NONE
        _passwordInput.value = ""
        _wrongPassphrase.value = false
    }

}
