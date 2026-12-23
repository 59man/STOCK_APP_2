package com.stocktracker.feature.portfolio

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import com.stocktracker.core.calc.formatAmount
import com.stocktracker.core.designsystem.StockTrackerTheme
import com.stocktracker.core.designsystem.chart.BarChart
import com.stocktracker.core.designsystem.chart.barLabelPlaces
import com.stocktracker.core.designsystem.chart.barRange
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h640dp")
class BarChartTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `zero is always inside the range`() {
        assertEquals(-5.0 to 10.0, barRange(listOf(10.0, -5.0, null)))
        assertEquals(0.0 to 4.0, barRange(listOf(3.0, 4.0)))
        assertEquals(-4.0 to 0.0, barRange(listOf(-3.0, -4.0)))
        assertEquals(0.0 to 1.0, barRange(listOf(null, 0.0)))
    }

    @Test
    fun `axis labels are picked among the places that have one`() {
        // Every second quarter is missing, as for a company that reports every half year.
        val labels = List(19) { if (it % 2 == 0) "p$it" else "" }
        assertEquals(listOf(0, 4, 8, 12, 16, 18), barLabelPlaces(labels))
        assertEquals(emptyList<Int>(), barLabelPlaces(listOf("", "")))
        assertEquals(listOf(0, 1, 2), barLabelPlaces(listOf("a", "b", "c")))
    }

    private fun show(values: List<Double?>, labels: List<String>) = compose.setContent {
        StockTrackerTheme { BarChart(values, labels, Color.Blue, valueFormatter = ::formatAmount) }
    }

    /** Taps the middle of place [index] of [count]; the plot starts after the value labels. */
    private fun tap(index: Int, count: Int) = compose.onNodeWithContentDescription("2024-06", substring = true)
        .performTouchInput {
            val left = 42 * density
            click(Offset(left + (width - left) * (index + 0.5f) / count, height / 2f))
        }

    private fun assertShown(text: String?) {
        val matcher = if (text == null) {
            SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription)
        } else {
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text)
        }
        compose.onNodeWithContentDescription("2024-06", substring = true).assert(matcher)
    }

    @Test
    fun `a missing period is spoken as no data, not as zero`() {
        show(listOf(1.5e9, null, null), listOf("2024-06", "", "2025-06"))

        compose.onNodeWithContentDescription("2024-06 1.50B, 2025-06 no data").assertExists()
    }

    @Test
    fun `tapping a bar shows its value`() {
        show(listOf(1.5e9, null, null, -2e6), listOf("2024-06", "", "2025-06", "2026-06"))
        assertShown(null)

        tap(0, 4)
        assertShown("2024-06 1.50B")
        tap(3, 4)
        assertShown("2026-06 -2.00M")
        tap(2, 4)
        assertShown("2025-06 no data")
        tap(2, 4)
        assertShown(null)
        tap(1, 4)
        assertShown(null)
    }
}
