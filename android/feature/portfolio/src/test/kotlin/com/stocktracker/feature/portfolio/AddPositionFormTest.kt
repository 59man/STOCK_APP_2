package com.stocktracker.feature.portfolio

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.stocktracker.core.designsystem.StockTrackerTheme
import com.stocktracker.core.model.Position
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// No size qualifier: with one, any text field in a Compose Dialog never idles in Robolectric.
@RunWith(RobolectricTestRunner::class)
class AddPositionFormTest {
    @get:Rule val compose = createComposeRule()
    private val added = mutableListOf<Position>()

    private fun show(prefill: Position? = null) = compose.setContent {
        StockTrackerTheme { AddPositionForm(onDismiss = {}, prefill = prefill, onAdd = { added += it }) }
    }

    private val copied = fakePosition(id = "", ticker = "CEZ.PR", name = "CEZ", quantity = 2.5, buyPrice = 1180.0, buyDate = "2026-12-23", currency = "CZK", broker = "Fio banka", isin = "CZ0005112300")

    @Test fun `a copied trade adds as shown`() {
        show(copied)
        compose.onNodeWithText("Copy trade").assertIsDisplayed()
        compose.onNodeWithText("Add").assertIsEnabled().performClick()
        assertEquals(listOf(copied), added.toList())
    }

    @Test fun `a second tap does not add the trade twice`() {
        show(copied)
        compose.onNodeWithText("Add").performClick()
        compose.onNodeWithText("Add").assertIsNotEnabled().performClick()
        assertEquals(1, added.size)
    }

    @Test fun `a copy without a current price asks for one, and takes a comma`() {
        show(copied.copy(buyPrice = 0.0))
        compose.onNodeWithText("Enter a price above 0").assertIsDisplayed()
        compose.onNodeWithText("Add").assertIsNotEnabled()
        compose.onNodeWithText("Price / share").performScrollTo().performTextInput("150,25")
        compose.onNodeWithText("Add").assertIsEnabled().performClick()
        assertEquals(150.25, added.single().buyPrice, 0.0)
    }

    @Test fun `closed without a sell price cannot be added as an open trade`() {
        show(copied)
        compose.onNodeWithText("Closed position").performScrollTo()
        compose.onNode(androidx.compose.ui.test.isToggleable()).performClick()
        compose.onNodeWithText("Enter the sell price").assertIsDisplayed()
        compose.onNodeWithText("Add").assertIsNotEnabled()
    }

    @Test fun `every broker shortcut can be reached`() {
        show()
        for (b in listOf("XTB", "Revolut", "IBKR", "Fio banka", "Degiro", "Trading 212")) {
            compose.onNodeWithText(b).performScrollTo().assertIsDisplayed()
        }
    }
}
