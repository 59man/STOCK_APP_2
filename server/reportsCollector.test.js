// @vitest-environment node
import { fork } from 'node:child_process'
import { once } from 'node:events'
import { fileURLToPath } from 'node:url'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { collect } from './reportsCollector.js'
import { RefusedAddress } from './publicFetch.js'

const NOW = Date.parse('2026-06-01T12:00:00Z')
const PAGE = 'https://news.example.com/press'
const FEED = 'https://news.example.com/feed.xml'

const answer = (url, text, status = 200) => ({ status, url, contentType: '', text })
const figures = JSON.stringify({
  timeseries: {
    result: [{
      meta: { type: ['annualOperatingRevenue'] },
      annualOperatingRevenue: [{ asOfDate: '2025-12-31', currencyCode: 'EUR', reportedValue: { raw: 5 } }],
    }],
  },
})
const link = (title) => `<p><a href="/${title[0]}">${title} with enough letters to count</a> 2026-05-01</p>`
const page = (head, body = '') => `<html><head>${head}</head><body>${body}</body></html>`
const feedLink = (href) => `<link rel="alternate" type="application/rss+xml" href="${href}">`
const rss = '<rss><channel><item><title>From the feed</title><link>https://news.example.com/f</link>' +
  '<pubDate>2026-05-02</pubDate></item></channel></rss>'

async function run(job, fetchPage) {
  const sent = []
  await collect(job, { fetchPage, send: (m) => sent.push(m), pauseMs: 0, nowMs: NOW })
  return sent
}
const job = (...companies) => ({ companies, news: [] })
const newsJob = { companies: [], news: [{ ticker: 'AAA.XX', address: PAGE }] }
// Serves pages by address; anything else fails the way a dead host does.
const site = (pages) => vi.fn(async (url) => {
  if (url in pages) return answer(url, pages[url])
  throw new Error('no such page')
})

describe('figures', () => {
  it('sends one message per company, and one failure does not stop the rest', async () => {
    const sent = await run(job('AAA.XX', 'BBB.XX', 'CCC.XX'), async (url) => {
      if (url.includes('BBB.XX')) throw new Error('down')
      return answer(url, figures)
    })
    expect(sent.map((m) => [m.type, m.ticker, m.error])).toEqual([
      ['company', 'AAA.XX', null], ['company', 'BBB.XX', 'unreachable'], ['company', 'CCC.XX', null],
    ])
    expect(sent[0].annual['2025-12-31'].revenue).toBe(5)
    expect(sent[0].quarterly).toEqual({})
  })

  it.each([[500, figures], [404, figures], [200, '<html>']])('status %i with %s is unreachable', async (status, text) => {
    const sent = await run(job('AAA.XX'), async (url) => answer(url, text, status))
    expect(sent).toEqual([{ type: 'company', ticker: 'AAA.XX', error: 'unreachable' }])
  })

  it('a 429 ends the figure requests but not the news, and the rest say they were skipped', async () => {
    const fetchPage = vi.fn(async (url) =>
      url === FEED ? answer(url, rss) : answer(url, '', 429))
    const sent = await run({ companies: ['AAA.XX', 'BBB.XX', 'CCC.XX'], news: [{ ticker: 'CCC.XX', address: FEED }] }, fetchPage)
    expect(sent.filter((m) => m.type === 'company')).toEqual([
      { type: 'company', ticker: 'AAA.XX', error: 'rate-limited' },
      { type: 'company', ticker: 'BBB.XX', error: 'rate-limited' },
      { type: 'company', ticker: 'CCC.XX', error: 'rate-limited' },
    ])
    expect(sent.find((m) => m.type === 'news').items).toHaveLength(1)
    // One figures request and the feed: nothing more is asked after the 429.
    expect(fetchPage.mock.calls.filter(([url]) => url !== FEED)).toHaveLength(1)
    expect(fetchPage).toHaveBeenCalledTimes(2)
  })

  it('no figures at all is no-data', async () => {
    const sent = await run(job('AAA.XX'), async (url) => answer(url, '{"timeseries":{"result":[]}}'))
    expect(sent).toEqual([{ type: 'company', ticker: 'AAA.XX', annual: {}, quarterly: {}, error: 'no-data' }])
  })

  it('a slow figures source does not hold up the news', async () => {
    const sent = []
    const fetchPage = async (url) => (url === FEED ? answer(url, rss) : new Promise(() => {}))
    collect({ companies: ['AAA.XX'], news: [{ ticker: 'BBB.XX', address: FEED }] },
      { fetchPage, send: (m) => sent.push(m), pauseMs: 0, nowMs: NOW })
    await vi.waitFor(() => expect(sent.map((m) => m.type)).toEqual(['news']))
  })
})

describe('news', () => {
  it.each([[401, 'refused'], [403, 'refused'], [429, 'refused'], [500, 'unreachable'], [404, 'unreachable']])(
    'news status %i is %s', async (status, error) => {
      const sent = await run(newsJob, async (url) => answer(url, rss, status))
      expect(sent).toEqual([{ type: 'news', ticker: 'AAA.XX', address: PAGE, error }])
    })

  it('a refused address is bad-address, an empty page is no-items', async () => {
    const two = { companies: [], news: [{ ticker: 'AAA.XX', address: 'http://10.0.0.1/' }, { ticker: 'BBB.XX', address: PAGE }] }
    const sent = await run(two, async (url) => {
      if (url !== PAGE) throw new RefusedAddress('no')
      return answer(url, page(''))
    })
    expect(sent.map((m) => [m.ticker, m.error])).toEqual([['AAA.XX', 'bad-address'], ['BBB.XX', 'no-items']])
  })

  it('any other failure is unreachable', async () => {
    const sent = await run(newsJob, site({}))
    expect(sent[0].error).toBe('unreachable')
  })

  const titles = async (pages) => {
    const fetchPage = site(pages)
    const [message] = await run(newsJob, fetchPage)
    return { titles: message.items.map((i) => i.title), error: message.error, asked: fetchPage.mock.calls.map(([u]) => u) }
  }
  const own = 'Own headline with enough letters to count'

  it('reads the feed when the page links to one, else the page itself', async () => {
    expect(await titles({ [PAGE]: page(feedLink(FEED), link('Own headline')), [FEED]: rss }))
      .toEqual({ titles: ['From the feed'], error: null, asked: [PAGE, FEED] })
    expect(await titles({ [PAGE]: page('', link('Own headline')) }))
      .toEqual({ titles: [own], error: null, asked: [PAGE] })
  })

  it.each([['cannot be read', {}], ['has no dated headlines', { [FEED]: '<rss></rss>' }]])(
    'uses the page when the feed %s', async (_, feed) => {
      const { titles: found, error } = await titles({ [PAGE]: page(feedLink(FEED), link('Own headline')), ...feed })
      expect([found, error]).toEqual([[own], null])
    })

  it('does not fetch a feed that is the page itself', async () => {
    const { asked } = await titles({ [PAGE]: page(feedLink(`${PAGE}#`), link('Own headline')) })
    expect(asked).toEqual([PAGE])
  })

  it('sends only the newest 100 headlines', async () => {
    const day = (n) => new Date(Date.UTC(2026, 0, 1 + n)).toISOString().slice(0, 10)
    // 37 and 150 share no factor, so this is every day once, in mixed order.
    const mixed = Array.from({ length: 150 }, (_, i) => (i * 37) % 150)
    const items = mixed.map((n) =>
      `<item><title>Item ${n}</title><link>https://news.example.com/${n}</link><pubDate>${day(n)}</pubDate></item>`)
    const [message] = await run(newsJob, site({ [PAGE]: `<rss><channel>${items.join('')}</channel></rss>` }))
    expect(message.items.map((i) => i.date)).toEqual(Array.from({ length: 100 }, (_, i) => day(149 - i)))
  })

  it('does not follow what a feed links to', async () => {
    const { asked } = await titles({
      [PAGE]: page(feedLink(FEED)),
      [FEED]: page(feedLink('https://news.example.com/other.xml')),
    })
    expect(asked).toEqual([PAGE, FEED])
  })
})

describe('pause', () => {
  afterEach(() => vi.useRealTimers())

  it('waits between requests of one loop, not after the last', async () => {
    vi.useFakeTimers()
    const at = []
    const start = Date.now()
    const pages = { [PAGE]: page(feedLink(FEED)), [FEED]: rss }
    const done = collect({ companies: [], news: [{ ticker: 'AAA.XX', address: PAGE }, { ticker: 'BBB.XX', address: FEED }] }, {
      fetchPage: async (url) => { at.push(Date.now() - start); return answer(url, pages[url]) },
      send: () => {},
      nowMs: NOW,
    })
    await vi.runAllTimersAsync()
    await done
    expect(at).toEqual([0, 1000, 2000])
    expect(Date.now() - start).toBe(2000)
  })
})

describe('as a program', () => {
  let child
  afterEach(() => child?.kill('SIGKILL'))
  const start = () => {
    child = fork(fileURLToPath(new URL('./reportsCollector.js', import.meta.url)), [],
      { env: {}, execArgv: ['--max-old-space-size=128'] })
    return child
  }

  it('takes a job by message, then exits with 0', async () => {
    start().send({ companies: [], news: [] })
    expect((await once(child, 'exit'))[0]).toBe(0)
  })

  it('delivers a message too large for one write before it exits', async () => {
    const address = `http://127.0.0.1/${'a'.repeat(5_000_000)}`
    const received = []
    start().on('message', (m) => received.push(m.address.length))
    child.send({ companies: [], news: [{ ticker: 'AAA.XX', address }] })
    expect((await once(child, 'close'))[0]).toBe(0)
    expect(received).toEqual([address.length])
  })

  it('exits when its parent goes away', async () => {
    // Private addresses are refused without a connection, and the pauses keep the run going.
    const news = ['AAA.XX', 'BBB.XX', 'CCC.XX', 'DDD.XX'].map((ticker) => ({ ticker, address: 'http://127.0.0.1/' }))
    start().send({ companies: [], news })
    const [first] = await once(child, 'message')
    expect(first.error).toBe('bad-address')
    const gone = once(child, 'exit', { signal: AbortSignal.timeout(2000) })
    child.disconnect()
    expect((await gone)[0]).toBe(0)
  })
})
