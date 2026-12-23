import { useEffect, useRef, useState } from 'react'
import type { PortfolioRow, Quote } from '../types'
import { useCompanyReports } from '../hooks/useCompanyReports'
import { buildCompanyFigures, CompanyReport, History, ReportView } from '../utils/companyReports'
import { fetchFxHistory, fxHistCache } from '../utils/chartHistory'
import { localToday } from '../utils/localDate'
import { loadReportPrices } from '../utils/reportPrices'
import { columnClass, CompanyReportDetail, day, FIGURES, LENDER_NOTE, month, Toggle } from './CompanyReportDetail'
import { ReportCell, ReportNote } from './ReportCell'

interface Props {
  rows: PortfolioRow[]
  /** Keyed by upper-case ticker. The row's own price is not live for a sold or unquoted holding. */
  quotes: Map<string, Quote>
  convert: (amount: number, from: string, to: string) => number
}

const VIEWS: [ReportView, string][] = [['company', 'Whole company'], ['share', 'Per share'], ['slice', 'My slice']]

const PE_BASIS = { quarters: 'Price over the last four quarters', year: 'Price over the latest year' }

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

type Prices = { prices: History; currency: string | null }

/** Prices for the open company; undefined until the request for them has ended. */
function useReportPrices(ticker: string | null, oldestEnd: string | null) {
  const [loaded, setLoaded] = useState<Prices & { ticker: string }>()
  useEffect(() => {
    if (!ticker) return
    let cancelled = false
    loadReportPrices(ticker, oldestEnd)
      .catch((): Prices => ({ prices: [], currency: null }))
      .then((found) => { if (!cancelled) setLoaded({ ...found, ticker }) })
    return () => { cancelled = true }
  }, [ticker, oldestEnd])
  return loaded && loaded.ticker === ticker ? loaded : undefined
}

export function ReportsTab({ rows, quotes, convert }: Props) {
  const { answer, status, refresh, saveNewsSource } = useCompanyReports()
  const [view, setView] = useState<ReportView>('company')
  const [czk, setCzk] = useState(false)
  const [open, setOpen] = useState<string | null>(null)
  // The company whose button gets the focus back.
  const returnTo = useRef<string | null>(null)

  const stocks = rows
    .filter((r) => r.type === 'stock')
    .map((row) => {
      const ticker = row.ticker.trim().toUpperCase()
      const found = quotes.get(row.ticker.toUpperCase())
      const quote = found && found.price > 0 ? found : undefined
      return { row, ticker, quote, report: answer?.companies[ticker] }
    })
  const listed = stocks.filter((s) => hasFigures(s.report))

  const detail = listed.find((s) => s.ticker === open)
  const prices = useReportPrices(
    detail?.ticker ?? null,
    detail ? [...Object.keys(detail.report!.annual), ...Object.keys(detail.report!.quarterly)].sort()[0] : null,
  )

  const { rates, pending } = useRates([prices?.currency, ...listed.flatMap(({ quote, report }) => [
    quote?.currency,
    ...Object.values(report!.annual).map((p) => p.currency),
    ...Object.values(report!.quarterly).map((p) => p.currency),
  ])])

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

  return (
    <div className="reports-view">
      <div className="reports-bar">
        <Toggle options={VIEWS} value={view} onPick={setView} />
        <Toggle options={[[false, 'Own currency'], [true, 'CZK']]} value={czk} onPick={setCzk} />
        <span className="reports-checked muted">{checkedAt ? checkedLabel(checkedAt) : ''}</span>
        <button className="pie-group-btn reports-refresh" onClick={refresh} disabled={answer?.running}>Refresh</button>
      </div>

      {status === 'loading' && <p className="muted">Loading company figures…</p>}
      {status === 'unreachable' && <p className="loss">Could not reach the server for company figures.</p>}
      {answer && companies.length === 0 && (
        <p className="muted">{answer.running ? 'Collecting figures for the first time…' : 'No figures collected yet.'}</p>
      )}

      {detail && (
        <CompanyReportDetail
          key={detail.ticker}
          row={detail.row}
          ticker={detail.ticker}
          figures={buildCompanyFigures({
            report: detail.report!, lots: detail.row.positions, view, czk, today, rates,
            prices: prices?.prices ?? [], priceCurrency: prices?.currency ?? null,
            livePrice: detail.quote?.price ?? null, livePriceCurrency: detail.quote?.currency ?? null,
          })}
          view={view}
          czk={czk}
          staleSince={detail.report!.error ? detail.report!.checkedAt : null}
          ratesPending={pending}
          pricesPending={!prices}
          priceCurrency={prices?.currency ?? null}
          convert={convert}
          address={answer!.newsSources[detail.ticker] ?? ''}
          news={answer!.news[detail.ticker]}
          onSave={saveNewsSource}
          onBack={() => { returnTo.current = detail.ticker; setOpen(null) }}
        />
      )}

      {!detail && listed.length > 0 && (
        <div className="tax-table-wrap">
          <table className="tax-table">
            <thead>
              <tr>
                <th>Company</th>
                <th className="group-end">Year to</th>
                {FIGURES.map((f, i) => <th key={f.id} className={columnClass(FIGURES, i)} title={f.title}>{f.label}</th>)}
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
                        <button
                          type="button"
                          className="report-company"
                          onClick={() => setOpen(ticker)}
                          ref={(el) => {
                            if (!el || returnTo.current !== ticker) return
                            returnTo.current = null
                            el.focus()
                          }}
                        >{row.name}</button>
                        {report!.error && report!.checkedAt && (
                          <span className="name">last checked {day(report!.checkedAt)}</span>
                        )}
                      </div>
                    </td>
                    <td className="group-end">
                      {latestYear
                        ? [month(latestYear.end), czk ? 'CZK' : latestYear.currency].filter(Boolean).join(' · ')
                        : <span className="muted">no data</span>}
                    </td>
                    {FIGURES.map(({ id }, i) => {
                      const cell = id === 'pe' ? peNow : latestYear?.cells[id] ?? { value: null, gap: 'no-data' as const, raw: null }
                      return (
                        <td key={id} className={columnClass(FIGURES, i)} title={id === 'pe' && peNow.basis ? PE_BASIS[peNow.basis] : undefined}>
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
                            <ReportNote mark="ⓘ" note={LENDER_NOTE} />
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
      {!detail && listed.length > 0 && (
        <p className="tax-footnote">
          P/E uses the live price and the last four quarters, or the latest year where marked. EBITDA, EPS, P/E and free cash flow are calculated.
        </p>
      )}
      {!detail && view === 'slice' && listed.length > 0 && (
        <p className="tax-footnote">My slice: latest full year at the shares you own today</p>
      )}
      {!detail && answer && gapLines.map(([label, found]) => found.length > 0 && (
        <p key={label} className="tax-footnote">{label}: {found.map((s) => s.ticker).join(', ')}</p>
      ))}
    </div>
  )
}
