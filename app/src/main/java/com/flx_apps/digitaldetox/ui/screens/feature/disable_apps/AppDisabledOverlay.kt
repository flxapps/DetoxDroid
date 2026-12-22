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
import com.flx_apps.digitaldetox.ui.widgets.InterventionPrimaryButton
import com.flx_apps.digitaldetox.ui.widgets.InterventionScreen
import com.flx_apps.digitaldetox.util.RulesClock

class AppDisabledOverlayService : OverlayService(OverlayContent { AppDisabledOverlay() }) {
    companion object {
        private var current: AppDisabledOverlayService? = null

        /** Whether a block screen is on the screen and not on its way out. */
        val isUp: Boolean get() = current?.isUp == true
    }

    override fun onCreate() {
        current = this
        super.onCreate()
    }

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
 * or the brake), and when it lifts. Generic when no group locks it any more, which can happen
 * between the decision and the screen coming up.
 */
private fun blockTexts(context: Context, subject: String, overWebsite: Boolean): Pair<String, String> {
    val decision = runCatching { Rules.lockDecision(subject) }.getOrNull()
    val group = (decision as? Rules.LockDecision.Locked)?.group ?: return lockedTexts(context, overWebsite)
    val now = RulesClock.now()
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
    val lift = GroupStatus.lockLiftsAt(group, now)?.let {
        context.getString(R.string.feature_disableApps_overlay_until, GroupStatus.liftText(context, it, now))
    }
    return context.getString(titleRes) to listOfNotNull(reason, lift).joinToString(" ")
}

private fun lockedTexts(context: Context, overWebsite: Boolean): Pair<String, String> =
    context.getString(R.string.feature_disableApps_overlay_title_notNow) to context.getString(
        if (overWebsite) {
            R.string.feature_disableApps_overlay_lockedWebsite
        } else {
            R.string.feature_disableApps_overlay_lockedApp
        }
    )
