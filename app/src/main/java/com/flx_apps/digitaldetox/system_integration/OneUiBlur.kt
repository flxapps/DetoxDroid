package com.flx_apps.digitaldetox.system_integration

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import timber.log.Timber

/**
 * Samsung's own blur behind a view, for the phones where One UI reports Android's cross-window
 * blur as switched off. One UI does that on its flagships too, while its quick panel, its menus
 * and its dialogs keep blurring through `View.semSetBlurInfo()`. In window mode that call gives
 * the view a background that blurs whatever lies behind its window, which is what
 * `Window.setBackgroundBlurRadius()` would have done.
 *
 * None of it is in the SDK. Every class and method is looked up once by reflection, under its
 * public name first and its `hidden_` one after, which is what older One UI versions expose. A
 * missing piece or a call that throws switches it off for the rest of the process, and the
 * screen filter falls back to the wash.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
object OneUiBlur {
    /** `SemBlurInfo.BLUR_MODE_WINDOW`: blur what is behind the window, inside the view's bounds. */
    private const val BLUR_MODE_WINDOW = 0

    /**
     * The floating feature One UI's `View` checks before it honours window mode. Without it the
     * call is dropped with nothing but a log line, so asking first is the only way to know.
     */
    private const val WINDOW_BLUR_FEATURE =
        "SEC_FLOATING_FEATURE_GRAPHICS_SUPPORT_3D_SURFACE_TRANSITION_FLAG"

    /** One UI's "Reduce transparency and blur", which its own blurs give way to as well. */
    private const val REDUCE_TRANSPARENCY = "accessibility_reduce_transparency"

    private class Api(
        val newBuilder: Constructor<*>,
        val setRadius: Method,
        val build: Method,
        val setBlurInfo: Method,
    )

    @Volatile
    private var broken = false

    private val api: Api? by lazy {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@lazy null
        runCatching {
            val info = Class.forName("android.view.SemBlurInfo")
            val builder = Class.forName("android.view.SemBlurInfo\$Builder")
            Api(
                newBuilder = builder.getConstructor(Int::class.javaPrimitiveType),
                setRadius = builder.method("setRadius", Int::class.javaPrimitiveType!!),
                build = builder.method("build"),
                setBlurInfo = View::class.java.method("semSetBlurInfo", info),
            )
        }.onFailure { Timber.d("No One UI blur: %s", it.toString()) }.getOrNull()
    }

    private val modelSupportsWindowBlur: Boolean by lazy {
        if (api == null) return@lazy false
        val supported = readFloatingFeature(WINDOW_BLUR_FEATURE)
        Timber.i("One UI window blur on this model: %s", supported)
        supported
    }

    /** Whether this model has the blur at all, whatever its settings say at the moment. */
    val isSupported: Boolean
        get() = !broken && modelSupportsWindowBlur

    /**
     * Whether a blur set through [apply] would show up right now: One UI with the blur on this
     * model, "Reduce transparency and blur" off, and no power saving, which switches Android's
     * own blur off as well.
     */
    fun isUsable(context: Context): Boolean {
        if (!isSupported) return false
        val reduceTransparency = runCatching {
            Settings.System.getInt(context.contentResolver, REDUCE_TRANSPARENCY, 0) != 0
        }.getOrDefault(false)
        val powerSave = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
            ?.isPowerSaveMode == true
        return !reduceTransparency && !powerSave
    }

    /**
     * Blurs what is behind [view]'s window by [radiusPx], inside the view's bounds. Replaces the
     * view's background, and needs the view attached to take effect.
     */
    fun apply(view: View, radiusPx: Int) {
        val api = api?.takeUnless { broken } ?: return
        runCatching {
            val builder = api.newBuilder.newInstance(BLUR_MODE_WINDOW)
            api.setRadius.invoke(builder, radiusPx)
            api.setBlurInfo.invoke(view, api.build.invoke(builder))
        }.onFailure {
            broken = true
            Timber.e(it, "One UI blur failed, using the wash from now on")
        }
    }

    /** The public method, or the `hidden_` one older One UI versions keep it under. */
    private fun Class<*>.method(name: String, vararg parameterTypes: Class<*>): Method =
        runCatching { getMethod(name, *parameterTypes) }.getOrElse {
            getDeclaredMethod("hidden_$name", *parameterTypes).apply { isAccessible = true }
        }

    /**
     * A boolean from One UI's floating features (`/system/etc/floating_feature.xml`), from the
     * framework's reader first and from the one One UI's own app libraries use after it.
     */
    private fun readFloatingFeature(name: String): Boolean {
        runCatching {
            val features = Class.forName("com.samsung.android.feature.SemFloatingFeature")
            val instance = features.getMethod("getInstance").invoke(null)
            return features.getMethod("getBoolean", String::class.java)
                .invoke(instance, name) as Boolean
        }
        runCatching {
            val features = Class.forName("com.samsung.sesl.feature.SemFloatingFeature")
            val value = features.getDeclaredMethod(
                "hidden_getString", String::class.java, String::class.java
            ).apply { isAccessible = true }.invoke(null, name, "FALSE")
            return value == "TRUE"
        }
        return false
    }
}
