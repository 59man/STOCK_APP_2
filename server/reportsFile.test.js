import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { emptyReports, loadReports, mergeCompany, mergeNews, saveReports } from './reportsFile.js'

const T1 = '2026-01-01T00:00:00.000Z'
const T2 = '2026-01-02T00:00:00.000Z'
const p = (values) => ({
  currency: 'EUR', revenue: null, ebit: null, depreciation: null, earnings: null, shares: null,
  operatingCashFlow: null, investmentSpending: null, netCashFlow: null, ...values,
})
const item = (n) => ({
  url: `https://example.test/${n}`,
  title: `Item ${n}`,
  date: new Date(Date.UTC(2025, 0, 1 + n)).toISOString().slice(0, 10),
})

let dir, file, r
const logErr = vi.fn()

beforeEach(() => {
  dir = mkdtempSync(join(tmpdir(), 'reports-'))
  file = join(dir, 'reports.json')
  r = emptyReports()
  logErr.mockClear()
})
afterEach(() => rmSync(dir, { recursive: true, force: true }))

const withTicker = (ticker) => {
  const reports = emptyReports()
  mergeCompany(reports, ticker, { annual: {}, quarterly: {}, error: null }, T1)
  return reports
}

describe('mergeCompany', () => {
  it('keeps old quarters and never erases with empty values', () => {
    mergeCompany(r, 'AAA.XX', { annual: {}, quarterly: { '2025-03-31': p({ revenue: 10, ebit: 3 }) }, error: null }, T1)
    mergeCompany(r, 'AAA.XX', { annual: {}, quarterly: { '2025-03-31': p({ revenue: 11, ebit: null }), '2025-06-30': p({ revenue: 12 }) }, error: null }, T2)
    expect(r.companies['AAA.XX'].quarterly['2025-03-31']).toMatchObject({ revenue: 11, ebit: 3 })
    expect(Object.keys(r.companies['AAA.XX'].quarterly)).toEqual(['2025-03-31', '2025-06-30'])
    expect(r.companies['AAA.XX']).toMatchObject({ checkedAt: T2, error: null })
  })

  it('replaces the whole period when its currency changed', () => {
    mergeCompany(r, 'AAA.XX', { annual: { '2025-12-31': p({ revenue: 10, ebit: 3 }) }, quarterly: {}, error: null }, T1)
    mergeCompany(r, 'AAA.XX', { annual: { '2025-12-31': p({ currency: 'CZK', revenue: 250 }) }, quarterly: {}, error: null }, T2)
    expect(r.companies['AAA.XX'].annual['2025-12-31']).toEqual(p({ currency: 'CZK', revenue: 250 }))
  })

  it('a failed check keeps the figures and their date', () => {
    mergeCompany(r, 'AAA.XX', { annual: { '2025-12-31': p({ revenue: 10 }) }, quarterly: {}, error: null }, T1)
    mergeCompany(r, 'AAA.XX', { annual: {}, quarterly: {}, error: 'unreachable' }, T2)
    expect(r.companies['AAA.XX']).toEqual({
      checkedAt: T1,
      error: { code: 'unreachable', at: T2 },
      annual: { '2025-12-31': p({ revenue: 10 }) },
      quarterly: {},
    })
  })
})

describe('mergeNews', () => {
  it('merges news by link, newest first, at most 100', () => {
    const old = Array.from({ length: 90 }, (_, n) => item(n))
    const fresh = Array.from({ length: 20 }, (_, n) => ({ ...item(n + 85), title: `New ${n + 85}` }))
    mergeNews(r, 'AAA.XX', { items: old, error: null }, T1)
    mergeNews(r, 'AAA.XX', { items: fresh, error: null }, T2)
    const { items, checkedAt } = r.news['AAA.XX']
    expect(checkedAt).toBe(T2)
    expect(items).toHaveLength(100)
    expect(new Set(items.map((i) => i.url)).size).toBe(100)
    expect(items.map((i) => i.date)).toEqual(items.map((i) => i.date).sort().reverse())
    expect(items[0]).toEqual(fresh[19])
    expect(items.find((i) => i.url === item(85).url).title).toBe('New 85')
    expect(items.at(-1)).toEqual(item(5))
  })

  it('a failed check keeps the items and their date', () => {
    mergeNews(r, 'AAA.XX', { items: [item(1)], error: null }, T1)
    mergeNews(r, 'AAA.XX', { items: [], error: 'refused' }, T2)
    expect(r.news['AAA.XX']).toEqual({ checkedAt: T1, error: { code: 'refused', at: T2 }, items: [item(1)] })
  })
})

describe('loadReports and saveReports', () => {
  it('logs a damaged file without quoting it', () => {
    writeFileSync(file, '{"companies": AAA.XX')

    loadReports(file, logErr)

    expect(logErr.mock.calls.join()).toContain('SyntaxError')
    expect(logErr.mock.calls.join()).not.toContain('AAA')
  })

  it('a save keeps the previous version as .bak', () => {
    saveReports(file, withTicker('AAA.XX'))
    saveReports(file, withTicker('BBB.XX'))
    expect(loadReports(file, logErr)).toEqual(withTicker('BBB.XX'))
    expect(JSON.parse(readFileSync(`${file}.bak`, 'utf8'))).toEqual(withTicker('AAA.XX'))
    expect(readdirSync(dir).sort()).toEqual(['reports.json', 'reports.json.bak'])
  })

  it('a damaged file is kept and .bak is used', () => {
    writeFileSync(file, '{broken')
    writeFileSync(`${file}.bak`, JSON.stringify(withTicker('AAA.XX')))
    expect(loadReports(file, logErr)).toEqual(withTicker('AAA.XX'))
    const kept = readdirSync(dir).filter((f) => f.startsWith('reports.json.corrupt-'))
    expect(kept).toHaveLength(1)
    expect(readFileSync(join(dir, kept[0]), 'utf8')).toBe('{broken')
    expect(readdirSync(dir)).not.toContain('reports.json')
    expect(logErr).toHaveBeenCalled()
  })

  it('starts empty when neither file can be read', () => {
    expect(loadReports(file, logErr)).toEqual(emptyReports())
    expect(logErr).not.toHaveBeenCalled()
    writeFileSync(file, 'null')
    writeFileSync(`${file}.bak`, '{broken')
    expect(loadReports(file, logErr)).toEqual(emptyReports())
  })

  it('a save that fails leaves the previous file readable', () => {
    saveReports(file, withTicker('AAA.XX'))
    expect(() => saveReports(join(dir, 'missing', 'reports.json'), emptyReports())).toThrow()
    mkdirSync(`${file}.tmp`)
    expect(() => saveReports(file, emptyReports())).toThrow()
    expect(loadReports(file, logErr)).toEqual(withTicker('AAA.XX'))
  })
})
