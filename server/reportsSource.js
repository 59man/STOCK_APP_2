// The figures source: the address of one ticker's answer, and that answer as periods.
const BASE = 'https://query1.finance.yahoo.com/ws/fundamentals-timeseries/v1/finance/timeseries/'

// Money figures in the order that decides a period's currency.
const MONEY = {
  revenue: ['OperatingRevenue'],
  ebit: ['EBIT'],
  depreciation: ['ReconciledDepreciation'],
  earnings: ['NetIncomeCommonStockholders', 'NetIncome'],
  operatingCashFlow: ['OperatingCashFlow'],
  investmentSpending: ['CapitalExpenditure'],
  netCashFlow: ['ChangesInCash'],
}
const SHARES = 'OrdinarySharesNumber'
const FIELDS = [...Object.values(MONEY).flat(), SHARES]

export function sourceUrl(ticker, nowMs) {
  const symbol = encodeURIComponent(ticker)
  const types = FIELDS.flatMap((field) => [`annual${field}`, `quarterly${field}`])
  return `${BASE}${symbol}?symbol=${symbol}&type=${types.join(',')}` +
    `&period1=493590046&period2=${Math.floor(nowMs / 1000)}`
}

function toPeriod(found) {
  const period = { currency: null }
  for (const [key, fields] of Object.entries(MONEY)) {
    const row = fields.map((field) => found[field]).find(Boolean)
    period.currency ??= row?.currencyCode ?? null
    period[key] = row && row.currencyCode && row.currencyCode === period.currency ? row.reportedValue.raw : null
  }
  // The source puts a currency on the share count too, which means nothing.
  period.shares = found[SHARES]?.reportedValue.raw ?? null
  return period
}

export function parseTimeseries(json) {
  const found = { annual: {}, quarterly: {} }
  for (const entry of json?.timeseries?.result ?? []) {
    const type = entry?.meta?.type?.[0]
    const [, span, field] = /^(annual|quarterly)(.+)$/.exec(type) ?? []
    if (!span) continue
    for (const row of entry[type] ?? []) {
      if (!/^\d{4}-\d{2}-\d{2}$/.test(row?.asOfDate) || !Number.isFinite(row.reportedValue?.raw)) continue
      ;(found[span][row.asOfDate] ??= {})[field] = row
    }
  }
  const periods = (byEnd) => Object.fromEntries(Object.entries(byEnd)
    .map(([end, fields]) => [end, toPeriod(fields)])
    .filter(([, period]) => Object.entries(period).some(([key, v]) => key !== 'currency' && v != null)))
  return { annual: periods(found.annual), quarterly: periods(found.quarterly) }
}
