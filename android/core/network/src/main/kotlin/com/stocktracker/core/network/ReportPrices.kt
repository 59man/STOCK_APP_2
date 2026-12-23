package com.stocktracker.core.network

import kotlinx.coroutines.CancellationException
import java.time.LocalDate

/**
 * Daily prices of the last 5 years, with weekly ones in front if a period is older than that.
 * Ported from src/utils/reportPrices.ts.
 */
suspend fun loadReportPrices(
    ticker: String,
    oldestEnd: String?,
    load: suspend (String, String) -> TickerHistoryResult = { t, range -> HistoryClient.fetchHistory(t, range) },
): TickerHistoryResult {
    val daily = load(ticker, "5y")
    val firstDaily = daily.points.firstOrNull()?.first
    if (oldestEnd == null || (firstDaily != null && firstDaily <= oldestEnd)) return daily
    val weekly = try {
        load(ticker, "max").points
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyList() // Without the older bars the recent periods still have their price.
    }
    // A weekly bar is dated at the start of its week but priced at the end of it.
    val older = weekly
        .map { (date, price) -> LocalDate.parse(date).plusDays(6).toString() to price }
        .filter { firstDaily == null || it.first < firstDaily }
    return daily.copy(points = older + daily.points)
}
