package com.stocktracker.feature.portfolio

import android.os.Looper
import com.stocktracker.core.data.CompanyReportsRepository
import com.stocktracker.core.data.ReportsStatus
import com.stocktracker.core.model.PriceHistory
import com.stocktracker.core.model.Quote
import com.stocktracker.core.network.NewsSourceBody
import com.stocktracker.core.network.ReportsApi
import com.stocktracker.core.network.TickerHistoryResult
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import retrofit2.Response

@RunWith(RobolectricTestRunner::class)
class CompanyReportsViewModelTest {
    @get:Rule val folder = TemporaryFolder()

    private inner class FakeApi : ReportsApi {
        var running = false
        var failure: IOException? = null
        var gets = 0
        var refreshes = 0
        var saves = 0
        var answeredRefreshes = 0
        var hold: CompletableDeferred<Unit>? = null

        private fun reply(body: String): Response<ResponseBody> {
            failure?.let { throw it }
            return Response.success(body.toResponseBody("application/json".toMediaType()))
        }

        override suspend fun get(): Response<ResponseBody> {
            gets++
            return reply(
                """{"checkedAt":"2026-12-22T06:00:00.000Z","running":$running,"companies":{"AAA.XX":{"annual":{"2025-12-31":{"currency":"USD","revenue":5.0}}}}}""",
            )
        }

        override suspend fun refresh(): Response<ResponseBody> {
            refreshes++
            hold?.await()
            answeredRefreshes++
            return reply("""{"running":true}""")
        }

        override suspend fun setNewsSource(body: NewsSourceBody): Response<ResponseBody> {
            saves++
            hold?.await()
            return reply("""{"ok":true}""")
        }
    }

    private val api = FakeApi()
    private var serverUrl = "http://nas.local:4000"
    private var time = 1_000L
    private val file by lazy { folder.root.resolve("kept.json") }
    private val quotes = MutableStateFlow<Map<String, Quote>>(emptyMap())
    private val ratesAsked = mutableListOf<String>()
    private var rate: PriceHistory = listOf("2025-12-31" to 23.0)
    private var rateHold: CompletableDeferred<Unit>? = null
    private val pricesAsked = mutableListOf<String>()
    private var prices: suspend (String?) -> TickerHistoryResult =
        { TickerHistoryResult(listOf("2025-12-31" to 10.0), "EUR") }

    private val viewModel by lazy {
        CompanyReportsViewModel(
            CompanyReportsRepository(api, file, { serverUrl }, { time }),
            quotes,
            { currency ->
                ratesAsked += currency
                // Read before the wait, so a held request keeps the answer it started with.
                val answer = if (currency == "CHF") emptyList() else rate
                rateHold?.await()
                answer
            },
            { ticker, oldestEnd -> pricesAsked += ticker; prices(oldestEnd) },
        )
    }
    private val state get() = viewModel.uiState.value

    /** The repository reads and writes on a real IO thread, so the main looper is run until it answers. */
    private fun waitFor(what: String, done: () -> Boolean) {
        repeat(500) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(10)
        }
        throw AssertionError("never happened: $what")
    }

    private fun settle() = repeat(20) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(10)
    }

    private fun passPollInterval() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        settle()
    }

    private fun openAndLoad() {
        viewModel.open()
        waitFor("first answer") { state.status == ReportsStatus.OK && state.kept != null }
    }

    @Test
    fun `a fresh kept answer is shown without asking the server`() {
        openAndLoad()
        viewModel.close()

        viewModel.open()
        settle()

        assertEquals(1, api.gets)
        assertEquals(ReportsStatus.OK, state.status)
    }

    @Test
    fun `a fresh kept answer that was still collecting is followed`() {
        api.running = true
        openAndLoad()
        viewModel.close()
        api.running = false

        viewModel.open()

        waitFor("the run's end") { state.kept?.answer?.running == false }
        assertEquals(2, api.gets)
    }

    @Test
    fun `close stops the following`() {
        api.running = true
        openAndLoad()

        viewModel.close()
        passPollInterval()

        assertEquals(1, api.gets)
        assertTrue("what was read stays", state.kept!!.answer.running)
    }

    @Test
    fun `a second open does not follow twice`() {
        api.running = true
        openAndLoad()
        viewModel.open()
        waitFor("second read") { api.gets == 2 }
        settle()

        passPollInterval()
        assertEquals(3, api.gets)
        passPollInterval()
        assertEquals(4, api.gets)
    }

    @Test
    fun `the screen that is left last does not stop the one that opened before it left`() {
        // List to detail: the detail starts before the list stops.
        api.running = true
        openAndLoad()
        viewModel.open()
        viewModel.close()
        waitFor("second read") { api.gets >= 2 }
        settle()
        val before = api.gets

        passPollInterval()

        assertEquals(before + 1, api.gets)
    }

    @Test
    fun `a tapped refresh reaches the server after the screen is left, and is read on the next open`() {
        openAndLoad()
        api.hold = CompletableDeferred()
        viewModel.refresh()
        viewModel.close()
        api.hold!!.complete(Unit)
        waitFor("the answer to the request") { !state.refreshing }
        assertEquals(1, api.answeredRefreshes)
        assertEquals("nothing is read while no screen is open", 1, api.gets)

        viewModel.open()

        waitFor("a new read") { api.gets == 2 }
    }

    @Test
    fun `a screen that is turned during a refresh neither cancels it nor asks twice`() {
        openAndLoad()
        api.hold = CompletableDeferred()
        viewModel.refresh()
        viewModel.close()
        viewModel.open()
        settle()
        assertTrue("still on its way", state.refreshing)
        viewModel.refresh()
        settle()
        assertEquals(1, api.refreshes)
        val gets = api.gets

        api.hold!!.complete(Unit)

        waitFor("the read") { api.gets > gets && !state.refreshing }
        assertEquals(1, api.answeredRefreshes)
    }

    @Test
    fun `refresh asks again for a rate that was missing`() {
        rate = emptyList()
        openAndLoad()
        waitFor("rate failed") { state.ratesFailed }

        rate = listOf("2025-12-31" to 23.0)
        viewModel.refresh()

        waitFor("rate") { "USD" in state.rates }
        assertFalse(state.ratesFailed)
    }

    @Test
    fun `the next opening and Refresh ask for rates again, and the ones there stay in use`() {
        openAndLoad()
        waitFor("rate") { "USD" in state.rates }
        quotes.value = mapOf("AAA.XX" to Quote("AAA.XX", 1.0, 0.0, 0.0, "USD", "Invented", "2026-12-23"))
        settle()
        assertEquals("a quote does not ask again", listOf("USD"), ratesAsked)

        val first = rate
        rateHold = CompletableDeferred()
        rate = listOf("2026-12-23" to 24.0)
        viewModel.close()
        viewModel.open()
        waitFor("asked on opening") { ratesAsked.size == 2 }
        assertFalse("nothing on screen waits for it", state.ratesPending)
        assertEquals(first, state.rates["USD"])
        rateHold!!.complete(Unit)
        waitFor("the newer rate") { state.rates["USD"] == rate }

        rate = emptyList()
        viewModel.refresh()
        waitFor("asked on Refresh") { ratesAsked.size == 3 }
        settle()
        assertEquals(listOf("2026-12-23" to 24.0), state.rates["USD"])
        assertFalse(state.ratesFailed)
    }

    @Test
    fun `a rate that arrives after a failed request is no longer missing`() {
        rate = emptyList()
        rateHold = CompletableDeferred()
        openAndLoad()
        waitFor("asked") { ratesAsked.size == 1 }
        viewModel.refresh()
        waitFor("read again") { api.gets == 2 && !state.refreshing }
        rateHold!!.complete(Unit)
        waitFor("failed") { state.ratesFailed }

        rate = listOf("2025-12-31" to 23.0)
        quotes.value = mapOf("AAA.XX" to Quote("AAA.XX", 1.0, 0.0, 0.0, "USD", "Invented", "2026-12-23"))
        waitFor("rate") { "USD" in state.rates }
        assertFalse(state.ratesFailed)
    }

    @Test
    fun `refresh asks for a run`() {
        openAndLoad()
        viewModel.refresh()
        waitFor("run and read") { api.refreshes == 1 && api.gets == 2 && !state.refreshing }
    }

    @Test
    fun `a failed rate leaves the figures, and the next open asks again`() {
        rate = emptyList()
        openAndLoad()
        waitFor("rate failed") { state.ratesFailed }

        assertEquals(5.0, state.kept!!.answer.companies.getValue("AAA.XX").annual.getValue("2025-12-31").revenue!!, 0.0)
        assertFalse(state.ratesPending)
        quotes.value = mapOf("AAA.XX" to Quote("AAA.XX", 1.0, 0.0, 0.0, "USD", "Invented", "2026-12-23"))
        settle()
        assertEquals("a quote does not retry", listOf("USD"), ratesAsked)

        rate = listOf("2025-12-31" to 23.0)
        viewModel.close()
        viewModel.open()
        waitFor("rate") { "USD" in state.rates }
        assertEquals(listOf("USD", "USD"), ratesAsked)
        assertFalse(state.ratesFailed)
    }

    @Test
    fun `the currencies of quotes and prices get their rates, CZK never`() {
        openAndLoad()
        quotes.value = mapOf(
            "AAA.XX" to Quote("AAA.XX", 1.0, 0.0, 0.0, "GBP", "Invented", "2026-12-23"),
            "BBB.XX" to Quote("BBB.XX", 1.0, 0.0, 0.0, "CZK", "Invented", "2026-12-23"),
        )
        viewModel.loadPrices("AAA.XX", "2025-12-31")
        viewModel.loadPrices("AAA.XX", "2025-12-31")
        waitFor("rates") { state.rates.keys == setOf("USD", "GBP", "EUR") }

        assertEquals(listOf("AAA.XX"), pricesAsked)
        assertEquals("EUR", state.prices.getValue("AAA.XX").currency)
    }

    @Test
    fun `a failed rate for another holding's currency is nobody's concern`() {
        openAndLoad()
        quotes.value = mapOf("BBB.XX" to Quote("BBB.XX", 1.0, 0.0, 0.0, "CHF", "Invented", "2026-12-23"))
        waitFor("the company's rate") { "USD" in state.rates }
        settle()

        assertFalse(state.ratesFailed)
        assertEquals(listOf("USD"), ratesAsked)
    }

    @Test
    fun `after a changed server address nothing of the old server stays`() {
        openAndLoad()
        viewModel.close()
        serverUrl = "http://other.local:4000"
        api.failure = IOException("offline")

        viewModel.open()
        waitFor("failure") { state.status == ReportsStatus.UNREACHABLE }

        assertNull(state.kept)
    }

    private fun save() = viewModel.saveNewsSource("AAA.XX", "https://example.test/news")
    private val newsSave get() = state.newsSaves["AAA.XX"]

    @Test
    fun `a saved news address is followed, a refused one is not`() {
        openAndLoad()
        api.failure = IOException("offline")
        save()
        waitFor("the reason") { newsSave?.saving == false }
        assertEquals("Could not reach the server.", newsSave?.reason)
        assertEquals(1, api.gets)

        api.failure = null
        save()
        assertNull(newsSave?.reason)
        waitFor("the new headlines") { api.gets == 2 }
        assertNull(newsSave?.reason)
    }

    @Test
    fun `a save goes on while the screen is turned and is followed`() {
        openAndLoad()
        api.hold = CompletableDeferred()
        save()
        settle()
        viewModel.close()
        viewModel.open()
        settle()
        assertEquals(true, newsSave?.saving)
        save() // Not sent twice.
        settle()
        assertEquals(1, api.saves)
        val gets = api.gets

        api.hold!!.complete(Unit)
        waitFor("the new headlines") { api.gets > gets }
        assertEquals(false, newsSave?.saving)
    }

    @Test
    fun `a save that ends after the screen was left is followed on the next opening`() {
        openAndLoad()
        api.hold = CompletableDeferred()
        save()
        settle()
        viewModel.close()
        api.hold!!.complete(Unit)
        waitFor("the answer") { newsSave?.saving == false }
        assertEquals(1, api.gets)

        viewModel.open()
        waitFor("the new headlines") { api.gets == 2 }
    }

    @Test
    fun `a reason can be dismissed`() {
        api.failure = IOException("offline")
        save()
        waitFor("the reason") { newsSave?.reason != null }
        viewModel.clearNewsReason("AAA.XX")
        assertNull(newsSave?.reason)
    }

    @Test
    fun `views are switched`() {
        viewModel.setView(com.stocktracker.core.calc.ReportView.SLICE)
        viewModel.setCzk(true)
        assertEquals(com.stocktracker.core.calc.ReportView.SLICE, state.view)
        assertTrue(state.czk)
    }

    @Test
    fun `a late answer for an older end is dropped`() {
        val older = CompletableDeferred<TickerHistoryResult>()
        val newer = CompletableDeferred<TickerHistoryResult>()
        prices = { end -> if (end == "2024-12-31") older.await() else newer.await() }
        viewModel.loadPrices("AAA.XX", "2024-12-31")
        viewModel.loadPrices("AAA.XX", "2020-12-31")

        newer.complete(TickerHistoryResult(listOf("2020-12-31" to 1.0, "2025-12-31" to 10.0), "EUR"))
        settle()
        older.complete(TickerHistoryResult(listOf("2025-12-31" to 10.0), "EUR"))
        settle()

        assertEquals(2, state.prices.getValue("AAA.XX").points.size)
    }

    @Test
    fun `an empty reload keeps the prices and the next opening tries again`() {
        viewModel.loadPrices("AAA.XX", "2024-12-31")
        settle()
        prices = { TickerHistoryResult(emptyList(), null) }
        viewModel.loadPrices("AAA.XX", "2020-12-31")
        settle()
        assertEquals("EUR", state.prices.getValue("AAA.XX").currency)

        viewModel.loadPrices("AAA.XX", "2020-12-31")
        settle()
        assertEquals(3, pricesAsked.size)
    }
}
