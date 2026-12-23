# Company Reports, Server and Web Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Collect company figures and dated headlines on the server, keep them for good, and show them in a Reports tab in the web app.

**Architecture:** `server/index.js` forks a short-lived `server/reportsCollector.js`, which sends each company's result back by message. The parent merges results into `backups/reports.json` and serves them on `/api/reports`. The browser calculates everything that depends on the owner's shares, in one pure module pinned by a fixture the Android app will read too.

**Tech Stack:** Node 22 (`node:http`, `node:https`, `node:dns`, `child_process.fork`), Express 4, React 18, TypeScript, Recharts, vitest, Playwright. No new dependency.

**Spec:** `docs/superpowers/specs/2026-12-23-company-reports-tab-design.md`

## Global Constraints

- The repository is public: no holdings, real company names, news addresses or keys in code, tests, fixtures, commits or logs. Invented tickers are `AAA.XX`, `BBB.XX`.
- No field, file or route may let anyone type in or override a company figure.
- Client name is exactly `stock-tracker`, never disguised. Figures do not go through `/api/yahoo`.
- Limits: 20 s per request, 2 MB per body, 5 redirects, about 1 s between requests, 5 minutes per run, one run at a time, 100 news items per company.
- A gap is shown as a gap, never as zero or a guess. EBITDA, free cash flow and EPS are labelled "calculated".
- Every new route needs `X-API-Key`. The timer runs in production only.
- No test reaches the network.
- Branch `feat/company-reports` from freshly fetched `origin/main`. The first commit holds the design and both plans. End commit messages with `Co-Authored-By: Claude Opus 5.6 <noreply@anthropic.com>`.

## Review Focus

1. A news address saved while a run is going: it is checked right after that run, not the next day. (Task 5)
2. A company that changes its reporting currency: older years are not marked wrong, and one period never mixes two currencies. (Tasks 1 and 6)
3. A newest year that so far holds only a share count: the overview uses the last year with real figures. (Task 6)
4. A headline that mentions a date ("year ending March 31, 2025"), or a page that prints dates after its headlines: every headline gets the date it was published, not the one in its title or its neighbour's. (Task 3)
5. A portfolio with no stocks in it: the tab says so instead of loading forever. (Task 7)

## Files

| File | Responsibility |
|---|---|
| `server/reportsFile.js` | load, merge and save `reports.json` |
| `server/publicFetch.js`, `server/privateAddress.js` | fetch from public addresses only |
| `server/reportsSource.js`, `server/newsParser.js` | turn source answers into periods and headlines |
| `server/reportsCollector.js` | the forked process |
| `server/reports.js` | starting runs, the timer, routes |
| `src/utils/companyReports.ts`, `test-fixtures/company-reports/cases.json` | all calculations and their shared cases |
| `src/hooks/useCompanyReports.ts`, `src/utils/reportPrices.ts` | loading reports, prices and rates |
| `src/components/ReportsTab.tsx`, `CompanyReportDetail.tsx`, `ReportCell.tsx` | screens |

---

### Task 1: The reports file

**Files:** Create `server/reportsFile.js`. Test `server/reportsFile.test.js`.

**Interfaces, produces:**
```js
emptyReports()                                  // { version: 1, checkedAt: null, companies: {}, news: {} }
loadReports(path, logErr)                       // reports, never throws
saveReports(path, reports)                      // temp file, old one to .bak, rename; throws on failure
mergeCompany(reports, ticker, { annual, quarterly, error }, at)   // error: code or null, at: ISO time
mergeNews(reports, ticker, { items, error }, at)
```
Stored entries: company `{ checkedAt, error, annual, quarterly }`, news `{ checkedAt, error, items }`. `checkedAt` is the last **successful** check, or null. `error` is null or `{ code, at }`. Codes: `no-data`, `unreachable`, `rate-limited` for companies; `no-items`, `unreachable`, `refused`, `bad-address` for news. A period is the nine-key object in the spec, absent values `null`.

- [ ] **Step 1: Write the failing tests**

```js
it('keeps old quarters and never erases with empty values', () => {
  mergeCompany(r, 'AAA.XX', { annual: {}, quarterly: { '2025-03-31': p({ revenue: 10, ebit: 3 }) }, error: null }, T1)
  mergeCompany(r, 'AAA.XX', { annual: {}, quarterly: { '2025-03-31': p({ revenue: 11, ebit: null }), '2025-06-30': p({ revenue: 12 }) }, error: null }, T2)
  expect(r.companies['AAA.XX'].quarterly['2025-03-31']).toMatchObject({ revenue: 11, ebit: 3 })
  expect(Object.keys(r.companies['AAA.XX'].quarterly)).toEqual(['2025-03-31', '2025-06-30'])
})
it('replaces the whole period when its currency changed')      // EUR {revenue 10, ebit 3}, then CZK {revenue 250}: ebit is null
it('a failed check keeps the figures and their date')          // checkedAt stays T1, error = { code: 'unreachable', at: T2 }
it('merges news by link, newest first, at most 100')           // 90 old + 20 new with 5 shared links: 100 items, dates descending
it('a damaged file is kept and .bak is used')                  // reports.json '{broken': result equals .bak, one reports.json.corrupt-* exists
it('starts empty when neither file can be read')
it('a save that fails leaves the previous file readable')      // path inside a missing folder throws; good file untouched
```

- [ ] **Step 2:** `npx vitest run server/reportsFile.test.js`. Expected: FAIL, module not found.
- [ ] **Step 3: Implement** the five functions. `loadReports` *renames* a damaged file away, so the next save cannot copy it over a good `.bak`.
- [ ] **Step 4:** Same command. Expected: PASS.
- [ ] **Step 5: Commit** `feat(server): keep company reports in their own file`

### Task 2: Fetching from public addresses only

**Files:** Create `server/publicFetch.js`. Modify `server/privateAddress.js`. Test `server/publicFetch.test.js`.

**Interfaces, produces:**
```js
isPublicAddress(ip)                             // in privateAddress.js
class RefusedAddress extends Error              // message is the reason shown to the owner
checkPublicUrl(address, isAllowed = isPublicAddress)   // resolves the name; returns href or throws RefusedAddress
fetchPublic(url, { timeoutMs = 20_000, maxBytes = 2_000_000, isAllowed = isPublicAddress } = {})
                                                // { status, url, contentType, text }; url is the final one
```

- [ ] **Step 1: Write the failing tests.** The redirect and size tests use a local `node:http` server with `isAllowed: (ip) => ip === '127.0.0.1'`.

```js
it.each(['127.0.0.1', '10.0.0.5', '192.168.0.1', '100.64.0.1', '169.254.1.1', '0.0.0.0', '224.0.0.1',
         '::', '::1', 'fe80::1', 'fd7a::1', '::ffff:127.0.0.1', '64:ff9b::7f00:1', 'nonsense'])('%s is not public', …)
it.each(['1.1.1.1', '2606:4700::1111'])('%s is public', …)
it('mayHaveKey rules are unchanged: 169.254.1.1 is still not a private address')   // isPrivateAddress('169.254.1.1') === false
it('refuses a private literal and a name that resolves to one')                    // http://10.0.0.5/, http://localhost/
it('refuses other schemes')                                                        // file:, ftp:, javascript:
it('refuses a redirect to an address that is not allowed')                         // 302 to http://127.0.0.2:<port>/: RefusedAddress, that server saw 0 requests
it('stops after 5 redirects')
it('stops at the size limit')                                                      // 3 MB body rejects
it('gives up after the time limit, redirects included')                            // timeoutMs 200
it('sends the plain client name')                                                  // user-agent header === 'stock-tracker'
```

- [ ] **Step 2:** `npx vitest run server/publicFetch.test.js`. Expected: FAIL.
- [ ] **Step 3: Implement.**
  - `isPublicAddress` uses a **second** `BlockList` (the private one plus `169.254.0.0/16`, `0.0.0.0/8`, `224.0.0.0/3`, `::`, `64:ff9b::/96`, `ff00::/8`). Do not extend `PRIVATE`: that list decides who gets the API key.
  - Use `node:http`/`node:https` `request` with a `lookup` that rejects unless every resolved address is allowed. Checking the name first and then using `fetch` would resolve it twice, and the answer can change in between. `lookup` is not called for an IP literal, so check those before the request. It must support `options.all`.
  - Send `Accept-Encoding: identity`. Decode with `TextDecoder` and the charset in `Content-Type`, else UTF-8.
  - Reasons, exactly: `Only http and https addresses work.`, `This address is not on the public internet.`, `This address could not be found.`
- [ ] **Step 4:** `npx vitest run server/publicFetch.test.js server/persistence.test.js`. Expected: PASS.
- [ ] **Step 5: Commit** `feat(server): fetch helper that only reaches public addresses`

### Task 3: Reading the two kinds of answers

**Files:** Create `server/reportsSource.js`, `server/newsParser.js`, and `test-fixtures/company-reports/news/{feed.xml,atom.xml,date-before.html,date-after.html}`. Test `server/reportsParsers.test.js`.

**Interfaces, produces:**
```js
sourceUrl(ticker, nowMs)                        // the spec's address; period1=493590046; both prefixes of all nine fields
parseTimeseries(json)                           // { annual, quarterly } of { end: period }
parseNews(text, baseUrl, today)                 // { items: [{ url, title, date }], feedUrl: string | null }; date YYYY-MM-DD
```

- [ ] **Step 1: Write the failing tests**

```js
it('reads years and quarters by type name')     // annualOperatingRevenue + quarterlyEBIT, a null entry skipped
it('prefers NetIncomeCommonStockholders over NetIncome, period by period')
it('takes the period currency from its money figures, not from the share count')
it('drops a figure whose currency differs from the rest of its period')
it('an unknown ticker gives two empty maps')
it('reads RSS and Atom, CDATA and entities, as plain text')   // '<![CDATA[A &amp; B <b>grow</b>]]>' gives 'A & B grow'
it('finds the feed a page links to')            // <link rel="alternate" type="application/rss+xml" href="/feed">
it('date before the headline'); it('date after the headline')  // three links each; every title gets its own date
it('a date inside a title is not the news date when the page lists dates separately')   // 'Results for the year ending March 31, 2025', listed on 2025-05-14
it('cards that hold the date in the link text')  // date read and cut from the title
it('drops short links, undated links, other schemes and repeated links')
it.each([['2025-11-03','2025-11-03'],['3.11.2025','2025-11-03'],['3. 11. 2025','2025-11-03'],['3 November 2025','2025-11-03'],
  ['Nov. 3, 2025','2025-11-03'],['2025年11月3日','2025-11-03'],['23/11/2025','2025-11-23'],['11/23/2025','2025-11-23'],
  ['03/11/2025',null],['Nov 2025',null],['31.2.2025',null]])('date %s', …)
it('drops a date after tomorrow')               // an event, not news
```

- [ ] **Step 2:** `npx vitest run server/reportsParsers.test.js`. Expected: FAIL.
- [ ] **Step 3: Implement.** Page rule: remove `script` and `style`, replace `<time datetime="X">` with its value, and take links whose text has at least 30 characters. Decide once per page where its dates stand: in the link text, before the link or after it. The page's structure decides, not the distance: each link with a date in its text counts for the text, and a date on one side counts if fewer element borders lie between it and the link than on the other side, at most 400 characters away and not past the neighbouring link of 30 or more characters. The place with the most counts wins, ties by how many links have a date there, and a page without a clear winner gives no items, because an unknown date is never guessed. A date is cut from the title only when the text won. Titles are cut at 200 characters. (Corrected during the build: the first rule measured characters and gave wrong dates on 108 of 273 invented pages; this one gave none, with the same result on the real pages.) Item links resolve against `baseUrl` and must be `http` or `https`. `03/11/2025` is dropped because day and month cannot be told apart.
- [ ] **Step 4:** Same command. Expected: PASS.
- [ ] **Step 5: Commit** `feat(server): read company figures and dated headlines`

### Task 4: The collector process

**Files:** Create `server/reportsCollector.js`. Test `server/reportsCollector.test.js`.

**Interfaces:**
- Consumes: `fetchPublic`, `RefusedAddress` (Task 2), `sourceUrl`, `parseTimeseries`, `parseNews` (Task 3).
- Produces: `collect(job, { fetchPage, send, pauseMs, nowMs })`, with `job = { companies: string[], news: { ticker, address }[] }`. Messages: `{ type: 'company', ticker, annual, quarterly, error }` and `{ type: 'news', ticker, address, items, error }`.

- [ ] **Step 1: Write the failing tests** with a fake `fetchPage` and `pauseMs: 0`

```js
it('sends one message per company, and one failure does not stop the rest')   // 2nd throws: codes null, 'unreachable', null
it('a 429 ends the figures but not the news')          // 1st company 429: one 'rate-limited' message, the others none, news sent
it('no figures at all is no-data')
it('a slow figures source does not hold up the news')  // figures never resolve: the news message still arrives
it.each([[401,'refused'],[403,'refused'],[429,'refused'],[500,'unreachable'],[404,'unreachable']])('news status %i is %s', …)
it('a refused address is bad-address, an empty page is no-items')
it('reads the feed when the page links to one, else the page itself')
it('run as a program: takes a job by message, then exits with 0')   // fork with an empty job
it('exits when its parent goes away')                  // disconnect(), exit event within 2 s
```

- [ ] **Step 2:** `npx vitest run server/reportsCollector.test.js`. Expected: FAIL.
- [ ] **Step 3: Implement.** Figures and news are two sequential loops running side by side. The program part runs only when `process.argv[1] === fileURLToPath(import.meta.url)`; testing for `process.send` would start it inside vitest. It exits by `process.disconnect()` after the last message, because `process.exit()` can lose unsent messages, and exits on the `disconnect` event if the parent goes first.
- [ ] **Step 4:** Same command. Expected: PASS.
- [ ] **Step 5: Commit** `feat(server): collector process for company reports`

### Task 5: Runs, timer and routes

**Files:** Create `server/reports.js`. Modify `server/index.js` (after `store.devices` at line 149; key check at 250–255; routes after the device routes, before the error handler) and `vite.config.ts` (add `/api/reports` beside `/api/devices`). Test `server/reports.test.js`.

**Interfaces:**
- Consumes: Task 1 functions, `checkPublicUrl` and `RefusedAddress` (Task 2), the messages of Task 4.
- Produces: `createReports({ backupDir, store, scheduleFlush, collectorPath, runLimitMs = 300_000, now = Date.now, checkUrl = checkPublicUrl, log, logErr })`, returning `{ router, startTimer }`. `GET /api/reports` answers `{ version, checkedAt, companies, news, newsSources, running }`.

- [ ] **Step 1: Write the failing tests.** Stub collectors are small scripts written to the temp folder. The app is a plain Express app in the test, except in the last two tests, which start the real server as `persistence.test.js` does.

```js
it('collects every stock once, sold ones included')    // two portfolios sharing a ticker, an etf, a deleted portfolio's leftover key: only distinct stocks of listed portfolios
it('shows what arrived before a crash, and leaves checkedAt alone')   // stub sends one company, then exit(1)
it('kills a hanging run at the limit and accepts a new one')          // runLimitMs 200
it('runs one at a time; refresh answers 202 either way')
it('a stock never checked starts a run for just that stock, at most once in 10 minutes')
it('a news address saved during a run is checked right after it')     // the 2nd job is { companies: [], news: [that one] }
it('changing an address drops the old headlines; an empty one removes both')
it('ignores headlines that arrive for an address no longer set')
it('a site that refused is left out for 24 hours')
it('answers 400 with the reason for a refused address or an unknown ticker')
it('starts nothing when there is nothing to check')
it('the timer starts a run only when the last one is over 24 hours old')
it('a file that cannot be saved is logged and the answer still served')
it('real server: reports routes need the key')                        // GET, POST and PUT: 401 without it
it('real server: health and persist answer while the collector crashes, and while it hangs')
```

- [ ] **Step 2:** `npx vitest run server/reports.test.js`. Expected: FAIL.
- [ ] **Step 3: Implement.**
  - Fork with `{ env: {}, execArgv: ['--max-old-space-size=128'] }`, so the process reading foreign pages has neither the key nor the NAS's memory. Save after every message. Set top-level `checkedAt` only when a full run exits with code 0.
  - Full runs: timer and `POST /refresh`. A run for a missing stock or a new address carries only that. Addresses saved during a run wait in a set and start one run when it ends.
  - `startTimer` checks at once and then hourly whether 24 hours have passed; a plain 24-hour timer would drift to almost 48 after a restart.
  - `index.js`: `store.newsSources` starts as `{}` unless it is a plain object; collector path is `process.env.REPORTS_COLLECTOR ?? join(__dirname, 'reportsCollector.js')`; `startTimer()` under `IS_PROD`.
  - An unknown ticker answers `No such stock in any portfolio.`
- [ ] **Step 4:** `npm test`. Expected: all PASS, the 268 existing ones included.
- [ ] **Step 5: Commit** `feat(server): company reports routes and daily run`

### Task 6: Calculations and the shared cases

**Files:** Create `src/utils/companyReports.ts` and `test-fixtures/company-reports/cases.json`. Modify `src/utils/rowDerivation.ts:12` (`isClosedLot` takes `Pick<Position, 'sellPrice' | 'sellDate'>`). Test `src/utils/companyReports.test.ts`.

**Interfaces, produces:**
```ts
type History = [string, number][]                       // ascending; rates are CZK per unit
type PeriodKind = 'annual' | 'quarterly'
type ReportView = 'company' | 'share' | 'slice'
type FigureId = 'revenue' | 'ebit' | 'ebitda' | 'earnings' | 'eps' | 'pe'
  | 'operatingCashFlow' | 'freeCashFlow' | 'netCashFlow' | 'price'
type Gap = 'no-data' | 'no-shares' | 'not-held' | 'no-rate' | 'no-price' | 'loss' | 'doubtful' | 'split'
interface PeriodFigures { currency: string; revenue: number | null; ebit; depreciation; earnings; shares;
  operatingCashFlow; investmentSpending; netCashFlow }  // all number | null
interface CompanyReport { checkedAt: string | null; error: { code: string; at: string } | null
  annual: Record<string, PeriodFigures>; quarterly: Record<string, PeriodFigures> }
interface Cell { value: number | null; gap: Gap | null; raw: number | null }
interface PeriodRow { end: string; currency: string; cells: Record<FigureId, Cell> }
interface CompanyFigures { annual: PeriodRow[]; quarterly: PeriodRow[]           // newest first
  latestYear: PeriodRow | null; peNow: Cell & { basis: 'quarters' | 'year' | null }; lender: boolean }
interface ReportInput { report: CompanyReport; lots: LotDates[]; view: ReportView; czk: boolean; today: string
  rates: Record<string, History>; prices: History; priceCurrency: string | null
  livePrice: number | null; livePriceCurrency: string | null }

type LotDates = Pick<Position, 'quantity' | 'buyDate' | 'sellPrice' | 'sellDate'>
sharesHeldOn(lots: LotDates[], date: string): number
valueOnOrBefore(history: History, date: string, maxAgeDays = 10): number | null
buildCompanyFigures(input: ReportInput): CompanyFigures
periodSlots(rows: PeriodRow[], figure: FigureId, kind: PeriodKind): { label: string; value: number | null }[]
formatAmount(value: number): string
```

- [ ] **Step 1: Write the shared cases.** `cases.json` has `sharesHeld`, `onOrBefore`, `slots`, `amounts` and `build`. Each `build` case is `{ name, input, expect }`, where `expect` maps a path to `{ value }`, `{ gap }` or `{ gap, raw }`. Paths are `annual.<end>.<figure>`, `quarterly.<end>.<figure>`, `latestYear.<figure>`, `latestYear.end`, `peNow`, `peNow.basis` and `lender`.

Base year **B**: EUR, revenue 12000, EBIT 5000, depreciation 500, earnings 4000, shares 1000, operating 4500, investment -1500, net -200. Default input: one year B ending 2025-12-31, no lots, view `company`, own currency, today 2026-06-30.

| `build` case | Input beyond the default | Expected |
|---|---|---|
| calculated figures | | ebitda 5500, freeCashFlow 3000, eps 4, lender false |
| one part missing | depreciation and investment null | ebitda and freeCashFlow `no-data`, ebit 5000 |
| lender | EBIT null in all periods; then EBIT in one quarter only | lender true; then false |
| older share count | view share, year has no count; count 1000 at 2025-06-30, or 2024-12-31, or 2024-12-30 | revenue 12; 12; `no-shares` |
| slice in history | view slice, years B at 2024 and 2025, buy 10 on 2025-03-01 and 5 on 2026-02-01 | 2025 revenue 120, 2024 `not-held`, latestYear 180 |
| CZK at that date | czk, years B at 2024 and 2025, EUR rate 25 on 2025-12-29 only | 2025 revenue 300000, 2024 `no-rate` |
| old rate is not used | czk, EUR rate 25 on 2025-12-20 (11 days) | `no-rate` |
| P/E of a year | price 50 USD on 2025-12-30, USD 20, EUR 25 | price 40, pe 10 |
| P/E without a rate | the same without the USD rate | price and pe `no-rate` |
| P/E of a quarter | quarters 2025-03-31, 06-30, 09-30, 12-31, earnings 1100, shares 1000, price 44 EUR on 2025-12-31 and 2025-09-30, live 44 EUR | 12-31 pe 10, 09-30 pe `no-data`, peNow 10 `quarters` |
| four quarters with a hole | 2024-12-31, 2025-03-31, 06-30, 12-31; live 44 EUR | 12-31 pe `no-data`, peNow 11 `year` |
| stale quarters | four quarters in a row, the last ending 2024-12-31; live 44 EUR | peNow 11 `year` |
| loss | earnings -500, price 40 EUR | eps -0.5, pe `loss` |
| mislabelled year | revenue 2025 12000, 2024 11000, 2023 10000, 2022 140000 | 2022 revenue `doubtful` raw 140000, ebit `doubtful` raw 5000, 2023 revenue 10000 |
| exactly 5 times | revenue 2025 12000, 2024 2400 | 2024 revenue 2400 |
| changed currency | 2025 B in EUR, 2024 revenue 300000 in CZK, EUR 25 at both dates | 2024 revenue 300000 |
| capital increase | view share, shares 1600 in 2025, 1000 in 2024 | 2024 revenue 12 |
| split | view share, shares 2000 in 2025, 1000 in 2024 | 2024 revenue, eps and pe `split` |
| split, whole company | the same, view company | 2024 revenue 12000, eps `split` |
| unfinished newest year | today 2027-01-31, 2026-12-31 holds only shares, 2025 is B | latestYear.end 2025-12-31 |

`sharesHeld`, for 10 bought 2025-03-01, and 5 bought 2025-06-01 and sold 2025-12-31 at price **0**, and 3 bought 2025-06-01 with a sell date but no sell price: 2025-02-28 is 0, 2025-03-01 is 10, 2025-12-30 is 18, 2025-12-31 is 13.
`onOrBefore`, for 24 on 2025-12-20, 25 on 2025-12-29 and 26 on 2026-01-02: 2025-12-19 is null, 2025-12-29 and 2025-12-31 are 25, 2026-01-12 is 26, 2026-01-13 is null.
`slots`: years 2022-12-31, 2024-12-31, 2025-12-31 give labels `2022-12`, ``, `2024-12`, `2025-12`; quarters 2025-03-31 and 2025-12-31 give `2025-03`, ``, ``, `2025-12`. Empty places have value null.
`amounts`: 1234.5 is `1,234.50`, -0.5 is `-0.50`, 250000 is `250,000.00`, 12345678 is `12.35M`, -2500000000 is `-2.50B`, 1200000000000 is `1.20T`.

- [ ] **Step 2: Write the test** that runs every case, with values to 9 decimals. `npx vitest run src/utils/companyReports.test.ts`. Expected: FAIL.
- [ ] **Step 3: Implement.** Rules the cases do not settle alone:
  - Gap order: `doubtful`, `no-data`, `split`, `no-shares`, `not-held`, `loss`, `no-price`, `no-rate`. EPS and P/E are the same in every view.
  - `raw` is the whole-company figure in its own currency, only for `doubtful`, and null for eps, pe and price.
  - Doubtful is checked within each kind, from the newest period back. Periods with no revenue, or zero or less, are neither checked nor compared against. When two periods have different currency codes compare both in CZK at their own dates, and accept the period if a rate is missing.
  - Share counts of both kinds form one timeline. From the newest back, the first change of 1.8 or more marks every period that ends **before the newer** of the two.
  - Latest full year is the newest year with revenue or earnings. `peNow` uses the newest four quarters in a row only if the last one does not end before that year; kept quarters of a company that stopped reporting them would otherwise be used forever.
  - `price` is the price at period end in the period's currency, or CZK. `valueOnOrBefore` is strict: never use `priceAt` or `makeConvertAt`, which reach forward or fall back to today's rate.
- [ ] **Step 4:** `npm test && npm run build`. Expected: PASS and a clean type check.
- [ ] **Step 5: Commit** `feat(web): company report calculations with shared cases`

### Task 7: The tab and its overview

**Files:** Create `src/hooks/useCompanyReports.ts`, `src/components/ReportCell.tsx`, `src/components/ReportsTab.tsx`. Modify `src/components/PortfolioContent.tsx:122-176` and `src/App.css`. Test `tests/ui/reports.spec.ts`.

**Interfaces:**
- Consumes: Task 6; `GET`, `POST` and `PUT /api/reports…` (Task 5) through `proxyFetch`; `fetchFxHistory` and `fxHistCache` from `chartHistory.ts`.
- Produces:
```ts
interface NewsEntry { checkedAt: string | null; error: { code: string; at: string } | null; items: { url: string; title: string; date: string }[] }
interface ReportsAnswer { checkedAt: string | null; running: boolean; companies: Record<string, CompanyReport>; news: Record<string, NewsEntry>; newsSources: Record<string, string> }
useCompanyReports(): { answer: ReportsAnswer | null; status: 'loading' | 'ready' | 'unreachable'; refresh(): Promise<void>; saveNewsSource(ticker: string, address: string): Promise<string | null> }  // null when saved, else the reason
<ReportCell cell={Cell} figure={FigureId} />
<ReportsTab rows={PortfolioRow[]} convert={…} />
```

- [ ] **Step 1: Write the failing tests.** `page.route` answers `/api/persist/**` with one portfolio of invented stocks `AAA.XX` (figures, one doubtful year) and `BBB.XX` (a lender), `CCC.XX` (`no-data`) and one ETF; `/api/reports` with the made-up answer; `/api/yahoo/**` with a fixed rate and price; and aborts everything else under `/api/`.

```ts
for (const vp of VIEWPORTS) test('neither the page nor a cell overflows')   // same checks as layout.spec.ts, on the Reports view
test('the switch is remembered after a reload')                             // localStorage['stock_tracker_view'] === 'reports'
test('gaps are words, never zero')                                          // the BBB.XX EBIT cell reads 'no data'
test('my slice uses the shares held today and says so')
test('a stock without figures is named in one line, and the ETF nowhere')   // 'No company figures: CCC.XX'
test('an unreachable server leaves Positions working')                      // /api/reports 500: message shown, the positions table still opens
test('a portfolio without stocks says so')                                  // 'No stocks in this portfolio.'
test('refresh asks the server and picks up the new figures')                // running true, then false with a new checkedAt
```

- [ ] **Step 2:** `npx playwright test tests/ui/reports.spec.ts`. Expected: FAIL.
- [ ] **Step 3: Implement.**
  - The switch is the first thing `PortfolioContent` renders, using the existing `.pie-group-toggle` and `.pie-group-btn`. Positions stays the default. `AddPositionModal` renders in both views, and all hooks keep running. Wrap `ReportsTab` in `ErrorBoundary`.
  - Rows are those of type `stock`, closed ones included. Live price is the quote itself (`quote.price` in `quote.currency`), or null when there is none; `row.currentPrice` can be a sale, buy or manual price.
  - The header shows when the figures were last checked and a Refresh button. With no company collected yet it reads "Collecting figures for the first time…" while running, else "No figures collected yet."
  - While `running`, ask again every 3 s. A failed request keeps the last answer on screen.
  - Table: `.tax-table` inside `.tax-table-wrap`, columns as in the spec's sketch. "Year to" also shows the currency, such as `Dec 2025 · EUR`. P/E is `peNow`, with its basis in the title. Click or Enter on a company opens its detail.
  - Cell texts: `no data`, `no share count`, `not held`, `no rate`, `no price`, `loss`, `doubtful`, `split?`. The last two carry the full wording from the spec in `title`, with the raw value for `doubtful`. EBITDA, free cash flow and EPS headers have the title "calculated".
  - A lender shows ⓘ beside its cash flow: "For banks and lenders, cash flow mostly shows deposits and loans moving."
  - A company whose last check failed keeps its figures and shows "last checked <date>". One that failed and never had figures goes into "Could not be checked yet: …".
- [ ] **Step 4:** `npx playwright test tests/ui/reports.spec.ts tests/ui/layout.spec.ts && npm run build`. Expected: PASS.
- [ ] **Step 5: Commit** `feat(web): Reports tab with a company overview`

### Task 8: Company detail

**Files:** Create `src/components/CompanyReportDetail.tsx` and `src/utils/reportPrices.ts`. Modify `src/components/ReportsTab.tsx` and `src/App.css`. Test `tests/ui/reports.spec.ts` and `src/utils/reportPrices.test.ts`.

**Interfaces:**
- Consumes: Tasks 6 and 7, `PriceChart`, `fetchYahooHistory`, `yahooHistCurrency`.
- Produces: `loadReportPrices(ticker: string, oldestEnd: string | null, load = fetchYahooHistory): Promise<{ prices: History; currency: string | null }>`.

- [ ] **Step 1: Write the failing tests**

```ts
it('asks only for 5 daily years when that covers every period')     // load called once, with '5y'
it('puts weekly prices in front of the daily ones for older periods')   // also 'max'; only bars before the first daily one; ascending
it('still gives the daily prices when the older ones fail')

test('year and quarter, figure choice, and an empty place for a missing quarter')   // bars drawn = values present; axis has the empty slot
test('a doubtful year is hidden and its raw value is in the title')
test('price chart stays in the trading currency when CZK is picked')
test('headlines open in a new tab without access to this page')     // target _blank, rel contains noopener
test('a refused news address shows the reason')                     // 400: 'This address is not on the public internet.'
test('no headlines gives a link to the page')
```
The overflow test from Task 7 also opens the detail at all five widths.

- [ ] **Step 2:** `npx vitest run src/utils/reportPrices.test.ts; npx playwright test tests/ui/reports.spec.ts`. Expected: the new tests FAIL.
- [ ] **Step 3: Implement.** Load the `dataviz` skill before writing the chart. One Recharts `BarChart` fed by `periodSlots`, `<select>` for the ten figures, Year or Quarter toggle. `PriceChart` gets the currency of the loaded prices as both currencies, and `row.nativeCurrency` only if that is missing. The table has periods as rows, newest first, and all ten figures. The two switches of the overview stay in force. The news address field sits under the headlines with a Save button.
- [ ] **Step 4:** Same commands and `npm run build`. Expected: PASS.
- [ ] **Step 5: Commit** `feat(web): company detail with chart, figures and news`

### Task 9: Real data, documentation, release

**Files:** Modify `CLAUDE.md`.

- [ ] **Step 1: Check on real data.** In the scratch folder, not the repository, write a `data.json` with the stock tickers from the owner's private plan note. Start the server with that `DATA_FILE` and a free `PORT`, call refresh, and wait for `running: false`. Expected: every acceptance figure in the note matches, the mislabelled year comes out `doubtful`, no company is `unreachable`. Then save each news address from the note and compare the headline counts.
- [ ] **Step 2: Look at it** in the browser at 1440 and 360 px against that server: overview, one industrial company, one bank, one half-yearly reporter.
- [ ] **Step 3: Update `CLAUDE.md`:** the tab and its files, the three routes, `reports.json` and `store.newsSources`, `REPORTS_COLLECTOR`, the shared cases in the fixture table, and the source's traps (`period1=0`, browser-like header, `TotalRevenue`, mislabelled currency, `isPublicAddress` kept apart from `isPrivateAddress`).
- [ ] **Step 4:** `npm test`, `npm run build`, `npx playwright test`. Expected: all PASS. `git status` shows no real data and no change to `server/demo-data.json`.
- [ ] **Step 5: Commit** `docs: company reports tab`, then open a pull request. Merging is the owner's step.
- [ ] **Step 6: Release after the merge** with the `deploy` skill and the same container settings. Then save the known news addresses through `PUT /api/reports/news-source` from a shell on the NAS that reads the key itself and prints nothing. Check that the four portfolios are unchanged, a run finishes, and `docker stats` is back at its level from before.
