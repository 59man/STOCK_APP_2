// Collected company figures and news. The kept history is the protection if the source stops, so
// nothing here deletes a period or lets an empty answer erase a stored value.
import { copyFileSync, readFileSync, renameSync, writeFileSync } from 'node:fs'

const MAX_NEWS = 100
const NO_PERIOD = {
  currency: null, revenue: null, ebit: null, depreciation: null, earnings: null, shares: null,
  operatingCashFlow: null, investmentSpending: null, netCashFlow: null,
}

export function emptyReports() {
  return { version: 1, checkedAt: null, companies: {}, news: {} }
}

function readReports(path) {
  const parsed = JSON.parse(readFileSync(path, 'utf8'))
  if (!parsed?.companies || !parsed.news) throw new Error('not a reports file')
  return parsed
}

export function loadReports(path, logErr) {
  for (const candidate of [path, `${path}.bak`]) {
    try {
      return readReports(candidate)
    } catch (err) {
      if (err.code === 'ENOENT') continue
      // The message of a parse error quotes the file, which would put holdings in the log.
      logErr(`${candidate} unreadable:`, err.code ?? err.name)
      if (candidate !== path) continue
      // Moved, not copied: the next save would otherwise copy it over the good .bak.
      try {
        renameSync(path, `${path}.corrupt-${Date.now()}`)
      } catch (renameErr) {
        logErr(`could not set ${path} aside:`, renameErr.message)
      }
    }
  }
  return emptyReports()
}

export function saveReports(path, reports) {
  writeFileSync(`${path}.tmp`, JSON.stringify(reports))
  try {
    copyFileSync(path, `${path}.bak`)
  } catch (err) {
    if (err.code !== 'ENOENT') throw err
  }
  renameSync(`${path}.tmp`, path)
}

function mergePeriods(stored, incoming = {}) {
  for (const [end, period] of Object.entries(incoming)) {
    const found = Object.fromEntries(Object.entries(period).filter(([, v]) => v != null))
    const old = stored[end]
    // Figures in two currencies must never share a period.
    const sameCurrency = !old?.currency || !found.currency || old.currency === found.currency
    stored[end] = { ...NO_PERIOD, ...(sameCurrency ? old : {}), ...found }
  }
}

// checkedAt dates the figures on screen, so only a successful check moves it.
function stamp(entry, error, at) {
  if (error) entry.error = { code: error, at }
  else Object.assign(entry, { checkedAt: at, error: null })
}

export function mergeCompany(reports, ticker, { annual, quarterly, error }, at) {
  const company = (reports.companies[ticker] ??= { checkedAt: null, error: null, annual: {}, quarterly: {} })
  mergePeriods(company.annual, annual)
  mergePeriods(company.quarterly, quarterly)
  stamp(company, error, at)
}

// What is kept of a company's news, and so all that the collector needs to send.
export const newestNews = (items) => [...items].sort((a, b) => b.date.localeCompare(a.date)).slice(0, MAX_NEWS)

export function mergeNews(reports, ticker, { items = [], error }, at) {
  const news = (reports.news[ticker] ??= { checkedAt: null, error: null, items: [] })
  const byUrl = new Map([...news.items, ...items].map((item) => [item.url, item]))
  news.items = newestNews(byUrl.values())
  stamp(news, error, at)
}
