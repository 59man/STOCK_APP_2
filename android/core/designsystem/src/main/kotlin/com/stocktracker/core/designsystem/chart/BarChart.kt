package com.stocktracker.core.designsystem.chart

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.max

private val BarLeftMargin = 42.dp
private val MaxBarWidth = 48.dp
private const val BarShareOfPlace = 0.7f

/** Lowest and highest value, always with zero inside; never empty. */
fun barRange(values: List<Double?>): Pair<Double, Double> {
    val present = values.filterNotNull()
    val low = minOf(0.0, present.minOrNull() ?: 0.0)
    val high = maxOf(0.0, present.maxOrNull() ?: 0.0)
    return low to if (low == high) 1.0 else high
}

/**
 * One bar per place. A null value leaves its place empty, which is not the same as zero; an empty
 * label marks a place with nothing to name. Tapping or dragging sideways shows a place's label
 * and value; a second tap on the same place hides it.
 */
@Composable
fun BarChart(
    values: List<Double?>,
    labels: List<String>,
    color: Color,
    modifier: Modifier = Modifier,
    valueFormatter: (Double) -> String = ::formatChartValue,
) {
    if (values.isEmpty()) return
    val textMeasurer = rememberTextMeasurer()
    val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val zeroLineColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
    val highlightColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val labelStyle = TextStyle(fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val tooltipBackground = MaterialTheme.colorScheme.surfaceVariant
    val tooltipStyle = TextStyle(fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)

    fun label(i: Int) = labels.getOrNull(i).orEmpty()
    fun text(i: Int) = values[i]?.let(valueFormatter) ?: "no data"

    val (low, high) = barRange(values)
    val axis = listOf(high, (high + low) / 2, low).map { it to textMeasurer.measure(valueFormatter(it), style = labelStyle) }
    // Amounts like "-250.00M" are wider than the other charts' margin.
    val leftMargin = with(LocalDensity.current) {
        max(BarLeftMargin.toPx(), axis.maxOf { it.second.size.width } + 6.dp.toPx())
    }

    var selected by remember(values, labels) { mutableStateOf<Int?>(null) }
    val description = values.indices.filter { label(it).isNotEmpty() }.joinToString { "${label(it)} ${text(it)}" }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(220.dp)
            .semantics {
                contentDescription = description
                selected?.let { stateDescription = "${label(it)} ${text(it)}" }
            }
            .pointerInput(values, labels, leftMargin) {
                detectTapGestures { offset ->
                    val i = placeAt(offset.x, leftMargin, size.width.toFloat(), values.size)
                    selected = i.takeIf { it != selected && label(it).isNotEmpty() }
                }
            }
            .pointerInput(values, labels, leftMargin) {
                fun select(x: Float) {
                    selected = placeAt(x, leftMargin, size.width.toFloat(), values.size).takeIf { label(it).isNotEmpty() }
                }
                // Horizontal only, so a vertical swipe still scrolls the screen the chart sits in.
                detectHorizontalDragGestures(onDragStart = { select(it.x) }) { change, _ ->
                    change.consume()
                    select(change.position.x)
                }
            },
    ) {
        val bottomMargin = 16.dp.toPx()
        val topMargin = 6.dp.toPx()
        val plotHeight = size.height - bottomMargin - topMargin
        val place = (size.width - leftMargin) / values.size
        val barWidth = minOf(place * BarShareOfPlace, MaxBarWidth.toPx())

        fun centerOf(i: Int) = leftMargin + place * (i + 0.5f)
        fun yFor(v: Double) = topMargin + ((high - v) / (high - low)).toFloat() * plotHeight

        for (i in 0..3) {
            val y = topMargin + plotHeight * i / 3
            drawLine(gridColor, Offset(leftMargin, y), Offset(size.width, y), strokeWidth = 1f)
        }
        selected?.takeIf { it in values.indices }?.let {
            drawRect(highlightColor, Offset(leftMargin + place * it, topMargin), Size(place, plotHeight))
        }

        val zero = yFor(0.0)
        values.forEachIndexed { i, v ->
            if (v == null || v == 0.0) return@forEachIndexed
            // A tiny value next to a huge one still has to be seen as a value.
            val height = max(abs(yFor(v) - zero), 1.dp.toPx())
            drawRect(color, Offset(centerOf(i) - barWidth / 2, if (v > 0) zero - height else zero), Size(barWidth, height))
        }
        drawLine(zeroLineColor, Offset(leftMargin, zero), Offset(size.width, zero), strokeWidth = 1.dp.toPx())

        axis.forEach { (v, measured) ->
            val y = (yFor(v) - measured.size.height / 2f).coerceIn(0f, topMargin + plotHeight - measured.size.height)
            drawText(measured, topLeft = Offset(2.dp.toPx(), y))
        }

        // Right to left, so the newest label stays and any that would run into it is dropped.
        var claimedLeftEdge = Float.MAX_VALUE
        sparseLabelIndices(values.size).reversed().forEach { i ->
            if (label(i).isEmpty()) return@forEach
            val measured = textMeasurer.measure(label(i), style = labelStyle)
            val x = (centerOf(i) - measured.size.width / 2f).coerceIn(0f, size.width - measured.size.width)
            if (x + measured.size.width + 4.dp.toPx() <= claimedLeftEdge) {
                drawText(measured, topLeft = Offset(x, topMargin + plotHeight + 2.dp.toPx()))
                claimedLeftEdge = x
            }
        }

        selected?.takeIf { it in values.indices }?.let { i ->
            val lines = listOf(label(i), text(i)).map { textMeasurer.measure(it, style = tooltipStyle) }
            val padding = 6.dp.toPx()
            val boxWidth = lines.maxOf { it.size.width } + padding * 2
            val boxHeight = lines.sumOf { it.size.height } + padding * 2
            // Beside the bar rather than on it, flipping sides near the right edge.
            val gap = barWidth / 2 + 4.dp.toPx()
            val x = centerOf(i)
            val boxX = (if (x + gap + boxWidth <= size.width) x + gap else x - gap - boxWidth)
                .coerceIn(0f, (size.width - boxWidth).coerceAtLeast(0f))
            drawRoundRect(
                tooltipBackground,
                topLeft = Offset(boxX, topMargin),
                size = Size(boxWidth, boxHeight),
                cornerRadius = CornerRadius(6.dp.toPx()),
            )
            var lineY = topMargin + padding
            lines.forEach { line ->
                drawText(line, topLeft = Offset(boxX + padding, lineY))
                lineY += line.size.height
            }
        }
    }
}

/** The place under a touch at [x]; touches outside the plot go to the first or last one. */
private fun placeAt(x: Float, leftMargin: Float, width: Float, count: Int): Int {
    val place = (width - leftMargin) / count
    return nearestPointIndex(x - place / 2, leftMargin, width - leftMargin - place, count)
}
