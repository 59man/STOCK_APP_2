// Figures of the Reports tab. Written twice: core/calc/CompanyReports.kt must follow every rule here,
// and test-fixtures/company-reports/cases.json pins both.
import type { Position } from '../types'
import { isClosedLot } from './rowDerivation'

/** Ascending by date. Rates are CZK per unit. */
export type History = [string, number][]
export type PeriodKind = 'annual' | 'quarterly'
export type ReportView = 'company' | 'share' | 'slice'
export type FigureId = 'revenue' | 'ebit' | 'ebitda' | 'earnings' | 'eps' | 'pe'
  | 'operatingCashFlow' | 'freeCashFlow' | 'netCashFlow' | 'price'
export type Gap = 'no-data' | 'no-shares' | 'not-held' | 'no-rate' | 'no-price' | 'loss' | 'doubtful' | 'split'

export interface PeriodFigures {
  /** Null for a period that holds only a share count. */
  currency: string | null
  revenue: number | null
  ebit: number | null
  depreciation: number | null
  earnings: number | null
  shares: number | null
  operatingCashFlow: number | null
  investmentSpending: number | null
  netCashFlow: number | null
}
export interface CompanyReport {
  checkedAt: string | null
  error: { code: string; at: string } | null
  annual: Record<string, PeriodFigures>
  quarterly: Record<string, PeriodFigures>
}
export interface Cell { value: number | null; gap: Gap | null; raw: number | null }
export interface PeriodRow { end: string; currency: string | null; cells: Record<FigureId, Cell> }
export interface CompanyFigures {
  annual: PeriodRow[] // newest first
  quarterly: PeriodRow[] // newest first
  latestYear: PeriodRow | null
  peNow: Cell & { basis: 'quarters' | 'year' | null }
  lender: boolean
}
export type LotDates = Pick<Position, 'quantity' | 'buyDate' | 'sellPrice' | 'sellDate'>
export interface ReportInput {
  report: CompanyReport
  lots: LotDates[]
  view: ReportView
  czk: boolean
  today: string
  rates: Record<string, History>
  prices: History
  priceCurrency: string | null
  livePrice: number | null
  livePriceCurrency: string | null
}

const DAY_MS = 86_400_000
const daysBetween = (from: string, to: string) => (Date.parse(to) - Date.parse(from)) / DAY_MS
// 02-29 has no date a year earlier, so it becomes 02-28.
const yearBefore = (date: string) => `${Number(date.slice(0, 4)) - 1}${date.slice(4).replace('-02-29', '-02-28')}`
const newestFirst = (periods: Record<string, PeriodFigures>) => Object.keys(periods).sort().reverse()

const gapCell = (gap: Gap, raw: number | null = null): Cell => ({ value: null, gap, raw })
const valueCell = (value: number): Cell => ({ value, gap: null, raw: null })

export function sharesHeldOn(lots: LotDates[], date: string): number {
  return lots
    .filter((lot) => lot.buyDate <= date && !(isClosedLot(lot) && lot.sellDate! <= date))
    .reduce((sum, lot) => sum + lot.quantity, 0)
}

/** Strictly backwards: a missing old value stays missing. */
export function valueOnOrBefore(history: History, date: string, maxAgeDays = 10): number | null {
  for (let i = history.length - 1; i >= 0; i--) {
    const [day, value] = history[i]
    if (day <= date) return daysBetween(day, date) <= maxAgeDays ? value : null
  }
  return null
}

const czkPer = (rates: Record<string, History>, currency: string, date: string) =>
  currency === 'CZK' ? 1 : valueOnOrBefore(rates[currency] ?? [], date)

function convertAt(rates: Record<string, History>, amount: number, from: string, to: string, date: string) {
  if (from === to) return amount
  const fromRate = czkPer(rates, from, date)
  const toRate = czkPer(rates, to, date)
  return fromRate == null || toRate == null ? null : (amount * fromRate) / toRate
}

/** Ends of periods whose revenue is over 5 times off the next newer accepted one. */
function doubtfulEnds(periods: Record<string, PeriodFigures>, rates: Record<string, History>): Set<string> {
  const doubtful = new Set<string>()
  let accepted: { end: string; revenue: number; currency: string } | null = null
  for (const end of newestFirst(periods)) {
    const { revenue, currency } = periods[end]
    if (revenue == null || revenue <= 0 || !currency) continue
    if (accepted) {
      let older: number | null = revenue
      let newer: number | null = accepted.revenue
      if (currency !== accepted.currency) {
        older = convertAt(rates, revenue, currency, 'CZK', end)
        newer = convertAt(rates, accepted.revenue, accepted.currency, 'CZK', accepted.end)
      }
      if (older != null && newer != null && (older > 5 * newer || newer > 5 * older)) {
        doubtful.add(end)
        continue
      }
    }
    accepted = { end, revenue, currency }
  }
  return doubtful
}

/** Share counts of years and quarters as one ascending timeline. */
function shareTimeline(report: CompanyReport): History {
  const counts = new Map<string, number>()
  for (const periods of [report.quarterly, report.annual]) {
    for (const [end, { shares }] of Object.entries(periods)) {
      if (shares != null && shares > 0) counts.set(end, shares)
    }
  }
  return [...counts].sort(([a], [b]) => a.localeCompare(b))
}

/** Periods ending before this date are on the far side of a likely split; '' when there is none. */
function splitDate(timeline: History): string {
  for (let i = timeline.length - 1; i > 0; i--) {
    const [date, newer] = timeline[i]
    const older = timeline[i - 1][1]
    if (newer >= 1.8 * older || older >= 1.8 * newer) return date
  }
  return ''
}

interface Context {
  input: ReportInput
  doubtful: Record<PeriodKind, Set<string>>
  timeline: History
  splitBefore: string
}

/** The period's own count, else the latest earlier one no more than 12 months old. */
function sharesAt(ctx: Context, kind: PeriodKind, end: string): number | null {
  const own = ctx.input.report[kind][end].shares
  if (own != null && own > 0) return own
  const earliest = yearBefore(end)
  const found = [...ctx.timeline].reverse().find(([date]) => date <= end && date >= earliest)
  return found ? found[1] : null
}

/** Four quarters in a row, newest first, starting at index i. */
function quarterRun(ends: string[], i: number): string[] | null {
  const run = ends.slice(i, i + 4)
  const inRow = run.every((end, k) => {
    if (k === 0) return true
    const days = daysBetween(end, run[k - 1])
    return days >= 80 && days <= 100
  })
  return run.length === 4 && inRow ? run : null
}

/** Price over the summed EPS of `ends` (one year, or four quarters newest first). */
function peOf(
  ctx: Context, kind: PeriodKind, ends: string[], needed: number,
  price: number | null, priceCurrency: string | null, priceDate: string,
): Cell {
  if (ends.some((end) => ctx.doubtful[kind].has(end))) return gapCell('doubtful')
  const periods = ends.map((end) => ctx.input.report[kind][end])
  const currency = periods[0].currency
  if (periods.length < needed || !currency
    || periods.some((p) => p.earnings == null || p.currency !== currency)) return gapCell('no-data')
  if (ends.some((end) => end < ctx.splitBefore)) return gapCell('split')
  let eps = 0
  for (let i = 0; i < ends.length; i++) {
    const shares = sharesAt(ctx, kind, ends[i])
    if (shares == null) return gapCell('no-shares')
    eps += periods[i].earnings! / shares
  }
  if (eps <= 0) return gapCell('loss')
  if (price == null || !priceCurrency) return gapCell('no-price')
  const converted = convertAt(ctx.input.rates, price, priceCurrency, currency, priceDate)
  return converted == null ? gapCell('no-rate') : valueCell(converted / eps)
}

/** heldOn is the date whose holdings count in the slice view. */
function buildRow(ctx: Context, kind: PeriodKind, ends: string[], i: number, heldOn: string): PeriodRow {
  const { report, view, czk, rates, lots, prices, priceCurrency } = ctx.input
  const end = ends[i]
  const period = report[kind][end]
  const { currency } = period
  const doubtful = ctx.doubtful[kind].has(end)

  const money = (amount: number | null, isEps = false): Cell => {
    if (doubtful) return gapCell('doubtful', isEps ? null : amount)
    if (amount == null) return gapCell('no-data')
    let value = amount
    if (isEps || view !== 'company') {
      if (end < ctx.splitBefore) return gapCell('split')
      const shares = sharesAt(ctx, kind, end)
      if (shares == null) return gapCell('no-shares')
      value /= shares
    }
    if (!isEps && view === 'slice') {
      const held = sharesHeldOn(lots, heldOn)
      if (held === 0) return gapCell('not-held')
      value *= held
    }
    if (czk) {
      const rate = currency ? czkPer(rates, currency, end) : null
      if (rate == null) return gapCell('no-rate')
      value *= rate
    }
    return valueCell(value)
  }
  const sum = (a: number | null, b: number | null) => (a == null || b == null ? null : a + b)

  const price = (): Cell => {
    if (doubtful) return gapCell('doubtful')
    if (!currency) return gapCell('no-data')
    const found = valueOnOrBefore(prices, end)
    if (found == null || !priceCurrency) return gapCell('no-price')
    const converted = convertAt(rates, found, priceCurrency, czk ? 'CZK' : currency, end)
    return converted == null ? gapCell('no-rate') : valueCell(converted)
  }

  const needed = kind === 'annual' ? 1 : 4
  const peEnds = kind === 'annual' ? [end] : quarterRun(ends, i) ?? [end]

  return {
    end,
    currency,
    cells: {
      revenue: money(period.revenue),
      ebit: money(period.ebit),
      ebitda: money(sum(period.ebit, period.depreciation)),
      earnings: money(period.earnings),
      eps: money(period.earnings, true),
      pe: peOf(ctx, kind, peEnds, needed, valueOnOrBefore(prices, end), priceCurrency, end),
      operatingCashFlow: money(period.operatingCashFlow),
      freeCashFlow: money(sum(period.operatingCashFlow, period.investmentSpending)),
      netCashFlow: money(period.netCashFlow),
      price: price(),
    },
  }
}

/** With one of these the quarters have no usable EPS, so the latest year answers instead. */
const NO_EPS: (Gap | null)[] = ['doubtful', 'no-data', 'split', 'no-shares']

/** Live price over the newest four quarters in a row; the latest year if they are older or give no EPS. */
function peNow(ctx: Context, quarters: string[], latest: string | undefined): CompanyFigures['peNow'] {
  const { report, livePrice, livePriceCurrency, today } = ctx.input
  const run = quarters
    .map((_, i) => quarterRun(quarters, i))
    .find((ends) => ends?.every((end) => report.quarterly[end].earnings != null))
  if (run && !(latest && run[0] < latest)) {
    const cell = peOf(ctx, 'quarterly', run, 4, livePrice, livePriceCurrency, today)
    if (!latest || !NO_EPS.includes(cell.gap)) return { ...cell, basis: 'quarters' }
  }
  if (!latest) return { ...gapCell('no-data'), basis: null }
  return { ...peOf(ctx, 'annual', [latest], 1, livePrice, livePriceCurrency, today), basis: 'year' }
}

export function buildCompanyFigures(input: ReportInput): CompanyFigures {
  const { report, rates, today } = input
  const timeline = shareTimeline(report)
  const ctx: Context = {
    input,
    timeline,
    splitBefore: splitDate(timeline),
    doubtful: { annual: doubtfulEnds(report.annual, rates), quarterly: doubtfulEnds(report.quarterly, rates) },
  }
  const years = newestFirst(report.annual)
  const quarters = newestFirst(report.quarterly)
  const latest = years.findIndex((end) => report.annual[end].revenue != null || report.annual[end].earnings != null)
  return {
    annual: years.map((end, i) => buildRow(ctx, 'annual', years, i, end)),
    quarterly: quarters.map((end, i) => buildRow(ctx, 'quarterly', quarters, i, end)),
    latestYear: latest < 0 ? null : buildRow(ctx, 'annual', years, latest, today),
    peNow: peNow(ctx, quarters, years[latest]),
    lender: [...Object.values(report.annual), ...Object.values(report.quarterly)].every((p) => p.ebit == null),
  }
}

/** Chart places oldest first, with an empty one for every period missing in between. */
export function periodSlots(rows: PeriodRow[], figure: FigureId, kind: PeriodKind) {
  const step = kind === 'annual' ? 365.25 : 365.25 / 4
  const slots: { label: string; value: number | null }[] = []
  let previous: string | null = null
  for (const row of [...rows].sort((a, b) => a.end.localeCompare(b.end))) {
    const missing = previous ? Math.round(daysBetween(previous, row.end) / step) - 1 : 0
    for (let i = 0; i < missing; i++) slots.push({ label: '', value: null })
    slots.push({ label: row.end.slice(0, 7), value: row.cells[figure].value })
    previous = row.end
  }
  return slots
}

export function formatAmount(value: number): string {
  for (const [size, suffix] of [[1e12, 'T'], [1e9, 'B'], [1e6, 'M']] as const) {
    if (Math.abs(value) >= size) return `${(value / size).toFixed(2)}${suffix}`
  }
  return value.toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}
