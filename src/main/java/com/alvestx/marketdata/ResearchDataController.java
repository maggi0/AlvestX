package com.alvestx.marketdata;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Read-only views over the provider observations collected for the watchlist. */
@RestController
public class ResearchDataController {
    private final JdbcTemplate jdbc;

    public ResearchDataController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @GetMapping("/api/research/data")
    public List<Map<String, Object>> data(@RequestParam String view,
            @RequestParam(required = false) String ticker,
            @RequestParam(required = false) Long securityId,
            @RequestParam(defaultValue = "50") int limit) {
        int bounded = Math.max(1, Math.min(limit, 200));
        String symbol = ticker == null || ticker.isBlank() ? null : ticker.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (view) {
            case "prices" -> query("""
                    SELECT s.ticker AS "ticker", s.exchange AS "exchange", p.observation_date AS "date",
                           p.open AS "open", p.high AS "high", p.low AS "low", p.close AS "close",
                           p.adjusted_close AS "adjustedClose", p.volume AS "volume", p.adjusted_volume AS "adjustedVolume",
                           p.dividend_per_share AS "dividendPerShare", p.split_factor AS "splitFactor",
                           p.currency AS "currency", p.provider AS "provider", p.quality_status AS "quality",
                           p.source_record_id AS "sourceRecordId", p.retrieved_at AS "retrievedAt"
                    FROM daily_prices p JOIN securities s ON s.id = p.security_id
                    WHERE (CAST(? AS varchar) IS NULL OR s.ticker = ?)
                      AND (CAST(? AS bigint) IS NULL OR s.id = ?) ORDER BY p.observation_date DESC, s.ticker LIMIT ?
                    """, symbol, securityId, bounded);
            case "filings" -> query("""
                    SELECT s.ticker AS "ticker", s.exchange AS "exchange", f.form_type AS "form",
                           f.filed_at AS "filedAt", f.reporting_period_end AS "reportingPeriodEnd",
                           f.accession_number AS "accession", f.filing_url AS "filingUrl", f.provider AS "provider",
                           f.retrieved_at AS "retrievedAt"
                    FROM sec_filings f JOIN securities s ON s.company_id = f.company_id
                    WHERE (CAST(? AS varchar) IS NULL OR s.ticker = ?)
                      AND (CAST(? AS bigint) IS NULL OR s.id = ?) ORDER BY f.filed_at DESC, s.ticker LIMIT ?
                    """, symbol, securityId, bounded);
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
                      AND (CAST(? AS bigint) IS NULL OR s.id = ?) ORDER BY x.publication_date DESC NULLS LAST, x.reporting_period_end DESC LIMIT ?
                    """, symbol, securityId, bounded);
            case "fundamentals" -> query("""
                    SELECT s.ticker AS "ticker", f.metric_key AS "metric", f.value_numeric AS "value",
                           f.value_text AS "textValue", f.currency AS "currency", f.unit AS "unit",
                           f.observation_date AS "observationDate", f.publication_date AS "publicationDate",
                           f.reporting_period_end AS "reportingPeriodEnd", f.fiscal_year AS "fiscalYear",
                           f.fiscal_period AS "fiscalPeriod", f.endpoint AS "endpoint", f.provider AS "provider",
                           f.quality_status AS "quality", f.source_record_id AS "sourceRecordId", f.retrieved_at AS "retrievedAt"
                    FROM fundamental_observations f JOIN securities s ON s.id = f.security_id
                    WHERE (CAST(? AS varchar) IS NULL OR s.ticker = ?)
                      AND (CAST(? AS bigint) IS NULL OR s.id = ?) ORDER BY f.observation_date DESC, s.ticker, f.metric_key LIMIT ?
                    """, symbol, securityId, bounded);
            case "insiders" -> query("""
                    SELECT s.ticker AS "ticker", i.reporting_owner_name AS "owner", i.reporting_owner_cik AS "ownerCik",
                           i.transaction_date AS "transactionDate", i.security_title AS "security", i.transaction_code AS "code",
                           i.shares AS "shares", i.price_per_share AS "pricePerShare", i.acquired_disposed AS "acquiredDisposed",
                           f.accession_number AS "accession", f.filed_at AS "filedAt", f.filing_url AS "filingUrl",
                           f.provider AS "provider", i.retrieved_at AS "retrievedAt"
                    FROM insider_transactions i JOIN sec_filings f ON f.id = i.filing_id
                    JOIN companies c ON c.id = f.company_id JOIN securities s ON s.company_id = c.id
                    WHERE (CAST(? AS varchar) IS NULL OR s.ticker = ?)
                      AND (CAST(? AS bigint) IS NULL OR s.id = ?) ORDER BY i.transaction_date DESC NULLS LAST, s.ticker LIMIT ?
                    """, symbol, securityId, bounded);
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
                    """, symbol, securityId, bounded);
            case "options-summary" -> query("""
                    WITH latest AS (SELECT DISTINCT ON(o.option_contract_id,o.observation_date,o.feed_type) o.*,c.option_type,c.multiplier
                      FROM option_daily_observations o JOIN option_contracts c ON c.id=o.option_contract_id
                      WHERE (CAST(? AS varchar) IS NULL OR c.underlying_ticker=?) AND (CAST(? AS bigint) IS NULL OR o.security_id=?)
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
                    """, symbol, securityId, bounded);
            case "options-concentration" -> query("""
                    WITH latest AS (SELECT DISTINCT ON(o.option_contract_id,o.observation_date,o.feed_type) o.* FROM option_daily_observations o
                      ORDER BY o.option_contract_id,o.observation_date,o.feed_type,o.retrieved_at DESC)
                    SELECT s.ticker AS "ticker",o.observation_date AS "observationDate",c.expiration_date AS "expirationDate",
                      c.option_type AS "optionType",c.strike_price AS "strike",sum(o.daily_volume) AS "volume",
                      sum(o.open_interest) AS "openInterest",o.feed_type AS "feed",o.provider AS "provider"
                    FROM latest o JOIN option_contracts c ON c.id=o.option_contract_id JOIN securities s ON s.id=o.security_id
                    WHERE (CAST(? AS varchar) IS NULL OR s.ticker=?) AND (CAST(? AS bigint) IS NULL OR s.id=?)
                    GROUP BY s.ticker,o.observation_date,c.expiration_date,c.option_type,c.strike_price,o.feed_type,o.provider
                    ORDER BY o.observation_date DESC,sum(o.daily_volume) DESC NULLS LAST LIMIT ?
                    """, symbol, securityId, bounded);
            case "short-volume" -> query("""
                    WITH latest AS (SELECT DISTINCT ON(v.security_id,v.trading_date,v.market_code,v.reporting_facility) v.*
                      FROM daily_short_sale_volume v ORDER BY v.security_id,v.trading_date,v.market_code,v.reporting_facility,v.retrieved_at DESC),
                    history AS (SELECT v.*,lag(v.short_volume) OVER w AS prior_volume,
                        avg(v.short_volume) OVER (w ROWS BETWEEN 4 PRECEDING AND CURRENT ROW) AS rolling_5_day_average
                      FROM latest v WINDOW w AS (PARTITION BY v.security_id,v.market_code,v.reporting_facility ORDER BY v.trading_date))
                    SELECT s.ticker AS "ticker",h.trading_date AS "tradingDate",h.market_code AS "market",h.reporting_facility AS "reportingFacility",
                      h.short_volume AS "shortVolume",h.short_exempt_volume AS "shortExemptVolume",h.total_volume AS "totalVolume",
                      h.short_volume_ratio AS "shortVolumeRatio",h.short_exempt_ratio AS "shortExemptRatio",
                      'CALCULATED_SHORT_VOLUME_DIVIDED_BY_TOTAL_VOLUME' AS "ratioCalculation",
                      h.short_volume-h.prior_volume AS "changeFromPreviousTradingDay",h.rolling_5_day_average AS "rolling5DayAverage",
                      'CALCULATED_PER_MARKET_AND_REPORTING_FACILITY' AS "rollingAverageCalculation",
                      h.provider AS "provider",h.retrieved_at AS "retrievedAt",h.quality_status AS "quality",h.source_record_id AS "sourceRecordId"
                    FROM history h JOIN securities s ON s.id=h.security_id
                    WHERE (CAST(? AS varchar) IS NULL OR s.ticker=?) AND (CAST(? AS bigint) IS NULL OR s.id=?)
                    ORDER BY h.trading_date DESC,s.ticker,h.market_code,h.reporting_facility LIMIT ?
                    """, symbol, securityId, bounded);
            case "short-interest" -> query("""
                    WITH latest AS (SELECT DISTINCT ON(i.security_id,i.settlement_date,i.market_class_code) i.* FROM short_interest_observations i
                      ORDER BY i.security_id,i.settlement_date,i.market_class_code,i.retrieved_at DESC)
                    SELECT s.ticker AS "ticker",s.exchange AS "exchange",i.settlement_date AS "settlementDate",i.publication_date AS "publicationDate",
                      i.market_class_code AS "marketClass",i.current_short_interest AS "shortInterestShares",i.previous_short_interest AS "previousShortInterestShares",
                      i.change_shares AS "changeShares",i.change_percent AS "changePercent",i.average_daily_volume AS "averageDailyVolume",
                      CASE WHEN i.raw_payload->>'changePreviousNumber' IS NOT NULL THEN 'FINRA_REPORTED' ELSE 'CALCULATED_FROM_CURRENT_AND_PREVIOUS' END AS "changeSource",
                      i.days_to_cover AS "daysToCover",i.revision_flag AS "revisionFlag",i.provider AS "provider",i.retrieved_at AS "retrievedAt",
                      i.quality_status AS "quality",i.source_record_id AS "sourceRecordId"
                    FROM latest i JOIN securities s ON s.id=i.security_id
                    WHERE (CAST(? AS varchar) IS NULL OR s.ticker=?) AND (CAST(? AS bigint) IS NULL OR s.id=?)
                    ORDER BY i.settlement_date DESC,i.retrieved_at DESC LIMIT ?
                    """, symbol, securityId, bounded);
            case "conflicts" -> query("""
                    SELECT s.ticker AS "ticker", s.exchange AS "exchange", c.metric_key AS "metric",
                           c.reporting_period_end AS "reportingPeriodEnd", c.provider_a AS "providerA", c.value_a AS "valueA",
                           c.provider_b AS "providerB", c.value_b AS "valueB", c.currency AS "currency", c.detected_at AS "detectedAt"
                    FROM source_value_conflicts c JOIN securities s ON s.id = c.security_id
                    WHERE (CAST(? AS varchar) IS NULL OR s.ticker = ?)
                      AND (CAST(? AS bigint) IS NULL OR s.id = ?) ORDER BY c.detected_at DESC LIMIT ?
                    """, symbol, securityId, bounded);
            default -> throw new IllegalArgumentException("Unsupported research data view: " + view);
        };
    }

    private List<Map<String, Object>> query(String sql, String ticker, Long securityId, int limit) {
        List<Object> args = new ArrayList<>();
        args.add(ticker);
        args.add(ticker);
        args.add(securityId);
        args.add(securityId);
        args.add(limit);
        return jdbc.queryForList(sql, args.toArray());
    }
}
