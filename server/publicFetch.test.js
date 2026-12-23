import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, onTestFinished, vi } from 'vitest'
import dns from 'node:dns'
import { createServer } from 'node:http'
import { createServer as createTcpServer } from 'node:net'
import { isPrivateAddress, isPublicAddress } from './privateAddress.js'
import { checkPublicUrl, fetchPublic, RefusedAddress } from './publicFetch.js'

const NOT_PUBLIC = 'This address is not on the public internet.'
const NOT_FOUND = 'This address could not be found.'
const SCHEME = 'Only http and https addresses work.'

const refused = async (promise, message) => {
  const err = await promise.then(() => null, (e) => e)
  expect(err).toBeInstanceOf(RefusedAddress)
  expect(err.message).toBe(message)
}

// Stands in for DNS, in both of the shapes dns.lookup is called in.
const resolveTo = (...ips) => vi.spyOn(dns, 'lookup').mockImplementation((host, options, callback) => {
  callback(null, ips.map((address) => ({ address, family: address.includes(':') ? 6 : 4 })))
})
const failLookup = () => vi.spyOn(dns, 'lookup').mockImplementation((host, options, callback) => {
  callback(Object.assign(new Error('getaddrinfo ENOTFOUND'), { code: 'ENOTFOUND' }))
})

let server, other, base, otherPort
let hits = []
let otherHits = 0

const routes = {
  '/ok': (req, res) => res.end('hello'),
  '/cp1250': (req, res) => {
    res.writeHead(200, { 'content-type': 'text/html; charset="windows-1250"' })
    res.end(Buffer.from([0x9e, 0xe8]))
  },
  '/odd-charset': (req, res) => {
    res.writeHead(200, { 'content-type': 'text/html; charset=nonsense' })
    res.end('ž')
  },
  '/forbidden': (req, res) => res.writeHead(403).end('no'),
  '/away': (req, res) => res.writeHead(302, { location: `http://127.0.0.2:${otherPort}/` }).end(),
  '/to-file': (req, res) => res.writeHead(302, { location: 'file:///etc/passwd' }).end(),
  '/big': (req, res) => res.end(Buffer.alloc(3_000_000)),
  '/silent': () => {},
  '/stalls': (req, res) => res.write('start'),
}

beforeAll(async () => {
  server = createServer((req, res) => {
    hits.push(req)
    const hop = req.url.match(/^\/hop\/(\d+)$/)
    if (hop) {
      const left = Number(hop[1])
      return left ? res.writeHead(302, { location: `/hop/${left - 1}` }).end() : res.end('arrived')
    }
    // Each hop is well inside the time limit; only all of them together are over it.
    const slow = req.url.match(/^\/slow\/(\d+)$/)
    if (slow) {
      return setTimeout(() => res.writeHead(302, { location: `/slow/${Number(slow[1]) + 1}` }).end(), 80)
    }
    routes[req.url](req, res)
  })
  other = createServer((req, res) => {
    otherHits++
    res.end('secret')
  })
  await new Promise((done) => server.listen(0, '127.0.0.1', done))
  await new Promise((done) => other.listen(0, '127.0.0.2', done))
  base = `http://127.0.0.1:${server.address().port}`
  otherPort = other.address().port
})
afterAll(() => {
  for (const s of [server, other]) {
    s.closeAllConnections()
    s.close()
  }
})
beforeEach(() => {
  hits = []
  otherHits = 0
})
afterEach(() => vi.restoreAllMocks())

const local = { isAllowed: (ip) => ip === '127.0.0.1' }

describe('isPublicAddress', () => {
  it.each(['127.0.0.1', '10.0.0.5', '192.168.0.1', '100.64.0.1', '169.254.1.1', '0.0.0.0', '224.0.0.1',
    '::', '::1', 'fe80::1', 'fd7a::1', 'ff02::1', '::ffff:127.0.0.1', '64:ff9b::7f00:1', 'nonsense',
    '198.18.0.1', '192.0.0.1', '::7f00:1', '::ffff:0:7f00:1', '2002:7f00:1::', '64:ff9b:1::1', 'fec0::1'])('%s is not public', (ip) => {
    expect(isPublicAddress(ip)).toBe(false)
  })

  it.each(['1.1.1.1', '2606:4700::1111', '::ffff:1.1.1.1'])('%s is public', (ip) => {
    expect(isPublicAddress(ip)).toBe(true)
  })

  it('mayHaveKey rules are unchanged: 169.254.1.1 is still not a private address', () => {
    expect(isPrivateAddress('169.254.1.1')).toBe(false)
  })
})

describe('checkPublicUrl', () => {
  it('returns the href of a public address', async () => {
    resolveTo('1.1.1.1')
    expect(await checkPublicUrl('HTTPS://Example.TEST/news')).toBe('https://example.test/news')
    expect(await checkPublicUrl('http://[2606:4700::1111]/')).toBe('http://[2606:4700::1111]/')
  })

  it('refuses a private literal and a name that resolves to one', async () => {
    await refused(checkPublicUrl('http://10.0.0.5/'), NOT_PUBLIC)
    await refused(checkPublicUrl('http://[::1]/'), NOT_PUBLIC)
    await refused(checkPublicUrl('http://2130706433/'), NOT_PUBLIC)
    await refused(checkPublicUrl('http://localhost/'), NOT_PUBLIC)
  })

  it('refuses a name with one private address among public ones', async () => {
    resolveTo('1.1.1.1', '192.168.0.1')
    await refused(checkPublicUrl('http://example.test/'), NOT_PUBLIC)
  })

  it('refuses a name that cannot be looked up', async () => {
    failLookup()
    await refused(checkPublicUrl('http://example.test/'), NOT_FOUND)
  })

  it.each(['file:///etc/passwd', 'ftp://example.test/', 'javascript:alert(1)', 'example.test/news', ''])('refuses %j', async (address) => {
    await refused(checkPublicUrl(address), SCHEME)
  })
})

describe('fetchPublic', () => {
  it('returns status, final url, content type and text', async () => {
    expect(await fetchPublic(`${base}/hop/1`, local)).toEqual({ status: 200, url: `${base}/hop/0`, contentType: '', text: 'arrived' })
    expect(await fetchPublic(`${base}/forbidden`, local)).toMatchObject({ status: 403, text: 'no' })
  })

  it('decodes with the charset of the response, else UTF-8', async () => {
    expect((await fetchPublic(`${base}/cp1250`, local)).text).toBe('žč')
    expect((await fetchPublic(`${base}/odd-charset`, local)).text).toBe('ž')
  })

  it('refuses a private literal and a name that resolves to one', async () => {
    const { port } = server.address()
    await refused(fetchPublic(`${base}/ok`), NOT_PUBLIC)
    await refused(fetchPublic(`http://[::ffff:127.0.0.1]:${port}/ok`), NOT_PUBLIC)
    await refused(fetchPublic(`http://localhost:${port}/ok`), NOT_PUBLIC)
    expect(hits).toHaveLength(0)
  })

  it('connects to the address it checked', async () => {
    resolveTo('127.0.0.1')
    const url = `http://example.test:${server.address().port}/ok`
    expect((await fetchPublic(url, local)).text).toBe('hello')
    expect(dns.lookup).toHaveBeenCalledTimes(1)
  })

  it('treats a failed lookup as an ordinary error', async () => {
    failLookup()
    const err = await fetchPublic('http://example.test/').catch((e) => e)
    expect(err.code).toBe('ENOTFOUND')
    expect(err).not.toBeInstanceOf(RefusedAddress)
  })

  it('refuses other schemes', async () => {
    for (const address of ['file:///etc/passwd', 'ftp://example.test/', 'javascript:alert(1)']) {
      await refused(fetchPublic(address), SCHEME)
    }
    await refused(fetchPublic(`${base}/to-file`, local), SCHEME)
  })

  it('refuses a redirect to an address that is not allowed', async () => {
    await refused(fetchPublic(`${base}/away`, local), NOT_PUBLIC)
    expect(otherHits).toBe(0)
  })

  it('stops after 5 redirects', async () => {
    expect((await fetchPublic(`${base}/hop/5`, local)).text).toBe('arrived')
    hits = []
    await expect(fetchPublic(`${base}/hop/6`, local)).rejects.toThrow('Too many redirects.')
    expect(hits).toHaveLength(6)
  })

  it('stops at the size limit', async () => {
    await expect(fetchPublic(`${base}/big`, local)).rejects.toThrow('The page is too large.')
  })

  it.each(['/silent', '/stalls', '/slow/0'])('gives up after the time limit, redirects included: %s', async (path) => {
    await expect(fetchPublic(base + path, { ...local, timeoutMs: 200 })).rejects.toMatchObject({ name: 'TimeoutError' })
  })

  it('gives up after the time limit while the name is being looked up', async () => {
    vi.spyOn(dns, 'lookup').mockImplementation(() => {})
    await expect(fetchPublic('http://example.test/', { timeoutMs: 200 })).rejects.toMatchObject({ name: 'TimeoutError' })
  })

  // Raw sockets: node:http would add a length or chunked encoding, or refuse to answer like this.
  const rawServer = async (answer) => {
    const sockets = []
    const raw = createTcpServer((socket) => {
      sockets.push(socket.on('error', () => {}))
      socket.once('data', () => socket.write(answer))
    })
    await new Promise((done) => raw.listen(0, '127.0.0.1', done))
    onTestFinished(() => {
      for (const socket of sockets) socket.destroy()
      raw.close()
    })
    return `http://127.0.0.1:${raw.address().port}/`
  }

  it('fails when the server switches protocols instead of answering', async () => {
    const url = await rawServer('HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\r\n')
    await expect(fetchPublic(url, { ...local, timeoutMs: 600 })).rejects.toThrow('The connection closed without an answer.')
  }, 2000)

  it('does not return a page of undeclared length that the time limit cut off', async () => {
    const url = await rawServer('HTTP/1.1 200 OK\r\n\r\nhalf a page')
    await expect(fetchPublic(url, { ...local, timeoutMs: 200 })).rejects.toMatchObject({ name: 'TimeoutError' })
  })

  it('sends the plain client name', async () => {
    await fetchPublic(`${base}/ok`, local)
    expect(hits[0].headers['user-agent']).toBe('stock-tracker')
    expect(hits[0].headers['accept-encoding']).toBe('identity')
  })
})
