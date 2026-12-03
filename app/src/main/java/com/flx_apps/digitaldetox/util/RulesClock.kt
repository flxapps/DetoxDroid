package com.flx_apps.digitaldetox.util

import android.provider.Settings
import androidx.datastore.preferences.core.stringPreferencesKey
import com.flx_apps.digitaldetox.DetoxDroidApplication
import com.flx_apps.digitaldetox.data.DataStoreProperty
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The time the rules go by: when a schedule is open, when a budget window starts over, how long
 * a session ran.
 *
 * While the phone sets its time by itself, the time comes from the network and nobody can move
 * it, so it is taken as it is. With automatic time off, a date set forward would start every
 * budget over and a time set back would move the night out of the way, so the rules follow
 * [TrustedClock] instead, which no setting moves. The time zone works the same way: the phone's
 * own while it picks the zone by itself, otherwise the last one it picked, so another zone chosen
 * by hand moves nothing either. Someone who travels with automatic time zone off keeps the
 * schedules of the zone they left until they switch it on.
 */
object RulesClock {
    // the settings it reads, swapped out in tests
    internal var autoTime: () -> Boolean = { isOn(Settings.Global.AUTO_TIME) }
    internal var autoZone: () -> Boolean = { isOn(Settings.Global.AUTO_TIME_ZONE) }

    /** The zone the phone picked by itself the last time it did, or the first one seen. */
    private var lastAutomaticZone: String by DataStoreProperty(
        stringPreferencesKey("rulesClock_zone"), ""
    )

    /** The current time in epoch milliseconds. */
    fun nowMs(): Long = if (autoTime()) System.currentTimeMillis() else TrustedClock.now()

    /** The current local time in [zone]. */
    fun now(): LocalDateTime = localAt(nowMs())

    fun localAt(epochMs: Long): LocalDateTime =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMs), zone())

    fun epochMsOf(local: LocalDateTime): Long = local.atZone(zone()).toInstant().toEpochMilli()

    fun zone(): ZoneId {
        val system = ZoneId.systemDefault()
        val remembered = runCatching { lastAutomaticZone }.getOrDefault("")
        if (autoZone() || remembered.isEmpty()) {
            if (remembered != system.id) runCatching { lastAutomaticZone = system.id }
            return system
        }
        return runCatching { ZoneId.of(remembered) }.getOrDefault(system)
    }

    /** A missing setting, or no context to read it with (a plain unit test), counts as on. */
    private fun isOn(setting: String): Boolean = runCatching {
        Settings.Global.getInt(DetoxDroidApplication.appContext.contentResolver, setting, 1) != 0
    }.getOrDefault(true)
}
