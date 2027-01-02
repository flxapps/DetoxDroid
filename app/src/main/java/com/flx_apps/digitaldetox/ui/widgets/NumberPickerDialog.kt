package com.flx_apps.digitaldetox.ui.widgets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import com.chargemap.compose.numberpicker.NumberPicker
import com.flx_apps.digitaldetox.R
import kotlin.math.roundToInt

/**
 * A dialog that displays a number picker. It is basically just a wrapper for [AlertDialog] and
 * reduces some boilerplate. The number picker is provided by the [NumberPicker] library.
 * @param titleText The title of the dialog.
 * @param initialValue The initial value of the number picker.
 * @param range The range of the number picker.
 * @param label A function that converts the number picker value to a string.
 * @param onValueSelected A callback that is called when the user selects a value.
 * @param onDismissRequest A callback that is called when the user dismisses the dialog.
 * @see NumberPicker
 * @see AlertDialog
 */
@Composable
fun NumberPickerDialog(
    titleText: String = "Number Picker",
    initialValue: Int,
    range: Iterable<Int> = 0..100,
    label: (Int) -> String = { it.toString() },
    onValueSelected: (Int) -> Unit,
    onDismissRequest: () -> Unit = {}
) {
    // remembered so a recomposition of the caller (or a config change) cannot reset the value
    // the user has already scrolled to
    var pickerValue by rememberSaveable { mutableIntStateOf(initialValue) }
    AlertDialog(onDismissRequest = onDismissRequest, title = {
        Text(text = titleText)
    }, confirmButton = {
        TextButton(onClick = {
            onValueSelected(pickerValue)
            onDismissRequest()
        }) {
            Text(text = stringResource(id = R.string.action_save))
        }
    }, dismissButton = {
        TextButton(onClick = onDismissRequest) {
            Text(text = stringResource(id = R.string.action_cancel))
        }
    }, text = {
        Row(horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
            NumberPicker(
                modifier = Modifier.pickerSemantics(
                    title = titleText, value = pickerValue, range = range, stateText = label
                ) { pickerValue = it },
                value = pickerValue, onValueChange = {
                    pickerValue = it
                }, range = range, label = label, dividersColor = MaterialTheme.colorScheme.onSurface,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
            )
        }
    })
}

/**
 * Lets a screen reader use a [NumberPicker], which on its own only knows drags: TalkBack would read
 * the three numbers in view as loose text and could not change any of them. With this the picker
 * is one adjustable control that says [title] and the [stateText] of [value], and steps through
 * [range] with a swipe up or down, or the volume keys.
 */
internal fun Modifier.pickerSemantics(
    title: String,
    value: Int,
    range: Iterable<Int>,
    stateText: (Int) -> String,
    onPick: (Int) -> Unit,
): Modifier = composed {
    val choices = remember(range) { range.toList() }
    clearAndSetSemantics {
        if (choices.isEmpty()) return@clearAndSetSemantics
        contentDescription = title
        stateDescription = stateText(value)
        val lastIndex = choices.lastIndex.toFloat()
        val current = choices.indexOf(value).coerceAtLeast(0)
        progressBarRangeInfo = ProgressBarRangeInfo(
            current = current.toFloat(),
            range = 0f..lastIndex,
            // the values between the ends, so that one step of the screen reader is one value
            steps = (choices.size - 2).coerceAtLeast(0)
        )
        setProgress { target ->
            // with no value between the ends the screen reader steps by a twentieth of the range,
            // which rounds back to where it was: any step moves on by at least one value
            val index = when {
                target > current -> maxOf(target.roundToInt(), current + 1)
                target < current -> minOf(target.roundToInt(), current - 1)
                else -> current
            }
            onPick(choices[index.coerceIn(0, choices.lastIndex)])
            true
        }
    }
}
