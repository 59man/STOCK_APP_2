package com.stocktracker.core.designsystem.chart

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.dp

/** The touch tooltip of the charts: a box [gap] beside [x], flipping sides near the right edge. */
internal fun DrawScope.drawTooltip(lines: List<TextLayoutResult>, x: Float, gap: Float, top: Float, background: Color) {
    val padding = 6.dp.toPx()
    val boxWidth = lines.maxOf { it.size.width } + padding * 2
    val boxHeight = lines.sumOf { it.size.height } + padding * 2
    val boxX = (if (x + gap + boxWidth <= size.width) x + gap else x - gap - boxWidth)
        .coerceIn(0f, (size.width - boxWidth).coerceAtLeast(0f))
    drawRoundRect(
        background,
        topLeft = Offset(boxX, top),
        size = Size(boxWidth, boxHeight),
        cornerRadius = CornerRadius(6.dp.toPx()),
    )
    var lineY = top + padding
    lines.forEach { line ->
        drawText(line, topLeft = Offset(boxX + padding, lineY))
        lineY += line.size.height
    }
}
