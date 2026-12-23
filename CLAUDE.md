# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Commands

```bash
npm run dev       # starts Vite (http://localhost:5173) + persist server (port 3001) via concurrently
npm run build     # type-check + production build to dist/
npm run preview   # serve the production build locally
npm start         # runs server/index.js directly (production mode, requires prior npm run build)
npm test          # vitest run — all unit tests, including the web half of the web/Android parity fixture
```

If port 3001 is already in use: `kill $(lsof -ti:3001)`

No linter configured.

Android companion app: see `/android` and the "Android Companion App" section below.

## Auth

`/api/persist/*` (and, in production, `/api/yahoo/*` + `/api/stooq/*`) require an `X-API-Key` header. **In production the server generates its own key on first start** and keeps it in `<backups>/.api-key` (mode 600), never at image build, because the image is public. It is not stored in `data.json`, so restoring a backup cannot bring back a rotated key, and it is never logged.

```bash
docker exec stock-tracker node server/index.js show-key     # print the current key
docker exec stock-tracker node server/index.js rotate-key   # new key, live at once; prints it
```

The key file is read on every request, so a rotation needs no restart, and a key file that vanishes while running refuses everyone rather than opening up. `PERSIST_API_KEY`, if set, wins over the file and `rotate-key` refuses. That is for `npm run dev` (`.env`, see `.env.example`), where `VITE_PERSIST_API_KEY` also inlines the key into the dev bundle. **A browser needs no setup:** the server writes the key into the `index.html` it serves (`window.__STOCK_TRACKER_API_KEY__`, `no-store`), but only to LAN and Tailscale client addresses, under a `Host` no public DNS can claim (private IP, bare name, `.local`, `.ts.net`; this stops DNS rebinding), and never through a proxy (`server/privateAddress.js`, `mayHaveKey`). Any other hostname gets the key prompt. Only phones have the key entered, copied from the 🔑 modal or `show-key`. This means anyone who can reach the port can read the key and the data, so the network is the real boundary, and the key is what stops the page handing itself to a public address. `getApiKey()` (`src/utils/apiKey.ts`) prefers the served key, then one entered in the 🔑 modal (`localStorage['stock_tracker_api_key']`, for a page served without one), then the dev bundle's. A 401 on the portfolio list opens that modal. After a rotation, reload open browser tabs and enter the new key in Android Settings. With no key, `npm run dev` runs without auth and binds to `127.0.0.1` only; production refuses to start if it cannot save a generated key. `GET /api/health` is always unauthenticated.

**Network model: LAN and Tailscale only, deliberately no reverse proxy or HTTPS.** The NAS runs Tailscale as a container and the published port answers on its `tailscale0` address. Tailscale encrypts its own traffic; on the LAN it is plain HTTP. Never add a router port forward or `tailscale funnel`. **Publish on IPv4 only (`-p 0.0.0.0:4000:8080`):** the NAS has global IPv6 addresses, and Docker's IPv6 proxy makes every client look like its private bridge gateway, so a public IPv6 client would be handed the key.

## Docker

```bash
docker compose up -d --build   # local compose run (port 8080, data + backups bind-mounted, log rotation)

docker build -t 59man/stock-tracker:latest .   # no key in the image; each browser is asked once
docker push 59man/stock-tracker:latest

# Run locally on port 4000
docker run -d --name stock-tracker -p 0.0.0.0:4000:8080 \
  -v /absolute/path/to/server/data.json:/app/server/data.json \
  -v /absolute/path/to/backups:/app/server/backups \
  --log-opt max-size=10m --log-opt max-file=3 \
  --restart unless-stopped \
  59man/stock-tracker:latest
```

- Always use an **absolute path** for the volume mount — `~/...` resolves relative to the shell user and often points to a different file.
- All personal files in `server/` are excluded from the image via `.dockerignore` (`server/*.json`, `server/*.bak`, `server/*.pdf`, `server/backups/`) — never weaken these, the directory holds real portfolio data and bank statements. The bind-mounts provide `data.json` and `backups/` at runtime.
- The backups mount is optional but recommended — without it the daily backups and the generated API key stay inside the container and vanish on `docker rm`, so every recreate would need the new key entered everywhere.
- `.env*` is in `.dockerignore`: Vite reads `.env` during `npm run build`, so without that line a build on this machine would inline the key even with no build arg.
- The image has a `HEALTHCHECK` hitting `/api/health` every 60 s; `docker ps` shows healthy/unhealthy.
- In production (`NODE_ENV=production`), Express also serves `dist/` as static files and proxies `/api/yahoo/*` → Yahoo Finance and `/api/stooq/*` → Stooq (replacing the Vite dev proxy). Both use a shared `proxyRequest()` helper with a 15 s AbortController timeout, and both require `X-API-Key` like `/api/persist/*`.

### Update a running container

```bash
docker pull 59man/stock-tracker:latest
docker stop stock-tracker && docker rm stock-tracker
docker run -d --name stock-tracker -p 0.0.0.0:4000:8080 \
  -v /absolute/path/to/server/data.json:/app/server/data.json \
  -v /absolute/path/to/backups:/app/server/backups \
  --log-opt max-size=10m --log-opt max-file=3 \
  --restart unless-stopped \
  59man/stock-tracker:latest
```

## Architecture

**React 18 + Vite + TypeScript** SPA, no routing. `App.tsx` manages global state (portfolios, active portfolio, display currency). Per-portfolio state lives in `PortfolioContent`.

### Data flow

1. `usePortfolios` (`src/hooks/usePortfolios.ts`) — manages the list of `Portfolio { id, name }` objects and `activeId`. Two-phase init. On first load, migrates the legacy single-key `stock_tracker_positions` → `stock_tracker_positions_${defaultId}`. Storage keys: `stock_tracker_portfolios`, `stock_tracker_active_portfolio`.

2. `usePortfolio(portfolioId)` (`src/hooks/usePortfolio.ts`) — owns the positions list for one portfolio. Two-phase init: sync from `localStorage` (instant), then async from server (server wins). Storage key: `stock_tracker_positions_${portfolioId}`. Seed migration: `applyMigration()` checks `SEED_VERSION` (currently `'4'`); bump it and add entries to `SEED_POSITIONS` when new tickers are added.

3. `useFxRates` (`src/hooks/useFxRates.ts`) — fetches 7 FX pairs (USD, EUR, GBP, CHF, JPY, CAD, AUD vs CZK) from Yahoo Finance in parallel on mount. Per-pair fallback to hardcoded defaults if a fetch fails, so one bad pair doesn't wipe the rest. `Rates` type includes all 7 currencies. Exports `convert(amount, from, to)` — converts via CZK as base; all cross-rates go through CZK. Unknown currencies fall back to `?? 1` (treated as CZK) with a once-per-currency `console.warn`.

4. `useQuotes` (`src/hooks/useQuotes.ts`) — fetches live prices. Yahoo Finance v8 proxy first (`/api/yahoo/*`), Stooq CSV fallback (`/api/stooq/*` — also proxied to avoid CORS). Module-level 60 s cache; `inFlight` ref prevents duplicate concurrent requests. A Yahoo 429 sets a shared 120 s cooldown (`yahooCooldownUntil`) so subsequent tickers skip Yahoo instead of hammering it; if all sources fail, a stale cache entry is served instead of throwing. Tickers in `NO_FEED_TICKERS` (`src/data/noFeedTickers.ts`, currently empty — reserved for any ticker with genuinely no feed anywhere) are never fetched at all (quotes, dividends, or chart history) and are manual-priced only; `PortfolioContent` filters them out via `feedTickers`. Tickers in `FUND_PROVIDER_SET` (`src/data/fundProviderTickers.ts` — the three onemarkets LU funds + FIOG.PR, extensible; Android's copy is `FUND_PROVIDER_TICKERS` in `core:model`, fetched directly by `FundQuoteClient`) are auto-fetched through a dedicated server proxy instead of Yahoo/Stooq — see "Auto-fetched prices for onemarkets funds + Fio funds" below. Tickers in `FX_CONVERTED_SET` (XAU, 4GLD.DE, EXUS.DE) fetch a price ticker + FX pair from `FX_CONVERTED_TICKERS` and multiply to produce a CZK value. HTTP 429 is detected and surfaced with a specific error message. For FX-converted tickers, `fetchFxConvertedQuote` uses `range=5d&interval=1d` and computes the previous close via `prevDailyClose()` — the last bar close whose exchange-local date (via `meta.gmtoffset`) differs from the latest bar's date. This is needed because with `range=5d` Yahoo returns `meta.previousClose = null` and `meta.chartPreviousClose` = the close *before the 5d window* (~a week old), and FX pairs append an extra live bar for today so a naive "penultimate bar" is wrong too. Fallback chain: `prevDailyClose → previousClose → regularMarketPrice`. `Quote.currency` is Yahoo's `meta.currency` (`GBp` normalised to GBP with price/change ÷ 100); the Stooq fallback guesses currency from the ticker suffix (`.PR`/`.CZ` → CZK, `.VI`/`.AS`/`.DE` → EUR, `.T` → JPY, else USD). **Quote prices can be in a different currency than the position's lots** (e.g. `8306.T` quotes JPY, lots bought in EUR) — `PortfolioContent` converts quote price and change into row currency via `convert()`; never use `quote.price` against lot amounts directly.

5. `useDividends` (`src/hooks/useDividends.ts`) — fetches dividend events from Yahoo Finance (`yahooDividendQuery()`, see "Yahoo chart query windows" below). Module-level cache (only on success — errors are not cached, allowing retry). `DIVIDEND_TICKER_ALIASES` maps renamed tickers (e.g. `CZG.PR → COLT.PR` — Yahoo delisted `CZG.PR` and moved all data, including dividends, to `COLT.PR`). Each `DividendEvent` carries `currency` (Yahoo `meta.currency`, GBp → GBP ÷ 100) — per-share amounts are in the ticker's native currency, and all consumers (row income, IRR flows, dividend panel, PnL chart) convert via `div.currency ?? lotCurrency`.

6. `useManualPrices(portfolioId)` (`src/hooks/useManualPrices.ts`) — stores per-unit prices for funds with no live feed. Same two-phase init + dual-persist pattern as `usePortfolio`. Storage key: `stock_tracker_manual_prices_${portfolioId}`. Stored as `{ [TICKER]: { price, updatedAt } }`. `price` is per-unit (total value ÷ quantity entered by user).

7. `useManualDividendTaxes(portfolioId)` (`src/hooks/useManualDividendTaxes.ts`) — stores per-event dividend tax overrides. Storage key: `stock_tracker_div_tax_${portfolioId}`. Type: `Record<string, number>` where key = `TICKER::YYYY-MM-DD`. Same two-phase init + dual-persist pattern. Exports `{ taxOverrides, setDivTax, clearDivTax }`.

8. `PortfolioContent` (`src/components/PortfolioContent.tsx`) — extracted from App.tsx; mounts once per portfolio (via `key={portfolioId}`). Runs hooks 2, 4, 5, 6, 7 above and derives `PortfolioRow[]` via `useMemo`, merging lots with quotes, manual prices, and dividends. Renders `PortfolioTable`, `PortfolioPnLChart`, `PortfolioPieCharts`, and `AddPositionModal`. `App.tsx` passes `displayCurrency` + `convert` down as props.

### Today's change (`src/utils/dailyChange.ts` + `core/calc/DailyChange.kt`)

**"Today" means midnight in the user's own time zone, not the exchange's previous close.** One pure function, written twice against an identical test table — if you change a case in one, change it in the other, that pairing is the only thing keeping the apps in agreement.

```
todaysChange = qty × (price_now × fx_now − anchorPrice × anchorFx)
```

The headline **includes the currency's own move**, so it describes what the position is worth in the display currency; the broker-style price-only figure is shown as a sub-line whenever the two differ.

**A closed market reports exactly `0.00`, deliberately** — on a Saturday a US holding shows zero, not Friday's move. Because that is indistinguishable from a broken feed, the UI always annotates it: `closed · last traded Fri`. `method` is about whether the **instrument** traded, not whether FX moved, so a flat-priced foreign holding still gets the note.

If no anchor resolves, the row falls back to the old previous-close figure and is marked `prev. close` — a silent zero would quietly under-report the portfolio total.

**Anchor resolution** (`src/utils/anchorResolution.ts`, `core/calc/AnchorResolution.kt`, fetched by `useDailyAnchors` / `AnchorClient`), three steps:

1. `meta.regularMarketTime <= localMidnight` → nothing traded today → anchor is the current price, **no further request**. This is the common case: every weekend, every morning before the open.
2. Otherwise daily bars (`range=5d&interval=1d`): the close of the last session that *ended* before local midnight. A daily bar is stamped at its session **open**, so the session length is what turns it into an end.
3. Only if a session was in progress at local midnight — always for crypto — 5-minute bars (`range=2d&interval=5m`), ~150–400 bars. `needsIntraday` must also check the daily bars: `currentTradingPeriod` is only the *latest* session, so BTC's rolls over at 00:00 UTC and from 01:00 in Prague it starts after local midnight, which read as "no session at midnight" and anchored on an older daily close.

FX anchors go through CZK, exactly as `convert()` does (`from→CZK / to→CZK`), using the same three steps. The direct pair (`JPYUSD=X`) disagrees with the cross by about 0.1 %, which a closed market showed as a move. Below `1e-6` a change is reported as exactly zero, so float dust cannot read as `-$0.00`.

An anchor is fixed for a local day, so it is fetched **once per ticker per day**: module-level cache on the web, the `daily_anchors` Room table (`MIGRATION_2_3`) on Android. Only a **404** is cached as a null anchor (the ticker does not exist on Yahoo); a 429, 5xx, dead network or **coroutine cancellation** is never cached and is retried (web after 60 s, Android on the next refresh) — caching those once pinned rows to the fallback until midnight. Pence-quoted (`GBp`) anchors are scaled to GBP like the live quote.

> **Gotchas, all found by running it against the real portfolio rather than fixtures.** Fund-provider tickers do not exist on Yahoo — asking produced three 404s each per load; skip them. FX-converted tickers name **themselves** as their own price ticker, so expanding them recurses forever, and the swallowed exception left 4GLD.DE and EXUS.DE permanently on the fallback. `FX_CONVERTED_TICKERS` stores **pre-encoded** symbols, so `encodeURIComponent` on top yields `EURCZK%253DX` and 404s — the web encoder decodes first to stay idempotent.

Local midnight is computed by **formatting in the zone**, never by adding a fixed offset: the offset changes at a DST boundary.

Web zone setting: header `<select>`, per-browser (`localStorage['stock_tracker_timezone']`), defaulting to the browser's zone, deliberately **not** synced to Android's own setting.

### Shared calc + parity fixture (`test-fixtures/`)

Every number both apps show is one pure function written twice — TS in `src/utils/`, Kotlin in `android/core/calc/` — and pinned by a shared JSON case table that **both** test suites read:

| Fixture | Web | Android |
|---|---|---|
| `parity/` — full row + portfolio figures, sort orders, in CZK/USD/EUR | `rowDerivation.ts` (`deriveRow`, `computePortfolioIrr`), `rowSorting.ts` (`portfolioDailyChange`, `sortRowsForDisplay`) — `parity.test.ts` | `RowDerivation.kt`, `PortfolioSummary.kt`, `RowSorting.kt` — `ParityTest.kt` |
| `type-filter/` | `typeFilter.ts` | `TypeFilter.kt` |
| `tax/` — Czech 3-year time test | `taxTest.ts` | `TaxTest.kt` |
| `benchmark/` — cash-flow-matched (PME) line | `benchmark.ts` | `Benchmark.kt` |
| `forecast/` — next-12-months dividends | `dividendForecast.ts` | `DividendForecast.kt` |
| `company-reports/` — company figures per year and quarter, P/E, gaps, CZK | `companyReports.ts` | `CompanyReports.kt` — `CompanyReportsTest.kt` |

`parity/expected.json` is generated by the web (`npx vitest run -u parity`) and asserted by Android to 0.01 — **read the diff by hand before committing a regenerated golden**. `parity/README.md` lists the bugs this found. Rules that must stay identical: a lot is sold iff `sellPrice != null && sellDate` (a sell price of 0 still counts); portfolio today's change sums `dailyChangeDisplay` (already display currency), never the legacy `dailyChange`; portfolio IRR ignores closed rows whose own IRR is null.

`src/utils/chartHistory.ts` holds the Yahoo history/FX helpers (`fetchYahooHistory`, `fetchFxHistory` + session `fxHistCache`, `priceAt`, `makeConvertAt`) shared by `PortfolioPnLChart` and `TaxPanel`; Android's equivalent `makeConvertAt` is in `ChartMath.kt`.

**Features built on these** (web ↔ Android): chart type-filter chips (chart only, never refetches; `localStorage['chart_types_portfolio']` / DataStore `chart_types`), benchmark overlay vs MSCI World (`URTH`) / S&P 500 (`^GSPC`, always fetched full-window; `chart_benchmark_portfolio` / `chart_benchmark`), Czech tax panel + per-lot badges (`TaxPanel`/`TaxBadge` ↔ `TaxCard`/lot card), dividend forecast (`Est. Dividends 12m` card + `DividendCalendar` ↔ `DividendForecastCard`). Tax and forecast are labelled estimates.

### UI layout tests (web)

`npm run test:ui` runs Playwright (`tests/ui/layout.spec.ts`) at 360/390/640/960/1440 px, asserting no horizontal page overflow and no clipped cells. It serves an invented dataset through the `DATA_FILE` env override on the persist server (`server/demo-data.json`), so runs are deterministic and never touch real data — the backup folder (`<DATA_FILE>.backups`) and the `.bak` path derive from `DATA_FILE`, so a demo run cannot write beside `data.json` either. A run does append device heartbeats to `server/demo-data.json`; discard that diff. `tests/ui/persistence.spec.ts` mocks the persist API in the browser and pins what the web app writes when the server is empty or failing. `server/persistence.test.js` (plain `npm test`) runs the real server against temp files.

### Storage layer (`src/utils/storage.ts`)

`getItem(key)` / `setItem(key, value)` — async wrapper around the persist server with `localStorage` fallback. `setItem` logs a warning if the server returns a non-OK status.

**Hooks save through `saveMerged(key, json, sync, apply)`**: re-read the key, three-way merge (`mergeJson`, base = what the server last held, records by `id` or map key, the local edit wins a same-record clash since nobody can be asked at that moment), POST, then show the result. So a stale tab keeps what another device wrote. Every read returns `version` (a SHA-1 of the value, so nothing extra is stored; `''` for an absent key) and a client that sends it back as `baseVersion` gets `409` if the key moved on, then merges again. A client sending no version still saves as before, so an old APK or tab keeps working. App header banners show unsaved keys and records also changed elsewhere (`getSyncStatus`). A failed save stores its base in `localStorage['stock_tracker_unsynced_base:<key>']`, retries every 30 s, and a load with that base present keeps the local copy and merges it rather than taking the server's, so an edit during an outage survives a reload.

- `GET /api/persist/:key` → `{ value: string | null }`
- `POST /api/persist/:key` body `{ value: string }` → `{ ok: true }`

The Express server (`server/index.js`) maintains an **in-memory store** loaded from `server/data.json` at startup. Writes are debounced (500 ms), and `POST /api/persist/:key` answers only after its flush: `{ok:true}` means on disk, `507` means it could not be saved (the flush retries every 30 s). Written **in place** with a `.bak` copy before each write (not tmp + rename: `data.json` is often a single-file bind mount, where a rename fails with `EBUSY`). The first flush of each day also writes a dated copy to `server/backups/data-YYYY-MM-DD.json` (last 7 kept, older pruned). All server events (portfolio create/rename/delete, proxy failures, flush errors) are logged to stdout with ISO timestamps — visible via `docker logs`. `SIGINT`/`SIGTERM` flush only if a write is pending, so a restart keeps `.bak` as a real rollback copy.

**A lost `data.json` never becomes an empty store**, because clients would read that as "no data". An unreadable file restores from `.bak`, then the newest usable dated backup, keeping the bad file as `data.json.corrupt-<ts>`; with nothing usable the server **refuses to start** — under `--restart unless-stopped` that is a restart loop with the reason in `docker logs`. A missing file, or one without `stock_tracker_portfolios`, restores from the first backup that has that key. Only with no such backup is it a first run.

**Empty-server rules for clients**: no client ever removes a key, so an absent key means the server lost it, not that everything was deleted. Android's push treats it as "no remote change" and restores the key; an explicit `[]` is still a real delete. On the web, `readItem` separates "server has no such key" from "read failed": after a failed read nothing is written until the user edits, and with no local copy the portfolio list stays on the loading state and retries. `saveMerged` skips the POST when state equals what the server holds, so loading never writes back. A server that lost its data *and* every backup, plus a brand-new browser, still looks like a first run and creates the default portfolio; Android's portfolio-list pull then sees a list sharing nothing with its last sync, keeps local and unites both on the next push (`mergeWhenRemoteIsUnrelated`). In dev, Vite proxies `/api/persist/*` → `http://localhost:3001`. In production/Docker, Express handles both the API and static file serving on a single port.

**Storage key schema:**
- `stock_tracker_portfolios` — JSON array of `{ id, name }` objects
- `stock_tracker_active_portfolio` — active portfolio ID string
- `stock_tracker_positions_${id}` — JSON array of `Position[]` for each portfolio
- `stock_tracker_manual_prices_${id}` — manual price store for each portfolio
- `stock_tracker_div_tax_${id}` — dividend tax overrides for each portfolio

### Device registry (`/api/devices/*`)

Separate from the generic `/api/persist/:key` store — see `docs/superpowers/specs/2026-08-29-device-registry-design.md` for full design rationale. Descriptive metadata only (device id, label, platform, first/last-seen), not an auth boundary — every device still shares the one `X-API-Key`. Server keeps it in `store.devices` (same in-memory store + flush/backup machinery as everything else, just a typed array instead of an opaque client-authored blob), with dedicated routes doing real server-side upsert/delete rather than a client read-modify-write:

- `POST /api/devices/heartbeat` `{id, label?, platform: 'web'|'android'}` — creates on first sight, else only bumps `lastSeen` (never overwrites an existing label, so a user rename survives the client's next heartbeat)
- `GET /api/devices` — list, sorted by `lastSeen` desc
- `PATCH /api/devices/:id` `{label}` — rename
- `DELETE /api/devices/:id` — remove, idempotent (200 even if already gone)

**Web**: `useDeviceRegistry` hook (heartbeats on mount + every 5 min, id in `localStorage['stock_tracker_device_id']`) + `DeviceListModal`, opened via a 📶 header button next to the 🔑 API-key button. **Android**: device id + label live in the Settings `DataStore` (`SettingsRepository.getOrCreateDeviceId()`); `DeviceRegistry` (`core/data`) heartbeats piggyback on `SyncCoordinator.pullPortfolioList()`'s existing cadence; Settings' **Disconnect** button best-effort unregisters this device, then clears the stored Server URL/API key (which is what actually stops syncing) and the stored device id (so a future reconnect registers fresh, not resurrecting the old `firstSeen`).

> **Gotcha · kotlinx.serialization silently drops fields at their default value.** `PersistJson` (`core/network/PersistKeys.kt`) doesn't set `encodeDefaults`, so a Retrofit `@Body` data class field left at its Kotlin default is omitted from the JSON entirely — bit `DeviceHeartbeatBody.platform` once (`= "android"` default meant the field vanished from the wire body, and the server's manual `platform !== 'web' && platform !== 'android'` check 400'd on the missing field). Fixed by making it a required constructor param with no default. `DeviceApiTest.kt`'s wire-bytes assertion (MockWebServer, same pattern as `PersistApiTest.kt`) is what would have caught it — prefer that pattern over type-only tests for any new persist/device API body.

### Company reports (`Reports` view)

A `Positions | Reports` switch under the portfolio tabs (`localStorage['stock_tracker_view']`) opens company figures and headlines for every `stock` in the portfolio. Design: `docs/superpowers/specs/2026-12-23-company-reports-tab-design.md`. **Nobody ever types a company figure in**: a value the source does not give stays a named gap (`no data`, `not held`, `no rate`, `no price`, `loss`, `doubtful`, `split?`), never zero or a guess.

**Server.** `server/reports.js` forks `server/reportsCollector.js` once a day (production only), on Refresh, and when `GET /api/reports` meets a stock with no entry (at most every 10 minutes). The child gets no environment, 128 MB and 5 minutes, because it reads foreign pages; it sends each result by message and exits, so a killed run keeps what it sent. The server holds only facts about companies; everything that depends on the owner's shares is calculated in the client.

- `GET /api/reports` answers `{version, checkedAt, companies, news, newsSources, running}`; clients poll every 3 s while `running`
- `POST /api/reports/refresh` answers 202, also when a run is already going
- `PUT /api/reports/news-source` `{ticker, address}` sets a company's news page and reads it at once; an empty address removes it, a refused one answers 400 with the reason

All three need `X-API-Key`. Results live in `<backups>/reports.json` (`.bak` and `.corrupt-<ts>` like `data.json`, but written by rename, since the folder is the mount). The merge never deletes a period and an empty value never erases a stored one, unless the period's currency changed: the source keeps only 4 years and about 5 quarters, so this file is the only long history. It is kept by ticker, so renaming a ticker in edit mode starts a new history and leaves the old one, and the news address, unseen under the old name. News addresses are in `store.newsSources`, so they are in the daily backup. They reveal holdings: never put them, or real tickers' figures, into this public repo. `REPORTS_COLLECTOR` replaces the collector script in tests.

**The figures source** is Yahoo's `fundamentals-timeseries` (`server/reportsSource.js`). It has traps, all found on real tickers:
- A browser-like `User-Agent` gets 429 on every request, so this does not go through `/api/yahoo`; the client is called `stock-tracker`.
- `period1=0` returns nothing. `TotalRevenue`, `EBITDA` and EPS come back empty: use `OperatingRevenue`, EBIT plus `ReconciledDepreciation`, and earnings over `OrdinarySharesNumber`, and call the results calculated.
- `FreeCashFlow` is unreliable, so it is operating cash flow plus `CapitalExpenditure` (which is negative).
- Banks and insurers have no EBIT or EBITDA. Some half-yearly reporters send only share counts per quarter (`currency: null`), which the detail leaves out.
- A year can carry the wrong currency label. Revenue more than 5 times off the next newer period is shown as `doubtful` with the raw value in the note.
- **Known limit:** after a real split, until the source reports the new share count, P/E, per share and my slice are off by the split factor and nothing marks it. A jump of 1.8 or more in the count is marked `split?`; a 3-for-2 split is not caught.

**News** (`server/publicFetch.js`, `server/newsParser.js`) comes from the companies' own sites. The owner types the address, so `fetchPublic` allows public addresses only, checked in the lookup the connection itself uses and again on every redirect. `isPublicAddress` is kept apart from `isPrivateAddress`: the second decides who gets the API key, and widening it would hand the key to more clients. A global IPv6 address counts as public; that is safe only while the container has no IPv6. A page's dates are read from one place for the whole page (in the link, before it, or after it), and a page with no clear winner gives no headlines rather than wrong dates. A page that refuses is left alone for a day and never tricked with another client name. `parseNews` builds addresses only for the newest 100 headlines and drops those over 2000 characters: one address per link would let a hostile page use up the collector's memory and stop the figures too. If a site shows its feed only behind a button, enter the feed's own address.

**Web.** `useCompanyReports` (loading, polling), `ReportsTab` (overview), `CompanyReportDetail` (one company: bar chart, `PriceChart`, all periods, news and its address), `ReportCell` (value or named gap), `reportPrices.ts` (daily closes for 5 years, weekly before that, dated at the week's end). The rules are all in `src/utils/companyReports.ts`. P/E uses the live quote only, never a sale, buy or manual price, over the newest four quarters in a row, else the latest year (marked `latest year`). In CZK a period is converted at the rate of its own end date. Bars of different currencies never share an axis. Column groups have their own colours (`--report-results`, `--report-price`, `--report-cash`) and visible column lines, only inside `.reports-view`.

**Android.** A `Reports` bottom tab and a `reportDetail/{ticker}` route (no bottom bar). `CompanyReportsRepository` (`core/data`) and `ReportsApi` (`core/network`) read the server only, never the figures source. `CompanyReportsViewModel` is the activity's (`by viewModels()`, created when the tab is first used) and shared by `CompanyReportsScreen` and `CompanyReportDetailScreen`; rules in `core:calc/CompanyReports.kt`. The last answer is kept in `filesDir/company-reports.json`, tied to the server address, with no database change; it is read first and fetched again after an hour. States: `NO_SERVER` ("Set your server address in Settings to see company reports."), `KEY_REFUSED` ("The server refused the API key. Check it in Settings."), `SERVER_TOO_OLD` ("Your server needs an update to show company reports."), `UNREACHABLE` ("Server not reachable.", plus the date of the kept figures), and `OK`. **A server that is too old answers 200 with the web app's page**, so anything but JSON with a `companies` key is not an answer. While the server collects, the phone reads again every 3 s; the view model counts open screens (`open()`/`close()`, the detail opens before the overview closes) and stops with the last one. Sold stocks still get a quote, for P/E.

### Key types (`src/types/index.ts`)

- `Position` — a single purchase lot: ticker, name, type (`stock|etf|fund|commodity|crypto`), quantity, buyPrice, buyDate, currency; **optional** `broker?: string`, `isin?: string`, `sellPrice?: number`, and `sellDate?: string`
- `Quote` — live price response: price, change, changePercent, currency, name
- `PortfolioRow` — one row per ticker; all aggregated fields plus `positions: Position[]`, `priceIsManual: boolean`, `manualPriceDate?: string`, `irr: number | null`, **`isClosed: boolean`**, **`dailyChange: number`** (absolute daily P&L change = `quote.change × openQty`), `totalQuantity` (every share ever bought) vs **`openQuantity`** (shares still held — the Qty column, its sort and manual-price entry use this one)

### Closed position logic (`PortfolioContent.tsx` rows useMemo)

```
openLots  = lots where sellPrice/sellDate are absent
closedLots = lots where both sellPrice and sellDate are present
isClosed   = openLots.length === 0

currentValue  = currentPrice × openQty          (0 for fully closed)
realizedPnl   = Σ (sellPrice − buyPrice) × qty  for closedLots
unrealizedPnl = (currentPrice − avgBuyOpen) × openQty
pricePnl      = realizedPnl + unrealizedPnl

IRR cash flows: buy outflows, sell inflows (on sellDate), dividend inflows
(dividends are excluded for a lot if the ex-date falls after the lot was sold),
terminal value of open lots today. Portfolio-level IRR converts all cash flows
to `displayCurrency` via `convert()` so mixed-currency portfolios are handled correctly.
```

Fully-closed tickers are hidden by default in `PortfolioTable` — toggled by a **"Show closed (N)"** button. Closed rows dim to 55 % opacity with a grey **SOLD** badge. The expanded lot mini-table conditionally adds Sell Date / Sell Price columns.

### Components

- `PortfolioContent` — per-portfolio state container; mounts fresh on portfolio switch via `key`; owns all hooks and row computation; renders PortfolioTable + PortfolioPnLChart + PortfolioPieCharts + AddPositionModal.
- `PortfolioPieCharts` (`src/components/PortfolioPieCharts.tsx`) — three donut charts rendered below the P&L line chart: **Cost Basis**, **Current Value**, and **Total Return incl. Dividends**. Props: `rows: PortfolioRow[]`, `displayCurrency`, `convert`. A **By Type / By Ticker** toggle (state: `GroupBy`) aggregates slices by asset class or by individual ticker. Type colours are fixed (`stock` blue, `etf` green, `fund` purple, `commodity` gold); ticker colours cycle through a 15-entry palette with stable assignment per ticker index. Negative total-return entries are excluded from the Total Return chart (a group whose net return is a loss simply doesn't appear). Zero-value slices are always filtered out before rendering. Uses Recharts `PieChart` + `Pie` + `Cell` + `Tooltip` + `Legend` + `ResponsiveContainer`; three charts collapse from 3-column to 1-column at ≤ 960 px.
- `PortfolioTable` — 17-column aggregated position table (expand btn + 15 data cols + actions). Props include `showClosed` / `onToggleClosed`, `displayCurrency`, `convert`, `onSellPositions`, `onUpdatePosition`, `dividendsByTicker`, `taxOverrides`, `onSetDivTax`, `onClearDivTax`. Each row has a `▶` expand button that reveals individual-lots mini-table, dividend event panel with editable tax rates, and `PriceChart`. **Dividend panel Gross/Net columns** are converted to `displayCurrency` via `cv()` (same as all other monetary cells) — `fmt(cv(gross, r.currency), displayCurrency)` — so they always show in the active display currency, not the native asset currency. Sell buttons on main rows and individual open lots open `SellPositionModal`. Manual price editing (Set / M badge / ×) lives in the Cur. Value cell. Delete buttons show a confirmation modal before removing. Toolbar has ↓ Export (JSON download) and **✎ Edit / ✓ Done** toggle for edit mode. Summary section uses a CSS grid of 8 `.summary-card` elements (8 columns, 4 below 1200 px — `layout.spec.ts` fails if a row ends short). Row fragments use `<Fragment key={r.ticker}>`.

  **Edit mode** (toolbar toggle): the Ticker cell expands into a block with an editable ticker input, a **▶ Test** button (live Yahoo fetch bypassing the 60 s cache — shows price + currency on success, HTTP status / error on failure), an ISIN input (stored as `isin` on all lots of the ticker), and a **⟲** lookup button (Yahoo search to resolve ticker+name from an ISIN). The Name cell becomes an editable input. The Type badge becomes a `<select>`. In the expanded lot view, each lot shows a **✎** button that replaces the row with inline inputs for: Buy Date, Qty, Buy Price + Currency mini-select, Broker, and (for sold lots) Sell Date + Sell Price. Committing calls `onUpdatePosition(id, updates)` from `PortfolioContent` → `usePortfolio`. In view mode, if a position has an `isin` stored it is shown below the name as a small monospace `.isin-display` label.

  **Column config**: `COLUMN_DEFS` now has a `hideBelow?: number` field per column. `loadColConfig()` uses `window.innerWidth` to set responsive defaults on first visit (no stored config). Column visibility is JS-only — the CSS breakpoints no longer hide columns by class. The column panel opens as a bottom sheet on ≤ 640 px screens (`.col-panel-backdrop` + fixed positioning).
- `SellPositionModal` — enter sell date + sell price for one ticker's open lots; shows a live P&L preview; calls `onSellPositions(ids, sellPrice, sellDate)`.
- `ImportModal` — shows file summary (position count, open/closed breakdown, up to 8 tickers); radio to import into a new portfolio (name pre-filled from filename, strips `.json`/`.xlsx`/`.pdf`/`.csv`) or append to current; calls `onConfirm(mode, newPortfolioName?, currencyOverride?)`. When the parse result has `currencyUncertain` (XTB file without a `EUR_`/`CZK_` filename prefix), shows an account-currency `<select>` and passes the choice as `currencyOverride`, which `App.handleImportConfirm` stamps onto every imported position.
- `ColumnMappingModal` — generic column-mapping wizard shown for unknown tabular files (`NeedsMapping` result from `parseFile`). Props: `fileName`, `rows`, `onConfirm(mapping, defaults)`, `onClose`. Shows preview table (first 3 data rows), 10 column dropdowns (4 required, 6 optional), skip-rows control, default currency/broker inputs. `autoDetectMapping` pre-fills dropdowns. Import button disabled until all required fields are mapped.
- `AddPositionModal` — controlled form; calls `onAdd` / `onClose`. On ticker blur, fetches `/api/yahoo/v1/finance/search?q=…` and auto-fills the **Ticker** field (with `hit.symbol`), the Name field, and the **Type** dropdown (via `mapType()`, exported from `src/utils/yahooLookup.ts` — `ETF`/`MUTUALFUND`/`COMMODITY`/`CRYPTOCURRENCY` → `etf`/`fund`/`commodity`/`crypto`, else `stock`). This means entering an ISIN or a crypto ticker like `BTC-USD` resolves to the correct ticker symbol and type so price fetching works immediately with no manual dropdown pick. The Buy Price field has a **/ share | total** toggle — in total mode the entered amount is divided by quantity on submit (a live "= X / share" hint shows the computed per-unit price). Has a "Closed position" checkbox that reveals Sell Date + Sell Price fields. Has a **Broker / Platform** field with a datalist (XTB, Revolut, IBKR, Fio banka, Degiro, Trading 212).
- `PriceChart` — self-contained; fetches history from Yahoo Finance proxy with range selector (1M–All); handles FX conversion for EUR/USD assets via `FX_CONVERTED_TICKERS` (imported from `src/data/fxConvertedTickers.ts`); respects `displayCurrency` prop (converts chart values via `convert`); selected range persisted to `localStorage` key `chart_range_price`.
- `PortfolioPnLChart` — portfolio total return chart (price P&L + net dividends) in the selected display currency. Fetches per-ticker daily history; uses `FX_CONVERTED_TICKERS` from `src/data/fxConvertedTickers.ts`; builds synthetic history for manual-priced tickers from buy-date price anchors + the manual price anchored at its `updatedAt` date (forward-filled by the step-lookup `priceAt`; anchoring at "today" would fake a one-day jump on the final bar); selected range persisted to `localStorage` key `chart_range_portfolio`. Accepts optional `taxOverrides` and `quotes` props. **History currency**: each ticker's history is in Yahoo's `meta.currency` (GBp → GBP ÷ 100), cached in the module-level `yahooHistCurrency` map filled during fetch; `histCurrency()` reads it (FX-converted tickers → CZK, fallback lot currency). **Historical FX**: `CUR→CZK` daily FX histories (`yahooFxHistoryQuery()`, module-level `fxHistCache`, fetched once per currency per session — USD/EUR always + every lot/history currency) let `convertAt(amount, from, to, date)` convert each chart point at that date's rate: buy cost at buy date, realized gains at sell date, dividends at ex-date, open value at each bar's date. Falls back to spot `convert()` when a rate is missing. **Live-price injection**: on weekdays, injects `quotes.get(ticker.toUpperCase()).price` as today's final history bar in `effectiveHistories`, ensuring the chart's last data point matches the table's live intraday total return instead of lagging at yesterday's close. Skipped on weekends (no phantom non-trading-day bars), when the price is invalid (`> 0 && isFinite`), or when the quote currency mismatches the history currency (rare Stooq fallback during a Yahoo cooldown). **Y-axis formatter**: values ≥ 1 000 display as `X.Xk` (1 decimal, trailing `.0` stripped) so tight ranges like 2 700–3 100 show distinct labels (`2.7k`, `3.1k`) instead of all rounding to `3k`; values < 1 000 show as `parseFloat(v.toFixed(2)).toString()` to avoid float noise. A header toggle switches between **Total Return** (existing price P&L + dividends area chart) and **Portfolio Value** (two-line chart: Cost Basis vs. Current Value of currently-open lots — both drop to 0 for a lot once sold, so this is capital-at-risk, not lifetime-invested capital); selected view persisted to `localStorage` key `chart_view_portfolio`. Cost Basis converts at each lot's buy-date FX rate (frozen). Current Value is *not* an independent price(date)×qty conversion — it's Cost Basis plus that lot's Total Return price gain (the same `lotPricePnl` value added to the Total Return line), so `Current Value − Cost Basis` always equals Total Return's price P&L exactly, for every lot at every date. A naive independent conversion would silently include currency-translation gain/loss (buy-date rate vs. the date's own rate) that Total Return's price P&L does not, making the two views disagree on a foreign-currency lot whose native price never moved. When a lot has no available price (fetch failure or unset manual price), it is valued at cost in the Current Value line rather than dropped, so Cost Basis and Current Value never silently diverge from a missing feed.
- `ErrorBoundary` (`src/components/ErrorBoundary.tsx`) — React class component; wraps `<App />` in `src/main.tsx`. Catches render-phase errors, logs to console, shows an inline error + Retry button. Accepts optional `fallback` prop for custom error UI.
- `ApiKeyModal` (`src/components/ApiKeyModal.tsx`) — opened via a 🔑 header button; shows the key (masked by default, Show/Copy) so it can be pasted into the Android app's Settings → API Key field. The entry form appears only when the page came without a key. It cannot rotate the key; that is `rotate-key` on the server (see Auth).

### FX conversion pattern

**Display currency** (`useFxRates` → `convert`): a single `convert(amount, from, to)` function is passed as a prop from `App.tsx` through `PortfolioContent` to all table and chart components. All monetary values in the UI are passed through `convert(value, nativeCurrency, displayCurrency)` before display. The native currency of each row is `row.currency` (the currency field of its first lot).

**Asset-level FX** (fetching CZK prices for foreign assets): single source of truth in `src/data/fxConvertedTickers.ts`. Exports `FX_CONVERTED_TICKERS` (Record) and `FX_CONVERTED_SET` (Set). All three consumers import from this file:
- `useQuotes.ts` — live quote fetch + FX multiplication
- `PriceChart.tsx` — single-ticker history
- `PortfolioPnLChart.tsx` — portfolio history

**When adding a new foreign-currency asset:** add one entry to `FX_CONVERTED_TICKERS` in `src/data/fxConvertedTickers.ts` only — all three consumers pick it up automatically.

### Import parsing

**`src/utils/importParser.ts`** — dispatcher and shared types:
- `ParseResult { valid, skipped, dividendTaxOverrides?, manualPrices? }` — success result
- `NeedsMapping { type: 'needs-mapping'; rows: unknown[][] }` — returned for unknown tabular formats
- `ParseFileResult = ParseResult | NeedsMapping`
- `ColumnMapping` — 10 optional column indices (ticker, date, quantity, buyPrice, name, isin, currency, broker, sellDate, sellPrice)
- `MappingDefaults { currency, broker, skipRows }`
- `parseFile(file)` — dispatcher: PDF→`parsePdf`, XTB XLSX→`parseXtbXlsx`, T212→`parseT212`, Degiro→`parseDegiro`, unknown tabular→`{ type:'needs-mapping', rows }`, other→`parsePositionsFromJson`
- `parseWithMapping(rows, mapping, defaults)` — extracts columns by index, calls `batchTickers` for type enrichment
- `autoDetectMapping(header)` — keyword-matches header names (multilingual) to pre-fill the wizard
- `parsePositionsFromJson(raw)` — handles three JSON formats: `Position[]` array, `{ stock_tracker_positions: "..." }`, multi-portfolio `{ stock_tracker_positions_uuid: "..." }`

**`src/utils/yahooLookup.ts`** — shared Yahoo Finance ISIN/ticker → type lookup used by all parsers:
- `batchIsins(isins)` / `batchTickers(tickers)` → `Record<string, { ticker, type }>`
- Maps `quoteType`: `ETF→'etf'`, `MUTUALFUND→'fund'`, `COMMODITY→'commodity'`, else `'stock'`

**`src/utils/fifoMatcher.ts`** — FIFO lot matching:
- `RawLot { ticker, name, qty, price, date, currency, broker, isin?, type, isSell }` — intermediate struct
- `applyFifo(lots, onUnmatchedSell?)` — groups by ticker, sorts chronologically, consumes sells from the oldest buys dated on or before them; partial sells split a lot; returns `Position[]`. Sell quantity it cannot match goes to the callback, and parsers count it as skipped

**`src/utils/dedupe.ts`** / `Dedupe.kt` — `planImport(existing, incoming)` merges a statement into a portfolio by matching shares of the same buy (ticker, buy date, price, broker), so a re-import or an overlapping statement counts nothing twice, and a newer statement's sale closes the open shares. Same test table on both sides.

`parseBrokerNumber` (`csvParser.ts` / `CsvParsers.kt`) reads every broker number: `1,234.56`, `1.234,56`, `150,25`, and `1,000` as a thousand, unless `usesCommaDecimals` finds proof elsewhere in the wizard's columns (`150,25`) that this file writes comma decimals. Real XTB `Time` cells are date cells, which `XlsxFileReader` hands over as raw serials (`excelSerialToIso`); on the web SheetJS builds them in local time, so read their local date, never `toISOString()`.

**`src/utils/xlsxParser.ts`** — XTB Cash Operations XLSX: `Stock purchase`/`Stock sale` rows, fill qty from comment, `.CZ`→`.PR` ticker conversion, calls `applyFifo` + `batchTickers`. The `Amount` column is in the **account** currency, taken from the statement filename prefix (`EUR_53675935_…`, `CZK_…`); the `@ price` in the comment is in the instrument's exchange currency — never use it. No prefix → defaults CZK and sets `currencyUncertain` so `ImportModal` asks the user.

**`src/utils/pdfParser.ts`** — PDF parsers (pdfjs-dist loaded dynamically for code-splitting):
- Text extraction groups pdfjs items by Y/X into lines (±3 unit threshold)
- **Fio banka** (`"Fio banka"`/`"FIOBCZPP"`): date, ISIN, `Nákup`/`Prodej`, Czech numbers; calls `batchIsins` + `applyFifo`
- **Revolut trading statement** (`"Revolut"` + `"Trade - "`): per-currency `XXX Transactions` sections with `Trade - Market … Buy/Sell` rows; symbol → ISIN resolved from the `Portfolio breakdown` table (`batchIsins`), fully-sold symbols fall back to `batchTickers`; calls `applyFifo`. Pure row parser `parseRevolutTradingLines` is exported and unit-tested in `src/utils/pdfParser.test.ts`
- **Revolut XAU** (`"Revolut"` + `"XAU"`): `"Exchanged to XAU"` pattern, extracts qty and CZK amount
- **Generic heuristic**: ISIN + multilingual buy keyword + date + numbers; `broker: 'Unknown (verify)'`

**`src/utils/csvParser.ts`** — CSV/XLSX parsers:
- **Trading 212**: `"No. of shares"` + `"Price / share"` header fingerprint; buy and sell rows through `applyFifo`
- **Degiro**: `"Order ID"` + `"ISIN"` + `"Description"` fingerprint; extracts direction/qty/price from Description, through `applyFifo`; calls `batchIsins`
- **CSV read with `raw: true`**: otherwise SheetJS rewrites `05-03-2024` as a US date. The wizard treats a negative quantity as a sale

### Dividend utilities (`src/utils/dividends.ts`)

- `COUNTRY_WITHHOLDING_RATES` — per-country withholding tax rates (22 countries incl. JP 15.315 %; CZ default 15 %)
- `TICKER_COUNTRY` — maps display ticker to ISO country code (e.g. `VIG.PR → AT`, `EXUS.DE → IE`)
- `getDividendTaxRate(ticker)` — looks up country from `TICKER_COUNTRY`, returns rate from `COUNTRY_WITHHOLDING_RATES`; defaults to 15 % (CZ) for unlisted tickers
- `DIVIDEND_TICKER_ALIASES` — maps app tickers to the Yahoo ticker that holds dividend history
- `STATIC_DIVIDENDS` — hardcoded events Yahoo lost (COLT.PR 2021–2025, gone since the CZG.PR rename); merged with the Yahoo response, deduped by ex-date (Yahoo wins)
- `fetchDividendEvents(ticker)` — fetches and parses Yahoo Finance dividend events, merges `STATIC_DIVIDENDS`
- `calcNetDividends(lots, events, ticker, taxOverrides?)` — net dividend income for a position; filters events after each lot's buyDate **and** before each lot's sellDate; applies per-country tax rate or per-event override from `taxOverrides`

To add a new foreign ticker: add one line to `TICKER_COUNTRY`. To add a new country: add one line to `COUNTRY_WITHHOLDING_RATES`.

### IRR (`src/utils/xirr.ts`)

Newton-Raphson with bisection fallback. Cash flows: negative on each buy date, sell proceeds on sell dates (closed lots), positive for each dividend received (per lot, per-country withholding tax applied via `getDividendTaxRate`, overridable via `taxOverrides`, skipped if lot was sold before ex-date), positive terminal value of open lots today.

### Auto-fetched prices for onemarkets funds + Fio funds

Three UniCredit onemarkets funds (ISINs LU2606422355, LU2606421548, LU2595011649) and FIO Global Fond (FIOG.PR) have no Yahoo/Stooq listing, but each provider's own website widget calls a public, unauthenticated-but-undocumented data endpoint — the app proxies these server-side (CORS blocks a direct browser call) and treats them as a normal live quote. Both routes are **generic over any fund from that provider**, not hardcoded to today's 4 tickers — adding another onemarkets or Fio fund later is a one-line addition to `FUND_PROVIDER_TICKERS`, no server change needed:
- **onemarkets** — stateless CSV passthrough at `GET /api/onemarkets/*` → `https://www.onemarkets.cz` (same pattern as `/api/yahoo`/`/api/stooq`, registered under `IS_PROD` in `server/index.js`, mirrored in `vite.config.ts` for dev). `fetchOnemarketsQuote` (`src/hooks/useQuotes.ts`) requests `bin/onemarkets-relaunch/multi-chartdata.csv?isin=<ISIN>&...` and parses `DD.MM.YYYY;price;;` rows via `parseOnemarketsCsv` (`src/utils/fundQuoteParsers.ts`) — already generic over any ISIN.
- **Fio funds** — `GET /api/fio-fund/quote?slug=<slug>`, a dedicated (non-passthrough) route in `server/index.js`, generic over `<slug>` (the fund's URL path segment at `fiofondy.cz/cs/podilove-fondy/<slug>`, validated against `/^[a-z0-9-]+$/` to reject anything else): fiofondy.cz's NAV chart is a Nette "signal" endpoint gated by a session cookie, so the route first GETs a fund page to capture `Set-Cookie` (cached ~30 min in `fioCookieCache`, shared across every slug — the session is site-wide, verified), then GETs `<slug's fund page>?do=getFundChartData` with that cookie + `X-Requested-With: XMLHttpRequest` + matching `Referer`, and passes the raw JSON array through. `fetchFioFundQuote` (`src/hooks/useQuotes.ts`) parses it via `parseFioFundJson`.

`FUND_PROVIDER_TICKERS`/`FUND_PROVIDER_SET` (`src/data/fundProviderTickers.ts`) is the single source of truth for which tickers use which provider (and, for `fio-fund` entries, which `slug`) — checked in `useQuotes.ts`'s `fetchQuote()` before falling through to the normal Yahoo/Stooq chain. `PortfolioContent.tsx` still excludes these from the dividend fetch (`dividendTickers`) since neither provider exposes dividend history, but no longer excludes them from the quote fetch — `NO_FEED_TICKERS` (`src/data/noFeedTickers.ts`) is now empty, reserved for any future ticker with genuinely no feed anywhere.

Once a quote exists, `PortfolioContent.tsx`'s `priceIsManual = !isClosed && !quote && !!manual` means the live price automatically wins over any previously-stored manual entry — no migration needed, old manual prices just go dormant. The manual "Set/M/×" UI (`PortfolioTable.tsx`) still works unchanged as a fallback if a provider route ever breaks. `PortfolioPnLChart`'s synthetic-history fallback (for when Yahoo history is unavailable, which it always is for these tickers) now prefers the live quote over a stale manual price as the "today" knot when both exist.

**Self-healing manual-price cache**: `useQuotes`' 60 s in-memory cache doesn't survive a page reload, so a reload landing before a provider responds (or a transient provider hiccup) would otherwise fall back to whatever manual price happens to be stored — which, before this, could be a genuinely stale pre-automation bank-report entry from months ago. `PortfolioContent.tsx` has a second effect that, whenever a fund-provider ticker's quote fetch succeeds, silently calls `setManualPrice(ticker, quote.price)` if it differs from what's stored — so the persisted manual-price fallback is always the last real live price, not an old one. This is a pure data-correctness fix: display logic is unchanged (a live quote always wins when present), only what's *stored as the fallback* changes. Verified by deliberately corrupting a stored manual price server-side and confirming a single page load repairs it back to match the live feed.

Android prices these funds directly (`FundQuoteClient`) and keeps the same fallback (`fundPricesToStore`), pushing it as a manual price.

Parsing is unit-tested against real recorded fixtures in `src/utils/fundQuoteParsers.test.ts` (no network, runs under plain `npm test`). `node server/scripts/check-fund-feeds.mjs` is an opt-in smoke script (not part of CI) that hits the live endpoints directly — run it if a fund's price looks stuck, to check whether the provider changed its endpoint shape.

### Seed data (`src/data/seedPositions.ts`)

`SEED_POSITIONS` is an empty array — all real positions are stored in `server/data.json` (excluded from git). The migration mechanism (`applyMigration` / `SEED_VERSION`) remains in place for future use: bump `SEED_VERSION` and add entries to `SEED_POSITIONS` to append new tickers on next load without wiping existing data.

### Yahoo chart query windows (`src/utils/yahooWindow.ts` / `core/network/YahooWindow.kt`)

**Never send `range=max` to Yahoo's v8 chart API.** Yahoo silently ignores the requested
`interval` on a `max` range and answers with 3mo bars for equities / 1mo bars for FX. With
`events=div` that is not just a resolution loss: the dividend map comes back covering
1962–2003 plus *only the single most recent event*, so every distribution paid in the last
~20 years except the newest disappears — silently under-reporting dividend income, total
return and IRR everywhere. (This is what broke Android dividends; fixed 2026-09-05.) An
explicit `period1=0&period2=<now>` window is what makes Yahoo honour the interval.

Three builders, mirrored one-for-one between web and Android — always use them, never
hand-build a chart query:

| Builder | Interval | Used by |
|---|---|---|
| `yahooChartQuery(range)` | `1d`, or `1wk` for `max` | `PriceChart`, `PortfolioPnLChart`, `HistoryClient.fetchHistory` |
| `yahooDividendQuery(interval?)` | `1wk` over the full window, `1d` on retry | `dividends.ts`, `DividendClient` |
| `yahooFxHistoryQuery()` | `1d` over the full window | `PortfolioPnLChart` FX histories, `HistoryClient.fetchFxHistory` |

Why those intervals: Yahoo emits at most one dividend per bar, so `3mo` collapses JNJ's 227
payouts to 168 and `1mo` drops one — `1wk` returned event-for-event identical sets to daily
for JNJ/VIG.PR/8306.T/DTE.DE at ~1/5 the payload. A weekly-distribution ETF (QDTE, XDTE, …)
*would* saturate a weekly bar, so both dividend fetchers check for the saturation signature
— one event per bar — and transparently refetch at `interval=1d`, which no real
distribution schedule can saturate. For charts, an
unbounded *daily* max request is 14 291 bars / 1.4 MB **per ticker**, which the portfolio
chart would multiply by every holding; weekly is ~5x smaller and still far finer than the
3mo bars `range=max` yielded. FX history stays daily because `convertAt()` resolves every
chart point at that date's own rate.

Both dividend fetchers **throw on a non-OK response** rather than resolving empty: the
caches (`useDividends`, `DividendRepository`) keep whatever resolves for the whole session,
so swallowing a 429/500 would pin a ticker at "no dividends" with no retry. A genuinely
empty but *successful* response (an accumulating ETF) still caches, as it should.

A daily epoch-to-now FX history is ~600 KB per currency, so it must not be fetched once
per chart render: the web has `PortfolioPnLChart`'s module-level
`fxHistCache` and Android has a `ConcurrentHashMap` inside `HistoryClient.fetchFxHistory`
(only successful fetches are cached, so a transient failure still retries). The web keeps its
history for the session; Android fetches it again on a later day and returns the old one if
that fails.

### Vite proxy (`vite.config.ts`)

- `/api/yahoo/*` → `https://query1.finance.yahoo.com` with a browser-like `User-Agent`. Required because Yahoo blocks requests without proper headers.
- `/api/stooq/*` → `https://stooq.com`. Required to avoid CORS — Stooq doesn't serve CORS headers, so direct browser fetches are blocked.
- `/api/persist/*`, `/api/devices/*` and `/api/reports/*` → `http://localhost:3001` (Express server).

Only active during `npm run dev`. In production/Docker, Express handles all routes directly via a shared `proxyRequest()` helper.

`optimizeDeps: { exclude: ['pdfjs-dist'] }` — prevents Vite from pre-bundling pdfjs-dist, which breaks the dynamic `import('pdfjs-dist')` code-split inside `parsePdf()`. Without this, pdfjs lands in the main bundle (~1.1 MB); with it, it splits into a lazy 472 KB async chunk loaded only when a PDF is imported.

### Styling

Single flat `src/App.css`. CSS custom properties on `:root`. Dark theme (`--bg: #0f0f1a`). Full-width layout (no `max-width` cap). Notable classes:
- Position/lot badges: `.badge-{stock|etf|fund|commodity|crypto}`, `.badge-manual`, `.badge-sold`
- P&L colours: `.gain`, `.loss`
- Closed rows: `.row-closed`, `.lot-closed`
- Table structure: `.expand-btn`, `.detail-container`, `.lot-table`, `.closed-toggle`, `.closed-fields`
- Modals/actions: `.btn-danger`, `.price-edit-error`, `.price-edit-err-msg`, `.sell-btn`, `.sell-btn-sm`, `.sell-lots-summary`, `.sell-lots-list`, `.sell-lot-row`, `.sell-pnl-preview`
- Portfolio bar: `.portfolio-bar`, `.portfolio-tab`, `.portfolio-tab.active`, `.portfolio-tab-name`, `.portfolio-tab-rename`, `.portfolio-tab-delete`, `.portfolio-tab-input`, `.portfolio-tab-add`
- Currency switcher: `.currency-tabs`, `.currency-tab`, `.currency-tab.active`
- Summary section: `.summary-section`, `.summary-grid`, `.summary-card`, `.summary-label`, `.summary-value`, `.summary-sub`
- Broker: `.broker-badge`
- Dividend panel: `.div-panel`, `.div-panel-title`, `.div-tax-cell`, `.div-tax-custom`, `.div-tax-default`, `.div-tax-edit`, `.div-tax-input`, `.div-tax-clear`
- Import modal: `.import-summary`, `.import-summary-row`
- Edit mode: `.ticker-edit-block`, `.ticker-edit-row`, `.ticker-edit-input`, `.isin-edit-input`, `.fetch-test-btn`, `.fetch-test-result`, `.name-edit-input`, `.type-edit-select`, `.edit-lot-btn`, `.lot-draft-input`, `.currency-mini-select`, `.isin-display`
- Column panel: `.col-panel-backdrop` (mobile overlay), `.col-panel-wrap`, `.col-panel`, `.col-panel-item`, `.col-panel-arrows`, `.col-panel-reset`
- Pie charts: `.pie-charts-section`, `.pie-charts-header`, `.pie-charts-title`, `.pie-group-toggle`, `.pie-group-btn`, `.pie-group-btn.active`, `.pie-charts-grid`, `.pie-chart-card`, `.pie-chart-title`, `.pie-empty`, `.pie-tooltip`, `.pie-tooltip-name`

### Responsive breakpoints (`src/App.css`)

Column visibility is **JS-controlled** via `COLUMN_DEFS[n].hideBelow` — the CSS media queries no longer hide columns. `loadColConfig()` reads `window.innerWidth` to set responsive defaults on first visit; after that the stored user config is used.

Three `@media` blocks handle non-column layout adjustments:

| Breakpoint | Changes |
|---|---|
| ≤ 960 px | summary-grid → 4 cols; reduced padding; pie-charts-grid → 1 col |
| ≤ 640 px | summary-grid → 2 cols; toolbar `flex-wrap`; column panel → fixed bottom sheet; modal form-row stacks; pie-charts-header wraps |
| ≤ 400 px | reduced padding / font sizes |

Default column visibility by viewport (matches former CSS behaviour):

| Column | Hidden below |
|---|---|
| Type, Cur. Price, Total Return | 640 px |
| Qty | 400 px |

## Android Companion App

A native Kotlin + Jetpack Compose app lives in `/android` — a separate Gradle project (own `settings.gradle.kts`), full CRUD parity with the web app, offline-first (Room + WorkManager sync), calculations ported natively into `core:calc` so the app works fully with zero connectivity. Prebuilt debug APK: [GitHub Releases](https://github.com/59man/STOCK_APP_2/releases/latest). Full design rationale, phased build plan, and the sync/merge strategy: `android/docs/mobile-sync-blueprint.md` (a planning-time snapshot — cross-check against the code below for current state).

```bash
cd android
./gradlew :core:calc:test     # calc-module unit tests (xirr/fifo/dividends/chart math) — plain JVM, no emulator
./gradlew test                # full unit test suite across all modules
./gradlew :feature:portfolio:recordRoborazziDebug   # regenerate golden screenshots
./gradlew :feature:portfolio:verifyRoborazziDebug   # diff against committed goldens
./gradlew :app:assembleDebug  # → android/app/build/outputs/apk/debug/app-debug.apk
```

### Module layout

- `app` — `MainActivity`, `NavHost`, DI root
- `core/model` — pure Kotlin data classes, zero Android deps (mirrors `src/types/index.ts`)
- `core/calc` — plain JVM module: `Xirr.kt`/`FifoMatcher.kt`/`Dividends.kt`/`RowDerivation.kt` port `xirr.ts`/`fifoMatcher.ts`/`dividends.ts`/the row-derivation logic field-for-field; `ChartMath.kt` ports the `PortfolioPnLChart.tsx` date math (`priceAt` step-lookup, `interpolateDaily`, `buildPortfolioChartData`). Tested independently of Android (`ChartMathTest.kt`, `XirrTest.kt`, etc.)
- `core/database` — Room entities/DAOs/TypeConverters
- `core/network` — Retrofit `PersistApi` (sync) and `ReportsApi` (company reports) + direct-to-Yahoo/Stooq clients: `QuoteClient`, `HistoryClient`, `DividendClient`, `FxRateClient`, `YahooLookupClient`, plus `FundQuoteClient` direct to the fund providers. Quotes, chart history, dividends, FX rates, and ISIN/ticker lookup all go phone→Yahoo/Stooq directly and never touch the user's own server — only sync and company reports do (Mobile Sync Blueprint, Phase 2 §00)
- `core/import` — on-device PDF/XLSX/CSV statement parsing, all five broker formats. `PdfTextItem.y` increases upward as in pdfjs; PDFBox reports y from the top, so `PdfBoxTextExtractor` flips it (`PdfBoxTextExtractorTest`, Robolectric, builds a real PDF)
- `core/data` — repositories, settings DataStore, sync workers (`SyncCoordinator`, `KeyedListSyncEngine`/`KeyedMapSyncEngine`, `ConflictCenter`, `PushWorker`)
- `core/designsystem` — Material3 theme (`StockTrackerTheme`, `StockTrackerColors`) + a hand-rolled Compose Canvas charting layer under `chart/` (`AreaLineChart`, `MultiLineChart`, `DonutChart`, `BarChart`, `sparseLabelIndices`, `formatChartValue`) — no external charting dependency, to match the app's minimal-dependency approach
- `feature/portfolio` — list screen (XTB-style compact rows: circular logo/avatar via Coil3 `SubcomposeAsyncImage` — the app's one external image-loading dependency, falling back to a colored initial-letter avatar when every logo source fails — ticker, type badge, native-currency badge, name, price, today's %, total return incl. dividends), a sort chip row (`SortChips` — Name/Type/Value/Today/Return; tapping the active chip flips direction; order persists in the settings DataStore and monetary fields convert to the display currency before comparison via `core:calc`'s `sortedForDisplay`), a CZK/USD/EUR display-currency quick-switcher (`CurrencyTabs`, colored per currency, persists to the same `SettingsRepository` value the Settings screen's dropdown writes), position detail screen (P&L/Return/IRR, Set price/Sell/Delete, lot table, dividend table: Date/Gross/Tax %/Net), add/edit/sell dialogs, import screen, charts, ViewModels. The portfolio summary card lives on the Insights tab, not here (one value per row) — Portfolio tab is just the position list.
- `feature/settings` — server URL, API key, display currency

### Sync model

Room is the offline-first source of truth; every mutation commits locally first, then enqueues a `WorkManager` push of the **entire array** for that key (matches the server's whole-array-per-key storage model — there's no per-record endpoint). A three-way merge (local diff + remote diff, both against a last-synced snapshot) reconciles concurrent edits made on the phone and the web app while one was offline. A genuine same-record conflict (e.g. a sell price edited on both devices) surfaces a one-tap resolution prompt (`ConflictCenter`/`ConflictScreen`) instead of silently picking a winner. Conflicts are held in memory only; every pull re-queues the push of any key still dirty, which re-reports them after a restart. A pull re-checks `dirty` after its GET and a push re-reads local after its POST, so an edit made meanwhile survives. Changing the server URL clears every merge base (`clearMergeBases`), so another server's data reads as additions rather than deletions. Settings shows how many changes wait (`observeDirtyCount`) and why the last push failed; Sync now does an authenticated read first, because keys with unsent changes skip their pull.

> **Gotcha · testing "market open" on a weekend.** Setting the emulator clock back about a day breaks Yahoo's TLS (`Chain validation failed`), which looks like every price missing. Keep the clock near real time and use a far-west zone instead: Saturday 09:30 UTC is still Friday in `Pacific/Honolulu`, so Friday's session reads as today. On the web, `page.clock.setFixedTime` plus Playwright's `timezoneId` has no such limit. `ManualPriceEntity` carries a real `updatedAt`, so a same-ticker manual-price conflict resolves by recency automatically; positions and portfolios have no modification timestamp, so they always prompt.

### Price alerts + widget (Android only)

- **Alerts**: `price_alerts` Room table (**database version 4**, `MIGRATION_3_4`), device-local, never synced. `PriceAlertRepository` schedules the unique periodic `PriceAlertWorker` (15 min, network-constrained) only while an enabled alert exists; `evaluateAlert` (`core:calc/AlertCrossing.kt`) fires once per crossing and re-arms when the price returns. Thresholds are in the row currency. `POST_NOTIFICATIONS` is requested when the first alert is created. UI: `PriceAlertsSection` on the detail screen.
- **Widget**: Glance `PortfolioWidget` (`app/.../widget/`). It never computes: `PortfolioListViewModel` writes a debounced `WidgetSnapshot` (DataStore `widget_snapshot`) of exactly the figures on screen, and `StockTrackerApp` pushes each new snapshot to placed widgets — a background recompute without midnight anchors would disagree with the app.
- **Detail parity**: `PositionFactsSection` (`positionFacts()` in `core:calc`) shows the web table's per-position columns: quantity (bought/sold split), avg buy, first buy, lots, type, return %, brokers, ISIN.

### Ticker logos (`feature/portfolio/TickerLogo.kt`)

Four sources, first hit wins: a local PNG in `filesDir/logos/<TICKER>.png` → `financialmodelingprep.com/image-stock/<TICKER>.png` (full symbol incl. suffix — the bare base names an unrelated US company: `EXUS`→Nomura, `DTE`→DTE Energy) → `icons.duckduckgo.com/ip3/<domain>.ico` → `www.google.com/s2/favicons?domain=<domain>&sz=128` → colored initials avatar. Domains come from the curated `TICKER_LOGO_DOMAINS`, falling back to the host of a supplied `website`.

> **Gotcha · do not restore Clearbit.** `logo.clearbit.com` was the second source and stopped resolving entirely after HubSpot retired the free API — not a 404, the connection fails. Every non-US holding rendered as a bare initial until this chain replaced it (2026-09-19). Both favicon services answer a miss with a real non-2xx, so Coil advances the chain instead of pinning a generic globe.

`LogoStore` owns the local file: `seedFromAssets` copies `app/src/main/assets/logos/*.png` in on first run (never overwriting), and the detail screen's **Set logo** / **Reset logo** write and delete it via the photo picker, downscaling to 128×128. Bundled assets are only for tickers **no** remote source covers — currently `8306.T` and `8591.T`; see `assets/logos/README.md` before adding another.

### Instrument info (`feature/portfolio/InstrumentInfoSection.kt`)

Four cards below the price chart on the position detail screen, modelled on XTB: **About**, **Market hours**, **Essentials**, **Rates of return**. Fed by `InstrumentInfoViewModel` (its own ViewModel, so a profile fetch never re-runs `PortfolioListViewModel`'s row derivation). Each card is omitted entirely when it has no data.

`InstrumentProfileClient` (`core/network`) composes two Yahoo calls into one `InstrumentProfile`:

| Call | Gives | Reliability |
|---|---|---|
| `chart/<t>?interval=1d&range=1d` meta | exchange, instrument type, currency, `exchangeTimezoneName`, `currentTradingPeriod`, 52-week range, day range, volume, `firstTradeDate` | always works — same request the quote fetch makes |
| `v10/finance/quoteSummary` | description, sector, industry, website, fund family, legal type, expense ratio, net assets, category | best-effort, behind a cookie/crumb handshake |

> **Gotcha · quoteSummary needs a cookie *and* a crumb.** Called plainly it answers `401 {"description":"Invalid Crumb"}`. `CrumbProvider` GETs `fc.yahoo.com` for a cookie, then `v1/test/getcrumb` with it. **The cookie endpoint answers 404 while still setting the cookie**, so its status is deliberately ignored — treating 404 as failure breaks the whole chain. Crumb and cookie cache for an hour behind a `Mutex` (several positions opening at once would otherwise race into rate limiting), and a 401 retries **once** with a fresh crumb; a second 401 means the handshake shape changed and retrying cannot help. Every field this call feeds is nullable and its card row is hidden on null — a permanent failure costs the About card and three Essentials rows, nothing else.

Profiles cache in Room (`instrument_profiles`, **database version 2**, `MIGRATION_1_2`) for 7 days; a fetch failure leaves the cached row in place. Device-local, never synced.

Market-hours and return math live in `core:calc`: `MarketHours.kt` (`marketDay`/`phaseAt`/`nextMarketDays`) converts Yahoo's session epochs into the viewer's zone — half-open windows so a boundary minute has one phase — and `RatesOfReturn.kt` computes the 1D/1W/1M/3M/1Y chips.

Things that bit during implementation, all now pinned by tests:
- **Yahoo's `currentTradingPeriod` is the *most recent* session, not today's.** On a weekend it is Friday's, so the card says "Last session" unless the date really is the viewer's today, and the now-marker only draws on a real today.
- `ratesOfReturn` measures back from the **latest bar's date**, not the wall clock, so `1D` means the last session's move on a Saturday rather than zero. (Deliberately the opposite choice from the row's today's-change figure.)
- It uses a strict on-or-before anchor, **not `priceAt`** — that resolves to the *nearest* bar and will anchor on one after the requested date.
- Percentages here are two decimals (`percent2dp`), unlike the app's one-decimal `signedPercent`: one decimal turns a 0.15 % TER into "0.2 %" and a -0.25 % day into "-0.3 %".
- Volume is a share count, not money — `formatMoney` printed "16,090,017.00".
- Distribution type is **derived**, not fetched: dividend events present → Distributing, a settled-but-empty dividend fetch → Accumulating, nothing loaded → row omitted. Yahoo exposes no such flag.
- "Show next days" is extrapolated from today's hours and **labelled an estimate** — there is no exchange holiday calendar available.

### Time zone setting

`AppSettings.timeZoneId` (`core/data/SettingsRepository.kt`), empty meaning "follow the device" — that is the default, so it stays correct when travelling. `effectiveZoneId()` resolves it and falls back to the device zone if a stored id no longer parses (a tzdb update can retire one). Settings has a searchable picker over `ZoneId.getAvailableZoneIds()`; picking "Use device time zone" stores an **empty** id rather than the current zone's name, so it keeps following the device.

### Trade form and lot cards (`feature/portfolio`)

- `core:calc/LotMath.kt`: `lotPnl` is one lot's price profit or loss, same formula as the web's lot table, null when there is no price. `copyAsNewTrade` backs the lot card's **Copy** button: same trade, today's date, current price in the lot's own currency, never the sale.
- `AddPositionForm` is the add dialog without its ViewModel, so tests can drive it; a copy passes `prefill`. Add is disabled after the first tap, and `addPositionProblem` names what is missing.
- Every number field goes through `DecimalField` / `parseDecimal` (`FormFields.kt`), which accept a decimal comma. Do not use `toDoubleOrNull()` on typed text.
- Portfolio IRR ignores a stock first bought today, which has no IRR of its own yet (both apps, `computePortfolioIrr`).

> **Gotcha · a text field in a Compose `Dialog` never idles in Robolectric under a size qualifier** (`@Config(qualifiers = "w360dp-h800dp")`), so the test hangs until it times out. Leave the qualifier off tests that open a dialog with fields, and check their size on an emulator.

### Layout testing (`feature/portfolio/src/test`)

`LayoutAssertions.kt` gives `assertNoClippedText()`, `assertTextNotTruncated(text)` and `assertMinTouchTarget(text)`. `LayoutMatrixTest` runs the dense screens at 320/360/411 dp × font scale 1.0/1.3/2.0; `GoldenScreenshotTest` records Roborazzi goldens at 360 dp / scale 1.0 / dark only, to bound repository churn.

> **Gotcha · these tests need `@GraphicsMode(GraphicsMode.Mode.NATIVE)`.** In Robolectric's default LEGACY mode every font metric is stubbed — "Apple Inc." measures 11 px wide and reports zero visible characters — so the assertions would be vacuous and `hasVisualOverflow` is true even for text that fits. Truncation is therefore detected by comparing the last visible character index against the string length, and `guardFonts` fails loudly if a test forgets the annotation.
>
> A glyph inside a fixed-size box (the initials avatar in its 40 dp circle) must pin **both** `fontSize` and `lineHeight` in dp-derived sp; pinning only the font size still let the scaled line height clip the letter at font scale 2.0.

### Charts

Ported from `PriceChart.tsx` / `PortfolioPnLChart.tsx` / `PortfolioPieCharts.tsx`: per-ticker price history (in each position card's expanded view), portfolio Total Return / Portfolio Value (Cost Basis vs. Current Value, toggle in `PortfolioPnlChartCard`), and three full pie charts (Cost Basis / Current Value / Total Return incl. Dividends, grouped by type/ticker/currency in `PortfolioPieChartsCard`) — `DonutChart` in `core:designsystem/chart` despite the name now draws a solid pie (`useCenter = true`, no stroke ring), matching the web's solid `Pie`. Per-ticker and portfolio history fetch directly from Yahoo via `HistoryClient`; portfolio-chart math (FX-at-date conversion, synthetic histories for manual-priced tickers, live-quote injection as today's bar) lives in `core:calc`'s `ChartMath.kt`, orchestrated by `PortfolioChartViewModel`.

> **Gotcha · FX_CONVERTED_TICKERS must stay unencoded.** `QuoteClient`/`HistoryClient` each call `URLEncoder.encode()` on every ticker they fetch, exactly once. Storing a pre-encoded string there (e.g. `"EURCZK%3DX"`, matching the web's `fxConvertedTickers.ts` convention) gets encoded a second time into `"EURCZK%253DX"` and 404s — this broke every FX-converted ticker (XAU, 4GLD.DE, EXUS.DE) until fixed 2026-08-18. Always store raw tickers (`"EURCZK=X"`) in `core:model`'s `FxConvertedTickers.kt`.

### Releases

Debug APKs are distributed via [GitHub Releases](https://github.com/59man/STOCK_APP_2/releases), one fresh tag per version bump — `android-v<versionName>` (matching `versionName` in `app/build.gradle.kts`; do not reuse/clobber a prior tag, `gh release list` shows the real current one since this note goes stale). Asset filename convention: `stock-tracker-v<version>.apk`.

```bash
# 1. bump versionCode/versionName in android/app/build.gradle.kts, commit, push
cd android && ./gradlew :app:assembleDebug
cp app/build/outputs/apk/debug/app-debug.apk /tmp/stock-tracker-v<version>.apk
gh release create android-v<version> /tmp/stock-tracker-v<version>.apk --title "Android v<version>" --notes "..."
```
