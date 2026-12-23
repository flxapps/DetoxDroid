package com.flx_apps.digitaldetox.rules

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Telephony
import android.telecom.InCallService
import android.view.inputmethod.InputMethod
import com.flx_apps.digitaldetox.system_integration.AppSuspender
import com.flx_apps.digitaldetox.util.isSystemApp
import timber.log.Timber

/**
 * Puts apps that are installed later into the groups that ask for it, see
 * [RuleGroup.addsNewApps]. A group of selected apps covers the apps picked for it and no others,
 * so a second browser from the store would be a way around the lock on the first.
 *
 * What is new goes by name and not by install date: each group keeps the user apps it has been
 * shown ([RuleGroup.knownApps]) and takes in the ones outside of them. A date would follow the
 * phone's clock, and an app that a lock hides is reported as added again when the lock lets go.
 */
object NewApps {
    /** Whether any group takes in new apps, so there is a reason to look for them. */
    fun isWanted(): Boolean = RuleGroups.all.any { it.addsNewApps }

    /**
     * The user apps on this phone by package, the hidden ones included, or null when they cannot
     * be read. Asks the package manager for every app, so not on the main thread.
     */
    fun installedUserApps(context: Context): Set<String>? = runCatching {
        context.packageManager.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES)
            .filterNot { it.isSystemApp() }
            .mapTo(mutableSetOf()) { it.packageName }
    }.onFailure { Timber.w(it, "Could not read the installed apps") }.getOrNull()
        ?.takeIf { it.isNotEmpty() }

    /**
     * Switches taking in new apps on or off for [group]. It starts from [installed] (see
     * [installedUserApps]), the apps that are there already and stay where they are; without
     * them the start is left to [catchUp].
     */
    fun setTakingIn(group: RuleGroup, on: Boolean, installed: Set<String>?) {
        group.addsNewApps = on
        group.knownApps = if (on) installed.orEmpty() else emptySet()
    }

    /**
     * The system reported [packageName] as added.
     * @return the groups it joined
     */
    fun onPackageAdded(context: Context, packageName: String): List<RuleGroup> =
        takeIn(context, setOf(packageName))[packageName].orEmpty()

    /**
     * Shows the groups the apps that are [installed] now (see [installedUserApps]), for the ones
     * that arrived while nothing was listening. A group that has not been shown any apps yet, as
     * one out of a settings file from another phone, starts from these instead of taking them in.
     */
    fun catchUp(context: Context, installed: Set<String>) {
        RuleGroups.all.filter { it.addsNewApps && it.knownApps.isEmpty() }
            .forEach { it.knownApps = installed }
        takeIn(context, installed)
    }

    /**
     * Shows [packages] to every group that takes in new apps. The ones a group has not been shown
     * before are remembered, so each app is asked about once and one the user takes out again
     * stays out, and those of them that [mayJoin] go into its list.
     * @return per app the groups it joined
     */
    private fun takeIn(context: Context, packages: Set<String>): Map<String, List<RuleGroup>> {
        val joined = mutableMapOf<String, MutableList<RuleGroup>>()
        val mayJoin = mutableMapOf<String, Boolean>()
        RuleGroups.all.filter { it.addsNewApps && it.canHoldBackApps }.forEach { group ->
            val known = group.knownApps
            if (known.isEmpty()) return@forEach
            val new = packages - known
            if (new.isEmpty()) return@forEach
            group.knownApps = known + new
            val joining = new.filter { app ->
                app !in group.appExceptions && mayJoin.getOrPut(app) { mayJoin(context, app) }
            }
            if (joining.isEmpty()) return@forEach
            group.appExceptions += joining
            joining.forEach { joined.getOrPut(it) { mutableListOf() } += group }
        }
        if (joined.isNotEmpty()) {
            Timber.i("New apps joined their groups: %s", joined.mapValues { it.value.map(RuleGroup::id) })
            RuleGroups.onChanged()
        }
        return joined
    }

    /**
     * Whether [packageName] is an app a person opens and a lock may reach by itself: it has an
     * icon in the launcher, did not come with the phone, and the phone is not operated through
     * it. A launcher or a keyboard under a lock leaves nothing to take it out of the group with,
     * a phone app under one would put the block screen over a ringing call, an SMS app over the
     * code a login waits for, and the apps a suspension is lifted through are never held back,
     * see [AppSuspender.NEVER_SUSPENDED]. Any of them can still be added by hand.
     */
    private fun mayJoin(context: Context, packageName: String): Boolean = runCatching {
        if (packageName == context.packageName || packageName in AppSuspender.NEVER_SUSPENDED) {
            return false
        }
        val packageManager = context.packageManager
        if (packageManager.getApplicationInfo(packageName, 0).isSystemApp()) return false
        if (packageManager.getLaunchIntentForPackage(packageName) == null) return false
        val asLauncher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .setPackage(packageName)
        val asKeyboard = Intent(InputMethod.SERVICE_INTERFACE).setPackage(packageName)
        val asDialer = Intent(Intent.ACTION_DIAL).setPackage(packageName)
        val asCallScreen = Intent(InCallService.SERVICE_INTERFACE).setPackage(packageName)
        val asSmsApp = Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION).setPackage(packageName)
        packageManager.queryIntentActivities(asLauncher, 0).isEmpty() &&
                packageManager.queryIntentServices(asKeyboard, 0).isEmpty() &&
                packageManager.queryIntentActivities(asDialer, 0).isEmpty() &&
                packageManager.queryIntentServices(asCallScreen, 0).isEmpty() &&
                packageManager.queryBroadcastReceivers(asSmsApp, 0).isEmpty()
    }.onFailure { Timber.w(it, "Could not look at %s", packageName) }.getOrDefault(false)
}
