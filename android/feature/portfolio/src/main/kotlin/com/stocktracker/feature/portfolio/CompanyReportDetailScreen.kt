package com.stocktracker.feature.portfolio

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stocktracker.core.calc.Cell
import com.stocktracker.core.calc.CompanyFigures
import com.stocktracker.core.calc.FigureId
import com.stocktracker.core.calc.Gap
import com.stocktracker.core.calc.PeriodKind
import com.stocktracker.core.calc.PeriodRow
import com.stocktracker.core.calc.ReportInput
import com.stocktracker.core.calc.ReportView
import com.stocktracker.core.calc.buildCompanyFigures
import com.stocktracker.core.calc.periodSlots
import com.stocktracker.core.data.ReportsStatus
import com.stocktracker.core.designsystem.Spacing
import com.stocktracker.core.designsystem.chart.BarChart
import com.stocktracker.core.designsystem.components.ToggleChip
import com.stocktracker.core.model.CompanyNews
import com.stocktracker.core.model.PortfolioRow
import com.stocktracker.core.model.PositionType
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

// Texts and rules of src/components/CompanyReportDetail.tsx.

private data class DetailFigure(val id: FigureId, val name: String, val group: ReportGroup)

private val DETAIL_FIGURES = listOf(
    DetailFigure(FigureId.REVENUE, "Revenue", ReportGroup.RESULTS),
    DetailFigure(FigureId.EBIT, "EBIT", ReportGroup.RESULTS),
    DetailFigure(FigureId.EBITDA, "EBITDA", ReportGroup.RESULTS),
    DetailFigure(FigureId.EARNINGS, "Earnings", ReportGroup.RESULTS),
    DetailFigure(FigureId.EPS, "EPS", ReportGroup.RESULTS),
    DetailFigure(FigureId.PE, "P/E", ReportGroup.PRICE),
    DetailFigure(FigureId.PRICE, "Price at period end", ReportGroup.PRICE),
    DetailFigure(FigureId.OPERATING_CASH_FLOW, "Operating cash flow", ReportGroup.CASH_FLOW),
    DetailFigure(FigureId.FREE_CASH_FLOW, "Free cash flow", ReportGroup.CASH_FLOW),
    DetailFigure(FigureId.NET_CASH_FLOW, "Net cash flow", ReportGroup.CASH_FLOW),
)

private val VIEW_NAMES = mapOf(
    ReportView.COMPANY to "whole company",
    ReportView.SHARE to "per share",
    ReportView.SLICE to "my slice",
)

private val HEADLINE_DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)

/** A headline's date has no time, so it is shown as written, in no time zone. */
private fun headlineDate(date: String): String =
    runCatching { LocalDate.parse(date.take(10)).format(HEADLINE_DAY) }.getOrDefault(date)

/** Opens web addresses only; without an app for them the screen stays as it is. */
private fun UriHandler.openWeb(address: String) {
    if (!address.startsWith("http://", ignoreCase = true) && !address.startsWith("https://", ignoreCase = true)) return
    runCatching { openUri(address) }
}

@Composable
fun CompanyReportDetailRoute(
    ticker: String,
    portfolioViewModel: PortfolioListViewModel,
    viewModel: CompanyReportsViewModel,
    onBack: () -> Unit,
) {
    val portfolio by portfolioViewModel.uiState.collectAsStateWithLifecycle()
    val reports by viewModel.uiState.collectAsStateWithLifecycle()
    LifecycleStartEffect(viewModel) {
        viewModel.open()
        onStopOrDispose { viewModel.close() }
    }
    CompanyReportDetailScreen(
        ticker = ticker,
        portfolio = portfolio,
        reports = reports,
        onView = viewModel::setView,
        onCzk = viewModel::setCzk,
        onLoadPrices = viewModel::loadPrices,
        onSaveNewsSource = viewModel::saveNewsSource,
        onClearNewsReason = viewModel::clearNewsReason,
        onBack = onBack,
        priceChart = { symbol, currency ->
            // Both the same, so the chart shows the prices in the currency they are in.
            PriceChartCard(symbol, tickerCurrency = currency, displayCurrency = currency, rates = portfolio.rates)
        },
    )
}

/** [priceChart] gets the row's ticker and a currency; it is a parameter because the real one uses the internet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CompanyReportDetailScreen(
    ticker: String,
    portfolio: PortfolioListUiState,
    reports: CompanyReportsUiState,
    priceChart: @Composable (ticker: String, currency: String) -> Unit,
    onView: (ReportView) -> Unit = {},
    onCzk: (Boolean) -> Unit = {},
    onLoadPrices: (ticker: String, oldestEnd: String?) -> Unit = { _, _ -> },
    onSaveNewsSource: (ticker: String, address: String) -> Unit = { _, _ -> },
    onClearNewsReason: (ticker: String) -> Unit = {},
    onBack: () -> Unit = {},
) {
    val key = ticker.trim().uppercase()
    val answer = reports.kept?.answer
    val row = portfolio.rows.firstOrNull { it.type == PositionType.STOCK && it.ticker.trim().uppercase() == key }
    val report = answer?.companies?.get(key)?.takeIf { it.hasFigures }
    val loading = portfolio.isLoading || portfolio.isSwitchingPortfolio

    // A refused address is old news when the company is opened anew; turning the phone is not that.
    var opened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!opened) onClearNewsReason(key)
        opened = true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    // Two lines of large text do not fit the bar's fixed height.
                    val lines = if (LocalDensity.current.fontScale > 1.3f) 1 else 2
                    Text(row?.name ?: key, maxLines = lines, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            statusWarning(reports.status, reports.kept)?.let { Warning(it) }
            if (reports.status == ReportsStatus.NO_SERVER) {
                Note("Set your server address in Settings to see company reports.")
            }
            when {
                loading -> CircularProgressIndicator()
                answer == null && reports.status == null -> Note("Loading company figures…")
                row == null || report == null -> Note("No figures for this company.")
                else -> {
                    if (report.error != null) report.checkedAt?.let { Footnote("last checked ${dayText(it)}") }

                    val oldestEnd = (report.annual.keys + report.quarterly.keys).minOrNull()
                    LaunchedEffect(key, oldestEnd) { onLoadPrices(key, oldestEnd) }
                    val prices = reports.prices[key]
                    val today = LocalDate.now().toString()
                    val figures = remember(report, row.positions, reports.view, reports.czk, today, reports.rates, prices) {
                        buildCompanyFigures(
                            ReportInput(
                                report = report, lots = row.positions, view = reports.view, czk = reports.czk,
                                today = today, rates = reports.rates,
                                prices = prices?.points.orEmpty(), priceCurrency = prices?.currency,
                                livePrice = null, livePriceCurrency = null,
                            ),
                        )
                    }

                    ReportSwitches(reports.view, reports.czk, onView, onCzk)
                    FiguresPart(
                        row = row,
                        figures = figures,
                        view = reports.view,
                        czk = reports.czk,
                        ratesPending = reports.ratesPending,
                        ratesFailed = reports.ratesFailed,
                        pricesPending = prices == null,
                        priceCurrency = prices?.currency,
                        priceChart = priceChart,
                    )
                    NewsPart(
                        news = answer.news[key],
                        address = answer.newsSources[key].orEmpty(),
                        serverAnswers = reports.status == null || reports.status == ReportsStatus.OK,
                        save = reports.newsSaves[key] ?: NewsSave(),
                        onEdit = { onClearNewsReason(key) },
                        onSave = { onSaveNewsSource(key, it) },
                    )
                }
            }
        }
    }
}

/** The bar chart of one figure, the share price and the table of every period. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FiguresPart(
    row: PortfolioRow,
    figures: CompanyFigures,
    view: ReportView,
    czk: Boolean,
    ratesPending: Boolean,
    ratesFailed: Boolean,
    pricesPending: Boolean,
    priceCurrency: String?,
    priceChart: @Composable (ticker: String, currency: String) -> Unit,
) {
    var kind by rememberSaveable { mutableStateOf(PeriodKind.ANNUAL) }
    var figure by rememberSaveable { mutableStateOf(FigureId.REVENUE) }

    // A period without a currency holds only a share count.
    val periods = (if (kind == PeriodKind.ANNUAL) figures.annual else figures.quarterly).filter { it.currency != null }
    val peWithoutRate = !ratesPending && periods.any { it.cells.getValue(FigureId.PE).gap == Gap.NO_RATE }
    ratesLine(czk, ratesFailed, peWithoutRate)?.let { Warning(it) }

    FlowRow {
        ToggleChip("Year", kind == PeriodKind.ANNUAL) { kind = PeriodKind.ANNUAL }
        ToggleChip("Quarter", kind == PeriodKind.QUARTERLY) { kind = PeriodKind.QUARTERLY }
    }
    FigureChips(figure) { figure = it }

    val picked = DETAIL_FIGURES.first { it.id == figure }
    val shownCurrency = if (czk) "CZK" else periods.firstOrNull()?.currency

    // One axis holds one currency. P/E has none, and CZK is one already.
    fun otherCurrency(p: PeriodRow) = figure != FigureId.PE && !czk && p.currency != shownCurrency

    if (periods.isEmpty()) {
        Note(if (kind == PeriodKind.ANNUAL) "No yearly figures." else "No quarterly figures.")
    } else {
        // EPS is per share and the price is one share's, whatever the view says.
        val heading = listOfNotNull(
            picked.name,
            VIEW_NAMES.getValue(view).takeUnless { figure in setOf(FigureId.EPS, FigureId.PE, FigureId.PRICE) },
            shownCurrency.takeUnless { figure == FigureId.PE },
        ).joinToString(", ")
        Heading(heading)

        val slots = periodSlots(
            periods.map {
                if (otherCurrency(it)) it.copy(cells = it.cells + (figure to Cell(null, Gap.NO_DATA))) else it
            },
            figure, kind,
        )
        if (slots.any { it.value != null }) {
            // The slots with a label are the periods by end; the empty ones between them say nothing.
            val inOrder = periods.sortedBy { it.end }.iterator()
            val gapTexts = slots.map {
                if (it.label.isEmpty()) return@map ""
                val period = inOrder.next()
                val cell = period.cells.getValue(figure)
                if (otherCurrency(period) && cell.value != null) "other currency"
                else gapText(cell, ratesPending, pricesPending)
            }
            BarChart(
                gapTexts = gapTexts,
                values = slots.map { it.value },
                labels = slots.map { if (it.label.isEmpty()) "" else monthText("${it.label}-01") },
                color = picked.group.color,
                valueFormatter = { figureText(figure, it) },
            )
        } else {
            val waiting = periods.any {
                !otherCurrency(it) && isPending(it.cells.getValue(figure), ratesPending, pricesPending)
            }
            Note(if (waiting) "…" else "Nothing to draw for this figure. The table below says why.")
        }
        if (periods.any { otherCurrency(it) && it.cells.getValue(figure).value != null }) {
            Footnote("Periods in another currency are only in the table. Choose CZK to compare them.")
        }
    }

    // Only once the trading currency is known, so the chart is not fetched twice.
    if (pricesPending) {
        ChartPlaceholder("Loading chart…")
    } else {
        // Not the row's currency alone: without a quote that is the currency the lot was bought in.
        val tradingCurrency = priceCurrency ?: row.nativeCurrency
        Heading("Share price, $tradingCurrency")
        priceChart(row.ticker, tradingCurrency)
    }

    if (periods.isNotEmpty()) {
        FigureTable(periods, figures.lender, czk, ratesPending, pricesPending)
        Footnote("EBITDA, EPS, P/E and free cash flow are calculated.")
        if (view == ReportView.SLICE) Footnote("My slice: the shares you held at the end of each period")
    }
}

/**
 * A bar along the bottom that says where [scroll] stands and that there is more; none when all fits.
 * It goes before the scrolling modifier, or on a box as wide as what scrolls.
 */
private fun Modifier.scrollBar(scroll: ScrollState, color: Color): Modifier = drawWithContent {
    drawContent()
    if (scroll.maxValue > 0 && scroll.maxValue != Int.MAX_VALUE) {
        val all = size.width + scroll.maxValue
        val height = 3.dp.toPx()
        val top = size.height - height
        drawRect(color.copy(alpha = 0.2f), Offset(0f, top), Size(size.width, height))
        drawRect(color, Offset(size.width * scroll.value / all, top), Size(size.width * size.width / all, height))
    }
}

/**
 * One row that scrolls sideways, with a bar under it that says it goes on. A screen that comes back,
 * for example after the phone was turned, scrolls to the chosen figure.
 */
@Composable
private fun FigureChips(chosen: FigureId, onPick: (FigureId) -> Unit) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    var placed by remember { mutableStateOf(false) }
    // Leaves a bit of the chip before it in sight.
    val before = with(LocalDensity.current) { 32.dp.roundToPx() }

    val barColor = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .fillMaxWidth()
            .scrollBar(scroll, barColor)
            .horizontalScroll(scroll)
            .padding(bottom = Spacing.sm),
    ) {
        DETAIL_FIGURES.forEach { figure ->
            val active = figure.id == chosen
            ToggleChip(
                figure.name,
                active,
                Modifier.onGloballyPositioned {
                    if (active && !placed) {
                        placed = true
                        val start = it.positionInParent().x.toInt()
                        scope.launch { scroll.scrollTo(start - before) }
                    }
                },
            ) { onPick(figure.id) }
        }
    }
}

/**
 * Figures as rows, periods as columns. Every row scrolls its periods with one shared state, so they
 * move together while the names stay, and a row is as tall as its tallest cell on both sides.
 */
@Composable
private fun FigureTable(
    periods: List<PeriodRow>,
    lender: Boolean,
    czk: Boolean,
    ratesPending: Boolean,
    pricesPending: Boolean,
) {
    val scroll = rememberScrollState()
    // The columns grow with the text, but a whole period still fits beside the names at 320 dp.
    val scale = LocalDensity.current.fontScale
    val nameWidth = minOf(104.dp * scale, 128.dp)
    val periodWidth = 96.dp * scale.coerceAtMost(1.5f)
    // Group lines and explanations end where the last column does. Summed in pixels, as the columns are laid out.
    val tableWidth = with(LocalDensity.current) { (nameWidth.roundToPx() + periodWidth.roundToPx() * periods.size).toDp() }
    val barColor = MaterialTheme.colorScheme.onSurfaceVariant

    Column(Modifier.widthIn(max = tableWidth)) {
        TableRow(scroll, nameWidth, ReportGroup.RESULTS, name = null) {
            periods.forEach { period ->
                TableCell(periodWidth, ReportGroup.RESULTS) {
                    Text(
                        "${monthText(period.end)} · ${if (czk) "CZK" else period.currency}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        DETAIL_FIGURES.forEachIndexed { i, figure ->
            if (DETAIL_FIGURES.getOrNull(i - 1)?.group != figure.group) {
                Spacer(Modifier.fillMaxWidth().height(3.dp).background(figure.group.color))
            }
            // The explanation is written under the row, over its visible width.
            ReportNotes(figure.group) {
                TableRow(
                    scroll, nameWidth, figure.group,
                    marked = figure.id == FigureId.OPERATING_CASH_FLOW && lender,
                    name = {
                        if (figure.id == FigureId.OPERATING_CASH_FLOW && lender) {
                            ReportNote("ⓘ", LENDER_NOTE, contentAlignment = Alignment.CenterStart, name = figure.name)
                        } else {
                            Text(figure.name, style = MaterialTheme.typography.labelMedium)
                        }
                    },
                ) {
                    periods.forEach { period ->
                        val cell = period.cells.getValue(figure.id)
                        TableCell(periodWidth, figure.group, marked = cell.gap == Gap.DOUBTFUL || cell.gap == Gap.SPLIT) {
                            ReportCellText(
                                cell, figure.id,
                                currency = period.currency,
                                ratesPending = ratesPending,
                                pricePending = pricesPending,
                                noteAlignment = Alignment.CenterStart,
                            )
                        }
                    }
                }
            }
        }
        Box(Modifier.padding(start = nameWidth).fillMaxWidth().height(6.dp).scrollBar(scroll, barColor))
    }
}

@Composable
private fun TableRow(
    scroll: ScrollState,
    nameWidth: Dp,
    group: ReportGroup,
    name: (@Composable () -> Unit)?,
    marked: Boolean = false,
    cells: @Composable () -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        TableCell(nameWidth, group, marked) { name?.invoke() }
        Row(Modifier.weight(1f).fillMaxHeight().horizontalScroll(scroll)) { cells() }
    }
}

/** A [marked] cell holds a 48 dp touch target, which is padding enough. */
@Composable
private fun TableCell(width: Dp, group: ReportGroup, marked: Boolean = false, content: @Composable () -> Unit) {
    Box(
        Modifier
            .width(width)
            .fillMaxHeight()
            .background(group.color.copy(alpha = CELL_TINT))
            .border(1.dp, group.color.copy(alpha = 0.6f))
            .padding(horizontal = Spacing.xs, vertical = if (marked) 0.dp else 6.dp),
        contentAlignment = Alignment.CenterStart,
    ) { content() }
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
}

/** Headlines of the company's own news page, and the field for its address. */
@Composable
private fun NewsPart(
    news: CompanyNews?,
    address: String,
    serverAnswers: Boolean,
    save: NewsSave,
    onEdit: () -> Unit,
    onSave: (String) -> Unit,
) {
    val uris = LocalUriHandler.current
    // Null until the first keystroke: the field follows the answer until then, and nothing overwrites it after.
    var typed by rememberSaveable { mutableStateOf<String?>(null) }
    val shown = typed ?: address
    val canSave = !save.saving && serverAnswers

    fun submit() {
        if (canSave) onSave(shown.trim())
    }

    Heading("News")
    when {
        address.isEmpty() -> Note("No news page set for this company.")
        news == null -> Note("The news page has not been checked yet.")
        else -> {
            news.error?.let {
                Note(
                    when (it.code) {
                        "no-items" -> "No headlines were found on the news page."
                        "refused" -> "The news page refused the request."
                        "bad-address" -> "The news page leads to an address that is not on the public internet."
                        else -> "The news page could not be reached."
                    },
                )
                TextButton(onClick = { uris.openWeb(address) }) { Text("Open the news page") }
            }
            news.items.forEach { item ->
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { uris.openWeb(item.url) },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Column {
                        Text(
                            item.title,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            textDecoration = TextDecoration.Underline,
                        )
                        Footnote(headlineDate(item.date))
                    }
                }
            }
        }
    }
    OutlinedTextField(
        value = shown,
        onValueChange = {
            typed = it
            onEdit()
        },
        label = { Text("News page address") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Uri,
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = {
            submit()
            // Closes the keyboard, which would cover Save and the reason of a refusal. The field keeps the focus:
            // cleared on the down of a real Enter key, it lands on the Back arrow and the key's up presses that.
            defaultKeyboardAction(ImeAction.Done)
        }),
        modifier = Modifier.fillMaxWidth(),
    )
    save.reason?.let { Warning(it) }
    if (!serverAnswers) Footnote("The address can be saved once the server answers.")
    Button(onClick = ::submit, enabled = canSave) { Text("Save") }
}
