// Fetching an address the owner typed. It must not reach the home network, whether it is written
// as an IP, is a name that resolves to one, or is where a redirect leads.
import dns from 'node:dns'
import http from 'node:http'
import https from 'node:https'
import { isIP } from 'node:net'
import { isPublicAddress } from './privateAddress.js'

const MAX_REDIRECTS = 5
const SCHEME = 'Only http and https addresses work.'
const NOT_PUBLIC = 'This address is not on the public internet.'
const NOT_FOUND = 'This address could not be found.'

export class RefusedAddress extends Error {
  name = 'RefusedAddress'
}

// Parses the address and checks all that needs no lookup. literal is the host if it is an IP.
function parse(address, isAllowed, base) {
  let url
  try {
    url = new URL(address, base)
  } catch {
    throw new RefusedAddress(SCHEME)
  }
  if (url.protocol !== 'http:' && url.protocol !== 'https:') throw new RefusedAddress(SCHEME)
  const host = url.hostname.replace(/^\[|\]$/g, '')
  const literal = isIP(host) ? host : null
  if (literal && !isAllowed(literal)) throw new RefusedAddress(NOT_PUBLIC)
  return { url, host, literal }
}

// The lookup the connection itself uses: a name checked beforehand could answer differently the
// second time. It is not called for an IP literal, which parse() checks.
const guardedLookup = (isAllowed) => (hostname, options, callback) => {
  dns.lookup(hostname, { ...options, all: true }, (err, addresses) => {
    if (err) return callback(err)
    if (!addresses.every(({ address }) => isAllowed(address))) return callback(new RefusedAddress(NOT_PUBLIC))
    if (options.all) return callback(null, addresses)
    callback(null, addresses[0].address, addresses[0].family)
  })
}

export async function checkPublicUrl(address, isAllowed = isPublicAddress) {
  const { url, host, literal } = parse(address, isAllowed)
  if (!literal) {
    await new Promise((resolve, reject) => {
      guardedLookup(isAllowed)(host, { all: true }, (err) => {
        if (!err) return resolve()
        reject(err instanceof RefusedAddress ? err : new RefusedAddress(NOT_FOUND))
      })
    })
  }
  return url.href
}

// agent: false, because a reused connection would skip the lookup.
function get(url, options) {
  return new Promise((resolve, reject) => {
    const client = url.protocol === 'https:' ? https : http
    client.request(url, { ...options, agent: false }, resolve)
      .on('error', reject)
      // A 101 answer closes the request with neither a response nor an error.
      .on('close', () => reject(new Error('The connection closed without an answer.')))
      .end()
  })
}

function decode(body, contentType) {
  const charset = /charset\s*=\s*"?([^";\s]+)/i.exec(contentType)?.[1]
  try {
    return new TextDecoder(charset).decode(body)
  } catch {
    return new TextDecoder().decode(body)
  }
}

export async function fetchPublic(address, { timeoutMs = 20_000, maxBytes = 2_000_000, isAllowed = isPublicAddress } = {}) {
  const signal = AbortSignal.timeout(timeoutMs)
  const options = {
    signal,
    lookup: guardedLookup(isAllowed),
    headers: { 'user-agent': 'stock-tracker', 'accept-encoding': 'identity' },
  }
  try {
    let { url } = parse(address, isAllowed)
    for (let redirects = 0; ; redirects++) {
      const res = await get(url, options)
      const { location } = res.headers
      if ([301, 302, 303, 307, 308].includes(res.statusCode) && location) {
        res.destroy()
        if (redirects === MAX_REDIRECTS) throw new Error('Too many redirects.')
        url = parse(location, isAllowed, url).url
        continue
      }
      const chunks = []
      let size = 0
      for await (const chunk of res) {
        size += chunk.length
        if (size > maxBytes) throw new Error('The page is too large.')
        chunks.push(chunk)
      }
      // Without a declared length, the abort's closed socket reads as the end of the page.
      signal.throwIfAborted()
      const contentType = res.headers['content-type'] ?? ''
      return { status: res.statusCode, url: url.href, contentType, text: decode(Buffer.concat(chunks), contentType) }
    }
  } catch (err) {
    // An abort surfaces as whatever the socket happened to be doing.
    throw signal.aborted ? signal.reason : err
  }
}
