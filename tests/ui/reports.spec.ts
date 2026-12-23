import { test, expect, Page } from '@playwright/test'

/**
 * The Reports view over an invented portfolio and made-up figures. Every /api/ request is mocked
 * or aborted, so no run reaches the network or starts a collector.
 */
const VIEWPORTS = [
  { name: '360 (phone)', width: 360, height: 780 },
  { name: '390 (phone)', width: 390, height: 844 },
  { name: '640 (breakpoint)', width: 640, height: 900 },
  { name: '960 (breakpoint)', width: 960, height: 900 },
  { name: '1440 (desktop)', width: 1440, height: 900 },
]

const lot = (id: string, ticker: string, name: string, extra: object = {}) => ({
  id, ticker, name, type: 'stock', quantity: 10, buyPrice: 100, buyDate: '2020-01-02', currency: 'EUR', ...extra,
})
const POSITIONS = [
  lot('a1', 'AAA.XX', 'Alpha Invented'),
  lot('a2', 'AAA.XX', 'Alpha Invented', { quantity: 5, sellPrice: 120, sellDate: '2021-01-04' }),
  lot('b1', 'BBB.XX', 'Beta Invented Bank'),
  lot('c1', 'CCC.XX', 'Gamma Invented'),
  lot('e1', 'ETF.XX', 'Invented Index Fund', { type: 'etf' }),
]

const period = (over: object = {}) => ({
  currency: 'EUR', revenue: 100e6, ebit: 10e6, depreciation: 1e6, earnings: 2e6, shares: 1e6,
  operatingCashFlow: 5e6, investmentSpending: -1e6, netCashFlow: 1e6, ...over,
})
const company = (annual: object, over: object = {}) => ({
  checkedAt: '2026-12-20T05:00:00.000Z', error: null, annual, quarterly: {}, ...over,
})
const answer = (over: object = {}) => ({
  version: 1,
  checkedAt: '2026-12-21T05:00:00.000Z',
  running: false,
  news: {},
  newsSources: {},
  companies: {
    'AAA.XX': company({ '2025-12-31': period(), '2024-12-31': period({ revenue: 900e6 }) }),
    'BBB.XX': company({ '2025-12-31': period({ ebit: null, depreciation: null }) }),
    'CCC.XX': company({}, { checkedAt: null, error: { code: 'no-data', at: '2026-12-21T05:00:00.000Z' } }),
  },
  ...over,
})

interface Mock {
  positions?: object[]
  /** What GET /api/reports answers, called once per request; null answers 500. */
  reports?: (asked: number) => object | null
  /** Holds the FX history back until it resolves. */
  fxGate?: Promise<void>
}

async function mock(page: Page, { positions = POSITIONS, reports = () => answer(), fxGate }: Mock = {}) {
  const seen = { gets: 0, refreshes: 0 }
  const server: Record<string, string> = {
    stock_tracker_portfolios: JSON.stringify([{ id: 'p1', name: 'Invented' }]),
    stock_tracker_positions_p1: JSON.stringify(positions),
  }
  await page.route(/^https?:\/\/[^/]+\/api\//, (route) => route.abort())
  await page.route('**/api/persist/**', (route) => {
    const key = decodeURIComponent(new URL(route.request().url()).pathname.split('/').pop()!)
    if (route.request().method() === 'POST') return route.fulfill({ json: { ok: true } })
    return route.fulfill({ json: { value: server[key] ?? null } })
  })
  await page.route('**/api/yahoo/**', async (route) => {
    const fx = route.request().url().includes('CZK')
    if (fx && fxGate && route.request().url().includes('period1')) await fxGate
    const now = Math.floor(Date.now() / 1000)
    const price = fx ? 25 : 40
    return route.fulfill({
      json: { chart: { result: [{
        meta: { currency: fx ? 'CZK' : 'EUR', regularMarketPrice: price, previousClose: price, regularMarketTime: now, gmtoffset: 0 },
        timestamp: [Date.parse('2025-12-31') / 1000, now],
        indicators: { quote: [{ close: [price, price] }] },
      }] } },
    })
  })
  await page.route('**/api/reports', (route) => {
    const body = reports(seen.gets++)
    return body ? route.fulfill({ json: body }) : route.fulfill({ status: 500, json: { error: 'down' } })
  })
  await page.route('**/api/reports/refresh', (route) => {
    seen.refreshes++
    return route.fulfill({ status: 202, json: { running: true } })
  })
  return seen
}

async function openReports(page: Page) {
  await page.goto('/')
  await page.getByRole('button', { name: 'Reports', exact: true }).click()
}

const row = (page: Page, name: string) => page.locator('.reports-view tbody tr', { hasText: name })
const cells = (page: Page, name: string) => row(page, name).locator('td')
const [YEAR, REVENUE, EBIT, , EARNINGS, EPS, PE, OPERATING] = [1, 2, 3, 4, 5, 6, 7, 8]

for (const vp of VIEWPORTS) {
  test.describe(`at ${vp.name}`, () => {
    test.use({ viewport: { width: vp.width, height: vp.height } })

    test('neither the page nor a cell overflows', async ({ page }) => {
      await mock(page)
      await openReports(page)
      await expect(cells(page, 'Alpha Invented').nth(PE)).toHaveText('20.0')
      const found = await page.evaluate(() => ({
        sideways: document.documentElement.scrollWidth - document.documentElement.clientWidth,
        clipped: [...document.querySelectorAll('td, th, .pie-group-btn, .portfolio-tab')]
          .filter((el) => el.scrollWidth > el.clientWidth + 1)
          .map((el) => `${el.tagName}: ${el.textContent?.slice(0, 40)}`),
        mismatched: [...document.querySelectorAll('.tax-table thead th')].filter((th, i) => {
          const td = document.querySelector('.tax-table tbody tr')!.children[i]
          return getComputedStyle(th).textAlign !== getComputedStyle(td).textAlign
        }).map((th) => th.textContent),
      }))
      expect(found.sideways, 'page is wider than the viewport').toBeLessThanOrEqual(0)
      expect(found.clipped).toEqual([])
      expect(found.mismatched).toEqual([])
    })
  })
}

test('the switch is remembered after a reload', async ({ page }) => {
  const seen = await mock(page)
  await page.goto('/')
  await expect(page.getByText('AAA.XX').first()).toBeVisible()
  expect(seen.gets, 'reports asked while Positions is shown').toBe(0)

  await page.getByRole('button', { name: 'Reports', exact: true }).click()
  await expect(row(page, 'Alpha Invented')).toBeVisible()
  expect(await page.evaluate(() => localStorage.getItem('stock_tracker_view'))).toBe('reports')

  await page.reload()
  await expect(row(page, 'Alpha Invented')).toBeVisible()
  await expect(page.getByRole('button', { name: '+ Add Position' })).toBeVisible()
})

test('gaps are words, never zero', async ({ page }) => {
  await mock(page)
  await openReports(page)
  await expect(cells(page, 'Beta Invented Bank').nth(EBIT)).toHaveText('no data')
  await expect(cells(page, 'Beta Invented Bank').nth(REVENUE)).toHaveText('100.00M')
  await expect(cells(page, 'Alpha Invented').nth(YEAR)).toHaveText('Dec 2025 · EUR')
  await expect(cells(page, 'Alpha Invented').nth(EPS)).toHaveText('2.00')
})

test('a lender explains its cash flow to keyboard and touch', async ({ page }) => {
  await mock(page)
  await openReports(page)
  const note = page.getByText('For banks and lenders, cash flow mostly shows deposits and loans moving.')
  await expect(note).toBeHidden()
  await cells(page, 'Beta Invented Bank').nth(OPERATING).locator('summary').focus()
  await page.keyboard.press('Enter')
  await expect(note).toBeVisible()
  await expect(row(page, 'Alpha Invented').locator('summary')).toHaveCount(0)
})

test('a figure hidden by a likely split says why', async ({ page }) => {
  const split = { '2026-03-31': period({ shares: 2e6 }) }
  await mock(page, {
    reports: () => answer({ companies: { 'AAA.XX': company({ '2025-12-31': period() }, { quarterly: split }) } }),
  })
  await openReports(page)
  const eps = cells(page, 'Alpha Invented').nth(EPS)
  await expect(eps.locator('summary')).toHaveText('split?')
  await eps.locator('summary').click()
  await expect(eps.getByText('share count changed, possible split')).toBeVisible()
})

test('my slice uses the shares held today and says so', async ({ page }) => {
  await mock(page)
  await openReports(page)
  await expect(cells(page, 'Alpha Invented').nth(EARNINGS)).toHaveText('2.00M')
  await page.getByRole('button', { name: 'My slice' }).click()
  // 10 shares open; the 5 sold ones do not count.
  await expect(cells(page, 'Alpha Invented').nth(EARNINGS)).toHaveText('20.00')
  await expect(page.getByText('My slice: latest full year at the shares you own today')).toBeVisible()
  await page.getByRole('button', { name: 'Per share' }).click()
  await expect(cells(page, 'Alpha Invented').nth(EARNINGS)).toHaveText('2.00')
})

test('CZK waits for the rate instead of saying there is none', async ({ page }) => {
  let release = () => {}
  await mock(page, { fxGate: new Promise<void>((r) => { release = r }) })
  await openReports(page)
  await page.getByRole('button', { name: 'CZK', exact: true }).last().click()
  await expect(cells(page, 'Alpha Invented').nth(EARNINGS)).toHaveText('…')
  release()
  await expect(cells(page, 'Alpha Invented').nth(EARNINGS)).toHaveText('50.00M')
})

test('a stock without figures is named in one line, and the ETF nowhere', async ({ page }) => {
  await mock(page)
  await openReports(page)
  await expect(page.getByText('No company figures: CCC.XX')).toBeVisible()
  await expect(page.locator('.reports-view tbody tr')).toHaveCount(2)
  await expect(page.locator('.reports-view')).not.toContainText('ETF.XX')
  await expect(page.locator('.reports-view')).not.toContainText('Invented Index Fund')
})

test('a failed check keeps the old figures with their date', async ({ page }) => {
  const error = { code: 'timeout', at: '2026-12-22T05:00:00.000Z' }
  await mock(page, {
    reports: () => answer({ companies: {
      'AAA.XX': company({ '2025-12-31': period() }, { error }),
      'BBB.XX': company({}, { checkedAt: null, error }),
    } }),
  })
  await openReports(page)
  await expect(cells(page, 'Alpha Invented').nth(0)).toContainText('last checked 20 Dec 2026')
  await expect(page.getByText('Could not be checked yet: BBB.XX')).toBeVisible()
  await expect(page.getByText('Not collected yet: CCC.XX')).toBeVisible()
})

test('before anything is collected it says whether it is collecting', async ({ page }) => {
  let running = true
  const seen = await mock(page, { reports: () => answer({ checkedAt: null, companies: {}, running }) })
  await openReports(page)
  await expect(page.getByText('Collecting figures for the first time…')).toBeVisible()
  running = false
  await expect(page.getByText('No figures collected yet.')).toBeVisible()
  const asked = seen.gets
  await page.waitForTimeout(4_000)
  expect(seen.gets, 'still polling after the run ended').toBe(asked)
})

test('polling stops when the view closes', async ({ page }) => {
  const seen = await mock(page, { reports: () => answer({ running: true }) })
  await openReports(page)
  await expect.poll(() => seen.gets, { timeout: 10_000 }).toBeGreaterThan(1)
  await page.getByRole('button', { name: 'Positions', exact: true }).click()
  const asked = seen.gets
  await page.waitForTimeout(4_000)
  expect(seen.gets).toBe(asked)
})

test('a failed request keeps the last answer on screen', async ({ page }) => {
  await mock(page, { reports: (asked) => (asked === 0 ? answer({ running: true }) : null) })
  await openReports(page)
  await expect(page.getByText('Could not reach the server for company figures.')).toBeVisible({ timeout: 10_000 })
  await expect(row(page, 'Alpha Invented')).toBeVisible()
})

test('an unreachable server leaves Positions working', async ({ page }) => {
  await mock(page, { reports: () => null })
  await openReports(page)
  await expect(page.getByText('Could not reach the server for company figures.')).toBeVisible()
  await page.getByRole('button', { name: 'Positions', exact: true }).click()
  await expect(page.locator('tbody tr', { hasText: 'AAA.XX' })).toBeVisible()
})

test('a portfolio without stocks says so', async ({ page }) => {
  await mock(page, { positions: [POSITIONS[4]] })
  await openReports(page)
  await expect(page.getByText('No stocks in this portfolio.')).toBeVisible()
})

test('refresh asks the server and picks up the new figures', async ({ page }) => {
  let running = false
  let figures = answer()
  const seen = await mock(page, { reports: () => ({ ...figures, running }) })
  await openReports(page)
  await expect(page.getByText('checked 21 Dec 2026')).toBeVisible()
  running = true
  await page.getByRole('button', { name: 'Refresh', exact: true }).last().click()
  await expect(page.getByRole('button', { name: 'Refresh', exact: true }).last()).toBeDisabled()
  expect(seen.refreshes).toBe(1)

  figures = answer({
    checkedAt: '2026-12-22T05:00:00.000Z',
    companies: { 'AAA.XX': company({ '2025-12-31': period({ revenue: 123e6 }) }) },
  })
  running = false
  await expect(cells(page, 'Alpha Invented').nth(REVENUE)).toHaveText('123.00M', { timeout: 10_000 })
  await expect(page.getByText('checked 22 Dec 2026')).toBeVisible()
})
