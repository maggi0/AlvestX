# Implementation roadmap

## Phase 1 — Foundation
- [x] Spring Boot API, Flyway, PostgreSQL/pgvector Compose service.
- [x] Next.js dashboard shell and API proxy.
- [x] Project instructions, architecture, and roadmap.
- [ ] Run builds in a tool-enabled environment and add PostgreSQL-backed integration coverage.

## Phase 2 — Focused daily collection (in progress)
- [x] Empty-by-default active watchlist and a separate SEC CIK/exchange market-wide universe; user watchlist membership does not control universe ingestion.
- [x] Streamed SEC CompanyFacts bulk archive ingestion with ETag caching, per-CIK checkpoints, retryable failures, and shared SEC request pacing.
- [x] SEC submissions/XBRL adapter, Tiingo daily EOD adapter, optional plan-configured FMP adapter.
- [x] Market-wide Alpaca Basic IEX EOD prices with explicit feed provenance, shared request pacing, retryable gaps, and resumable date-range backfill.
- [x] Provider attempt accounting, run records, retry/pacing, date-aware idempotence, trading calendar, and observed-data UI.
- [x] Mocked provider response and US trading calendar unit tests.
- [ ] PostgreSQL-backed ingestion coverage and deployment security.
- [ ] SEC 13F manager-filing discovery and CUSIP resolution for watched issuer holdings; issuer CIK polling cannot supply this relation.
- [ ] Extend Form 4 extraction to derivative transactions and validate fixtures against filing variants.

## Phase 3 — Research and discovery
- [x] Normalize standard SEC CompanyFacts statement concepts and calculate reproducible period-aware ratios; custom filing concepts and segments remain Stage 2.
- [ ] Technical indicators from persisted daily prices.
- [ ] Configurable factor scoring with values, dates, weights, and missingness.
- [x] Precomputed normalized SEC metric projection, metric registry, validated nested-filter API, pagination/sorting, CSV export, and market-wide screener UI.
- [x] Broad IEX-only close/volume filters, latest-date coverage, and explicit price freshness in the market-wide screener.
- [x] Persistent saved screens, company comparisons, and ten source-backed presets; currently two presets are executable and the other eight show their missing-data requirements.
- [ ] Valuation snapshots, point-in-time historical screening, and consolidated-market price coverage.

## Phase 4 — Portfolio and risk
- [ ] Transaction-sourced portfolios, holdings/cash, realized/unrealized returns, dividends.
- [ ] Performance series, benchmark comparison, concentration and risk measures.

## Phase 5 — AI infrastructure
- [ ] Provider-neutral Spring AI configuration with Ollama first.
- [ ] Read-only data tools, typed output, citations, execution logs, limits/timeouts, and usage accounting.
- [ ] Document ingestion and RAG with source/date metadata; prevent look-ahead in historical contexts.

## Phase 6 — Specialized research agents
- [ ] Add agents only after source coverage and persisted research workflows are reliable.
- [ ] No trade execution capabilities.

## Phase 7 — Quant research
- [ ] Point-in-time datasets, feature engineering, leakage controls, reproducible backtesting, evaluation, and only then Python ML/MLflow.

## Phase 8 — Operational maturity
- [ ] CI, authentication, deployment hardening, observability and backups. Add Redis/Kafka/Kubernetes only when measured needs justify them.
