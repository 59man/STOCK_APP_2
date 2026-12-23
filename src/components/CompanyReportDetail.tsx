import { FormEvent, useState } from 'react'
import { Bar, BarChart, CartesianGrid, ReferenceLine, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import type { PortfolioRow } from '../types'
import type { NewsEntry } from '../hooks/useCompanyReports'
import { Cell, CompanyFigures, FigureId, formatAmount, PeriodKind, periodSlots, ReportView } from '../utils/companyReports'
import { PriceChart } from './PriceChart'
import { isPending, ReportCell, ReportNote } from './ReportCell'

/** Columns of one group share a colour, set in App.css. */
type Group = 'results' | 'price' | 'cash'
/** `long` names a figure where the column beside it cannot: in the picker and over the chart. */
interface Figure { id: FigureId; group: Group; label: string; long?: string; title?: string }

export const FIGURES: Figure[] = [
  { id: 'revenue', group: 'results', label: 'Revenue' },
  { id: 'ebit', group: 'results', label: 'EBIT' },
  { id: 'ebitda', group: 'results', label: 'EBITDA', title: 'calculated' },
  { id: 'earnings', group: 'results', label: 'Earnings' },
  { id: 'eps', group: 'results', label: 'EPS', title: 'calculated' },
  { id: 'pe', group: 'price', label: 'P/E' },
  { id: 'operatingCashFlow', group: 'cash', label: 'Cash flow: operating', long: 'Operating cash flow' },
  { id: 'freeCashFlow', group: 'cash', label: 'free', long: 'Free cash flow', title: 'calculated' },
  { id: 'netCashFlow', group: 'cash', label: 'net', long: 'Net cash flow' },
]
const afterPe = FIGURES.findIndex((f) => f.id === 'pe') + 1
const DETAIL_FIGURES: Figure[] = [
  ...FIGURES.slice(0, afterPe), { id: 'price', group: 'price', label: 'Price at period end' }, ...FIGURES.slice(afterPe),
]

/** `group-end` draws the heavier line, after the last column of a group and after the neutral ones. */
export const columnClass = (figures: Figure[], i: number) =>
  `col-${figures[i].group}${figures[i + 1] && figures[i + 1].group !== figures[i].group ? ' group-end' : ''}`

export const LENDER_NOTE = 'For banks and lenders, cash flow mostly shows deposits and loans moving.'

/** A date without a time (a headline's) needs `timeZone: 'UTC'`, or west of UTC it shows the day before. */
export const day = (iso: string, timeZone?: string) =>
  new Date(iso).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric', timeZone })
export const month = (end: string) => new Date(end).toLocaleDateString('en-US', { month: 'short', year: 'numeric', timeZone: 'UTC' })

export function Toggle<T>({ options, value, onPick }: { options: [T, string][]; value: T; onPick: (v: T) => void }) {
  return (
    <div className="pie-group-toggle">
      {options.map(([option, label]) => (
        <button
          key={label}
          className={`pie-group-btn${option === value ? ' active' : ''}`}
          aria-pressed={option === value}
          onClick={() => onPick(option)}
        >{label}</button>
      ))}
    </div>
  )
}

const VIEW_NAME: Record<ReportView, string> = { company: 'whole company', share: 'per share', slice: 'my slice' }
const KINDS: [PeriodKind, string][] = [['annual', 'Year'], ['quarterly', 'Quarter']]
const figureText = (figure: FigureId, value: number) => (figure === 'pe' ? value.toFixed(1) : formatAmount(value))
/** 20.00M is 20M on an axis. */
const tickText = (value: number) => formatAmount(value).replace(/\.00(?!\d)|(?<=\.\d)0(?!\d)/, '')

function FigureChart({ slots, figure, group }: { slots: ReturnType<typeof periodSlots>; figure: FigureId; group: Group }) {
  const label = (i: number) => (slots[i]?.label ? month(`${slots[i].label}-01`) : '')
  return (
    <div className="report-chart">
      <ResponsiveContainer width="100%" height={220}>
        {/* By position, because the empty places all have the same empty label. */}
        <BarChart data={slots.map((s, i) => ({ ...s, i }))} margin={{ top: 8, right: 8, left: 0, bottom: 0 }}>
          <CartesianGrid vertical={false} stroke="var(--border)" />
          <XAxis dataKey="i" tickFormatter={label} tick={{ fontSize: 10, fill: '#888' }} tickLine={false} minTickGap={12} />
          <YAxis tickFormatter={tickText} tick={{ fontSize: 10, fill: '#888' }} tickLine={false} axisLine={false} width={56} />
          {slots.some((s) => s.value != null && s.value < 0) && <ReferenceLine y={0} stroke="var(--muted)" />}
          <Tooltip
            cursor={{ fill: 'var(--hover)' }}
            content={({ active, payload }) => {
              const point = payload?.[0]?.payload as { value: number | null; i: number } | undefined
              if (!active || point?.value == null) return null
              return (
                <div className="pie-tooltip">
                  <div className="pie-tooltip-name">{figureText(figure, point.value)}</div>
                  <div>{label(point.i)}</div>
                </div>
              )
            }}
          />
          {/* The radius goes to the value end, also below zero. */}
          <Bar dataKey="value" fill={`var(--report-${group})`} maxBarSize={24} radius={[4, 4, 0, 0]} isAnimationActive={false} />
        </BarChart>
      </ResponsiveContainer>
    </div>
  )
}

const NEWS_PROBLEM: Record<string, string> = {
  'no-items': 'No headlines were found on the news page.',
  refused: 'The news page refused the request.',
  unreachable: 'The news page could not be reached.',
  'bad-address': 'The news page leads to an address that is not on the public internet.',
}

interface NewsProps {
  ticker: string
  address: string
  news: NewsEntry | undefined
  onSave: (ticker: string, address: string) => Promise<string | null>
}

function News({ ticker, address, news, onSave }: NewsProps) {
  // Filled once, so polling does not overwrite what is being typed.
  const [typed, setTyped] = useState(address)
  const [reason, setReason] = useState<string | null>(null)
  const [saving, setSaving] = useState(false)

  const save = async (e: FormEvent) => {
    e.preventDefault()
    setSaving(true)
    setReason(null)
    setReason(await onSave(ticker, typed.trim()))
    setSaving(false)
  }

  return (
    <section className="report-news">
      <h4>News</h4>
      {!address && <p className="muted">No news page set for this company.</p>}
      {address && !news && <p className="muted">The news page has not been checked yet.</p>}
      {address && news?.error && (
        <p>
          {NEWS_PROBLEM[news.error.code] ?? NEWS_PROBLEM.unreachable}{' '}
          <a href={address} target="_blank" rel="noopener noreferrer">Open the news page</a>
        </p>
      )}
      {address && news && news.items.length > 0 && (
        <ul>
          {news.items.map((item) => (
            <li key={item.url}>
              <a href={item.url} target="_blank" rel="noopener noreferrer">{item.title}</a>{' '}
              <span className="muted">{day(item.date, 'UTC')}</span>
            </li>
          ))}
        </ul>
      )}
      <form className="report-news-form" onSubmit={save}>
        <label>
          News page address
          <input type="text" inputMode="url" value={typed} onChange={(e) => setTyped(e.target.value)} />
        </label>
        <button type="submit" className="pie-group-btn reports-refresh" disabled={saving}>Save</button>
        {reason && <span role="alert" className="loss">{reason}</span>}
      </form>
    </section>
  )
}

interface Props extends NewsProps {
  row: PortfolioRow
  figures: CompanyFigures
  view: ReportView
  czk: boolean
  /** Date of the last good figures, given only when the latest check failed. */
  staleSince: string | null
  ratesPending: boolean
  pricesPending: boolean
  /** The currency the company's shares trade in, from its loaded price history. */
  priceCurrency: string | null
  convert: (amount: number, from: string, to: string) => number
  onBack: () => void
}

export function CompanyReportDetail({
  row, figures, view, czk, staleSince, ratesPending, pricesPending, priceCurrency, convert, onBack, ...news
}: Props) {
  const [kind, setKind] = useState<PeriodKind>('annual')
  const [figure, setFigure] = useState<FigureId>('revenue')

  // A period without a currency holds only a share count.
  const periods = figures[kind].filter((p) => p.currency !== null)
  const picked = DETAIL_FIGURES.find((f) => f.id === figure)!
  const shownCurrency = czk ? 'CZK' : periods[0]?.currency
  // One axis holds one currency. P/E has none, and CZK is one already.
  const otherCurrency = (p: (typeof periods)[number]) => figure !== 'pe' && !czk && p.currency !== shownCurrency
  const empty: Cell = { value: null, gap: 'no-data', raw: null }
  const slots = periodSlots(
    periods.map((p) => (otherCurrency(p) ? { ...p, cells: { ...p.cells, [figure]: empty } } : p)),
    figure, kind,
  )
  const drawable = slots.some((s) => s.value != null)
  const waiting = periods.some((p) => !otherCurrency(p) && isPending(p.cells[figure], ratesPending, pricesPending))
  // Not the row's currency alone: without a quote that is the currency the lot was bought in.
  const tradingCurrency = priceCurrency ?? row.nativeCurrency
  // EPS is per share and the price is one share's, whatever the view says.
  const heading = [
    picked.long ?? picked.label,
    ...(figure === 'eps' || figure === 'pe' || figure === 'price' ? [] : [VIEW_NAME[view]]),
    ...(figure === 'pe' ? [] : [shownCurrency]),
  ].join(', ')

  return (
    <div className="report-detail">
      <div className="reports-bar">
        {/* Focus follows the view, so a keyboard user is not left on a button that is gone. */}
        <button autoFocus className="pie-group-btn reports-refresh" onClick={onBack}>← All companies</button>
        <h3>{row.name}</h3>
        {staleSince && <span className="muted">last checked {day(staleSince)}</span>}
      </div>

      <div className="reports-bar">
        <Toggle options={KINDS} value={kind} onPick={setKind} />
        <select className="bench-select" aria-label="Figure" value={figure} onChange={(e) => setFigure(e.target.value as FigureId)}>
          {DETAIL_FIGURES.map((f) => <option key={f.id} value={f.id}>{f.long ?? f.label}</option>)}
        </select>
      </div>

      {periods.length === 0
        ? <p className="muted">No {kind === 'annual' ? 'yearly' : 'quarterly'} figures.</p>
        : (
          <>
            <h4>{heading}</h4>
            {drawable
              ? <FigureChart slots={slots} figure={figure} group={picked.group} />
              : <p className="muted report-nothing">{waiting ? '…' : 'Nothing to draw for this figure. The table below says why.'}</p>}
            {periods.some((p) => otherCurrency(p) && p.cells[figure].value != null) && (
              <p className="tax-footnote">Periods in another currency are only in the table. Choose CZK to compare them.</p>
            )}
          </>
        )}

      {/* Only once the trading currency is known, so the chart is not fetched twice. */}
      {pricesPending
        ? <div className="chart-placeholder">Loading chart…</div>
        : (
          <>
            <h4>Share price, {tradingCurrency}</h4>
            <PriceChart ticker={row.ticker} tickerCurrency={tradingCurrency} displayCurrency={tradingCurrency} convert={convert} />
          </>
        )}

      {periods.length > 0 && (
        <>
          <div className="tax-table-wrap">
            <table className="tax-table">
              <thead>
                <tr>
                  <th className="group-end">Period</th>
                  {DETAIL_FIGURES.map((f, i) => (
                    <th key={f.id} className={columnClass(DETAIL_FIGURES, i)} title={f.title}>
                      {f.label}
                      {f.id === 'operatingCashFlow' && figures.lender && <ReportNote mark="ⓘ" note={LENDER_NOTE} />}
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {periods.map((p) => (
                  <tr key={p.end}>
                    <td className="group-end">{month(p.end)} · {czk ? 'CZK' : p.currency}</td>
                    {DETAIL_FIGURES.map(({ id }, i) => (
                      <td key={id} className={columnClass(DETAIL_FIGURES, i)}>
                        <ReportCell
                          cell={p.cells[id]}
                          figure={id}
                          currency={p.currency}
                          ratesPending={ratesPending}
                          pricePending={pricesPending}
                        />
                      </td>
                    ))}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <p className="tax-footnote">EBITDA, EPS, P/E and free cash flow are calculated.</p>
          {view === 'slice' && <p className="tax-footnote">My slice: the shares you held at the end of each period</p>}
        </>
      )}

      <News {...news} />
    </div>
  )
}
