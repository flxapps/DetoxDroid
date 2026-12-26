package com.flx_apps.digitaldetox.util

import android.content.Context
import android.text.format.DateFormat
import java.time.LocalTime
import java.util.Date
import java.util.TimeZone

/**
 * This time of day as the phone shows times, e.g. "21:30" or "9:30 PM": by its 24-hour switch,
 * which can differ from what is usual in the language.
 */
fun LocalTime.clockText(context: Context): String =
    DateFormat.getTimeFormat(context)
        // the date is only a carrier for the time, so no time zone may shift it
        .apply { timeZone = TimeZone.getTimeZone("UTC") }
        .format(Date(toSecondOfDay() * 1000L))
