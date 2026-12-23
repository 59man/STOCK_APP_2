import { describe, expect, it, vi } from 'vitest'
import { loadReportPrices } from './reportPrices'
import { yahooHistCurrency, TickerHistory } from './chartHistory'

const DAILY: TickerHistory = [['2022-01-03', 10], ['2025-12-31', 20]]
// Weekly bars are dated at the start of their week.
const WEEKLY: TickerHistory = [['2015-12-28', 1], ['2021-12-20', 2], ['2021-12-27', 3], ['2022-01-03', 4]]
const loader = (daily = DAILY, weekly: TickerHistory | null = WEEKLY) =>
  vi.fn(async (_ticker: string, range: string) => {
    if (range === '5y') return daily
    if (!weekly) throw new Error('Yahoo history 500')
    return weekly
  })

describe('loadReportPrices', () => {
  it('asks only for 5 daily years when that covers every period', async () => {
    yahooHistCurrency.set('AAA.XX', 'EUR')
    const load = loader()
    expect(await loadReportPrices('aaa.xx', '2022-12-31', load)).toEqual({ prices: DAILY, currency: 'EUR' })
    expect(load.mock.calls).toEqual([['aaa.xx', '5y']])
  })

  it('puts weekly prices in front of the daily ones for older periods', async () => {
    const load = loader()
    const { prices } = await loadReportPrices('AAA.XX', '2015-12-31', load)
    expect(load.mock.calls.map((c) => c[1])).toEqual(['5y', 'max'])
    // Each weekly price is dated 6 days later; the week that reaches the first daily bar is dropped.
    expect(prices).toEqual([['2016-01-03', 1], ['2021-12-26', 2], ['2022-01-02', 3], ...DAILY])
  })

  it('still gives the daily prices when the older ones fail', async () => {
    expect((await loadReportPrices('AAA.XX', '2015-12-31', loader(DAILY, null))).prices).toEqual(DAILY)
  })
})
