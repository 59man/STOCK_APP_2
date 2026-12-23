package com.stocktracker.feature.portfolio

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stocktracker.core.calc.Cell
import com.stocktracker.core.calc.CompanyFigures
import com.stocktracker.core.calc.FigureId
import com.stocktracker.core.calc.Gap
import com.stocktracker.core.calc.PeBasis
import com.stocktracker.core.calc.ReportInput
import com.stocktracker.core.calc.ReportView
import com.stocktracker.core.calc.buildCompanyFigures
import com.stocktracker.core.calc.formatAmount
import com.stocktracker.core.data.KeptReports
import com.stocktracker.core.data.ReportsStatus
import com.stocktracker.core.designsystem.ComponentRadius
import com.stocktracker.core.designsystem.Spacing
import com.stocktracker.core.designsystem.StockTrackerColors
import com.stocktracker.core.designsystem.components.AppCard
import com.stocktracker.core.designsystem.components.ToggleChip
import com.stocktracker.core.model.CompanyReport
import com.stocktracker.core.model.PortfolioRow
import com.stocktracker.core.model.PositionType
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

// Texts and rules of src/components/ReportsTab.tsx and ReportCell.tsx.

/** The three groups of figures and their colours, used in Reports only. */
internal enum class ReportGroup(val heading: String, val color: Color) {
    RESULTS("Results", Color(0xFF3B82F6)),
    PRICE("Price", Color(0xFFD97706)),
    CASH_FLOW("Cash flow", Color(0xFF0EA5A0)),
}

/** Behind a heading and behind a figure. */
internal const val HEADING_TINT = 0.22f
internal const val CELL_TINT = 0.06f

internal const val LENDER_NOTE = "For banks and lenders, cash flow mostly shows deposits and loans moving."

internal const val RATES_FAILED = "Old exchange rates could not be loaded. CZK and P/E need an internet connection."

/** Which line about exchange rates a screen shows, if any. [peWithoutRate]: a P/E on it says "no rate". */
internal fun ratesLine(czk: Boolean, ratesFailed: Boolean, peWithoutRate: Boolean): String? = when {
    ratesFailed && (czk || peWithoutRate) -> RATES_FAILED
    peWithoutRate -> "No exchange rate for some dates, so some P/E figures say \"no rate\"."
    else -> null
}

private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)
private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
private val MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)

private fun localTime(iso: String): ZonedDateTime? =
    runCatching { Instant.parse(iso).atZone(ZoneId.systemDefault()) }.getOrNull()

/** The day of a moment, in the phone's zone. A headline's date has no time and must not go through this. */
internal fun dayText(iso: String): String = localTime(iso)?.format(DAY) ?: iso

internal fun monthText(periodEnd: String): String = LocalDate.parse(periodEnd).format(MONTH)

private fun checkedLabel(iso: String): String {
    val at = localTime(iso) ?: return ""
    val date = if (at.toLocalDate() == LocalDate.now()) "today" else at.format(DAY)
    return "checked $date ${at.format(TIME)}"
}

internal val CompanyReport.hasFigures: Boolean get() = annual.isNotEmpty() || quarterly.isNotEmpty()

/** Why the server's answer is not the current one, else null. */
internal fun statusWarning(status: ReportsStatus?, kept: KeptReports?): String? = when (status) {
    ReportsStatus.KEY_REFUSED -> "The server refused the API key. Check it in Settings."
    ReportsStatus.SERVER_TOO_OLD -> "Your server needs an update to show company reports."
    ReportsStatus.UNREACHABLE -> "Server not reachable." +
        kept?.let { " Showing figures from ${dayText(Instant.ofEpochMilli(it.fetchedAt).toString())}." }.orEmpty()
    else -> null
}

/** Which figures and in which currency, the same on the overview and on one company. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReportSwitches(view: ReportView, czk: Boolean, onView: (ReportView) -> Unit, onCzk: (Boolean) -> Unit) {
    FlowRow {
        ToggleChip("Whole company", view == ReportView.COMPANY) { onView(ReportView.COMPANY) }
        ToggleChip("Per share", view == ReportView.SHARE) { onView(ReportView.SHARE) }
        ToggleChip("My slice", view == ReportView.SLICE) { onView(ReportView.SLICE) }
    }
    FlowRow {
        ToggleChip("Own currency", !czk) { onCzk(false) }
        ToggleChip("CZK", czk) { onCzk(true) }
    }
}

@Composable
fun CompanyReportsRoute(
    portfolioViewModel: PortfolioListViewModel,
    viewModel: CompanyReportsViewModel,
    onOpenCompany: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val portfolio by portfolioViewModel.uiState.collectAsStateWithLifecycle()
    val reports by viewModel.uiState.collectAsStateWithLifecycle()
    LifecycleStartEffect(viewModel) {
        viewModel.open()
        // Coming back from the background on this tab must renew the prices behind P/E too.
        portfolioViewModel.onEnterForeground()
        onStopOrDispose { viewModel.close() }
    }
    CompanyReportsScreen(
        portfolio = portfolio,
        reports = reports,
        onAction = portfolioViewModel::onAction,
        onView = viewModel::setView,
        onCzk = viewModel::setCzk,
        onRefresh = viewModel::refresh,
        onOpenCompany = onOpenCompany,
        onOpenSettings = onOpenSettings,
    )
}

/** [onOpenCompany] gets the ticker trimmed and in upper case, the way the server keys its answer. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun CompanyReportsScreen(
    portfolio: PortfolioListUiState,
    reports: CompanyReportsUiState,
    onAction: (PortfolioListAction) -> Unit = {},
    onView: (ReportView) -> Unit = {},
    onCzk: (Boolean) -> Unit = {},
    onRefresh: () -> Unit = {},
    onOpenCompany: (String) -> Unit = {},
    onOpenSettings: () -> Unit = {},
) {
    val answer = reports.kept?.answer
    val stocks = portfolio.rows.filter { it.type == PositionType.STOCK }
        .map { it.ticker.trim().uppercase() to it }
    val listed = stocks.filter { (ticker, _) -> answer?.companies?.get(ticker)?.hasFigures == true }
    val portfolioLoading = portfolio.isLoading || portfolio.isSwitchingPortfolio
    val today = LocalDate.now().toString()
    fun quoteOf(row: PortfolioRow) = portfolio.quotes[row.ticker.uppercase()]?.takeIf { it.price > 0 }
    // Here and not in the list: the line about rates needs the P/E of companies that are not in view.
    val figures = listed.associate { (ticker, row) ->
        row.ticker to key(row.ticker) {
            val report = answer!!.companies.getValue(ticker)
            val quote = quoteOf(row)
            // Worked out again only when one of its inputs changes, not on every quote.
            remember(report, row.positions, reports.view, reports.czk, today, reports.rates, quote?.price, quote?.currency) {
                buildCompanyFigures(
                    ReportInput(
                        report = report, lots = row.positions, view = reports.view, czk = reports.czk,
                        today = today, rates = reports.rates, prices = emptyList(), priceCurrency = null,
                        livePrice = quote?.price, livePriceCurrency = quote?.currency,
                    ),
                )
            }
        }
    }
    val peWithoutRate = !portfolioLoading && !reports.ratesPending && figures.values.any { it.peNow.cell.gap == Gap.NO_RATE }

    Scaffold(topBar = { TopAppBar(title = { Text("Reports") }) }) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            PortfolioTabs(portfolio, onAction)
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                item(key = "switches") {
                    Column {
                        ReportSwitches(reports.view, reports.czk, onView, onCzk)
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            val checkedAt = answer?.checkedAt
                                ?: answer?.companies?.values?.mapNotNull { it.checkedAt }?.maxOrNull()
                            Text(
                                checkedAt?.let(::checkedLabel).orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            )
                            TextButton(
                                onClick = {
                                    onRefresh()
                                    // The quotes behind P/E too; a tap is not held back by the resume interval.
                                    onAction(PortfolioListAction.Refresh)
                                },
                                enabled = !reports.running,
                            ) { Text("Refresh") }
                        }
                    }
                }

                when (reports.status) {
                    ReportsStatus.NO_SERVER -> item(key = "status") {
                        Column {
                            Note("Set your server address in Settings to see company reports.")
                            Button(onClick = onOpenSettings) { Text("Open Settings") }
                        }
                    }
                    null -> if (answer == null) item(key = "status") { Note("Loading company figures…") }
                    else -> statusWarning(reports.status, reports.kept)?.let { item(key = "status") { Warning(it) } }
                }
                ratesLine(reports.czk, reports.ratesFailed, peWithoutRate)?.let { item(key = "rates") { Warning(it) } }

                if (portfolioLoading) {
                    item(key = "loading") { CircularProgressIndicator() }
                } else if (stocks.isEmpty()) {
                    item(key = "no-stocks") { Note("No stocks in this portfolio.") }
                } else if (answer != null) {
                    if (answer.companies.isEmpty()) item(key = "nothing") {
                        Note(if (answer.running) "Collecting figures for the first time…" else "No figures collected yet.")
                    }
                    items(listed, key = { (_, row) -> "company:${row.ticker}" }) { (ticker, row) ->
                        val report = answer.companies.getValue(ticker)
                        val quote = quoteOf(row)
                        CompanyReportCard(
                            row = row,
                            figures = figures.getValue(row.ticker),
                            czk = reports.czk,
                            onOpen = { onOpenCompany(ticker) },
                            staleSince = report.checkedAt.takeIf { report.error != null },
                            ratesPending = reports.ratesPending,
                            pricePending = row.loading && quote == null,
                        )
                    }
                    if (listed.isNotEmpty()) item(key = "footnotes") {
                        Column {
                            Footnote("P/E uses the live price and the last four quarters, or the latest year where marked. EBITDA, EPS, P/E and free cash flow are calculated.")
                            if (reports.view == ReportView.SLICE) {
                                Footnote("My slice: latest full year at the shares you own today")
                            }
                        }
                    }
                    // A ticker without figures: the source knows nothing, the check failed, or no run reached it yet.
                    val without = stocks.map { it.first }.filter { answer.companies[it]?.hasFigures != true }
                    val (unknown, failed) = without.filter { it in answer.companies }
                        .partition { (answer.companies.getValue(it).error?.code ?: "no-data") == "no-data" }
                    val gapLines = listOf(
                        "No company figures" to unknown,
                        "Could not be checked yet" to failed,
                        "Not collected yet" to
                            if (answer.companies.isEmpty()) emptyList() else without.filter { it !in answer.companies },
                    ).filter { it.second.isNotEmpty() }
                    items(gapLines, key = { "gap:${it.first}" }) { (label, tickers) ->
                        Footnote("$label: ${tickers.joinToString(", ")}")
                    }
                }
            }
        }
    }
}

@Composable
internal fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun Warning(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = StockTrackerColors.loss)
}

@Composable
internal fun Footnote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The latest full year of one company and its P/E now. */
@Composable
internal fun CompanyReportCard(
    row: PortfolioRow,
    figures: CompanyFigures,
    czk: Boolean,
    onOpen: () -> Unit,
    staleSince: String? = null,
    ratesPending: Boolean = false,
    pricePending: Boolean = false,
) {
    val year = figures.latestYear

    @Composable
    fun Figure(id: FigureId, label: String, group: ReportGroup, modifier: Modifier) {
        val cell = if (id == FigureId.PE) figures.peNow.cell else year?.cells?.get(id) ?: Cell(null, Gap.NO_DATA)
        val isPe = id == FigureId.PE
        Column(
            modifier
                .background(group.color.copy(alpha = CELL_TINT))
                // P/E stands among the results, so a heavier line of its own colour sets it apart.
                .border(if (isPe) 2.dp else 1.dp, group.color.copy(alpha = if (isPe) 1f else 0.6f))
                .padding(if (isPe) 2.dp else 1.dp),
        ) {
            if (isPe) GroupHeading(group)
            Column(Modifier.padding(horizontal = Spacing.xs, vertical = 2.dp)) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ReportCellText(
                    cell, id,
                    currency = year?.currency, ratesPending = ratesPending, pricePending = isPe && pricePending,
                )
                if (isPe && figures.peNow.basis == PeBasis.YEAR && (cell.value != null || cell.gap == Gap.LOSS)) {
                    Text("latest year", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (id == FigureId.OPERATING_CASH_FLOW && figures.lender) ReportNote("ⓘ", LENDER_NOTE)
            }
        }
    }

    // One column fewer once the text is large.
    val columns = if (LocalDensity.current.fontScale > 1.3f) 2 else 3

    @Composable
    fun Group(group: ReportGroup, vararg cells: Pair<FigureId, String>) {
        GroupHeading(group)
        cells.toList().chunked(columns).forEach { line ->
            ReportNotes(group) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    for ((id, label) in line) {
                        val own = if (id == FigureId.PE) ReportGroup.PRICE else group
                        Figure(id, label, own, Modifier.weight(1f).fillMaxHeight())
                    }
                    repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }

    AppCard(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(ComponentRadius.card)).clickable(onClick = onOpen),
        contentPadding = Spacing.md,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val context = LocalContext.current
            val logoStore = remember { LogoStore(context.filesDir) }
            TickerLogo(row.ticker, row.type, localFile = logoStore.fileFor(row.ticker))
            Spacer(Modifier.width(Spacing.sm))
            Column(Modifier.weight(1f)) {
                Text(
                    row.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Footnote(
                    year?.let { listOfNotNull(monthText(it.end), if (czk) "CZK" else it.currency).joinToString(" · ") }
                        ?: "no data",
                )
                if (staleSince != null) Footnote("last checked ${dayText(staleSince)}")
            }
        }
        Spacer(Modifier.height(Spacing.sm))
        Group(
            ReportGroup.RESULTS,
            FigureId.REVENUE to "Revenue", FigureId.EBIT to "EBIT", FigureId.EBITDA to "EBITDA",
            FigureId.EARNINGS to "Earnings", FigureId.EPS to "EPS", FigureId.PE to "P/E",
        )
        Spacer(Modifier.height(Spacing.sm))
        Group(
            ReportGroup.CASH_FLOW,
            FigureId.OPERATING_CASH_FLOW to "Operating", FigureId.FREE_CASH_FLOW to "Free",
            FigureId.NET_CASH_FLOW to "Net",
        )
    }
}

/** The text keeps the normal colour, which stays readable on the tint in both themes. */
@Composable
internal fun GroupHeading(group: ReportGroup, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().background(group.color.copy(alpha = HEADING_TINT))) {
        Text(
            group.heading,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = Spacing.xs, vertical = 2.dp),
        )
        Spacer(Modifier.fillMaxWidth().height(2.dp).background(group.color))
    }
}

/** The one explanation open under a row, and the mark that opened it. */
private class OpenNote {
    var shown by mutableStateOf<Pair<Any, String>?>(null)
}

private val LocalOpenNote = compositionLocalOf<OpenNote> { error("ReportNote needs ReportNotes around its row") }

/**
 * Wraps one row of figures. An explanation opened by a [ReportNote] in it is written under the row,
 * over the whole width, so that it does not stretch one narrow column.
 */
@Composable
internal fun ReportNotes(group: ReportGroup, row: @Composable () -> Unit) {
    val note = remember { OpenNote() }
    CompositionLocalProvider(LocalOpenNote provides note, content = row)
    note.shown?.let { (_, text) ->
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            // A tap on the text closes it; without this it would open the company.
            modifier = Modifier.fillMaxWidth()
                .background(group.color.copy(alpha = CELL_TINT))
                .border(1.dp, group.color.copy(alpha = 0.6f))
                .clickable { note.shown = null }
                .padding(horizontal = Spacing.xs, vertical = Spacing.xs),
        )
    }
}

/** A short mark that opens its explanation on a tap and closes it on the next. */
@Composable
internal fun ReportNote(
    mark: String,
    note: String,
    modifier: Modifier = Modifier,
    contentAlignment: Alignment = Alignment.TopStart,
    /** A row's name in front of the mark. It looks like any name, and the whole stays the touch target. */
    name: String? = null,
) {
    val open = LocalOpenNote.current
    val own = remember(mark, note) { Any() }
    // The explanation goes with its mark, for example when another view gives the cell a value.
    DisposableEffect(own) { onDispose { if (open.shown?.first === own) open.shown = null } }
    Box(
        modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable { open.shown = if (open.shown?.first === own) null else own to note },
        contentAlignment = contentAlignment,
    ) {
        val marked = SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant, textDecoration = TextDecoration.Underline)
        Text(
            buildAnnotatedString {
                if (name != null) append("$name ")
                withStyle(marked) { append(mark) }
            },
            // Large text on two lines is taller than the target and must not touch the cell's borders.
            modifier = if (name != null) Modifier.padding(vertical = 6.dp) else Modifier,
            style = if (name != null) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium,
        )
    }
}

internal fun figureText(figure: FigureId, value: Double): String =
    if (figure == FigureId.PE) String.format(Locale.US, "%.1f", BigDecimal(value)) else formatAmount(value)

/** The rate or the price is still on its way, so saying it is missing would be premature. */
internal fun isPending(cell: Cell, ratesPending: Boolean, pricePending: Boolean): Boolean =
    (cell.gap == Gap.NO_RATE && ratesPending) || (cell.gap == Gap.NO_PRICE && pricePending)

/** Why [cell] has no value, in the words of the table and the chart. */
internal fun gapText(cell: Cell, ratesPending: Boolean, pricePending: Boolean): String =
    if (isPending(cell, ratesPending, pricePending)) {
        "…"
    } else {
        when (cell.gap ?: Gap.NO_DATA) {
            Gap.SPLIT -> "split?"
            Gap.DOUBTFUL -> "doubtful"
            Gap.LOSS -> "loss"
            Gap.NO_DATA -> "no data"
            Gap.NO_SHARES -> "no share count"
            Gap.NOT_HELD -> "not held"
            Gap.NO_RATE -> "no rate"
            Gap.NO_PRICE -> "no price"
        }
    }

/**
 * One figure, or the name of its gap. [currency] is the period's own, which the raw value of a
 * doubtful figure is in. While a rate or a quote is on its way, saying it is missing is premature.
 */
@Composable
internal fun ReportCellText(
    cell: Cell,
    figure: FigureId,
    modifier: Modifier = Modifier,
    currency: String? = null,
    ratesPending: Boolean = false,
    pricePending: Boolean = false,
    noteAlignment: Alignment = Alignment.TopStart,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    @Composable
    fun Show(text: String, color: Color = Color.Unspecified) {
        Text(text, modifier, color = color, style = MaterialTheme.typography.bodyMedium)
    }

    val value = cell.value
    if (value != null) {
        Show(figureText(figure, value), if (value < 0) StockTrackerColors.loss else Color.Unspecified)
        return
    }
    val text = gapText(cell, ratesPending, pricePending)
    when (cell.gap) {
        Gap.SPLIT -> ReportNote(text, "share count changed, possible split", modifier, noteAlignment)
        Gap.DOUBTFUL -> {
            val raw = cell.raw?.let {
                " (source value, whole company: ${listOfNotNull(formatAmount(it), currency).joinToString(" ")})"
            }.orEmpty()
            ReportNote(text, "source value looks wrong$raw", modifier, noteAlignment)
        }
        Gap.LOSS -> Show(text, StockTrackerColors.loss)
        else -> Show(text, muted)
    }
}
