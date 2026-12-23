import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
import { parseNews } from './newsParser.js'
import { parseTimeseries, sourceUrl } from './reportsSource.js'

const TODAY = '2025-12-01'
const BASE = 'https://aaa.example/ir/'
const fixture = (name) => readFileSync(new URL(`../test-fixtures/company-reports/news/${name}`, import.meta.url), 'utf8')
const page = (body, today = TODAY) => parseNews(`<html><body>${body}</body></html>`, BASE, today).items
const HEADLINE = 'An invented headline that is long enough'

const row = (asOfDate, raw, currencyCode = 'EUR') => ({ asOfDate, currencyCode, reportedValue: { raw } })
const answer = (types) => ({
  timeseries: {
    result: Object.entries(types).map(([type, rows]) => ({ meta: { type: [type] }, ...(rows && { [type]: rows }) })),
    error: null,
  },
})
const NONE = {
  currency: null, revenue: null, ebit: null, depreciation: null, earnings: null, shares: null,
  operatingCashFlow: null, investmentSpending: null, netCashFlow: null,
}

describe('sourceUrl', () => {
  it('asks for both prefixes of all nine fields', () => {
    const url = new URL(sourceUrl('AAA.XX', 1_800_000_000_999))
    expect(url.origin + url.pathname).toBe(
      'https://query1.finance.yahoo.com/ws/fundamentals-timeseries/v1/finance/timeseries/AAA.XX')
    expect(url.searchParams.get('symbol')).toBe('AAA.XX')
    expect(url.searchParams.get('period1')).toBe('493590046')
    expect(url.searchParams.get('period2')).toBe('1800000000')
    const fields = ['OperatingRevenue', 'EBIT', 'ReconciledDepreciation', 'NetIncomeCommonStockholders',
      'NetIncome', 'OrdinarySharesNumber', 'OperatingCashFlow', 'CapitalExpenditure', 'ChangesInCash']
    expect(url.searchParams.get('type').split(',').sort())
      .toEqual(fields.flatMap((f) => [`annual${f}`, `quarterly${f}`]).sort())
  })
})

describe('parseTimeseries', () => {
  it('reads years and quarters by type name', () => {
    const { annual, quarterly } = parseTimeseries(answer({
      annualOperatingRevenue: [null, row('2025-12-31', 12000)],
      quarterlyEBIT: [row('2025-09-30', -5)],
      quarterlyChangesInCash: undefined,
    }))
    expect(annual).toEqual({ '2025-12-31': { ...NONE, currency: 'EUR', revenue: 12000 } })
    expect(quarterly).toEqual({ '2025-09-30': { ...NONE, currency: 'EUR', ebit: -5 } })
  })

  it('prefers NetIncomeCommonStockholders over NetIncome, period by period', () => {
    const { annual } = parseTimeseries(answer({
      annualNetIncome: [row('2024-12-31', 10), row('2025-12-31', 20)],
      annualNetIncomeCommonStockholders: [row('2025-12-31', 18)],
    }))
    expect(annual['2024-12-31'].earnings).toBe(10)
    expect(annual['2025-12-31'].earnings).toBe(18)
  })

  it('takes the period currency from its money figures, not from the share count', () => {
    const { annual } = parseTimeseries(answer({
      annualOrdinarySharesNumber: [row('2024-12-31', 500, 'USD'), row('2025-12-31', 500, 'USD')],
      annualEBIT: [row('2025-12-31', 7, 'CZK')],
    }))
    expect(annual['2025-12-31']).toEqual({ ...NONE, currency: 'CZK', ebit: 7, shares: 500 })
    expect(annual['2024-12-31']).toEqual({ ...NONE, shares: 500 })
  })

  it('drops a figure whose currency differs from the rest of its period', () => {
    const { annual } = parseTimeseries(answer({
      annualChangesInCash: [row('2025-12-31', 3, 'EUR')],
      annualEBIT: [row('2025-12-31', 7, 'CZK')],
      annualOperatingRevenue: [row('2025-12-31', 100, 'EUR')],
    }))
    expect(annual['2025-12-31']).toEqual({ ...NONE, currency: 'EUR', revenue: 100, netCashFlow: 3 })
  })

  it('leaves out a period with no figure', () => {
    const { annual } = parseTimeseries(answer({ annualEBIT: [{ asOfDate: '2025-12-31', currencyCode: 'EUR' }] }))
    expect(annual).toEqual({})
  })

  it('an unknown ticker gives two empty maps', () => {
    const empty = { annual: {}, quarterly: {} }
    expect(parseTimeseries(answer({ annualEBIT: undefined, quarterlyEBIT: undefined }))).toEqual(empty)
    expect(parseTimeseries({ timeseries: { result: null, error: { code: 'Not Found' } } })).toEqual(empty)
  })
})

describe('parseNews', () => {
  it('reads RSS and Atom, CDATA and entities, as plain text', () => {
    expect(parseNews(fixture('feed.xml'), BASE, TODAY)).toEqual({
      feedUrl: null,
      items: [
        { url: 'https://aaa.example/news/grow', title: 'A & B grow', date: '2025-11-03' },
        { url: 'https://aaa.example/news/orders?a=1&b=2', title: 'Orders <up> 5% \u2013 again', date: '2025-11-04' },
      ],
    })
    expect(parseNews(fixture('atom.xml'), 'https://bbb.example/atom', TODAY).items).toEqual([
      { url: 'https://bbb.example/news/plant', title: 'New plant opens', date: '2025-11-03' },
    ])
  })

  it('finds the feed a page links to', () => {
    expect(parseNews(fixture('date-before.html'), BASE, TODAY).feedUrl).toBe('https://aaa.example/feed')
    expect(parseNews(fixture('date-after.html'), BASE, TODAY).feedUrl).toBeNull()
  })

  const titles = [
    'First invented headline about the new warehouse',
    'Second invented headline about a supply contract',
    'Third invented headline about the annual meeting',
  ]
  const dates = ['2025-11-03', '2025-10-20', '2025-09-30']
  const listed = (prefix) => ['one', 'two', 'three'].map((n, i) =>
    ({ url: `${prefix}${n}`, title: titles[i], date: dates[i] }))

  it('date before the headline', () => {
    expect(parseNews(fixture('date-before.html'), BASE, TODAY).items).toEqual(listed('https://aaa.example/news/'))
  })

  it('date after the headline', () => {
    expect(parseNews(fixture('date-after.html'), BASE, TODAY).items).toEqual(listed('https://aaa.example/ir/news/'))
  })

  it('a date inside a title is not the news date when the page lists dates separately', () => {
    const title = 'Results for the year ending March 31, 2025'
    const item = (date, href, text) => `<li><span>${date}</span> <a href="${href}">${text}</a></li>`
    const list = item('2025-05-14', '/a', title) + item('2025-05-02', '/b', HEADLINE) +
      item('2025-04-01', '/c', `${HEADLINE} two`)
    expect(page(`<ul>${list}</ul>`).map((i) => [i.title, i.date])).toEqual([
      [title, '2025-05-14'], [HEADLINE, '2025-05-02'], [`${HEADLINE} two`, '2025-04-01'],
    ])
  })

  it('cards that hold the date in the link text', () => {
    expect(page(`<a href="/a"><div><span>3. 11. 2025</span><h3>${HEADLINE}</h3></div></a>
      <a href="/b"><h3>${HEADLINE} two</h3> | <span>Nov 4, 2025</span></a>`)).toEqual([
      { url: 'https://aaa.example/a', title: HEADLINE, date: '2025-11-03' },
      { url: 'https://aaa.example/b', title: `${HEADLINE} two`, date: '2025-11-04' },
    ])
  })

  it('drops short links, undated links, other schemes and repeated links', () => {
    const far = 'x'.repeat(500)
    expect(page(`<p>1.11.2025</p><a href="/short">Short menu entry</a>
      <p>2.11.2025</p><a href="mailto:ir@aaa.example">${HEADLINE} by mail</a>
      <p>3.11.2025</p><a href="/kept">${HEADLINE}</a>
      <p>4.11.2025</p><a href="/kept">${HEADLINE} again</a>
      <p>${far}</p><a href="/undated">${HEADLINE} without a date</a>`))
      .toEqual([{ url: 'https://aaa.example/kept', title: HEADLINE, date: '2025-11-03' }])
  })

  it('does not take the date of the neighbouring headline', () => {
    expect(page(`<p>3.11.2025</p><a href="/a">${HEADLINE}</a> <a href="/b">${HEADLINE} two</a>`)
      .map((i) => i.url)).toEqual(['https://aaa.example/a'])
  })

  it('ignores dates inside tags', () => {
    expect(page(`<a href="/x/2025-11-03">more</a><a href="/a">${HEADLINE}</a>`)).toEqual([])
  })

  it('cuts titles at 200 characters', () => {
    expect(page(`<p>3.11.2025</p><a href="/a">${'word '.repeat(100)}</a>`)[0].title.length).toBeLessThanOrEqual(200)
  })

  it.each([
    ['2025-11-03', '2025-11-03'], ['3.11.2025', '2025-11-03'], ['3. 11. 2025', '2025-11-03'],
    ['3 November 2025', '2025-11-03'], ['Nov. 3, 2025', '2025-11-03'], ['2025\u5e7411\u67083\u65e5', '2025-11-03'],
    ['23/11/2025', '2025-11-23'], ['11/23/2025', '2025-11-23'], ['03/11/2025', null], ['Nov 2025', null],
    ['31.2.2025', null],
  ])('date %s', (written, date) => {
    expect(page(`<p>${written}</p><a href="/a">${HEADLINE}</a>`).map((i) => i.date)).toEqual(date ? [date] : [])
  })

  it('drops a date after tomorrow', () => {
    const list = `<p>2.12.2025</p><a href="/a">${HEADLINE}</a><p>3.12.2025</p><a href="/b">${HEADLINE} two</a>`
    expect(page(list).map((i) => i.date)).toEqual(['2025-12-02'])
  })

  const MB2 = 2 * 1024 * 1024
  const fill = (part) => part.repeat(Math.ceil(MB2 / part.length))
  it.each([
    ['unclosed links', '<a href="/a">'], ['unclosed tags', '<div '], ['one endless tag', '<a x'],
    ['open quotes', '<a href="'], ['lone angles', '< '], ['unclosed comments', '<!--'],
    ['unclosed scripts', '<script>'], ['unclosed times', '<time datetime="2025-01-01">'],
    ['unclosed items', '<rss ><item><title>'], ['unclosed feed tags', '<rss ><item><link </item>'],
    ['many links', `<a href=/a>${HEADLINE}</a> 1.1.2025 `], ['one long title', '-'], ['spaces', ' '],
    ['digits', '1. '], ['entities', '&#'],
  ])('a hostile 2 MB page is quick: %s', (_, part) => {
    const text = part === '-' ? `<a href="/a">${fill(part)}x</a>` : part === '<a x' ? `<a ${fill('x')}` : fill(part)
    const started = Date.now()
    parseNews(text, BASE, TODAY)
    expect(Date.now() - started).toBeLessThan(2000)
  })
})
