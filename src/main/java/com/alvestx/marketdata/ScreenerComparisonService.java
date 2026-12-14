package com.alvestx.marketdata;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class ScreenerComparisonService {
    private final JdbcTemplate jdbc;

    public ScreenerComparisonService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public ComparisonResponse compare(ComparisonRequest request) {
        if (request == null || request.securityIds() == null || request.securityIds().size() < 2
                || request.securityIds().size() > 5) {
            throw new IllegalArgumentException("Select between 2 and 5 securities to compare");
        }
        List<Long> securityIds = request.securityIds();
        if (securityIds.stream().anyMatch(id -> id == null || id < 1)
                || securityIds.stream().distinct().count() != securityIds.size()) {
            throw new IllegalArgumentException("Security IDs must be positive and unique");
        }
        String placeholders = java.util.stream.IntStream.range(0, securityIds.size())
                .mapToObj(ignored -> "?").collect(Collectors.joining(","));
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT c.id AS "companyId", trim(c.sec_cik) AS cik, c.legal_name AS "companyName",
                       s.id AS "securityId", s.ticker, s.exchange,
                       (SELECT max(metric.retrieved_at) FROM company_metric_latest metric WHERE metric.company_id = c.id) AS "metricsUpdatedAt",
                       (COALESCE((SELECT jsonb_object_agg(metric.canonical_metric, jsonb_build_object(
                           'value', metric.value, 'valueExact', metric.value::text, 'unit', metric.unit,
                           'currency', metric.currency, 'periodStart', metric.period_start, 'periodEnd', metric.period_end,
                           'periodType', metric.period_type, 'fiscalYear', metric.fiscal_year, 'fiscalPeriod', metric.fiscal_period,
                           'form', metric.form_type, 'filingDate', metric.filing_date, 'accession', metric.accession_number,
                           'sourceUrl', metric.source_url, 'provider', metric.provider, 'calculated', metric.is_calculated,
                           'formula', metric.calculation_formula, 'calculationVersion', metric.calculation_version,
                           'quality', metric.quality_status)) FROM company_metric_latest metric
                           WHERE metric.company_id = c.id AND metric.quality_status <> 'CONFLICTING_MAPPING'), '{}'::jsonb)
                           || jsonb_build_object(
                           'options.call_open_interest', jsonb_build_object('value', option_metrics.call_open_interest,
                               'valueExact', option_metrics.call_open_interest::text, 'unit', 'contracts', 'periodEnd', option_latest.latest_date,
                               'provider', 'ALPACA', 'quality', 'PROVIDER_REPORTED'),
                           'options.put_open_interest', jsonb_build_object('value', option_metrics.put_open_interest,
                               'valueExact', option_metrics.put_open_interest::text, 'unit', 'contracts', 'periodEnd', option_latest.latest_date,
                               'provider', 'ALPACA', 'quality', 'PROVIDER_REPORTED'),
                           'options.put_call_open_interest_ratio', jsonb_build_object('value', option_metrics.put_call_open_interest_ratio,
                               'valueExact', option_metrics.put_call_open_interest_ratio::text, 'unit', 'ratio', 'periodEnd', option_latest.latest_date,
                               'provider', 'ALPACA', 'calculated', TRUE, 'formula', 'Put OI / call OI for selected contracts', 'quality', 'CALCULATED'),
                           'options.call_open_interest_change_percent', jsonb_build_object('value', option_metrics.call_open_interest_change_percent,
                               'valueExact', option_metrics.call_open_interest_change_percent::text, 'unit', 'percent', 'periodEnd', option_latest.latest_date,
                               'provider', 'ALPACA', 'calculated', TRUE, 'formula', 'Call OI change / prior call OI across matched contracts; displayed as percent', 'quality', 'CALCULATED'),
                           'market.iex_eod_close', jsonb_build_object('value', market_price.close, 'valueExact', market_price.close::text,
                               'unit', 'currency', 'currency', market_price.currency, 'periodEnd', market_price.observation_date,
                               'provider', 'ALPACA', 'feed', 'iex', 'adjustment', 'raw', 'quality', 'PROVIDER_REPORTED'),
                           'market.iex_eod_volume', jsonb_build_object('value', market_price.volume, 'valueExact', market_price.volume::text,
                               'unit', 'shares', 'periodEnd', market_price.observation_date,
                               'provider', 'ALPACA', 'feed', 'iex', 'quality', 'PROVIDER_REPORTED')))::text AS metrics
                FROM companies c JOIN securities s ON s.company_id = c.id
                """ + StockScreenerService.OPTION_METRIC_JOINS + StockScreenerService.MARKET_PRICE_JOINS + """
                WHERE s.id IN (""" + placeholders + ") AND s.is_active = TRUE "
                + "AND c.universe_source = 'SEC_EDGAR' AND c.universe_status <> 'INACTIVE' "
                + "ORDER BY s.ticker", securityIds.toArray());
        if (rows.size() != securityIds.size()) {
            throw new IllegalArgumentException("Every compared security must be an active SEC-universe listing");
        }
        List<ComparisonCompany> companies = rows.stream().map(row -> new ComparisonCompany(
                ((Number) row.get("companyId")).longValue(), text(row.get("cik")), text(row.get("companyName")),
                ((Number) row.get("securityId")).longValue(), text(row.get("ticker")), text(row.get("exchange")),
                row.get("metricsUpdatedAt"), text(row.get("metrics")))).toList();
        return new ComparisonResponse(companies);
    }

    private static String text(Object value) { return value == null ? null : value.toString(); }

    public record ComparisonRequest(List<Long> securityIds) { }
    public record ComparisonCompany(long companyId, String cik, String companyName, long securityId,
            String ticker, String exchange, Object metricsUpdatedAt, String metrics) { }
    public record ComparisonResponse(List<ComparisonCompany> companies) { }
}