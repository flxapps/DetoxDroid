package com.flx_apps.digitaldetox.system_integration

import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.features.CommitmentPasswordFeature
import com.flx_apps.digitaldetox.ui.screens.feature.commitment_password.CommitmentPasswordTamperType
import com.flx_apps.digitaldetox.ui.screens.feature.commitment_password.CommitmentPasswordTamperWarningOverlayService
import timber.log.Timber
import java.util.Locale

internal class CommitmentPasswordTamperGuard(
    private val service: DetoxDroidAccessibilityService
) {
    private data class WindowSnapshot(
        val text: String,
        val hasSwitchLikeControl: Boolean,
        /**
         * The page is one of DetoxDroid's own pages in Settings (its header names DetoxDroid) and
         * has a switch that is on: a permission or a setting of DetoxDroid's that could be taken
         * away here. Granting one, with the switch still off, goes through.
         */
        val revokesFromDetoxDroid: Boolean
    )

    private var lastWarningAt = 0L
    private var lastUninstallBlockAssertionAt = 0L

    private val settingsPackages = setOf(
        "com.android.settings",
        "com.samsung.android.settings",
        "com.samsung.accessibility",
        "com.oneplus.settings",
        "com.coloros.settings",
        "com.miui.securitycenter"
    )
    private val packageInstallerPackages = setOf(
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.samsung.android.app.packageinstaller",
        "com.miui.packageinstaller"
    )

    private val appName by lazy { service.getString(R.string.app_displayName).lowercase() }
    private val appPackageName by lazy { service.packageName.lowercase() }

    private var serviceNamesFor: LocaleList? = null
    private var serviceNames: Set<String> = emptySet()

    /**
     * The service's name in every language Settings might show it in. Settings names it in the
     * system's language, which need not be DetoxDroid's own (a per-app language), and the system's
     * language can change while the service runs.
     */
    private fun accessibilityServiceNames(): Set<String> {
        val systemLocales = Resources.getSystem().configuration.locales
        if (systemLocales == serviceNamesFor) return serviceNames
        val locales = (0 until systemLocales.size()).map { systemLocales[it] } + Locale.ROOT
        serviceNames = (locales.map { locale ->
            val configuration = Configuration(service.resources.configuration)
            configuration.setLocale(locale)
            service.createConfigurationContext(configuration)
                .getString(R.string.app_accessibilityService_name)
        } + service.getString(R.string.app_accessibilityService_name))
            .mapTo(mutableSetOf()) { it.lowercase() }
        serviceNamesFor = systemLocales
        return serviceNames
    }

    fun handleTamperAttempt(accessibilityEvent: AccessibilityEvent): Boolean {
        if (!CommitmentPasswordFeature.isActivated || CommitmentPasswordFeature.isSessionUnlocked()) {
            return false
        }

        assertUninstallBlockedIfPossible()
        val attemptType = detectTamperAttemptType(accessibilityEvent) ?: return false

        // Back closes the page or the dialog first, so Settings opened again from recents does
        // not show the switch; home then leaves Settings. Every attempt is sent away, also one
        // right after the last: Settings is back from recents faster than the warning cooldown.
        service.performGlobalAction(GLOBAL_ACTION_BACK)
        val kickedOut = service.performGlobalAction(GLOBAL_ACTION_HOME)

        val now = System.currentTimeMillis()
        if (now - lastWarningAt < WARNING_COOLDOWN_MS) return true
        lastWarningAt = now
        Timber.w("Tamper attempt blocked: $attemptType, kickedOut=$kickedOut")
        showTamperWarning(attemptType)
        return true
    }

    private fun detectTamperAttemptType(accessibilityEvent: AccessibilityEvent): CommitmentPasswordTamperType? {
        val eventPackageName = accessibilityEvent.packageName?.toString()?.lowercase() ?: return null
        val isInstaller = eventPackageName in packageInstallerPackages
        if (eventPackageName !in settingsPackages && !isInstaller) return null

        val className = accessibilityEvent.className?.toString()?.lowercase().orEmpty()
        // installing or updating DetoxDroid is no attempt on it; only the uninstall step is
        if (isInstaller && className.contains("install") && !className.contains("uninstall")) {
            return null
        }
        val snapshot = createWindowSnapshot(accessibilityEvent)

        if (isDetoxAccessibilityTamperFlow(className, snapshot)) {
            return CommitmentPasswordTamperType.Accessibility
        }

        if (!mentionsDetoxDroid(snapshot.text)) return null
        // without the admin the page is the one that grants it again, which is no attempt
        if (className.contains("deviceadmin")) {
            return if (DetoxDroidDeviceAdminReceiver.hasDeviceAdminPermission(service)) {
                CommitmentPasswordTamperType.DeviceAdmin
            } else null
        }

        val isUninstallFlow = isInstaller
                || className.contains("appinfo")
                || className.contains("installedappdetails")
                || className.contains("applicationsdetails")
        if (isUninstallFlow) return CommitmentPasswordTamperType.Uninstall
        if (snapshot.revokesFromDetoxDroid) return CommitmentPasswordTamperType.AppSettings

        return null
    }

    /**
     * Whether the window is DetoxDroid's own accessibility page or the dialog that stops the
     * service. The list of all services names it too, but switches nothing off by itself, and
     * other apps send their users there to switch their own service on.
     */
    private fun isDetoxAccessibilityTamperFlow(
        className: String,
        snapshot: WindowSnapshot
    ): Boolean {
        val hasDetoxAccessibilityServiceMarker =
            accessibilityServiceNames().any { snapshot.text.contains(it) }
                    || snapshot.text.contains("detoxdroidaccessibilityservice")
        if (!hasDetoxAccessibilityServiceMarker) return false

        // the dialog that confirms switching the service off is a plain dialog window that names it
        val isServiceToggleOrWarningSurface = className.contains("toggleaccessibilityservice")
                || className.contains("accessibilityservicewarning")
                || className.contains("accessibilitydetails")
                || className.contains("dialog")

        return isServiceToggleOrWarningSurface || snapshot.hasSwitchLikeControl
    }

    private fun mentionsDetoxDroid(text: String): Boolean {
        return text.contains(appPackageName) || text.contains(appName)
    }

    private fun createWindowSnapshot(accessibilityEvent: AccessibilityEvent): WindowSnapshot {
        val parts = mutableListOf<String>()
        parts += accessibilityEvent.text.map { it.toString() }

        var hasSwitchLikeControl = false
        var headerNamesDetoxDroid = false
        var hasCheckedSwitch = false
        val root = service.rootInActiveWindow
        if (root != null) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < MAX_WINDOW_SNAPSHOT_NODES) {
                val node = queue.removeFirst()
                visited++

                val text = node.text?.toString().orEmpty()
                if (text.isNotBlank()) parts += text

                val contentDescription = node.contentDescription?.toString().orEmpty()
                if (contentDescription.isNotBlank()) parts += contentDescription

                val viewId = node.viewIdResourceName?.lowercase().orEmpty()
                if (viewId.isNotBlank()) parts += viewId

                val nodeClass = node.className?.toString()?.lowercase().orEmpty()
                if (nodeClass.contains("switch")
                    || viewId.contains("switch")
                    || viewId.contains("toggle")
                ) {
                    hasSwitchLikeControl = true
                    if (node.isCheckable && node.isChecked) hasCheckedSwitch = true
                }
                if (viewId.endsWith(":id/entity_header_title") && text.lowercase() == appName) {
                    headerNamesDetoxDroid = true
                }

                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let(queue::add)
                }
                node.recycle()
            }
            // recycle the nodes still queued when the node cap was hit (recycle() is a no-op on
            // API 33+, but leaks real native memory on older devices)
            while (queue.isNotEmpty()) {
                kotlin.runCatching { queue.removeFirst().recycle() }
            }
        }

        return WindowSnapshot(
            text = parts.joinToString(" ").lowercase(),
            hasSwitchLikeControl = hasSwitchLikeControl,
            revokesFromDetoxDroid = headerNamesDetoxDroid && hasCheckedSwitch
        )
    }

    private fun assertUninstallBlockedIfPossible() {
        val now = System.currentTimeMillis()
        if (now - lastUninstallBlockAssertionAt < 60_000L) return
        lastUninstallBlockAssertionAt = now
        DetoxDroidDeviceAdminReceiver.setUninstallBlocked(service, true)
    }

    private fun showTamperWarning(attemptType: CommitmentPasswordTamperType) {
        if (Settings.canDrawOverlays(service) && OverlayService.start(
                service,
                CommitmentPasswordTamperWarningOverlayService.createStartIntent(service, attemptType)
            )
        ) return
        Toast.makeText(service, service.getString(attemptType.messageRes), Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val MAX_WINDOW_SNAPSHOT_NODES = 500
        private const val WARNING_COOLDOWN_MS = 1500L
    }
}
