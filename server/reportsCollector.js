// The child process that collects company figures and news. It takes one job by message, sends each
// result as soon as it has it, so a killed run keeps what was sent, and exits.
import { fileURLToPath } from 'node:url'
import { fetchPublic, RefusedAddress } from './publicFetch.js'
import { sourceUrl, parseTimeseries } from './reportsSource.js'
import { parseNews } from './newsParser.js'
import { newestNews } from './reportsFile.js'

const REFUSING = [401, 403, 429]

// Requests made through one of these are pauseMs apart.
function paced(fetchPage, pauseMs) {
  let first = true
  return async (address) => {
    if (!first) await new Promise((resolve) => setTimeout(resolve, pauseMs))
    first = false
    return fetchPage(address)
  }
}

async function companyFigures(ticker, get, nowMs) {
  try {
    const { status, text } = await get(sourceUrl(ticker, nowMs))
    if (status === 429) return { error: 'rate-limited' }
    if (status !== 200) return { error: 'unreachable' }
    const periods = parseTimeseries(JSON.parse(text))
    const found = Object.values(periods).some((byEnd) => Object.keys(byEnd).length)
    return { ...periods, error: found ? null : 'no-data' }
  } catch {
    return { error: 'unreachable' }
  }
}

// A feed that fails costs nothing: the page's own headlines stand in for it.
async function feedItems(address, get, today) {
  try {
    const feed = await get(address)
    return feed.status === 200 ? parseNews(feed.text, feed.url, today).items : []
  } catch {
    return []
  }
}

const withoutFragment = (address) => address.split('#')[0]

async function companyNews(address, get, today) {
  try {
    const page = await get(address)
    if (page.status !== 200) return { error: REFUSING.includes(page.status) ? 'refused' : 'unreachable' }
    let { items, feedUrl } = parseNews(page.text, page.url, today)
    if (feedUrl && withoutFragment(feedUrl) !== withoutFragment(page.url)) {
      const fromFeed = await feedItems(feedUrl, get, today)
      if (fromFeed.length) items = fromFeed
    }
    return { items: newestNews(items), error: items.length ? null : 'no-items' }
  } catch (err) {
    return { error: err instanceof RefusedAddress ? 'bad-address' : 'unreachable' }
  }
}

export async function collect({ companies, news }, { fetchPage = fetchPublic, send, pauseMs = 1000, nowMs = Date.now() }) {
  const figures = async () => {
    const get = paced(fetchPage, pauseMs)
    let limited = false
    for (const ticker of companies) {
      // After a 429 nothing more is asked, but every skipped company still says why it is old.
      const result = limited ? { error: 'rate-limited' } : await companyFigures(ticker, get, nowMs)
      limited = result.error === 'rate-limited'
      send({ type: 'company', ticker, ...result })
    }
  }
  const headlines = async () => {
    const get = paced(fetchPage, pauseMs)
    const today = new Date(nowMs).toISOString().slice(0, 10)
    for (const { ticker, address } of news) {
      send({ type: 'news', ticker, address, ...(await companyNews(address, get, today)) })
    }
  }
  await Promise.all([figures(), headlines()])
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const parentGone = () => process.exit()
  process.once('disconnect', parentGone)
  process.once('message', async (job) => {
    // disconnect() drops whatever is still queued, so the last send is awaited first. process.exit()
    // would lose messages the same way.
    let lastSent
    const send = (message) => {
      lastSent = new Promise((resolve) => process.send(message, resolve))
    }
    await collect(job, { send })
    await lastSent
    process.off('disconnect', parentGone)
    process.disconnect()
  })
}
