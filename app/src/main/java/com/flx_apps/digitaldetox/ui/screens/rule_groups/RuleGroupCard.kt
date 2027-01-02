package com.flx_apps.digitaldetox.ui.screens.rule_groups

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.features.EmergencyBrakeFeature
import com.flx_apps.digitaldetox.rules.GroupBudgets
import com.flx_apps.digitaldetox.rules.RuleGroup
import com.flx_apps.digitaldetox.rules.RuleGroups
import com.flx_apps.digitaldetox.rules.Step
import com.flx_apps.digitaldetox.ui.screens.nav_host.NavViewModel
import com.flx_apps.digitaldetox.ui.screens.nav_host.NavigationRoutes
import com.flx_apps.digitaldetox.ui.screens.schedule.rememberCurrentMinute
import com.flx_apps.digitaldetox.ui.theme.brandTone
import com.flx_apps.digitaldetox.ui.widgets.AppIcon
import com.flx_apps.digitaldetox.websites.Websites

/** How many app icons a card shows before the rest become "+3". */
private const val CARD_APP_ICONS = 4

/**
 * The home screen's groups: a heading with the way to a new group, then a card per group with
 * what it is doing right now. Without any group it says what one is for.
 */
@Composable
fun RuleGroupsSection(navViewModel: NavViewModel = NavViewModel.navViewModel()) {
    val groupsChanged by RuleGroups.changes.collectAsState()
    val groups = remember(groupsChanged) { RuleGroups.all }
    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 4.dp)
        ) {
            Text(
                text = stringResource(id = R.string.ruleGroups_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 4.dp)
            )
            TextButton(onClick = { navViewModel.openRoute(NavigationRoutes.NewRuleGroup()) }) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize)
                )
                Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                Text(text = stringResource(id = R.string.ruleGroups_new))
            }
        }
        if (groups.isEmpty()) {
            EmptyGroupsCard(onNewGroup = { navViewModel.openRoute(NavigationRoutes.NewRuleGroup()) })
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                groups.forEach { group ->
                    // a group is one instance edited in place, so the card is keyed on the
                    // change count as well, or an edit would leave it as it was
                    key(group.id, groupsChanged) {
                        RuleGroupCard(
                            group = group,
                            onClick = { navViewModel.openRoute(NavigationRoutes.RuleGroup(group.id)) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyGroupsCard(onNewGroup: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Text(
                text = stringResource(id = R.string.ruleGroups_empty_title),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = stringResource(id = R.string.ruleGroups_empty_message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp, bottom = 16.dp)
            )
            Button(onClick = onNewGroup) {
                Text(text = stringResource(id = R.string.ruleGroups_new))
            }
        }
    }
}

/**
 * One group on the home screen: its name and what it is doing now, the apps and websites it
 * covers, and, with a budget, how much of it is used.
 */
@Composable
fun RuleGroupCard(group: RuleGroup, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val now = rememberCurrentMinute()
    val brakeToken by EmergencyBrakeFeature.stateToken.collectAsState()
    val status = remember(group, now, brakeToken) { GroupStatus.of(context, group, now) }
    // in words rather than icons: a list of colorful app icons per card makes the home loud
    val scopeText = remember(group.appExceptions, group.appExceptionListType, group.websiteListType) {
        GroupTexts.scope(context, group)?.first ?: context.getString(R.string.ruleGroups_scope_nothingYet)
    }
    val scheduleText = remember(group.scheduleRules) {
        GroupTexts.scheduleShort(context, group.scheduleRules)
    }
    // a group that is off fades its bar and icons; the text keeps its contrast, and the status
    // chip says "Off"
    val graphicsAlpha = if (group.isEnabled) 1f else 0.5f
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // the status goes below the name where both do not fit next to each other
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = GroupTexts.name(context, group),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (group.isEnabled) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .align(Alignment.CenterVertically)
                )
                StatusChip(status, modifier = Modifier.align(Alignment.CenterVertically))
            }
            Text(
                text = scopeText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            val usedMs = if (group.hasBudget) remember(group, now) { GroupBudgets.usedMs(group) } else 0L
            if (group.hasBudget) {
                BudgetBar(
                    fraction = (usedMs.toFloat() / group.budgetMs).coerceIn(0f, 1f),
                    modifier = Modifier.alpha(graphicsAlpha)
                )
            }
            // what the group does, the budget line and when it counts, on one line: the schedule
            // takes what the budget leaves, and goes below where it would need more than two lines
            // there or its longest word does not fit
            val textMeasurer = rememberTextMeasurer()
            val scheduleStyle = MaterialTheme.typography.bodySmall
            Layout(
                content = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StepIcons(group = group, modifier = Modifier.alpha(graphicsAlpha))
                        if (group.hasBudget) {
                            Text(
                                text = stringResource(
                                    id = R.string.ruleGroups_card_usedOf,
                                    GroupTexts.duration(context, usedMs.coerceAtMost(group.budgetMs)),
                                    GroupTexts.duration(context, group.budgetMs)
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                    }
                    Text(
                        text = scheduleText,
                        style = scheduleStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.End
                    )
                },
                modifier = Modifier.fillMaxWidth()
            ) { (budgetMeasurable, scheduleMeasurable), constraints ->
                val width = constraints.maxWidth
                val budget = budgetMeasurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                val widthBeside = (width - budget.width - 12.dp.roundToPx()).coerceAtLeast(0)
                val fitsBeside =
                    scheduleMeasurable.minIntrinsicWidth(Constraints.Infinity) <= widthBeside &&
                        textMeasurer.measure(
                            text = scheduleText,
                            style = scheduleStyle,
                            constraints = Constraints.fixedWidth(widthBeside)
                        ).lineCount <= 2
                val schedule = scheduleMeasurable.measure(
                    Constraints.fixedWidth(if (fitsBeside) widthBeside else width)
                )
                if (fitsBeside) {
                    val height = maxOf(budget.height, schedule.height)
                    layout(width, height) {
                        budget.placeRelative(0, (height - budget.height) / 2)
                        schedule.placeRelative(width - widthBeside, (height - schedule.height) / 2)
                    }
                } else {
                    layout(width, budget.height + schedule.height) {
                        budget.placeRelative(0, 0)
                        schedule.placeRelative(0, budget.height)
                    }
                }
            }
        }
    }
}

/**
 * The steps the group runs, as small icons in the order they take hold. A lock or wait that
 * cannot reach the group's apps (a group of all apps but a few) is left out, as it does nothing.
 */
@Composable
private fun StepIcons(group: RuleGroup, modifier: Modifier = Modifier) {
    val steps = remember(group.steps, group.canHoldBackApps) {
        group.steps.filter { it != Step.LOCK && it != Step.WAIT || group.canHoldBackApps }
    }
    if (steps.isEmpty()) return
    val description = GroupTexts.joinNatural(steps.map { stringResource(id = it.titleRes) })
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier.clearAndSetSemantics { contentDescription = description }
    ) {
        steps.forEach { step ->
            Icon(
                imageVector = step.icon,
                contentDescription = null,
                tint = brandTone(step.colorRes).content,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun StatusChip(status: GroupStatus, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val tone = status.colorRes?.let { brandTone(it) }
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = when {
            tone != null -> tone.container
            status.strong -> colors.primaryContainer
            else -> colors.surfaceContainerHighest
        },
        contentColor = when {
            tone != null -> tone.content
            status.strong -> colors.onPrimaryContainer
            else -> colors.onSurfaceVariant
        },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        ) {
            status.icon?.let {
                Icon(imageVector = it, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(5.dp))
            }
            Text(text = status.text, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

/**
 * The first few of a group's apps as icons, then a chip for the websites and one for the rest. A
 * group of all apps but a few shows what it leaves out, marked as such. Used on the group's own
 * screen; the home cards say it in words.
 */
@Composable
internal fun ScopeIcons(apps: List<String>, websites: List<String>, allApps: Boolean) {
    val context = LocalContext.current
    val shownApps = apps.take(CARD_APP_ICONS)
    val more = apps.size - shownApps.size
    if (apps.isEmpty() && websites.isEmpty()) {
        Text(
            text = stringResource(
                id = if (allApps) R.string.ruleGroups_scope_allApps else R.string.ruleGroups_scope_nothingYet
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (allApps) {
            SmallChip(text = stringResource(id = R.string.ruleGroups_card_allExcept), icon = Icons.Outlined.Apps)
        }
        shownApps.forEach { packageName ->
            AppIcon(
                packageName = packageName,
                size = 30.dp,
                modifier = Modifier.clip(RoundedCornerShape(9.dp))
            )
        }
        if (websites.isNotEmpty()) {
            SmallChip(
                text = if (websites.size == 1) {
                    Websites.displayName(context, websites.first())
                } else {
                    websites.size.toString()
                },
                icon = Icons.Default.Language
            )
        }
        if (more > 0) SmallChip(text = "+$more")
    }
}

@Composable
private fun SmallChip(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector? = null) {
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        // a floor, not a fixed height: at large font sizes the label needs more
        modifier = Modifier.heightIn(min = 30.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 9.dp)
        ) {
            icon?.let {
                Icon(imageVector = it, contentDescription = null, modifier = Modifier.size(13.dp))
                Spacer(modifier = Modifier.width(5.dp))
            }
            Text(text = text, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

/** A thin rounded bar filled to [fraction]. */
@Composable
fun BudgetBar(fraction: Float, modifier: Modifier = Modifier, height: androidx.compose.ui.unit.Dp = 8.dp) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction)
                .fillMaxHeight()
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary)
        )
    }
}
