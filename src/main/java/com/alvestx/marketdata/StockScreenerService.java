package com.alvestx.marketdata;

import com.alvestx.marketdata.ScreenerFilterCompiler.CompiledFilter;
import com.alvestx.marketdata.ScreenerMetricRegistry.MetricDefinition;
import com.alvestx.marketdata.StockScreenerRequest.FilterNode;
import com.alvestx.marketdata.StockScreenerRequest.Sort;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class StockScreenerService {
    private final JdbcTemplate jdbc;
    private final ScreenerMetricRegistry registry;
    private final ScreenerFilterCompiler filterCompiler;

    public StockScreenerService(JdbcTemplate jdbc, ScreenerMetricRegistry registry,
            ScreenerFilterCompiler filterCompiler) {
        this.jdbc = jdbc;
        this.registry = registry;
        this.filterCompiler = filterCompiler;
    }

    public ScreenerResult query(StockScreenerRequest request) { return query(request, 100); }

    public ScreenerResult export(StockScreenerRequest request) { return query(request, 10000); }

    private ScreenerResult query(StockScreenerRequest request, int maximumSize) {
        StockScreenerRequest input = request == null
                ? new StockScreenerRequest(null, null, null, null, 0, 50, false, null) : request;
        int page = input.page() == null ? 0 : input.page();
        int requestedSize = input.size() == null ? 50 : input.size();
        if (page < 0 || page > 100000 || requestedSize < 1) throw new IllegalArgumentException("Page must be between 0 and 100000 and size must be positive");
        if (input.search() != null && input.search().length() > 200) throw new IllegalArgumentException("Search text must be 200 characters or fewer");
        int size = Math.min(requestedSize, maximumSize);
        List<String> conditions = new ArrayList<>();
        List<Object> parameters = new ArrayList<>();
        conditions.add("c.universe_source = 'SEC_EDGAR'");
        conditions.add("c.universe_status <> 'INACTIVE'");
        conditions.add("s.is_active = TRUE");

        if (input.search() != null && !input.search().isBlank()) {
            conditions.add("(s.ticker ILIKE ? OR c.legal_name ILIKE ?)");
            String search = "%" + input.search().trim() + "%";
            parameters.add(search);
            parameters.add(search);
        }
        if (input.exchanges() != null && !input.exchanges().isEmpty()) {
            if (input.exchanges().size() > 25) throw new IllegalArgumentException("At most 25 exchanges may be selected");
            conditions.add("s.exchange IN (" + placeholders(input.exchanges().size()) + ")");
            input.exchanges().forEach(exchange -> {
                if (exchange == null || exchange.isBlank()) throw new IllegalArgumentException("Exchange filters cannot be blank");
                parameters.add(exchange.trim());
            });
        }
        if (Boolean.TRUE.equals(input.requireFinancialData())) {
            conditions.add("EXISTS (SELECT 1 FROM company_metric_latest available WHERE available.company_id = c.id)");
        }
        if (input.requiredMetrics() != null) {
            if (input.requiredMetrics().size() > 30) throw new IllegalArgumentException("At most 30 required metrics may be selected");
            for (String metric : input.requiredMetrics()) {
                requireNumericMetric(metric);
                conditions.add("EXISTS (SELECT 1 FROM company_metric_latest required_metric WHERE required_metric.company_id = c.id AND required_metric.canonical_metric = ?)");
                parameters.add(metric);
            }
        }
        FilterNode filters = input.filters();
        if (filters != null) {
            CompiledFilter compiled = filterCompiler.compile(filters);
            conditions.add(compiled.sql());
            parameters.addAll(compiled.parameters());
        }
        String where = String.join(" AND ", conditions);
        Long total = jdbc.queryForObject("""
                SELECT COUNT(*) FROM companies c JOIN securities s ON s.company_id = c.id
                """ + " WHERE " + where, Long.class, parameters.toArray());

        Sort sort = input.sort();
        String sortMetric = sort == null || sort.metric() == null || sort.metric().isBlank() ? "company.ticker" : sort.metric();
        String direction = sort == null || sort.direction() == null ? "ASC" : sort.direction().trim().toUpperCase(java.util.Locale.ROOT);
        if (!direction.equals("ASC") && !direction.equals("DESC")) throw new IllegalArgumentException("Sort direction must be ASC or DESC");
        MetricDefinition sortDefinition = registry.get(sortMetric);
        if (sortDefinition == null) throw new IllegalArgumentException("Unsupported sort metric: " + sortMetric);
        String sortExpression;
        String sortJoin = "";
        List<Object> queryParameters = new ArrayList<>();
        if (sortMetric.equals("company.ticker")) sortExpression = "s.ticker";
        else if (sortMetric.equals("company.name")) sortExpression = "c.legal_name";
        else if (sortMetric.equals("company.exchange")) sortExpression = "s.exchange";
        else {
            sortJoin = " LEFT JOIN company_metric_latest sort_metric ON sort_metric.company_id = c.id AND sort_metric.canonical_metric = ? ";
            queryParameters.add(sortMetric);
            sortExpression = "sort_metric.value";
        }
        queryParameters.addAll(parameters);
        queryParameters.add(size);
        queryParameters.add((long) page * size);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT c.id AS "companyId", trim(c.sec_cik) AS "cik", c.legal_name AS "companyName",
                       c.universe_status AS "universeStatus", s.id AS "securityId", s.ticker AS "ticker",
                       s.exchange AS "exchange",
                       (SELECT max(metric.retrieved_at) FROM company_metric_latest metric WHERE metric.company_id = c.id) AS "metricsUpdatedAt",
                       COALESCE((SELECT jsonb_object_agg(metric.canonical_metric, jsonb_build_object(
                           'value', metric.value, 'valueExact', metric.value::text, 'unit', metric.unit,
                           'currency', metric.currency, 'periodStart', metric.period_start, 'periodEnd', metric.period_end,
                           'periodType', metric.period_type, 'fiscalYear', metric.fiscal_year, 'fiscalPeriod', metric.fiscal_period,
                           'form', metric.form_type, 'filingDate', metric.filing_date, 'accession', metric.accession_number,
                           'sourceUrl', metric.source_url, 'provider', metric.provider, 'calculated', metric.is_calculated,
                           'formula', metric.calculation_formula, 'calculationVersion', metric.calculation_version,
                           'quality', metric.quality_status)) FROM company_metric_latest metric WHERE metric.company_id = c.id),
                           '{}'::jsonb)::text AS "metrics"
                FROM companies c JOIN securities s ON s.company_id = c.id
                """ + sortJoin + " WHERE " + where + " ORDER BY " + sortExpression + " " + direction +
                " NULLS LAST, s.ticker ASC LIMIT ? OFFSET ?", queryParameters.toArray());
        return new ScreenerResult(rows, total == null ? 0 : total, page, size, input);
    }

    public ScreenerSummary summary() {
        return jdbc.query("""
                SELECT (SELECT COUNT(DISTINCT c.id) FROM companies c JOIN securities s ON s.company_id = c.id
                            WHERE s.is_active = TRUE AND c.universe_source = 'SEC_EDGAR' AND c.universe_status <> 'INACTIVE') AS active_companies,
                       (SELECT COUNT(*) FROM securities s JOIN companies c ON c.id = s.company_id
                            WHERE s.is_active = TRUE AND c.universe_source = 'SEC_EDGAR') AS active_securities,
                       (SELECT COUNT(DISTINCT latest.company_id) FROM company_metric_latest latest
                            WHERE EXISTS (SELECT 1 FROM securities s JOIN companies c ON c.id = s.company_id
                                WHERE s.company_id = latest.company_id AND s.is_active AND c.universe_source = 'SEC_EDGAR')) AS companies_with_metrics,
                       (SELECT finished_at FROM sec_bulk_ingestion_jobs WHERE status IN ('SUCCEEDED', 'NOT_MODIFIED')
                            ORDER BY finished_at DESC LIMIT 1) AS last_success,
                       (SELECT status FROM sec_bulk_ingestion_jobs ORDER BY id DESC LIMIT 1) AS ingestion_status,
                       (SELECT started_at FROM sec_bulk_ingestion_jobs ORDER BY id DESC LIMIT 1) AS last_attempt
                """, rs -> rs.next() ? new ScreenerSummary(rs.getLong("active_companies"), rs.getLong("active_securities"),
                rs.getLong("companies_with_metrics"), rs.getTimestamp("last_success") == null ? null : rs.getTimestamp("last_success").toInstant(),
                rs.getString("ingestion_status"), rs.getTimestamp("last_attempt") == null ? null : rs.getTimestamp("last_attempt").toInstant()) :
                new ScreenerSummary(0, 0, 0, null, null, null));
    }

    public List<MetricCoverage> metricCoverage() {
        Map<String, Long> coverage = new java.util.HashMap<>();
        jdbc.query("""
                SELECT latest.canonical_metric, COUNT(*) AS company_count
                FROM company_metric_latest latest
                WHERE EXISTS (SELECT 1 FROM securities s JOIN companies c ON c.id = s.company_id
                    WHERE s.company_id = latest.company_id AND s.is_active AND c.universe_source = 'SEC_EDGAR')
                GROUP BY latest.canonical_metric
                """,
                rs -> { while (rs.next()) coverage.put(rs.getString("canonical_metric"), rs.getLong("company_count")); });
        return registry.all().stream().map(metric -> new MetricCoverage(metric.id(), metric.label(), metric.category(),
                metric.unit(), metric.description(), metric.operators(), coverage.getOrDefault(metric.id(), 0L))).toList();
    }

    private void requireNumericMetric(String metric) {
        MetricDefinition definition = registry.get(metric);
        if (definition == null || definition.unit().equals("text")) throw new IllegalArgumentException("Unsupported numeric metric: " + metric);
    }

    private static String placeholders(int count) { return java.util.stream.IntStream.range(0, count).mapToObj(ignored -> "?").collect(java.util.stream.Collectors.joining(",")); }

    public record ScreenerResult(List<Map<String, Object>> results, long total, int page, int size,
            StockScreenerRequest appliedFilters) { }
    public record ScreenerSummary(long activeCompanies, long activeSecurities, long companiesWithFinancialData,
            java.time.Instant lastSuccessfulUpdate, String ingestionStatus, java.time.Instant lastAttempt) { }
    public record MetricCoverage(String id, String label, String category, String unit, String description,
            List<String> operators, long companiesWithData) { }
}