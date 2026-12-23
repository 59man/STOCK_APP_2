# Company Reports, Android Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Show the same company figures and headlines in a fourth bottom tab of the Android app, also without a connection.

**Architecture:** The app reads `/api/reports` from the owner's server, keeps the last answer as one file, and calculates the owner's part itself with a Kotlin twin of the web module, run against the same fixture. Two screens share one view model of their own and take the picked portfolio from the existing one.

**Tech Stack:** Kotlin, Jetpack Compose, Retrofit, kotlinx.serialization, Hilt, JUnit 4, Robolectric, Roborazzi. No new dependency.

**Spec:** `docs/superpowers/specs/2026-12-23-company-reports-tab-design.md`

**Depends on:** `docs/superpowers/plans/2026-12-23-company-reports-server-web.md`, Tasks 5 and 6 for building. Its release must be live before this one ships.

## Global Constraints

- The repository is public: no holdings, real company names, news addresses or keys in code, tests, fixtures, pictures or commits. Invented tickers are `AAA.XX`, `BBB.XX`.
- No field may let anyone type in or override a company figure.
- Both apps give the same figures: a rule changed in `CompanyReports.kt` must change in `companyReports.ts` and in `cases.json`.
- No database change: Room stays at version 4. The phone never collects from the figures source.
- An unreachable or older server must not affect the other tabs.
- A kept answer older than 1 hour is reloaded when the tab opens. While the server is running a check, ask again every 3 s.
- Request bodies have no default values (`PersistJson` drops them).
- No test reaches the network. Build with `ANDROID_HOME=~/android-toolchain/sdk`.
- Branch `feat/company-reports-android` from freshly fetched `origin/main`, after the server and web part is merged. End commit messages with `Co-Authored-By: Claude Opus 5.6 <noreply@anthropic.com>`.

## Learned while building the web part

These hold where a task below says something else. The web files are the reference: `src/utils/companyReports.ts`, `src/utils/reportPrices.ts`, `src/components/ReportsTab.tsx`, `CompanyReportDetail.tsx`, `ReportCell.tsx`.

- **P/E uses the live quote only.** The row's price can be a sale, buy or manual price, and a sold holding then showed a P/E from its sale price. No quote means "no price", and "…" while it loads. The overview marks a P/E that rests on the latest year with "latest year".
- **A period's currency can be missing** (`PeriodRow.currency: String?`): some companies send only share counts per quarter. The detail leaves such periods out and says "No quarterly figures." if none remain.
- **Every amount names the currency it is shown in**, so a period reads "Dec 2025 · CZK" when CZK is picked, not the company's own currency.
- **Bars of different currencies never share an axis.** In the own currency only periods in the newest period's currency are drawn, with "Periods in another currency are only in the table. Choose CZK to compare them." P/E and CZK are not concerned.
- **A chart with nothing to draw says so:** "…" while prices or rates load, else "Nothing to draw for this figure. The table below says why."
- **The price chart is headed "Share price, USD"** and uses the currency of the loaded prices. The row's native currency is only the fallback, because without a quote it is the currency of the lot. Load the chart once that currency is known.
- **Weekly bars are dated six days later**, at the end of their week, before they are put in front of the daily ones.
- **Headline dates have no time.** Never shift them into the phone's time zone.
- **Colours, asked for by the owner on 2026-12-23:** results `#3b82f6`, price `#d97706`, cash flow `#0ea5a0`, for the headings of the groups, a light tint behind them and the bars, with clearly visible lines between groups and columns. Negative amounts and "loss" are red, positive ones keep the normal text colour. Only in Reports.
- After a 429 the server marks every company it did not reach as `rate-limited`: show its figures with "last checked <date>".

## Review Focus

1. A server that is too old answers the new address with its web page and code 200, not 404: the tab says the server needs an update. (Task 2)
2. A key that was rotated on the server: the tab says the key was refused and keeps showing the kept figures. (Task 2)
3. The server address was changed in Settings: figures kept from the other server are not shown. (Task 2)
4. The kept file is cut off, for example because the phone switched off while saving: it is ignored and loaded again. (Task 2)
5. A stock added on the phone that the server has not collected yet: it is named as "Not collected yet", not left out. (Task 4)

## Files

Kotlin paths are below `android/<module>/src/main/kotlin/com/stocktracker/<module path>/`.

| File | Responsibility |
|---|---|
| `core/model` `CompanyReport.kt` | the server's answer as data classes |
| `core/calc` `CompanyReports.kt` | all calculations |
| `core/network` `ReportsApi.kt`, `ReportPrices.kt` | routes, and daily plus weekly prices |
| `core/data` `CompanyReportsRepository.kt` | loading, the kept file, server states |
| `core/designsystem` `chart/BarChart.kt` | bars with empty places |
| `feature/portfolio` `CompanyReportsViewModel.kt`, `CompanyReportsScreen.kt`, `CompanyReportDetailScreen.kt` | the tab and the detail |

---

### Task 1: The same calculations in Kotlin

**Files:** Create `core/model` `CompanyReport.kt`, `core/calc` `CompanyReports.kt`. Test `core/calc/src/test/kotlin/com/stocktracker/core/calc/CompanyReportsTest.kt`.

**Interfaces:**
- Consumes: `test-fixtures/company-reports/cases.json`, `isClosedLot`, `PriceHistory`.
- Produces, in `core:model`, all `@Serializable` with null or empty defaults for what may be missing: `PeriodFigures`, `ReportError(code, at)`, `CompanyReport(checkedAt, error, annual, quarterly)`, `NewsItem(url, title, date)`, `CompanyNews(checkedAt, error, items)`, `ReportsAnswer(checkedAt, running, companies, news, newsSources)`.
- Produces, in `core:calc`, the web module's names and shapes:
```kotlin
enum class PeriodKind { ANNUAL, QUARTERLY }
enum class ReportView { COMPANY, SHARE, SLICE }
enum class FigureId(val id: String)          // "revenue" … "price", the ten ids of the web module
enum class Gap(val id: String)               // "no-data" … "split", the eight ids of the web module
data class Cell(val value: Double?, val gap: Gap?, val raw: Double? = null)
data class PeriodRow(val end: String, val currency: String?, val cells: Map<FigureId, Cell>)
enum class PeBasis { QUARTERS, YEAR }
data class PeNow(val cell: Cell, val basis: PeBasis?)
data class CompanyFigures(val annual: List<PeriodRow>, val quarterly: List<PeriodRow>,
    val latestYear: PeriodRow?, val peNow: PeNow, val lender: Boolean)
data class ReportInput(val report: CompanyReport, val lots: List<Position>, val view: ReportView, val czk: Boolean,
    val today: String, val rates: Map<String, PriceHistory>, val prices: PriceHistory, val priceCurrency: String?,
    val livePrice: Double?, val livePriceCurrency: String?)
data class PeriodSlot(val label: String, val value: Double?)

fun sharesHeldOn(lots: List<Position>, date: String): Double
fun valueOnOrBefore(history: PriceHistory, date: String, maxAgeDays: Long = 10): Double?
fun buildCompanyFigures(input: ReportInput): CompanyFigures
fun periodSlots(rows: List<PeriodRow>, figure: FigureId, kind: PeriodKind): List<PeriodSlot>
fun formatAmount(value: Double): String
```

- [ ] **Step 1: Write the test** that runs every group and every case of `cases.json`, reading the file as `TaxTestTest` does. The fixture's lots hold only quantity and dates, so the test fills the other `Position` fields. It fails on an unknown path in `expect` and asserts that at least 20 `build` cases ran.
- [ ] **Step 2:** `cd android && ./gradlew :core:calc:test --tests '*CompanyReportsTest'`. Expected: FAIL, unresolved names.
- [ ] **Step 3: Implement** as a field-for-field port of `src/utils/companyReports.ts`. Always format with `Locale.US`.
- [ ] **Step 4:** Same command. Expected: PASS with the fixture unchanged (`git diff --stat test-fixtures` is empty).
- [ ] **Step 5: Commit** `feat(android): company report calculations on the shared cases`

### Task 2: Loading and keeping the answer

**Files:** Create `core/network` `ReportsApi.kt`, `core/data` `CompanyReportsRepository.kt`. Modify `core/network` `PersistApiFactory.kt` (add `createReportsApi`) and `core/data` `di/DataModule.kt` (provide both, as at line 86). Test `ReportsApiTest.kt` and `CompanyReportsRepositoryTest.kt` in the two modules.

**Interfaces, produces:**
```kotlin
@Serializable data class NewsSourceBody(val ticker: String, val address: String)
interface ReportsApi {
    @GET("api/reports") suspend fun get(): Response<ResponseBody>
    @POST("api/reports/refresh") suspend fun refresh(): Response<ResponseBody>
    @PUT("api/reports/news-source") suspend fun setNewsSource(@Body body: NewsSourceBody): Response<ResponseBody>
}
enum class ReportsStatus { OK, NO_SERVER, KEY_REFUSED, SERVER_TOO_OLD, UNREACHABLE }
@Serializable data class KeptReports(val serverUrl: String, val fetchedAt: Long, val answer: ReportsAnswer)
class CompanyReportsRepository(api: ReportsApi, file: File, serverUrl: suspend () -> String, now: () -> Long) {
    suspend fun kept(): KeptReports?                                       // null when from another server or unreadable
    fun isStale(kept: KeptReports?): Boolean                               // null, or more than 3_600_000 ms old
    suspend fun fetch(): ReportsStatus                                     // OK also saves the answer
    fun refresh(): Flow<ReportsStatus>                                     // asks for a run, then fetches every 3 s until it ends
    suspend fun saveNewsSource(ticker: String, address: String): String?   // null when saved, else the reason
}
```

- [ ] **Step 1: Write the failing tests**

```kotlin
// ReportsApiTest, MockWebServer like DeviceApiTest
@Test fun `the news address body carries both fields`()    // {"ticker":"AAA.XX","address":""}, PUT /api/reports/news-source, key header
// CompanyReportsRepositoryTest, fake ReportsApi, file in a temp folder
@Test fun `a good answer is kept and read back without a connection`()
@Test fun `a web page with code 200 means the server is too old`()   // text/html body: SERVER_TOO_OLD, kept file unchanged
@Test fun `404 means the server is too old`()
@Test fun `401 means the key was refused and the kept answer stays`()
@Test fun `an exception or a 500 is unreachable and the kept answer stays`()
@Test fun `no server address sends nothing`()                        // NO_SERVER, 0 calls
@Test fun `an answer kept from another server is not used`()
@Test fun `a cut-off file is ignored`()
@Test fun `an answer is stale after one hour`()                      // 3_600_000 ms: false, 3_600_001: true
@Test fun `refresh keeps asking until the run ends`()                // running, running, done: 3 fetches, 6 s of virtual time
@Test fun `refresh stops at the first failure`()
@Test fun `a refused news address gives the server's reason`()       // 400 {"error":"This address is not on the public internet."}
```

- [ ] **Step 2:** `./gradlew :core:network:test --tests '*ReportsApiTest' :core:data:test --tests '*CompanyReportsRepositoryTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.** Anything that is not `application/json` counts as too old. Write the file to a temporary name and rename it. The file is `filesDir/company-reports.json`. A news address that cannot be sent gives "Could not reach the server."
- [ ] **Step 4:** Same command. Expected: PASS.
- [ ] **Step 5: Commit** `feat(android): load company reports and keep the last answer`

### Task 3: Bars with empty places, and prices

**Files:** Create `core/designsystem` `chart/BarChart.kt`, `core/network` `ReportPrices.kt`. Test `feature/portfolio/src/test/…/BarChartTest.kt` (that module already tests chart helpers) and `core/network/src/test/…/ReportPricesTest.kt`.

**Interfaces, produces:**
```kotlin
fun barRange(values: List<Double?>): Pair<Double, Double>        // lowest and highest, always with zero inside
@Composable fun BarChart(values: List<Double?>, labels: List<String>, color: Color, modifier: Modifier = Modifier, valueFormatter: (Double) -> String = ::formatChartValue)
suspend fun loadReportPrices(ticker: String, oldestEnd: String?,
    load: suspend (String, String) -> TickerHistoryResult = HistoryClient::fetchHistory): TickerHistoryResult
```

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun `zero is always inside the range`() {
    assertEquals(-5.0 to 10.0, barRange(listOf(10.0, -5.0, null)))
    assertEquals(0.0 to 4.0, barRange(listOf(3.0, 4.0)))
    assertEquals(-4.0 to 0.0, barRange(listOf(-3.0, -4.0)))
    assertEquals(0.0 to 1.0, barRange(listOf(null, 0.0)))
}
@Test fun `a missing period is spoken as no data, not as zero`()     // content description "2025-06 no data"
@Test fun `tapping a bar shows its value`()
@Test fun `five daily years are enough for newer periods`()          // one call, "5y"
@Test fun `weekly prices go in front for older periods`()            // also "max"; dated 6 days later, only dates before the first daily one
@Test fun `the daily prices survive a failure of the older ones`()
```

- [ ] **Step 2:** `./gradlew :feature:portfolio:testDebugUnitTest --tests '*BarChartTest' :core:network:test --tests '*ReportPricesTest'`. Expected: FAIL.
- [ ] **Step 3: Implement** on `Canvas` with the axis, label and tap style of `AreaLineChart`. All bars take the given group colour, below zero too, and there is nothing at all for null.
- [ ] **Step 4:** Same command. Expected: PASS.
- [ ] **Step 5: Commit** `feat(android): bar chart that can show a missing period`

### Task 4: The overview

**Files:** Create `feature/portfolio` `CompanyReportsViewModel.kt`, `CompanyReportsScreen.kt`. Modify `LayoutMatrixTest.kt`, `GoldenScreenshotTest.kt`, `PortfolioTestFixtures.kt` (add `fakeReport()`). Test `CompanyReportsScreenTest.kt`.

**Interfaces:**
- Consumes: Tasks 1 to 3, `PortfolioListUiState`, `PortfolioTabs`, `TickerLogo`, `AppCard`, `ToggleChip`, `HistoryClient.fetchFxHistory`.
- Produces:
```kotlin
data class CompanyReportsUiState(val kept: KeptReports? = null, val status: ReportsStatus? = null, val refreshing: Boolean = false,
    val view: ReportView = ReportView.COMPANY, val czk: Boolean = false, val rates: Map<String, PriceHistory> = emptyMap(),
    val ratesFailed: Boolean = false, val prices: Map<String, TickerHistoryResult> = emptyMap())   // status null while loading
class CompanyReportsViewModel { val uiState: StateFlow<CompanyReportsUiState>
    fun open(); fun refresh(); fun setView(view: ReportView); fun setCzk(on: Boolean)
    fun loadPrices(ticker: String, oldestEnd: String?); suspend fun saveNewsSource(ticker: String, address: String): String? }
@Composable fun CompanyReportsRoute(portfolioViewModel, viewModel, onOpenCompany: (String) -> Unit, onOpenSettings: () -> Unit)
@Composable internal fun CompanyReportsScreen(portfolio: PortfolioListUiState, reports: CompanyReportsUiState, …)
@Composable internal fun CompanyReportCard(row: PortfolioRow, figures: CompanyFigures, czk: Boolean, onOpen: () -> Unit)
@Composable internal fun ReportCellText(cell: Cell, figure: FigureId, modifier: Modifier = Modifier)
```

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun `each server state has its own words`()
//  NO_SERVER       "Set your server address in Settings to see company reports." with an "Open Settings" button
//  KEY_REFUSED     "The server refused the API key. Check it in Settings."
//  SERVER_TOO_OLD  "Your server needs an update to show company reports."
//  UNREACHABLE     "Server not reachable. Showing figures from <date>." with kept figures, "Server not reachable." without
@Test fun `kept figures stay on screen in every failing state`()
@Test fun `a stock the server does not know yet is named`()          // "Not collected yet: CCC.XX"
@Test fun `a stock without figures is named in one line`()           // "No company figures: DDD.XX"
@Test fun `a portfolio without stocks says so`()                     // "No stocks in this portfolio."
@Test fun `missing rates are explained when CZK is picked`()         // "Old exchange rates could not be loaded. CZK and P/E need an internet connection."
@Test fun `tapping a doubtful value shows its wording and the raw value`()
@Test fun `a lender has the note on its cash flow`()
```
In `LayoutMatrixTest`: `companyReportCard_isNeverClipped` with a long name, `-2.50B` figures and one `doubtful` cell. In `GoldenScreenshotTest`: `company_report_card.png`.

- [ ] **Step 2:** `./gradlew :feature:portfolio:testDebugUnitTest --tests '*CompanyReportsScreenTest' --tests '*LayoutMatrixTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.** Cell texts, titles, the lender note, "last checked <date>" for a company whose last check failed, and the words for a server that has collected nothing yet are those of the web plan's Task 7. The card's layout is the spec's sketch, one column fewer when the font scale is above 1.3. Live price is the quote's own price and currency, never `row.currentPrice`. The view model launches each load on its own, so a failed rate never blanks the figures. Portfolio switching goes through the existing `PortfolioTabs`.
- [ ] **Step 4:** Same command, then `:feature:portfolio:recordRoborazziDebug` and look at the new picture. Expected: PASS, and no other picture changed.
- [ ] **Step 5: Commit** `feat(android): company reports overview`

### Task 5: The detail

**Files:** Create `feature/portfolio` `CompanyReportDetailScreen.kt`. Modify `LayoutMatrixTest.kt`. Test `CompanyReportDetailTest.kt`.

**Interfaces:**
- Consumes: Tasks 1 to 4, `PriceChartCard`.
- Produces: `CompanyReportDetailRoute(ticker: String, portfolioViewModel, viewModel, onBack: () -> Unit)` and `internal fun CompanyReportDetailScreen(…)`.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun `year, quarter and figure choice change the chart`()
@Test fun `all ten figures are in the table`()
@Test fun `tapping a headline opens its address`()                   // a fake LocalUriHandler receives the url
@Test fun `a refused news address shows the reason under the field`()
@Test fun `no headlines gives a link to the page`()
@Test fun `quarters with only a share count are left out`()          // "No quarterly figures." when none remain
@Test fun `bars of another currency are left out and the note says so`()
@Test fun `a figure without values says so instead of an empty chart`()
@Test fun `the price chart names the currency of its prices when the quote is missing`()
@Test fun `saving a news address is off while the server is not reachable`()
```
In `LayoutMatrixTest`: `companyReportDetail_isNeverClipped`.

- [ ] **Step 2:** `./gradlew :feature:portfolio:testDebugUnitTest --tests '*CompanyReportDetailTest' --tests '*LayoutMatrixTest'`. Expected: FAIL.
- [ ] **Step 3: Implement** in this order from the top: the two switches, Year or Quarter, figure chips, `BarChart` fed by `periodSlots`, `PriceChartCard` with the currency of the loaded prices as both currencies, the table, the news. The table has figures as rows with a fixed first column, and periods as columns, newest first, scrolling sideways. Only `http` and `https` addresses are opened. Tests with a text field in a `Dialog` hang under a size qualifier, so the address field sits on the screen itself.
- [ ] **Step 4:** Same command. Expected: PASS.
- [ ] **Step 5: Commit** `feat(android): company report detail`

### Task 6: The tab, a check by hand, documentation, release

**Files:** Modify `app/src/main/java/com/stocktracker/app/MainActivity.kt` (`Routes` at 64, `BottomNavTabs` at 79, view model at 102, `NavHost`), `CLAUDE.md`.

- [ ] **Step 1: Add** the tab `Reports` between Portfolio and Settings and a `reportDetail/{ticker}` route that hides the bottom bar like the position detail. The view model is `by viewModels()` in the activity, so tab and detail share it. It is created on first use, so an unopened tab loads nothing.
- [ ] **Step 2:** `./gradlew test :feature:portfolio:verifyRoborazziDebug :app:assembleDebug`. Expected: all PASS.
- [ ] **Step 3: Check by hand on the emulator** with invented data on a local server: figures match the web tab for the same portfolio; server stopped, with kept figures and with none; the previous image as a server that is too old; a wrong key; flight mode with CZK picked; font scale 2.0; landscape; the other three tabs in each state.
- [ ] **Step 4: Update `CLAUDE.md`:** the tab, the kept file, the states and the 200-with-a-web-page trap.
- [ ] **Step 5: Commit** `feat(android): Reports tab`, then open a pull request. Merging is the owner's step.
- [ ] **Step 6: Release after the merge** with the `android-release` skill, version 0.12.0, once the server part is live. Install the published file over 0.11.0 on the emulator and check that positions and settings are still there.
