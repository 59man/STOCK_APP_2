package com.stocktracker.feature.portfolio

import androidx.compose.ui.test.junit4.createComposeRule
import com.stocktracker.core.designsystem.StockTrackerTheme
import com.stocktracker.core.calc.ReturnPeriod
import com.stocktracker.core.calc.marketDay
import com.stocktracker.core.calc.nextMarketDays
import com.stocktracker.core.model.InstrumentProfile
import com.stocktracker.core.model.SortOrder
import com.stocktracker.core.model.TradingPeriod
import com.stocktracker.core.model.TradingPeriods
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the dense parts of the list at every phone width and system font scale the app
 * realistically meets, and fails if anything is silently cut off.
 *
 * Robolectric's `qualifiers` drive the width and `fontScale` the text size, one combination
 * per parameterised run — `createComposeRule` allows a single `setContent` per test, so a loop
 * inside one test would fail on the second iteration.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp")
class LayoutMatrixTest(
    private val qualifiers: String,
    private val fontScale: Float,
) {
    @get:Rule val composeTestRule = createComposeRule()

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} fontScale={1}")
        fun cases(): List<Array<Any>> = listOf(320, 360, 411).flatMap { width ->
            listOf(1.0f, 1.3f, 2.0f).map { scale ->
                arrayOf<Any>("w${width}dp-h800dp", scale)
            }
        }
    }

    /** The real portfolio holds all of this: a long name, a big number, a signed loss. */
    private val hostileRow = fakeRow(
        ticker = "EXUS.DE",
        name = "Xtrackers MSCI World ex USA UCITS ETF 1C USD",
        currentValue = 12_345_678.90,
        totalReturn = -98_765.43,
        dailyChange = -1_234.56,
    )

    private fun applyConfig(heightDp: Int = 800) {
        org.robolectric.RuntimeEnvironment.setQualifiers("+${qualifiers.substringBefore("-h")}-h${heightDp}dp")
        org.robolectric.RuntimeEnvironment.setFontScale(fontScale)
    }

    @Test
    fun positionCard_isNeverClipped() {
        applyConfig()
        composeTestRule.setContent {
            StockTrackerTheme {
                PositionCard(
                    row = hostileRow,
                    displayCurrency = "CZK",
                    rates = mapOf("CZK" to 1.0, "USD" to 23.0),
                    onOpenDetail = {},
                )
            }
        }
        composeTestRule.assertNoClippedText()
    }

    @Test
    fun lotCard_isNeverClipped() {
        applyConfig()
        composeTestRule.setContent {
            StockTrackerTheme {
                LotCard(
                    lot = fakePosition(quantity = 1234.5678, buyPrice = 43_210.67, currency = "CZK", broker = "Trading 212", sellPrice = 1_234.5, sellDate = "2026-09-23"),
                    pnl = com.stocktracker.core.calc.LotPnl(-1_234_567.89, -97.1), pnlCurrency = "CZK",
                    onEdit = {}, onCopy = {}, onDelete = {},
                )
            }
        }
        composeTestRule.assertNoClippedText()
        for (action in listOf("Delete", "Copy", "Edit")) composeTestRule.assertTextNotTruncated(action)
        composeTestRule.assertTextNotTruncated("-1,234,567.89 CZK")
    }

    @Test
    fun sortChips_areNeverClipped() {
        applyConfig()
        composeTestRule.setContent {
            StockTrackerTheme {
                SortChips(PortfolioListUiState(sortOrder = SortOrder(), isLoading = false), {})
            }
        }
        composeTestRule.assertNoClippedText()
        composeTestRule.assertTextNotTruncated("Name")
    }

    /**
     * The Essentials grid and the market-hours blocks are the densest new UI in the app.
     *
     * Rendered on a tall surface because the real screen scrolls: on an 800dp one the section
     * simply runs off the bottom, which reads as vertical clipping without being a defect.
     */
    @Test
    fun instrumentInfo_isNeverClipped() {
        applyConfig(heightDp = 2400)
        val zone = ZoneId.of("Europe/Prague")
        val periods = TradingPeriods(
            pre = TradingPeriod(1789707600, 1789714800),
            regular = TradingPeriod(1789714800, 1789745400),
            post = TradingPeriod(1789745400, 1789756200),
        )
        val today = marketDay(periods, zone)
        composeTestRule.setContent {
            StockTrackerTheme {
                InstrumentInfoSection(
                    state = InstrumentInfoUiState(
                        profile = InstrumentProfile(
                            ticker = "EXUS.DE",
                            exchange = "NASDAQ Global Select Market",
                            instrumentType = "ETF",
                            currency = "EUR",
                            tradingPeriods = periods,
                            fiftyTwoWeekHigh = 12_345_678.90,
                            fiftyTwoWeekLow = 32.84,
                            description = "Sleduje index rozvinutých trhů mimo Spojené státy.",
                            fundFamily = "DWS Investment S.A. (ETF)",
                            expenseRatio = 0.0015,
                            totalNetAssets = 76_148_900.0,
                        ),
                        today = today,
                        nextDays = today?.let { nextMarketDays(it, 4) }.orEmpty(),
                        returns = mapOf(ReturnPeriod.D1 to -0.25, ReturnPeriod.Y1 to 123.45),
                        zone = zone,
                        loading = false,
                    ),
                    isin = "IE000YC7FPB6",
                    distributionType = "Accumulating",
                )
            }
        }
        composeTestRule.assertNoClippedText()
    }

    /** Fractional crypto-sized quantities, a big average price, two brokers, a sold lot. */
    @Test
    fun positionFacts_areNeverClipped() {
        applyConfig(heightDp = 1600)
        val lots = listOf(
            fakePosition(id = "a", quantity = 1234.5678, buyPrice = 98_765.43, buyDate = "2021-03-04", broker = "Interactive Brokers", isin = "IE00BK5BQT80"),
            fakePosition(id = "b", quantity = 0.1234, buyPrice = 12.0, buyDate = "2022-01-01", broker = "Trading 212", sellPrice = 20.0, sellDate = "2024-01-01"),
        )
        composeTestRule.setContent {
            StockTrackerTheme {
                PositionFactsSection(
                    row = fakeRow(positions = lots, costBasis = 1_234_567.0, totalReturn = -98_765.43),
                    displayCurrency = "CZK",
                    rates = mapOf("CZK" to 1.0, "USD" to 23.0),
                )
            }
        }
        composeTestRule.assertNoClippedText()
    }

    /** Every type held at once is the widest the chip row gets; it scrolls, labels must stay whole. */
    @Test
    fun chartTypeChips_keepTheirLabels() {
        applyConfig()
        composeTestRule.setContent {
            StockTrackerTheme {
                TypeFilterChips(
                    heldTypes = com.stocktracker.core.calc.TYPE_ORDER,
                    filter = setOf(com.stocktracker.core.model.PositionType.ETF),
                    onAll = {},
                    onToggle = {},
                )
            }
        }
        composeTestRule.assertTextNotTruncated("All")
        composeTestRule.assertTextNotTruncated("Stock")
        composeTestRule.assertTextNotTruncated("ETF")
    }

    @Test
    fun taxCard_isNeverClipped() {
        applyConfig(heightDp = 1600)
        val lot = fakePosition(ticker = "EXUS.DE", quantity = 1234.5678, buyDate = "2025-01-01")
        composeTestRule.setContent {
            StockTrackerTheme {
                TaxCardContent(
                    years = listOf(
                        com.stocktracker.core.calc.YearSummary(2025, 98_765.0, -12_345_678.9, 1_234_567.8, true),
                        com.stocktracker.core.calc.YearSummary(2024, 1_234_567.0, 12_345.0, 0.0, false),
                    ),
                    upcoming = listOf(lot to com.stocktracker.core.calc.lotTaxStatus(lot, "2026-09-25")),
                )
            }
        }
        composeTestRule.assertNoClippedText()
        composeTestRule.assertTextNotTruncated("≤ 100k proceeds")
    }

    @Test
    fun dividendForecast_isNeverClipped() {
        applyConfig(heightDp = 1200)
        composeTestRule.setContent {
            StockTrackerTheme {
                DividendForecastContent(
                    entries = listOf(
                        com.stocktracker.core.calc.ForecastEntry("EXUS.DE", "2027-05-26", 12_345_678.9, "EUR"),
                        com.stocktracker.core.calc.ForecastEntry("8306.T", "2027-03-30", 583.49, "CZK"),
                    ),
                    displayCurrency = "CZK",
                ) { amount, _ -> amount }
            }
        }
        composeTestRule.assertNoClippedText()
    }

    @Test
    fun priceAlerts_areNeverClipped() {
        applyConfig(heightDp = 1200)
        composeTestRule.setContent {
            StockTrackerTheme {
                PriceAlertsContent(
                    alerts = listOf(
                        com.stocktracker.core.model.PriceAlert("a", "EXUS.DE", true, 12_345_678.9, "CZK", armed = false),
                        com.stocktracker.core.model.PriceAlert("b", "EXUS.DE", false, 31.5, "EUR", armed = true),
                    ),
                    onAdd = {},
                    onDelete = {},
                )
            }
        }
        composeTestRule.assertNoClippedText()
        composeTestRule.assertTextNotTruncated("Remove")
    }

    @Test
    fun topBarActions_keepTheirLabels() {
        applyConfig()
        composeTestRule.setContent {
            StockTrackerTheme {
                PortfolioListScreen(
                    uiState = PortfolioListUiState(
                        activePortfolioId = "p1",
                        rows = listOf(hostileRow),
                        isLoading = false,
                    ),
                    onAction = {},
                    onOpenImport = {},
                    onOpenConflicts = {},
                    onOpenPositionDetail = {},
                    onExport = {},
                    onAddPosition = {},
                )
            }
        }
        composeTestRule.assertTextNotTruncated("Import")
        composeTestRule.assertTextNotTruncated("Export")
        composeTestRule.assertNoClippedText()
    }

    @Test
    fun companyReportCard_isNeverClipped() {
        applyConfig(heightDp = 1600)
        composeTestRule.setContent {
            WithoutImageRequests {
                CompanyReportCard(
                    row = fakeRow(ticker = "AAA.XX", name = "An Invented Holding Company With A Very Long Name Incorporated"),
                    figures = hostileFigures(),
                    czk = false,
                    onOpen = {},
                    staleSince = "2026-12-01T06:00:00.000Z",
                )
            }
        }
        composeTestRule.assertNoClippedText()
        for (text in listOf("-2.50B", "doubtful", "latest year", "Operating")) composeTestRule.assertTextNotTruncated(text)
    }


    /** A tall surface, as the screen scrolls; the price chart loads from the internet and is stood in for. */
    @Test
    fun companyReportDetail_isNeverClipped() {
        applyConfig(heightDp = 5000)
        val period = com.stocktracker.core.model.PeriodFigures(
            currency = "USD", revenue = 70e9, ebit = -2.5e9, depreciation = 1e8, earnings = -2.5e9,
            shares = 1e8, operatingCashFlow = -2.5e9, investmentSpending = -1e9, netCashFlow = -2.5e9,
        )
        val report = com.stocktracker.core.model.CompanyReport(
            annual = mapOf("2025-12-31" to period, "2024-12-31" to period.copy(revenue = 4e9)),
        )
        composeTestRule.setContent {
            WithoutImageRequests {
                CompanyReportDetailScreen(
                    ticker = "AAA.XX",
                    portfolio = PortfolioListUiState(
                        rows = listOf(fakeRow(ticker = "AAA.XX", name = "A Company With A Very Long Legal Name Incorporated")),
                        isLoading = false,
                    ),
                    reports = CompanyReportsUiState(
                        kept = com.stocktracker.core.data.KeptReports(
                            "http://nas.local:4000", 0L,
                            com.stocktracker.core.model.ReportsAnswer(companies = mapOf("AAA.XX" to report)),
                        ),
                        status = com.stocktracker.core.data.ReportsStatus.OK,
                        prices = mapOf("AAA.XX" to com.stocktracker.core.network.TickerHistoryResult(emptyList(), null)),
                    ),
                    priceChart = { _, _ -> },
                )
            }
        }
        composeTestRule.assertNoClippedText()
        for (text in listOf("-2.50B", "70.00B", "doubtful", "Whole company", "Operating cash flow", "Save")) {
            composeTestRule.assertTextNotTruncated(text)
        }
    }
}
