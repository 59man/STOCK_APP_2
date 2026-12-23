import { test, expect, Locator, Page } from '@playwright/test'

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
  /** What PUT /api/reports/news-source answers with status 400. */
  refusal?: string
  /** What GET /api/reports answers, called once per request; null answers 500. */
  reports?: (asked: number) => object | null | Promise<object>
  /** Holds the FX history back until it resolves. */
  fxGate?: Promise<void>
  /** The live quote of a ticker: its currency, 'fails', or 'never' answers. */
  quote?: (ticker: string) => string
  /** The same for the price histories of the charts and the figures, when they differ from the quote. */
  history?: string
}

async function mock(page: Page, { positions = POSITIONS, reports = () => answer(), refusal, fxGate, quote = () => 'EUR', history }: Mock = {}) {
  const seen = { gets: 0, refreshes: 0, saved: [] as unknown[] }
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
    const ticker = new URL(route.request().url()).pathname.split('/').pop()!
    const isHistory = /range=(1y|5y)\b|interval=1wk/.test(route.request().url())
    const currency = fx ? 'CZK' : (isHistory && history) || quote(ticker)
    if (currency === 'never') return
    if (currency === 'fails') return route.fulfill({ status: 500, json: {} })
    return route.fulfill({
      json: { chart: { result: [{
        meta: { currency, regularMarketPrice: price, previousClose: price, regularMarketTime: now, gmtoffset: 0 },
        // Rates reach a year further back than prices do.
        timestamp: [...(fx ? [Date.parse('2024-12-31') / 1000] : []), Date.parse('2025-12-31') / 1000, now],
        indicators: { quote: [{ close: fx ? [price, price, price] : [price, price] }] },
      }] } },
    })
  })
  await page.route('**/api/reports', async (route) => {
    const body = await reports(seen.gets++)
    return body ? route.fulfill({ json: body }) : route.fulfill({ status: 500, json: { error: 'down' } })
  })
  await page.route('**/api/reports/news-source', (route) => {
    seen.saved.push(route.request().postDataJSON())
    return refusal ? route.fulfill({ status: 400, json: { error: refusal } }) : route.fulfill({ json: { ok: true } })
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

const openCompany = (page: Page, name: string) => page.getByRole('button', { name, exact: true }).click()
const bars = (page: Page) => page.locator('.report-chart .recharts-bar-rectangle path')
const boxes = (page: Page) => bars(page).evaluateAll((all) => all.map((el) => el.getBoundingClientRect().toJSON() as DOMRect))
const detailRows = (page: Page) => page.locator('.report-detail tbody tr')

for (const vp of VIEWPORTS) {
  test.describe(`at ${vp.name}`, () => {
    test.use({ viewport: { width: vp.width, height: vp.height } })

    test('neither the page nor a cell overflows', async ({ page }) => {
      await mock(page)
      await openReports(page)
      await expect(cells(page, 'Alpha Invented').nth(PE)).toHaveText('20.0 latest year')
      const measure = () => page.evaluate(() => ({
        sideways: document.documentElement.scrollWidth - document.documentElement.clientWidth,
        clipped: [...document.querySelectorAll('td, th, .pie-group-btn, .portfolio-tab')]
          .filter((el) => el.scrollWidth > el.clientWidth + 1)
          .map((el) => `${el.tagName}: ${el.textContent?.slice(0, 40)}`),
        mismatched: [...document.querySelectorAll('.tax-table thead th')].filter((th, i) => {
          const td = document.querySelector('.tax-table tbody tr')!.children[i]
          return getComputedStyle(th).textAlign !== getComputedStyle(td).textAlign
        }).map((th) => th.textContent),
      }))
      const fits = async () => {
        const found = await measure()
        expect(found.sideways, 'page is wider than the viewport').toBeLessThanOrEqual(0)
        expect(found.clipped).toEqual([])
        expect(found.mismatched).toEqual([])
      }
      await fits()
      await openCompany(page, 'Alpha Invented')
      // The older year is doubtful, so it keeps an empty place.
      await expect(bars(page)).toHaveCount(1)
      await expect(page.locator('.report-detail .chart-container .recharts-area')).toBeVisible()
      await fits()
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
  await cells(page, 'Beta Invented Bank').nth(OPERATING).getByRole('button').focus()
  await page.keyboard.press('Enter')
  await expect(note).toBeVisible()
  await expect(cells(page, 'Alpha Invented').nth(OPERATING).getByRole('button')).toHaveCount(0)
})

test('a figure hidden by a likely split says why', async ({ page }) => {
  const split = { '2026-03-31': period({ shares: 2e6 }) }
  await mock(page, {
    reports: () => answer({ companies: { 'AAA.XX': company({ '2025-12-31': period() }, { quarterly: split }) } }),
  })
  await openReports(page)
  const eps = cells(page, 'Alpha Invented').nth(EPS)
  await expect(eps.getByRole('button')).toHaveText('split?')
  await eps.getByRole('button').click()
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
  await expect(cells(page, 'Alpha Invented').nth(YEAR)).toHaveText('Dec 2025 · CZK')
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
  await mock(page, { reports: (asked) => (asked < 2 ? answer({ running: true }) : null) })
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

test('a sold holding gets its P/E from the live quote, not the sale price', async ({ page }) => {
  const sold = lot('s1', 'AAA.XX', 'Alpha Invented', { sellPrice: 60, sellDate: '2021-01-04' })
  await mock(page, { positions: [sold], quote: () => 'USD' })
  await openReports(page)
  // 40 live over an EPS of 2; the sale at 60 would give 30.0. Both rates are 25 CZK.
  await expect(cells(page, 'Alpha Invented').nth(PE)).toHaveText('20.0 latest year')
})

test('a holding whose quote fails has no P/E, not one made from the buy price', async ({ page }) => {
  await mock(page, { quote: (ticker) => (ticker === 'BBB.XX' ? 'fails' : 'EUR') })
  await openReports(page)
  await expect(cells(page, 'Alpha Invented').nth(PE)).toHaveText('20.0 latest year')
  await expect(cells(page, 'Beta Invented Bank').nth(PE)).toHaveText('no price')
})

test('P/E waits for a quote that is still loading', async ({ page }) => {
  await mock(page, { quote: () => 'never' })
  await openReports(page)
  await expect(cells(page, 'Alpha Invented').nth(PE)).toHaveText('…')
})

test('a P/E over four quarters is unmarked, and a footnote says what P/E uses', async ({ page }) => {
  const quarterly = Object.fromEntries(['2025-12-31', '2026-03-31', '2026-06-30', '2026-09-30']
    .map((end) => [end, period({ earnings: 0.5e6 })]))
  await mock(page, {
    reports: () => answer({ companies: { 'AAA.XX': company({ '2025-12-31': period() }, { quarterly }) } }),
  })
  await openReports(page)
  await expect(cells(page, 'Alpha Invented').nth(PE)).toHaveText('20.0')
  await expect(page.getByText('P/E uses the live price and the last four quarters, or the latest year where marked. EBITDA, EPS, P/E and free cash flow are calculated.')).toBeVisible()
})

test('Refresh is bordered on all sides', async ({ page }) => {
  await mock(page)
  await openReports(page)
  await expect(page.locator('.reports-refresh')).toHaveCSS('border-right-width', '1px')
})

test('a slow first answer does not undo a refresh', async ({ page }) => {
  let release = () => {}
  const gate = new Promise<void>((r) => { release = r })
  const seen = await mock(page, {
    reports: () => (seen.refreshes === 0
      ? gate.then(() => answer())
      : answer({ running: true, companies: { 'AAA.XX': company({ '2025-12-31': period({ revenue: 123e6 }) }) } })),
  })
  await openReports(page)
  await page.locator('.reports-refresh').click()
  await expect(cells(page, 'Alpha Invented').nth(REVENUE)).toHaveText('123.00M')

  const late = page.waitForEvent('requestfinished', (r) => r.url().endsWith('/api/reports'))
  release()
  await late
  await page.waitForTimeout(500)
  await expect(cells(page, 'Alpha Invented').nth(REVENUE)).toHaveText('123.00M')
  await expect(page.locator('.reports-refresh')).toBeDisabled()
})

/** Right edge of the cell's first text, which is the figure or gap word itself. */
const figureRight = (page: Page, name: string, column: number) =>
  cells(page, name).nth(column).evaluate((td) => {
    const range = document.createRange()
    range.selectNodeContents(document.createTreeWalker(td, NodeFilter.SHOW_TEXT).nextNode()!)
    return range.getBoundingClientRect().right
  })

for (const width of [360, 1440]) {
  test(`an open note leaves the figure in its column at ${width}`, async ({ page }) => {
    await page.setViewportSize({ width, height: 800 })
    await mock(page)
    await openReports(page)
    await expect(cells(page, 'Beta Invented Bank').nth(PE)).toHaveText('20.0 latest year')
    const mark = cells(page, 'Beta Invented Bank').nth(OPERATING).getByRole('button')
    await mark.scrollIntoViewIfNeeded()
    const before = await figureRight(page, 'Beta Invented Bank', OPERATING)
    await mark.click()
    await expect(mark).toHaveAttribute('aria-expanded', 'true')
    expect(await figureRight(page, 'Beta Invented Bank', OPERATING)).toBeCloseTo(before, 0)
    const note = await page.getByText('For banks and lenders').boundingBox()
    expect(note!.y, 'note is below its mark').toBeGreaterThanOrEqual((await mark.boundingBox())!.y + 10)
  })
}

test('on a phone the company names stay while the figures scroll', async ({ page }) => {
  await page.setViewportSize({ width: 360, height: 780 })
  const long = 'Alpha Invented Holding Company of the Northern Provinces'
  await mock(page, { positions: [lot('a1', 'AAA.XX', long)] })
  await openReports(page)
  await expect(cells(page, long).nth(PE)).toHaveText('20.0 latest year')
  const edges = () => page.locator('.reports-view .tax-table-wrap').evaluate((wrap) => {
    const box = (i: number) => wrap.querySelector('tbody tr')!.children[i].getBoundingClientRect()
    return { left: wrap.getBoundingClientRect().left, right: wrap.getBoundingClientRect().right, name: box(0), revenue: box(2) }
  })
  const start = await edges()
  expect(start.revenue.left).toBeGreaterThanOrEqual(start.name.right - 1)
  expect(start.revenue.right, 'a figure column fits beside the names').toBeLessThanOrEqual(start.right + 1)

  await page.locator('.reports-view .tax-table-wrap').evaluate((wrap) => { wrap.scrollLeft = wrap.scrollWidth })
  const end = await edges()
  expect(end.name.left).toBeCloseTo(end.left, 0)
  // Solid, on hover too, so the figures passing underneath do not show through.
  await row(page, long).hover()
  const background = await cells(page, long).nth(0).evaluate((td) => getComputedStyle(td).backgroundColor)
  expect(background).toMatch(/^rgb\(/)
})

/** Three quarters with the one in between missing, the newest at a loss. */
const QUARTERS = {
  '2025-03-31': period({ revenue: 40e6 }),
  '2025-06-30': period({ revenue: 20e6 }),
  '2025-12-31': period({ revenue: 30e6, earnings: -1e6 }),
}
const withQuarters = (annual: object, quarterly: object) => () =>
  answer({ companies: { 'AAA.XX': company(annual, { quarterly }) } })

test('year and quarter, figure choice, and an empty place for a missing quarter', async ({ page }) => {
  await mock(page, { reports: withQuarters({ '2025-12-31': period(), '2024-12-31': period({ revenue: 50e6 }) }, QUARTERS) })
  await openReports(page)
  await openCompany(page, 'Alpha Invented')
  await expect(page.getByRole('button', { name: '← All companies' })).toBeFocused()
  await expect(page.getByRole('heading', { name: 'Revenue, whole company, EUR' })).toBeVisible()
  await expect(bars(page)).toHaveCount(2)
  await expect(detailRows(page)).toHaveCount(2)
  const [older, newer] = await boxes(page)
  expect(older.height).toBeCloseTo(newer.height / 2, 0)
  expect(newer.width).toBeLessThanOrEqual(24)

  await page.getByRole('button', { name: 'Quarter', exact: true }).click()
  await expect(bars(page)).toHaveCount(3)
  await expect(detailRows(page)).toHaveCount(3)
  await expect(detailRows(page).first().locator('td').first()).toHaveText('Dec 2025 · EUR')
  const [q1, q2, q4] = await boxes(page)
  expect(q4.x - q2.x, 'the missing quarter keeps its place').toBeCloseTo(2 * (q2.x - q1.x), 0)

  await page.getByLabel('Figure').selectOption('earnings')
  await page.getByRole('button', { name: 'Per share' }).click()
  await expect(page.getByRole('heading', { name: 'Earnings, per share, EUR' })).toBeVisible()
  const [gain, , lost] = await boxes(page)
  expect(lost.y, 'a loss hangs below zero').toBeCloseTo(gain.y + gain.height, 0)
  await expect(page.locator('.report-chart .recharts-reference-line')).toHaveCount(1)
  await bars(page).last().hover()
  await expect(page.locator('.report-chart .pie-tooltip > div')).toHaveText(['-1.00', 'Dec 2025'])

  await page.getByLabel('Figure').selectOption('pe')
  await expect(page.getByRole('heading', { name: 'P/E', exact: true })).toBeVisible()

  await page.getByRole('button', { name: 'My slice' }).click()
  await expect(page.getByText('My slice: the shares you held at the end of each period')).toBeVisible()
  await page.getByRole('button', { name: '← All companies' }).click()
  await expect(page.getByRole('button', { name: 'Alpha Invented', exact: true })).toBeFocused()
})

test('quarters holding only a share count are left out', async ({ page }) => {
  const counts = Object.fromEntries(['2025-09-30', '2025-12-31'].map((end) => [end, period({
    currency: null, revenue: null, ebit: null, depreciation: null, earnings: null,
    operatingCashFlow: null, investmentSpending: null, netCashFlow: null,
  })]))
  await mock(page, { reports: withQuarters({ '2025-12-31': period() }, counts) })
  await openReports(page)
  await openCompany(page, 'Alpha Invented')
  await page.getByRole('button', { name: 'Quarter', exact: true }).click()
  await expect(page.getByText('No quarterly figures.')).toBeVisible()
  await expect(page.locator('.report-chart, .report-detail table')).toHaveCount(0)
})

test('one axis never holds two currencies', async ({ page }) => {
  await mock(page, {
    reports: withQuarters({ '2025-12-31': period(), '2024-12-31': period({ currency: 'USD', revenue: 80e6 }) }, {}),
  })
  await openReports(page)
  await openCompany(page, 'Alpha Invented')
  const note = page.getByText('Periods in another currency are only in the table. Choose CZK to compare them.')
  await expect(bars(page)).toHaveCount(1)
  await expect(note).toBeVisible()
  await expect(detailRows(page).nth(1).locator('td').nth(1)).toHaveText('80.00M')
  await page.getByRole('button', { name: 'CZK', exact: true }).last().click()
  await expect(bars(page)).toHaveCount(2)
  await expect(note).toBeHidden()
})

test('a doubtful year is hidden and its raw value is in the title', async ({ page }) => {
  await mock(page, {
    reports: withQuarters({ '2025-12-31': period({ revenue: 900e6 }), '2024-12-31': period() }, {}),
  })
  await openReports(page)
  await openCompany(page, 'Alpha Invented')
  await expect(bars(page)).toHaveCount(1)
  const mark = detailRows(page).nth(1).locator('td').nth(1).getByRole('button')
  const text = 'source value looks wrong (source value, whole company: 100.00M EUR)'
  await expect(mark).toHaveText('doubtful')
  await expect(mark).toHaveAttribute('title', text)
  await expect(page.getByText(text)).toBeHidden()
  await mark.click()
  await expect(page.getByText(text)).toBeVisible()
  await mark.click()
  await expect(page.getByText(text)).toBeHidden()
  await mark.press('Enter')
  await expect(page.getByText(text)).toBeVisible()
})

test('price chart stays in the trading currency when CZK is picked', async ({ page }) => {
  await mock(page)
  await openReports(page)
  await openCompany(page, 'Alpha Invented')
  await page.getByRole('button', { name: 'CZK', exact: true }).last().click()
  const last = detailRows(page).first().locator('td')
  // 40 EUR at the period's end and a rate of 25.
  await expect(last.nth(7)).toHaveText('1,000.00')
  const chart = page.locator('.report-detail .chart-container')
  await chart.locator('.recharts-area').hover()
  await expect(chart.locator('.recharts-tooltip-wrapper')).toContainText('€40.00')
})

const NEWS_PAGE = 'https://news.example.com/aaa'
const newsAnswer = (entry: object) => () => answer({
  newsSources: { 'AAA.XX': NEWS_PAGE },
  news: { 'AAA.XX': { checkedAt: '2026-12-21T05:00:00.000Z', error: null, items: [], ...entry } },
})
const headline = { url: 'https://news.example.com/aaa/1', title: 'An invented headline about nothing', date: '2026-12-01' }

test('headlines open in a new tab without access to this page', async ({ page }) => {
  await mock(page, { reports: newsAnswer({ items: [headline] }) })
  await openReports(page)
  await openCompany(page, 'Alpha Invented')
  const link = page.getByRole('link', { name: headline.title })
  await expect(link).toHaveAttribute('href', headline.url)
  await expect(link).toHaveAttribute('target', '_blank')
  await expect(link).toHaveAttribute('rel', /noopener/)
  await expect(page.locator('.report-news li')).toContainText('1 Dec 2026')
  // The address is the only thing that can be typed in this view.
  await expect(page.locator('.reports-view input')).toHaveCount(1)
})

test('a refused news address shows the reason', async ({ page }) => {
  const reason = 'This address is not on the public internet.'
  let running = true
  const seen = await mock(page, { refusal: reason, reports: () => answer({ running }) })
  await openReports(page)
  await openCompany(page, 'Alpha Invented')
  await expect(page.getByText('No news page set for this company.')).toBeVisible()
  const field = page.getByLabel('News page address')
  await field.fill('http://10.0.0.1/news')
  const asked = seen.gets
  await expect.poll(() => seen.gets, { timeout: 10_000 }).toBeGreaterThan(asked)
  await expect(field).toHaveValue('http://10.0.0.1/news')
  running = false
  await page.getByRole('button', { name: 'Save' }).click()
  await expect(page.getByRole('alert')).toHaveText(reason)
  expect(seen.saved).toEqual([{ ticker: 'AAA.XX', address: 'http://10.0.0.1/news' }])
})

test('no headlines gives a link to the page', async ({ page }) => {
  await mock(page, { reports: newsAnswer({ error: { code: 'no-items', at: '2026-12-21T05:00:00.000Z' } }) })
  await openReports(page)
  await openCompany(page, 'Alpha Invented')
  await expect(page.getByText('No headlines were found on the news page.')).toBeVisible()
  await expect(page.getByRole('link', { name: 'Open the news page' })).toHaveAttribute('href', NEWS_PAGE)
})

test('a lender\'s note stands beside its cash flow in the detail', async ({ page }) => {
  await mock(page)
  await openReports(page)
  await openCompany(page, 'Beta Invented Bank')
  await page.locator('.report-detail th').getByRole('button').click()
  await expect(page.getByText('For banks and lenders, cash flow mostly shows deposits and loans moving.')).toBeVisible()
})

const style = (cell: Locator, ...names: string[]) =>
  cell.evaluate((el, props) => props.map((p) => getComputedStyle(el).getPropertyValue(p)), names)
const LINE = 'rgb(65, 69, 77)'
const LOSS = /^oklch\(0\.68 0\.2 24\)$/
const rightLine = (cell: Locator) => style(cell, 'border-right-width', 'border-right-color')

async function expectLines(cellsOfRow: Locator, groupEnds: number[], count: number) {
  for (let i = 0; i < count - 1; i++) {
    expect(await rightLine(cellsOfRow.nth(i)), `line after column ${i}`).toEqual([groupEnds.includes(i) ? '2px' : '1px', LINE])
  }
}

test('lines separate the columns and groups of both tables, also while scrolled', async ({ page }) => {
  await page.setViewportSize({ width: 360, height: 780 })
  await mock(page)
  await openReports(page)
  // Company | Year to || five results || P/E || cash flow
  await expectLines(cells(page, 'Alpha Invented'), [YEAR, EPS, PE], 11)
  await expectLines(page.locator('.reports-view thead th'), [YEAR, EPS, PE], 11)
  const sticky = async (table: Locator, width: string) => {
    await table.evaluate((wrap) => { wrap.scrollLeft = wrap.scrollWidth })
    expect(await rightLine(table.locator('tbody td').first())).toEqual([width, LINE])
  }
  await sticky(page.locator('.reports-view .tax-table-wrap'), '1px')

  await openCompany(page, 'Alpha Invented')
  // Period || five results || P/E, price || cash flow
  await expectLines(detailRows(page).first().locator('td'), [0, 5, 7], 11)
  await expectLines(page.locator('.report-detail thead th'), [0, 5, 7], 11)
  await sticky(page.locator('.report-detail .tax-table-wrap'), '2px')
})

test('columns are tinted by group and hover still shows', async ({ page }) => {
  await mock(page)
  await openReports(page)
  const head = page.locator('.reports-view thead th')
  for (const [column, colour] of [[REVENUE, 'rgb(59, 130, 246)'], [PE, 'rgb(217, 119, 6)'], [OPERATING, 'rgb(14, 165, 160)']] as const) {
    expect(await style(head.nth(column), 'border-bottom-width', 'border-bottom-color')).toEqual(['2px', colour])
  }
  const body = cells(page, 'Alpha Invented').nth(REVENUE)
  const [tint] = await style(body, 'background-color')
  expect(tint).toContain('0.06')
  expect(await style(cells(page, 'Alpha Invented').nth(YEAR), 'background-color')).toEqual(['rgba(0, 0, 0, 0)'])
  await body.hover()
  expect((await style(body, 'background-image'))[0]).toContain('linear-gradient')
})

test('negative amounts and "loss" are red, positive ones are not', async ({ page }) => {
  await mock(page, {
    reports: () => answer({ companies: { 'AAA.XX': company({ '2025-12-31': period({ earnings: -2e6 }) }) } }),
  })
  await openReports(page)
  const alpha = cells(page, 'Alpha Invented')
  await expect(alpha.nth(EARNINGS)).toHaveText('-2.00M')
  for (const column of [EARNINGS, EPS]) expect((await style(alpha.nth(column).locator('.loss'), 'color'))[0]).toMatch(LOSS)
  await expect(alpha.nth(PE).getByText('loss', { exact: true })).toHaveClass('loss')
  await expect(alpha.nth(REVENUE).locator('.loss')).toHaveCount(0)
  expect((await style(alpha.nth(REVENUE), 'color'))[0]).not.toMatch(LOSS)
})

test('the bars take the colour of the figure\'s group', async ({ page }) => {
  await mock(page)
  await openReports(page)
  await openCompany(page, 'Alpha Invented')
  for (const [figure, colour] of [
    ['revenue', 'rgb(59, 130, 246)'], ['price', 'rgb(217, 119, 6)'], ['freeCashFlow', 'rgb(14, 165, 160)'],
  ]) {
    await page.getByLabel('Figure').selectOption(figure)
    await expect(bars(page).first()).toHaveCSS('fill', colour)
  }
})

test('the tax table on Positions keeps its look', async ({ page }) => {
  await mock(page)
  await page.goto('/')
  const table = page.locator('table.tax-table').first()
  await expect(table).toBeAttached()
  expect(await style(table, 'border-collapse')).toEqual(['collapse'])
  expect(await style(table.locator('td').first(), 'border-right-width', 'background-color')).toEqual(['0px', 'rgba(0, 0, 0, 0)'])
})

test('price chart is in the trading currency even without a quote', async ({ page }) => {
  // The lots are in EUR, the shares trade in JPY.
  await mock(page, { quote: () => 'fails', history: 'JPY' })
  await openReports(page)
  await openCompany(page, 'Alpha Invented')
  const chart = page.locator('.report-detail .chart-container')
  await chart.locator('.recharts-area').hover()
  await expect(chart.locator('.recharts-tooltip-wrapper')).toContainText('¥40.00')
  await expect(page.getByRole('heading', { name: 'Share price, JPY' })).toBeVisible()
})

test.describe('west of UTC', () => {
  test.use({ timezoneId: 'America/New_York' })

  test('a headline keeps its own date', async ({ page }) => {
    await mock(page, { reports: newsAnswer({ items: [headline] }) })
    await openReports(page)
    await openCompany(page, 'Alpha Invented')
    await expect(page.locator('.report-news li')).toContainText('1 Dec 2026')
  })
})

/** Period, five results, P/E, then the price. */
const PRICE = 7
const NOTHING = 'Nothing to draw for this figure. The table below says why.'

for (const [history, cell, chartText] of [['never', '…', '…'], ['fails', 'no price', NOTHING]]) {
  test(`prices that ${history === 'never' ? 'are still loading' : 'failed'} show in the table and instead of the chart`, async ({ page }) => {
    await mock(page, { history })
    await openReports(page)
    await openCompany(page, 'Alpha Invented')
    await expect(detailRows(page).first().locator('td').nth(PRICE)).toHaveText(cell)
    await page.getByLabel('Figure').selectOption('price')
    await expect(page.locator('.report-nothing')).toHaveText(chartText)
    await expect(page.locator('.report-chart')).toHaveCount(0)
  })
}

test('a figure no period has draws no chart', async ({ page }) => {
  await mock(page)
  await openReports(page)
  await openCompany(page, 'Beta Invented Bank')
  await page.getByLabel('Figure').selectOption('ebit')
  await expect(page.locator('.report-nothing')).toHaveText(NOTHING)
  await expect(page.locator('.report-chart')).toHaveCount(0)
})

test('my slice in CZK, and a period before the first purchase', async ({ page }) => {
  await mock(page, { reports: withQuarters({ '2025-12-31': period(), '2019-12-31': period() }, {}) })
  await openReports(page)
  await openCompany(page, 'Alpha Invented')
  await page.getByRole('button', { name: 'My slice' }).click()
  await page.getByRole('button', { name: 'CZK', exact: true }).last().click()
  await page.getByLabel('Figure').selectOption('earnings')
  // 2 EUR a share, 10 shares held then, 25 CZK to the euro.
  await expect(detailRows(page).first().locator('td').nth(4)).toHaveText('500.00')
  await expect(detailRows(page).nth(1).locator('td').nth(4)).toHaveText('not held')
  await expect(bars(page)).toHaveCount(1)
  await bars(page).hover()
  await expect(page.locator('.report-chart .pie-tooltip > div')).toHaveText(['500.00', 'Dec 2025'])
})
