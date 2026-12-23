import { fetchYahooHistory, histCurrency } from './chartHistory'
import type { History } from './companyReports'

// A weekly bar is dated at the start of its week but priced at the end of it.
const weekEnd = (date: string) => new Date(Date.parse(date) + 6 * 86_400_000).toISOString().slice(0, 10)

/** Daily prices of the last 5 years, with weekly ones in front if a period is older than that. */
export async function loadReportPrices(
  ticker: string, oldestEnd: string | null, load = fetchYahooHistory,
): Promise<{ prices: History; currency: string | null }> {
  const daily = await load(ticker, '5y')
  let prices: History = daily
  if (oldestEnd && !(daily.length && daily[0][0] <= oldestEnd)) {
    // Without the older bars the recent periods still have their price.
    const weekly = await load(ticker, 'max').catch((): History => [])
    const older = weekly
      .map(([date, price]): [string, number] => [weekEnd(date), price])
      .filter(([date]) => !daily.length || date < daily[0][0])
    prices = [...older, ...daily]
  }
  return { prices, currency: histCurrency(ticker, '') || null }
}
