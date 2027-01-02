package com.flx_apps.digitaldetox.system_integration

/**
 * A window event reduced to the things that decide which app is in front.
 *
 * [isAppWindow] is false for a window the system lists as anything but an app's (a volume panel,
 * an overlay, a keyboard), true when it is an app's or its kind could not be read.
 */
data class WindowSignal(
    val packageName: String,
    val className: String,
    val isFullScreen: Boolean,
    val isAppWindow: Boolean = true,
)

/**
 * What a [WindowSignal] means for the app in front.
 */
sealed interface ForegroundDecision {
    /**
     * The window does not change which app is in front. Whatever was published stands, and a
     * switch that was still settling keeps settling.
     */
    data object Unchanged : ForegroundDecision

    /**
     * The window that was still settling turned out not to be a switch after all, because the app
     * that was in front before is in front again. Drop the settle callback.
     */
    data object Cancelled : ForegroundDecision

    /**
     * [packageName] is in front and the features can be told about it now.
     */
    data class Changed(val packageName: String, val isFullScreen: Boolean) : ForegroundDecision

    /**
     * [packageName] may be in front. Call [ForegroundAppMonitor.settle] after [delayMs] and act on
     * what it returns. Any signal arriving in the meantime replaces or cancels this one.
     */
    data class Settling(val packageName: String, val delayMs: Long) : ForegroundDecision
}

/**
 * Decides which app is in front from the stream of window events the accessibility service sees,
 * so that every feature reads one answer instead of interpreting raw events for itself.
 *
 * Two kinds of window never mean "the user switched apps". Transient surfaces are dropped outright
 * ([isTransient]). The rest is a timing problem: opening a share sheet, swiping between apps or
 * pulling up recents makes two packages alternate for a few hundred milliseconds, and a feature
 * that acts on each one in turn (the screen filter above all) makes the screen flicker for as long
 * as it lasts. So a switch that follows hard on the heels of the previous one has to hold still for
 * [settleWindowMs] before it counts, and coming straight back to the app that was already in front
 * cancels it. A switch that arrives out of a quiet period is taken at face value and published
 * immediately, which is the case every deliberate app switch falls into.
 */
class ForegroundAppMonitor(
    private val ownPackageName: String,
    private val settleWindowMs: Long = DEFAULT_SETTLE_WINDOW_MS,
) {
    companion object {
        /**
         * How much quiet a window event needs around it to be taken at face value. Long enough to
         * cover the back-and-forth of an app switch animation, short enough that the screen filter
         * still lands before the user has read anything.
         */
        const val DEFAULT_SETTLE_WINDOW_MS = 300L

        /**
         * How long the focus may give the front back to a launcher an app has taken it from. After
         * that a launcher with the focus is the recent apps.
         */
        private const val REPLACED_LAUNCHER_MS = 2000L

        /**
         * Class-name prefixes of transient system surfaces (keyboard, volume dialog, the share
         * sheet) whose window events must not be treated as "an app was opened".
         *
         * The share sheet is the reason the list carries three spellings of one thing: it was an
         * internal activity until Android 13 unbundled it into its own package, and OEMs ship both.
         */
        private val IGNORED_CLASS_PREFIXES = listOf(
            "android.inputmethodservice.SoftInputWindow",
            "com.android.systemui.volume",
            "com.android.internal.app.ChooserActivity",
            "com.android.internal.app.ResolverActivity",
            "com.android.intentresolver."
        )

        /** The packages the share sheet and the "open with" dialog come from. */
        private val CHOOSER_PACKAGES = setOf(
            "android", "com.android.intentresolver", "com.google.android.intentresolver"
        )
    }

    /**
     * Packages whose windows never mean "an app was opened". The system UI package covers the
     * notification shade, the quick settings panel and the keyguard: each of them opens on top of
     * the app the user is in and leaves it in front, but on the skins where the shade reports
     * itself as a full-screen window it would otherwise become the foreground app and the screen
     * filter would follow it there and stay, because collapsing the shade does not have to emit a
     * window event for the app underneath. MIUI draws its volume panel and control center from a
     * plugin package of its own.
     *
     * More can be added through [ignorePackages].
     */
    private val ignoredPackages = mutableSetOf("com.android.systemui", "miui.systemui.plugin")

    /**
     * Packages that host an enabled keyboard. The keyboard opening over an app is no switch, but
     * the package can be an app of its own as well: voice typing is served by the Google app on
     * many phones, and an app that ships a keyboard is still an app. So only their windows that
     * do not fill the screen are dropped; the keyboard's own window class is dropped anyway.
     */
    private val keyboardPackages = mutableSetOf<String>()

    /**
     * Packages that always have to wait out the settle window, however quiet it was before them,
     * and that do not count as movement for anything that follows them. The home launcher is the
     * one that matters: with gesture navigation it shows for a moment on the way from one app to
     * the next, so taking it at face value would turn every such switch into two — while an app
     * opened from the home screen still has to reach the features without waiting, because that is
     * how most apps are opened.
     */
    private val alwaysSettlingPackages = mutableSetOf<String>()

    /**
     * The package that is in front as far as the features are concerned ("" before the first one).
     */
    var currentPackage: String = ""
        private set

    private var currentIsFullScreen = false

    /** Whether the app in front was published by a window that does not cover the screen. */
    val isCurrentPartial: Boolean get() = currentPackage.isNotEmpty() && !currentIsFullScreen

    private var pending: WindowSignal? = null

    /**
     * The launcher that a window of an app has just taken the place of, settled or not. That was
     * either the way into the app or the last window event of an app already left, and only the
     * focus tells: see [mayPublishFocused] and [onAppStillFocused].
     */
    private var replacedLauncher: String? = null
    private var launcherReplacedAtMs = 0L

    /**
     * When the last window that says something about the foreground arrived. The settle window is
     * measured from here rather than from the last publication, because an alternation that keeps
     * going is a screen that has not come to rest: measuring from the publication would let the
     * window expire in the middle of one and publish a frame of it.
     */
    private var lastSignalAtMs = Long.MIN_VALUE / 2

    /**
     * Whether a launcher or the recent apps showed since an app last filled the screen or held the
     * focus. A window that comes up after that need not lie over the same app.
     */
    var hasPassedLauncher = false
        private set

    /** A launcher holds the focus: the home screen, or the recent apps while the user chooses. */
    fun onFocused(packageName: String) {
        if (packageName in alwaysSettlingPackages) hasPassedLauncher = true
    }

    /** @see ignoredPackages */
    fun ignorePackages(packageNames: Collection<String>) {
        ignoredPackages += packageNames
    }

    /** @see keyboardPackages */
    fun ignoreKeyboardsOf(packageNames: Collection<String>) {
        keyboardPackages += packageNames
    }

    /** @see alwaysSettlingPackages */
    fun settleForPackages(packageNames: Collection<String>) {
        alwaysSettlingPackages += packageNames
    }

    /**
     * Drops what is known about the foreground, so the next window event counts as a switch even
     * if it names the same app. Used when the screen turns off: features tear their effects down
     * for the lock screen and need a chance to put them back on the way in.
     */
    fun forget() {
        currentPackage = ""
        currentIsFullScreen = false
        lastSignalAtMs = Long.MIN_VALUE / 2
        pending = null
        replacedLauncher = null
        hasPassedLauncher = false
    }

    /** The app in front holds the focus, so it was not left. */
    fun onAppStillFocused() {
        replacedLauncher = null
        hasPassedLauncher = false
    }

    private fun onLauncherReplaced(launcher: String, nowMs: Long) {
        replacedLauncher = launcher
        launcherReplacedAtMs = nowMs
    }

    /**
     * Feeds a window event in. [nowMs] is a monotonic clock reading; the caller passes the same
     * clock to [settle].
     */
    fun onWindow(signal: WindowSignal, nowMs: Long): ForegroundDecision {
        val alwaysSettles = signal.packageName in alwaysSettlingPackages
        if (alwaysSettles || isRecentsWindow(signal.className)) hasPassedLauncher = true
        if (isTransient(signal)) return ForegroundDecision.Unchanged
        val quietForMs = nowMs - lastSignalAtMs
        if (!alwaysSettles) lastSignalAtMs = nowMs
        if (signal.packageName == currentPackage && !isFullScreenUpgrade(signal)) {
            val hadPending = pending != null
            pending?.packageName?.takeIf { it in alwaysSettlingPackages }
                ?.let { onLauncherReplaced(it, nowMs) }
            pending = null
            return if (hadPending) ForegroundDecision.Cancelled else ForegroundDecision.Unchanged
        }
        pending = signal
        val delayMs = when {
            alwaysSettles -> settleWindowMs
            currentPackage.isEmpty() -> 0L
            else -> (settleWindowMs - quietForMs).coerceAtLeast(0L)
        }
        if (delayMs == 0L) return publishWindow(signal, nowMs)
        return ForegroundDecision.Settling(signal.packageName, delayMs)
    }

    /**
     * Publishes the switch that has been settling, if it is still standing. Returns null when
     * something already cancelled or replaced it, or when it is a launcher while the app in front
     * holds the focus ([focusedApp], null when that is not known): the launcher can send a last
     * window event after the user went from the recent apps back into the app.
     */
    fun settle(nowMs: Long, focusedApp: String? = null): ForegroundDecision.Changed? {
        val signal = pending ?: return null
        if (signal.packageName in alwaysSettlingPackages && focusedApp == currentPackage) {
            pending = null
            onLauncherReplaced(signal.packageName, nowMs)
            return null
        }
        return publishWindow(signal, nowMs)
    }

    /** Whether the switch that is settling is one to a launcher, see [settle]. */
    val isLauncherSettling: Boolean get() = pending?.packageName in alwaysSettlingPackages

    /**
     * Publishes [packageName] without waiting for anything, for the cases where the foreground was
     * read directly rather than announced by an event (the screen coming back on, the window list).
     * What was read beats a switch that is still settling: when it is the app already in front, the
     * switch is dropped.
     */
    fun publishNow(packageName: String, isFullScreen: Boolean, nowMs: Long): ForegroundDecision {
        val signal = readSignal(packageName, isFullScreen)
        if (isTransient(signal)) return ForegroundDecision.Unchanged
        if (signal.packageName == currentPackage && !isFullScreenUpgrade(signal)) {
            pending = null
            return ForegroundDecision.Unchanged
        }
        return publish(signal, nowMs)
    }

    /**
     * Whether [packageName], found holding the focus without a window event, may be put in front
     * by [publishNow]. Not what is dropped anyway, and not a launcher: the recent apps live in its
     * package and hold the focus while the user is choosing, which is no switch, and the way home
     * comes with a window event of its own, unless an app's last one has just taken its
     * place ([replacedLauncher]), or the app in front has shrunk to a small window
     * ([smallWindowApp]) and so is not in front either way. Not the share sheet's packages either,
     * which the window events drop by class name, a name the list of windows does not give.
     */
    fun mayPublishFocused(
        packageName: String, nowMs: Long, smallWindowApp: String? = null
    ): Boolean =
        !isTransient(readSignal(packageName, isFullScreen = true)) &&
                (packageName !in alwaysSettlingPackages || smallWindowApp == currentPackage ||
                        packageName == replacedLauncher &&
                        nowMs - launcherReplacedAtMs <= REPLACED_LAUNCHER_MS) &&
                packageName !in CHOOSER_PACKAGES

    /**
     * The signal for a package that was read directly. No class name comes with it. DetoxDroid's
     * own package is only read off an app's window, which its overlays are not, so it stands for
     * one of its activities, see [isOwnOverlayWindow].
     */
    private fun readSignal(packageName: String, isFullScreen: Boolean) = WindowSignal(
        packageName, if (packageName == ownPackageName) "$ownPackageName." else "", isFullScreen
    )

    /** [publish] for a switch only a window event speaks for, which can be a late one. */
    private fun publishWindow(signal: WindowSignal, nowMs: Long): ForegroundDecision.Changed {
        val before = currentPackage
        return publish(signal, nowMs).also {
            if (before in alwaysSettlingPackages && signal.packageName !in alwaysSettlingPackages) {
                onLauncherReplaced(before, nowMs)
            }
        }
    }

    private fun publish(signal: WindowSignal, nowMs: Long): ForegroundDecision.Changed {
        pending = null
        replacedLauncher = null
        currentPackage = signal.packageName
        currentIsFullScreen = signal.isFullScreen
        if (signal.isFullScreen && signal.packageName !in alwaysSettlingPackages) {
            hasPassedLauncher = false
        }
        lastSignalAtMs = nowMs
        return ForegroundDecision.Changed(signal.packageName, signal.isFullScreen)
    }

    /**
     * A window that does not cover the screen (a dialog, a partial overlay) does not change which
     * app the user is in, and a feature that skips such a window must not lose the app over it: the
     * app's own full-screen window afterwards names the same package and would otherwise be
     * deduplicated away, so the feature would never hear about that app at all.
     */
    private fun isFullScreenUpgrade(signal: WindowSignal) =
        signal.isFullScreen && !currentIsFullScreen

    private fun isTransient(signal: WindowSignal): Boolean =
        signal.packageName.isEmpty() ||
                !signal.isAppWindow ||
                signal.packageName in ignoredPackages ||
                signal.packageName in keyboardPackages && !signal.isFullScreen ||
                IGNORED_CLASS_PREFIXES.any { signal.className.startsWith(it) } ||
                isRecentsWindow(signal.className) ||
                isOwnOverlayWindow(signal)

    /**
     * Whether a window is the recents/overview screen. Recents carries a different class name on
     * every skin, and on several of them it lives inside the launcher's own package, so a list of
     * exact class names only ever covers the devices somebody has reported from: matching the name
     * covers the rest. An app that ships a screen of its own by that name is already the foreground
     * package by the time it opens one, so its window is deduplicated before it reaches here.
     */
    private fun isRecentsWindow(className: String) =
        className.contains("recents", ignoreCase = true) ||
                className.contains("overview", ignoreCase = true)

    /**
     * Whether the window is one DetoxDroid put on the screen itself rather than a screen the user
     * navigated to: the grayscale screen filter, the doomscroll break, the block screen. They are
     * reported under DetoxDroid's own package, and counting one as an app switch is a loop. Showing
     * the filter looks like leaving the app the filter was meant for, so the filter comes back off,
     * which makes that app current again, which puts the filter back.
     *
     * DetoxDroid's activities are told apart by their class name living inside the package. An
     * overlay reports the class of whatever view it attached, which does not.
     */
    private fun isOwnOverlayWindow(signal: WindowSignal) =
        signal.packageName == ownPackageName && !signal.className.startsWith("$ownPackageName.")
}
