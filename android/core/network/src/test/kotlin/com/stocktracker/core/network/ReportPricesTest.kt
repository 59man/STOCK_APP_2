package com.stocktracker.core.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class ReportPricesTest {
    private val daily = listOf("2022-01-03" to 10.0, "2025-12-31" to 20.0)

    // Weekly bars are dated at the start of their week.
    private val weekly = listOf("2015-12-28" to 1.0, "2021-12-20" to 2.0, "2021-12-27" to 3.0, "2022-01-03" to 4.0)
    private val calls = mutableListOf<Pair<String, String>>()

    private fun loader(older: () -> TickerHistoryResult = { TickerHistoryResult(weekly, "USD") }):
        suspend (String, String) -> TickerHistoryResult = { ticker, range ->
        calls += ticker to range
        if (range == "5y") TickerHistoryResult(daily, "EUR") else older()
    }

    @Test
    fun `five daily years are enough for newer periods`() = runTest {
        assertEquals(TickerHistoryResult(daily, "EUR"), loadReportPrices("AAA.XX", "2022-12-31", loader()))
        assertEquals(TickerHistoryResult(daily, "EUR"), loadReportPrices("AAA.XX", null, loader()))
        assertEquals(listOf("AAA.XX" to "5y", "AAA.XX" to "5y"), calls)
    }

    @Test
    fun `weekly prices go in front for older periods`() = runTest {
        val result = loadReportPrices("AAA.XX", "2015-12-31", loader())

        assertEquals(listOf("5y", "max"), calls.map { it.second })
        // Dated 6 days later; the week that reaches the first daily date is dropped.
        val older = listOf("2016-01-03" to 1.0, "2021-12-26" to 2.0, "2022-01-02" to 3.0)
        assertEquals(TickerHistoryResult(older + daily, "EUR"), result)
    }

    @Test
    fun `the daily prices survive a failure of the older ones`() = runTest {
        val result = loadReportPrices("AAA.XX", "2015-12-31", loader { throw Exception("Yahoo history 500") })

        assertEquals(TickerHistoryResult(daily, "EUR"), result)
    }

    @Test
    fun `failing daily prices fail the load`() = runTest {
        try {
            loadReportPrices("AAA.XX", null) { _, _ -> throw Exception("Yahoo history 500") }
            fail("expected a failure")
        } catch (e: Exception) {
            assertEquals("Yahoo history 500", e.message)
        }
    }

    @Test
    fun `a cancelled load stays cancelled`() = runTest {
        try {
            loadReportPrices("AAA.XX", "2015-12-31", loader { throw CancellationException("stop") })
            fail("expected a cancellation")
        } catch (e: CancellationException) {
            assertEquals("stop", e.message)
        }
    }
}
