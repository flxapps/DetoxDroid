package com.flx_apps.digitaldetox.premium

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.VolunteerActivism
import com.flx_apps.digitaldetox.R

/**
 * FOSS (GitHub / F-Droid) implementation of [PremiumSupportProvider].
 *
 * Premium is supported by external donations (Ko-Fi / Liberapay / Bitcoin) and can also simply be
 * unlocked for free: the lock is a nudge, not DRM. There is no in-app purchase here.
 *
 * NOTE: the sibling `src/googlePlay/…/premium/PremiumSupport.kt` (private overlay, gitignored)
 * provides the Billing-backed variant under the same fully-qualified name. Shared code must
 * therefore keep referring to it as `PremiumSupport` only. Link URLs are shared with the About
 * screen ([R.string.about_coffee_link] / [R.string.about_patron_link]).
 */
object PremiumSupport : PremiumSupportProvider {
    override val supportsInAppPurchase = false
    override val allowsFreeUnlock = true

    override val supportLinks = listOf(
        SupportLink(
            id = "kofi",
            labelRes = R.string.about_coffee,
            subtitleRes = R.string.about_coffee_subtitle,
            urlRes = R.string.about_coffee_link,
            icon = Icons.Default.Favorite,
        ),
        SupportLink(
            id = "liberapay",
            labelRes = R.string.about_patron,
            subtitleRes = R.string.about_patron_subtitle,
            urlRes = R.string.about_patron_link,
            icon = Icons.Default.VolunteerActivism,
            monthly = true,
        ),
    )

    override val bitcoinAddress = "bc1qj4r8srgx4arf3qxrmqqnsqnkc3rwdspx5ewvg7"
}
