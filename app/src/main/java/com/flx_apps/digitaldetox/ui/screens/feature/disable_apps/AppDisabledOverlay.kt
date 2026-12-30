package com.flx_apps.digitaldetox.ui.screens.feature.disable_apps

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.features.DisableAppsFeature
import com.flx_apps.digitaldetox.features.EmergencyBrakeFeature
import com.flx_apps.digitaldetox.rules.BrakeMode
import com.flx_apps.digitaldetox.rules.GroupBudgets
import com.flx_apps.digitaldetox.rules.Rules
import com.flx_apps.digitaldetox.system_integration.OverlayContent
import com.flx_apps.digitaldetox.system_integration.OverlayService
import com.flx_apps.digitaldetox.ui.screens.rule_groups.GroupStatus
import com.flx_apps.digitaldetox.ui.screens.rule_groups.GroupTexts
import com.flx_apps.digitaldetox.ui.screens.schedule.ScheduleStatus
import com.flx_apps.digitaldetox.ui.screens.schedule.scheduleStatus
import com.flx_apps.digitaldetox.ui.widgets.InterventionPrimaryButton
import com.flx_apps.digitaldetox.ui.widgets.InterventionScreen
import com.flx_apps.digitaldetox.util.RulesClock
import com.flx_apps.digitaldetox.util.clockText
import com.flx_apps.digitaldetox.util.textLocale
import com.flx_apps.digitaldetox.websites.Websites
import java.time.LocalDateTime
import java.time.format.TextStyle

class AppDisabledOverlayService : OverlayService(OverlayContent { AppDisabledOverlay() }) {
    companion object {
        private var current: AppDisabledOverlayService? = null

        /** Whether a block screen is on the screen and not on its way out. */
        val isUp: Boolean get() = current?.isUp == true

        /**
         * Whether the block screen is up but kept off the screen by the app under it. Null when
         * there is none, or it cannot be told.
         */
        fun isHidden(): Boolean? = current?.takeIf { it.isUp }?.isHiddenByApp()

        /** Closes a block screen that [isHidden], and the app with it, the way its button does. */
        fun leaveHidden() {
            current?.leaveUnseen()
        }
    }

    override fun onCreate() {
        current = this
        super.onCreate()
    }

    override fun onLeavingApp() = DisableAppsFeature.onLeavingApp(runningAppPackageName)

    override fun onOverlayGone(wasShown: Boolean) {
        if (current === this) current = null
        DisableAppsFeature.onBlockScreenGone(wasShown)
    }
}

/**
 * The overlay that is displayed when the user tries to open a disabled app or website. It names the
 * group that locks it, why, and when that ends. Closing it leads home from an app and back in the
 * browser from a website, see [OverlayService.leave].
 */
@Preview
@Composable
fun AppDisabledOverlay() {
    val context = LocalContext.current
    val service = context as? OverlayService
    val subject = service?.runningAppPackageName.orEmpty()
    val overWebsite = service?.isOverWebsite == true
    val (title, message) = remember(subject) {
        if (service != null && subject.isNotEmpty()) {
            blockTexts(context, subject, overWebsite)
        } else {
            lockedTexts(context, overWebsite)
        }
    }
    InterventionScreen(
        icon = painterResource(id = R.drawable.ic_disable_app),
        title = title,
        message = message,
    ) {
        InterventionPrimaryButton(
            text = stringResource(
                id = if (overWebsite) R.string.feature_disableApps_overlay_goBack else R.string.action_close
            ),
            onClick = { service?.leave() }
        )
    }
}

/**
 * The title and the message for [subject]: whose lock it is, why it holds (the budget, the schedule
 * or the brake), and when the app is free again. Where several groups lock it, the one that holds on
 * longest speaks. A group that takes over before that one lets go moves the time back, see
 * [freeAgainAt]. Generic when no group locks it any more, which can happen between the decision and
 * the screen coming up.
 */
private fun blockTexts(context: Context, subject: String, overWebsite: Boolean): Pair<String, String> {
    val now = RulesClock.now()
    val lifts = runCatching { Rules.lockingGroups(subject) }.getOrDefault(emptyList())
        .map { it to GroupStatus.lockLiftsAt(it, now) }
    // a lock that never lifts by itself outlasts every other
    val (group, liftsAt) = lifts.firstOrNull { it.second == null }
        ?: lifts.maxByOrNull { it.second!! }
        ?: return lockedTexts(context, overWebsite)
    val name = GroupTexts.name(context, group)
    val braked = EmergencyBrakeFeature.isBraking() && group.brakeMode == BrakeMode.LOCK
    val (titleRes, reason) = when {
        braked -> R.string.feature_disableApps_overlay_title_notNow to
                context.getString(R.string.feature_disableApps_overlay_brake, name)

        GroupBudgets.isExhausted(group) -> R.string.feature_disableApps_overlay_title to
                context.getString(R.string.feature_disableApps_overlay_usedUp, name)

        else -> R.string.feature_disableApps_overlay_title_notNow to
                context.getString(R.string.feature_disableApps_overlay_locked, name)
    }
    val lift = liftsAt?.let { freeAgainAt(subject, it, now) }?.let { liftSentence(context, it, now) }
    return context.getString(titleRes) to listOfNotNull(reason, lift).joinToString(" ")
}

/**
 * When [subject] can be opened again, for a lock that lifts at [liftsAt]: then, or once the locks
 * whose schedule has begun by that time have closed as well, one after the other. Null when they
 * leave no gap within a week, after which the schedules repeat.
 */
private fun freeAgainAt(subject: String, liftsAt: LocalDateTime, now: LocalDateTime): LocalDateTime? {
    val horizon = now.toLocalDate().plusWeeks(1).atStartOfDay()
    var free = liftsAt
    while (free.isBefore(horizon)) {
        val next = Rules.scheduledLocksAt(subject, free).map { scheduleStatus(it.scheduleRules, free) }
        if (next.isEmpty()) return free
        free = next.map { (it as? ScheduleStatus.ActiveUntil)?.until ?: return null }.max()
    }
    return null
}

/**
 * When the lock lifts, as a sentence of its own: "Unlocks at 18:00.", "Unlocks tomorrow at 7:00.",
 * "Unlocks on Tuesday at 10:00." It is less than a week away, so the day's name is enough.
 */
private fun liftSentence(context: Context, at: LocalDateTime, now: LocalDateTime): String {
    val days = at.toLocalDate().toEpochDay() - now.toLocalDate().toEpochDay()
    val time = at.toLocalTime().clockText(context)
    return when {
        at == now.toLocalDate().plusDays(1).atStartOfDay() ->
            context.getString(R.string.feature_disableApps_overlay_untilMidnight)

        days <= 0L -> context.getString(R.string.feature_disableApps_overlay_until, time)
        days == 1L -> context.getString(R.string.feature_disableApps_overlay_untilTomorrow, time)
        else -> context.getString(
            R.string.feature_disableApps_overlay_untilDay,
            at.dayOfWeek.getDisplayName(TextStyle.FULL, context.textLocale()),
            time
        )
    }
}

/** Why [subject] is locked and until when, in a line for where no block screen can be shown. */
internal fun lockNotice(context: Context, subject: String): String =
    blockTexts(context, subject, Websites.isWebsite(subject)).second

private fun lockedTexts(context: Context, overWebsite: Boolean): Pair<String, String> =
    context.getString(R.string.feature_disableApps_overlay_title_notNow) to context.getString(
        if (overWebsite) {
            R.string.feature_disableApps_overlay_lockedWebsite
        } else {
            R.string.feature_disableApps_overlay_lockedApp
        }
    )
