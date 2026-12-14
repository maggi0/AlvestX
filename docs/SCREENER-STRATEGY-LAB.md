# Screener and strategy research

## Screener usability

The stock screener exposes the SEC-covered company universe independently from the watchlist. Search by ticker or company name is available from the dashboard, screener and company pages. Screener columns can be selected; quick-add buttons add common revenue, growth, margin, free-cash-flow and call-open-interest filters.

Open-interest values are date-stamped Alpaca contract observations (`option_open_interest_observations`). They use the provider-reported `open_interest_date`, never the underlying daily-bar date. The migration backfills any reported dates already present in contract metadata or option observations. New collection runs archive OI snapshots even when the reported OI date differs from the requested historical bar date. The screener displays latest call/put OI, put/call OI ratio and call-OI change across contracts observed on both dates, with the reported date and provider in metric provenance.

Options ingestion processes active securities in the SEC universe in bounded, rotating batches, prioritizing the watchlist but not depending on it. New SEC listings are picked up automatically as they become active. Coverage expands over successive EOD polls; until a security has provider-reported observations, its option metrics remain unavailable rather than zero. Contract selection still limits coverage to configured expirations, strikes, and a maximum number of contracts per underlying.

## Strategy Lab

- `GET /api/strategies/coverage` reports stored option-history and price coverage.
- `GET /api/strategies/metrics` returns the approved signal metrics, units, availability and descriptions. Market/news sentiment is listed as unavailable until a provider is integrated.
- `POST /api/strategies/compare` accepts 2–6 rules with a name, 1–8 metric conditions, an `AND`/`OR` combination and a holding period. Optional `candidatePage` and `candidatePageSize` fields page through matching securities (defaults: 0 and 25; maximum page size: 100). Supported inputs include one- and five-session share returns, 20-session average-price distance, selected-contract call OI change and put/call OI, and reported Form 4 P-code acquisitions / S-code dispositions in the prior 30 days. Metric identifiers and operators are allowlisted; values are bound parameters.
- Each strategy result includes `qualifyingStockCount` and `qualifyingStocks`, evaluated against each security's latest available stored signal date. Candidate rows include ticker, exchange, company, signal date, archived close and the values for the rule metrics; the date may be older than today and is shown explicitly. This discovery result is separate from completed holding-period outcomes, which still require subsequent stored prices.
- A signal is evaluated on stored daily-price dates. Missing inputs remain null and cannot satisfy a condition. Call-OI change requires at least 3 matched selected call contracts with observations no more than 7 calendar days apart. Insider rules use filings submitted by the signal date to avoid using later-published information. Entry is the next stored underlying close; exit is the close after the configured subsequent stored sessions.
- Results compare historical, unadjusted underlying-share price outcomes. They are not options P&L, a point-in-time managed portfolio, or a recommendation; signals may overlap. The app does not place orders and does not model transaction costs or slippage.

## Company historical data

- `GET /api/research/data?view=history-dates&securityId=...` lists dates and datasets with archived observations for that company/security.
- Research views accept `asOfDate=YYYY-MM-DD`; records with publication/observation dates after that cutoff are excluded. The company page defaults to the latest available archive date and allows older dates to be selected.
- Daily prices, options bars/OI, filings, raw SEC facts, normalized SEC metrics, fundamentals and Form 4 data are date-filtered where their source timestamps support it. Option contract metadata is the latest metadata snapshot, not an archived daily history. The data view is a cutoff over collected records, not a reconstruction of every fact publicly available at a historical instant; unfiled SEC facts without a filing date are not included under an as-of cutoff.
- Coverage remains limited to data actually collected for that security. An empty dataset means no stored observation was found, not a zero value.

Data and endpoint availability are local-development features; do not expose the permissive starter API publicly before authentication, authorization, CORS and deployment configuration are reviewed.