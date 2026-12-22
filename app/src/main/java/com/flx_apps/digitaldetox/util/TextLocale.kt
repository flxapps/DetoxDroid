package com.flx_apps.digitaldetox.util

import android.content.Context
import com.flx_apps.digitaldetox.R
import java.util.Locale

/**
 * The locale for text that is set inside one of the app's strings: a list of names, a day of the
 * week. The strings exist in fewer languages than phones speak, so a Spanish phone reads them in
 * English, and a list joined in the phone's own language would put "Instagram y YouTube" into an
 * English sentence. When the strings are in the phone's language this is the phone's locale.
 * Otherwise it is the strings' language with the phone's region, which still decides on which day
 * the week starts.
 */
fun Context.textLocale(): Locale {
    val phone = resources.configuration.locales[0]
    val language = getString(R.string.app_stringsLanguage)
    if (phone.language == language) return phone
    return runCatching {
        Locale.Builder().setLanguage(language).setRegion(phone.country).build()
    }.getOrElse { Locale.forLanguageTag(language) }
}
