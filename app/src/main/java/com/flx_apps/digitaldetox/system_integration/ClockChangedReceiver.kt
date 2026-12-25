package com.flx_apps.digitaldetox.system_integration

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.flx_apps.digitaldetox.DetoxDroidApplication
import com.flx_apps.digitaldetox.util.TrustedClock

/**
 * Keeps [TrustedClock] in step with the phone: a reboot anchors it anew before the date settings
 * can be reached, and a change to the date or time is taken out the moment it is made.
 */
class ClockChangedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // while the system restores a backup, the process runs without DetoxDroidApplication, and
        // with that without its data store; the next regular start catches up
        if (context.applicationContext !is DetoxDroidApplication) return
        TrustedClock.sync()
    }
}
