import { describe, expect, it } from 'vitest'
import cases from '../../test-fixtures/company-reports/cases.json'
import {
  buildCompanyFigures, formatAmount, periodSlots, sharesHeldOn, valueOnOrBefore,
  type History, type LotDates, type PeriodKind, type PeriodRow, type ReportInput,
} from './companyReports'

type Expected = { value?: number | string | boolean; gap?: string; raw?: number }

// annual.<end>.<figure>, quarterly.<end>.<figure>, latestYear.<figure|end>, peNow, peNow.basis, lender
function lookUp(figures: any, path: string): any {
  return path.split('.').reduce((at, key) => {
    const next = Array.isArray(at) ? at.find((row: PeriodRow) => row.end === key) : at?.cells?.[key] ?? at?.[key]
    expect(next, `nothing at ${path}`).toBeDefined()
    return next
  }, figures)
}

describe('company reports (shared cases)', () => {
  it.each(cases.sharesHeld)('shares held on $date', ({ lots, date, expected }) => {
    expect(sharesHeldOn(lots as LotDates[], date)).toBe(expected)
  })

  it.each(cases.onOrBefore)('value on or before $date', ({ history, date, expected }) => {
    expect(valueOnOrBefore(history as History, date)).toBe(expected)
  })

  it.each(cases.slots)('$kind chart places', ({ kind, ends, labels }) => {
    const rows = ends.map((end) => ({ end, currency: 'EUR', cells: { revenue: { value: 1, gap: null, raw: null } } }))
    const slots = periodSlots(rows as unknown as PeriodRow[], 'revenue', kind as PeriodKind)
    expect(slots).toEqual(labels.map((label) => ({ label, value: label ? 1 : null })))
  })

  it.each(cases.amounts)('amount $value', ({ value, expected }) => {
    expect(formatAmount(value)).toBe(expected)
  })

  it.each(cases.build)('$name', ({ input, expect: wanted }) => {
    const figures = buildCompanyFigures(input as unknown as ReportInput)
    for (const [path, want] of Object.entries(wanted as unknown as Record<string, Expected>)) {
      const got = lookUp(figures, path)
      if (got === null || typeof got !== 'object') {
        expect(got, path).toBe(want.value)
      } else if (want.gap) {
        expect({ value: got.value, gap: got.gap, raw: got.raw }, path)
          .toEqual({ value: null, gap: want.gap, raw: want.raw ?? null })
      } else {
        expect(got.gap, path).toBeNull()
        expect(got.value, path).toBeCloseTo(want.value as number, 9)
      }
    }
  })
})
