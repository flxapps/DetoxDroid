package com.flx_apps.digitaldetox.ui.widgets

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.ui.theme.AppearanceSettings.ThemeMode

/** What a segment needs next to its label: the icon, the gap after it, and its two borders. */
@OptIn(ExperimentalMaterial3Api::class)
internal val SEGMENT_EXTRA_WIDTH = SegmentedButtonDefaults.IconSize + 8.dp + 2.dp

/**
 * Light, dark, or whatever the system says, as three segments in one row. A segment cuts off a
 * label that is too wide for it, so where one is (large font, small screen), the options are
 * chips that wrap instead.
 */
@Composable
fun ThemeModeSelector(
    mode: ThemeMode, onModeSelected: (ThemeMode) -> Unit, modifier: Modifier = Modifier
) {
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelLarge
    val widestLabel = ThemeMode.entries.maxOf { option ->
        textMeasurer.measure(
            text = stringResource(id = option.labelRes), style = labelStyle, maxLines = 1
        ).size.width
    }
    // a Layout rather than a BoxWithConstraints: list items ask for intrinsic sizes, which that
    // one can't answer. Only the variant that fits is measured and placed.
    Layout(
        contents = listOf(
            { ThemeModeSegments(mode = mode, onModeSelected = onModeSelected) },
            { ThemeModeChips(mode = mode, onModeSelected = onModeSelected) }
        ),
        modifier = modifier.fillMaxWidth()
    ) { (segments, chips), constraints ->
        val segmentWidth = widestLabel + SEGMENT_EXTRA_WIDTH.toPx()
        val segmentsFit = segmentWidth * ThemeMode.entries.size <= constraints.maxWidth
        val selector = (if (segmentsFit) segments else chips).first()
            .measure(constraints.copy(minWidth = 0, minHeight = 0))
        layout(
            constraints.constrainWidth(selector.width), constraints.constrainHeight(selector.height)
        ) {
            selector.placeRelative(0, 0)
        }
    }
}

@Composable
private fun ThemeModeChips(mode: ThemeMode, onModeSelected: (ThemeMode) -> Unit) {
    ChipFlowRow {
        ThemeMode.entries.forEach { option ->
            OptionChip(
                label = stringResource(id = option.labelRes),
                selected = option == mode,
                onClick = { onModeSelected(option) }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThemeModeSegments(mode: ThemeMode, onModeSelected: (ThemeMode) -> Unit) {
    val options = ThemeMode.entries
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == mode,
                onClick = { onModeSelected(option) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                icon = {
                    SegmentedButtonDefaults.Icon(active = option == mode) {
                        Icon(
                            imageVector = option.icon,
                            contentDescription = null,
                            modifier = Modifier.size(SegmentedButtonDefaults.IconSize)
                        )
                    }
                }
            ) {
                Text(stringResource(id = option.labelRes), maxLines = 1)
            }
        }
    }
}

@get:StringRes
val ThemeMode.labelRes: Int
    get() = when (this) {
        ThemeMode.SYSTEM -> R.string.about_theme_system
        ThemeMode.LIGHT -> R.string.about_theme_light
        ThemeMode.DARK -> R.string.about_theme_dark
    }

private val ThemeMode.icon: ImageVector
    get() = when (this) {
        ThemeMode.SYSTEM -> Icons.Default.BrightnessAuto
        ThemeMode.LIGHT -> Icons.Default.LightMode
        ThemeMode.DARK -> Icons.Default.DarkMode
    }
