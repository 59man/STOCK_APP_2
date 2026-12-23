package com.stocktracker.core.calc

import com.stocktracker.core.model.Position
import com.stocktracker.core.model.PositionType
import com.stocktracker.core.model.Quote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LotMathTest {
    private val rates = mapOf("CZK" to 1.0, "USD" to 20.0, "EUR" to 25.0)
    private val toRates: Convert = { a, from, to -> convert(a, from, to, rates) }

    private fun lot(id: String, qty: Double, buy: Double, currency: String = "USD", sell: Double? = null) = Position(
        id = id, ticker = "T", name = "Test", type = PositionType.STOCK, quantity = qty, buyPrice = buy,
        buyDate = "2024-01-0${id}", currency = currency, broker = "XTB", isin = "US0000000001",
        sellPrice = sell, sellDate = sell?.let { "2024-06-01" },
    )

    private fun row(lots: List<Position>, price: Double? = 80.0, loading: Boolean = false, error: String? = null) = deriveRow(
        lots = lots,
        quoteRaw = price?.let { Quote(ticker = "T", price = it, change = 0.0, changePercent = 0.0, currency = "USD", name = "Test", lastUpdated = "") },
        loadingRaw = loading, errorRaw = error, manualRaw = null, dividends = emptyList(),
        today = "2024-12-01", convert = toRates,
    )

    @Test fun `an open lot bought above the current price shows a loss`() {
        val l = lot("1", 10.0, 100.0)
        val pnl = lotPnl(l, row(listOf(l)), toRates)!!
        assertEquals(-200.0, pnl.amount, 1e-9)
        assertEquals(-20.0, pnl.percent!!, 1e-9)
    }

    @Test fun `a sold lot uses its sell price, not today's`() {
        val sold = lot("1", 10.0, 100.0, sell = 130.0)
        val pnl = lotPnl(sold, row(listOf(sold, lot("2", 1.0, 80.0))), toRates)!!
        assertEquals(300.0, pnl.amount, 1e-9)
        assertEquals(30.0, pnl.percent!!, 1e-9)
    }

    @Test fun `lots in mixed currencies sum to the row's price profit`() {
        val lots = listOf(lot("1", 10.0, 100.0), lot("2", 4.0, 50.0, currency = "EUR"), lot("3", 2.0, 60.0, currency = "EUR", sell = 90.0))
        val r = row(lots)
        assertEquals(r.pnl, lots.sumOf { lotPnl(it, r, toRates)!!.amount }, 1e-9)
    }

    @Test fun `no price means no figure for an open lot, but a sold one still has it`() {
        val open = lot("1", 1.0, 100.0)
        val sold = lot("2", 1.0, 100.0, sell = 90.0)
        for (r in listOf(row(listOf(open, sold), price = null, loading = true), row(listOf(open, sold), price = null, error = "HTTP 429"))) {
            assertNull(lotPnl(open, r, toRates))
            assertEquals(-10.0, lotPnl(sold, r, toRates)!!.amount, 1e-9)
        }
    }

    @Test fun `a free lot has a profit but no percent`() {
        val free = lot("1", 3.0, 0.0)
        val pnl = lotPnl(free, row(listOf(free)), toRates)!!
        assertEquals(240.0, pnl.amount, 1e-9)
        assertNull(pnl.percent)
    }

    @Test fun `a copy is a new open trade today at the current price in the lot's currency`() {
        val sold = lot("1", 4.0, 50.0, currency = "EUR", sell = 70.0)
        val copy = copyAsNewTrade(sold, row(listOf(lot("2", 1.0, 10.0), sold)), "2024-12-01", toRates)
        assertEquals(sold.copy(id = "", buyDate = "2024-12-01", buyPrice = 64.0, sellPrice = null, sellDate = null), copy)
    }

    @Test fun `a copy leaves the price empty when there is no current price`() {
        val open = lot("1", 1.0, 100.0)
        val sold = lot("1", 1.0, 100.0, sell = 90.0)
        assertEquals(0.0, copyAsNewTrade(open, row(listOf(open), price = null, error = "HTTP 429"), "2024-12-01", toRates).buyPrice, 0.0)
        // A fully sold row's currentPrice is its average sell price.
        assertEquals(0.0, copyAsNewTrade(sold, row(listOf(sold)), "2024-12-01", toRates).buyPrice, 0.0)
    }
}
