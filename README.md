# AlvestX

AlvestX is an investment research and decision-support workspace, not an automated trading system. Daily collection is driven only by the active watchlist. The application does not seed or scan the US-listed market.

## Stack

- **Backend:** Java 25, Spring Boot 4, REST, JDBC, Flyway, Actuator.
- **Frontend:** Next.js App Router, React, TypeScript, Tailwind CSS.
- **Data:** PostgreSQL 17 with pgvector.
- **Providers:** SEC EDGAR, Tiingo, optional FMP, Alpaca for end-of-day options, and FINRA for periodic short interest and facility-reported daily short-sale volume.

See [architecture](docs/ARCHITECTURE.md), [provider setup and limits](docs/DATA-PROVIDERS.md), [roadmap](docs/ROADMAP.md), and [ADRs](docs/adr/).
See [end-of-day options and short-selling data](docs/EOD-OPTIONS-SHORT-SELLING.md) for provider endpoints, field limitations, schedules, and activation steps.

## Run with Docker Compose

1. Copy `.env.example` to `.env`.
2. Set `SEC_USER_AGENT` to an application name and monitored contact email. SEC EDGAR needs no API key.
3. Set `TIINGO_API_TOKEN` to enable daily prices. FMP is optional; set `FMP_API_KEY` and only the endpoint paths included in your plan. Set `ALPACA_API_KEY` and `ALPACA_API_SECRET` for options; set FINRA OAuth client credentials for short-selling data.
4. Build and start everything: `docker compose up --build`.
5. Open `http://localhost:3000`. API health is at `http://localhost:8080/api/health`.

The watchlist begins empty. Flyway applies migrations automatically. Use `docker compose down` to stop the stack. Add `-v` only when you intend to delete the PostgreSQL data volume.

## Manage the watchlist

Use the Watchlist panel in the app to add, pause, reactivate, or remove a ticker. Adding a ticker resolves its company, exchange, and 10-digit CIK from the SEC ticker/exchange directory. If a symbol exists on more than one exchange, enter the exchange name shown by the SEC directory (for example `Nasdaq` or `NYSE`). Unsupported or ambiguous mappings are returned as an error; they are not guessed.

The same operations are available through the REST API:

```http
GET    /api/watchlist
POST   /api/watchlist        { "ticker": "AAPL", "exchange": "Nasdaq" }
PATCH  /api/watchlist/{id}  { "active": false }
DELETE /api/watchlist/{id}
```

Deleting a watchlist row preserves its company/security identity and collected history. Deactivated securities remain visible but are excluded from all ingestion jobs. Add only the 100–200 companies you want to monitor; there is no market-wide importer.

## Collection schedules

- **SEC EDGAR:** polls active watchlist CIKs every six hours by default (`SEC_POLL_INTERVAL=PT6H`); each poll checks submissions and processes new 10-K, 10-Q, 8-K, Form 4, 13F-HR, and DEF 14A filings. New 10-K/10-Q filings trigger a Company Facts XBRL refresh. This is configurable and SEC does not require credentials, but `SEC_USER_AGENT` should include a monitored contact.
- **Tiingo:** starts after 8:30 PM `America/New_York` on US equity trading days. Set `INGESTION_COLLECT_ON_CLOSED_DAYS=true` in `.env` to let Tiingo and FMP collect on weekends and holidays using the latest trading date. SEC collection already runs on weekends. The scheduler uses the NYSE holiday calendar and IANA timezone rules for daylight-saving changes. Each active security is requested once per collection date. Failed and quota-limited items resume on later 15-minute polls. No historical price backfill runs; recovery is capped to seven calendar days.
- **FMP:** optional and scheduled at 8:00 AM `America/New_York` on weekdays. Only stable paths in `FMP_ENDPOINTS` are requested. The default budget is 200 requests/day; profile responses are cached for seven days per ticker and the request cursor rotates across remaining endpoints.
- **Alpaca options and FINRA daily short-sale volume:** polled at `EOD_POLL_INTERVAL` after the regular US market close plus `EOD_AVAILABILITY_BUFFER` (defaults: hourly, five hours). Polls on weekends retry pending reports for the latest trading date. Alpaca stores historical `1Day` bars only; latest snapshots are not collected or assigned to historical observation dates. FINRA short-sale rows remain distinct by market and reporting facility.
- **FINRA short interest:** checked on `FINRA_SHORT_INTEREST_CRON` in `America/New_York`, independent of the daily workflow. It stores newly returned settlement observations and revisions, excluding OTC market-class rows. The FINRA response does not supply a publication date, so the API/UI leave that field unavailable and show retrieval time.

See [provider documentation](docs/DATA-PROVIDERS.md) for current plan limits, endpoint entitlements, and important 13F scope details. Limits are plan-specific and can change.

## Data and operations

Prices, facts, filings, and fundamentals are append-only provider observations with raw JSON, source identifiers, dates, currency/units when supplied, retrieval time, and quality status. Repeated identical responses are idempotent; changed Tiingo values are retained as a new revision. Unknown values remain unavailable rather than being replaced with another provider's values.

Open **Collected data** from the research navigation to review provider observations. Each stock profile has separate end-of-day options, daily short-sale-volume, and periodic short-interest sections. The read-only API is `GET /api/research/data?view=prices&limit=100`; available new views are `options`, `options-summary`, `options-concentration`, `short-volume`, and `short-interest`. Provider configuration and latest run information are available at `GET /api/ingestion/providers` or `GET /api/admin/data-providers/status`.

- Recent execution records: `GET /api/ingestion/runs`
- Provider-specific runs: `POST /api/admin/data-ingestion/{fmp|alpaca|finra}/run`
- Job detail: `GET /api/admin/data-ingestion/jobs/{id}`
- Provider request counts and failures: `GET /api/ingestion/usage?days=30`
- Directly comparable FMP/SEC statement discrepancies: `GET /api/ingestion/conflicts`
- Compose logs: `docker compose logs -f api web postgres`

## Configuration

Provider credentials are optional at application startup. The API continues to serve the watchlist and SEC collection even when Tiingo or FMP credentials are empty. `.env.example` contains placeholders only.

FMP endpoint access depends on the subscription. Configure only paths allowed by that plan, for example:

```dotenv
FMP_API_KEY=replace-with-your-key
FMP_ENDPOINTS=profile,ratios-ttm,analyst-estimates?period=annual&page=0&limit=5
```

FMP will not be called unless both values are present. Its institutional ownership endpoints are plan-restricted; SEC EDGAR remains the filing source of record.

## Verify

- Backend tests: `mvn test`
- Frontend lint/build: from `frontend`, `npm run lint` and `npm run build`
- Compose configuration: `docker compose config`
- Container status/logs: `docker compose ps` and `docker compose logs api web postgres`

The database schema is PostgreSQL-specific. Unit tests use mocked provider responses; the existing H2 health test is not a PostgreSQL ingestion integration test.

## Current limitations

Authentication is not implemented and the local API permits requests. Do not expose it publicly. SEC submission polling only covers active issuer CIKs. 13F-HR documents are filed by institutional managers, so those filings do not appear in an issuer's submissions feed; full manager-to-watchlist position discovery still needs SEC 13F filing discovery plus CUSIP resolution. Form 4 currently extracts non-derivative transaction rows. These gaps are reported as missing coverage; the application does not fabricate institutional or insider values. AI agents, portfolio accounting, and trade execution are not implemented.
