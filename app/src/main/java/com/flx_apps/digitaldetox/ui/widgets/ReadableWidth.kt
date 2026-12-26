package com.flx_apps.digitaldetox.ui.widgets

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The widest a screen's content gets. On a tablet, a foldable or a phone in landscape a sentence
 * running across the whole window is hard to follow and a card turns into a strip.
 */
private val ReadableWidth = 640.dp

/**
 * The padding on either side of a list that keeps its content at [ReadableWidth] at most, centred
 * in the window. It goes into the list's content padding rather than onto the list, so the list
 * still spans the window and scrolls from anywhere in it.
 */
@Composable
fun readableSidePadding(): Dp {
    val windowWidth = LocalConfiguration.current.screenWidthDp.dp
    return ((windowWidth - ReadableWidth) / 2).coerceAtLeast(0.dp)
}
