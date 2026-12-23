// Runs the collector, keeps what it sends and answers /api/reports.
import { fork } from 'node:child_process'
import { mkdirSync } from 'node:fs'
import { join } from 'node:path'
import express from 'express'
import { loadReports, mergeCompany, mergeNews, saveReports } from './reportsFile.js'
import { checkPublicUrl, RefusedAddress } from './publicFetch.js'

const HOUR = 3_600_000
const DAY = 24 * HOUR
const MISSING_RUN_GAP = 10 * 60_000
// Also keeps a name like __proto__ from ever becoming a key.
const TICKER = /^[A-Z0-9.^=-]{1,20}$/

const normalise = (ticker) => ticker.trim().toUpperCase()

// A collector busy in a loop never notices that the server is gone, and the time limit goes with it.
const collectors = new Set()
process.on('exit', () => collectors.forEach((child) => child.kill('SIGKILL')))

export function createReports({ backupDir, store, scheduleFlush, collectorPath, runLimitMs = 300_000, now = Date.now, checkUrl = checkPublicUrl, log, logErr }) {
  const file = join(backupDir, 'reports.json')
  const reports = loadReports(file, logErr)
  const queued = new Set() // tickers whose saved address no run has taken yet
  let running = false
  let lastFullRun = 0
  let lastMissingRun = -Infinity

  function storedList(key) {
    try {
      const list = JSON.parse(store[key])
      return Array.isArray(list) ? list : []
    } catch {
      return []
    }
  }

  function stocks() {
    const found = new Set()
    for (const portfolio of storedList('stock_tracker_portfolios')) {
      for (const lot of storedList(`stock_tracker_positions_${portfolio?.id}`)) {
        if (lot?.type !== 'stock' || typeof lot.ticker !== 'string') continue
        const ticker = normalise(lot.ticker)
        if (TICKER.test(ticker)) found.add(ticker)
      }
    }
    return [...found]
  }

  // A site that refused is left alone for a day.
  function resting(ticker) {
    const error = reports.news[ticker]?.error
    return error?.code === 'refused' && now() - Date.parse(error.at) < DAY
  }

  const newsJobs = (tickers) => tickers
    .filter((ticker) => store.newsSources[ticker] && !resting(ticker))
    .map((ticker) => ({ ticker, address: store.newsSources[ticker] }))

  function save() {
    try {
      mkdirSync(backupDir, { recursive: true })
      saveReports(file, reports)
    } catch (err) {
      logErr('company reports not saved:', err.message)
    }
  }

  // Starts news for the addresses still waiting. One leaves the queue only when a run takes it.
  const startQueued = () => start({ companies: [], news: newsJobs(stocks().filter((ticker) => queued.has(ticker))) })

  // Never throws: it is called from the timer and from event handlers, where that would end the server.
  function start({ companies, news }, full = false) {
    if (running || !(companies.length || news.length)) return
    // No environment and little memory: this process reads foreign pages, so it gets neither the
    // key nor the machine. Its output is dropped because a stack trace could name a holding.
    let child
    try {
      child = fork(collectorPath, [], { env: {}, execArgv: ['--max-old-space-size=128'], stdio: ['ignore', 'ignore', 'ignore', 'ipc'] })
    } catch (err) {
      return logErr('company reports: collector could not start:', err.code ?? err.name)
    }
    child.on('error', (err) => logErr('company reports: collector failed:', err.code ?? err.name))
    // No process, for example out of file handles: there may be no way to send, and nothing to wait for.
    if (!child.pid) return
    running = true
    if (full) lastFullRun = now()
    collectors.add(child)
    news.forEach(({ ticker }) => queued.delete(ticker))
    const limit = setTimeout(() => child.kill('SIGKILL'), runLimitMs)
    let received = 0
    let failed = 0

    child.on('message', (message) => {
      const { type, ticker, address } = message ?? {}
      const at = new Date(now()).toISOString()
      try {
        if (type === 'company' && companies.includes(ticker)) {
          mergeCompany(reports, ticker, message, at)
        } else if (type === 'news' && store.newsSources[ticker] === address && news.some((n) => n.ticker === ticker && n.address === address)) {
          mergeNews(reports, ticker, message, at)
        } else return
      } catch (err) {
        return logErr('company reports: unusable result:', err.name)
      }
      received++
      if (message.error) failed++
      save()
    })
    // 'close' rather than 'exit': it comes after the last message has been delivered.
    child.on('close', (code) => {
      clearTimeout(limit)
      collectors.delete(child)
      running = false
      if (full && code === 0) {
        reports.checkedAt = new Date(now()).toISOString()
        save()
      }
      log(`company reports: run ${code === 0 ? 'finished' : 'stopped early'}, ${received} of ${companies.length + news.length} results, ${failed} with errors`)
      startQueued()
    })
    child.send({ companies, news })
  }

  function fullRun() {
    const companies = stocks()
    start({ companies, news: newsJobs(companies) }, true)
  }

  const router = express.Router()

  router.get('/', (_req, res) => {
    const missing = stocks().filter((ticker) => !reports.companies[ticker])
    if (!running && missing.length && now() - lastMissingRun >= MISSING_RUN_GAP) {
      lastMissingRun = now()
      start({ companies: missing, news: [] })
    }
    const { version, checkedAt, companies, news } = reports
    res.json({ version, checkedAt, companies, news, newsSources: store.newsSources, running })
  })

  router.post('/refresh', (_req, res) => {
    fullRun()
    res.status(202).json({ running })
  })

  router.put('/news-source', async (req, res, next) => {
    try {
      const { ticker: sent, address: typed } = req.body ?? {}
      if (typeof sent !== 'string' || typeof typed !== 'string') {
        return res.status(400).json({ error: 'body.ticker and body.address must be strings' })
      }
      const ticker = normalise(sent)
      if (!stocks().includes(ticker)) return res.status(400).json({ error: 'No such stock in any portfolio.' })
      const address = typed.trim() && await checkUrl(typed.trim())

      if (address !== (store.newsSources[ticker] ?? '')) {
        if (address) store.newsSources[ticker] = address
        else delete store.newsSources[ticker]
        delete reports.news[ticker]
        scheduleFlush()
        save()
      }
      if (address) {
        queued.add(ticker)
        startQueued()
      }
      res.json({ ok: true })
    } catch (err) {
      if (err instanceof RefusedAddress) return res.status(400).json({ error: err.message })
      next(err)
    }
  })

  // Hourly, because a plain 24-hour timer would drift to almost 48 after a restart. A run that died
  // leaves checkedAt alone but still counts here, so the source is not asked again every hour.
  function startTimer() {
    const check = () => {
      if (now() - Math.max(Date.parse(reports.checkedAt) || 0, lastFullRun) >= DAY) fullRun()
    }
    check()
    setInterval(check, HOUR).unref()
  }

  return { router, startTimer }
}
