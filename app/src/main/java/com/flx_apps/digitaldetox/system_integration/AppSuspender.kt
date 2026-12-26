package com.flx_apps.digitaldetox.system_integration

import android.content.pm.ApplicationInfo
import android.os.Process
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.flx_apps.digitaldetox.DetoxDroidApplication
import com.flx_apps.digitaldetox.data.DataStoreProperty
import com.flx_apps.digitaldetox.util.ShizukuUtils
import timber.log.Timber
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Suspends and releases apps through the package manager's shell interface, over Shizuku.
 *
 * A suspended app is greyed out in the launcher and cannot be started: the system shows a dialog
 * instead. Unlike deactivating an app it needs no device owner, which most phones cannot give,
 * and unlike a blocking overlay the user never gets into the app at all.
 *
 * What makes this dangerous is that a suspension outlives everything that created it. It survives
 * our process, a reboot, and the Shizuku session that carried the command, and nothing in the
 * system ever lifts it on its own. So the record of what is suspended is persisted before the
 * command runs, never dropped because a command failed, and every path that ends the enforcement
 * tries to release; the periodic service check tries again, for the case where Shizuku was gone
 * at the time. Releasing an app that is not suspended does nothing, so trying too often is free
 * and trying too rarely is not.
 */
object AppSuspender {
    /**
     * The packages DetoxDroid has suspended and not released again. Persisted, because after a
     * process death this is the only record of what has to be handed back.
     */
    private var suspendedApps: Set<String> by DataStoreProperty(
        stringSetPreferencesKey("AppSuspender_suspendedApps"), emptySet()
    )

    val hasSuspendedApps: Boolean get() = suspendedApps.isNotEmpty()

    /** Whether a command would run right now without putting a permission dialog in front of it. */
    val isAvailable: Boolean get() = ShizukuUtils.canExecuteCommandsSilently()

    /**
     * Every command, together with the record it reads and writes, runs here one after the other.
     * Each one is a shell of its own, so two of them in flight at once could finish in any order:
     * a release overtaken by a later suspension of the same app would leave it suspended and out
     * of the record, which is the only way back.
     */
    private val commands = Executors.newSingleThreadExecutor()

    /** How long one command may take before the next one goes ahead. */
    private const val COMMAND_TIMEOUT_S = 30L

    /**
     * Suspends [packageNames], minus the ones already suspended and DetoxDroid itself.
     *
     * "Already suspended" is asked of the system, not of the record: the record also holds apps
     * whose command failed or that the system refused (the launcher, the dialer, a device admin),
     * and apps someone else has released since. Skipping those would leave them open for as long
     * as the lock lasts.
     */
    fun suspend(packageNames: Collection<String>) {
        val requested = packageNames.toList()
        commands.execute {
            val targets = requested
                .filter { ShizukuUtils.isSafePackageName(it) }
                .filterNot { it == DetoxDroidApplication.appContext.packageName }
                .filterNot { it in NEVER_SUSPENDED }
                .filter { isInstalledAndNotSuspended(it) }
            if (targets.isEmpty()) return@execute
            if (!isAvailable) {
                Timber.w("Cannot suspend %s, Shizuku is not available", targets)
                return@execute
            }
            // Recorded before the command runs and kept even if it fails: a suspension we do not
            // know about is one nothing will ever undo, while a release of an app that was never
            // suspended costs nothing.
            suspendedApps = suspendedApps + targets
            run("pm suspend", targets)
        }
    }

    /**
     * Releases everything this object suspended. A failure leaves the record in place, so the next
     * attempt covers it.
     */
    fun releaseAll() = releaseAllExcept(emptySet())

    /**
     * Releases what this object suspended, except [keep]. Taken from the record when its turn
     * comes, so a suspension still waiting ahead of it is released as well. A failure leaves the
     * record in place, so the next attempt covers it.
     */
    fun releaseAllExcept(keep: Set<String>) {
        commands.execute {
            val targets = (suspendedApps - keep).toList()
            if (targets.isEmpty()) return@execute
            if (!isAvailable) {
                Timber.w("Cannot release %s yet, Shizuku is not available", targets)
                return@execute
            }
            if (run("pm unsuspend", targets)) suspendedApps = suspendedApps - targets.toSet()
        }
    }

    private fun isInstalledAndNotSuspended(packageName: String): Boolean = runCatching {
        val info = DetoxDroidApplication.appContext.packageManager.getApplicationInfo(packageName, 0)
        info.flags and ApplicationInfo.FLAG_SUSPENDED == 0
    }.getOrDefault(false)

    /**
     * Runs [command] for each of [packages] in the user DetoxDroid runs in, and waits for it.
     * Without `--user` the package manager acts on the system user, so on a secondary user every
     * command would succeed and change nothing there. Its exit code does not say whether an app
     * was suspended either: a refused one still exits with 0 and prints "new suspended state:
     * false".
     */
    private fun run(command: String, packages: List<String>): Boolean {
        val user = Process.myUid() / PER_USER_RANGE
        val script = packages.joinToString("\n") { "$command --user $user $it" }
        val done = CountDownLatch(1)
        var succeeded = false
        ShizukuUtils.executeCommand(script) { success, output ->
            Timber.i("%s %s: success=%b %s", command, packages, success, output)
            succeeded = success
            done.countDown()
        }
        if (!done.await(COMMAND_TIMEOUT_S, TimeUnit.SECONDS)) {
            Timber.w("%s %s: no answer, going on", command, packages)
        }
        return succeeded
    }

    /** The span of uids each Android user gets; a uid divided by it is the user id. */
    private const val PER_USER_RANGE = 100_000

    /**
     * Apps a lock only ever gets the block screen for. After a reboot Shizuku has to be started
     * again from its own app, with wireless debugging switched on in Settings, and it is the only
     * thing that can hand a suspended app back: with either of them suspended, nothing on the
     * phone could undo any suspension. The package manager refuses the launcher and the dialer
     * by itself.
     */
    internal val NEVER_SUSPENDED = setOf(
        "com.android.settings",
        "com.android.systemui",
        "com.miui.securitycenter",
        "moe.shizuku.privileged.api",
    )
}
