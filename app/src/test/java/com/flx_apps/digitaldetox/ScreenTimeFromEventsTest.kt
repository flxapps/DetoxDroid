package com.flx_apps.digitaldetox

import android.app.Application
import android.app.usage.UsageEvents.Event
import android.app.usage.UsageStatsManager
import android.content.Context
import com.flx_apps.digitaldetox.system_integration.UsageStatsProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowUsageStatsManager

/**
 * Screen time is added up from the event log, and the log does not always say when an app left
 * the screen: some phones report no pause for the app in front when they lock, and an app's
 * previous activity can report its pause after the next one has come up.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScreenTimeFromEventsTest {

    private val dayStart = 1_800_000_000_000L
    private fun at(h: Int, m: Int, s: Int = 0, ms: Int = 0) =
        dayStart + ((h * 60L + m) * 60L + s) * 1000L + ms

    private val minute = 60_000L

    @Test
    fun `the locked phone counts for no app, and a late pause leaves the next activity counting`() {
        val context = RuntimeEnvironment.getApplication()
        DetoxDroidApplication.appContext = context
        val usm = shadowOf(context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager)
        fun add(time: Long, type: Int, pkg: String = "android", cls: String? = null) =
            usm.addEvent(
                ShadowUsageStatsManager.EventBuilder.buildEvent().setTimeStamp(time)
                    .setEventType(type).setPackage(pkg).setClass(cls).build()
            )

        val chat = "com.whatsapp"
        val books = "com.kobobooks.android"
        val home = "bitpit.launcher"

        add(at(8, 0), Event.KEYGUARD_HIDDEN)
        add(at(8, 0, 1), Event.ACTIVITY_RESUMED, chat, "Main")
        // locked with no pause from the app in front, and unlocked straight back into it
        add(at(8, 5, 1), Event.SCREEN_NON_INTERACTIVE)
        add(at(8, 5, 2), Event.KEYGUARD_SHOWN)
        add(at(18, 0), Event.SCREEN_INTERACTIVE)
        add(at(18, 0, 5), Event.KEYGUARD_HIDDEN)
        add(at(18, 2), Event.ACTIVITY_RESUMED, home, "Home")
        add(at(18, 2, 0, 100), Event.ACTIVITY_PAUSED, chat, "Main")

        add(at(18, 3), Event.ACTIVITY_PAUSED, home, "Home")
        add(at(18, 3, 0, 100), Event.ACTIVITY_RESUMED, books, "Library")
        // the library reports its pause after the book has come up
        add(at(18, 4), Event.ACTIVITY_RESUMED, books, "Reader")
        add(at(18, 4, 0, 50), Event.ACTIVITY_PAUSED, books, "Library")
        add(at(19, 4), Event.ACTIVITY_PAUSED, books, "Reader")
        add(at(19, 4, 0, 100), Event.ACTIVITY_RESUMED, home, "Home")

        val times = UsageStatsProvider.foregroundTimeByPackage(dayStart, at(20, 0))

        // 08:00:01 to the screen going off, then from the unlock until home came up
        assertEquals(5 * minute + 2 * minute - 5_000L, times[chat])
        assertEquals(61 * minute - 100L, times[books])
    }
}
