package com.flx_apps.digitaldetox.ui.screens.app_exceptions

import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.feature_types.AppExceptionListType
import com.flx_apps.digitaldetox.ui.screens.feature.LocalSettingsLocked
import com.flx_apps.digitaldetox.ui.screens.feature.commitment_password.PasswordLockGate
import com.flx_apps.digitaldetox.ui.screens.feature.commitment_password.SettingsLockBannerIfNeeded
import com.flx_apps.digitaldetox.ui.widgets.AppBarBackButton
import com.flx_apps.digitaldetox.ui.widgets.IconCard
import com.flx_apps.digitaldetox.ui.widgets.OptionsRow
import com.flx_apps.digitaldetox.ui.widgets.apps.AppFilterSheet
import com.flx_apps.digitaldetox.ui.widgets.apps.AppTypeFilter
import com.flx_apps.digitaldetox.ui.widgets.apps.AppListTab
import com.flx_apps.digitaldetox.ui.widgets.apps.AppListTabSelector
import com.flx_apps.digitaldetox.ui.widgets.apps.AppListSectionHeader
import com.flx_apps.digitaldetox.ui.widgets.apps.AppSelectionListItem
import com.flx_apps.digitaldetox.ui.widgets.apps.AppSelectionTopBar
import com.flx_apps.digitaldetox.ui.widgets.readableSidePadding

/**
 * This screen allows the user to manage the apps and websites of a group (or of a feature that
 * still has a list of its own, see [com.flx_apps.digitaldetox.rules.RuleOwners]).
 *
 * It displays all installed apps and lets the user decide whether the group should cover all
 * apps except selected ones, or only selected ones.
 * @param featureId the id of the group or feature whose list it is
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManageAppExceptionsScreen(
    featureId: String,
    appExceptionsViewModel: AppExceptionsViewModel = AppExceptionsViewModel.withFeatureId(featureId),
) {
    // saved with the screen, as the query in the view model is: a rotation must not hide the bar
    // and leave the list filtered with nothing saying why
    var showSearchBar by rememberSaveable { mutableStateOf(false) }
    var listTab by rememberSaveable { mutableStateOf(AppListTab.APPS) }
    PasswordLockGate(featureId = featureId, showBanner = false) {
        val settingsLocked = LocalSettingsLocked.current
        Scaffold(topBar = {
            AppSelectionTopBar(
                title = stringResource(id = R.string.feature_settings_exceptions),
                showSearchBar = showSearchBar,
                searchQuery = appExceptionsViewModel.query.value,
                onSearchQueryChange = { query ->
                    appExceptionsViewModel.filterApps(query)
                },
                onToggleSearch = {
                    showSearchBar = !showSearchBar
                    if (!showSearchBar) {
                        appExceptionsViewModel.filterApps("")
                    }
                },
                navigationIcon = { AppBarBackButton() },
                searchContentDescription = stringResource(id = R.string.action_search),
                closeSearchContentDescription = stringResource(id = R.string.action_search_close),
                // the filters are about apps: system or not, and the app's category
                onOpenFilters = if (listTab == AppListTab.APPS) {
                    { appExceptionsViewModel.setShowListSettingsSheet(true) }
                } else null,
                filtersEnabled = !settingsLocked,
                filtersContentDescription = stringResource(id = R.string.action_filter),
            )
        }) {
            if (appExceptionsViewModel.showListSettingsSheet.collectAsState().value) {
                AppExceptionsListSettingsSheet()
            }
            Column(modifier = Modifier.padding(paddingValues = it)) {
                SettingsLockBannerIfNeeded(featureId = featureId)
                InstalledAppsList(
                    settingsLocked = settingsLocked,
                    listTab = listTab,
                    onListTabSelected = { listTab = it }
                )
            }
        }
    }
}

/**
 * Displays the list of installed apps so the user can select apps for the current scope mode, and
 * on its second half the websites (see [websiteSections]).
 *
 * Selected apps float to the top in their own section (same pattern as the minimal-launcher
 * widget configurator), so the feature's effective scope is visible at a glance. Because rows
 * keep their key across sections, toggling one animates it to its new place.
 *
 * The switch between apps and websites sticks to the top, so the other half is never more than a
 * tap away. Under it each half has its own scope card, as apps and websites each have a list type
 * of their own; the card scrolls away with the list.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun InstalledAppsList(
    settingsLocked: Boolean,
    listTab: AppListTab,
    onListTabSelected: (AppListTab) -> Unit,
    appExceptionsViewModel: AppExceptionsViewModel = viewModel()
) {
    val appExceptions = appExceptionsViewModel.appExceptionItems.collectAsState().value
    val sites = appExceptionsViewModel.sites.collectAsState().value
    val collections = appExceptionsViewModel.collections.collectAsState().value
    val browsers = appExceptionsViewModel.browsers.collectAsState().value
    val uncoveredUnreadable =
        appExceptionsViewModel.uncoveredUnreadableBrowsers.collectAsState().value
    val websitesInBrowsers = WebsitesInBrowsers(
        readable = browsers?.readable.orEmpty().mapTo(mutableSetOf()) { it.packageName },
        unreadable = browsers?.unreadable.orEmpty().mapTo(mutableSetOf()) { it.packageName },
        appListType = appExceptionsViewModel.exceptionListType.collectAsState().value,
        websiteListType = appExceptionsViewModel.websiteListType.collectAsState().value,
        websiteCount = appExceptionsViewModel.selectedWebsiteCount.collectAsState().value,
    )
    val context = LocalContext.current
    val advancedListed = collections.any { it.collection.advanced && it.checked }
    var advancedExpanded by rememberSaveable { mutableStateOf(advancedListed) }
    // a collection in the list is never out of sight, also when "Copy from…" brought it in
    LaunchedEffect(advancedListed) { if (advancedListed) advancedExpanded = true }
    LazyColumn(contentPadding = PaddingValues(horizontal = readableSidePadding())) {
        // the switch sits on the screen's background, so the list scrolling under it as it sticks
        // does not show through
        stickyHeader(key = "listTab") {
            Surface(color = MaterialTheme.colorScheme.background) {
                AppListTabSelector(
                    selected = listTab,
                    onSelected = onListTabSelected,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    counts = mapOf(
                        AppListTab.APPS to
                                appExceptionsViewModel.selectedAppCount.collectAsState().value,
                        AppListTab.WEBSITES to websitesInBrowsers.websiteCount,
                    )
                )
            }
        }
        when (listTab) {
            AppListTab.APPS -> {
                // until the apps are in, nobody knows how many are selected, and the card needs that
                // to ask before a switch of the type turns the selection into its opposite
                if (appExceptions != null) {
                    item(key = "appListType") { AppsListTypeCard(settingsLocked = settingsLocked) }
                }
                appSections(appExceptions, settingsLocked, websitesInBrowsers)
            }

            AppListTab.WEBSITES -> {
                item(key = "websiteListType") {
                    WebsitesListTypeCard(
                        settingsLocked = settingsLocked,
                        onShowApps = { onListTabSelected(AppListTab.APPS) }
                    )
                }
                websiteSections(
                    sites = sites,
                    collections = collections,
                    browsers = browsers,
                    // with every website covered, a browser DetoxDroid cannot read is a way around
                    // it, unless the browser itself is covered as an app
                    uncoveredBrowsers = if (
                        websitesInBrowsers.websiteListType == AppExceptionListType.NOT_LIST
                    ) uncoveredUnreadable else emptyList(),
                    onShowApps = { onListTabSelected(AppListTab.APPS) },
                    query = appExceptionsViewModel.query.value,
                    collectionTitle = { context.getString(it.title) },
                    settingsLocked = settingsLocked,
                    listType = websitesInBrowsers.websiteListType,
                    advancedExpanded = advancedExpanded,
                    onToggleAdvanced = { advancedExpanded = !advancedExpanded },
                    onAddWebsite = appExceptionsViewModel::addWebsite,
                    onToggleWebsite = appExceptionsViewModel::toggleWebsite,
                    copyButton = { CopyExceptionsFromButton(settingsLocked = settingsLocked) },
                )
            }
        }
    }
}

/** The app half of the list: the selected apps, then all the others. */
private fun LazyListScope.appSections(
    appExceptions: List<AppExceptionItem>?,
    settingsLocked: Boolean,
    websitesInBrowsers: WebsitesInBrowsers,
) {
    if (appExceptions == null) {
        item(key = "loading") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(modifier = Modifier.size(32.dp))
            }
        }
        return
    }
    val (selected, available) = appExceptions.partition { it.isException }
    item(key = "selectedHeader") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppListSectionHeader(stringResource(id = R.string.appList_section_selected))
            CopyExceptionsFromButton(settingsLocked = settingsLocked)
        }
    }
    if (selected.isEmpty()) {
        item(key = "selectedEmpty") {
            Text(
                text = stringResource(id = R.string.appList_selected_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }
    } else {
        items(selected, key = { item -> item.appInfo.packageName }) { appException ->
            AppExceptionListItem(
                appException,
                supportingText = websitesInBrowsers.lineFor(appException),
                modifier = Modifier.animateItem()
            )
        }
    }
    item(key = "availableHeader") {
        AppListSectionHeader(stringResource(id = R.string.appList_section_available))
    }
    if (available.isEmpty()) {
        item(key = "availableEmpty") {
            Text(
                text = stringResource(id = R.string.feature_settings_exceptions_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }
    } else {
        items(available, key = { item -> item.appInfo.packageName }) { appException ->
            AppExceptionListItem(
                appException,
                supportingText = websitesInBrowsers.lineFor(appException),
                modifier = Modifier.animateItem()
            )
        }
    }
}

/**
 * "Copy from…" next to the "Selected apps" header: takes over another feature's app selection.
 * Only rendered when at least one other feature actually has apps selected.
 */
@Composable
private fun CopyExceptionsFromButton(
    settingsLocked: Boolean, viewModel: AppExceptionsViewModel = viewModel()
) {
    val copySources = viewModel.copySources.collectAsState().value
    if (copySources.isEmpty()) return
    var showDialog by remember { mutableStateOf(false) }

    OutlinedButton(
        onClick = { showDialog = true },
        enabled = !settingsLocked,
        modifier = Modifier
            .padding(end = 8.dp)
            .heightIn(min = 32.dp),
        contentPadding = PaddingValues(horizontal = 12.dp)
    ) {
        Icon(
            imageVector = Icons.Default.ContentCopy,
            contentDescription = null,
            modifier = Modifier.size(14.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = stringResource(id = R.string.feature_settings_exceptions_copyFrom),
            style = MaterialTheme.typography.labelMedium
        )
    }

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(stringResource(id = R.string.feature_settings_exceptions_copyFrom_dialogTitle)) },
            text = {
                Column {
                    Text(
                        text = stringResource(id = R.string.feature_settings_exceptions_copyFrom_dialogHint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    copySources.forEach { source ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.copyExceptionsFrom(source.featureId)
                                    showDialog = false
                                }
                                .padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(text = source.title)
                            Text(
                                text = pluralStringResource(
                                    id = R.plurals.feature_settings_exceptions_copyFrom_appCount,
                                    count = source.appCount, source.appCount
                                ).let { apps ->
                                    if (source.websiteCount > 0) {
                                        stringResource(
                                            id = R.string.feature_settings_exceptions_copyFrom_appAndWebsiteCount,
                                            apps,
                                            pluralStringResource(
                                                id = R.plurals.websites_count_sites,
                                                count = source.websiteCount, source.websiteCount
                                            )
                                        )
                                    } else {
                                        apps
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(stringResource(id = R.string.action_cancel))
                }
            }
        )
    }
}

/**
 * The scope card of the app half: which apps the feature covers. Features with both list types
 * offer the choice (settings icon); Disable Apps only explains its fixed scope (info icon).
 */
@Composable
private fun AppsListTypeCard(
    settingsLocked: Boolean, viewModel: AppExceptionsViewModel = viewModel()
) {
    val listType = viewModel.exceptionListType.collectAsState().value
    val count = viewModel.selectedAppCount.collectAsState().value
    val allowed = viewModel.scope.listTypes
    ListTypeCard(
        options = mapOf(
            R.string.feature_settings_exceptions_listType_notList to AppExceptionListType.NOT_LIST,
            R.string.feature_settings_exceptions_listType_onlyList to AppExceptionListType.ONLY_LIST
        ).filterValues { it in allowed },
        selected = listType,
        selectedCount = count,
        summary = appsSummary(listType, count),
        switchTexts = SwitchListTypeTexts(
            title = R.string.feature_settings_exceptions_switchListType_title,
            toNotList = pluralStringResource(
                R.plurals.feature_settings_exceptions_switchListType_toNotList, count, count
            ),
            toOnlyList = pluralStringResource(
                R.plurals.feature_settings_exceptions_switchListType_toOnlyList, count, count
            ),
        ),
        settingsLocked = settingsLocked,
        onSelect = viewModel::setExceptionListType,
    ) {
        // under "all apps except" a new app is covered anyway
        if (viewModel.canAddNewApps && listType == AppExceptionListType.ONLY_LIST) {
            NewAppsCheckbox(
                checked = viewModel.addsNewApps.collectAsState().value,
                enabled = !settingsLocked,
                onCheckedChange = viewModel::setAddsNewApps
            )
        }
    }
}

/**
 * Whether apps that are installed later join the list by themselves. To a screen reader the row
 * is the one checkbox, with both texts as its label.
 */
@Composable
private fun NewAppsCheckbox(checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .heightIn(min = 48.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange
            )
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(id = R.string.ruleGroups_newApps),
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = stringResource(id = R.string.ruleGroups_newApps_description),
                style = MaterialTheme.typography.bodyMedium
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            // the row fades while it can't be used, so the box keeps its colors
            colors = CheckboxDefaults.colors(
                disabledCheckedColor = MaterialTheme.colorScheme.primary,
                disabledUncheckedColor = MaterialTheme.colorScheme.onSurfaceVariant
            )
        )
    }
}

/**
 * The scope card of the website half: which websites the feature covers. While only the selected
 * ones count, it also names the browsers the app half covers, where every website counts anyway,
 * with a way over to them.
 */
@Composable
private fun WebsitesListTypeCard(
    settingsLocked: Boolean,
    onShowApps: () -> Unit,
    viewModel: AppExceptionsViewModel = viewModel()
) {
    val listType = viewModel.websiteListType.collectAsState().value
    val count = viewModel.selectedWebsiteCount.collectAsState().value
    val collections = viewModel.selectedCollectionCount.collectAsState().value
    val coveredBrowsers = viewModel.browsersCoveredAsApps.collectAsState().value
    ListTypeCard(
        options = mapOf(
            R.string.feature_settings_exceptions_listType_notList_websites to
                    AppExceptionListType.NOT_LIST,
            R.string.feature_settings_exceptions_listType_onlyList_websites to
                    AppExceptionListType.ONLY_LIST
        ).filterValues { it in viewModel.allowedWebsiteListTypes },
        selected = listType,
        selectedCount = count,
        summary = websitesSummary(listType, sites = count - collections, collections = collections),
        switchTexts = websiteCountPhrase(sites = count - collections, collections = collections).let {
            SwitchListTypeTexts(
                title = R.string.feature_settings_exceptions_switchListType_title_websites,
                toNotList = stringResource(
                    R.string.feature_settings_exceptions_switchListType_toNotList_websites, it
                ),
                toOnlyList = stringResource(
                    R.string.feature_settings_exceptions_switchListType_toOnlyList_websites, it
                ),
            )
        },
        settingsLocked = settingsLocked,
        onSelect = viewModel::setWebsiteListType,
    ) {
        if (listType == AppExceptionListType.ONLY_LIST && coveredBrowsers.isNotEmpty()) {
            Text(
                text = pluralStringResource(
                    id = R.plurals.websites_coveredBrowsers,
                    count = coveredBrowsers.size,
                    joinedNames(coveredBrowsers)
                ),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 8.dp)
            )
            TextButton(
                onClick = onShowApps,
                contentPadding = PaddingValues(horizontal = 0.dp)
            ) {
                Text(text = stringResource(id = R.string.websites_showApps))
            }
        }
    }
}

/** What [SwitchListTypeDialog] says, for the half of the list it is about and what is selected. */
private data class SwitchListTypeTexts(
    @StringRes val title: Int,
    val toNotList: String,
    val toOnlyList: String,
)

/**
 * The scope card of one half of the list: a title, the choice of list type where [options] holds
 * more than one, the [summary] of what is covered, and [extra] content below it.
 *
 * @param selectedCount How many entries are selected; switching the type asks first unless none.
 */
@Composable
private fun ListTypeCard(
    options: Map<Int, AppExceptionListType>,
    selected: AppExceptionListType,
    selectedCount: Int,
    summary: String,
    switchTexts: SwitchListTypeTexts,
    settingsLocked: Boolean,
    onSelect: (AppExceptionListType, Boolean) -> Unit,
    extra: @Composable ColumnScope.() -> Unit = {},
) {
    val choosable = options.size > 1
    var pendingListType by remember { mutableStateOf<AppExceptionListType?>(null) }

    IconCard(icon = if (choosable) Icons.Default.Settings else Icons.Default.Info) {
        Text(
            text = stringResource(id = R.string.feature_settings_exceptions_listType),
            style = MaterialTheme.typography.titleSmall
        )
        if (choosable) {
            OptionsRow(options = options, selectedOption = selected, onOptionSelected = {
                if (settingsLocked) return@OptionsRow
                val newType = it as AppExceptionListType
                if (newType == selected) return@OptionsRow
                // a non-empty selection changes meaning with the type: the entries the feature
                // was limited to become the ones it spares. Ask before carrying it over.
                if (selectedCount > 0) {
                    pendingListType = newType
                } else {
                    onSelect(newType, false)
                }
            })
        }
        Text(text = summary, modifier = Modifier.padding(top = 6.dp))
        extra()
    }

    pendingListType?.let { newType ->
        SwitchListTypeDialog(
            newType = newType,
            texts = switchTexts,
            onKeep = {
                onSelect(newType, false)
                pendingListType = null
            },
            onClear = {
                onSelect(newType, true)
                pendingListType = null
            },
            onDismiss = { pendingListType = null })
    }
}

/**
 * Says what switching the list type does to the entries already selected, and offers to switch
 * with them or with an empty list.
 */
@Composable
private fun SwitchListTypeDialog(
    newType: AppExceptionListType,
    texts: SwitchListTypeTexts,
    onKeep: () -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(id = texts.title)) },
        text = {
            Column {
                Text(
                    text = if (newType == AppExceptionListType.NOT_LIST) texts.toNotList
                    else texts.toOnlyList,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                listOf(
                    R.string.feature_settings_exceptions_switchListType_keep to onKeep,
                    R.string.feature_settings_exceptions_switchListType_clear to onClear
                ).forEach { (labelRes, onClick) ->
                    Text(
                        text = stringResource(id = labelRes),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onClick)
                            .padding(vertical = 12.dp)
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(id = R.string.action_cancel))
            }
        }
    )
}

/**
 * What the app half says about the websites inside a browser, see [lineFor]. On this half a
 * browser is an app; the websites it shows go by the other half, and by the browser where that
 * only counts the websites it lists.
 */
private data class WebsitesInBrowsers(
    val readable: Set<String>,
    val unreadable: Set<String>,
    val appListType: AppExceptionListType,
    val websiteListType: AppExceptionListType,
    val websiteCount: Int,
)

/**
 * The line under a browser on the app half that says on which of its websites the feature is
 * active, once websites matter to the feature at all. It follows the checkbox: a browser the
 * feature covers as an app has every website covered, unless the website half spares some.
 */
@Composable
private fun WebsitesInBrowsers.lineFor(item: AppExceptionItem): String? {
    val packageName = item.appInfo.packageName
    val sparesWebsites = websiteListType == AppExceptionListType.NOT_LIST
    if (websiteCount == 0 && !sparesWebsites) return null
    if (packageName in unreadable) {
        return stringResource(id = R.string.appList_browser_websites_unreadable)
    }
    if (packageName !in readable) return null
    val coveredAsApp = (appListType == AppExceptionListType.ONLY_LIST) == item.isException
    return stringResource(
        id = when {
            sparesWebsites && websiteCount > 0 -> R.string.appList_browser_websites_allExcept
            sparesWebsites || coveredAsApp -> R.string.appList_browser_websites_all
            else -> R.string.appList_browser_websites_only
        }
    )
}

/**
 * Displays an app exception item. It contains the app icon, name and a switch to toggle the
 * exception state.
 */
@Composable
fun AppExceptionListItem(
    item: AppExceptionItem,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    appExceptionsViewModel: AppExceptionsViewModel = viewModel()
) {
    val settingsLocked = LocalSettingsLocked.current
    AppSelectionListItem(
        packageName = item.appInfo.packageName,
        appName = item.appInfo.appName,
        appCategory = item.appInfo.appCategory,
        isBackgroundApp = !item.appInfo.hasLaunchIntent,
        checked = item.isException,
        modifier = modifier,
        enabled = !settingsLocked,
        supportingText = supportingText,
        onCheckedChange = {
            if (settingsLocked) return@AppSelectionListItem
            appExceptionsViewModel.toggleAppException(item.appInfo.packageName)
        })
}

/**
 * The [AppExceptionsListSettingsSheet] provides methods to filter the list by system/user apps and
 * by the app category. The sheet itself is the shared [AppFilterSheet].
 */
@Composable
fun AppExceptionsListSettingsSheet(
    viewModel: AppExceptionsViewModel = viewModel()
) {
    AppFilterSheet(
        appTypes = AppTypeFilter(
            launchable = viewModel.showLaunchableApps.collectAsState().value,
            background = viewModel.showBackgroundApps.collectAsState().value,
            onToggleLaunchable = { viewModel.toggleShowLaunchableApps() },
            onToggleBackground = { viewModel.toggleShowBackgroundApps() },
        ),
        categories = viewModel.selectedAppCategories.collectAsState().value,
        onToggleCategory = { viewModel.toggleAppCategory(it) },
        onDismiss = { viewModel.setShowListSettingsSheet(false) },
    )
}

/**
 * The line that says which apps a list covers, out of [count] selected: "Active only in 3
 * selected apps."
 */
@Composable
fun appsSummary(listType: AppExceptionListType, count: Int): String = when {
    listType == AppExceptionListType.ONLY_LIST -> pluralStringResource(
        id = R.plurals.feature_settings_exceptions_onlyListed, count = count, count
    )

    count == 0 -> stringResource(id = R.string.feature_settings_exceptions_allApps)
    else -> pluralStringResource(
        id = R.plurals.feature_settings_exceptions_notListed, count = count, count
    )
}

/**
 * The line that says which websites a list covers: "Active only on selected websites (2 websites,
 * 1 list)." A list counts apart from the sites, since one can hold thousands of them.
 */
@Composable
fun websitesSummary(listType: AppExceptionListType, sites: Int, collections: Int): String {
    val none = sites + collections == 0
    return when {
        listType == AppExceptionListType.ONLY_LIST && none ->
            stringResource(id = R.string.feature_settings_exceptions_noWebsites)

        listType == AppExceptionListType.ONLY_LIST -> stringResource(
            id = R.string.feature_settings_exceptions_onlyListed_websites,
            websiteCountPhrase(sites, collections)
        )

        none -> stringResource(id = R.string.feature_settings_exceptions_allWebsites)
        else -> stringResource(
            id = R.string.feature_settings_exceptions_notListed_websites,
            websiteCountPhrase(sites, collections)
        )
    }
}

/** "2 websites, 1 list": what the website half holds, each kind counted where there is one. */
@Composable
fun websiteCountPhrase(sites: Int, collections: Int): String = buildList {
    if (sites > 0) {
        add(pluralStringResource(id = R.plurals.websites_count_sites, count = sites, sites))
    }
    if (collections > 0) {
        add(
            pluralStringResource(
                id = R.plurals.websites_count_collections, count = collections, collections
            )
        )
    }
}.joinToString(", ")
