import { Cell, FigureId, formatAmount, Gap } from '../utils/companyReports'

const GAP_TEXT: Record<Gap, string> = {
  'no-data': 'no data',
  'no-shares': 'no share count',
  'not-held': 'not held',
  'no-rate': 'no rate',
  'no-price': 'no price',
  loss: 'loss',
  doubtful: 'doubtful',
  split: 'split?',
}

/** A short mark that opens its explanation on click, tap or Enter. */
export function ReportNote({ mark, note }: { mark: string; note: string }) {
  return (
    <details className="report-note">
      <summary title={note}>{mark}</summary>
      <span>{note}</span>
    </details>
  )
}

/** ratesPending: the rate is still on its way, so "no rate" would be premature. */
export function ReportCell({ cell, figure, ratesPending }: { cell: Cell; figure: FigureId; ratesPending?: boolean }) {
  if (cell.value != null) return <>{figure === 'pe' ? cell.value.toFixed(1) : formatAmount(cell.value)}</>
  const gap = cell.gap ?? 'no-data'
  if (gap === 'no-rate' && ratesPending) return <span className="muted">…</span>
  if (gap === 'split') return <ReportNote mark={GAP_TEXT[gap]} note="share count changed, possible split" />
  if (gap === 'doubtful') {
    const raw = cell.raw == null ? '' : ` (source value: ${formatAmount(cell.raw)})`
    return <ReportNote mark={GAP_TEXT[gap]} note={`source value looks wrong${raw}`} />
  }
  return <span className="muted">{GAP_TEXT[gap]}</span>
}
