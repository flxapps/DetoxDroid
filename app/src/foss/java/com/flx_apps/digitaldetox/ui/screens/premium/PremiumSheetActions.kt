package com.flx_apps.digitaldetox.ui.screens.premium

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.premium.PremiumManager

/**
 * FOSS bottom section of the locked premium sheet: the external donation links plus the
 * honor-system unlocks — the lock is a nudge, not DRM.
 *
 * The sibling `src/googlePlay/…/PremiumSheetActions.kt` (private overlay, gitignored) renders the
 * Play Billing purchase actions instead, under the same fully-qualified name — [PremiumSheetHost]
 * needs no flavor branching.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PremiumLockedSheetActions(onUnlock: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SupportButtons(uriHandler)
        // both unlock; "Already donated" also has the unlocked sheet lead with the monthly link
        FlowRow(
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 16.dp)
        ) {
            TextButton(onClick = { PremiumManager.unlock(afterDonating = true) }) {
                Text(stringResource(R.string.premium_action_donatedUnlock))
            }
            TextButton(onClick = onUnlock) {
                Text(stringResource(R.string.premium_action_freeUnlock))
            }
        }
        Text(
            text = stringResource(R.string.premium_locked_footer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp)
        )
    }
}
