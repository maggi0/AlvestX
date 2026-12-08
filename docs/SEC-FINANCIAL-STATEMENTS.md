# SEC normalized financial statements (Stage 1)

AlvestX continues to treat SEC EDGAR as the source of reported financial facts. The collector stores the original CompanyFacts payload in `sec_xbrl_facts`; normalized observations and reproducible calculations are stored separately in `normalized_financial_metrics`. The existing raw-facts research view remains available as an advanced explorer.

## Coverage and mapping

The initial normalization covers standard SEC `us-gaap` and selected `dei` concepts from active watchlist companies' 10-K, 10-K/A, 10-Q, and 10-Q/A facts. It does not import historical market prices or call FMP for statement values. Every normalized observation retains the SEC taxonomy and concept, unit/currency, period dates and type, fiscal year/period, filing form/date, accession, source URL, raw fact references, and quality state.

Mappings are explicit and configurable in `application.properties` under `providers.sec.financial-metrics.concepts.*`. Each value is an ordered, comma-separated list of exact `taxonomy:tag` identifiers. The order does not resolve conflicting facts: facts that map to the same metric and filing context but disagree are marked `CONFLICTING_MAPPING` and are not used in calculations. Values with an unexpected unit or instant/duration period are rejected from normalization, while their raw XBRL facts remain stored.

CompanyFacts facts do not include the full Inline XBRL context or company-specific taxonomy facts. The `context_dimensions` field currently preserves CompanyFacts frame metadata and any dimensions included by that provider response; full filing-level custom taxonomy and segment extraction is deferred to Stage 2.

## Period handling and calculations

- Instant balance-sheet facts remain instantaneous and are never summed.
- Reported duration facts are classified as standalone quarter, annual, or cumulative based on their actual period dates, not calendar-year labels.
- Standalone quarters are derived only when an eligible cumulative fact and its prior cumulative/quarterly fact share the metric, currency, fiscal year where supplied, and period start. Q4 is derived from the annual filing and the latest eligible year-to-date fact.
- TTM flow values are produced only from four standalone quarters spanning 330–380 days. The source rows and formula are retained separately from the reported observations.
- Growth and ratios are calculated only when the necessary inputs, dates, and compatible currencies are present. Calculated rows include their formula and source fact references. Missing inputs remain unavailable; no zero fill is applied.
- Where a period is restated, source observations remain append-only and the research API selects the newest filing version for that period. Users can inspect the original facts in the raw explorer.

Derived formulas include revenue growth, margins, EBITDA (operating income plus reported depreciation and amortization), free cash flow (operating cash flow less absolute capital expenditures), liquidity and leverage ratios, net debt, interest coverage, ROE, ROIC when its required inputs are available, diluted-share growth, and stock-based compensation as a share of revenue. Ratio values are decimals (for example, `0.25` means 25%); the returned formula names the calculation.

## Research API and UI

The stock details page presents income statement, balance sheet, cash flow, and financial-ratio groups with quarterly (latest eight), annual (latest three), or TTM period selection. Each row includes units/currency, reporting period, filing date and form, SEC filing link, source concept, and calculated formula or data-quality state. The API returns a numeric `value` and an exact decimal-text `valueExact` for lossless display.

```http
GET /api/research/data?view=financial-statements&ticker=AAPL&period=quarterly&limit=1000
GET /api/research/data?view=financial-statements&ticker=AAPL&period=annual&limit=1000
GET /api/research/data?view=financial-statements&ticker=AAPL&period=ttm&limit=1000
GET /api/research/data?view=statements&ticker=AAPL&limit=100
```

The raw `statements` view is intentionally retained for detailed XBRL research. Stage 1 does not yet include filing-level custom concepts, segment reporting, filing text extraction, expanded Form 4 parsing, or 13F manager discovery; those are Stage 2 and Stage 3 work.