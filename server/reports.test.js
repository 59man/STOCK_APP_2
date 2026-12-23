import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import express from 'express'
import { fork, spawn } from 'node:child_process'
import { EventEmitter } from 'node:events'
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { createReports } from './reports.js'
import { RefusedAddress } from './publicFetch.js'

// The real fork, except where a test makes a start fail.
vi.mock('node:child_process', async (importOriginal) => {
  const actual = await importOriginal()
  return { ...actual, fork: vi.fn(actual.fork) }
})

const SERVER = join(dirname(fileURLToPath(import.meta.url)), 'index.js')
const HOUR = 3_600_000
const NEWS_A = 'https://news.example/a'
const NEWS_B = 'https://news.example/b'

let dir, backupDir, collector, store, clock, server, base, api, logged, errors, child

// A stand-in collector: notes the job it got, then runs `body`.
function stub(body) {
  writeFileSync(collector, `
    const fs = require('fs')
    process.once('disconnect', () => process.exit())
    process.once('message', (job) => {
      fs.appendFileSync(__dirname + '/jobs', JSON.stringify({ job, env: Object.keys(process.env), args: process.execArgv }) + '\\n')
      const send = (message) => new Promise((resolve) => process.send(message, resolve))
      const exit = (code) => process.exit(code)
      const released = (name) => new Promise((resolve) => {
        const timer = setInterval(() => { if (fs.existsSync(__dirname + '/' + name)) { clearInterval(timer); resolve() } }, 10)
      })
      ;(async () => { ${body} })()
    })
  `)
}

// Answers every item of the job.
const ANSWER = `
  for (const ticker of job.companies) await send({ type: 'company', ticker, annual: { '2025-12-31': { currency: 'XXX', revenue: 1 } }, error: null })
  for (const { ticker, address } of job.news) await send({ type: 'news', ticker, address, items: [{ url: address + '/1', title: 'Headline', date: '2026-01-01' }], error: null })
  exit(0)
`

const runs = () => (existsSync(join(dir, 'jobs')) ? readFileSync(join(dir, 'jobs'), 'utf8').trim().split('\n').map(JSON.parse) : [])
const jobs = () => runs().map((r) => r.job)
const release = (name = 'release') => writeFileSync(join(dir, name), '')
const ended = (count) => vi.waitFor(() => expect(logged.filter((l) => l.startsWith('company reports: run '))).toHaveLength(count), { timeout: 5000 })
const started = (count) => vi.waitFor(() => expect(runs()).toHaveLength(count), { timeout: 5000 })

const lot = (ticker, extra) => ({ ticker, type: 'stock', ...extra })
function holdings(...positions) {
  store.stock_tracker_portfolios = JSON.stringify([{ id: 'p1' }])
  store.stock_tracker_positions_p1 = JSON.stringify(positions)
}

async function create(options = {}) {
  // Held per test: a run a test leaves behind must not log into the next one.
  const [lines, problems] = [logged, errors]
  const reports = createReports({
    backupDir,
    store,
    scheduleFlush: () => {},
    collectorPath: collector,
    now: () => clock,
    checkUrl: async (address) => {
      if (address.includes('private')) throw new RefusedAddress('Not a public address.')
      return new URL(address).href
    },
    log: (...args) => lines.push(args.join(' ')),
    logErr: (...args) => problems.push(args.join(' ')),
    ...options,
  })
  const app = express()
  app.use(express.json())
  app.use('/api/reports', reports.router)
  server = await new Promise((resolve) => { const s = app.listen(0, '127.0.0.1', () => resolve(s)) })
  base = `http://127.0.0.1:${server.address().port}/api/reports`
  api = reports
  return reports
}

const get = async () => (await fetch(base)).json()
const refresh = () => fetch(`${base}/refresh`, { method: 'POST' })
const put = (body) => fetch(`${base}/news-source`, { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) })

beforeEach(() => {
  dir = mkdtempSync(join(tmpdir(), 'stock-reports-'))
  backupDir = join(dir, 'backups')
  collector = join(dir, 'collector.cjs')
  store = { newsSources: {} }
  clock = Date.parse('2026-01-10T00:00:00Z')
  logged = []
  errors = []
  stub(ANSWER)
})

afterEach(() => {
  vi.useRealTimers()
  server?.closeAllConnections()
  server?.close()
  server = undefined
  child?.kill('SIGKILL')
  child = undefined
  rmSync(dir, { recursive: true, force: true })
})

describe('runs', () => {
  it('collects every stock once, sold ones included', async () => {
    store.stock_tracker_portfolios = JSON.stringify([{ id: 'p1' }, { id: 'p2' }, { id: 'p3' }, null])
    store.stock_tracker_positions_p1 = JSON.stringify([lot('AAA.XX'), { ticker: 'ETF.XX', type: 'etf' }, lot('__proto__'), null])
    store.stock_tracker_positions_p2 = JSON.stringify([lot(' aaa.xx '), lot('BBB.XX', { sellPrice: 1, sellDate: '2025-01-01' })])
    store.stock_tracker_positions_p3 = 'not json'
    store.stock_tracker_positions_deleted = JSON.stringify([lot('CCC.XX')])
    store.newsSources = { 'AAA.XX': NEWS_A, 'CCC.XX': NEWS_B }
    await create()

    const res = await refresh()

    expect(res.status).toBe(202)
    expect(await res.json()).toEqual({ running: true })
    await ended(1)
    expect(jobs()).toEqual([{ companies: ['AAA.XX', 'BBB.XX'], news: [{ ticker: 'AAA.XX', address: NEWS_A }] }])
    expect(runs()[0].args).toContain('--max-old-space-size=128')
    expect(runs()[0].env.filter((name) => !name.startsWith('NODE_CHANNEL'))).toEqual([])
    const answer = await get()
    expect(Object.keys(answer)).toEqual(['version', 'checkedAt', 'companies', 'news', 'newsSources', 'running'])
    expect(answer).toMatchObject({ version: 1, checkedAt: '2026-01-10T00:00:00.000Z', running: false, newsSources: store.newsSources })
    expect(Object.keys(answer.companies)).toEqual(['AAA.XX', 'BBB.XX'])
    expect(answer.news['AAA.XX'].items).toHaveLength(1)
    expect(JSON.parse(readFileSync(join(backupDir, 'reports.json'), 'utf8')).checkedAt).toBe(answer.checkedAt)
    expect(logged.join() + errors.join()).not.toMatch(/AAA|BBB|news\.example|Headline/)
  })

  it('shows what arrived before a crash, and leaves checkedAt alone', async () => {
    holdings(lot('AAA.XX'), lot('BBB.XX'))
    stub(`
      await send({ type: 'company', ticker: 'ZZZ.XX', error: null })
      await send({ type: 'other', ticker: 'AAA.XX' })
      await send({ type: 'company', ticker: job.companies[0], annual: { '2025-12-31': { revenue: 1 } }, error: null })
      exit(1)
    `)
    await create()

    await refresh()
    await ended(1)

    const answer = await get()
    expect(Object.keys(answer.companies)).toEqual(['AAA.XX'])
    expect(answer.checkedAt).toBeNull()
    expect(JSON.parse(readFileSync(join(backupDir, 'reports.json'), 'utf8')).companies['AAA.XX']).toBeDefined()
  })

  it('kills a hanging run at the limit and accepts a new one', async () => {
    holdings(lot('AAA.XX'))
    stub('')
    await create({ runLimitMs: 200 })

    await refresh()
    await ended(1)
    expect((await (await refresh()).json()).running).toBe(true)
    await ended(2)
  })

  it('runs one at a time; refresh answers 202 either way', async () => {
    holdings(lot('AAA.XX'))
    stub(`await released('release'); exit(0)`)
    await create()

    await refresh()
    const second = await refresh()

    expect(second.status).toBe(202)
    expect(await second.json()).toEqual({ running: true })
    release()
    await ended(1)
    expect(runs()).toHaveLength(1)
  })

  it('a stock never checked starts a run for just that stock, at most once in 10 minutes', async () => {
    holdings(lot('AAA.XX'))
    await create()
    await refresh()
    await ended(1)

    stub('exit(0)') // answers nothing, so BBB.XX stays unchecked
    store.newsSources = { 'BBB.XX': NEWS_B }
    holdings(lot('AAA.XX'), lot('BBB.XX'))
    expect((await get()).running).toBe(true)
    await ended(2)
    clock += 10 * 60_000 - 1
    expect((await get()).running).toBe(false)
    clock += 1
    expect((await get()).running).toBe(true)
    await ended(3)

    expect(jobs().slice(1)).toEqual([{ companies: ['BBB.XX'], news: [] }, { companies: ['BBB.XX'], news: [] }])
  })

  it('a company with an error entry is not treated as never checked', async () => {
    holdings(lot('AAA.XX'))
    stub(`await send({ type: 'company', ticker: 'AAA.XX', error: 'no-data' }); exit(0)`)
    await create()
    await get()
    await ended(1)
    clock += HOUR

    expect((await get()).running).toBe(false)
  })

  it('starts nothing when there is nothing to check', async () => {
    holdings({ ticker: 'ETF.XX', type: 'etf' })
    store.newsSources = { 'AAA.XX': NEWS_A }
    await create()

    expect((await get()).running).toBe(false)
    const res = await refresh()

    expect(res.status).toBe(202)
    expect(await res.json()).toEqual({ running: false })
    expect(logged).toEqual([])
  })

  it('the timer starts a run only when the last one is over 24 hours old', async () => {
    holdings(lot('AAA.XX'))
    mkdirSync(backupDir)
    writeFileSync(join(backupDir, 'reports.json'), JSON.stringify({ version: 1, checkedAt: new Date(clock - 23 * HOUR).toISOString(), companies: {}, news: {} }))
    await create()
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })

    api.startTimer()
    expect((await get()).running).toBe(true) // the never-checked run, not the timer's
    await ended(1)
    clock += HOUR
    vi.advanceTimersByTime(HOUR)
    await ended(2)
    clock += 23 * HOUR
    vi.advanceTimersByTime(HOUR)
    expect((await get()).running).toBe(false)
    clock += HOUR
    vi.advanceTimersByTime(HOUR)
    await ended(3)

    expect(jobs()).toHaveLength(3)
  })

  it('a run that died is not retried by the timer for 24 hours', async () => {
    holdings(lot('AAA.XX'))
    stub(`await send({ type: 'company', ticker: 'AAA.XX', error: 'unreachable' }); exit(1)`)
    await create()
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })

    api.startTimer()
    await ended(1)
    clock += HOUR
    vi.advanceTimersByTime(HOUR)
    expect((await get()).running).toBe(false)
    clock += 23 * HOUR
    vi.advanceTimersByTime(HOUR)
    await ended(2)
  })

  it('a file that cannot be saved is logged and the answer still served', async () => {
    holdings(lot('AAA.XX'))
    writeFileSync(backupDir, 'a file where the folder should be')
    await create()
    errors.length = 0

    await refresh()
    await ended(1)

    expect(errors.some((e) => e.includes('not saved'))).toBe(true)
    expect((await get()).companies['AAA.XX']).toBeDefined()
  })
})

// The two ways Node fails to start a child: fork throws, or it hands back a child with no process
// and no send, which reports the reason a tick later.
const CANNOT_START = [
  ['fork throws', () => { throw Object.assign(new Error('spawn ENOEXEC'), { code: 'ENOEXEC' }) }],
  ['the child has no process', () => {
    const dead = new EventEmitter()
    process.nextTick(() => {
      dead.emit('error', Object.assign(new Error('spawn EMFILE'), { code: 'EMFILE' }))
      dead.emit('close', -24, null)
    })
    return dead
  }],
]

describe.each(CANNOT_START)('a collector that cannot start: %s', (_name, fail) => {
  beforeEach(() => holdings(lot('AAA.XX')))
  afterEach(() => vi.mocked(fork).mockClear())

  it('answers, logs why, and a later run works', async () => {
    await create()
    vi.mocked(fork).mockImplementationOnce(fail)

    const res = await refresh()

    expect(res.status).toBe(202)
    expect(await res.json()).toEqual({ running: false })
    await vi.waitFor(() => expect(errors.join()).toMatch(/ENOEXEC|EMFILE/))
    expect((await (await refresh()).json()).running).toBe(true)
    await ended(1)
  })

  it('does not throw out of the timer, which tries again an hour later', async () => {
    await create()
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    vi.mocked(fork).mockImplementationOnce(fail)

    api.startTimer()
    vi.advanceTimersByTime(HOUR)

    await ended(1)
    expect(jobs()).toHaveLength(1)
  })

  it('keeps the addresses that were waiting for the run before it', async () => {
    stub(`await released('release'); exit(0)`)
    await create()
    await refresh()
    await started(1)
    await put({ ticker: 'AAA.XX', address: NEWS_A })
    vi.mocked(fork).mockClear()
    vi.mocked(fork).mockImplementationOnce(fail)

    release()
    await ended(1)
    await vi.waitFor(() => expect(errors.join()).toMatch(/ENOEXEC|EMFILE/))
    expect(fork).toHaveBeenCalledTimes(1)
    holdings(lot('AAA.XX'), lot('BBB.XX'))
    expect((await get()).running).toBe(true)
    await ended(3)

    expect(jobs().slice(1)).toEqual([{ companies: ['AAA.XX', 'BBB.XX'], news: [] }, { companies: [], news: [{ ticker: 'AAA.XX', address: NEWS_A }] }])
  })
})

describe('news addresses', () => {
  beforeEach(() => holdings(lot('AAA.XX')))

  it('a news address saved during a run is checked right after it', async () => {
    holdings(lot('AAA.XX'), lot('BBB.XX'))
    store.newsSources = { 'AAA.XX': NEWS_A }
    stub(`await released('release'); exit(0)`)
    await create()
    await refresh()
    await started(1)

    const res = await put({ ticker: ' bbb.xx ', address: NEWS_B })

    expect(await res.json()).toEqual({ ok: true })
    expect(store.newsSources['BBB.XX']).toBe(NEWS_B)
    release()
    await ended(2)
    expect(jobs()[1]).toEqual({ companies: [], news: [{ ticker: 'BBB.XX', address: NEWS_B }] })
  })

  it('changing an address drops the old headlines; an empty one removes both', async () => {
    await create()
    await put({ ticker: 'AAA.XX', address: NEWS_A })
    await ended(1)
    expect((await get()).news['AAA.XX'].items[0].url).toBe(`${NEWS_A}/1`)
    await ended(2) // the GET found the company unchecked

    await put({ ticker: 'AAA.XX', address: NEWS_A })
    await ended(3)
    expect((await get()).news['AAA.XX'].items).toHaveLength(1)

    stub('exit(0)')
    await put({ ticker: 'AAA.XX', address: NEWS_B })
    expect((await get()).news['AAA.XX']).toBeUndefined()
    await ended(4)

    stub(ANSWER)
    await put({ ticker: 'AAA.XX', address: NEWS_A })
    await ended(5)
    const res = await put({ ticker: 'AAA.XX', address: ' ' })

    expect(res.status).toBe(200)
    const answer = await get()
    expect(answer.newsSources).toEqual({})
    expect(answer.news).toEqual({})
    expect(JSON.parse(readFileSync(join(backupDir, 'reports.json'), 'utf8')).news).toEqual({})
    expect(runs()).toHaveLength(5)
  })

  it('ignores headlines that arrive for an address no longer set', async () => {
    stub(`
      await released('release')
      await send({ type: 'news', ticker: 'AAA.XX', address: job.news[0].address, items: [{ url: job.news[0].address + '/1', title: 'Headline', date: '2026-01-01' }], error: null })
      exit(0)
    `)
    await create()
    await put({ ticker: 'AAA.XX', address: NEWS_A })
    await started(1)
    store.newsSources['AAA.XX'] = NEWS_B
    release()
    await ended(1)

    expect((await get()).news).toEqual({})
  })

  it('a site that refused is left out for 24 hours', async () => {
    store.newsSources = { 'AAA.XX': NEWS_A }
    stub(`
      for (const ticker of job.companies) await send({ type: 'company', ticker, error: null })
      for (const { ticker, address } of job.news) await send({ type: 'news', ticker, address, error: 'refused' })
      exit(0)
    `)
    await create()
    const asked = { ticker: 'AAA.XX', address: NEWS_A }

    await refresh()
    await ended(1)
    clock += 24 * HOUR - 1
    await refresh()
    await ended(2)
    await put(asked)
    clock += 1
    await refresh()
    await ended(3)

    expect(jobs().map((job) => job.news)).toEqual([[asked], [], [asked]])
  })

  it('answers 400 with the reason for a refused address or an unknown ticker', async () => {
    await create()

    const refused = await put({ ticker: 'AAA.XX', address: 'http://private.example/' })
    const unknown = await put({ ticker: 'CCC.XX', address: NEWS_A })
    const empty = await put({ ticker: 'AAA.XX' })

    expect([refused.status, unknown.status, empty.status]).toEqual([400, 400, 400])
    expect(await refused.json()).toEqual({ error: 'Not a public address.' })
    expect(await unknown.json()).toEqual({ error: 'No such stock in any portfolio.' })
    expect((await empty.json()).error).toBeTruthy()
    expect(store.newsSources).toEqual({})
    expect(runs()).toEqual([])
  })
})

describe('real server', () => {
  const KEY = 'test-key'
  const headers = { 'X-API-Key': KEY, 'Content-Type': 'application/json' }
  let port

  async function startServer() {
    const dataFile = join(dir, 'data.json')
    writeFileSync(dataFile, JSON.stringify({
      stock_tracker_portfolios: '[{"id":"p1"}]',
      stock_tracker_positions_p1: JSON.stringify([lot('AAA.XX')]),
      newsSources: [],
    }))
    port = 34700 + Math.floor(Math.random() * 500)
    // cwd is the temp dir so dotenv cannot pull a developer's real .env into the test.
    child = spawn(process.execPath, [SERVER], {
      cwd: dir,
      env: { PATH: process.env.PATH, DATA_FILE: dataFile, PORT: String(port), PERSIST_API_KEY: KEY, REPORTS_COLLECTOR: collector },
      stdio: 'ignore',
    })
    base = `http://127.0.0.1:${port}/api/reports`
    await vi.waitFor(async () => expect((await fetch(`http://127.0.0.1:${port}/api/health`)).ok).toBe(true), { timeout: 5000 })
  }

  it('reports routes need the key', async () => {
    await startServer()

    for (const [path, method] of [['', 'GET'], ['/refresh', 'POST'], ['/news-source', 'PUT']]) {
      expect((await fetch(base + path, { method })).status).toBe(401)
    }
    expect(runs()).toEqual([])
    const answer = await (await fetch(base, { headers })).json()
    expect(answer.newsSources).toEqual({})
  })

  it('a busy collector does not outlive the server', async () => {
    // Bounded, so it ends by itself even if this test dies before cleaning up.
    stub(`fs.writeFileSync(__dirname + '/pid', String(process.pid)); const end = Date.now() + 30000; while (Date.now() < end) {}`)
    await startServer()
    await fetch(`${base}/refresh`, { method: 'POST', headers })
    const pid = await vi.waitFor(() => {
      const found = Number(readFileSync(join(dir, 'pid'), 'utf8'))
      expect(found).toBeGreaterThan(0)
      return found
    }, { timeout: 5000 })

    try {
      const exited = new Promise((resolve) => child.once('exit', resolve))
      child.kill('SIGTERM')
      await exited

      await vi.waitFor(() => expect(() => process.kill(pid, 0)).toThrow('ESRCH'), { timeout: 2000 })
    } finally {
      try { process.kill(pid, 'SIGKILL') } catch { /* already gone */ }
    }
  }, 15_000)

  it.each([
    ['crashes', 'throw new Error("boom")'],
    ['hangs', ''],
  ])('health and persist answer while the collector %s', async (_name, body) => {
    stub(body)
    await startServer()
    await fetch(`${base}/refresh`, { method: 'POST', headers })
    await started(1)

    expect((await fetch(`http://127.0.0.1:${port}/api/health`)).status).toBe(200)
    const saved = await fetch(`http://127.0.0.1:${port}/api/persist/k`, { method: 'POST', headers, body: JSON.stringify({ value: 'v' }) })
    expect(saved.status).toBe(200)
  })
})
