# End-of-day options ingestion

Alpaca options collection is optional. Empty credentials do not prevent application startup or affect SEC EDGAR, Tiingo, or FMP jobs. Configure credentials in `.env`, then restart the API.

## Configuration

```dotenv
ALPACA_API_KEY=
ALPACA_API_SECRET=
ALPACA_TRADING_BASE=https://paper-api.alpaca.markets/v2
ALPACA_OPTIONS_MIN_DTE=7
ALPACA_OPTIONS_MAX_DTE=90
ALPACA_OPTIONS_STRIKE_BAND_PERCENT=0.20
ALPACA_OPTIONS_MAX_CONTRACTS_PER_UNDERLYING=80
ALPACA_OPTIONS_MAX_SECURITIES_PER_RUN=100
ALPACA_OPTIONS_RETRY_DELAY=PT1H
EOD_AVAILABILITY_BUFFER=PT5H
EOD_POLL_INTERVAL=PT1H
```

The historical option bars endpoint rejects an explicit `feed` query parameter. Because Alpaca does not report the feed used for a historical bar, observations store `not_reported`; AlvestX does not infer indicative versus consolidated OPRA provenance. Expiration and strike limits configure a near-the-money selection from active contracts; calls and puts are selected where available, with up to the configured per-underlying limit. The selector prioritizes distance to the underlying close and then contract open interest.

`ALPACA_TRADING_BASE` is the Alpaca Trading API base through `/v2`; the options adapter appends `/options/contracts`. The default is `https://paper-api.alpaca.markets/v2`, matching Alpaca's [Get Option Contracts endpoint](https://docs.alpaca.markets/us/reference/get-options-contracts). For live account credentials set it to `https://api.alpaca.markets/v2`. A 401 means Alpaca rejected the credentials for the configured host; verify the key and secret were copied as a matching pair and that the host matches their environment.

## Scheduling and retry behavior

The EOD workflow uses `America/New_York`, the existing US equity holiday calendar, and a configurable buffer after the regular 4:00 PM close. It runs on an hourly poll by default. On a weekend or holiday the poll can retry the latest eligible trading date. Collection covers active securities in the SEC company universe, not only the watchlist. When an exact-date Tiingo close is unavailable, the collector requests the exact-date Alpaca stock bar, archives it in `daily_prices` with Alpaca provenance, and uses that reported close for contract selection and strategy returns. Each poll processes up to `ALPACA_OPTIONS_MAX_SECURITIES_PER_RUN` securities, rotating through active SEC listings by least-recently-attempted time without watchlist filtering. This bounds provider usage while expanding market coverage over successive polls. Failed, pending, and `NO_DATA` attempts become eligible again after `ALPACA_OPTIONS_RETRY_DELAY`; recovery for earlier dates is limited to seven calendar days. Migration `V17` tracks the attempt time used by the fair queue.

## Data sources and verified field limits

Alpaca's historical option bars endpoint is `GET /v1beta1/options/bars` and supports `1Day` bars with OHLC, volume, trade count, and VWAP. Contract metadata is fetched through `GET /v2/options/contracts`; the response may encode numeric values such as strike price and open interest as strings. Contract metadata is stored independently from daily bar observations. Latest snapshot quotes, trades, IV and Greeks are not assigned to a prior observation date. Open interest is copied into an observation only when Alpaca's `open_interest_date` matches that observation date; otherwise it remains unavailable for that date.

- [Alpaca historical option data](https://docs.alpaca.markets/us/docs/historical-option-data)
- [Alpaca historical option bars](https://docs.alpaca.markets/us/reference/optionbars)
- [Alpaca option contracts](https://docs.alpaca.markets/us/reference/get-options-contracts)
- [Alpaca option snapshots](https://docs.alpaca.markets/us/reference/optionsnapshots)
- [Alpaca option chain](https://docs.alpaca.markets/us/reference/optionchain)

## Storage and API

Migration `V10` adds `option_contracts`, append-only `option_daily_observations`, and per-provider/security/date EOD state. Migration `V11` adds request duration, provider request ID, ticker, and record counts to provider request diagnostics, plus ingestion counters. Migration `V16` archives provider-reported open interest by contract and reported date; `V17` tracks the last options collection attempt for bounded market-wide scheduling. Source payloads and retrieval times are retained. Both the securities per run and contracts per security are limited by configuration, so these rows are not the complete options market.

Read views are exposed at `GET /api/research/data?view=...`, filtered by `ticker` or `securityId`:

- `option-contracts`: selected contract metadata, including contracts that do not yet have a daily bar observation.
- `options-summary`, `options-concentration`, and `options`: historical contract activity, calculated call/put summaries, estimated premium, and observation provenance.
- `GET /api/ingestion/providers`: provider configuration, Alpaca feed, workflow description, and latest run per provider.

The application does not infer position opening/closing, classify options trades as bullish/bearish, or imply that a selected contract list is a complete option chain. No large historical backfill is performed.

## Enable and inspect

1. Copy `.env.example` to `.env` and add Alpaca credentials.
2. Select the Alpaca feed entitled by the account. `indicative` is the documented starting default.
3. Configure the EOD buffer and polling interval to allow provider publication time.
4. Start with `docker compose up --build`.
5. Inspect `GET /api/ingestion/providers`, `GET /api/ingestion/runs`, and the research views above. The **Run collection** action includes Alpaca; it respects the configured EOD availability buffer. You can also queue Alpaca alone with `POST /api/admin/data-ingestion/alpaca/run`. Provider request errors and retry attempts are recorded in provider usage and run history.