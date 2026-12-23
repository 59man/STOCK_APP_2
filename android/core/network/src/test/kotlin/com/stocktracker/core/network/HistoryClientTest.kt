package com.stocktracker.core.network

import com.stocktracker.core.model.PriceHistory
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryClientTest {
    private val day = LocalDate.parse("2026-12-23")
    private val old = listOf("2026-12-22" to 23.0)
    private val new = listOf("2026-12-23" to 24.0)
    private var calls = 0

    // The cache is the object's own, so each test uses its own invented currency.
    private suspend fun rates(currency: String, today: LocalDate, answer: () -> PriceHistory) =
        HistoryClient.fetchFxHistory(currency, today) { calls++; answer() }

    @Test
    fun `an exchange rate history is fetched once a day`() = runTest {
        assertEquals(old, rates("XAA", day) { old })
        assertEquals(old, rates("XAA", day) { new })
        assertEquals(1, calls)

        assertEquals(new, rates("XAA", day.plusDays(1)) { new })
        assertEquals(new, rates("XAA", day.plusDays(1)) { old })
        assertEquals(2, calls)
    }

    @Test
    fun `the old history stays when a new one cannot be had, and the next call tries again`() = runTest {
        rates("XBB", day) { old }

        assertEquals(old, rates("XBB", day.plusDays(1)) { throw IOException("offline") })
        assertEquals(old, rates("XBB", day.plusDays(1)) { emptyList() })
        assertEquals(new, rates("XBB", day.plusDays(1)) { new })
        assertEquals(4, calls)
    }

    @Test
    fun `without any history a failure is empty`() = runTest {
        assertEquals(emptyList<Pair<String, Double>>(), rates("XCC", day) { throw IOException("offline") })
    }
}
