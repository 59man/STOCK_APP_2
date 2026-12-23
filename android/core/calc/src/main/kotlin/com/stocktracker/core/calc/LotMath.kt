package com.stocktracker.core.calc

import com.stocktracker.core.model.PortfolioRow
import com.stocktracker.core.model.Position
import java.math.BigDecimal
import java.math.MathContext

/** Price-only profit or loss of one lot, in the row currency. [percent] is null for a free lot. */
data class LotPnl(val amount: Double, val percent: Double?)

/** While a quote is missing, deriveRow fills currentPrice with the average buy price, which is not a price to report. */
private fun hasMarketPrice(row: PortfolioRow): Boolean =
    !row.isClosed && !row.loading && (row.error == null || row.priceIsManual)

/**
 * Sold lots use their own sell price, open lots the current price. Null while the current price
 * is unknown. Mirrors posPnl/posPnlPct in PortfolioTable.tsx; the lots of a row sum to its pnl.
 */
fun lotPnl(lot: Position, row: PortfolioRow, convert: Convert): LotPnl? {
    val buy = convert(lot.buyPrice, lot.currency, row.currency)
    val price = when {
        isClosedLot(lot) -> convert(lot.sellPrice!!, lot.currency, row.currency)
        hasMarketPrice(row) -> row.currentPrice
        else -> return null
    }
    return LotPnl((price - buy) * lot.quantity, if (buy > 0) (price / buy - 1) * 100 else null)
}

/**
 * [lot] as a new trade made [today] at the current price, in the lot's own currency. The id is
 * blank until it is saved, and the price is 0 when there is no current price to offer.
 */
fun copyAsNewTrade(lot: Position, row: PortfolioRow, today: String, convert: Convert): Position = lot.copy(
    id = "",
    buyDate = today,
    buyPrice = if (hasMarketPrice(row)) {
        // Eight significant digits drop conversion dust and still suit a coin worth 0.0001.
        BigDecimal(convert(row.currentPrice, row.currency, lot.currency)).round(MathContext(8)).toDouble()
    } else {
        0.0
    },
    sellPrice = null,
    sellDate = null,
)
