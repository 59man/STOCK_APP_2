import { useState } from 'react'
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

/** A short mark that opens its explanation below it on click, tap or Enter. */
export function ReportNote({ mark, note }: { mark: string; note: string }) {
  const [open, setOpen] = useState(false)
  return (
    <>
      <button type="button" className="report-note" title={note} aria-expanded={open} onClick={() => setOpen(!open)}>
        {mark}
      </button>
      {open && <span className="report-note-text">{note}</span>}
    </>
  )
}

/** The rate or the price is still on its way, so saying it is missing would be premature. */
export const isPending = (cell: Cell, ratesPending?: boolean, pricePending?: boolean) =>
  (cell.gap === 'no-rate' && !!ratesPending) || (cell.gap === 'no-price' && !!pricePending)

interface Props {
  cell: Cell
  figure: FigureId
  /** The period's own currency, which the raw value of a doubtful figure is in. */
  currency?: string | null
  /** The rate or quote is still on its way, so "no rate" or "no price" would be premature. */
  ratesPending?: boolean
  pricePending?: boolean
}

export function ReportCell({ cell, figure, currency, ratesPending, pricePending }: Props) {
  if (cell.value != null) {
    const text = figure === 'pe' ? cell.value.toFixed(1) : formatAmount(cell.value)
    return cell.value < 0 ? <span className="loss">{text}</span> : <>{text}</>
  }
  const gap = cell.gap ?? 'no-data'
  if (isPending(cell, ratesPending, pricePending)) return <span className="muted">…</span>
  if (gap === 'split') return <ReportNote mark={GAP_TEXT[gap]} note="share count changed, possible split" />
  if (gap === 'doubtful') {
    const raw = cell.raw == null
      ? ''
      : ` (source value, whole company: ${[formatAmount(cell.raw), currency].filter(Boolean).join(' ')})`
    return <ReportNote mark={GAP_TEXT[gap]} note={`source value looks wrong${raw}`} />
  }
  return <span className={gap === 'loss' ? 'loss' : 'muted'}>{GAP_TEXT[gap]}</span>
}
