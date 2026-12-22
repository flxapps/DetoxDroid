package com.flx_apps.digitaldetox.ui.widgets.apps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material3.Badge
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.ui.widgets.AppIcon

@Composable
fun AppSelectionListItem(
    packageName: String,
    appName: String,
    appCategory: String,
    /** A package without a launcher icon, one of the system's own parts; the badge says so. */
    isBackgroundApp: Boolean,
    checked: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    rowClickTogglesSelection: Boolean = true,
    highlighted: Boolean = false,
    showAppIcon: Boolean = true,
    showTags: Boolean = true,
    supportingText: String? = null,
    headlineTrailingContent: (@Composable RowScope.() -> Unit)? = null,
    extraLeadingContent: (@Composable RowScope.() -> Unit)? = null,
    extraTrailingContent: (@Composable RowScope.() -> Unit)? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    ListItem(
        // a row that toggles is one checkbox to a screen reader, named by the app, rather than a
        // row and then a box of its own with no name
        modifier = modifier.then(
            if (rowClickTogglesSelection) {
                Modifier.toggleable(
                    value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange
                )
            } else {
                Modifier
            }
        ),
        colors = ListItemDefaults.colors(
            containerColor = if (highlighted) {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
            } else {
                Color.Transparent
            }
        ),
        headlineContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = appName,
                    modifier = Modifier.fillMaxWidth(if (headlineTrailingContent != null) 0.85f else 1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                headlineTrailingContent?.invoke(this)
            }
        },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (supportingText != null) {
                    Text(
                        text = supportingText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                // only tags that tell apps apart: "user app" and the "other" category would sit on
                // nearly every row
                val showCategory = appCategory.isNotBlank() &&
                        appCategory != stringResource(id = R.string.appCategories_other)
                if (showTags && (isBackgroundApp || showCategory)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (isBackgroundApp) {
                            Badge(containerColor = MaterialTheme.colorScheme.secondary) {
                                Text(
                                    text = stringResource(id = R.string.appList_badge_system),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                        if (showCategory) {
                            Badge(containerColor = MaterialTheme.colorScheme.secondary) {
                                Text(text = appCategory, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        trailingContent = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                extraTrailingContent?.invoke(this)
                Checkbox(
                    enabled = enabled,
                    checked = checked,
                    onCheckedChange = if (rowClickTogglesSelection) null else onCheckedChange,
                    modifier = if (rowClickTogglesSelection) {
                        Modifier
                    } else {
                        Modifier.semantics { contentDescription = appName }
                    }
                )
            }
        },
        leadingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                extraLeadingContent?.invoke(this)
                if (showAppIcon) {
                    AppIcon(packageName = packageName, size = 48.dp) {
                        Icon(
                            imageVector = Icons.Default.CheckBoxOutlineBlank,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp)
                        )
                    }
                } else if (extraLeadingContent == null) {
                    Icon(
                        imageVector = Icons.Default.CheckBoxOutlineBlank,
                        contentDescription = null,
                        modifier = Modifier.size(48.dp)
                    )
                }
            }
        }
    )
}
