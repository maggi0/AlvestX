# SEC market-wide universe and stock screener

## Scope and status

The market-wide universe is independent of `watchlist_items`. SEC ticker mappings supply company identities by CIK and securities by ticker/exchange; CIK is the stable company key and one company can have multiple security rows. Watchlist membership remains user-specific and controls Tiingo price, FMP, and detailed filing polling. Alpaca Basic IEX daily bars and volume now cover active SEC-universe listings independently, while options chains are still requested only above the strict configured volume gate of 10,000 shares. Missing or older-than-30-day volume is refreshed in bounded batches; observed low-volume securities are skipped for options and rechecked after the configured refresh interval. Importing the universe does not automatically add securities to the watchlist, and SEC CompanyFacts coverage is not restricted by market liquidity.

The current implementation delivers the initial SEC fundamentals screener stages: universe refresh, nightly CompanyFacts bulk ingestion, normalized/precomputed metric projection, metric registry, nested filters, pagination/sorting, and CSV export. The data sources are SEC EDGAR's official [`company_tickers_exchange.json`](https://www.sec.gov/files/company_tickers_exchange.json), [`company_tickers.json`](https://www.sec.gov/files/company_tickers.json), and [`companyfacts.zip`](https://www.sec.gov/Archives/edgar/daily-index/xbrl/companyfacts.zip). The normalizer reuses `sec_xbrl_facts` and `normalized_financial_metrics`; it does not replace SEC facts with FMP data.

## Ingestion and operating endpoints

- If no successful bulk job exists, application startup queues the initial universe refresh and CompanyFacts import. The bulk job streams `companyfacts.zip` to temporary disk storage, then parses one CIK JSON entry at a time; it does not load the ZIP or all companies into heap or make a separate HTTP request for every company.
- The scheduled default is 4:30 AM `America/New_York`; change `SEC_BULK_INGESTION_CRON` to match SEC archive publication timing.
- Run an initial or immediate import with `POST /api/admin/data-ingestion/sec-market-wide/run`. Check progress, status counts, ETag, the last processed CIK, and pending company failures at `GET /api/admin/data-ingestion/sec-market-wide/status`.
- `GET /api/screener/summary` reports active company/security counts, companies with a latest metric projection, latest-date IEX listing coverage/date, the last successful bulk update, and the latest job's processed companies/raw-fact count. `GET /api/screener/metrics` is the approved filter/sort registry with per-metric coverage counts.
- Requests use the configured descriptive `SEC_USER_AGENT`. The default SEC interval is 333 ms (about three requests/second), with a hard floor of 100 ms; a PostgreSQL-backed lease serializes requests across application instances. Transient errors use the existing retry/backoff boundary.
- ETag/Last-Modified conditional requests avoid downloading an unchanged archive. Interrupted stream I/O is retried, and each CIK is checkpointed independently of ZIP entry order so a resumed job does not repeat completed companies. Failed companies are recorded and retried; duplicate fact source identifiers are ignored by the existing unique key. A changed archive version resets the job checkpoint without deleting stored facts.
- If startup or a scheduled attempt encounters a still-valid ingestion lease while the latest bulk job remains `RUNNING`, the service rechecks after `SEC_BULK_LOCK_RETRY_DELAY` (default five minutes) and resumes from the persisted per-company checkpoint once the lease is available.
- `SEC_UNIVERSE_MINIMUM_RECORDS` is a safety floor against an incomplete/empty directory response; it is not the universe size or a hardcoded company target. If the mapping is below this floor or has ticker/CIK conflicts, existing securities are not bulk-inactivated.
- EOD Alpaca collection requests IEX daily bars across active SEC listings in 100-symbol batches after the configured availability buffer; shared API pacing has a 320 ms minimum interval. `market.iex_eod_close` and `market.iex_eod_volume` preserve the provider date and IEX source, are filterable/sortable, and must not be interpreted as consolidated-market data.
- Historical price ranges are user-queued with `POST /api/admin/data-ingestion/alpaca/prices/backfill` (`startDate`, `endDate`) and monitored with the matching `GET`. Backfill is resumable and limited to 365 calendar days per job by default; `PARTIAL` means one or more symbols had no usable bar or a failed request.

SEC public data does not require an API token. Replace the sample `SEC_USER_AGENT` contact with a monitored, valid address before operating the collector. Keep the API private until authentication, authorization, CORS, and deployment secrets are reviewed, per the repository security boundary.

## Screener API

`POST /api/screener/query` accepts a recursively nested filter tree. Metric IDs are allowlisted by the registry; values, ticker searches, exchanges, pagination, and sort identifiers are parameterized/validated. Ratio/percentage metrics are stored as decimal ratios and filter inputs for `percent` units use percentage points, so `20` means 20%.

Saved screens persist the filter tree, search text, sort, and selected columns as JSONB. Use `GET /api/screener/saved-screens`, `POST /api/screener/saved-screens`, `PUT /api/screener/saved-screens/{id}`, and `DELETE /api/screener/saved-screens/{id}`. The current starter has no authenticated user model, so these saved screens are shared by all users of the instance; do not expose this API publicly until authentication and per-user authorization are implemented. Presets needing unavailable market valuation, insider, institutional, sector, or historical-trend metrics remain visibly disabled.

`GET /api/screener/presets` returns ten named preset definitions. The current data supports two executable presets: `Strong Balance Sheet + Growth` (current ratio > 1.5 and revenue growth > 10%) and `High Revenue Growth + Low Dilution` (revenue growth > 20% and diluted share growth < 5%). The other eight are visible but disabled with the missing data requirement; presets are criteria passed through the normal screener query, never fixed result sets. Percent thresholds are expressed in percentage points.

Select two to five current result listings to compare them with `POST /api/screener/compare` and `{ "securityIds": [11, 12] }`. The response contains the same latest normalized SEC metric provenance, collected selected-contract open-interest values, and latest IEX close/volume observations as the screener. The comparison view shows each metric's own period, unit/currency, and source; it does not normalize different currencies or reporting periods and does not display unavailable valuation, insider, or 13F values as zero.

```json
{
  "search": "cloud",
  "filters": {
    "operator": "AND",
    "conditions": [
      { "metric": "ratios.revenue_yoy_growth", "operator": "GT", "value": 20 },
      {
        "operator": "OR",
        "conditions": [
          { "metric": "ratios.gross_margin", "operator": "GT", "value": 40 },
          { "metric": "cashflow.free_cash_flow", "operator": "GT", "value": 0 }
        ]
      }
    ]
  },
  "sort": { "metric": "ratios.revenue_yoy_growth", "direction": "DESC" },
  "page": 0,
  "size": 25
}
```

The response contains security/company identifiers, the current page, total listings, and a metric object with exact decimal text, unit/currency, period, filing/accession/source URL, provider, formula, quality, and calculation version. `POST /api/screener/export` exports all filtered rows up to a 10,000-row cap. Screener metrics come from indexed `company_metric_latest`, not raw XBRL scans per query.

## Available data and important limits

The registry only exposes precomputed metrics that the current SEC mappings can produce: revenue and growth, assets/cash/debt, margins/returns, operating cash flow, capital expenditures, free cash flow, selected leverage/liquidity ratios, SBC, repurchases, and dividends. Duration metrics in the screener use TTM values when four consecutive standalone quarters are available; explicitly quarterly growth and weighted-average share metrics stay quarterly, and balance metrics stay point-in-time. Metrics without their required period remain unavailable rather than falling back to a differently sized period. Missing input facts are not filled with zero, and conflicting mapped facts are not used in calculations. Historical normalized source observations remain separate from the latest projection and preserve filing dates/accessions; the initial UI is not a point-in-time historical screener.

The SEC CompanyFacts bulk archive does **not** provide current share prices, trading volume, market cap, enterprise value, beta, price performance, or analyst estimates. Alpaca Basic IEX daily closes and volume now support broad price screening, with latest price dates visible per listing and coverage summarized in the screener. These are IEX-only observations, not consolidated US-market data, and no market capitalization, enterprise value, or valuation ratios are calculated because SEC-reported shares are not real-time shares outstanding. Daily prices are archived; historical IEX backfill is user-queued and resumable through the Alpaca price-backfill endpoints. Forward estimates, richer market metrics, sector/industry metadata, insider aggregation, institutional 13F changes, presets requiring unsupported inputs, and point-in-time screening remain follow-up stages.

13F observations, where present from the existing issuer filing collector, are quarterly disclosure snapshots and must never be treated as real-time institutional ownership. The market-wide bulk job does not yet discover 13F manager filings.