package com.flx_apps.digitaldetox.system_integration

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.flx_apps.digitaldetox.DetoxDroidApplication
import com.flx_apps.digitaldetox.rules.GroupBudgets
import com.flx_apps.digitaldetox.util.RulesClock
import com.flx_apps.digitaldetox.util.TrustedClock
import com.flx_apps.digitaldetox.workers.ServiceReliabilityScheduler
import kotlin.concurrent.thread

/**
 * Keeps [TrustedClock] in step with the phone: a reboot anchors it anew before the date settings
 * can be reached, and a change to the date or time is taken out the moment it is made. The
 * schedules follow right away as well: another time or time zone can open or close one, and the
 * wake-up for the next boundary was set by the old one.
 *
 * Off the main thread: in a process that has just started, the clock's first read of the settings
 * file waits for the disk.
 */
class ClockChangedReceiver : BroadcastReceiver() {
    companion object {
        /** Where the sync runs; tests run it in place, so it is done by the time they look. */
        internal var runInBackground: (() -> Unit) -> Unit = {
            thread(name = "TrustedClockSync", block = it)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        // while the system restores a backup, the process runs without DetoxDroidApplication, and
        // with that without its data store; the next regular start catches up
        if (context.applicationContext !is DetoxDroidApplication) return
        val pending = goAsync()
        runInBackground {
            try {
                TrustedClock.sync()
                RulesClock.sync()
                GroupBudgets.onClockMoved()
                if (intent.action != Intent.ACTION_BOOT_COMPLETED) {
                    ServiceReliabilityScheduler.applyScheduleBoundariesNow(context)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
