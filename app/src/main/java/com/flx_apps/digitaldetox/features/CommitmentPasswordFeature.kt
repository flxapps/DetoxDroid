package com.flx_apps.digitaldetox.features

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.flx_apps.digitaldetox.DetoxDroidApplication
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.data.DataStoreProperty
import com.flx_apps.digitaldetox.data.EncryptedPrefs
import com.flx_apps.digitaldetox.feature_types.Feature
import com.flx_apps.digitaldetox.feature_types.FeatureTexts
import com.flx_apps.digitaldetox.feature_types.LockableFeature
import com.flx_apps.digitaldetox.feature_types.NeedsPermissionsFeature
import com.flx_apps.digitaldetox.rules.RuleGroups
import com.flx_apps.digitaldetox.rules.Step
import com.flx_apps.digitaldetox.system_integration.DetoxDroidDeviceAdminReceiver
import com.flx_apps.digitaldetox.ui.screens.feature.commitment_password.CommitmentPasswordFeatureSettingsSection
import com.flx_apps.digitaldetox.ui.screens.nav_host.NavViewModel
import com.flx_apps.digitaldetox.util.TrustedClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.mindrot.jbcrypt.BCrypt
import timber.log.Timber
import java.security.SecureRandom

val CommitmentPasswordFeatureId = Feature.createId(CommitmentPasswordFeature::class.java)

/**
 * The Commitment Password Feature adds an extra layer of commitment by requiring a passphrase to
 * unlock DetoxDroid settings. Once enabled, the selected features are locked behind the passphrase
 * and DetoxDroid cannot be stopped until the session is unlocked.
 *
 * Security:
 * - BCrypt hashing (work factor 12) stored in an [EncryptedPrefs] store
 * - Max 3 attempts → 5-minute cooldown
 * - A recovery wait of 1 to 30 days for forgotten passphrases, see [recoveryDays]
 * - Both waits run on [TrustedClock], so setting the date forward cuts neither short
 * - Device Admin required; Device Owner enables uninstall blocking
 */
object CommitmentPasswordFeature : Feature(), NeedsPermissionsFeature {
    override val texts: FeatureTexts = FeatureTexts(
        title = R.string.feature_commitmentPassword,
        subtitle = R.string.feature_commitmentPassword_subtitle,
        description = R.string.feature_commitmentPassword_description,
    )
    override val iconRes: Int = R.drawable.ic_lock
    override val settingsContent: @Composable () -> Unit = {
        CommitmentPasswordFeatureSettingsSection()
    }

    private const val PREFS_NAME = "commitment_password_prefs"
    private const val KEY_PASSWORD_HASH = "password_hash"
    private const val LOCKED_FEATURES_NONE_SENTINEL = "__NONE__"

    const val MAX_FAILED_ATTEMPTS = 3
    const val LOCKOUT_DURATION_MS = 5 * 60 * 1000L
    val RECOVERY_DAYS_RANGE = 1..30
    private const val DAY_MS = 24 * 60 * 60 * 1000L

    /**
     * How long a recovery stays ready once its wait is over. Starting one costs nothing, so one
     * that never lapsed would be started on the first day and kept as a way out for good.
     */
    private const val RECOVERY_READY_FOR_MS = DAY_MS

    private const val PASSPHRASE_WORD_COUNT = 5

    // Wordlist for passphrase generation (no ambiguous characters/words)
    private val WORD_LIST = listOf(
        "apple", "brave", "cloud", "dance", "eagle", "flame", "green", "happy", "ivory", "jumpy",
        "kneel", "lemon", "mango", "noble", "ocean", "pearl", "queen", "robin", "solar", "tiger",
        "ultra", "vivid", "wheat", "xenon", "yacht", "zebra", "amber", "blaze", "cedar", "drift",
        "ember", "frost", "grace", "heron", "inlet", "jewel", "karma", "lunar", "maple", "north",
        "onyx", "prism", "quartz", "river", "storm", "topaz", "umbra", "vapor", "willow", "xray"
    )

    /**
     * Whether the user has unlocked the settings for this session.
     * Resets to false on app restart (in-memory only).
     */
    private var sessionUnlocked: Boolean = false
    private val _stateToken = MutableStateFlow(0L)
    val stateToken: StateFlow<Long> = _stateToken.asStateFlow()

    var failedAttempts: Int by DataStoreProperty(
        intPreferencesKey("${id}_failedAttempts"), 0
    )

    var lockoutUntil: Long by DataStoreProperty(
        longPreferencesKey("${id}_lockoutUntil"), 0L
    )

    var recoveryInitiatedAt: Long by DataStoreProperty(
        longPreferencesKey("${id}_recoveryInitiatedAt"), 0L
    )

    /**
     * How many days a recovery waits before the passphrase can be reset. A recovery that is
     * running already follows a change. While the settings are locked the wait can only grow, see
     * [changeRecoveryDays], or forgetting the passphrase on purpose would be the quick way out.
     */
    var recoveryDays: Int by DataStoreProperty(
        intPreferencesKey("${id}_recoveryDays"), RECOVERY_DAYS_RANGE.first
    )
        private set

    val recoveryDurationMs: Long get() = recoveryDays.coerceIn(RECOVERY_DAYS_RANGE) * DAY_MS

    /** Whether [days] may be set now: any length while unlocked, only a longer one while locked. */
    fun mayChangeRecoveryDays(days: Int): Boolean =
        days in RECOVERY_DAYS_RANGE && (days >= recoveryDays || !isActivated || sessionUnlocked)

    fun changeRecoveryDays(days: Int) {
        if (!mayChangeRecoveryDays(days)) return
        recoveryDays = days
        notifyStateChanged()
    }

    /**
     * Set of feature IDs explicitly selected to be locked by the password.
     * Empty is treated as a legacy state and falls back to locking all [LockableFeature] instances.
     * Explicit "lock none" is stored via [LOCKED_FEATURES_NONE_SENTINEL].
     */
    var lockedFeatureIds: Set<String> by DataStoreProperty(
        stringSetPreferencesKey("${id}_lockedFeatureIds"), emptySet()
    )

    /**
     * The ids the password locks, as the lock list shows them: an explicit "none" is empty, and
     * the all-groups entry older states hold stands for every group there is.
     */
    fun getConfiguredLockedFeatureIds(): Set<String> {
        val ids = lockedFeatureIds
        val groups = RuleGroups.all.mapTo(mutableSetOf()) { it.id }
        return when {
            ids.contains(LOCKED_FEATURES_NONE_SENTINEL) -> emptySet()
            RuleGroups.LOCK_ID in ids -> ids - RuleGroups.LOCK_ID + groups
            else -> ids
        }.filterTo(mutableSetOf()) { !RuleGroups.isGroupId(it) || it in groups }
    }

    /** A group is gone: its id leaves the lock list, where it would otherwise be counted on. */
    fun forgetLockable(id: String) {
        val ids = lockedFeatureIds
        if (id !in ids) return
        updateLockedFeatureIds(ids - id)
    }

    private fun notifyStateChanged() {
        _stateToken.update { it + 1 }
    }

    /**
     * Cached store instance. Opening one is expensive (Keystore access + file I/O) and
     * [isFeatureProtected] is called from the UI for every feature tile, so it is opened once
     * per process.
     */
    @Volatile
    private var encryptedPrefs: SharedPreferences? = null

    /**
     * Set once the store turned out to be unopenable, so that opening it is not retried for every
     * caller that asks. The next app start tries once more.
     */
    @Volatile
    private var encryptedPrefsUnavailable = false

    /**
     * The store holding the hash, or null on a device whose keystore will not give one at all.
     * Callers have to cope with null rather than assume the passphrase can be reached.
     *
     * [EncryptedPrefs.open] drops the file when the keystore can no longer decrypt it, so the
     * passphrase can disappear here. That leaves it unset, a state the rest of the feature and the
     * settings UI already handle.
     */
    private fun getEncryptedPrefs(context: Context): SharedPreferences? {
        encryptedPrefs?.let { return it }
        if (encryptedPrefsUnavailable) return null
        synchronized(this) {
            encryptedPrefs?.let { return it }
            if (encryptedPrefsUnavailable) return null
            val prefs = EncryptedPrefs.open(context, PREFS_NAME, ::onPasswordStoreDiscarded)
            encryptedPrefs = prefs
            encryptedPrefsUnavailable = prefs == null
            return prefs
        }
    }

    /**
     * The hash went with the discarded store, so the attempt counters and a recovery that was
     * waiting on it no longer point at anything.
     */
    private fun onPasswordStoreDiscarded() {
        failedAttempts = 0
        lockoutUntil = 0L
        recoveryInitiatedAt = 0L
    }

    // region Session

    /** How long an unlocked session outlasts leaving DetoxDroid for another app. */
    private const val RELOCK_AFTER_LEAVING_MS = 5 * 60 * 1000L

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var relockPending = false
    private val relockSession = Runnable {
        relockPending = false
        if (sessionUnlocked) lockSession()
    }

    fun unlockSession() {
        sessionUnlocked = true
        notifyStateChanged()
    }

    /**
     * Ends an unlocked session once the user is done with DetoxDroid: when the screen goes off,
     * or a few minutes after another app came to the front, which leaves time to grant something
     * in Settings and come back. The accessibility service keeps the process alive for days, so
     * the session would otherwise last as long, and with it the way to switch the service off.
     */
    fun onLeftDetoxDroid(screenOff: Boolean = false) {
        if (!sessionUnlocked) return
        if (screenOff) {
            onBackInDetoxDroid()
            lockSession()
            return
        }
        // the first app after DetoxDroid starts the count, the ones after it don't restart it
        if (relockPending) return
        relockPending = true
        mainHandler.postDelayed(relockSession, RELOCK_AFTER_LEAVING_MS)
    }

    /** DetoxDroid is in front again, so the session it left unlocked carries on. */
    fun onBackInDetoxDroid() {
        mainHandler.removeCallbacks(relockSession)
        relockPending = false
    }

    fun lockSession() {
        sessionUnlocked = false
        notifyStateChanged()
    }

    fun isSessionUnlocked(): Boolean = sessionUnlocked

    // endregion

    // region Password state helpers

    fun isPasswordSet(context: Context): Boolean {
        return getEncryptedPrefs(context)?.contains(KEY_PASSWORD_HASH) == true
    }

    fun isLockedOut(): Boolean = TrustedClock.now() < lockoutUntil

    fun getRemainingLockoutTime(): Long =
        (lockoutUntil - TrustedClock.now()).coerceAtLeast(0L)

    fun isRecoveryInProgress(): Boolean =
        recoveryInitiatedAt > 0 && TrustedClock.now() < recoveryInitiatedAt + recoveryDurationMs

    /** Whether the wait is over and the passphrase can be reset, see [RECOVERY_READY_FOR_MS]. */
    fun isRecoveryReady(): Boolean {
        if (recoveryInitiatedAt <= 0) return false
        val readyAt = recoveryInitiatedAt + recoveryDurationMs
        return TrustedClock.now() in readyAt until readyAt + RECOVERY_READY_FOR_MS
    }

    /** Whether a recovery is waiting or ready; one that lapsed has to be started again. */
    fun isRecoveryStarted(): Boolean = isRecoveryInProgress() || isRecoveryReady()

    fun getRemainingRecoveryTime(): Long =
        (recoveryInitiatedAt + recoveryDurationMs - TrustedClock.now()).coerceAtLeast(0L)

    // endregion

    // region Feature locking

    /**
     * Returns true if the given feature is currently locked (i.e., protected AND session is not
     * unlocked).
     */
    fun isFeatureLocked(featureId: String): Boolean {
        if (!isFeatureProtected(featureId)) return false
        return !sessionUnlocked
    }

    /**
     * Whether the feature or group with [featureId] is configured to be protected by the
     * password, regardless of whether the session is currently unlocked. [RuleGroups.LOCK_ID]
     * asks about the groups as a whole: any of them.
     *
     * Groups lock one by one. That opens no way around a locked group, since every group that
     * covers an app applies and the strictest wins: another group can only add to what a locked
     * one does, never take from it. The step features are lockables of their own: their screens
     * hold the settings behind the steps, and the list says whether those are locked as well.
     */
    fun isFeatureProtected(featureId: String): Boolean {
        if (!isActivated) return false
        if (!isPasswordSet(DetoxDroidApplication.appContext)) return false
        if (featureId == id) return true

        // Explicit user choice: lock no feature settings.
        if (lockedFeatureIds.contains(LOCKED_FEATURES_NONE_SENTINEL)) return false
        if (featureId == RuleGroups.LOCK_ID) return RuleGroups.all.any { isFeatureProtected(it.id) }
        return if (lockedFeatureIds.isEmpty()) {
            // Backward-compatibility fallback for older persisted states.
            getLockables().any { it.id == featureId }
        } else {
            featureId in lockedFeatureIds ||
                    RuleGroups.isGroupId(featureId) && RuleGroups.LOCK_ID in lockedFeatureIds
        }
    }

    /**
     * Something the password can lock: a group, or a feature that implements [LockableFeature]. A
     * step feature stands in the list next to the groups that use its step, so its [subtitle] says
     * that it is the settings behind the step that are locked here.
     */
    data class Lockable(
        val id: String, val title: String, val lockedByDefault: Boolean, val subtitle: String? = null
    )

    /** Everything the password can lock, the groups first. */
    fun getLockables(context: Context = DetoxDroidApplication.appContext): List<Lockable> =
        RuleGroups.all.map { group ->
            Lockable(
                group.id, group.name.ifBlank { context.getString(R.string.ruleGroups_unnamed) },
                lockedByDefault = true
            )
        } + FeaturesProvider.featureList.filterIsInstance<LockableFeature>()
            .filterIsInstance<Feature>().filter { it.id != id }
            .map { feature ->
                val subtitle = if (Step.entries.any { it.feature == feature }) {
                    context.getString(feature.texts.subtitle)
                } else null
                Lockable(
                    feature.id, context.getString(feature.texts.title),
                    (feature as LockableFeature).lockedByDefault, subtitle
                )
            }

    /**
     * Populate [lockedFeatureIds] from the current default selections (every group and every
     * lockable feature whose [LockableFeature.lockedByDefault] is true). Called once when
     * enabling the feature. A group made later starts out unlocked: it can only add rules.
     */
    fun initializeLockedFeatures() {
        if (lockedFeatureIds.isEmpty()) {
            updateLockedFeatureIds(
                getLockables().filter { it.lockedByDefault }.map { it.id }.toSet()
            )
        }
    }

    fun updateLockedFeatureIds(featureIds: Set<String>) {
        val sanitizedIds = featureIds
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != LOCKED_FEATURES_NONE_SENTINEL }
            .toSet()
        lockedFeatureIds = if (sanitizedIds.isEmpty()) {
            setOf(LOCKED_FEATURES_NONE_SENTINEL)
        } else {
            sanitizedIds
        }
        notifyStateChanged()
    }

    fun updateActivationState(activated: Boolean, dispatchLifecycle: Boolean = false) {
        isActivated = activated
        notifyStateChanged()
        if (dispatchLifecycle) {
            FeaturesProvider.startOrStopFeature(this)
            notifyStateChanged()
        }
    }

    // endregion

    // region Passphrase generation & password management

    fun generatePassphrase(wordCount: Int = PASSPHRASE_WORD_COUNT): String {
        val random = SecureRandom()
        return (1..wordCount).joinToString("-") { WORD_LIST[random.nextInt(WORD_LIST.size)] }
    }

    fun setPassword(context: Context, password: String): Boolean {
        val prefs = getEncryptedPrefs(context) ?: return false
        return try {
            val hash = BCrypt.hashpw(password, BCrypt.gensalt(12))
            prefs.edit().putString(KEY_PASSWORD_HASH, hash).apply()
            failedAttempts = 0
            lockoutUntil = 0L
            recoveryInitiatedAt = 0L
            notifyStateChanged()
            true
        } catch (e: Exception) {
            Timber.e(e, "Failed to set password")
            false
        }
    }

    fun verifyPassword(context: Context, password: String): Boolean {
        if (isLockedOut()) return false
        val hash = getEncryptedPrefs(context)?.getString(KEY_PASSWORD_HASH, null) ?: return false
        return try {
            val valid = BCrypt.checkpw(password, hash)
            if (valid) {
                failedAttempts = 0
                lockoutUntil = 0L
                // whoever knows the passphrase has no use for a recovery waiting in the background
                if (recoveryInitiatedAt > 0) cancelRecovery(context)
            } else {
                failedAttempts++
                if (failedAttempts >= MAX_FAILED_ATTEMPTS) {
                    lockoutUntil = TrustedClock.sync() + LOCKOUT_DURATION_MS
                    Timber.w("User locked out after $failedAttempts failed attempts")
                }
            }
            notifyStateChanged()
            valid
        } catch (e: Exception) {
            Timber.e(e, "Failed to verify password")
            false
        }
    }

    // endregion

    // region Recovery

    fun initiateRecovery(context: Context) {
        recoveryInitiatedAt = TrustedClock.sync()
        failedAttempts = 0
        lockoutUntil = 0L
        scheduleRecoveryNotification(context)
        notifyStateChanged()
    }

    fun cancelRecovery(context: Context) {
        recoveryInitiatedAt = 0L
        com.flx_apps.digitaldetox.workers.PasswordRecoveryWorker.cancel(context)
        notifyStateChanged()
    }

    fun completeRecovery(context: Context): Boolean {
        if (!isRecoveryReady()) return false
        getEncryptedPrefs(context)?.edit()?.remove(KEY_PASSWORD_HASH)?.apply()
        recoveryInitiatedAt = 0L
        failedAttempts = 0
        lockoutUntil = 0L
        com.flx_apps.digitaldetox.workers.PasswordRecoveryWorker.cancel(context)
        notifyStateChanged()
        return true
    }

    fun clearPasswordData(context: Context) {
        getEncryptedPrefs(context)?.edit()?.clear()?.apply()
        failedAttempts = 0
        lockoutUntil = 0L
        recoveryInitiatedAt = 0L
        DetoxDroidDeviceAdminReceiver.setUninstallBlocked(context, false)
        notifyStateChanged()
    }

    private fun scheduleRecoveryNotification(context: Context) {
        com.flx_apps.digitaldetox.workers.PasswordRecoveryWorker.schedule(context)
    }

    // endregion

    // region NeedsPermissionsFeature

    override fun hasPermissions(context: Context): Boolean {
        return DetoxDroidDeviceAdminReceiver.hasDeviceAdminPermission(context)
    }

    override fun requestPermissions(context: Context, navViewModel: NavViewModel) {
        val intent = DetoxDroidDeviceAdminReceiver.createRequestDeviceAdminIntent(
            context = context,
            explanation = context.getString(R.string.feature_commitmentPassword_requiresDeviceAdmin_message)
        )

        kotlin.runCatching {
            if (context is Activity) {
                context.startActivity(intent)
            } else {
                context.startActivity(
                    intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }.onFailure {
            Timber.e(it, "Failed to open Device Admin request")
        }
    }

    // endregion

    // region Lifecycle

    /**
     * Locks the session. Without the device admin DetoxDroid can be uninstalled, but the password
     * stays on and keeps the settings and the guard: losing the admin is what the guard is there
     * to stop, so it must not be the way the password comes off.
     */
    override fun onStart(context: Context) {
        lockSession()
        if (!hasPermissions(context)) {
            if (getEncryptedPrefs(context)?.contains(KEY_PASSWORD_HASH) == false) {
                // settings restored onto another phone: backups leave the hash behind, and the
                // admin was never granted here, so there is no password to keep on
                Timber.w("CommitmentPasswordFeature: no passphrase and no Device Admin, deactivating")
                updateActivationState(false)
                return
            }
            Timber.w("CommitmentPasswordFeature: Device Admin not granted, uninstalling is open")
            return
        }
        DetoxDroidDeviceAdminReceiver.setUninstallBlocked(context, true)
    }

    override fun onPause(context: Context) {
        // nothing to do on pause
    }

    // endregion
}
