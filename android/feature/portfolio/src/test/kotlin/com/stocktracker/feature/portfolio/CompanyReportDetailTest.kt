package com.stocktracker.feature.portfolio

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.stocktracker.core.calc.ReportView
import com.stocktracker.core.data.KeptReports
import com.stocktracker.core.data.ReportsStatus
import com.stocktracker.core.model.CompanyNews
import com.stocktracker.core.model.CompanyReport
import com.stocktracker.core.model.NewsItem
import com.stocktracker.core.model.PeriodFigures
import com.stocktracker.core.model.ReportError
import com.stocktracker.core.model.ReportsAnswer
import com.stocktracker.core.network.TickerHistoryResult
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private fun year(revenue: Double? = 4e9, currency: String? = "USD") =
    PeriodFigures(currency = currency, revenue = revenue, earnings = 5e8, shares = 1e8)

private val twoYears = mapOf("2025-12-31" to year(4e9), "2024-12-31" to year(3e9))

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h4000dp")
class CompanyReportDetailTest {
    @get:Rule val composeTestRule = createComposeRule()

    private var portfolio by mutableStateOf(
        PortfolioListUiState(activePortfolioId = "p1", rows = listOf(fakeRow(ticker = "AAA.XX", name = "Company AAA")), isLoading = false),
    )
    private var reports by mutableStateOf(state(CompanyReport(annual = twoYears)))
    private val opened = mutableListOf<String>()
    private var openFails = false
    private val saved = mutableListOf<Pair<String, String>>()
    private var refusal: String? = null
    private var cleared = 0
    private val views = mutableListOf<ReportView>()
    private val pricesAsked = mutableListOf<Pair<String, String?>>()
    private var backs = 0

    private fun state(
        report: CompanyReport,
        news: CompanyNews? = null,
        address: String? = null,
        status: ReportsStatus = ReportsStatus.OK,
        prices: TickerHistoryResult? = TickerHistoryResult(listOf("2024-12-31" to 10.0, "2025-12-31" to 20.0), "USD"),
    ) = CompanyReportsUiState(
        kept = KeptReports(
            "http://nas.local:4000", fetchedAt = 1_797_919_200_000L,
            answer = ReportsAnswer(
                companies = mapOf("AAA.XX" to report),
                news = news?.let { mapOf("AAA.XX" to it) }.orEmpty(),
                newsSources = address?.let { mapOf("AAA.XX" to it) }.orEmpty(),
            ),
        ),
        status = status,
        prices = prices?.let { mapOf("AAA.XX" to it) }.orEmpty(),
    )

    private fun show() = composeTestRule.setContent { Screen() }

    private fun setSave(save: NewsSave?) {
        reports = reports.copy(newsSaves = save?.let { mapOf("AAA.XX" to it) }.orEmpty())
    }

    @Composable
    private fun Screen() {
        val handler = object : UriHandler {
            override fun openUri(uri: String) {
                if (openFails) throw IllegalArgumentException("no app")
                opened += uri
            }
        }
        CompositionLocalProvider(LocalUriHandler provides handler) {
            WithoutImageRequests {
                CompanyReportDetailScreen(
                    ticker = "AAA.XX",
                    portfolio = portfolio,
                    reports = reports,
                    onView = { views += it; reports = reports.copy(view = it) },
                    onCzk = { reports = reports.copy(czk = it) },
                    onLoadPrices = { ticker, end -> pricesAsked += ticker to end },
                    onSaveNewsSource = { ticker, address ->
                        saved += ticker to address
                        setSave(NewsSave(reason = refusal))
                    },
                    onClearNewsReason = { cleared++; setSave(reports.newsSaves[it]?.copy(reason = null)) },
                    onBack = { backs++ },
                    priceChart = { ticker, currency -> Text("chart of $ticker in $currency") },
                )
            }
        }
    }

    private fun shown(text: String) = composeTestRule.onNodeWithText(text).assertIsDisplayed()
    private fun gone(text: String) = composeTestRule.onNodeWithText(text, substring = true).assertDoesNotExist()
    private fun chip(text: String) = composeTestRule.onNode(hasText(text) and hasClickAction()).performScrollTo()
    private fun chart(description: String) = composeTestRule.onNodeWithContentDescription(description).assertExists()

    @Test
    fun `year, quarter and figure choice change the chart`() {
        reports = state(
            CompanyReport(annual = twoYears, quarterly = mapOf("2026-03-31" to year(1e9), "2025-09-30" to year(2e9))),
        )
        show()
        shown("Company AAA")
        shown("Revenue, whole company, USD")
        chart("Dec 2024 3.00B, Dec 2025 4.00B")

        chip("Quarter").performClick()
        chart("Sep 2025 2.00B, Mar 2026 1.00B")

        chip("Earnings").performClick()
        shown("Earnings, whole company, USD")
        chart("Sep 2025 500.00M, Mar 2026 500.00M")

        chip("Per share").performClick()
        assertEquals(listOf(ReportView.SHARE), views)
        shown("Earnings, per share, USD")
        chart("Sep 2025 5.00, Mar 2026 5.00")

        chip("Year").performClick()
        chip("EPS").performClick()
        shown("EPS, USD")
        chip("P/E").performClick()
        chart("Dec 2024 2.0, Dec 2025 4.0")
        chip("Price at period end").performClick()
        shown("Price at period end, USD")
        chart("Dec 2024 10.00, Dec 2025 20.00")
    }

    @Test
    fun `all ten figures are in the table`() {
        // With EBIT, or the company counts as a lender and its cash flow name carries a mark.
        reports = state(CompanyReport(annual = twoYears.mapValues { it.value.copy(ebit = 1e8) }))
        show()
        shown("Dec 2025 · USD")
        shown("Dec 2024 · USD")
        val names = listOf(
            "Revenue", "EBIT", "EBITDA", "Earnings", "EPS", "P/E", "Price at period end",
            "Operating cash flow", "Free cash flow", "Net cash flow",
        )
        // Each is a chip and the name of a row.
        for (name in names) composeTestRule.onAllNodesWithText(name).assertCountEquals(2)
        val tops = names.map { composeTestRule.onAllNodesWithText(it)[1].getUnclippedBoundsInRoot().top }
        assertEquals(tops.sorted(), tops)
        shown("EBITDA, EPS, P/E and free cash flow are calculated.")
        gone("My slice: the shares")
        chip("My slice").performClick()
        shown("My slice: the shares you held at the end of each period")
    }

    @Test
    fun `an explanation opens under its row`() {
        reports = state(CompanyReport(annual = mapOf("2025-12-31" to year(70e9), "2026-12-31" to year(4e9))))
        show()
        // Without any EBIT the company counts as a lender.
        composeTestRule.onNodeWithText("Operating cash flow ⓘ").performClick()
        shown(LENDER_NOTE)
        composeTestRule.onAllNodesWithText("doubtful")[0].performClick()
        shown("source value looks wrong (source value, whole company: 70.00B USD)")
    }

    @Test
    fun `tapping a headline opens its address`() {
        val news = CompanyNews(
            items = listOf(
                NewsItem("https://news.test/one", "First headline", "2026-12-01"),
                NewsItem("javascript:alert(1)", "Odd headline", "2026-11-30"),
            ),
        )
        reports = state(CompanyReport(annual = twoYears), news, "https://news.test")
        show()
        shown("1 Dec 2026")
        composeTestRule.onNodeWithText("First headline").performClick()
        composeTestRule.onNodeWithText("Odd headline").performClick()
        assertEquals(listOf("https://news.test/one"), opened)

        openFails = true
        composeTestRule.onNodeWithText("First headline").performClick()
        shown("First headline")
    }

    @Test
    fun `a refused news address shows the reason under the field`() {
        refusal = "That address is not on the public internet."
        show()
        shown("No news page set for this company.")
        composeTestRule.onNode(hasSetTextAction()).performTextReplacement(" http://10.0.0.1 ")
        composeTestRule.onNodeWithText("Save").performClick()
        assertEquals(listOf("AAA.XX" to "http://10.0.0.1"), saved)
        shown("That address is not on the public internet.")
        val field = composeTestRule.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        val reason = composeTestRule.onNodeWithText(refusal!!).getUnclippedBoundsInRoot()
        assert(reason.top >= field.bottom)

        // An answer that arrives later leaves the typed text alone.
        reports = state(CompanyReport(annual = twoYears), address = "https://news.test")
        composeTestRule.onNode(hasSetTextAction()).assertTextContains(" http://10.0.0.1 ")
        shown("The news page has not been checked yet.")

        // The reason was about the old text.
        composeTestRule.onNode(hasSetTextAction()).performTextReplacement("http://10.0.0.2")
        gone("That address is not on the public internet.")
    }

    @Test
    fun `the address field follows the answer until the first keystroke`() {
        val restoration = StateRestorationTester(composeTestRule)
        restoration.setContent { Screen() }
        val field = composeTestRule.onNode(hasSetTextAction())
        reports = state(CompanyReport(annual = twoYears), address = "https://news.test")
        field.assertTextContains("https://news.test")

        field.performTextReplacement("")
        reports = state(CompanyReport(annual = twoYears), address = "https://other.test")
        composeTestRule.onNodeWithText("https://other.test").assertDoesNotExist()

        field.performTextReplacement("https://typed.test")
        restoration.emulateSavedInstanceStateRestore()
        reports = state(CompanyReport(annual = twoYears), address = "https://third.test")
        field.assertTextContains("https://typed.test")
    }

    @Test
    fun `an untouched field saves the address it shows`() {
        show()
        reports = state(CompanyReport(annual = twoYears), address = "https://news.test")
        composeTestRule.onNodeWithText("Save").performClick()
        assertEquals(listOf("AAA.XX" to "https://news.test"), saved)
    }

    @Test
    fun `a reason is dropped when the company is opened, not when the phone is turned`() {
        setSave(NewsSave(reason = "Could not reach the server."))
        val restoration = StateRestorationTester(composeTestRule)
        restoration.setContent { Screen() }
        gone("Could not reach the server.")
        setSave(NewsSave(reason = "Could not reach the server."))
        restoration.emulateSavedInstanceStateRestore()
        shown("Could not reach the server.")
        assertEquals(1, cleared)

        setSave(NewsSave(saving = true))
        composeTestRule.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test
    fun `the chosen figure is in view after the screen comes back`() {
        val restoration = StateRestorationTester(composeTestRule)
        restoration.setContent { Screen() }
        chip("Net cash flow").performClick()
        chip("Revenue")
        composeTestRule.onNode(hasText("Net cash flow") and hasClickAction()).assertIsNotDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        composeTestRule.onNode(hasText("Net cash flow") and hasClickAction()).assertIsDisplayed()
    }

    @Test
    fun `a row is only as tall as it needs and centred`() {
        show()
        fun row(name: String) = composeTestRule.onAllNodesWithText(name)[1].getUnclippedBoundsInRoot()
        val name = row("Revenue")
        val value = composeTestRule.onNodeWithText("4.00B").getUnclippedBoundsInRoot()
        assertEquals((name.top + name.bottom).value, (value.top + value.bottom).value, 2f)
        assert(row("EBIT").top - name.top < 40.dp) { "rows are ${row("EBIT").top - name.top} apart" }
    }

    @Test
    fun `no headlines gives a link to the page`() {
        fun failed(code: String) = CompanyNews(error = ReportError(code, "2026-12-22T06:00:00.000Z"))
        reports = state(CompanyReport(annual = twoYears), failed("no-items"), "https://news.test")
        show()
        shown("No headlines were found on the news page.")
        composeTestRule.onNodeWithText("Open the news page").performClick()
        assertEquals(listOf("https://news.test"), opened)

        for ((code, words) in listOf(
            "refused" to "The news page refused the request.",
            "unreachable" to "The news page could not be reached.",
            "bad-address" to "The news page leads to an address that is not on the public internet.",
            "something-new" to "The news page could not be reached.",
        )) {
            reports = state(CompanyReport(annual = twoYears), failed(code), "https://news.test")
            shown(words)
        }
    }

    @Test
    fun `quarters with only a share count are left out`() {
        val countOnly = PeriodFigures(shares = 1e8)
        reports = state(CompanyReport(annual = twoYears, quarterly = mapOf("2026-06-30" to countOnly)))
        show()
        chip("Quarter").performClick()
        shown("No quarterly figures.")
        gone("Jun 2026")
        gone("are calculated")

        reports = state(CompanyReport(annual = mapOf("2025-12-31" to countOnly), quarterly = twoYears))
        chip("Year").performClick()
        shown("No yearly figures.")
    }

    @Test
    fun `bars of another currency are left out and the note says so`() {
        reports = state(
            CompanyReport(annual = mapOf("2025-12-31" to year(4e9), "2024-12-31" to year(3e9, "EUR"))),
        )
        val note = "Periods in another currency are only in the table. Choose CZK to compare them."
        show()
        chart("Dec 2024 other currency, Dec 2025 4.00B")
        shown(note)
        shown("Dec 2024 · EUR")
        shown("3.00B")

        chip("P/E").performClick()
        gone(note)

        chip("Revenue").performClick()
        reports = reports.copy(czk = true, rates = mapOf("USD" to listOf("2025-12-31" to 20.0), "EUR" to listOf("2024-12-31" to 25.0)))
        gone(note)
        chart("Dec 2024 75.00B, Dec 2025 80.00B")
        shown("Revenue, whole company, CZK")
        shown("Dec 2024 · CZK")

        // Without a value the currency is not what keeps a period out of the chart.
        reports = state(
            CompanyReport(
                annual = mapOf("2025-12-31" to year(4e9), "2024-12-31" to year(3e9, "EUR"), "2023-12-31" to year(70e9, "EUR")),
            ),
        )
        chart("Dec 2023 doubtful, Dec 2024 other currency, Dec 2025 4.00B")
    }

    @Test
    fun `the chart names each gap like the table`() {
        reports = state(
            CompanyReport(
                annual = mapOf(
                    "2025-12-31" to year().copy(earnings = -5e8),
                    "2024-12-31" to year(),
                    "2023-12-31" to year().copy(shares = null),
                ),
            ),
        )
        show()
        chip("P/E").performClick()
        chart("Dec 2023 no share count, Dec 2024 2.0, Dec 2025 loss")

        val bars = composeTestRule.onNodeWithContentDescription("Dec 2023", substring = true)
        for ((place, words) in listOf(0 to "Dec 2023 no share count", 2 to "Dec 2025 loss")) {
            bars.performTouchInput {
                val left = 42 * density
                click(Offset(left + (width - left) * (place + 0.5f) / 3, height / 2f))
            }
            bars.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, words))
        }
    }

    @Test
    fun `no rate for P over E is explained in its own currency too`() {
        val euros = TickerHistoryResult(listOf("2024-12-31" to 10.0, "2025-12-31" to 20.0), "EUR")
        reports = state(CompanyReport(annual = twoYears), prices = euros).copy(ratesPending = true)
        show()
        gone(RATES_FAILED)

        reports = reports.copy(ratesPending = false)
        shown("No exchange rate for some dates, so some P/E figures say \"no rate\".")
        gone(RATES_FAILED)

        reports = reports.copy(ratesFailed = true)
        shown(RATES_FAILED)
        gone("for some dates")

        val rates = listOf("2024-12-31" to 20.0, "2025-12-31" to 20.0)
        reports = reports.copy(rates = mapOf("USD" to rates, "EUR" to rates), ratesFailed = false)
        gone(RATES_FAILED)
        gone("for some dates")
    }

    @Test
    fun `a figure without values says so instead of an empty chart`() {
        show()
        chip("Net cash flow").performClick()
        shown("Nothing to draw for this figure. The table below says why.")

        reports = reports.copy(czk = true, ratesPending = true)
        chip("Revenue").performClick()
        gone("Nothing to draw")
        // The chart, and revenue, earnings, EPS and price of both years.
        composeTestRule.onAllNodesWithText("…").assertCountEquals(1 + 4 * 2)
    }

    @Test
    fun `the price chart names the currency of its prices when the quote is missing`() {
        reports = state(CompanyReport(annual = twoYears, quarterly = mapOf("2024-03-31" to year())), prices = null)
        show()
        assertEquals(listOf("AAA.XX" to "2024-03-31"), pricesAsked)
        shown("Loading chart…")
        gone("chart of")
        gone("no price")

        reports = state(reports.kept!!.answer.companies.getValue("AAA.XX"), prices = TickerHistoryResult(listOf("2025-12-31" to 20.0), "EUR"))
        shown("Share price, EUR")
        shown("chart of AAA.XX in EUR")

        // Failed: the row's own currency is all there is.
        reports = state(reports.kept!!.answer.companies.getValue("AAA.XX"), prices = TickerHistoryResult(emptyList(), null))
        shown("chart of AAA.XX in USD")
        composeTestRule.onAllNodesWithText("no price").assertCountEquals(4)
    }

    @Test
    fun `saving a news address is off while the server is not reachable`() {
        show()
        composeTestRule.onNodeWithText("Save").assertIsEnabled()
        val why = "The address can be saved once the server answers."
        gone(why)
        reports = reports.copy(status = ReportsStatus.UNREACHABLE)
        composeTestRule.onNodeWithText("Save").assertIsNotEnabled()
        shown(why)
        shown("Server not reachable. Showing figures from 22 Dec 2026.")
    }

    @Test
    fun `last checked only after a failed check`() {
        reports = state(CompanyReport(checkedAt = "2026-12-20T06:00:00.000Z", annual = twoYears))
        show()
        gone("last checked")
        reports = state(
            CompanyReport(
                checkedAt = "2026-12-20T06:00:00.000Z", annual = twoYears,
                error = ReportError("rate-limited", "2026-12-22T06:00:00.000Z"),
            ),
        )
        shown("last checked 20 Dec 2026")
    }

    @Test
    fun `a company that is gone says so and leads back`() {
        show()
        val words = "No figures for this company."
        reports = state(CompanyReport())
        shown(words)
        reports = CompanyReportsUiState(status = ReportsStatus.UNREACHABLE)
        shown(words)
        reports = CompanyReportsUiState()
        shown("Loading company figures…")
        gone(words)
        reports = state(CompanyReport(annual = twoYears))
        portfolio = portfolio.copy(rows = emptyList())
        shown(words)
        composeTestRule.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, backs)
    }

    @Test
    fun `the done key saves`() {
        show()
        val field = composeTestRule.onNode(hasSetTextAction())
        field.performScrollTo().performTextReplacement("https://news.test")

        field.performImeAction()

        assertEquals(listOf("AAA.XX" to "https://news.test"), saved)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `Enter on a real keyboard saves once and stays on the screen`() {
        show()
        // A real keyboard means no touch mode, where focus that leaves the field lands on the Back arrow.
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val field = composeTestRule.onNode(hasSetTextAction())
        field.performScrollTo().performClick().performTextReplacement("https://news.test")

        field.performKeyInput { pressKey(Key.Enter) }

        assertEquals(listOf("AAA.XX" to "https://news.test"), saved)
        assertEquals(0, backs)
        field.assertIsFocused()
    }

    @Test
    @Config(qualifiers = "w891dp-h2000dp")
    fun `an explanation ends where the table ends`() {
        show()
        composeTestRule.onNodeWithText("Operating cash flow ⓘ").performClick()
        val note = composeTestRule.onNodeWithText(LENDER_NOTE).getUnclippedBoundsInRoot()
        // Two periods of 96 dp beside names of 104 dp, and the screen's padding.
        assert(note.right <= 16.dp + 104.dp + 96.dp * 2) { "the note ends at ${note.right}" }
    }
}
