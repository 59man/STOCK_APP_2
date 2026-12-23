package com.stocktracker.feature.portfolio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FormFieldsTest {
    @Test fun `a comma is the decimal point`() {
        assertEquals(150.25, parseDecimal("150,25")!!, 0.0)
        assertEquals(150.25, parseDecimal("150.25")!!, 0.0)
        assertEquals(1234.5, parseDecimal("1 234,5")!!, 0.0)
        assertEquals(1234.5, parseDecimal("1\u00a0234,5")!!, 0.0)
        assertEquals(0.125, parseDecimal("0,125")!!, 0.0)
    }

    @Test fun `anything else is refused rather than guessed`() {
        for (bad in listOf("", " ", "abc", "1,234.50", "1.2.3", "5d", "NaN", "Infinity", ",")) assertNull(bad, parseDecimal(bad))
    }

    @Test fun `field text is editable and round-trips`() {
        assertEquals("12345678.9", plainNumber(12_345_678.9))
        assertEquals("0.00012", plainNumber(0.00012))
        assertEquals("10", plainNumber(10.0))
        for (v in listOf(0.12345678, 43210.6789, 1e9, 0.0)) assertEquals(v, parseDecimal(plainNumber(v))!!, 0.0)
    }

    private fun problem(
        ticker: String = "CEZ.PR", quantity: String = "2", price: String = "150,25", buyDate: String = "2026-01-31",
        isClosed: Boolean = false, sellPrice: String = "", sellDate: String = "2026-02-01",
    ) = addPositionProblem(ticker, quantity, price, buyDate, isClosed, sellPrice, sellDate)

    @Test fun `each missing part is named`() {
        assertNull(problem())
        assertEquals("Enter a ticker", problem(ticker = " "))
        assertEquals("Enter a quantity above 0", problem(quantity = "0"))
        assertEquals("Enter a price above 0", problem(price = "x"))
        assertNotNull(problem(buyDate = "2026-02-30"))
    }

    @Test fun `a closed trade needs its sell price and date`() {
        assertEquals("Enter the sell price", problem(isClosed = true))
        assertNotNull(problem(isClosed = true, sellPrice = "5", sellDate = "soon"))
        assertNull(problem(isClosed = true, sellPrice = "0"))
    }
}
