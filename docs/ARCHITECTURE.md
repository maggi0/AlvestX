# AlvestX architecture

## Current deployment shape

```text
Browser -> Next.js UI (:3000)
              | same-origin API proxy
              v
        Spring Boot modular monolith (:8080) <---- SEC / Tiingo / Alpaca IEX / optional FMP
              | JDBC / Flyway
              v
        PostgreSQL + pgvector (:5432)
```

The UI manages an empty-by-default ticker watchlist and a separate SEC market-wide screener. Security detail pages show stored prices, normalized SEC facts, filings, and insider observations; Tiingo prices and detailed filing polling remain watchlist-scoped, while Alpaca Basic IEX EOD bars cover the active SEC universe and options remain volume-gated. IEX-only prices are not consolidated US-market data, and the application does not derive valuation multiples from them. `/api/health` is an application liveness endpoint; `/actuator/health` includes configured health contributors. Flyway owns schema changes. PostgreSQL stores the company/security universe, watchlist membership, provider observations, ingestion jobs, precomputed screening metrics, saved screens, and future vector-backed document chunks.

## Backend module boundaries

Packages are introduced with working capabilities, rather than generated empty module scaffolding. Keep domain rules out of controllers; controllers map HTTP DTOs to application services. Provider clients belong behind ingestion/application boundaries.

| Module | Responsibility |
|---|---|
| `platform` | Health, security configuration, runtime configuration, shared technical concerns only. |
| `auth` | Identity, sessions, authorization; not implemented. |
| `company` | Company identity, SEC CIK, ticker/exchange mapping, market-wide universe status, active watchlist membership. |
| `marketdata` | SEC ticker universe and bulk CompanyFacts ingestion, SEC submissions/XBRL adapter, Tiingo watchlist prices, Alpaca IEX universe bars, trading calendar, scheduled runs, provider usage. |
| `fundamentals` | SEC XBRL facts and optional FMP metric observations with filing-period and source provenance. |
| `ownership` | Insider filings and manager-reported 13F positions; issuer/manager matching remains a follow-up because 13F filers are not the watched issuers. |
| `options` | Option contracts, chains, quotes, Greeks, and observation timestamps. |
| `screening` / `analysis` / `signals` | Reproducible filters/calculations and dated, explainable factor outputs. |
| `portfolio` / `risk` | Transaction-sourced holdings/performance and portfolio exposures/risk. |
| `research` / `knowledge` | Reports/documents, chunking, embeddings, retrieval, citations, temporal relevance. |
| `agents` | Configurable read-only agents, tool permissions, orchestration, run/usage records. |
| `notifications` | User alerts based on persisted events/signals. |

## Data integrity and provenance

Use explicit instrument identifiers (exchange + ticker) and issuer CIKs, not ticker alone. Normalize provider payloads before persistence. Retain source provider and original identifier, retrieval timestamp, observation/reporting date, currency and units, and quality state. Model unavailable data distinctly from zero. Keep historical facts time-aware to avoid look-ahead bias. Use `BigDecimal` for monetary and ratio arithmetic. Make ingestion idempotent and retain enough run metadata to diagnose retries and corrections.

Detailed issuer filing polling and Tiingo daily-price collection select active watchlist securities. Alpaca stock EOD collection requests IEX bars for active SEC-universe listings in batches of 100, writes the feed and raw adjustment provenance to `daily_prices`, and uses a shared 320 ms request limiter. Its resumable backfill is user-queued and reports `PARTIAL` when observations are missing. The Alpaca options collector refreshes unknown/stale underlying volume and requests option chains only when the latest provider-reported daily volume exceeds the configured threshold; volume may be IEX-only if no Tiingo bar exists. A separate SEC bulk CompanyFacts job refreshes the SEC ticker universe and normalizes facts for active mapped listings without changing watchlist membership. `data_sources` identifies provider-originated rows; `provider_api_usage`, `ingestion_runs`, and `sec_bulk_ingestion_jobs` record request/job outcomes. Observations preserve raw provider records and use database uniqueness keys for idempotence. Issuer CIK polling does not crawl all 13F managers. Tiingo starts at the latest trading day and uses only a short recovery window. FMP is optional and its endpoint paths are explicitly configured per subscription.

## AI boundary

Add Spring AI only when a grounded research use case is ready. Agent definitions should configure model/provider, instructions, temperature, allowed read-only tools, timeout, and structured response schema. Tool results—not model prose—are authoritative facts. Reports must cite persisted sources/calculations and identify missing/stale inputs. Vector retrieval augments context (RAG); it does not train a model. Keep orchestration replaceable until actual workflows justify a framework such as LangGraph.

## API conventions

- Prefix application APIs with `/api`.
- Health endpoints are operational interfaces, not financial APIs.
- Use request/response DTOs, validation, stable error shapes, and explicit date/currency units.
- Watchlist: `GET/POST /api/watchlist`, `PATCH/DELETE /api/watchlist/{id}`.
- Screener: `GET /api/screener/summary`, `GET /api/screener/metrics`, `GET /api/screener/presets`, `POST /api/screener/query`, `POST /api/screener/compare`, and `POST /api/screener/export`.
- Saved screens: `GET/POST /api/screener/saved-screens`, `PUT/DELETE /api/screener/saved-screens/{id}`; currently shared at the instance level because authentication is not implemented.
- Alpaca price backfill: `POST/GET /api/admin/data-ingestion/alpaca/prices/backfill`.
- SEC market-wide ingestion: `POST /api/admin/data-ingestion/sec-market-wide/run`, `GET /api/admin/data-ingestion/sec-market-wide/status`.
- Ingestion operations: `POST /api/ingestion/run` queues all collectors; `GET /api/ingestion/runs` and `GET /api/ingestion/usage` show outcomes and provider attempts.
- Comparable source differences: `GET /api/ingestion/conflicts`.
- Keep browser origins/configuration explicit; the frontend uses a same-origin server-side proxy.

## Security status

Starter security is permissive for local UI/API development. There is no authentication. Do not deploy publicly. Before deployment, implement identity/authorization, restrictive CORS, secret management, rate limits, secure logging, and migration/back-up operations.
