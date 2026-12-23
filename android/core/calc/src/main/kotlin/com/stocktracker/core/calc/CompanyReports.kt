package com.stocktracker.core.calc

import com.stocktracker.core.model.CompanyReport
import com.stocktracker.core.model.PeriodFigures
import com.stocktracker.core.model.Position
import com.stocktracker.core.model.PriceHistory
import java.math.BigDecimal
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

// Figures of the Reports tab. Written twice: src/utils/companyReports.ts must follow every rule here,
// and test-fixtures/company-reports/cases.json pins both.

enum class PeriodKind { ANNUAL, QUARTERLY }

enum class ReportView { COMPANY, SHARE, SLICE }

enum class FigureId(val id: String) {
    REVENUE("revenue"), EBIT("ebit"), EBITDA("ebitda"), EARNINGS("earnings"), EPS("eps"), PE("pe"),
    OPERATING_CASH_FLOW("operatingCashFlow"), FREE_CASH_FLOW("freeCashFlow"), NET_CASH_FLOW("netCashFlow"),
    PRICE("price"),
}

enum class Gap(val id: String) {
    NO_DATA("no-data"), NO_SHARES("no-shares"), NOT_HELD("not-held"), NO_RATE("no-rate"),
    NO_PRICE("no-price"), LOSS("loss"), DOUBTFUL("doubtful"), SPLIT("split"),
}

data class Cell(val value: Double?, val gap: Gap?, val raw: Double? = null)

data class PeriodRow(val end: String, val currency: String?, val cells: Map<FigureId, Cell>)

enum class PeBasis { QUARTERS, YEAR }

data class PeNow(val cell: Cell, val basis: PeBasis?)

data class CompanyFigures(
    val annual: List<PeriodRow>, // newest first
    val quarterly: List<PeriodRow>, // newest first
    val latestYear: PeriodRow?,
    val peNow: PeNow,
    val lender: Boolean,
)

/** [rates] are CZK per unit. */
data class ReportInput(
    val report: CompanyReport,
    val lots: List<Position>,
    val view: ReportView,
    val czk: Boolean,
    val today: String,
    val rates: Map<String, PriceHistory>,
    val prices: PriceHistory,
    val priceCurrency: String?,
    val livePrice: Double?,
    val livePriceCurrency: String?,
)

data class PeriodSlot(val label: String, val value: Double?)

private fun daysBetween(from: String, to: String): Long = isoEpochDay(to) - isoEpochDay(from)

// 02-29 has no date a year earlier, so it becomes 02-28.
private fun yearBefore(date: String): String =
    "${date.take(4).toInt() - 1}${date.drop(4).replace("-02-29", "-02-28")}"

private fun newestFirst(periods: Map<String, PeriodFigures>): List<String> = periods.keys.sortedDescending()

private fun gapCell(gap: Gap, raw: Double? = null) = Cell(null, gap, raw)
private fun valueCell(value: Double) = Cell(value, null)

fun sharesHeldOn(lots: List<Position>, date: String): Double = lots
    .filter { it.buyDate <= date && !(isClosedLot(it) && it.sellDate!! <= date) }
    .sumOf { it.quantity }

/** Strictly backwards: a missing old value stays missing. */
fun valueOnOrBefore(history: PriceHistory, date: String, maxAgeDays: Long = 10): Double? {
    val (day, value) = history.lastOrNull { it.first <= date } ?: return null
    return value.takeIf { daysBetween(day, date) <= maxAgeDays }
}

private fun czkPer(rates: Map<String, PriceHistory>, currency: String, date: String): Double? =
    if (currency == "CZK") 1.0 else valueOnOrBefore(rates[currency].orEmpty(), date)

private fun convertAt(
    rates: Map<String, PriceHistory>, amount: Double, from: String, to: String, date: String,
): Double? {
    if (from == to) return amount
    val fromRate = czkPer(rates, from, date) ?: return null
    val toRate = czkPer(rates, to, date) ?: return null
    return amount * fromRate / toRate
}

/** Ends of periods whose revenue is over 5 times off the next newer accepted one. */
private fun doubtfulEnds(periods: Map<String, PeriodFigures>, rates: Map<String, PriceHistory>): Set<String> {
    val doubtful = mutableSetOf<String>()
    var accepted: Triple<String, Double, String>? = null // end, revenue, currency
    for (end in newestFirst(periods)) {
        val period = periods.getValue(end)
        val revenue = period.revenue
        val currency = period.currency
        if (revenue == null || revenue <= 0 || currency.isNullOrEmpty()) continue
        accepted?.let { (newerEnd, newerRevenue, newerCurrency) ->
            var older: Double? = revenue
            var newer: Double? = newerRevenue
            if (currency != newerCurrency) {
                older = convertAt(rates, revenue, currency, "CZK", end)
                newer = convertAt(rates, newerRevenue, newerCurrency, "CZK", newerEnd)
            }
            if (older != null && newer != null && (older > 5 * newer || newer > 5 * older)) doubtful += end
        }
        if (end !in doubtful) accepted = Triple(end, revenue, currency)
    }
    return doubtful
}

/** Share counts of years and quarters as one ascending timeline. */
private fun shareTimeline(report: CompanyReport): PriceHistory {
    val counts = mutableMapOf<String, Double>()
    for (periods in listOf(report.quarterly, report.annual)) {
        for ((end, period) in periods) {
            val shares = period.shares
            if (shares != null && shares > 0) counts[end] = shares
        }
    }
    return counts.toList().sortedBy { it.first }
}

/** Periods ending before this date are on the far side of a likely split; "" when there is none. */
private fun splitDate(timeline: PriceHistory): String {
    for (i in timeline.lastIndex downTo 1) {
        val (date, newer) = timeline[i]
        val older = timeline[i - 1].second
        if (newer >= 1.8 * older || older >= 1.8 * newer) return date
    }
    return ""
}

private class Context(val input: ReportInput) {
    val timeline = shareTimeline(input.report)
    val splitBefore = splitDate(timeline)
    private val doubtfulYears = doubtfulEnds(input.report.annual, input.rates)
    private val doubtfulQuarters = doubtfulEnds(input.report.quarterly, input.rates)

    fun periods(kind: PeriodKind) =
        if (kind == PeriodKind.ANNUAL) input.report.annual else input.report.quarterly

    fun doubtful(kind: PeriodKind) = if (kind == PeriodKind.ANNUAL) doubtfulYears else doubtfulQuarters
}

/** The period's own count, else the latest earlier one no more than 12 months old. */
private fun sharesAt(ctx: Context, kind: PeriodKind, end: String): Double? {
    val own = ctx.periods(kind).getValue(end).shares
    if (own != null && own > 0) return own
    val earliest = yearBefore(end)
    return ctx.timeline.lastOrNull { (date, _) -> date <= end && date >= earliest }?.second
}

/** Four quarters in a row, newest first, starting at index i. */
private fun quarterRun(ends: List<String>, i: Int): List<String>? {
    val run = ends.drop(i).take(4)
    val inRow = run.zipWithNext().all { (newer, older) -> daysBetween(older, newer) in 80..100 }
    return run.takeIf { it.size == 4 && inRow }
}

/** Price over the summed EPS of [ends] (one year, or four quarters newest first). */
private fun peOf(
    ctx: Context, kind: PeriodKind, ends: List<String>, needed: Int,
    price: Double?, priceCurrency: String?, priceDate: String,
): Cell {
    if (ends.any { it in ctx.doubtful(kind) }) return gapCell(Gap.DOUBTFUL)
    val periods = ends.map { ctx.periods(kind).getValue(it) }
    val currency = periods[0].currency
    if (periods.size < needed || currency.isNullOrEmpty() ||
        periods.any { it.earnings == null || it.currency != currency }
    ) return gapCell(Gap.NO_DATA)
    if (ends.any { it < ctx.splitBefore }) return gapCell(Gap.SPLIT)
    var eps = 0.0
    for (i in ends.indices) {
        val shares = sharesAt(ctx, kind, ends[i]) ?: return gapCell(Gap.NO_SHARES)
        eps += periods[i].earnings!! / shares
    }
    if (eps <= 0) return gapCell(Gap.LOSS)
    if (price == null || priceCurrency.isNullOrEmpty()) return gapCell(Gap.NO_PRICE)
    val converted = convertAt(ctx.input.rates, price, priceCurrency, currency, priceDate)
    return if (converted == null) gapCell(Gap.NO_RATE) else valueCell(converted / eps)
}

/** [heldOn] is the date whose holdings count in the slice view. */
private fun buildRow(ctx: Context, kind: PeriodKind, ends: List<String>, i: Int, heldOn: String): PeriodRow {
    val input = ctx.input
    val end = ends[i]
    val period = ctx.periods(kind).getValue(end)
    val currency = period.currency
    val doubtful = end in ctx.doubtful(kind)

    fun money(amount: Double?, isEps: Boolean = false): Cell {
        if (doubtful) return gapCell(Gap.DOUBTFUL, if (isEps) null else amount)
        var value = amount ?: return gapCell(Gap.NO_DATA)
        if (isEps || input.view != ReportView.COMPANY) {
            if (end < ctx.splitBefore) return gapCell(Gap.SPLIT)
            value /= sharesAt(ctx, kind, end) ?: return gapCell(Gap.NO_SHARES)
        }
        if (!isEps && input.view == ReportView.SLICE) {
            val held = sharesHeldOn(input.lots, heldOn)
            if (held == 0.0) return gapCell(Gap.NOT_HELD)
            value *= held
        }
        if (input.czk) {
            val rate = currency?.takeIf { it.isNotEmpty() }?.let { czkPer(input.rates, it, end) }
            value *= rate ?: return gapCell(Gap.NO_RATE)
        }
        return valueCell(value)
    }
    fun sum(a: Double?, b: Double?): Double? = if (a == null || b == null) null else a + b

    fun price(): Cell {
        if (doubtful) return gapCell(Gap.DOUBTFUL)
        if (currency.isNullOrEmpty()) return gapCell(Gap.NO_DATA)
        val found = valueOnOrBefore(input.prices, end)
        val from = input.priceCurrency
        if (found == null || from.isNullOrEmpty()) return gapCell(Gap.NO_PRICE)
        val converted = convertAt(input.rates, found, from, if (input.czk) "CZK" else currency, end)
        return if (converted == null) gapCell(Gap.NO_RATE) else valueCell(converted)
    }

    val needed = if (kind == PeriodKind.ANNUAL) 1 else 4
    val peEnds = if (kind == PeriodKind.ANNUAL) listOf(end) else quarterRun(ends, i) ?: listOf(end)

    return PeriodRow(
        end,
        currency,
        mapOf(
            FigureId.REVENUE to money(period.revenue),
            FigureId.EBIT to money(period.ebit),
            FigureId.EBITDA to money(sum(period.ebit, period.depreciation)),
            FigureId.EARNINGS to money(period.earnings),
            FigureId.EPS to money(period.earnings, isEps = true),
            FigureId.PE to peOf(
                ctx, kind, peEnds, needed, valueOnOrBefore(input.prices, end), input.priceCurrency, end,
            ),
            FigureId.OPERATING_CASH_FLOW to money(period.operatingCashFlow),
            FigureId.FREE_CASH_FLOW to money(sum(period.operatingCashFlow, period.investmentSpending)),
            FigureId.NET_CASH_FLOW to money(period.netCashFlow),
            FigureId.PRICE to price(),
        ),
    )
}

/** With one of these the quarters have no usable EPS, so the latest year answers instead. */
private val NO_EPS = setOf(Gap.DOUBTFUL, Gap.NO_DATA, Gap.SPLIT, Gap.NO_SHARES)

/** Live price over the newest four quarters in a row; the latest year if they are older or give no EPS. */
private fun peNow(ctx: Context, quarters: List<String>, latest: String?): PeNow {
    val input = ctx.input
    val run = quarters.indices.asSequence()
        .mapNotNull { quarterRun(quarters, it) }
        .firstOrNull { ends -> ends.all { input.report.quarterly.getValue(it).earnings != null } }
    if (run != null && !(latest != null && run[0] < latest)) {
        val cell = peOf(ctx, PeriodKind.QUARTERLY, run, 4, input.livePrice, input.livePriceCurrency, input.today)
        if (latest == null || cell.gap !in NO_EPS) return PeNow(cell, PeBasis.QUARTERS)
    }
    if (latest == null) return PeNow(gapCell(Gap.NO_DATA), null)
    val cell =
        peOf(ctx, PeriodKind.ANNUAL, listOf(latest), 1, input.livePrice, input.livePriceCurrency, input.today)
    return PeNow(cell, PeBasis.YEAR)
}

fun buildCompanyFigures(input: ReportInput): CompanyFigures {
    val report = input.report
    val ctx = Context(input)
    val years = newestFirst(report.annual)
    val quarters = newestFirst(report.quarterly)
    val latest = years.indexOfFirst {
        val period = report.annual.getValue(it)
        period.revenue != null || period.earnings != null
    }
    return CompanyFigures(
        annual = years.mapIndexed { i, end -> buildRow(ctx, PeriodKind.ANNUAL, years, i, end) },
        quarterly = quarters.mapIndexed { i, end -> buildRow(ctx, PeriodKind.QUARTERLY, quarters, i, end) },
        latestYear = if (latest < 0) null else buildRow(ctx, PeriodKind.ANNUAL, years, latest, input.today),
        peNow = peNow(ctx, quarters, years.getOrNull(latest)),
        lender = (report.annual.values + report.quarterly.values).all { it.ebit == null },
    )
}

/** Chart places oldest first, with an empty one for every period missing in between. */
fun periodSlots(rows: List<PeriodRow>, figure: FigureId, kind: PeriodKind): List<PeriodSlot> {
    val step = if (kind == PeriodKind.ANNUAL) 365.25 else 365.25 / 4
    val slots = mutableListOf<PeriodSlot>()
    var previous: String? = null
    for (row in rows.sortedBy { it.end }) {
        val missing = previous?.let { (daysBetween(it, row.end) / step).roundToInt() - 1 } ?: 0
        repeat(missing.coerceAtLeast(0)) { slots += PeriodSlot("", null) }
        slots += PeriodSlot(row.end.take(7), row.cells[figure]?.value)
        previous = row.end
    }
    return slots
}

/**
 * Prints like the web. From a million up it is JavaScript's `toFixed`, which rounds the exact binary
 * value; below it is `toLocaleString`, which rounds the shortest decimal form (2.675 gives 2.68) and
 * keeps the sign of a negative that rounds to zero.
 */
fun formatAmount(value: Double): String {
    if (!value.isFinite()) return if (value.isNaN()) "NaN" else "${value}T"
    for ((size, suffix) in listOf(1e12 to "T", 1e9 to "B", 1e6 to "M")) {
        if (abs(value) >= size) return String.format(Locale.US, "%.2f", BigDecimal(value / size)) + suffix
    }
    val sign = if (value.toRawBits() < 0) "-" else ""
    return sign + String.format(Locale.US, "%,.2f", BigDecimal.valueOf(abs(value)))
}
