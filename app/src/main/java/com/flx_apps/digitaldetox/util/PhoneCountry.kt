package com.flx_apps.digitaldetox.util

import android.content.Context
import android.content.res.Resources
import android.telephony.TelephonyManager
import java.util.Locale

/**
 * The two-letter country the phone is in, for what goes by country rather than by language: the
 * region of the language DetoxDroid is shown in, where it has one. A language picked for the app
 * alone often has none ("de" rather than "de-DE"); then the country of the SIM stands in, of the
 * network, or the region of the phone's own language. Read when it is needed, never stored.
 */
fun Context.phoneCountry(): String? {
    Locale.getDefault().country.takeIf { it.isNotEmpty() }?.let { return it }
    val telephony = getSystemService(TelephonyManager::class.java)
    return listOfNotNull(
        runCatching { telephony?.simCountryIso }.getOrNull(),
        runCatching { telephony?.networkCountryIso }.getOrNull(),
        Resources.getSystem().configuration.locales[0].country,
    ).firstOrNull { it.length == 2 }?.uppercase(Locale.ROOT)
}

/** The countries that measure a distance in feet and miles. */
private val ImperialCountries = setOf("US", "LR", "MM")

/** Whether a distance is written in feet and miles where the phone is, see [phoneCountry]. */
fun Context.usesImperialDistances(): Boolean = phoneCountry() in ImperialCountries
