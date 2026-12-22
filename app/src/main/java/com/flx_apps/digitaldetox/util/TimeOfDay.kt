package com.flx_apps.digitaldetox.util

import android.content.Context
import android.text.format.DateFormat
import com.flx_apps.digitaldetox.DetoxDroidApplication
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAccessor
import java.util.Locale

/**
 * Times of day as the phone shows them. The language alone does not say whether that is "18:30" or
 * "6:30 PM": an English phone can be set to the 24-hour clock, and the time pickers follow that
 * setting, so every time written out has to as well.
 */
object TimeOfDay {
    /** Whether the phone is set to the 24-hour clock. */
    fun is24Hour(context: Context = DetoxDroidApplication.appContext): Boolean =
        DateFormat.is24HourFormat(context)

    /** "18:30" or "6:30 PM", in the user's language. */
    fun formatter(
        context: Context = DetoxDroidApplication.appContext, locale: Locale = Locale.getDefault()
    ): DateTimeFormatter = DateTimeFormatter.ofPattern(
        DateFormat.getBestDateTimePattern(locale, if (is24Hour(context)) "Hm" else "hm"), locale
    )

    /** [time] as a time of day, see [formatter]. */
    fun format(time: TemporalAccessor, context: Context = DetoxDroidApplication.appContext): String =
        formatter(context).format(time)
}
