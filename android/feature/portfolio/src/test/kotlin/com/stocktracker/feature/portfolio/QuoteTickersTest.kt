package com.stocktracker.feature.portfolio

import com.stocktracker.core.calc.deriveRow
import com.stocktracker.core.model.PositionType
import com.stocktracker.core.model.Quote
import org.junit.Assert.assertEquals
import org.junit.Test

class QuoteTickersTest {

    private val sold = fakePosition(ticker = "BBB.XX", sellPrice = 20.0, sellDate = "2025-01-10")

    @Test
    fun `open holdings and sold stocks get a quote, other sold holdings do not`() {
        val positions = listOf(
            fakePosition(ticker = "AAA.XX"),
            sold,
            fakePosition(ticker = "CCC.XX", type = PositionType.ETF, sellPrice = 20.0, sellDate = "2025-01-10"),
        )
        assertEquals(listOf("AAA.XX", "BBB.XX"), quoteTickersOf(positions))
        assertEquals("only sold stocks left", listOf("BBB.XX"), quoteTickersOf(listOf(sold)))
    }

    @Test
    fun `the row of a sold stock is the same with and without a quote`() {
        fun row(quote: Quote?) = deriveRow(
            lots = listOf(sold), quoteRaw = quote, loadingRaw = quote != null, errorRaw = null, manualRaw = null,
            dividends = emptyList(), today = "2026-12-23", convert = { amount, _, _ -> amount },
        )
        assertEquals(row(null), row(Quote("BBB.XX", 60.0, 5.0, 9.0, "USD", "Bbb", "2026-12-23")))
    }
}
