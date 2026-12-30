package com.flx_apps.digitaldetox.system_integration

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.flx_apps.digitaldetox.util.AppLanguage
import com.flx_apps.digitaldetox.util.ForceStopUtil
import com.flx_apps.digitaldetox.util.NavigationUtil
import com.flx_apps.digitaldetox.websites.Websites
import timber.log.Timber

/**
 * Service that can display an overlay on top of other apps
 * @param content the content to display
 */
abstract class OverlayService(private val overlayContent: OverlayContent) : LifecycleService(),
    SavedStateRegistryOwner {
    companion object {
        /**
         * May be used to pass the package name of the app that is currently running in the
         * foreground to the overlay service via an intent.
         */
        const val EXTRA_RUNNING_APP_PACKAGE_NAME: String = "runningAppPackageName"

        /** The first is for the system's own apps, the second for any app from Android 12 on. */
        private val HIDES_OVERLAYS = listOf(
            "android.permission.HIDE_NON_SYSTEM_OVERLAY_WINDOWS",
            "android.permission.HIDE_OVERLAY_WINDOWS",
        )

        /**
         * Starts the overlay service [intent] names, and says whether the system let it. From
         * Android 12 on, a service cannot be started while the app counts as in the background,
         * which the accessibility service does whenever the screen is not fully on, and the
         * exception would take the whole service down with it.
         */
        fun start(context: Context, intent: Intent): Boolean = try {
            context.startService(intent) != null
        } catch (e: IllegalStateException) {
            Timber.w(e, "Could not start %s", intent.component?.shortClassName)
            false
        }
    }

    private lateinit var savedStateRegistryController: SavedStateRegistryController
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry
    private lateinit var contentView: View

    /** The window manager the overlay was added through, see [overlayHost]. */
    private lateinit var windowManager: WindowManager

    /** Guards against a second dismiss (e.g. double tap) removing an already-removed view. */
    private var dismissed = false

    /** Whether the overlay made it onto the screen at all. */
    private var attached = false

    /** Whether the overlay has had a first frame, from when on it counts as missing if it is. */
    private var drawn = false

    /** Set while the overlay is on the layer that covers the lock screen, see [overlayHost]. */
    private var lockScreenReceiver: BroadcastReceiver? = null
    private var stopListeningForCalls: (() -> Unit)? = null

    /** Whether the overlay is on the screen and not on its way out. */
    val isUp: Boolean get() = !dismissed

    /**
     * Whether the app under the overlay keeps it off the screen: the app may do that, its own
     * window is there, and the overlay over it is not, although it is ready. Null when that cannot
     * be told yet, and while the phone is locked, where the overlay is meant to be out of sight.
     */
    protected fun isHiddenByApp(): Boolean? {
        if (runningAppPackageName.isEmpty()) return null
        if (!mayHideOverlays(runningAppPackageName)) return false
        if (!drawn || getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) {
            return null
        }
        val node = contentView.createAccessibilityNodeInfo() ?: return null
        return DetoxDroidAccessibilityService.instance
            ?.isKeptOffScreen(node.windowId, runningAppPackageName)
    }

    /** The system lets an app hide the windows of others only with one of two permissions. */
    private fun mayHideOverlays(app: String): Boolean = HIDES_OVERLAYS.any {
        packageManager.checkPermission(it, app) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * The package name of the app that was in the foreground when the overlay was requested, or
     * the website entry a feature was told about instead (empty if the launching intent did not
     * carry [EXTRA_RUNNING_APP_PACKAGE_NAME]). Compose state, because the content is set up before
     * the intent arrives.
     */
    var runningAppPackageName: String by mutableStateOf("")
        private set

    /** Whether the overlay is up over a website rather than an app, see [leave]. */
    val isOverWebsite: Boolean get() = Websites.isWebsite(runningAppPackageName)

    override fun onCreate() {
        super.onCreate()
        // the language may have been changed since the process started
        AppLanguage.apply(this)

        // initialize SavedStateRegistry
        savedStateRegistryController = SavedStateRegistryController.create(this)
        savedStateRegistryController.performAttach()
        savedStateRegistryController.performRestore(null)

        // configuration of ComposeView
        contentView = ComposeView(this).apply {
            alpha = 0f
            setViewTreeSavedStateRegistryOwner(this@OverlayService)
            setViewTreeLifecycleOwner(this@OverlayService)
            setContent {
                Box(
                    modifier = Modifier.fillMaxSize()
                ) {
                    overlayContent.content()
                }
            }
            animate().alpha(1f).duration = 250
        }

        // add ComposeView to window; the layout flags make the overlay truly edge-to-edge, so it
        // also covers the status/navigation bar areas instead of stopping above them
        val (host, windowType) = overlayHost()
        windowManager = host.getSystemService(WINDOW_SERVICE) as WindowManager
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            windowType,
            WindowManager.LayoutParams.FLAG_FULLSCREEN or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        params.gravity = Gravity.RIGHT or Gravity.TOP
        // addView throws (BadTokenException) if the overlay permission was revoked after the
        // feature was activated — degrade to not showing the overlay instead of crashing
        kotlin.runCatching { windowManager.addView(contentView, params) }.onSuccess {
            attached = true
            contentView.doOnPreDraw { drawn = true }
            if (windowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
                stayOffLockScreen()
                giveWayToCalls()
            }
        }.onFailure {
            Timber.e(it, "Could not attach overlay window")
            dismissed = true
            stopSelf()
        }
    }

    /**
     * Where the overlay is drawn: over other apps where that is allowed, the usual layer, under
     * the status and navigation bars. Taking that permission away must not take the overlay with
     * it, so without it the overlay goes on the accessibility service's own layer, which needs
     * nothing granted for as long as DetoxDroid runs. That layer sits above the system bars; the
     * overlay's own button is the way out there, and see [stayOffLockScreen].
     */
    private fun overlayHost(): Pair<Context, Int> {
        if (!Settings.canDrawOverlays(this)) {
            DetoxDroidAccessibilityService.instance?.let {
                return it to WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            }
        }
        return this to WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    }

    /**
     * Takes the overlay off the screen while the phone is locked and puts it back afterwards. The
     * accessibility service's layer lies above the lock screen, and an overlay there would stand
     * over the PIN and the emergency call.
     */
    private fun stayOffLockScreen() {
        fun update(screenOff: Boolean) {
            if (contentView.visibility == View.GONE) return
            val locked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
            contentView.visibility = if (screenOff || locked) View.INVISIBLE else View.VISIBLE
        }
        lockScreenReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) =
                update(screenOff = intent?.action == Intent.ACTION_SCREEN_OFF)
        }.also {
            registerReceiver(it, IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            })
        }
        update(screenOff = false)
    }

    /**
     * Leaves when the phone starts ringing. On the accessibility service's layer the overlay would
     * lie over the call's notification and its buttons.
     */
    private fun giveWayToCalls() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val listener = AudioManager.OnModeChangedListener { mode ->
            if (mode == AudioManager.MODE_RINGTONE && isUp) leave()
        }
        val audioManager = getSystemService(AudioManager::class.java) ?: return
        audioManager.addOnModeChangedListener(mainExecutor, listener)
        stopListeningForCalls = { audioManager.removeOnModeChangedListener(listener) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // the system restarts a killed service without an intent, and an overlay brought back that
        // way would stand over whatever is in front with nothing left that knows it is there
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        // get the package name of the app that is currently running in the foreground
        runningAppPackageName = intent.getStringExtra(EXTRA_RUNNING_APP_PACKAGE_NAME) ?: ""
        // asked for again while fading out: the request would die with this instance, so the
        // overlay stays instead
        if (dismissed && attached && contentView.visibility != View.GONE) {
            dismissed = false
            contentView.animate().cancel()
            contentView.animate().alpha(1f).setDuration(250L).start()
        }
        return START_NOT_STICKY
    }

    /** Closes the overlay, stops the service and goes to the home screen. */
    fun closeOverlay() {
        startActivity(NavigationUtil.homeScreenIntent())
        dismissOverlay()
    }

    /**
     * Closes the overlay and takes the user out of what it was shown over: home from an app (and
     * with [forceStop], the app out of the recent apps as well, where that is possible), back in the
     * browser from a website, see [DetoxDroidAccessibilityService.leaveWebsite].
     *
     * Opening the app again right away counts as opening it. The home screen only counts as in
     * front once it has held still for a moment, and an app that comes back before that would
     * otherwise look as if it had never left, with the overlay gone.
     */
    fun leave(forceStop: Boolean = false) {
        if (isOverWebsite) {
            dismissOverlay()
            DetoxDroidAccessibilityService.instance?.leaveWebsite()
            return
        }
        DetoxDroidAccessibilityService.instance?.forgetForegroundPackage()
        onLeavingApp()
        closeOverlay()
        if (forceStop) ForceStopUtil.tryForceStop(this, runningAppPackageName)
    }

    /** Called on the way home from the app under the overlay, see [leave]. */
    protected open fun onLeavingApp() {}

    /**
     * [leave] for an overlay that the app under it keeps off the screen. It would come into sight
     * over the home screen just to fade out there, so it goes unseen.
     */
    protected fun leaveUnseen() {
        contentView.visibility = View.INVISIBLE
        leave()
    }

    /**
     * Dismisses the overlay and stops the service without redirecting to the home screen.
     */
    fun dismissOverlay() {
        if (dismissed) return
        dismissed = true
        // remove overlay after animation and stop service
        contentView.animate().alpha(0f).setDuration(250L).withEndAction {
            contentView.visibility = View.GONE
            kotlin.runCatching { windowManager.removeView(contentView) }
            stopSelf()
        }.start()
    }

    /**
     * If the service is stopped externally (system pressure, stopService) without going through
     * [dismissOverlay], the window would outlive the service — remove it here so it cannot leak.
     */
    override fun onDestroy() {
        lockScreenReceiver?.let { unregisterReceiver(it) }
        stopListeningForCalls?.invoke()
        if (attached && contentView.visibility != View.GONE) {
            kotlin.runCatching { windowManager.removeView(contentView) }
        }
        dismissed = true
        onOverlayGone(wasShown = attached)
        super.onDestroy()
    }

    /**
     * Called once the overlay has left the screen, whichever way it went: closed by the user,
     * stopped by a feature, or never attached ([wasShown] false). A start request that reaches the
     * service while it is on its way out is lost with it, so whoever relies on the overlay being up
     * hears it here.
     */
    protected open fun onOverlayGone(wasShown: Boolean) {}
}

/**
 * Wraps the content an overlay shows, so the composable lambda reaches the service as an object of
 * its own. A composable lambda passed straight to the service's constructor can fail at runtime
 * with "ComposableLambdaImpl cannot be cast to kotlin.jvm.functions.Function0".
 */
class OverlayContent(val content: @Composable () -> Unit)
