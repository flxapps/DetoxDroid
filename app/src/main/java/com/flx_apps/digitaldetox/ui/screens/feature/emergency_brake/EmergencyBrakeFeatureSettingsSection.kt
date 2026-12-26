package com.flx_apps.digitaldetox.ui.screens.feature.emergency_brake

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AddToHomeScreen
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoMode
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.HourglassBottom
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Timelapse
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.features.CommitmentPasswordFeature
import com.flx_apps.digitaldetox.feature_types.AppExceptionListType
import com.flx_apps.digitaldetox.features.EmergencyBrakeFeature
import com.flx_apps.digitaldetox.rules.BrakeMode
import com.flx_apps.digitaldetox.rules.RuleGroup
import com.flx_apps.digitaldetox.rules.RuleGroups
import com.flx_apps.digitaldetox.rules.Rules
import com.flx_apps.digitaldetox.system_integration.DetoxDroidAccessibilityService
import com.flx_apps.digitaldetox.system_integration.DetoxDroidState
import com.flx_apps.digitaldetox.ui.screens.feature.AddQuickSettingsTile
import com.flx_apps.digitaldetox.ui.screens.feature.FeatureViewModel
import com.flx_apps.digitaldetox.ui.screens.nav_host.NavViewModel
import com.flx_apps.digitaldetox.ui.screens.nav_host.NavigationRoutes
import com.flx_apps.digitaldetox.ui.screens.rule_groups.GroupTexts
import com.flx_apps.digitaldetox.ui.screens.rule_groups.PermissionNotes
import com.flx_apps.digitaldetox.ui.theme.brandTone
import com.flx_apps.digitaldetox.ui.widgets.CardOption
import com.flx_apps.digitaldetox.ui.widgets.ChipFlowRow
import com.flx_apps.digitaldetox.ui.widgets.DurationPickerDialog
import com.flx_apps.digitaldetox.ui.widgets.NumberPickerDialog
import com.flx_apps.digitaldetox.ui.widgets.OptionCards
import com.flx_apps.digitaldetox.ui.widgets.OptionChip
import com.flx_apps.digitaldetox.ui.widgets.SectionHeader
import com.flx_apps.digitaldetox.ui.widgets.SettingsGroup
import com.flx_apps.digitaldetox.ui.widgets.SimpleListTile
import com.flx_apps.digitaldetox.util.formatDurationMsCompact
import com.flx_apps.digitaldetox.util.observeAsState
import java.util.concurrent.TimeUnit

/**
 * What the screen shows of the running brake. Read in one go whenever
 * [EmergencyBrakeFeature.stateToken] moves, so the parts of the screen cannot disagree.
 */
private data class BrakeState(
    val braking: Boolean, val endsAt: String, val endRequested: Boolean, val canUndo: Boolean
)

@Composable
private fun rememberBrakeState(): BrakeState {
    val stateToken by EmergencyBrakeFeature.stateToken.collectAsState()
    return remember(stateToken) {
        val braking = EmergencyBrakeFeature.isBraking()
        BrakeState(
            braking = braking,
            endsAt = if (braking) EmergencyBrakeFeature.endsAtText() else "",
            endRequested = EmergencyBrakeFeature.isEndRequested(),
            canUndo = EmergencyBrakeFeature.canUndo()
        )
    }
}

/**
 * The settings section for the emergency brake: the brake itself on top, what it does to each
 * group below it, then the ways to pull it.
 */
@Composable
fun EmergencyBrakeFeatureSettingsSection(
    viewModel: EmergencyBrakeFeatureSettingsViewModel = viewModel()
) {
    when (viewModel.visibleDialog.collectAsState().value) {
        EmergencyBrakeDialog.DURATION -> DurationDialog()
        EmergencyBrakeDialog.END_EARLY -> EndEarlyDialog()
        EmergencyBrakeDialog.AUTO_PULL_BREAKS -> AutoPullBreaksDialog()
        EmergencyBrakeDialog.AUTO_PULL_WINDOW -> AutoPullWindowDialog()
        EmergencyBrakeDialog.AUTO_PULL_DURATION -> AutoPullDurationDialog()
        EmergencyBrakeDialog.GROUP_BRAKE_MODE -> GroupBrakeModeSheet()
        EmergencyBrakeDialog.OTHERS_BRAKE_MODE -> OthersBrakeModeSheet()
        EmergencyBrakeDialog.NONE -> {}
    }
    BrakeCard()
    DuringBrakeSection()
    SectionHeader(title = stringResource(id = R.string.feature_brake_ways))
    SettingsGroup {
        // before Android 13 an app cannot offer its tile, it can only be dragged in by hand
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) AddQuickSettingsTile(
            subtitleRes = R.string.feature_brake_fromQuickSettings_description,
            onClick = { viewModel.requestAddQuickSettingsTile() })
        HomeScreenIconTile()
    }
    SectionHeader(title = stringResource(id = R.string.feature_brake_autoPull_header))
    SettingsGroup {
        AutoPullTile()
        if (viewModel.autoPull.collectAsState().value) {
            AutoPullBreaksTile()
            AutoPullWindowTile()
            AutoPullDurationTile()
        }
    }
}

/**
 * The brake: how long, and the button that pulls it. The chips offer the usual spans, the last
 * one any other. While a brake runs, the same chips say how much longer, and the button extends
 * by that. None of this is held back by locked settings, which a running brake brings with it:
 * pulling and extending only tighten, and ending early is the wait it is meant to be.
 *
 * Not an [IconCard]: the chips need the card's full width to stay on one row, so the icon sits
 * with the status line only.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BrakeCard(
    viewModel: EmergencyBrakeFeatureSettingsViewModel = viewModel(),
    featureViewModel: FeatureViewModel = viewModel()
) {
    val context = LocalContext.current
    val brake = rememberBrakeState()
    val activated = featureViewModel.featureIsActive.collectAsState().value
    val running =
        DetoxDroidAccessibilityService.state.collectAsState().value != DetoxDroidState.Inactive
    val usable = activated && running
    val duration = viewModel.duration.collectAsState().value
    val durationText = formatDurationMsCompact(context, TimeUnit.MINUTES.toMillis(duration.toLong()))
    val customDuration = duration !in EmergencyBrakeFeature.DurationsInMinutes
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row {
                Icon(
                    imageVector = Icons.Default.PanTool,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
                Text(
                    text = when {
                        brake.endRequested -> stringResource(
                            R.string.feature_brake_status_ending, brake.endsAt
                        )

                        brake.braking -> stringResource(R.string.feature_brake_status_on, brake.endsAt)
                        !activated -> stringResource(R.string.feature_brake_status_notActivated)
                        !running -> stringResource(R.string.feature_brake_status_notRunning)
                        else -> stringResource(R.string.feature_brake_status_off)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(start = 16.dp)
                )
            }
            ChipFlowRow(modifier = Modifier.padding(top = 16.dp)) {
                // extending only tightens, so a running brake keeps its chips
                val chipsEnabled = usable || brake.braking
                EmergencyBrakeFeature.DurationsInMinutes.forEach { minutes ->
                    OptionChip(
                        label = formatDurationMsCompact(
                            context, TimeUnit.MINUTES.toMillis(minutes.toLong())
                        ),
                        selected = minutes == duration,
                        enabled = chipsEnabled,
                        onClick = { viewModel.setDuration(minutes) },
                    )
                }
                // the chip for any other span shows the one picked for as long as it is the choice
                OptionChip(
                    label = if (customDuration) durationText else {
                        stringResource(R.string.feature_brake_duration_other)
                    },
                    selected = customDuration,
                    enabled = chipsEnabled,
                    onClick = { viewModel.setVisibilityOfDialog(EmergencyBrakeDialog.DURATION) },
                )
            }
            // a row that wraps: with a long duration or a long language the two do not fit side
            // by side on a narrow phone, and a plain row would squeeze the second onto two lines
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                when {
                    // an end that was asked for can be taken back for as long as it is pending,
                    // which the status line above says; the undo of a fresh brake comes second
                    brake.endRequested -> TextButton(onClick = { viewModel.withdrawEndRequest() }) {
                        Text(stringResource(R.string.feature_brake_keepOn))
                    }

                    brake.canUndo -> TextButton(onClick = { viewModel.undo() }) {
                        Text(stringResource(R.string.feature_brake_undo))
                    }

                    brake.braking -> TextButton(onClick = {
                        viewModel.setVisibilityOfDialog(EmergencyBrakeDialog.END_EARLY)
                    }) {
                        Text(stringResource(R.string.feature_brake_endEarly))
                    }
                }
                if (brake.braking) {
                    OutlinedButton(onClick = { viewModel.extend() }) {
                        Text(stringResource(R.string.feature_brake_extendBy, durationText))
                    }
                } else {
                    Button(onClick = { viewModel.pull() }, enabled = usable) {
                        Text(stringResource(R.string.feature_brake_pull))
                    }
                }
            }
        }
    }
}

/** Any span the chips do not offer. */
@Composable
private fun DurationDialog(viewModel: EmergencyBrakeFeatureSettingsViewModel = viewModel()) {
    DurationPickerDialog(
        titleText = stringResource(id = R.string.feature_brake_duration),
        initialMinutes = viewModel.duration.collectAsState().value,
        onValueSelected = { viewModel.setDuration(it) },
        onDismissRequest = { viewModel.setVisibilityOfDialog(EmergencyBrakeDialog.NONE) },
    )
}

/**
 * Asks before the wait starts. Dismissing it is a plain cancel.
 */
@Composable
private fun EndEarlyDialog(viewModel: EmergencyBrakeFeatureSettingsViewModel = viewModel()) {
    val waitMinutes = TimeUnit.MILLISECONDS.toMinutes(EmergencyBrakeFeature.EndWaitMs).toInt()
    AlertDialog(
        onDismissRequest = { viewModel.setVisibilityOfDialog(EmergencyBrakeDialog.NONE) },
        title = { Text(text = stringResource(id = R.string.feature_brake_endEarly)) },
        text = {
            Text(text = stringResource(id = R.string.feature_brake_endEarly_message, waitMinutes))
        },
        confirmButton = {
            TextButton(onClick = { viewModel.requestEnd() }) {
                Text(text = stringResource(id = R.string.feature_brake_endEarly_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = { viewModel.setVisibilityOfDialog(EmergencyBrakeDialog.NONE) }) {
                Text(text = stringResource(id = R.string.action_cancel))
            }
        })
}

/**
 * Puts the brake on the home screen as an icon. Adding an icon changes no setting, so the tile
 * stays tappable while the settings are locked, like the one for the quick settings.
 * @see com.flx_apps.digitaldetox.system_integration.PullBrakeActivity
 */
@Composable
private fun HomeScreenIconTile(viewModel: EmergencyBrakeFeatureSettingsViewModel = viewModel()) {
    SimpleListTile(
        leadingIcon = Icons.AutoMirrored.Filled.AddToHomeScreen,
        titleText = stringResource(id = R.string.feature_brake_fromHomeScreen),
        subtitleText = stringResource(id = R.string.feature_brake_fromHomeScreen_description),
        allowClickWhenLocked = true,
        onClick = { viewModel.requestHomeScreenIcon() })
}

private val BrakeMode.labelRes: Int
    get() = when (this) {
        BrakeMode.LOCK -> R.string.feature_brake_mode_lock
        BrakeMode.GRAY -> R.string.feature_brake_mode_gray
        BrakeMode.AS_USUAL -> R.string.feature_brake_mode_asUsual
    }

private val BrakeMode.icon: ImageVector
    get() = when (this) {
        BrakeMode.LOCK -> Icons.Default.Lock
        BrakeMode.GRAY -> Icons.Default.Contrast
        BrakeMode.AS_USUAL -> Icons.Default.Schedule
    }

/**
 * What a brake does, one row per switched-on group and one for the apps in no group. The rows
 * are the setting and the explanation at once, so there is nothing to look up elsewhere. A step
 * the brake needs but cannot take yet says so above them.
 */
@Composable
private fun DuringBrakeSection(viewModel: EmergencyBrakeFeatureSettingsViewModel = viewModel()) {
    val context = LocalContext.current
    val navViewModel = NavViewModel.navViewModel()
    val groupsToken by RuleGroups.changes.collectAsState()
    val graysOthers = viewModel.graysOthers.collectAsState().value
    val lifecycleState = LocalLifecycleOwner.current.lifecycle.observeAsState().value
    val groups = remember(groupsToken) { RuleGroups.enabled() }
    val missing = remember(groupsToken, graysOthers, lifecycleState) {
        Rules.brakeStepsMissingPermission(context)
    }
    SectionHeader(title = stringResource(id = R.string.feature_brake_during_header))
    if (missing.isNotEmpty()) {
        Box(modifier = Modifier.padding(top = 8.dp)) {
            PermissionNotes(steps = missing, navViewModel = navViewModel)
        }
    }
    SettingsGroup {
        groups.forEach { group ->
            key(group.id) { GroupBrakeModeTile(group, groupsToken) }
        }
        SimpleListTile(
            leadingIcon = if (graysOthers) BrakeMode.GRAY.icon else BrakeMode.AS_USUAL.icon,
            titleText = stringResource(id = R.string.feature_brake_others),
            subtitleText = stringResource(id = R.string.feature_brake_others_description),
            trailing = {
                Text(stringResource(id = if (graysOthers) BrakeMode.GRAY.labelRes else BrakeMode.AS_USUAL.labelRes))
            },
            onClick = { viewModel.setVisibilityOfDialog(EmergencyBrakeDialog.OTHERS_BRAKE_MODE) })
        if (graysOthers) OthersListTile()
    }
}

@Composable
private fun GroupBrakeModeTile(
    group: RuleGroup, groupsToken: Long, viewModel: EmergencyBrakeFeatureSettingsViewModel = viewModel()
) {
    val context = LocalContext.current
    val scope = remember(group, groupsToken) {
        GroupTexts.scope(context, group)?.first ?: context.getString(R.string.ruleGroups_scope_nothingYet)
    }
    val mode = group.brakeMode
    SimpleListTile(
        leadingIcon = mode.icon,
        titleText = GroupTexts.name(context, group),
        subtitleText = scope,
        trailing = { Text(stringResource(id = mode.labelRes)) },
        onClick = { viewModel.pickBrakeMode(group.id) })
}

/**
 * Opens the brake's own list, which says which of the apps in no group turn gray, see
 * [EmergencyBrakeFeature.graysOther]. Tappable while the settings are locked, like a schedule
 * tile: the list screen holds the lock itself.
 */
@Composable
private fun OthersListTile() {
    val context = LocalContext.current
    val navViewModel = NavViewModel.navViewModel()
    val entries = EmergencyBrakeFeature.appExceptions
    val listType = EmergencyBrakeFeature.appExceptionListType
    val websiteListType = EmergencyBrakeFeature.websiteListType
    val scope = remember(entries, listType, websiteListType) {
        if (entries.isEmpty() && listType == AppExceptionListType.NOT_LIST) null
        else GroupTexts.scope(context, EmergencyBrakeFeature)?.first
    }
    SimpleListTile(
        leadingIcon = Icons.Default.Apps,
        titleText = stringResource(id = R.string.feature_brake_others_list),
        subtitleText = scope ?: stringResource(id = R.string.feature_brake_others_list_all),
        trailing = {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(24.dp)
            )
        },
        allowClickWhenLocked = true,
        onClick = {
            navViewModel.openRoute(NavigationRoutes.AppExceptions(EmergencyBrakeFeature.id))
        })
}

/** Picks what a brake does to one group. Lock is not on offer where the group cannot lock its apps. */
@Composable
private fun GroupBrakeModeSheet(viewModel: EmergencyBrakeFeatureSettingsViewModel = viewModel()) {
    val context = LocalContext.current
    val group = viewModel.brakeModeGroupId.collectAsState().value?.let { RuleGroups.get(it) }
    if (group == null) {
        // deleted while the sheet was on its way
        LaunchedEffect(Unit) { viewModel.setVisibilityOfDialog(EmergencyBrakeDialog.NONE) }
        return
    }
    // a group the password locks may get stricter under a brake, never looser, whatever the
    // brake's own settings say
    val locked = CommitmentPasswordFeature.isFeatureLocked(group.id)
    val modes = BrakeMode.entries.reversed()
        .filter { it != BrakeMode.LOCK || group.canHoldBackApps }
        .filter { !locked || it >= group.brakeMode }
    BrakeModeSheet(
        title = GroupTexts.name(context, group),
        options = modes.map { mode ->
            CardOption(
                value = mode,
                icon = mode.icon,
                title = stringResource(id = mode.labelRes),
                description = stringResource(
                    id = when (mode) {
                        BrakeMode.LOCK -> R.string.feature_brake_mode_lock_description
                        BrakeMode.GRAY -> R.string.feature_brake_mode_gray_description
                        BrakeMode.AS_USUAL -> R.string.feature_brake_mode_asUsual_description
                    }
                ),
            )
        },
        selected = group.brakeMode,
        onSelect = { viewModel.setBrakeMode(group.id, it) })
}

/** Picks whether a brake turns the apps in no group gray. They are never locked. */
@Composable
private fun OthersBrakeModeSheet(viewModel: EmergencyBrakeFeatureSettingsViewModel = viewModel()) {
    BrakeModeSheet(
        title = stringResource(id = R.string.feature_brake_others),
        options = listOf(
            CardOption(
                value = BrakeMode.GRAY,
                icon = BrakeMode.GRAY.icon,
                title = stringResource(id = BrakeMode.GRAY.labelRes),
                description = stringResource(id = R.string.feature_brake_others_gray_description),
            ),
            CardOption(
                value = BrakeMode.AS_USUAL,
                icon = BrakeMode.AS_USUAL.icon,
                title = stringResource(id = BrakeMode.AS_USUAL.labelRes),
                description = stringResource(id = R.string.feature_brake_others_asUsual_description),
            ),
        ),
        selected = if (viewModel.graysOthers.collectAsState().value) BrakeMode.GRAY else BrakeMode.AS_USUAL,
        onSelect = { viewModel.setGraysOthers(it == BrakeMode.GRAY) })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrakeModeSheet(
    title: String,
    options: List<CardOption<BrakeMode>>,
    selected: BrakeMode,
    onSelect: (BrakeMode) -> Unit,
    viewModel: EmergencyBrakeFeatureSettingsViewModel = viewModel()
) {
    ModalBottomSheet(
        onDismissRequest = { viewModel.setVisibilityOfDialog(EmergencyBrakeDialog.NONE) },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(bottom = 32.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 16.dp)
            )
            OptionCards(
                options = options,
                selected = selected,
                tone = brandTone(R.color.blue),
                onSelect = onSelect
            )
        }
    }
}

/**
 * @see EmergencyBrakeFeature.autoPull
 */
@Composable
private fun AutoPullTile(viewModel: EmergencyBrakeFeatureSettingsViewModel = viewModel()) {
    val context = LocalContext.current
    SimpleListTile(
        leadingIcon = Icons.Default.AutoMode,
        titleText = stringResource(id = R.string.feature_brake_autoPull),
        subtitleText = stringResource(
            id = R.string.feature_brake_autoPull_description,
            viewModel.autoPullBreaks.collectAsState().value,
            viewModel.autoPullWindow.collectAsState().value,
            formatDurationMsCompact(
                context,
                TimeUnit.MINUTES.toMillis(viewModel.autoPullDuration.collectAsState().value.toLong())
            )
        ),
        checked = viewModel.autoPull.collectAsState().value,
        onCheckedChange = { viewModel.toggleAutoPull() },
        onClick = { viewModel.toggleAutoPull() })
}

@Composable
private fun AutoPullBreaksTile(viewModel: EmergencyBrakeFeatureSettingsViewModel = viewModel()) {
    SimpleListTile(
        leadingIcon = Icons.Default.Repeat,
        titleText = stringResource(id = R.string.feature_brake_autoPull_breaks),
        subtitleText = stringResource(id = R.string.feature_brake_autoPull_breaks_description),
        trailing = { Text(viewModel.autoPullBreaks.collectAsState().value.toString()) },
        onClick = { viewModel.setVisibilityOfDialog(EmergencyBrakeDialog.AUTO_PULL_BREAKS) })
}

@Composable
private fun AutoPullWindowTile(viewModel: EmergencyBrakeFeatureSettingsViewModel = viewModel()) {
    SimpleListTile(
        leadingIcon = Icons.Default.Timelapse,
        titleText = stringResource(id = R.string.feature_brake_autoPull_window),
        subtitleText = stringResource(id = R.string.feature_brake_autoPull_window_description),
        trailing = {
            Text(
                stringResource(
                    id = R.string.duration_minutes, viewModel.autoPullWindow.collectAsState().value
                )
            )
        },
        onClick = { viewModel.setVisibilityOfDialog(EmergencyBrakeDialog.AUTO_PULL_WINDOW) })
}

@Composable
private fun AutoPullDurationTile(viewModel: EmergencyBrakeFeatureSettingsViewModel = viewModel()) {
    val context = LocalContext.current
    SimpleListTile(
        leadingIcon = Icons.Default.HourglassBottom,
        titleText = stringResource(id = R.string.feature_brake_autoPull_duration),
        subtitleText = stringResource(id = R.string.feature_brake_autoPull_duration_description),
        trailing = {
            Text(
                formatDurationMsCompact(
                    context,
                    TimeUnit.MINUTES.toMillis(viewModel.autoPullDuration.collectAsState().value.toLong())
                )
            )
        },
        onClick = { viewModel.setVisibilityOfDialog(EmergencyBrakeDialog.AUTO_PULL_DURATION) })
}

@Composable
private fun AutoPullBreaksDialog(viewModel: EmergencyBrakeFeatureSettingsViewModel = viewModel()) {
    NumberPickerDialog(
        titleText = stringResource(id = R.string.feature_brake_autoPull_breaks),
        initialValue = viewModel.autoPullBreaks.collectAsState().value,
        onValueSelected = { viewModel.setAutoPullBreaks(it) },
        onDismissRequest = { viewModel.setVisibilityOfDialog(EmergencyBrakeDialog.NONE) },
        range = 2..10
    )
}

@Composable
private fun AutoPullWindowDialog(viewModel: EmergencyBrakeFeatureSettingsViewModel = viewModel()) {
    val context = LocalContext.current
    NumberPickerDialog(
        titleText = stringResource(id = R.string.feature_brake_autoPull_window),
        initialValue = viewModel.autoPullWindow.collectAsState().value,
        onValueSelected = { viewModel.setAutoPullWindow(it) },
        onDismissRequest = { viewModel.setVisibilityOfDialog(EmergencyBrakeDialog.NONE) },
        label = { context.getString(R.string.duration_minutes, it) },
        range = 10..120 step 5
    )
}

@Composable
private fun AutoPullDurationDialog(viewModel: EmergencyBrakeFeatureSettingsViewModel = viewModel()) {
    DurationPickerDialog(
        titleText = stringResource(id = R.string.feature_brake_autoPull_duration),
        initialMinutes = viewModel.autoPullDuration.collectAsState().value,
        onValueSelected = { viewModel.setAutoPullDuration(it) },
        onDismissRequest = { viewModel.setVisibilityOfDialog(EmergencyBrakeDialog.NONE) },
    )
}
