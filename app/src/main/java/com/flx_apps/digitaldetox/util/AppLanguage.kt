package com.flx_apps.digitaldetox.util

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import timber.log.Timber

/**
 * Keeps the language chosen for DetoxDroid in the system settings (Android 13 and later) in force
 * in the whole process. The system hands it to every activity, but a process that hosts an
 * accessibility service gets the phone's own configuration. There, everything outside an activity
 * (the block and break screens, toasts, the notification, the widgets) and every
 * `Locale.getDefault()` would speak the phone's language instead.
 */
object AppLanguage {
    /**
     * Sets the app's resources and the default locale to the chosen language, or to the phone's
     * where none is chosen. Does nothing when they have it already.
     */
    @Suppress("DEPRECATION") // the replacement only covers a context of its own, not the process
    fun apply(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        runCatching {
            val manager = context.getSystemService(LocaleManager::class.java)
            val chosen = manager.applicationLocales
            val phone = manager.systemLocales
            // in the order the system uses itself: the chosen ones first, then the phone's
            val locales = (0 until chosen.size()).map { chosen[it] } +
                    (0 until phone.size()).map { phone[it] }
            if (locales.isEmpty()) return
            val resources = context.applicationContext.resources
            val configuration = Configuration(resources.configuration)
            configuration.setLocales(LocaleList(*locales.distinct().toTypedArray()))
            resources.updateConfiguration(configuration, resources.displayMetrics)
            // read back, the resources put the language they have strings for first
            LocaleList.setDefault(resources.configuration.locales)
        }.onFailure { Timber.w(it, "Could not apply the app's language") }
    }
}
