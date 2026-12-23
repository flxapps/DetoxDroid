package com.flx_apps.digitaldetox.features

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.flx_apps.digitaldetox.DetoxDroidApplication
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.rules.GroupId
import com.flx_apps.digitaldetox.rules.Rules
import com.flx_apps.digitaldetox.system_integration.DetoxDroidAccessibilityService
import com.flx_apps.digitaldetox.ui.screens.rule_groups.GroupTexts
import com.flx_apps.digitaldetox.util.RulesClock
import com.flx_apps.digitaldetox.util.appLabel
import com.flx_apps.digitaldetox.websites.Websites
import timber.log.Timber
import java.time.LocalDateTime

/**
 * Says that a lock is about to take hold on the app or website in front: a line over the app five
 * minutes ahead and again one minute ahead. A lock that arrives unannounced arrives in the middle
 * of a message.
 *
 * [DisableAppsFeature] hands over what it lets through ([watch]) and takes it back when something
 * else comes to the front, the screen goes off or the feature stops ([cancel]). Each look works
 * the lock out again from the rules (see [Rules.upcomingLock]), so a budget that was raised, a
 * schedule that was moved or time spent in another app of the group is in it. Its timer runs on
 * the main thread's clock, which stands still while the phone sleeps: with the screen off nothing
 * is in front, and nothing is watched.
 */
internal object LockHeadsUp {
    /** How long ahead of a lock it is announced, the earliest first. */
    private val AHEAD_MS = listOf(5 * 60_000L, 60_000L)

    /** A lock this close is no news any more. */
    private const val TOO_CLOSE_MS = 15_000L

    /** The shortest wait for the next look, so a timer that comes a moment early does not spin. */
    private const val MIN_WAIT_MS = 250L

    /**
     * What was said about a group's lock: the mark of [AHEAD_MS] it was announced at, and the
     * [com.flx_apps.digitaldetox.rules.LockForecast.Upcoming.window] of the lock it was said about.
     */
    private class Said(val window: LocalDateTime?, val aheadMs: Long)

    private val handler by lazy { Handler(Looper.getMainLooper()) }

    /**
     * What is in front and let through, null while nothing is watched. A schedule that closes
     * stops the feature from a worker's thread, so [cancel] is not always on the main one.
     */
    @Volatile
    private var subject: String? = null

    /** Per group the last announcement, so each mark is said once per lock. */
    private val said = mutableMapOf<GroupId, Said>()

    private val lookAgain = Runnable {
        // every change of what is in front comes by here first, this is for the one that did not
        if (Rules.foreground?.subject == subject) look() else subject = null
    }

    /** [subject] came to the front, or stays there, and is let through. */
    fun watch(subject: String) {
        this.subject = subject
        look()
    }

    /**
     * The browser in front shows another page and stays what is let through. A group that lists
     * the new page can still lock it ahead of the browser, so it is looked at again.
     */
    fun onPageChanged() {
        if (subject != null) look()
    }

    /** Nothing a lock is coming for is in front any more. */
    fun cancel() {
        subject = null
        handler.removeCallbacks(lookAgain)
    }

    /**
     * Announces the lock ahead of what is watched where it has come within a mark that was not
     * said yet, and comes back when the next mark is reached. Something opened with three minutes
     * to go is told so right away, under the five-minute mark.
     */
    private fun look() {
        handler.removeCallbacks(lookAgain)
        val subject = subject ?: return
        if (!DisableAppsFeature.warnsBeforeLock) return
        runCatching {
            val nowMs = RulesClock.nowMs()
            val now = RulesClock.localAt(nowMs)
            val upcoming = Rules.upcomingLock(subject, now) ?: return
            // in real time, as the wall clock skips or repeats an hour when the clocks change
            val leftMs = RulesClock.epochMsOf(upcoming.at) - nowMs
            if (leftMs < TOO_CLOSE_MS) return
            val mark = AHEAD_MS.lastOrNull { leftMs <= it }
            var before = said[upcoming.group.id]?.takeIf { it.window == upcoming.window }
            if (before != null && leftMs > before.aheadMs) {
                // more to go than at the mark that was said: the lock moved away, its marks count again
                said.remove(upcoming.group.id)
                before = null
            }
            if (mark != null && (before == null || mark < before.aheadMs)) {
                said[upcoming.group.id] = Said(upcoming.window, mark)
                announce(subject, upcoming.entry, leftMs)
            }
            val next = AHEAD_MS.firstOrNull { it < leftMs } ?: return
            handler.postDelayed(lookAgain, (leftMs - next).coerceAtLeast(MIN_WAIT_MS))
        }.onFailure { Timber.w(it, "Could not look ahead for a lock on %s", subject) }
    }

    /**
     * "Instagram locks in 5 min", with the minutes rounded up the way a countdown reads. The page
     * is named where the lock is on a website, also one that is not the subject yet because only a
     * group outside its schedule lists it.
     */
    private fun announce(subject: String, entry: String?, leftMs: Long) {
        val context = DetoxDroidApplication.appContext
        val onWebsite = Websites.isWebsite(entry ?: subject)
        val name = DetoxDroidAccessibilityService.instance?.currentWebsiteName()
            ?.takeIf { onWebsite } ?: context.appLabel(subject)
        val minutes = (leftMs + 59_999L) / 60_000L
        val text = context.getString(
            R.string.feature_disableApps_headsUp_toast,
            name, GroupTexts.duration(context, minutes * 60_000L)
        )
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    }
}
