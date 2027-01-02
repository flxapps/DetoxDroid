package com.flx_apps.digitaldetox.util

import android.provider.Settings
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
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

    /** The last time the network's clock was seen, and the boot it was seen in, see [sync]. */
    private var lastKnownMs: Long by DataStoreProperty(longPreferencesKey("rulesClock_lastKnown"), 0L)
    private var lastKnownBoot: Int by DataStoreProperty(
        intPreferencesKey("rulesClock_lastKnownBoot"), -1
    )

    /**
     * The current time in epoch milliseconds. A phone that lost its clock while it was off starts
     * with a date in the past until the network sets it, and going by that would hand out a fresh
     * budget. Until then the time carries on from the last one known.
     */
    fun nowMs(): Long {
        if (!autoTime()) return TrustedClock.now()
        val wall = TrustedClock.wallMs()
        return if (hasLostTime(wall)) lastKnownMs + TrustedClock.elapsedMs() else wall
    }

    /**
     * Notes the network's time, so a phone that comes back from a reboot with an older one is
     * found out. Runs along with [TrustedClock.sync].
     */
    fun sync() {
        val wall = TrustedClock.wallMs()
        if (!autoTime() || hasLostTime(wall)) return
        lastKnownMs = wall
        lastKnownBoot = TrustedClock.bootCount()
    }

    /**
     * Within one boot an earlier time is a correction. After a day without one the phone's own
     * time counts again, in case it was the noted one that was wrong.
     */
    private fun hasLostTime(wall: Long): Boolean = wall < lastKnownMs &&
            TrustedClock.elapsedMs() < LOST_TIME_MAX_MS && TrustedClock.bootCount() != lastKnownBoot

    private const val LOST_TIME_MAX_MS = 24 * 60 * 60_000L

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
