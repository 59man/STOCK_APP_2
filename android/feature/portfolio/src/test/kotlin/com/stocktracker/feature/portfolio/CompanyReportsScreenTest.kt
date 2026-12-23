package com.stocktracker.feature.portfolio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.stocktracker.core.calc.Cell
import com.stocktracker.core.calc.CompanyFigures
import com.stocktracker.core.calc.FigureId
import com.stocktracker.core.calc.Gap
import com.stocktracker.core.calc.PeBasis
import com.stocktracker.core.calc.PeNow
import com.stocktracker.core.calc.PeriodRow
import com.stocktracker.core.data.KeptReports
import com.stocktracker.core.data.ReportsStatus
import com.stocktracker.core.designsystem.StockTrackerTheme
import com.stocktracker.core.model.CompanyReport
import com.stocktracker.core.model.PositionType
import com.stocktracker.core.model.Quote
import com.stocktracker.core.model.ReportError
import com.stocktracker.core.model.ReportsAnswer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** In inspection mode Coil asks for no logo, so these tests stay off the network. */
@Composable
internal fun WithoutImageRequests(darkTheme: Boolean = true, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalInspectionMode provides true) {
        StockTrackerTheme(darkTheme = darkTheme, content = content)
    }
}

/** A card with every awkward cell at once: a negative amount, a loss and a doubtful value. */
internal fun hostileFigures(lender: Boolean = true): CompanyFigures {
    val cells = mapOf(
        FigureId.REVENUE to Cell(null, Gap.DOUBTFUL, 70_000_000_000.0),
        FigureId.EBIT to Cell(-2_500_000_000.0, null),
        FigureId.EBITDA to Cell(-2_500_000_000.0, null),
        FigureId.EARNINGS to Cell(-2_500_000_000.0, null),
        FigureId.EPS to Cell(-25.0, null),
        FigureId.OPERATING_CASH_FLOW to Cell(-2_500_000_000.0, null),
        FigureId.FREE_CASH_FLOW to Cell(-2_500_000_000.0, null),
        FigureId.NET_CASH_FLOW to Cell(null, Gap.SPLIT),
    )
    val year = PeriodRow("2025-12-31", "USD", cells)
    return CompanyFigures(listOf(year), emptyList(), year, PeNow(Cell(null, Gap.LOSS), PeBasis.YEAR), lender)
}

private fun kept(vararg companies: Pair<String, CompanyReport>, running: Boolean = false) = KeptReports(
    "http://nas.local:4000",
    fetchedAt = 1_797_919_200_000L, // 2026-12-22 06:00 UTC
    answer = ReportsAnswer(checkedAt = "2026-12-22T06:00:00.000Z", running = running, companies = mapOf(*companies)),
)

private fun portfolio(vararg tickers: String) = PortfolioListUiState(
    activePortfolioId = "p1",
    rows = tickers.map { fakeRow(ticker = it, name = "Company ${it.take(3)}") },
    isLoading = false,
)

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h1600dp")
class CompanyReportsScreenTest {
    @get:Rule val composeTestRule = createComposeRule()

    private var portfolio by mutableStateOf(portfolio("AAA.XX"))
    private var reports by mutableStateOf(CompanyReportsUiState(kept("AAA.XX" to fakeReport()), ReportsStatus.OK))
    private var settingsOpened = 0
    private val opened = mutableListOf<String>()

    private fun show() = composeTestRule.setContent {
        WithoutImageRequests {
            CompanyReportsScreen(
                portfolio = portfolio,
                reports = reports,
                onOpenCompany = { opened += it },
                onOpenSettings = { settingsOpened++ },
            )
        }
    }

    private fun assertShown(text: String, substring: Boolean = false) {
        composeTestRule.onNode(hasScrollToNodeAction() and hasAnyDescendant(hasText("Refresh")))
            .performScrollToNode(hasText(text, substring = substring))
        composeTestRule.onNodeWithText(text, substring = substring).assertIsDisplayed()
    }

    private fun assertGone(text: String) = composeTestRule.onNodeWithText(text, substring = true).assertDoesNotExist()

    @Test
    fun `refresh renews the quotes as well`() {
        val actions = mutableListOf<PortfolioListAction>()
        var refreshed = 0
        composeTestRule.setContent {
            WithoutImageRequests {
                CompanyReportsScreen(portfolio, reports, onAction = { actions += it }, onRefresh = { refreshed++ })
            }
        }
        composeTestRule.onNodeWithText("Refresh").performClick()
        assertEquals(1, refreshed)
        assertEquals(listOf<PortfolioListAction>(PortfolioListAction.Refresh), actions)
    }

    @Test
    fun `each server state has its own words`() {
        reports = CompanyReportsUiState(status = ReportsStatus.NO_SERVER)
        show()
        assertShown("Set your server address in Settings to see company reports.")
        composeTestRule.onNodeWithText("Open Settings").performClick()
        assertEquals(1, settingsOpened)

        reports = CompanyReportsUiState(status = ReportsStatus.KEY_REFUSED)
        assertShown("The server refused the API key. Check it in Settings.")
        assertGone("Open Settings")

        reports = CompanyReportsUiState(status = ReportsStatus.SERVER_TOO_OLD)
        assertShown("Your server needs an update to show company reports.")

        reports = CompanyReportsUiState(status = ReportsStatus.UNREACHABLE)
        assertShown("Server not reachable.")

        reports = CompanyReportsUiState(kept("AAA.XX" to fakeReport()), ReportsStatus.UNREACHABLE)
        assertShown("Server not reachable. Showing figures from 22 Dec 2026.")
    }

    @Test
    fun `kept figures stay on screen in every failing state`() {
        show()
        for (status in ReportsStatus.entries) {
            reports = reports.copy(status = status)
            assertShown("Company AAA")
            assertShown("4.00B")
        }
    }

    @Test
    fun `loading and a server that has collected nothing yet`() {
        reports = CompanyReportsUiState()
        show()
        assertShown("Loading company figures…")
        assertGone("Not collected yet")

        reports = CompanyReportsUiState(kept(running = true), ReportsStatus.OK)
        assertShown("Collecting figures for the first time…")
        composeTestRule.onNodeWithText("Refresh").assertIsNotEnabled()

        reports = CompanyReportsUiState(kept(), ReportsStatus.OK)
        assertShown("No figures collected yet.")
        composeTestRule.onNodeWithText("Refresh").assertIsEnabled()

        // A run cut off by a lost connection must not leave Refresh off.
        reports = CompanyReportsUiState(kept(running = true), ReportsStatus.UNREACHABLE)
        composeTestRule.onNodeWithText("Refresh").assertIsEnabled()
    }

    @Test
    fun `a stock the server does not know yet is named`() {
        portfolio = portfolio("AAA.XX", " ccc.xx ")
        show()
        assertShown("Not collected yet: CCC.XX")
    }

    @Test
    fun `a stock without figures is named in one line`() {
        portfolio = portfolio("AAA.XX", "DDD.XX", "EEE.XX")
        reports = reports.copy(
            kept = kept(
                "AAA.XX" to fakeReport(),
                "DDD.XX" to CompanyReport(),
                "EEE.XX" to CompanyReport(error = ReportError("rate-limited", "2026-12-22T06:00:00.000Z")),
            ),
        )
        show()
        assertShown("No company figures: DDD.XX")
        assertShown("Could not be checked yet: EEE.XX")
    }

    @Test
    fun `a failed check is dated on the card`() {
        val failed = fakeReport().copy(
            checkedAt = "2026-12-01T06:00:00.000Z",
            error = ReportError("rate-limited", "2026-12-22T06:00:00.000Z"),
        )
        reports = reports.copy(kept = kept("AAA.XX" to failed))
        show()
        assertShown("Dec 2025 · USD")
        assertShown("last checked 1 Dec 2026")
    }

    @Test
    fun `a portfolio without stocks says so`() {
        portfolio = PortfolioListUiState(
            activePortfolioId = "p1",
            rows = listOf(fakeRow(ticker = "BBB.XX", type = PositionType.ETF)),
            isLoading = false,
        )
        show()
        assertShown("No stocks in this portfolio.")
    }

    @Test
    fun `missing rates are explained when CZK is picked`() {
        val words = "Old exchange rates could not be loaded. CZK and P/E need an internet connection."
        reports = reports.copy(ratesFailed = true)
        show()
        assertGone(words)

        reports = reports.copy(czk = true)
        assertShown(words)
        assertShown("Dec 2025 · CZK")
    }

    @Test
    fun `no rate for P over E is explained in its own currency too`() {
        val quote = Quote("AAA.XX", 1.0, 0.0, 0.0, "EUR", "Invented", "2026-12-23")
        portfolio = portfolio("AAA.XX").copy(quotes = mapOf("AAA.XX" to quote))
        reports = reports.copy(ratesPending = true)
        show()
        assertGone(RATES_FAILED)

        reports = reports.copy(ratesPending = false)
        assertShown("No exchange rate for some dates, so some P/E figures say \"no rate\".")
        assertGone(RATES_FAILED)

        reports = reports.copy(ratesFailed = true)
        assertShown(RATES_FAILED)
        assertGone("for some dates")

        val rates = listOf("2024-01-01" to 20.0, "2026-12-23" to 20.0)
        reports = reports.copy(rates = mapOf("USD" to rates, "EUR" to rates), ratesFailed = false)
        assertGone(RATES_FAILED)
        assertGone("for some dates")
    }

    @Test
    fun `CZK values and P over E wait while their rate or price loads`() {
        portfolio = portfolio("AAA.XX").let { it.copy(rows = it.rows.map { row -> row.copy(loading = true) }) }
        reports = reports.copy(czk = true, ratesPending = true)
        show()
        assertGone("no rate")
        assertGone("no price")

        reports = reports.copy(ratesPending = false)
        portfolio = portfolio("AAA.XX")
        assertTrue(composeTestRule.onAllNodes(hasText("no rate")).fetchSemanticsNodes().isNotEmpty())
        assertShown("no price")
    }

    @Test
    fun `P over E comes from the live quote`() {
        val quote = Quote("AAA.XX", 60.0, 0.0, 0.0, "USD", "Aaa", "2026-12-23")
        portfolio = portfolio.copy(quotes = mapOf("AAA.XX" to quote))
        show()
        assertShown("12.0")
        assertGone("no price")
    }

    @Test
    fun `an explanation takes the width of the card and closes on a second tap`() {
        showCard()
        val words = "For banks and lenders, cash flow mostly shows deposits and loans moving."
        val label = composeTestRule.onNodeWithText("Operating", useUnmergedTree = true).getUnclippedBoundsInRoot()

        composeTestRule.onNodeWithText("ⓘ").performClick()
        val note = composeTestRule.onNodeWithText(words, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val card = composeTestRule.onRoot().getUnclippedBoundsInRoot()
        assertTrue("under its cell", note.top > label.bottom)
        assertTrue("across the group, not one column", note.right - note.left > (card.right - card.left) * 0.8f)

        composeTestRule.onNodeWithText("ⓘ").performClick()
        composeTestRule.onNodeWithText(words, useUnmergedTree = true).assertDoesNotExist()
        assertEquals(emptyList<String>(), opened)
    }

    @Test
    fun `tapping a card opens the company`() {
        portfolio = portfolio(" aaa.xx")
        show()
        composeTestRule.onNodeWithText("4.00B").performClick()
        assertEquals(listOf("AAA.XX"), opened)
    }

    @Test
    fun `tapping a doubtful value shows its wording and the raw value`() {
        showCard()
        val words = "source value looks wrong (source value, whole company: 70.00B USD)"
        composeTestRule.onNodeWithText(words).assertDoesNotExist()
        composeTestRule.assertMinTouchTarget("doubtful")

        composeTestRule.onNodeWithText("doubtful").performClick()

        composeTestRule.onNodeWithText(words, useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("split?").performClick()
        composeTestRule.onNodeWithText("share count changed, possible split", useUnmergedTree = true).assertIsDisplayed()
        assertEquals("a note does not open the company", emptyList<String>(), opened)
    }

    @Test
    fun `a lender has the note on its cash flow`() {
        showCard()
        composeTestRule.assertMinTouchTarget("ⓘ")
        composeTestRule.onNodeWithText("ⓘ").performClick()
        composeTestRule.onNodeWithText("For banks and lenders, cash flow mostly shows deposits and loans moving.", useUnmergedTree = true)
            .assertIsDisplayed()
        assertEquals(emptyList<String>(), opened)
    }

    private fun showCard() = composeTestRule.setContent {
        WithoutImageRequests {
            CompanyReportCard(row = fakeRow(), figures = hostileFigures(), czk = false, onOpen = { opened += "AAA.XX" })
        }
    }
}
