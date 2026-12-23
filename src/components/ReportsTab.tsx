import { useEffect, useState } from 'react'
import type { PortfolioRow, Quote } from '../types'
import { useCompanyReports } from '../hooks/useCompanyReports'
import { buildCompanyFigures, CompanyReport, FigureId, ReportView } from '../utils/companyReports'
import { fetchFxHistory, fxHistCache } from '../utils/chartHistory'
import { localToday } from '../utils/localDate'
import { ReportCell, ReportNote } from './ReportCell'

interface Props {
  rows: PortfolioRow[]
  /** Keyed by upper-case ticker. The row's own price is not live for a sold or unquoted holding. */
  quotes: Map<string, Quote>
  convert: (amount: number, from: string, to: string) => number
}

const VIEWS: [ReportView, string][] = [['company', 'Whole company'], ['share', 'Per share'], ['slice', 'My slice']]

const FIGURES: { id: FigureId; label: string; title?: string }[] = [
  { id: 'revenue', label: 'Revenue' },
  { id: 'ebit', label: 'EBIT' },
  { id: 'ebitda', label: 'EBITDA', title: 'calculated' },
  { id: 'earnings', label: 'Earnings' },
  { id: 'eps', label: 'EPS', title: 'calculated' },
  { id: 'pe', label: 'P/E' },
  { id: 'operatingCashFlow', label: 'Cash flow: operating' },
  { id: 'freeCashFlow', label: 'free', title: 'calculated' },
  { id: 'netCashFlow', label: 'net' },
]

const PE_BASIS = { quarters: 'Price over the last four quarters', year: 'Price over the latest year' }

const day = (iso: string) => new Date(iso).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' })
const month = (end: string) => new Date(end).toLocaleDateString('en-US', { month: 'short', year: 'numeric', timeZone: 'UTC' })

function checkedLabel(iso: string) {
  const at = new Date(iso)
  const date = at.toDateString() === new Date().toDateString() ? 'today' : day(iso)
  return `checked ${date} ${at.toLocaleTimeString('en-GB', { hour: '2-digit', minute: '2-digit' })}`
}

const hasFigures = (report?: CompanyReport) =>
  !!report && Object.keys(report.annual).length + Object.keys(report.quarterly).length > 0

/** CZK histories for every currency named; pending until the request for them has ended. */
function useRates(currencies: (string | null | undefined)[]) {
  const key = [...new Set(currencies)].filter((c) => c && c !== 'CZK').sort().join(',')
  const [loaded, setLoaded] = useState('')
  useEffect(() => {
    let cancelled = false
    Promise.all(key ? key.split(',').map(fetchFxHistory) : []).then(() => { if (!cancelled) setLoaded(key) })
    return () => { cancelled = true }
  }, [key])
  return { rates: Object.fromEntries(fxHistCache), pending: loaded !== key }
}

export function ReportsTab({ rows, quotes }: Props) {
  const { answer, status, refresh } = useCompanyReports()
  const [view, setView] = useState<ReportView>('company')
  const [czk, setCzk] = useState(false)

  const stocks = rows
    .filter((r) => r.type === 'stock')
    .map((row) => {
      const ticker = row.ticker.trim().toUpperCase()
      const found = quotes.get(row.ticker.toUpperCase())
      const quote = found && found.price > 0 ? found : undefined
      return { row, ticker, quote, report: answer?.companies[ticker] }
    })
  const listed = stocks.filter((s) => hasFigures(s.report))

  const { rates, pending } = useRates(listed.flatMap(({ quote, report }) => [
    quote?.currency,
    ...Object.values(report!.annual).map((p) => p.currency),
    ...Object.values(report!.quarterly).map((p) => p.currency),
  ]))

  if (stocks.length === 0) return <div className="reports-view empty-state">No stocks in this portfolio.</div>

  const today = localToday()
  const companies = Object.values(answer?.companies ?? {})
  const checkedAt = answer?.checkedAt ?? companies.map((c) => c.checkedAt ?? '').sort().pop()
  // A ticker without figures: the source knows nothing, the check failed, or no run reached it yet.
  const without = stocks.filter((s) => !hasFigures(s.report))
  const gapLines: [string, typeof without][] = [
    ['No company figures', without.filter((s) => s.report && (s.report.error?.code ?? 'no-data') === 'no-data')],
    ['Could not be checked yet', without.filter((s) => (s.report?.error?.code ?? 'no-data') !== 'no-data')],
    ['Not collected yet', companies.length ? without.filter((s) => !s.report) : []],
  ]

  const toggle = <T,>(options: [T, string][], value: T, onPick: (v: T) => void) => (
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

  return (
    <div className="reports-view">
      <div className="reports-bar">
        {toggle(VIEWS, view, setView)}
        {toggle([[false, 'Own currency'], [true, 'CZK']], czk, setCzk)}
        <span className="reports-checked muted">{checkedAt ? checkedLabel(checkedAt) : ''}</span>
        <button className="pie-group-btn reports-refresh" onClick={refresh} disabled={answer?.running}>Refresh</button>
      </div>

      {status === 'loading' && <p className="muted">Loading company figures…</p>}
      {status === 'unreachable' && <p className="loss">Could not reach the server for company figures.</p>}
      {answer && companies.length === 0 && (
        <p className="muted">{answer.running ? 'Collecting figures for the first time…' : 'No figures collected yet.'}</p>
      )}

      {listed.length > 0 && (
        <div className="tax-table-wrap">
          <table className="tax-table">
            <thead>
              <tr>
                <th>Company</th>
                <th>Year to</th>
                {FIGURES.map((f) => <th key={f.id} title={f.title}>{f.label}</th>)}
              </tr>
            </thead>
            <tbody>
              {listed.map(({ row, ticker, quote, report }) => {
                const { latestYear, peNow, lender } = buildCompanyFigures({
                  report: report!, lots: row.positions, view, czk, today, rates,
                  prices: [], priceCurrency: null,
                  livePrice: quote?.price ?? null, livePriceCurrency: quote?.currency ?? null,
                })
                return (
                  <tr key={ticker}>
                    <td>
                      <div className="report-name">
                        {row.name}
                        {report!.error && report!.checkedAt && (
                          <span className="name">last checked {day(report!.checkedAt)}</span>
                        )}
                      </div>
                    </td>
                    <td>
                      {latestYear
                        ? [month(latestYear.end), czk ? 'CZK' : latestYear.currency].filter(Boolean).join(' · ')
                        : <span className="muted">no data</span>}
                    </td>
                    {FIGURES.map(({ id }) => {
                      const cell = id === 'pe' ? peNow : latestYear?.cells[id] ?? { value: null, gap: 'no-data' as const, raw: null }
                      return (
                        <td key={id} title={id === 'pe' && peNow.basis ? PE_BASIS[peNow.basis] : undefined}>
                          <ReportCell
                            cell={cell}
                            figure={id}
                            currency={latestYear?.currency}
                            ratesPending={pending}
                            pricePending={id === 'pe' && row.loading && !quote}
                          />
                          {id === 'pe' && peNow.basis === 'year' && (peNow.value != null || peNow.gap === 'loss') && (
                            <> <span className="report-basis">latest year</span></>
                          )}
                          {id === 'operatingCashFlow' && lender && (
                            <ReportNote mark="ⓘ" note="For banks and lenders, cash flow mostly shows deposits and loans moving." />
                          )}
                        </td>
                      )
                    })}
                  </tr>
                )
              })}
            </tbody>
          </table>
        </div>
      )}
      {listed.length > 0 && (
        <p className="tax-footnote">
          P/E uses the live price and the last four quarters, or the latest year where marked. EBITDA, EPS, P/E and free cash flow are calculated.
        </p>
      )}
      {view === 'slice' && listed.length > 0 && (
        <p className="tax-footnote">My slice: latest full year at the shares you own today</p>
      )}
      {answer && gapLines.map(([label, found]) => found.length > 0 && (
        <p key={label} className="tax-footnote">{label}: {found.map((s) => s.ticker).join(', ')}</p>
      ))}
    </div>
  )
}
