package com.flx_apps.digitaldetox.ui.screens.usage_stats

import android.content.Context
import android.text.format.DateUtils
import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.ui.screens.schedule.hourLabel
import com.flx_apps.digitaldetox.ui.screens.schedule.orderedWeekDays
import com.flx_apps.digitaldetox.util.clockText
import com.flx_apps.digitaldetox.util.formatDurationMsCompact
import com.flx_apps.digitaldetox.util.formatDurationMsShort
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

private val ChartColorResources = listOf(
    R.color.pink, R.color.orange, R.color.yellow,
    R.color.green, R.color.blue, R.color.purple
)

@Composable
fun chartColor(index: Int): Color =
    colorResource(id = ChartColorResources[index % ChartColorResources.size])

/**
 * Draws [textLayout] in a rounded tooltip bubble whose bottom edge sits just above [anchorTopY],
 * horizontally centered on [anchorX] but clamped to the canvas bounds.
 */
private fun DrawScope.drawTooltip(
    textLayout: TextLayoutResult, anchorX: Float, anchorTopY: Float, backgroundColor: Color
) {
    val bgPadding = 4.dp.toPx()
    val x = (anchorX - textLayout.size.width / 2f)
        .coerceIn(bgPadding, (size.width - textLayout.size.width - bgPadding).coerceAtLeast(bgPadding))
    val y = anchorTopY - textLayout.size.height - 4.dp.toPx()
    drawRoundRect(
        color = backgroundColor,
        topLeft = Offset(x - bgPadding, y - bgPadding),
        size = Size(
            textLayout.size.width + bgPadding * 2, textLayout.size.height + bgPadding * 2
        ),
        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
    )
    drawText(textLayout, topLeft = Offset(x, y))
}

/** Returns the bar slot index at [tapX], or -1 if the tap is outside the chart area. */
/** One value of a chart the way a screen reader says it: "Monday: 2 h 10 min". */
private fun spokenEntry(context: Context, label: String, value: String): String =
    context.getString(R.string.chart_spokenEntry, label, value)

/** What a chart drawn on a canvas shows, said in words for a screen reader, which sees nothing. */
private fun Modifier.spokenChart(entries: List<String>): Modifier =
    semantics { contentDescription = entries.joinToString(", ") }

/** A day as a screen reader names it: "Tuesday, December 22". */
private fun spokenDay(context: Context, date: LocalDate): String = DateUtils.formatDateTime(
    context,
    date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(),
    DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_YEAR
)

private fun barIndexAt(tapX: Float, chartLeft: Float, slotWidth: Float, barCount: Int): Int {
    if (slotWidth <= 0f) return -1
    val index = floor((tapX - chartLeft) / slotWidth).toInt()
    return if (index in 0 until barCount) index else -1
}

@Composable
fun ByDayBarChart(
    dailyUsage: List<DailyUsage>,
    selectedDay: LocalDate?,
    onDaySelected: (LocalDate?) -> Unit = {}
) {
    val context = LocalContext.current
    if (dailyUsage.size < 2) return

    val gridStepMs = gridStepMs(dailyUsage.maxOf { it.totalTimeMs })
    val maxValue = (gridStepMs * GRID_LINES).toFloat()
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(
        textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    val barColor = colorResource(id = R.color.blue)
    val accentColor = MaterialTheme.colorScheme.primary
    val surfaceVariant = MaterialTheme.colorScheme.surfaceVariant
    val tooltipStyle = MaterialTheme.typography.labelSmall.copy(
        color = MaterialTheme.colorScheme.inverseOnSurface
    )
    val tooltipBgColor = MaterialTheme.colorScheme.inverseSurface

    val gridLabels = (0..GRID_LINES).map { i ->
        val gridMs = gridStepMs * (GRID_LINES - i)
        if (gridMs < HOUR_MS) formatDurationMsShort(context, gridMs)
        else formatDurationMsCompact(context, gridMs)
    }
    // As wide as the widest label at the phone's font size, so none runs into the first bar.
    val gutter = with(LocalDensity.current) {
        (gridLabels.maxOf { textMeasurer.measure(it, labelStyle).size.width }.toDp() + 6.dp)
            .coerceAtLeast(BY_DAY_MIN_GUTTER)
    }

    // The days' axis labels, the preferred ones first: their names, or the letters where those are
    // too wide. Long ranges have the day of the month.
    val dayLabels = remember(dailyUsage) {
        (if (dailyUsage.size > 14) listOf("d") else listOf("E", "EEEEE")).map { pattern ->
            val formatter = DateTimeFormatter.ofPattern(pattern, Locale.getDefault())
            dailyUsage.map { it.date.format(formatter) }
        }
    }

    Box {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .pointerInput(dailyUsage, selectedDay, gutter) {
                    detectTapGestures { tapOffset ->
                        val chartLeft = gutter.toPx()
                        val chartWidth = size.width - chartLeft - 8.dp.toPx()
                        val index = barIndexAt(
                            tapOffset.x, chartLeft, chartWidth / dailyUsage.size, dailyUsage.size
                        )
                        val tappedDay = dailyUsage.getOrNull(index)?.date
                        onDaySelected(if (tappedDay == selectedDay) null else tappedDay)
                    }
                }
        ) {
            val chartLeft = gutter.toPx()
            val chartBottom = size.height - 32.dp.toPx()
            val chartTop = 12.dp.toPx()
            val chartRight = size.width - 8.dp.toPx()
            val chartWidth = chartRight - chartLeft
            val chartHeight = chartBottom - chartTop

            for (i in 0..GRID_LINES) {
                val y = chartTop + (chartHeight * i / GRID_LINES)
                drawLine(
                    color = surfaceVariant,
                    start = Offset(chartLeft, y),
                    end = Offset(chartRight, y),
                    strokeWidth = 1f
                )
                drawText(
                    textMeasurer = textMeasurer,
                    text = gridLabels[i],
                    topLeft = Offset(0f, y - 6.dp.toPx()),
                    style = labelStyle
                )
            }

            val barCount = dailyUsage.size
            val slotWidth = chartWidth / barCount
            val barWidth = (slotWidth - 2.dp.toPx()).coerceAtMost(24.dp.toPx()).coerceAtLeast(1f)

            val labelGap = AXIS_LABEL_GAP.toPx()
            val shownLabels = textMeasurer.firstFitting(dayLabels, labelStyle, slotWidth - labelGap)
            val labelWidth = textMeasurer.widest(shownLabels, labelStyle)
            // the first label stays clear of the lowest grid line's, which reaches down beside it
            val labelsLeft = textMeasurer.measure(gridLabels.last(), labelStyle).size.width + labelGap
            val firstLabelShift =
                (labelsLeft - (chartLeft + (slotWidth - labelWidth) / 2f)).coerceAtLeast(0f)
            // Every n-th bar gets an axis label so they don't overlap on long ranges.
            val labelStep = ceil((labelWidth + labelGap + firstLabelShift) / slotWidth).toInt()
                .coerceAtLeast(if (barCount > 14) barCount / 7 else 1)

            var selectedBarTop: Offset? = null
            for ((index, du) in dailyUsage.withIndex()) {
                val fraction = du.totalTimeMs.toFloat() / maxValue
                val barHeight = fraction * chartHeight
                val x = chartLeft + index * slotWidth + (slotWidth - barWidth) / 2f
                val y = chartBottom - barHeight

                val isSelected = du.date == selectedDay
                if (isSelected) selectedBarTop = Offset(x + barWidth / 2f, y)

                drawRoundRect(
                    color = if (isSelected) accentColor else barColor.copy(alpha = 0.6f),
                    topLeft = Offset(x, y),
                    size = Size(barWidth, barHeight.coerceAtLeast(2f)),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                )

                // the last bar always has its label, so the ones just before it make room
                val fromEnd = barCount - 1 - index
                if (labelStep > 1 && fromEnd != 0 && (index % labelStep != 0 || fromEnd < labelStep)) continue
                val textLayoutResult = textMeasurer.measure(shownLabels[index], style = labelStyle)
                drawText(
                    textLayoutResult = textLayoutResult,
                    topLeft = Offset(
                        (x + barWidth / 2 - textLayoutResult.size.width / 2f).coerceAtLeast(labelsLeft),
                        chartBottom + 6.dp.toPx()
                    ),
                )
            }

            selectedBarTop?.let { barTop ->
                val selected = dailyUsage.first { it.date == selectedDay }
                val tooltipLayout = textMeasurer.measure(
                    formatDurationMsCompact(context, selected.totalTimeMs), style = tooltipStyle
                )
                drawTooltip(tooltipLayout, barTop.x, barTop.y, tooltipBgColor)
            }
        }
        // the bars as a screen reader finds them: one per day, over the bar it stands for, and
        // selected the way a tap selects it
        val viewConfiguration = LocalViewConfiguration.current
        // a frame widened to the usual touch size would lie over the bars beside it
        val exactFrames = remember(viewConfiguration) {
            object : ViewConfiguration by viewConfiguration {
                override val minimumTouchTargetSize = DpSize.Zero
            }
        }
        CompositionLocalProvider(LocalViewConfiguration provides exactFrames) {
            Row(
                modifier = Modifier
                    .matchParentSize()
                    .padding(start = 16.dp + gutter, end = 24.dp, top = 8.dp, bottom = 8.dp)
            ) {
                dailyUsage.forEach { day ->
                    val description = spokenEntry(
                        context, spokenDay(context, day.date), formatDurationMsCompact(context, day.totalTimeMs)
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .semantics {
                                contentDescription = description
                                selected = day.date == selectedDay
                                onClick {
                                    onDaySelected(if (day.date == selectedDay) null else day.date)
                                    true
                                }
                            }
                    )
                }
            }
        }
    }
}

private val BY_DAY_MIN_GUTTER = 44.dp

/** The least distance between two labels beside each other on an axis. */
private val AXIS_LABEL_GAP = 4.dp

/** How wide the widest of [labels] is in [style], at the font size the phone is set to. */
private fun TextMeasurer.widest(
    labels: List<String>, style: androidx.compose.ui.text.TextStyle
): Int = labels.distinct().maxOf { measure(it, style).size.width }

/** The first of [candidates] whose labels are all at most [maxWidth] wide, or else the last one. */
private fun TextMeasurer.firstFitting(
    candidates: List<List<String>>, style: androidx.compose.ui.text.TextStyle, maxWidth: Float
): List<String> = candidates.firstOrNull { widest(it, style) <= maxWidth } ?: candidates.last()

private const val GRID_LINES = 4
private const val MINUTE_MS = 60_000L
private const val HOUR_MS = 60 * MINUTE_MS

/** The distance of the chart's grid lines: the smallest round one that gets [maxMs] under the top. */
private fun gridStepMs(maxMs: Long): Long =
    longArrayOf(1, 2, 5, 10, 15, 30, 60, 120, 180, 240, 360).map { it * MINUTE_MS }
        .firstOrNull { it * GRID_LINES >= maxMs } ?: (6 * HOUR_MS)

@Composable
fun TimeOfDayBarChart(hourBuckets: IntArray) {
    val context = LocalContext.current
    HourBucketsChart(
        buckets = hourBuckets,
        modifier = Modifier
            .fillMaxWidth()
            .height(220.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        tooltipTextFor = { hour, count ->
            context.resources.getQuantityString(
                R.plurals.chart_tooltip_opens, count, LocalTime.of(hour, 0).clockText(context), count
            )
        }
    )
}

/**
 * A 24-slot bar chart of per-hour counts with axis labels every six hours and a tap tooltip.
 * Shared by the app-opens and screen-unlocks cards.
 */
@Composable
private fun HourBucketsChart(
    buckets: IntArray,
    modifier: Modifier,
    tooltipTextFor: (hour: Int, count: Int) -> String
) {
    val is24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(
        textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    val barColor = colorResource(id = R.color.blue)
    val tooltipStyle = MaterialTheme.typography.labelSmall.copy(
        color = MaterialTheme.colorScheme.inverseOnSurface
    )
    val tooltipBgColor = MaterialTheme.colorScheme.inverseSurface

    var selectedIndex by remember { mutableIntStateOf(-1) }
    val maxValue = (buckets.maxOrNull() ?: 0).coerceAtLeast(1)

    Canvas(
        modifier = modifier
            .spokenChart(buckets.withIndex().filter { it.value > 0 }.map { tooltipTextFor(it.index, it.value) })
            .pointerInput(buckets) {
            detectTapGestures { tapOffset ->
                val chartLeft = 8f
                val chartWidth = size.width - chartLeft * 2
                val index = barIndexAt(tapOffset.x, chartLeft, chartWidth / 24f, 24)
                selectedIndex = if (index == selectedIndex) -1 else index
            }
        }
    ) {
        val labelHeight = 20.dp.toPx()
        val chartLeft = 8f
        val chartBottom = size.height - labelHeight
        val chartTop = 8f
        val chartWidth = size.width - chartLeft * 2
        val chartHeight = chartBottom - chartTop

        val slotWidth = chartWidth / 24f
        val barWidth = slotWidth * 0.7f
        val gap = slotWidth * 0.3f

        for (i in 0..23) {
            val x = chartLeft + i * slotWidth + gap / 2
            val fraction = buckets[i].toFloat() / maxValue
            val barHeight = fraction * chartHeight

            drawRoundRect(
                color = barColor.copy(alpha = 0.3f + 0.7f * fraction),
                topLeft = Offset(x, chartBottom - barHeight),
                size = Size(barWidth, barHeight.coerceAtLeast(2f)),
                cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
            )

            if (i % 6 == 0) {
                val labelText = hourLabel(i, Locale.getDefault(), is24Hour)
                val textLayoutResult = textMeasurer.measure(labelText, style = labelStyle)
                drawText(
                    textLayoutResult = textLayoutResult,
                    topLeft = Offset(
                        x + barWidth / 2 - textLayoutResult.size.width / 2f,
                        chartBottom + 2.dp.toPx()
                    ),
                )
            }
        }

        if (selectedIndex >= 0) {
            val tooltipLayout = textMeasurer.measure(
                tooltipTextFor(selectedIndex, buckets[selectedIndex]), style = tooltipStyle
            )
            val x = chartLeft + selectedIndex * slotWidth + gap / 2
            val barHeight = (buckets[selectedIndex].toFloat() / maxValue) * chartHeight
            drawTooltip(tooltipLayout, x + barWidth / 2, chartBottom - barHeight, tooltipBgColor)
        }
    }
}

/** @param averagesFromMonday the average per weekday, Monday first */
@Composable
fun WeekdayAveragesChart(averagesFromMonday: FloatArray) {
    val context = LocalContext.current
    val weekDays = remember { orderedWeekDays(Locale.getDefault()) }
    val weekdayAverages = remember(averagesFromMonday) {
        weekDays.map { averagesFromMonday[it.value - 1] }
    }
    // the names, or the letters where those are too wide
    val dayLabels = listOf(TextStyle.SHORT, TextStyle.NARROW).map { nameStyle ->
        weekDays.map { it.getDisplayName(nameStyle, Locale.getDefault()) }
    }
    val maxValue = (weekdayAverages.maxOrNull() ?: 0f).coerceAtLeast(1f)
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(
        textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    val colors = weekdayAverages.indices.map { chartColor(it) }
    val tooltipStyle = MaterialTheme.typography.labelSmall.copy(
        color = MaterialTheme.colorScheme.inverseOnSurface
    )
    val tooltipBgColor = MaterialTheme.colorScheme.inverseSurface

    var selectedIndex by remember { mutableIntStateOf(-1) }

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(220.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .spokenChart(weekdayAverages.mapIndexed { index, average ->
                spokenEntry(
                    context,
                    weekDays[index].getDisplayName(TextStyle.FULL, Locale.getDefault()),
                    formatDurationMsCompact(context, average.toLong())
                )
            })
            .pointerInput(weekdayAverages) {
                detectTapGestures { tapOffset ->
                    val slotWidth = size.width / weekdayAverages.size.toFloat()
                    val index = barIndexAt(tapOffset.x, 0f, slotWidth, weekdayAverages.size)
                    selectedIndex = if (index == selectedIndex) -1 else index
                }
            }
    ) {
        val barCount = weekdayAverages.size
        val labelHeight = 28.dp.toPx()
        val chartHeight = size.height - 12.dp.toPx() - labelHeight
        val slotWidth = size.width / barCount
        val barWidth = slotWidth / 2
        val shownLabels =
            textMeasurer.firstFitting(dayLabels, labelStyle, slotWidth - AXIS_LABEL_GAP.toPx())

        for (index in weekdayAverages.indices) {
            val avg = weekdayAverages[index]
            val x = index * slotWidth + (slotWidth - barWidth) / 2f
            val barHeight = (avg / maxValue) * chartHeight
            val y = chartHeight - barHeight

            drawRoundRect(
                color = colors[index],
                topLeft = Offset(x, y),
                size = Size(barWidth, barHeight.coerceAtLeast(2f)),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
            )

            val dayLayoutResult = textMeasurer.measure(shownLabels[index], style = labelStyle)
            drawText(
                textLayoutResult = dayLayoutResult,
                topLeft = Offset(
                    x + barWidth / 2 - dayLayoutResult.size.width / 2f,
                    chartHeight + 8.dp.toPx()
                ),
            )
        }

        if (selectedIndex >= 0) {
            val avg = weekdayAverages[selectedIndex]
            val tooltipLayout = textMeasurer.measure(
                formatDurationMsCompact(context, avg.toLong()), style = tooltipStyle
            )
            val x = selectedIndex * slotWidth + slotWidth / 2f
            drawTooltip(tooltipLayout, x, chartHeight - (avg / maxValue) * chartHeight, tooltipBgColor)
        }
    }
}

@Composable
fun AppTrendSparkline(
    dailyUsage: List<Pair<LocalDate, Long>>,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    if (dailyUsage.size < 2) return

    val lineColor = MaterialTheme.colorScheme.primary
    val fillColor = lineColor.copy(alpha = 0.15f)
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val tooltipBgColor = MaterialTheme.colorScheme.inverseSurface
    val tooltipTextColor = MaterialTheme.colorScheme.inverseOnSurface

    val textMeasurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(
        textAlign = TextAlign.Center,
        color = labelColor
    )
    val tooltipStyle = MaterialTheme.typography.labelSmall.copy(color = tooltipTextColor)

    var selectedIndex by remember { mutableIntStateOf(-1) }

    Canvas(
        modifier = modifier
            .height(70.dp)
            .fillMaxWidth()
            .spokenChart(dailyUsage.map { (date, ms) ->
                spokenEntry(context, spokenDay(context, date), formatDurationMsCompact(context, ms))
            })
            .pointerInput(dailyUsage) {
                detectTapGestures { tapOffset ->
                    val padding = 4.dp.toPx()
                    val stepX = (size.width - padding * 2) / (dailyUsage.size - 1)
                    val index = ((tapOffset.x - padding) / stepX + 0.5f).toInt()
                    selectedIndex = if (index == selectedIndex || index !in dailyUsage.indices) {
                        -1
                    } else {
                        index
                    }
                }
            }
    ) {
        val w = size.width
        val h = size.height
        val padding = 4.dp.toPx()
        val labelHeight = 14.dp.toPx()
        val stepX = (w - padding * 2) / (dailyUsage.size - 1)
        val maxMs = dailyUsage.maxOf { it.second }.coerceAtLeast(1)

        val points = dailyUsage.mapIndexed { i, (_, ms) ->
            Offset(
                x = padding + i * stepX,
                y = (h - padding) - (ms.toFloat() / maxMs) * (h - padding * 2 - labelHeight)
            )
        }

        val path = Path().apply {
            moveTo(points.first().x, points.first().y)
            for (i in 1 until points.size) {
                val prev = points[i - 1]
                val curr = points[i]
                val controlX = (prev.x + curr.x) / 2f
                cubicTo(controlX, prev.y, controlX, curr.y, curr.x, curr.y)
            }
        }

        val fillPath = Path().apply {
            addPath(path)
            lineTo(points.last().x, h)
            lineTo(points.first().x, h)
            close()
        }
        drawPath(fillPath, fillColor, style = Fill)
        drawPath(
            path,
            lineColor,
            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )

        for ((i, pt) in points.withIndex()) {
            val isSelected = i == selectedIndex
            drawCircle(
                color = if (isSelected) tertiaryColor else lineColor,
                radius = if (isSelected) 4.dp.toPx() else 2.5.dp.toPx(),
                center = pt
            )
            val dayLabel =
                dailyUsage[i].first.dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.getDefault())
            val textLayout = textMeasurer.measure(dayLabel, style = labelStyle)
            drawText(textLayout, topLeft = Offset(pt.x - textLayout.size.width / 2f, 0f))

            if (isSelected) {
                val tooltipLayout = textMeasurer.measure(
                    formatDurationMsCompact(context, dailyUsage[i].second), style = tooltipStyle
                )
                drawTooltip(tooltipLayout, pt.x, pt.y, tooltipBgColor)
            }
        }
    }
}

@Composable
fun ScreenUnlocksChart(unlockCount: Int, unlockDelta: Int?, unlockHourBuckets: IntArray) {
    val context = LocalContext.current
    val subtitleStyle = MaterialTheme.typography.labelMedium.copy(
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = unlockCount.toString(),
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.usageStats_unlocks_short),
                style = subtitleStyle
            )
            if (unlockDelta != null) {
                Spacer(modifier = Modifier.width(8.dp))
                val isUp = unlockDelta >= 0
                val deltaColor =
                    if (isUp) MaterialTheme.colorScheme.error else colorResource(id = R.color.green)
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = deltaColor.copy(alpha = if (isSystemInDarkTheme()) 0.25f else 0.15f)
                ) {
                    Text(
                        text = (if (isUp) "+" else "") + unlockDelta.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = deltaColor,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (unlockHourBuckets.sum() > 0) {
            HourBucketsChart(
                buckets = unlockHourBuckets,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(100.dp)
                    .padding(horizontal = 8.dp),
                tooltipTextFor = { hour, count ->
                    context.resources.getQuantityString(
                        R.plurals.chart_tooltip_unlocks, count, LocalTime.of(hour, 0).clockText(context), count
                    )
                }
            )
        }
    }
}

@Composable
fun CategoryDonutChart(categoryDistribution: Map<String, Long>) {
    val context = LocalContext.current
    if (categoryDistribution.isEmpty()) return

    val totalMs = categoryDistribution.values.sum().coerceAtLeast(1L)
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(
        color = MaterialTheme.colorScheme.onSurface
    )
    val surfaceColor = MaterialTheme.colorScheme.surface
    val entries = categoryDistribution.entries.toList().take(8)
    val colors = entries.indices.map { chartColor(it) }
    val tooltipStyle = MaterialTheme.typography.labelSmall.copy(
        color = MaterialTheme.colorScheme.inverseOnSurface
    )
    val tooltipBgColor = MaterialTheme.colorScheme.inverseSurface

    // new numbers can have fewer categories or another order, so a selection ends with its own;
    // the same key as the tap detection below, which holds on to this state
    var selectedIndex by remember(categoryDistribution) { mutableIntStateOf(-1) }

    val density = LocalDensity.current
    val totalText = formatDurationMsCompact(context, totalMs)

    /** The legend's lines, each at most [maxWidth] wide. */
    fun legendLayouts(maxWidth: Float): List<TextLayoutResult> = entries.map { entry ->
        val pct = (entry.value.toFloat() / totalMs.toFloat() * 100).toInt()
        // a long name gives way, never the number behind it
        generateSequence(entry.key.length) { it - 1 }.takeWhile { it > 0 }.map { length ->
            val name = if (length == entry.key.length) entry.key else entry.key.take(length).trimEnd() + "\u2026"
            textMeasurer.measure(
                context.getString(R.string.chart_percent, name, pct), style = labelStyle, maxLines = 1
            )
        }.run { firstOrNull { it.size.width <= maxWidth } ?: last() }
    }

    /** Where the ring and the legend go on a canvas of [width] and [height]; drawing and taps share it. */
    fun donutLayout(width: Float, height: Float): DonutLayout = with(density) {
        // the hole is at least as wide as the total in it
        val minHoleRadius = textMeasurer.measure(totalText, style = labelStyle).size.width / 2f + 4.dp.toPx()
        val lineGap = DONUT_LEGEND_LINE_GAP.toPx()
        fun legendHeight(legend: List<TextLayoutResult>) =
            legend.sumOf { it.size.height } + (legend.size - 1) * lineGap

        fun holeRadius(radius: Float) =
            minHoleRadius.coerceIn(radius * DONUT_HOLE_FRACTION, radius * DONUT_MAX_HOLE_FRACTION)

        val besideRadius = width * DONUT_RADIUS_FRACTION
        val besideX = width * DONUT_LEGEND_X_FRACTION
        if (fontScale > 1f) {
            val bulletWidth = 16.dp.toPx()
            val legend = legendLayouts(width - bulletWidth)
            val legendWidth = legend.maxOf { it.size.width }
            val ringGap = 12.dp.toPx()
            val radius = ((height - legendHeight(legend) - ringGap) / 2f)
                .coerceAtMost(width * DONUT_STACKED_RADIUS_FRACTION)
            val fitsBeside = legendWidth <= width - besideX &&
                minHoleRadius <= besideRadius * DONUT_MAX_HOLE_FRACTION
            // a large font leaves too little room beside the ring, so the legend goes below it
            if (!fitsBeside && minHoleRadius <= radius * DONUT_MAX_HOLE_FRACTION) {
                val top = (height - radius * 2 - ringGap - legendHeight(legend)) / 2f
                return@with DonutLayout(
                    center = Offset(width / 2f, top + radius),
                    radius = radius,
                    holeRadius = holeRadius(radius),
                    legend = legend,
                    legendTopLeft = Offset(
                        (width - bulletWidth - legendWidth) / 2f + bulletWidth,
                        top + radius * 2 + ringGap
                    )
                )
            }
        }
        // legend, vertically centered next to the donut
        val legend = legendLayouts(width - besideX)
        DonutLayout(
            center = Offset(width * DONUT_CENTER_X_FRACTION, height / 2f),
            radius = besideRadius,
            holeRadius = holeRadius(besideRadius),
            legend = legend,
            legendTopLeft = Offset(
                besideX, ((height - legendHeight(legend)) / 2f).coerceAtLeast(8f)
            )
        )
    }

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            // the legend has up to eight lines, which grow with the font as the card does
            .fillMaxHeight()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .spokenChart(entries.map { entry ->
                val pct = (entry.value.toFloat() / totalMs.toFloat() * 100).toInt()
                spokenEntry(
                    context,
                    context.getString(R.string.chart_percent, entry.key, pct),
                    formatDurationMsCompact(context, entry.value)
                )
            })
            .pointerInput(categoryDistribution, density) {
                detectTapGestures { tapOffset ->
                    val donut = donutLayout(size.width.toFloat(), size.height.toFloat())
                    val dx = tapOffset.x - donut.center.x
                    val dy = tapOffset.y - donut.center.y
                    val distance = sqrt(dx * dx + dy * dy)

                    if (distance > donut.radius || distance < donut.holeRadius) {
                        selectedIndex = -1
                        return@detectTapGestures
                    }

                    // arc angles start at 12 o'clock (-90°), so shift the tap angle to match
                    val tapAngle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
                    val arcAngle = (tapAngle + 90f + 360f) % 360f

                    var segmentStart = 0f
                    for ((index, entry) in entries.withIndex()) {
                        val sweepAngle = (entry.value.toFloat() / totalMs.toFloat()) * 360f
                        if (arcAngle - segmentStart < sweepAngle) {
                            selectedIndex = if (selectedIndex == index) -1 else index
                            break
                        }
                        segmentStart += sweepAngle
                    }
                }
            }
    ) {
        val donut = donutLayout(size.width, size.height)
        val centerX = donut.center.x
        val centerY = donut.center.y
        val radius = donut.radius
        var startAngle = -90f

        for ((index, entry) in entries.withIndex()) {
            val sweepAngle = (entry.value.toFloat() / totalMs.toFloat()) * 360f
            drawArc(
                color = colors[index],
                startAngle = startAngle,
                sweepAngle = sweepAngle.coerceAtLeast(1f),
                useCenter = true,
                topLeft = Offset(centerX - radius, centerY - radius),
                size = Size(radius * 2, radius * 2)
            )
            startAngle += sweepAngle
        }

        drawCircle(
            color = surfaceColor,
            radius = donut.holeRadius,
            center = donut.center
        )

        val totalLayout = textMeasurer.measure(totalText, style = labelStyle)
        drawText(
            totalLayout,
            topLeft = Offset(
                centerX - totalLayout.size.width / 2f, centerY - totalLayout.size.height / 2f
            )
        )

        val legendX = donut.legendTopLeft.x
        var legendY = donut.legendTopLeft.y
        for (i in entries.indices) {
            drawCircle(
                colors[i], radius = 4.dp.toPx(),
                center = Offset(legendX - 12.dp.toPx(), legendY + 5.dp.toPx())
            )
            drawText(donut.legend[i], topLeft = Offset(legendX, legendY))
            legendY += donut.legend[i].size.height + DONUT_LEGEND_LINE_GAP.toPx()
        }

        if (selectedIndex >= 0) {
            val entry = entries[selectedIndex]
            val pct = (entry.value.toFloat() / totalMs.toFloat() * 100).toInt()
            val tooltipLayout = textMeasurer.measure(
                context.getString(R.string.chart_percent, entry.key, pct) +
                    " · " + formatDurationMsCompact(context, entry.value),
                style = tooltipStyle,
                constraints = Constraints(maxWidth = (size.width - 8.dp.toPx()).toInt())
            )
            drawTooltip(tooltipLayout, size.width / 2f, size.height / 2f, tooltipBgColor)
        }
    }
}

private const val DONUT_CENTER_X_FRACTION = 0.26f
private const val DONUT_RADIUS_FRACTION = 0.25f
private const val DONUT_LEGEND_X_FRACTION = 0.59f
private const val DONUT_HOLE_FRACTION = 0.55f
private const val DONUT_MAX_HOLE_FRACTION = 0.8f
private const val DONUT_STACKED_RADIUS_FRACTION = 0.35f
private val DONUT_LEGEND_LINE_GAP = 6.dp

/** Where the category ring and its [legend] are on the canvas. */
private class DonutLayout(
    val center: Offset,
    val radius: Float,
    val holeRadius: Float,
    val legend: List<TextLayoutResult>,
    val legendTopLeft: Offset
)

@Composable
fun ScrollIntensityChart(topApps: List<AppUsageStat>) {
    val sorted = topApps
        .filter { it.scrollIntensityScore > 0f }
        .sortedByDescending { it.scrollIntensityScore }
        .take(5)
    if (sorted.isEmpty()) return

    val context = LocalContext.current
    var tappedIndex by remember { mutableIntStateOf(-1) }

    val maxScore = sorted.maxOf { it.scrollIntensityScore }.coerceAtLeast(1f)
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    val valueStyle = MaterialTheme.typography.labelSmall.copy(
        color = MaterialTheme.colorScheme.onSurface,
        fontWeight = FontWeight.Bold
    )
    val tooltipStyle = MaterialTheme.typography.labelSmall.copy(
        color = MaterialTheme.colorScheme.onSurface
    )
    val colors = sorted.indices.map { chartColor(it) }
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val tooltipBgColor = MaterialTheme.colorScheme.surfaceContainerHighest

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(160.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp)
            .spokenChart(sorted.map { app ->
                spokenEntry(
                    context,
                    app.label,
                    context.resources.getQuantityString(
                        R.plurals.usageStats_scrollIntensity_detail,
                        app.scrollEventCount,
                        app.scrollEventCount,
                        app.scrollsPerMinute
                    )
                )
            })
            .pointerInput(sorted) {
                detectTapGestures(onTap = { offset ->
                    val index = (offset.y / 28.dp.toPx()).toInt()
                    tappedIndex = if (index in sorted.indices) index else -1
                })
            }
    ) {
        val rowHeight = 28.dp.toPx()
        val barHeight = 14.dp.toPx()
        val labelWidth = 120.dp.toPx()
        val gap = 4.dp.toPx()
        val chartLeft = labelWidth + gap
        val chartRight = size.width - gap
        val chartWidth = chartRight - chartLeft

        for ((index, app) in sorted.withIndex()) {
            val y = index * rowHeight
            val fraction = app.scrollIntensityScore / maxScore

            // Pre-measure value text so we can reserve space and avoid cropping at the right edge.
            val valueText = app.scrollIntensityScore.toInt().toString()
            val valueLayout = textMeasurer.measure(valueText, style = valueStyle)
            val valueSlot = valueLayout.size.width + gap * 2
            val maxBarWidth = (chartWidth - valueSlot).coerceAtLeast(barHeight)
            val barWidth = (fraction * chartWidth).coerceAtMost(maxBarWidth)

            val labelLayout = textMeasurer.measure(app.label, style = labelStyle)
            drawText(labelLayout, topLeft = Offset(0f, y + (rowHeight - labelLayout.size.height) / 2f))

            drawRoundRect(
                color = trackColor,
                topLeft = Offset(chartLeft, y + (rowHeight - barHeight) / 2f),
                size = Size(chartWidth, barHeight),
                cornerRadius = CornerRadius(barHeight / 2f, barHeight / 2f)
            )

            drawRoundRect(
                color = colors[index],
                topLeft = Offset(chartLeft, y + (rowHeight - barHeight) / 2f),
                size = Size(barWidth.coerceAtLeast(barHeight), barHeight),
                cornerRadius = CornerRadius(barHeight / 2f, barHeight / 2f)
            )

            drawText(
                valueLayout,
                topLeft = Offset(
                    (chartLeft + barWidth + gap).coerceAtMost(chartRight - valueLayout.size.width - gap),
                    y + (rowHeight - valueLayout.size.height) / 2f
                )
            )
        }

        if (tappedIndex in sorted.indices) {
            val app = sorted[tappedIndex]
            val tooltipLayout = textMeasurer.measure(
                context.resources.getQuantityString(
                    R.plurals.usageStats_scrollIntensity_detail,
                    app.scrollEventCount,
                    app.scrollEventCount,
                    app.scrollsPerMinute
                ),
                style = tooltipStyle
            )
            // below the tapped row, so the finger doesn't cover it
            val anchorY = (tappedIndex + 1) * rowHeight + tooltipLayout.size.height + 6.dp.toPx()
            drawTooltip(tooltipLayout, size.width / 2f, anchorY, tooltipBgColor)
        }
    }
}
