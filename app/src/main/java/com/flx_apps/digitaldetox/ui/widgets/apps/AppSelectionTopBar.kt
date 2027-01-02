package com.flx_apps.digitaldetox.ui.widgets.apps

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSelectionTopBar(
    title: String,
    showSearchBar: Boolean,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onToggleSearch: () -> Unit,
    navigationIcon: @Composable () -> Unit,
    searchContentDescription: String,
    closeSearchContentDescription: String,
    onOpenFilters: (() -> Unit)? = null,
    filtersEnabled: Boolean = true,
    filtersContentDescription: String = "",
    trailingActions: @Composable (RowScope.() -> Unit) = {},
) {
    // the bar has a fixed height, and a title that wraps at a large font size needs more than that
    var titleHeight by remember { mutableIntStateOf(0) }
    val barHeight = with(LocalDensity.current) { titleHeight.toDp() + 8.dp }
    TopAppBar(
        expandedHeight = maxOf(TopAppBarDefaults.TopAppBarExpandedHeight, barHeight),
        navigationIcon = navigationIcon,
        title = {
            AnimatedContent(targetState = showSearchBar, label = "ToggleSelectionSearchBar") {
                AnimatedVisibility(visible = it) {
                    // the keyboard comes up with the field: opening the search is asking to type
                    val focusRequester = remember { FocusRequester() }
                    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
                    SearchBar(
                        inputField = {
                            SearchBarDefaults.InputField(
                                modifier = Modifier.focusRequester(focusRequester),
                                query = searchQuery,
                                onQueryChange = onSearchQueryChange,
                                onSearch = {},
                                expanded = false,
                                onExpandedChange = {},
                                trailingIcon = {
                                    IconButton(onClick = onToggleSearch) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = closeSearchContentDescription
                                        )
                                    }
                                }
                            )
                        },
                        expanded = false,
                        onExpandedChange = {},
                    ) {}
                }
                AnimatedVisibility(visible = !it) {
                    Text(
                        text = title,
                        modifier = Modifier
                            .wrapContentHeight(unbounded = true)
                            .onSizeChanged { size -> titleHeight = size.height }
                    )
                }
            }
        },
        actions = {
            AnimatedContent(targetState = showSearchBar, label = "ToggleSelectionSearchAction") {
                AnimatedVisibility(visible = !it) {
                    IconButton(onClick = onToggleSearch) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = searchContentDescription
                        )
                    }
                }
            }
            if (onOpenFilters != null) {
                IconButton(enabled = filtersEnabled, onClick = onOpenFilters) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = filtersContentDescription
                    )
                }
            }
            trailingActions()
        }
    )
}
