// Dated headlines from a feed or a company's news page. The text is untrusted and can be 2 MB, so
// every pattern here must stay linear: no lazy spans to a closing tag that may never come.

// A tag with its quoted attribute values. The lookahead and the ban on "<" stop backtracking.
const TAG = /<(\/?)([a-zA-Z][^\s/<>"']*)(?![^\s/<>"'])((?:[^<>"']|"[^"<]*"|'[^'<]*')*)>/y
const ANY_TAG = new RegExp(TAG.source, 'g')

const MONTHS = ['jan', 'feb', 'mar', 'apr', 'may', 'jun', 'jul', 'aug', 'sep', 'oct', 'nov', 'dec']
const MONTH = '(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?' +
  '|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)(?![a-z])'
const DAY = '(\\d{1,2})(?:st|nd|rd|th)?'
const monthNumber = (name) => MONTHS.indexOf(name.slice(0, 3).toLowerCase()) + 1

// Each written form, and how its groups become [year, month, day].
const FORMS = [
  [String.raw`(?<!\d)(\d{4})-(\d\d)-(\d\d)(?!\d)`, (y, m, d) => [y, m, d]],
  [String.raw`(?<!\d)(\d{4})年\s{0,3}(\d{1,2})月\s{0,3}(\d{1,2})日`, (y, m, d) => [y, m, d]],
  [String.raw`(?<![\d.])(\d{1,2})\.\s{0,3}(\d{1,2})\.\s{0,3}(\d{4})(?!\d)`, (d, m, y) => [y, m, d]],
  [String.raw`(?<![\d/])(\d{1,2})/(\d{1,2})/(\d{4})(?!\d)`, (a, b, y) => {
    if (Number(a) > 12) return [y, b, a]
    return Number(b) > 12 || Number(a) === Number(b) ? [y, a, b] : null // day or month? unknown
  }],
  [String.raw`(?<!\d)${DAY}\.?\s{1,20}${MONTH},?\s{1,20}(\d{4})(?!\d)`, (d, m, y) => [y, monthNumber(m), d]],
  [String.raw`(?<![a-z])${MONTH}\.?\s{1,20}${DAY},?\s{1,20}(\d{4})(?!\d)`, (m, d, y) => [y, monthNumber(m), d]],
]
const DATE = new RegExp(FORMS.map(([pattern]) => `(${pattern})`).join('|'), 'gi')
const GROUPS = 4 // the whole form and its three parts

function isoDate(y, m, d) {
  const date = new Date(Date.UTC(y, m - 1, d))
  const real = date.getUTCMonth() === m - 1 && date.getUTCDate() === Number(d)
  return real ? date.toISOString().slice(0, 10) : null
}

function findDates(text) {
  const found = []
  for (const match of text.matchAll(DATE)) {
    const form = FORMS.findIndex((_, i) => match[i * GROUPS + 1] !== undefined)
    const parts = FORMS[form][1](...match.slice(form * GROUPS + 2, form * GROUPS + 5))
    const date = parts && isoDate(...parts)
    if (date) found.push({ date, index: match.index, end: match.index + match[0].length })
  }
  return found
}

const ENTITIES = {
  amp: '&', lt: '<', gt: '>', quot: '"', apos: "'", nbsp: ' ', ndash: '–', mdash: '—',
  lsquo: '‘', rsquo: '’', ldquo: '“', rdquo: '”', hellip: '…',
}
const decode = (text) => text.replace(/&(#x[0-9a-f]{1,6}|#\d{1,7}|[a-z]{2,6});/gi, (all, name) => {
  if (name[0] !== '#') return ENTITIES[name] ?? all
  const code = name[1] === 'x' || name[1] === 'X' ? parseInt(name.slice(2), 16) : Number(name.slice(1))
  return code <= 0x10ffff ? String.fromCodePoint(code) : all
})

const collapse = (text) => text.replace(/\s+/g, ' ').trim()

function attribute(attrs, name) {
  const match = new RegExp(`(?:^|[\\s"'/])${name}\\s*=\\s*(?:"([^"]*)"|'([^']*)'|([^\\s"'>]+))`, 'i').exec(attrs)
  return match ? decode(match[1] ?? match[2] ?? match[3]).trim() : null
}

function webAddress(href, base) {
  if (!href) return null
  try {
    const url = new URL(href, base)
    return url.protocol === 'http:' || url.protocol === 'https:' ? url.href : null
  } catch {
    return null
  }
}

// The content of the first <name> element of a feed block.
function element(block, name) {
  const open = new RegExp(`<${name}(?=[\\s/>])[^<>]*>`).exec(block)
  if (!open) return null
  const start = open.index + open[0].length
  const end = block.indexOf(`</${name}>`, start)
  return end < 0 ? null : block.slice(start, end)
}

const plain = (xml) =>
  collapse(decode(xml.replaceAll('<![CDATA[', '').replaceAll(']]>', '').replace(ANY_TAG, ' ')))

function feedItems(text, baseUrl) {
  const items = []
  const opening = /<(item|entry)(?=[\s/>])/g
  for (let match; (match = opening.exec(text));) {
    const end = text.indexOf(`</${match[1]}>`, match.index)
    if (end < 0) break
    const block = text.slice(match.index, end)
    opening.lastIndex = end
    const atom = [...block.matchAll(/<link(?=[\s/>])([^<>]*)>/g)]
      .find(([, attrs]) => attribute(attrs, 'href') && (attribute(attrs, 'rel') ?? 'alternate') === 'alternate')
    const href = atom ? attribute(atom[1], 'href') : plain(element(block, 'link') ?? '')
    const title = plain(element(block, 'title') ?? '')
    // Atom says when a title is escaped markup, which needs a second round.
    const escaped = /<title\s[^<>]*type=["']x?html["']/.test(block)
    const written = ['pubDate', 'published', 'dc:date', 'updated'].map((n) => element(block, n)).find(Boolean)
    items.push({
      url: webAddress(href, baseUrl),
      title: escaped ? plain(title) : title,
      date: findDates(written ?? '')[0]?.date,
    })
  }
  return items
}

// Reads a page once. flat is the page without comments, scripts and styles, its tags blanked out,
// so distances stay those of the HTML and no date is read from an attribute.
function scanPage(html, baseUrl) {
  const parts = []
  const links = []
  let length = 0
  let link = null
  let inTime = false
  let feedUrl = null
  const add = (part) => {
    parts.push(part)
    length += part.length
  }
  const text = (part) => inTime || add(part)

  let done = 0
  for (let at = html.indexOf('<'); at >= 0; at = html.indexOf('<', Math.max(at + 1, done))) {
    if (html.startsWith('<!--', at)) {
      text(html.slice(done, at))
      const end = html.indexOf('-->', at + 4)
      done = end < 0 ? html.length : end + 3
      continue
    }
    TAG.lastIndex = at
    const match = TAG.exec(html)
    if (!match) continue
    const [tag, slash, rawName, attrs] = match
    const name = rawName.toLowerCase()
    text(html.slice(done, at))
    done = at + tag.length

    if (!slash && (name === 'script' || name === 'style')) {
      const close = new RegExp(`</${name}(?![a-z])[^<>]*>`, 'gi')
      close.lastIndex = done
      done = close.exec(html) ? close.lastIndex : html.length
      continue
    }
    if (name === 'time') {
      const value = slash ? null : attribute(attrs, 'datetime')
      if (slash) inTime = false
      if (value) {
        text(` ${value} `)
        inTime = true
        continue
      }
    }
    if (name === 'a') inTime = false // an unclosed <time> must not swallow the headlines
    if (name === 'a' && !slash) link = { start: length, href: attribute(attrs, 'href') }
    if (name === 'link' && !feedUrl && /(^|\s)alternate(\s|$)/i.test(attribute(attrs, 'rel') ?? '') &&
      /^application\/(rss|atom)\+xml$/i.test(attribute(attrs, 'type') ?? '')) {
      feedUrl = webAddress(attribute(attrs, 'href'), baseUrl)
    }
    text(' '.repeat(tag.length))
    if (name === 'a' && slash && link) {
      links.push({ ...link, end: length })
      link = null
    }
  }
  text(html.slice(done))
  return { flat: parts.join(''), links, feedUrl }
}

const MIN_TITLE = 30
const MAX_DISTANCE = 400
const LONGEST_DATE = 80
const EDGE = /^[\s|•·,:;–—-]+|[\s|•·,:;–—-]+$/g

function pageItems(html, baseUrl) {
  const { flat, links, feedUrl } = scanPage(html.replaceAll('&nbsp;', ' '), baseUrl)
  const long = links
    // 1000 is far above any headline and keeps the patterns below cheap.
    .map((l) => ({ ...l, text: collapse(decode(flat.slice(l.start, l.end))).slice(0, 1000) }))
    .filter((l) => l.text.length >= MIN_TITLE)

  long.forEach((l, i) => {
    const from = Math.max(long[i - 1]?.end ?? 0, l.start - MAX_DISTANCE - LONGEST_DATE)
    const to = Math.min(long[i + 1]?.start ?? flat.length, l.end + MAX_DISTANCE + LONGEST_DATE)
    const before = findDates(flat.slice(from, l.start)).at(-1)
    const after = findDates(flat.slice(l.end, to))[0]
    l.dates = { text: findDates(l.text)[0] }
    if (before && l.start - from - before.end <= MAX_DISTANCE) l.dates.before = { ...before, away: l.start - from - before.end }
    if (after && after.index <= MAX_DISTANCE) l.dates.after = { ...after, away: after.index }
  })

  // One answer for the whole page to where its dates stand. A date inside a headline is often
  // about something else, so links are counted, not trusted one by one.
  const votes = { text: 0, before: 0, after: 0 }
  for (const { dates } of long) {
    if (dates.text) votes.text++
    const { before, after } = dates
    if (before || after) votes[before && (!after || before.away <= after.away) ? 'before' : 'after']++
  }
  const place = Object.keys(votes).reduce((best, key) => (votes[key] > votes[best] ? key : best))

  const items = long.map(({ href, text, dates }) => {
    const found = dates[place]
    const title = found && place === 'text'
      ? collapse(text.slice(0, found.index) + text.slice(found.end)).replace(EDGE, '')
      : text
    return { url: webAddress(href, baseUrl), title, date: found?.date }
  })
  return { items, feedUrl }
}

export function parseNews(text, baseUrl, today) {
  const head = text.slice(0, 2000)
  const isFeed = /<(?:rss|feed|rdf:RDF)[\s>]/.test(head) && !/<html[\s>]/i.test(head)
  const { items, feedUrl } = isFeed
    ? { items: feedItems(text, baseUrl), feedUrl: null }
    : pageItems(text, baseUrl)

  const tomorrow = new Date(Date.parse(today) + 86_400_000).toISOString().slice(0, 10)
  const byUrl = new Map()
  for (const { url, title, date } of items) {
    if (!url || !title || !date || date > tomorrow || byUrl.has(url)) continue
    byUrl.set(url, { url, title: title.slice(0, 200), date })
  }
  return { items: [...byUrl.values()], feedUrl }
}
