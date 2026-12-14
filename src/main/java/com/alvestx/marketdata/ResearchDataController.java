package com.alvestx.marketdata;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Read-only views over archived provider observations. */
@RestController
public class ResearchDataController {
    private final JdbcTemplate jdbc;

    public ResearchDataController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @GetMapping("/api/research/data")
    public List<Map<String, Object>> data(@RequestParam String view,
            @RequestParam(required = false) String ticker,
            @RequestParam(required = false) Long securityId,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "quarterly") String period,
            @RequestParam(required = false) LocalDate asOfDate) {
        int bounded = Math.max(1, Math.min(limit, "financial-statements".equals(view) ? 1000 : "history-dates".equals(view) ? 5000 : 200));
        String symbol = ticker == null || ticker.isBlank() ? null : ticker.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (view) {
            case "history-dates" -> historyDates(symbol, securityId, bounded);
            case "prices" -> query("""
                    SELECT s.ticker AS "ticker", s.exchange AS "exchange", p.observation_date AS "date",
                           p.open AS "open", p.high AS "high", p.low AS "low", p.close AS "close",
                           p.adjusted_close AS "adjustedClose", p.volume AS "volume", p.adjusted_volume AS "adjustedVolume",
                           p.dividend_per_share AS "dividendPerShare", p.split_factor AS "splitFactor",
                           p.currency AS "currency", p.provider AS "provider", p.market_data_feed AS "marketDataFeed", p.quality_status AS "quality",
                           p.source_record_id AS "sourceRecordId", p.retrieved_at AS "retrievedAt"
                    FROM daily_prices p JOIN securities s ON s.id = p.security_id
                    WHERE (CAST(? AS varchar) IS NULL OR s.ticker = ?)
                      AND (CAST(? AS bigint) IS NULL OR s.id = ?)
                      AND (CAST(? AS date) IS NULL OR p.observation_date <= ?)
                    ORDER BY p.observation_date DESC, s.ticker LIMIT ?
                    """, symbol, securityId, asOfDate, bounded);
            case "filings" -> query("""
                    SELECT s.ticker AS "ticker", s.exchange AS "exchange", f.form_type AS "form",
                           f.filed_at AS "filedAt", f.reporting_period_end AS "reportingPeriodEnd",
                           f.accession_number AS "accession", f.filing_url AS "filingUrl", f.provider AS "provider",
                           f.retrieved_at AS "retrievedAt"
                    FROM sec_filings f JOIN securities s ON s.company_id = f.company_id
                    WHERE (CAST(? AS varchar) IS NULL OR s.ticker = ?)
                      AND (CAST(? AS bigint) IS NULL OR s.id = ?)
                      AND (CAST(? AS date) IS NULL OR f.filed_at <= ?)
                    ORDER BY f.filed_at DESC, s.ticker LIMIT ?
                    """, symbol, securityId, asOfDate, bounded);
            case "statements" -> query("""
                    SELECT s.ticker AS "ticker", x.taxonomy AS "taxonomy", x.concept AS "concept", x.value AS "value",
                           x.unit AS "unit", x.currency AS "currency", x.period_start AS "periodStart",
                           x.reporting_period_end AS "reportingPeriodEnd", x.fiscal_year AS "fiscalYear",
                           x.fiscal_period AS "fiscalPeriod", x.form_type AS "form", x.publication_date AS "publicationDate",
                           x.provider AS "provider", x.quality_status AS "quality", x.source_record_id AS "sourceRecordId",
                           f.accession_number AS "accession", f.filing_url AS "filingUrl", x.retrieved_at AS "retrievedAt"
                    FROM sec_xbrl_facts x JOIN securities s ON s.company_id = x.company_id
                    LEFT JOIN sec_filings f ON f.id = x.filing_id
                    WHERE (CAST(? AS varchar) IS NULL OR s.ticker = ?)
                      AND (CAST(? AS bigint) IS NULL OR s.id = ?)
                      AND (CAST(? AS date) IS NULL OR x.publication_date <= ?)
                    ORDER BY x.publication_date DESC NULLS LAST, x.reporting_period_end DESC LIMIT ?
                    """, symbol, securityId, asOfDate, bounded);
            case "financial-statements" -> financialStatements(symbol, securityId, bounded, period, asOfDate);
            case "fundamentals" -> query("""
                    SELECT s.ticker AS "ticker", f.metric_key AS "metric", f.value_numeric AS "value",
                           f.value_text AS "textValue", f.currency AS "currency", f.unit AS "unit",
                           f.observation_date AS "observationDate", f.publication_date AS "publicationDate",
                           f.reporting_period_end AS "reportingPeriodEnd", f.fiscal_year AS "fiscalYear",
                           f.fiscal_period AS "fiscalPeriod", f.endpoint AS "endpoint", f.provider AS "provider",
                           f.quality_status AS "quality", f.source_record_id AS "sourceRecordId", f.retrieved_at AS "retrievedAt"
                    FROM fundamental_observations f JOIN securities s ON s.id = f.security_id
                    WHERE (CAST(? AS varchar) IS NULL OR s.ticker = ?)
                      AND (CAST(? AS bigint) IS NULL OR s.id = ?)
                      AND (CAST(? AS date) IS NULL OR f.publication_date <= ?)
                    ORDER BY f.observation_date DESC, s.ticker, f.metric_key LIMIT ?
                    """, symbol, securityId, asOfDate, bounded);
            case "insiders" -> query("""
                    SELECT s.ticker AS "ticker", i.reporting_owner_name AS "owner", i.reporting_owner_cik AS "ownerCik",
                           i.transaction_date AS "transactionDate", i.security_title AS "security", i.transaction_code AS "code",
                           i.shares AS "shares", i.price_per_share AS "pricePerShare", i.acquired_disposed AS "acquiredDisposed",
                           f.accession_number AS "accession", f.filed_at AS "filedAt", f.filing_url AS "filingUrl",
                           f.provider AS "provider", i.retrieved_at AS "retrievedAt"
                    FROM insider_transactions i JOIN sec_filings f ON f.id = i.filing_id
                    JOIN companies c ON c.id = f.company_id JOIN securities s ON s.company_id = c.id
                    WHERE (CAST(? AS varchar) IS NULL OR s.ticker = ?)
                      AND (CAST(? AS bigint) IS NULL OR s.id = ?)
                      AND (CAST(? AS date) IS NULL OR f.filed_at <= ?)
                    ORDER BY i.transaction_date DESC NULLS LAST, s.ticker LIMIT ?
                    """, symbol, securityId, asOfDate, bounded);
            case "ownership" -> jdbc.queryForList("""
                    SELECT manager_name AS "manager", manager_cik AS "managerCik", issuer_name AS "issuer",
                           holding_cusip AS "cusip", shares AS "shares", shares_unit AS "sharesUnit",
                           value_usd AS "valueUsd", filing_date AS "filedAt", reporting_period_end AS "reportingPeriodEnd",
                           source_filing_accession AS "accession", provider AS "provider", retrieved_at AS "retrievedAt"
                    FROM institutional_ownership_observations ORDER BY filing_date DESC, issuer_name LIMIT ?
                    """, bounded);
            case "options" -> query("""
                    WITH latest AS (
                      SELECT DISTINCT ON (o.option_contract_id,o.observation_date,o.feed_type) o.*, c.contract_symbol,c.option_type,c.strike_price,c.expiration_date,c.multiplier
                      FROM option_daily_observations o JOIN option_contracts c ON c.id=o.option_contract_id
                      WHERE (CAST(? AS varchar) IS NULL OR c.underlying_ticker=?) AND (CAST(? AS bigint) IS NULL OR o.security_id=?)
                        AND (CAST(? AS date) IS NULL OR o.observation_date <= ?)
                      ORDER BY o.option_contract_id,o.observation_date,o.feed_type,o.retrieved_at DESC
                    ), history AS (
                      SELECT latest.*, lag(open_interest) OVER(PARTITION BY option_contract_id,feed_type ORDER BY observation_date) AS previous_open_interest
                      FROM latest
                    )
                    SELECT s.ticker AS "ticker",h.observation_date AS "observationDate",h.contract_symbol AS "contractSymbol",h.option_type AS "optionType",
                      h.strike_price AS "strike",h.expiration_date AS "expirationDate",(h.expiration_date-h.observation_date) AS "daysToExpiration",
                      round(((h.strike_price-h.underlying_close)/NULLIF(h.underlying_close,0))::numeric,6) AS "moneyness",
                      h.daily_volume AS "volume",h.trade_count AS "tradeCount",h.daily_vwap AS "vwap",h.close AS "close",
                      CASE WHEN h.daily_volume IS NOT NULL AND h.daily_vwap IS NOT NULL THEN h.daily_volume*h.daily_vwap*COALESCE(h.multiplier,100) END AS "premiumTraded",
                      h.open_interest AS "openInterest",h.previous_open_interest AS "previousOpenInterest",
                      h.open_interest-h.previous_open_interest AS "openInterestChange",h.implied_volatility AS "impliedVolatility",
                      h.open_interest_date AS "openInterestDate",h.underlying_close AS "underlyingClose",h.underlying_price_date AS "underlyingPriceDate",
                      h.delta AS "delta",h.gamma AS "gamma",h.theta AS "theta",h.vega AS "vega",h.rho AS "rho",
                      h.bid AS "bid",h.ask AS "ask",h.ask-h.bid AS "bidAskSpread",(h.ask-h.bid)/NULLIF((h.ask+h.bid)/2,0) AS "relativeBidAskSpread",h.feed_type AS "feed",h.provider AS "provider",
                      h.bar_timestamp AS "barTimestamp",h.latest_trade_timestamp AS "tradeTimestamp",h.quote_timestamp AS "quoteTimestamp",
                      h.retrieved_at AS "retrievedAt",h.quality_status AS "quality",h.data_availability AS "availability"
                    FROM history h JOIN securities s ON s.id=h.security_id
                    ORDER BY h.observation_date DESC,h.daily_volume DESC NULLS LAST,h.contract_symbol LIMIT ?
                    """, symbol, securityId, asOfDate, bounded);
            case "options-summary" -> query("""
                    WITH latest AS (SELECT DISTINCT ON(o.option_contract_id,o.observation_date,o.feed_type) o.*,c.option_type,c.multiplier
                      FROM option_daily_observations o JOIN option_contracts c ON c.id=o.option_contract_id
                      WHERE (CAST(? AS varchar) IS NULL OR c.underlying_ticker=?) AND (CAST(? AS bigint) IS NULL OR o.security_id=?)
                        AND (CAST(? AS date) IS NULL OR o.observation_date <= ?)
                      ORDER BY o.option_contract_id,o.observation_date,o.feed_type,o.retrieved_at DESC)
                    SELECT s.ticker AS "ticker",o.observation_date AS "observationDate",o.provider AS "provider",o.feed_type AS "feed",
                      sum(o.daily_volume) FILTER(WHERE c.option_type='call') AS "callVolume",sum(o.daily_volume) FILTER(WHERE c.option_type='put') AS "putVolume",
                      sum(o.daily_volume) FILTER(WHERE c.option_type='put')/NULLIF(sum(o.daily_volume) FILTER(WHERE c.option_type='call'),0) AS "putCallVolumeRatio",
                      sum(o.open_interest) FILTER(WHERE c.option_type='call') AS "callOpenInterest",sum(o.open_interest) FILTER(WHERE c.option_type='put') AS "putOpenInterest",
                      sum(o.open_interest) FILTER(WHERE c.option_type='put')/NULLIF(sum(o.open_interest) FILTER(WHERE c.option_type='call'),0) AS "putCallOpenInterestRatio",
                      sum(o.daily_volume*o.daily_vwap*COALESCE(c.multiplier,100)) FILTER(WHERE o.daily_volume IS NOT NULL AND o.daily_vwap IS NOT NULL) AS "premiumTraded",
                      'CALCULATED_VOLUME_X_VWAP_X_MULTIPLIER' AS "premiumCalculation",
                      avg(o.implied_volatility) FILTER(WHERE c.option_type='call') AS "averageCallImpliedVolatility",
                      avg(o.implied_volatility) FILTER(WHERE c.option_type='put') AS "averagePutImpliedVolatility",
                      percentile_cont(0.5) WITHIN GROUP(ORDER BY o.implied_volatility) FILTER(WHERE c.option_type='call') AS "medianCallImpliedVolatility",
                      percentile_cont(0.5) WITHIN GROUP(ORDER BY o.implied_volatility) FILTER(WHERE c.option_type='put') AS "medianPutImpliedVolatility"
                    FROM latest o JOIN option_contracts c ON c.id=o.option_contract_id JOIN securities s ON s.id=o.security_id
                    GROUP BY s.ticker,o.observation_date,o.provider,o.feed_type ORDER BY o.observation_date DESC LIMIT ?
                    """, symbol, securityId, asOfDate, bounded);
            case "option-contracts" -> query("""
                    SELECT c.underlying_ticker AS "ticker",c.contract_symbol AS "contractSymbol",c.option_type AS "optionType",
                      c.strike_price AS "strike",c.expiration_date AS "expirationDate",c.contract_status AS "status",
                      c.exercise_style AS "exerciseStyle",c.multiplier AS "multiplier",c.open_interest AS "openInterest",
                      c.open_interest_date AS "openInterestDate",c.provider AS "provider",c.metadata_retrieved_at AS "metadataRetrievedAt"
                    FROM option_contracts c
                    WHERE (CAST(? AS varchar) IS NULL OR c.underlying_ticker=?) AND (CAST(? AS bigint) IS NULL OR c.security_id=?)
                    ORDER BY c.expiration_date,c.strike_price,c.option_type,c.contract_symbol LIMIT ?
                    """, symbol, securityId, bounded);
            case "options-concentration" -> query("""
                    WITH latest AS (SELECT DISTINCT ON(o.option_contract_id,o.observation_date,o.feed_type) o.* FROM option_daily_observations o
                      ORDER BY o.option_contract_id,o.observation_date,o.feed_type,o.retrieved_at DESC)
                    SELECT s.ticker AS "ticker",o.observation_date AS "observationDate",c.expiration_date AS "expirationDate",
                      c.option_type AS "optionType",c.strike_price AS "strike",sum(o.daily_volume) AS "volume",
                      sum(o.open_interest) AS "openInterest",o.feed_type AS "feed",o.provider AS "provider"
                    FROM latest o JOIN option_contracts c ON c.id=o.option_contract_id JOIN securities s ON s.id=o.security_id
                    WHERE (CAST(? AS varchar) IS NULL OR s.ticker=?) AND (CAST(? AS bigint) IS NULL OR s.id=?)
                      AND (CAST(? AS date) IS NULL OR o.observation_date <= ?)
                    GROUP BY s.ticker,o.observation_date,c.expiration_date,c.option_type,c.strike_price,o.feed_type,o.provider
                    ORDER BY o.observation_date DESC,sum(o.daily_volume) DESC NULLS LAST LIMIT ?
                    """, symbol, securityId, asOfDate, bounded);
            case "conflicts" -> query("""
                    SELECT s.ticker AS "ticker", s.exchange AS "exchange", c.metric_key AS "metric",
                           c.reporting_period_end AS "reportingPeriodEnd", c.provider_a AS "providerA", c.value_a AS "valueA",
                           c.provider_b AS "providerB", c.value_b AS "valueB", c.currency AS "currency", c.detected_at AS "detectedAt"
                    FROM source_value_conflicts c JOIN securities s ON s.id = c.security_id
                    WHERE (CAST(? AS varchar) IS NULL OR s.ticker = ?)
                      AND (CAST(? AS bigint) IS NULL OR s.id = ?)
                      AND (CAST(? AS date) IS NULL OR c.detected_at::date <= ?)
                    ORDER BY c.detected_at DESC LIMIT ?
                    """, symbol, securityId, asOfDate, bounded);
            default -> throw new IllegalArgumentException("Unsupported research data view: " + view);
        };
    }

    private List<Map<String, Object>> financialStatements(String ticker, Long securityId, int limit, String period, LocalDate asOfDate) {
        String selection = period == null ? "quarterly" : period.trim().toLowerCase(java.util.Locale.ROOT);
        if (!java.util.Set.of("quarterly", "annual", "ttm").contains(selection)) {
            throw new IllegalArgumentException("Financial statement period must be quarterly, annual, or ttm");
        }
        return jdbc.queryForList("""
                WITH filtered AS (
                    SELECT m.*, s.ticker
                    FROM normalized_financial_metrics m JOIN securities s ON s.company_id = m.company_id
                    WHERE (CAST(? AS varchar) IS NULL OR s.ticker = ?)
                      AND (CAST(? AS bigint) IS NULL OR s.id = ?)
                      AND (CAST(? AS date) IS NULL OR m.filing_date <= ?)
                      AND ((? = 'quarterly' AND (m.period_type = 'QUARTERLY' OR
                              (m.period_type = 'INSTANT' AND m.form_type IN ('10-Q', '10-Q/A', '10-K', '10-K/A'))))
                        OR (? = 'annual' AND (m.period_type = 'ANNUAL' OR
                              (m.period_type = 'INSTANT' AND m.form_type IN ('10-K', '10-K/A'))))
                        OR (? = 'ttm' AND m.period_type IN ('TTM', 'INSTANT')))
                ), conflicts AS (
                    SELECT company_id, canonical_metric, period_type, period_start, period_end, accession_number,
                           context_dimensions->'dimensions' AS dimensions,
                           COUNT(DISTINCT value) AS distinct_values, COUNT(DISTINCT currency) AS distinct_currencies,
                           COUNT(DISTINCT unit) AS distinct_units
                    FROM filtered
                    WHERE accession_number IS NOT NULL AND is_calculated = FALSE
                    GROUP BY company_id, canonical_metric, period_type, period_start, period_end, accession_number,
                             context_dimensions->'dimensions'
                ), latest AS (
                    SELECT f.*, c.distinct_values, c.distinct_currencies, c.distinct_units,
                           ROW_NUMBER() OVER (PARTITION BY f.company_id, f.canonical_metric, f.period_type, f.period_start, f.period_end,
                               f.context_dimensions->'dimensions'
                               ORDER BY f.filing_date DESC NULLS LAST, f.retrieved_at DESC, f.id DESC) AS version_rank
                    FROM filtered f
                    LEFT JOIN conflicts c ON c.company_id = f.company_id AND c.canonical_metric = f.canonical_metric
                        AND c.period_type = f.period_type AND c.period_start IS NOT DISTINCT FROM f.period_start
                        AND c.period_end = f.period_end AND c.accession_number = f.accession_number
                        AND c.dimensions IS NOT DISTINCT FROM f.context_dimensions->'dimensions'
                ), limited AS (
                    SELECT latest.*, ROW_NUMBER() OVER (PARTITION BY company_id, canonical_metric, period_type,
                            context_dimensions->'dimensions'
                        ORDER BY period_end DESC, filing_date DESC NULLS LAST) AS period_rank
                    FROM latest WHERE version_rank = 1
                )
                SELECT ticker AS "ticker", statement_name AS "statement", canonical_metric AS "metric",
                       metric_label AS "metricLabel",
                       CASE WHEN COALESCE(distinct_values, 1) > 1 OR COALESCE(distinct_currencies, 1) > 1 OR COALESCE(distinct_units, 1) > 1
                           THEN NULL ELSE value END AS "value",
                       CASE WHEN COALESCE(distinct_values, 1) > 1 OR COALESCE(distinct_currencies, 1) > 1 OR COALESCE(distinct_units, 1) > 1
                           THEN NULL ELSE value::text END AS "valueExact",
                       unit AS "unit", currency AS "currency", period_start AS "periodStart", period_end AS "periodEnd",
                       period_kind AS "periodKind", period_type AS "periodType", fiscal_year AS "fiscalYear",
                       fiscal_period AS "fiscalPeriod", form_type AS "form", filing_date AS "filingDate",
                       accession_number AS "accession", source_url AS "sourceUrl", provider AS "provider", taxonomy AS "taxonomy",
                       concept AS "concept", context_dimensions AS "contextDimensions", source_fact_refs AS "sourceFactRefs", calculation_formula AS "formula",
                       is_calculated AS "calculated",
                       CASE WHEN COALESCE(distinct_values, 1) > 1 OR COALESCE(distinct_currencies, 1) > 1 OR COALESCE(distinct_units, 1) > 1
                           THEN 'CONFLICTING_MAPPING' ELSE quality_status END AS "quality"
                FROM limited
                WHERE period_rank <= CASE WHEN ? = 'annual' THEN 3 ELSE 8 END
                ORDER BY CASE statement_name WHEN 'income' THEN 1 WHEN 'balance' THEN 2 WHEN 'cashflow' THEN 3 ELSE 4 END,
                         period_end DESC, canonical_metric
                LIMIT ?
                """, ticker, ticker, securityId, securityId, asOfDate, asOfDate, period, period, period, period, limit);
    }

    private List<Map<String, Object>> historyDates(String ticker, Long securityId, int limit) {
        if (ticker == null && securityId == null) throw new IllegalArgumentException("History dates require a ticker or securityId");
        return jdbc.queryForList("""
                WITH target AS (
                    SELECT id, company_id FROM securities
                    WHERE (CAST(? AS varchar) IS NULL OR ticker = ?)
                      AND (CAST(? AS bigint) IS NULL OR id = ?)
                ), history AS (
                    SELECT p.observation_date::date AS date, 'Daily prices' AS dataset, COUNT(*) AS records
                    FROM daily_prices p JOIN target t ON t.id = p.security_id GROUP BY p.observation_date
                    UNION ALL
                    SELECT o.observation_date::date, 'Options bars', COUNT(*)
                    FROM option_daily_observations o JOIN target t ON t.id = o.security_id GROUP BY o.observation_date
                    UNION ALL
                    SELECT oi.observation_date::date, 'Options open interest', COUNT(*)
                    FROM option_open_interest_observations oi JOIN target t ON t.id = oi.security_id GROUP BY oi.observation_date
                    UNION ALL
                    SELECT f.filed_at::date, 'SEC filings', COUNT(*)
                    FROM sec_filings f JOIN target t ON t.company_id = f.company_id GROUP BY f.filed_at
                    UNION ALL
                    SELECT f.publication_date::date, 'Fundamentals', COUNT(*)
                    FROM fundamental_observations f JOIN target t ON t.id = f.security_id
                    WHERE f.publication_date IS NOT NULL GROUP BY f.publication_date
                    UNION ALL
                    SELECT f.filed_at::date, 'Insider transactions', COUNT(*)
                    FROM insider_transactions i JOIN sec_filings f ON f.id = i.filing_id
                    JOIN target t ON t.company_id = f.company_id GROUP BY f.filed_at
                    UNION ALL
                    SELECT m.filing_date::date, 'Normalized SEC metrics', COUNT(*)
                    FROM normalized_financial_metrics m JOIN target t ON t.company_id = m.company_id
                    WHERE m.filing_date IS NOT NULL GROUP BY m.filing_date
                )
                SELECT date AS "date", dataset AS "dataset", SUM(records) AS "recordCount"
                FROM history GROUP BY date, dataset ORDER BY date DESC, dataset LIMIT ?
                """, ticker, ticker, securityId, securityId, limit);
    }

    private List<Map<String, Object>> query(String sql, String ticker, Long securityId, LocalDate asOfDate, int limit) {
        List<Object> args = new ArrayList<>();
        args.add(ticker);
        args.add(ticker);
        args.add(securityId);
        args.add(securityId);
        args.add(asOfDate);
        args.add(asOfDate);
        args.add(limit);
        return jdbc.queryForList(sql, args.toArray());
    }

    private List<Map<String, Object>> query(String sql, String ticker, Long securityId, int limit) {
        return jdbc.queryForList(sql, ticker, ticker, securityId, securityId, limit);
    }
}
