# Company reports tab

Date: 2026-12-23
Status: approved by the owner on 2026-12-23
Scope: server, web app and Android app. Android was added by the owner on 2026-12-23.

This repository is public. This document names no holdings and no news addresses. The results per
real ticker, used as acceptance checks below, are in the owner's private plan note.

## Intent

The app shows what a position is worth. It does not show what the companies behind it earn. The
owner wants to see, for each company they hold, how revenue, EBIT, EBITDA, earnings, EPS, P/E and
cash flow develop over time, and what part of those figures belongs to their own shares ("my slice"),
with news from the companies' own sites next to it.

## Goals

- Revenue, EBIT, EBITDA, earnings, EPS and P/E per company, per year and per quarter, as charts and
  numbers. Price over time beside them.
- Cash flow the same way: operating, free and net. The owner asked for operating cash flow and "cash
  flow" on 2026-12-23. The second can mean free or net cash flow, so both are shown.
- Three views of each figure: whole company, per share, my slice.
- Two currencies: the company's own reporting currency, and CZK at the rate of that period's date.
- All history the source gives, kept for good once collected, because the source drops old quarters.
- Dated headlines with links from each company's own site.
- The same figures in the web app and the Android app, to the cent.
- A gap or a doubtful value is shown as such. A number is never invented.

## Non-goals

- Paid data sources, news aggregators.
- Collecting on the phone. The kept history lives on the server, so the Android tab needs a server
  set in Settings. The rest of the app still works without one.
- US SEC filings and the EU report database. The first adds nothing the holding periods need, the
  second has almost no Czech history.
- Typing company figures in by hand. The owner ruled this out on 2026-12-23: figures arrive
  automatically or not at all. There is no field, file or route for entering or overriding one.
- Reading figures out of PDF reports. Full years are already complete from the source. Only quarters
  and half-years are missing, and misread numbers would be worse than a gap.
- A total across companies. Their financial years end on different dates.
- Correcting old periods for a later share split (see "Doubtful values").

## Must not happen

- A collector failure, hang or crash affects the portfolio pages.
- An unreachable or older server affects the other Android tabs.
- A wrong source value is shown as if it were right. It is hidden and marked, not corrected by hand.
- Holdings or news addresses end up in the repository or the image.

## Approaches

1. **Inside the existing app container. Picked by the owner on 2026-12-23.** One container to deploy
   and back up, and the holdings are already there. Risk: a collector bug could disturb the app.
   The collector therefore runs as a separate short-lived process inside the container.
2. Second container from the same image. Full isolation, but two containers to run and connect.
3. Separate project and container. Independent, but its own code, port, key and updates.

## What the source gives (measured 2026-12-23, 14 tickers)

One request per ticker returns years and quarters together:

`https://query1.finance.yahoo.com/ws/fundamentals-timeseries/v1/finance/timeseries/<T>?symbol=<T>&type=<list>&period1=493590046&period2=<now>`

- `period1=0` returns nothing. Send a plain client name (`stock-tracker`). A browser-like header got
  429 on every request, so this must not go through the existing `/api/yahoo` proxy.
- `type` is each field below prefixed with `annual` and `quarterly`.

| Figure | Field | Note |
|---|---|---|
| Revenue | `OperatingRevenue` | `TotalRevenue` comes back empty. Can be about 1 % below the headline figure |
| EBIT | `EBIT` | absent for banks |
| Depreciation | `ReconciledDepreciation` | only used for EBITDA |
| Earnings | `NetIncomeCommonStockholders`, else `NetIncome` | part belonging to ordinary shareholders |
| Shares | `OrdinarySharesNumber` | at period end |
| Operating cash flow | `OperatingCashFlow` | |
| Investment spending | `CapitalExpenditure` | negative number, only used for free cash flow |
| Net cash flow | `ChangesInCash` | operating, investing and financing together |

- **Years:** 4 for every ticker. **Quarters:** at most 5, often with holes, and none usable for
  companies that report half-yearly.
- **Cash flow:** 4 years for all 12 companies tested, quarters for 5 of them.
- EPS and EBITDA come back empty, so both are calculated and labelled "calculated". So is free cash
  flow: the source has a `FreeCashFlow` field, but for one ticker it does not match its own parts.
- **The source contains errors.** One ticker has a year whose figures are in CZK but labelled EUR,
  which makes it look 14 times too big.

### Other sources looked at (2026-12-23)

Yahoo is unofficial and may change or stop without notice. No other free source covers all markets:

| Source | Result |
|---|---|
| stockanalysis.com | Covers Prague, but its terms forbid scripts and automated access |
| Twelve Data | Prague only from a paid plan (Pro and up) |
| EODHD | Fundamentals are a paid plan |
| Financial Modeling Prep, Finnhub | Free plans described as US only, not tested with a key |
| Alpha Vantage | Free plan of 25 requests a day, cover outside the US unclear, not tested with a key |
| EU report database, US SEC, Japan's EDINET | Official and free, each covers only a few of the companies |

The kept history in `reports.json` is the protection: if Yahoo stops, everything collected stays.

## How it works

```
daily timer / new ticker / Refresh
        |
server/index.js --fork--> server/reportsCollector.js --> figures source, company news pages
        |  <--- results by message ---'
   merge, write backups/reports.json
        |
GET /api/reports --> web Reports tab and Android Reports tab
                     slice, CZK, P/E and checks, from lots each app already has
```

The server stores only facts about companies. Everything that depends on the owner's shares is
calculated in the app that shows it.

### Collector (`server/reportsCollector.js`)

- Started with `child_process.fork`. It receives the ticker list and news addresses by message,
  sends back each company's result as soon as it has it, and exits. The parent kills it after
  5 minutes, and a killed run keeps what it already sent. It also exits when the parent goes away.
  One run at a time.
- **Tickers:** every distinct ticker of type `stock` in any stored portfolio, sold ones included.
- **When:** at server start if the last run is over 24 hours old, then every 24 hours; on
  `POST /api/reports/refresh`; and when `GET /api/reports` finds a stock ticker never checked, at
  most once in 10 minutes. The timer runs in production only.
- Companies are handled one after another with a pause of about a second. Timeout 20 s, body limit
  2 MB. A 429 ends the figures part of that run. One failing company does not stop the others.

### Storage (`backups/reports.json`)

In the backups folder because that is the only folder mounted on the NAS, so no container setting
changes. Written to a temporary file and renamed, with the previous version kept as
`reports.json.bak`. The daily backup clean-up only touches `data-*.json`.

```
{ version: 1, checkedAt,
  companies: { TICKER: { checkedAt, error,
      annual:    { "2025-12-31": { currency, revenue, ebit, depreciation, earnings, shares,
                                   operatingCashFlow, investmentSpending, netCashFlow } },
      quarterly: { ... } } },
  news: { TICKER: { checkedAt, error, items: [ { url, title, date } ] } } }
```

- **Merge rule:** a new non-empty value replaces the stored one, so corrections arrive. An empty value
  never erases a stored one. Periods are never deleted.
- An unreadable file is kept as `reports.json.corrupt-<time>` and `.bak` is used. If neither can be
  read the collector starts again from the source, and the server still starts.

### Routes

- `GET /api/reports` returns the whole file plus the news addresses and `running`. Well under 1 MB.
- `POST /api/reports/refresh` starts a run and answers 202, also when one is already running.
- `PUT /api/reports/news-source` `{ticker, address}` sets a company's news page, checks it (see
  Safety), and starts a run. An empty address removes it. A refused address answers 400 with the
  reason.
- All need `X-API-Key`. Add `/api/reports` to the dev proxy in `vite.config.ts`.

### News

- Addresses live in `store.newsSources`, `{ TICKER: address }`, owned by the server like
  `store.devices`. So they are in the daily backup, checked when saved, and both apps can edit them
  with one call and no merging. The owner sets one in the company's detail view of either app.
  Addresses already known to work are entered once on the NAS at deployment, not in code.
- If the page is RSS or Atom, or links to a feed, read the feed. Otherwise keep links whose text has at
  least 30 characters and a readable date in the text or right beside it. Links without a date are
  dropped, because on real pages those were menu entries.
- At most 100 items per company, newest first, one per link.
- A site that refuses (401, 403, 429) is not retried until the next day, and the client name is never
  disguised. If nothing is found, the tab shows a link to the page.
- **Safety:** only `http` and `https`; every host, including each redirect (at most 5), must resolve to
  public addresses only, reusing `isPrivateAddress` plus link-local and `0.0.0.0/8`. Titles are plain
  text. Item links must be `http` or `https`.

## Calculations

One pure function set, written twice as the project does for every shared number:
`src/utils/companyReports.ts` and `core/calc/CompanyReports.kt`, both tested against
`test-fixtures/company-reports/cases.json`. A rule changed in one must change in the other.

- **Shares held on a date:** lots bought on or before it and not sold by it. A lot is sold only if
  `sellPrice != null && sellDate`, the rule used everywhere else.
- **EBITDA** = EBIT + depreciation, only when both exist.
- **Free cash flow** = operating cash flow + investment spending (a negative number), only when both
  exist.
- **Cash flow of banks and lenders** mostly shows deposits and loans moving, and swings from large plus
  to large minus. A company with no EBIT in any period gets that note beside its cash flow figures.
- **Per share** = figure / shares at period end. If a period has no share count, use the latest
  earlier one no more than 12 months old.
- **My slice** = per share × my shares:
  - *Charts and history* use the shares held on the last day of each period.
  - *Overview table* uses the latest full year and the shares held **today**, and says so. Without
    this, a company bought after its last financial year would show nothing for up to a year.
- **CZK** uses the rate at the period's end date, each period from its own currency code. The existing
  `makeConvertAt` in both apps falls back to today's rate when an old one is missing. Here that would
  be a silent error, so a missing rate shows "no rate" instead. The same goes for P/E.
- **P/E** converts the price into the reporting currency at the same date. Prices come from
  the existing history fetch (`fetchYahooHistory`, `HistoryClient.fetchHistory`): daily for the last
  5 years, weekly for older periods.
  - Year: price at year end / EPS of that year.
  - Quarter: price at quarter end / EPS of the last four quarters, only if all four exist in a row
    (period ends 80 to 100 days apart).
  - Now: live price / last four quarters, else the latest year. The label says which.
  - No P/E when EPS is zero or negative; show "loss".

### Doubtful values

Checked from the newest period back:

- Revenue more than 5 times larger or smaller than the next newer accepted period: that period is
  hidden and marked "source value looks wrong", with the raw value shown on hover or tap. If the newest period is
  the wrong one, the older ones get marked instead. That is visible, not silent, and the raw values
  are still there.
- Share count changed by a factor of 1.8 or more: per share, my slice and P/E are hidden for the older
  periods and marked "share count changed, possible split". Real capital increases of 1.6 occur, so
  the limit is above that. A 3-for-2 split is not caught.

One share in the app is taken to be one ordinary share of the company. That is true for every ticker
tested, including the one foreign share certificate. It must be checked by hand if another certificate
is ever added.

## Screens

The same in both apps:

- The tab follows the selected portfolio and has two switches: whole company, per share or my slice;
  own currency or CZK.
- A company's detail has Year or Quarter, one chart for a chosen figure (revenue, EBIT, EBITDA,
  earnings, EPS, P/E, operating, free or net cash flow, or price at period end), the existing price
  chart, a table of all figures, and the news. The table also serves anyone who cannot read the chart.
- The existing price chart stays in the trading currency, because it converts old prices at today's
  rate. "Price at period end" is converted at that date's rate.
- Missing periods are empty places in the chart, never zero.
- Tickers the source knows nothing about are listed in one line, not as empty rows.
- States: loading, never collected yet, one company failed with its last good data and date still
  shown, server unreachable.

### Web

A `Positions | Reports` switch under the portfolio tabs, kept per browser in
`localStorage['stock_tracker_view']`. The tab renders inside `PortfolioContent`, which already has the
lots and live prices. Charts use Recharts, styles go in `App.css`, and the table scrolls inside its own
box on narrow screens.

```
 [ Positions ]  [ Reports ]                                       checked today 06:00  [Refresh]
 Whole company | Per share | My slice        Own currency | CZK

 Company    Year to   Revenue  EBIT  EBITDA  Earnings  EPS  P/E  Cash flow: operating  free  net
 Company A  Dec 2025     …       …      …        …      …    …                  …       …     …
 Bank B     Dec 2025     …    no data no data    …      …    …                  … (i)   …     …
   My slice: latest full year at the shares you own today
 No company figures: XXXX
```

Asked for by the owner on 2026-12-23, after seeing the first version: colour and clearly visible lines
between the columns, only in Reports, so the tables are easier to read. Results are blue `#3b82f6`,
price is orange `#d97706`, cash flow is turquoise `#0ea5a0`, with a heavier line between the groups.
Negative amounts and "loss" are red. Bars take the colour of their group. The Android tab uses the same
three colours.

### Android

A fourth bottom tab, `Reports`, between Portfolio and Settings. It shares the portfolio picked on the
other tabs. One card per company as elsewhere in the app, not a wide table. Tapping a card opens the
detail as its own screen, like a position.

```
 Whole company | Per share | My slice
 Own currency | CZK            checked 06:00
 +--------------------------------------+
 | (logo) Company A          to Dec 2025 |
 | Revenue  …    EBIT  …    EBITDA  …    |
 | Earnings …    EPS   …    P/E     …    |
 | Cash flow                             |
 | Operating …   Free  …    Net     …    |
 +--------------------------------------+
 Insights   Portfolio   [Reports]   Settings
```

- **Data:** `ReportsApi` on the existing `buildPersistRetrofit`. The last answer is kept as one file in
  the app's private storage, so the tab opens offline and shows its date. No database change.
- **When:** on opening the tab if the kept answer is over an hour old, and by a Refresh button, which
  also asks the server for a run.
- **Offline:** company figures, per share and my slice in the company's own currency work from the kept
  answer. CZK and P/E need old rates and prices from the internet, so they say so.
- **Own view model,** so opening Reports never recalculates the portfolio list.
- **Chart:** a small `BarChart` in `core:designsystem/chart`, because the existing line charts cannot
  show a missing period.
- **Extra states:** no server set, with a pointer to Settings; key refused (401); server too old, saying
  it needs an update. An old server does not answer 404 here: its page fallback answers
  `GET /api/reports` with 200 and `text/html` (checked on the live one, 2026-12-23), so anything that
  is not JSON counts as too old.
- News opens in the phone's browser. Editing a news address needs a connection.

## Tests

- **Calculations, one shared table for both apps:** shares held around buy and sell dates; EBITDA and
  free cash flow with one part missing; the bank note; four quarters with a hole; negative EPS; price
  and report in different currencies; a missing rate; a mislabelled year 14 times too big; a 1.6
  capital increase kept and a 2-for-1 split caught.
- **Server:** merge keeps old quarters and never erases with empty values; damaged file; routes need the
  key; a collector that crashes or hangs leaves `/api/health` and `/api/persist` answering.
- **News:** a recorded feed and recorded pages with invented company names; a private address and a
  redirect to one are refused.
- **Web screen:** the Playwright layout test at all five widths with a made-up `/api/reports` answer, so no
  test reaches the network.
- **Android:** the API answer against a local test server; the file cache with no connection; cards and
  detail in the layout matrix (320, 360 and 411 dp, font scale 1.0 to 2.0) and one golden picture; by
  hand on the emulator with the server on, off and too old.
- **On real data before deployment:** the figures in the private note match, and the mislabelled year is
  hidden.

## Release

Two steps, each usable on its own:

1. **Server and web:** image to Docker Hub, then the NAS, with the same container settings as today.
2. **Android:** a new APK, only after step 1 is live, because the tab needs the new routes.

Collecting starts with step 1, so no quarters are lost while Android is being built. Going back to the
previous image is safe: it ignores `reports.json` and `store.newsSources`. Update `CLAUDE.md` with the
tab in both apps, the routes, the storage file and the source's traps.

## Left to the builder

Component split, wording of empty states, the exact date
formats read from news pages, the length of pauses between requests, and whether the two switches are
remembered.
