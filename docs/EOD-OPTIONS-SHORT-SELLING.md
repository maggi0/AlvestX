# End-of-day options and short-selling ingestion

Alpaca and FINRA collection is optional. Empty credentials do not prevent application startup or affect SEC EDGAR, Tiingo, or FMP jobs. Configure credentials in `.env`, then restart the API.

## Configuration

```dotenv
ALPACA_API_KEY=
ALPACA_API_SECRET=
ALPACA_OPTIONS_FEED=indicative
ALPACA_TRADING_BASE=https://paper-api.alpaca.markets/v2
ALPACA_OPTIONS_MIN_DTE=7
ALPACA_OPTIONS_MAX_DTE=90
ALPACA_OPTIONS_STRIKE_BAND_PERCENT=0.20
ALPACA_OPTIONS_MAX_CONTRACTS_PER_UNDERLYING=80
FINRA_API_CLIENT_ID=
FINRA_API_CLIENT_SECRET=
FINRA_API_BASE_URL=https://api.finra.org
FINRA_API_VERSION=1
FINRA_AUTH_MODE=auto
EOD_AVAILABILITY_BUFFER=PT5H
EOD_POLL_INTERVAL=PT1H
FINRA_SHORT_INTEREST_CRON=0 50 17 * * MON-FRI
```

`ALPACA_OPTIONS_FEED` accepts `indicative` or `opra`. The configured lowercase feed value is stored on each observation. Indicative data must not be presented as consolidated OPRA data. OPRA data requires the appropriate Alpaca subscription. Expiration and strike limits configure a near-the-money selection from active contracts; calls and puts are selected where available, with up to the configured per-underlying limit. The current selector prioritizes distance to the underlying close and then contract open interest.

FINRA credentials, when used, must be an active API Client ID and API Client Secret provisioned in the FINRA API Console, not the FINRA website login. `FINRA_AUTH_MODE=auto` uses OAuth when both credentials are set and anonymous requests when neither is set; `oauth` requires both, and `none` disables OAuth. Before querying data, the client retrieves and validates the selected dataset metadata, then sends FINRA's `Data-Version` header and filters using its documented `equal`/`greater` operators. An OAuth 400 can indicate malformed, expired or unrecognized credentials; the error log includes FINRA's structured OAuth error when supplied. It does not contact providers during application startup.

`ALPACA_TRADING_BASE` is the Alpaca Trading API base through `/v2`; the options adapter appends `/options/contracts`. The default is `https://paper-api.alpaca.markets/v2`, matching Alpaca's [Get Option Contracts endpoint](https://docs.alpaca.markets/us/reference/get-options-contracts). For live account credentials set it to `https://api.alpaca.markets/v2`. A 401 means Alpaca rejected the credentials for the configured host; verify the key and secret were copied as a matching pair and that the host matches their environment.

## Scheduling and retry behavior

The EOD workflow uses `America/New_York`, the existing US equity holiday calendar, and a configurable buffer after the regular 4:00 PM close. It runs on an hourly poll by default. On a weekend or holiday the poll can retry the latest eligible trading date. A security/date marked successful is not requested again. Empty FINRA daily-volume results remain pending so later polls can retry delayed publication; provider errors are recorded as failed and retried. Alpaca stores a separate state for each security and date.

FINRA short interest uses its own configurable weekday cron schedule in `America/New_York`. The default check is 5:50 PM ET. It queries a rolling settlement-date window and inserts new provider records and revisions idempotently; repeated unchanged rows do not create duplicates. The query schedule can be changed without changing the daily volume job.

## Data sources and verified field limits

Alpaca's historical option bars endpoint is `GET /v1beta1/options/bars` and supports `1Day` bars with OHLC, volume, trade count, and VWAP. Contract metadata is fetched through `GET /v2/options/contracts`; the response may encode numeric values such as strike price and open interest as strings. Only bar data is stored as the historical daily observation. Latest snapshot quotes, trades, IV and Greeks are not assigned to a prior observation date. Open interest is copied into an observation only when Alpaca's `open_interest_date` matches that observation date; otherwise it remains unavailable for that date.

- [Alpaca historical option data](https://docs.alpaca.markets/us/docs/historical-option-data)
- [Alpaca historical option bars](https://docs.alpaca.markets/us/reference/optionbars)
- [Alpaca option contracts](https://docs.alpaca.markets/us/reference/get-options-contracts)
- [Alpaca option snapshots](https://docs.alpaca.markets/us/reference/optionsnapshots)
- [Alpaca option chain](https://docs.alpaca.markets/us/reference/optionchain)

FINRA daily short-sale volume uses the `otcMarket/regShoDaily` dataset and preserves its `marketCode` and `reportingFacilityCode` rows. It is not consolidated into a market-wide figure: facility reports can overlap, so the UI keeps them separate. Ratios and 5-observation averages are calculated per security, market, and reporting facility. Short interest uses `otcMarket/consolidatedShortInterest`, filters out rows whose market class is `OTC`, and stores settlement observations and provider revisions. The dataset response does not provide a publication date; the database leaves it null and exposes retrieval time separately.

- [FINRA API documentation](https://developer.finra.org/docs)
- [FINRA data catalog](https://developer.finra.org/catalog)
- [FINRA Query API](https://developer.finra.org/products/query-api)

## Storage and API

Migration `V10` adds `option_contracts`, append-only `option_daily_observations`, `daily_short_sale_volume`, `short_interest_observations`, and per-provider/security/date EOD state. Migration `V11` adds request duration, provider request ID, ticker, and record counts to provider request diagnostics, plus ingestion counters. Source payloads and retrieval times are retained. Option summaries and premium values are calculated from collected observations; estimated premium is daily volume × VWAP × contract multiplier. The selected-contract universe is limited by configuration, so these totals are not the complete options market.

Read views are exposed at `GET /api/research/data?view=...`, filtered by `ticker` or `securityId`:

- `options-summary`, `options-concentration`, and `options`: contract activity, summary call/put volume and open interest, ratios, premium estimate, IV distribution, expiration/strike concentration, Greeks, quotes, and provenance.
- `short-volume`: daily FINRA facility rows, short and short-exempt ratios, prior-report change, and rolling average.
- `short-interest`: settlement-date observations, provider changes, average daily volume, days to cover, and retrieval time.
- `GET /api/ingestion/providers`: credential configuration, Alpaca feed, workflow descriptions, and latest run per provider.

The application does not infer position opening/closing, classify options trades as bullish/bearish, or label short interest as current-day data. No large historical backfill is performed.

## Enable and inspect

1. Copy `.env.example` to `.env` and add Alpaca and/or FINRA credentials.
2. Select the Alpaca feed entitled by the account. `indicative` is the documented starting default.
3. Configure the EOD buffer and polling interval to allow provider publication time.
4. Start with `docker compose up --build`.
5. Inspect `GET /api/ingestion/providers` or `GET /api/admin/data-providers/status`, `GET /api/ingestion/runs`, and the research views above. Provider request errors and retry attempts are recorded in provider usage and run history. Manually queue an Alpaca or FINRA run with `POST /api/admin/data-ingestion/alpaca/run` or `/finra/run`.

FINRA dataset field names are checked against the metadata endpoint before each dataset query; official mock metadata and sample responses confirm the current field projection. The implementation has not been verified against live credentials; subscription entitlements, field population, and publication timing remain account/provider dependent.
