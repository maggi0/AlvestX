package com.alvestx.fundamentals;

import java.math.BigDecimal;
import java.sql.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Flags directly comparable FMP statement fields that differ from SEC XBRL facts. */
@Service
public class ProviderConflictService {
    private static final Map<String, Set<String>> SEC_TAGS = Map.of(
            "revenue", Set.of("RevenueFromContractWithCustomerExcludingAssessedTax", "RevenueFromContractWithCustomerIncludingAssessedTax", "Revenues", "SalesRevenueNet"),
            "netincome", Set.of("NetIncomeLoss", "ProfitLoss"),
            "operatingincome", Set.of("OperatingIncomeLoss"),
            "totalassets", Set.of("Assets"),
            "totalliabilities", Set.of("Liabilities"),
            "grossprofit", Set.of("GrossProfit"),
            "eps", Set.of("EarningsPerShareBasic"),
            "epsdiluted", Set.of("EarningsPerShareDiluted")
    );
    private final JdbcTemplate jdbc;

    public ProviderConflictService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public int detectCompanyConflicts(long companyId) {
        List<Candidate> candidates = jdbc.query("""
                WITH latest_xbrl AS (
                    SELECT x.*, row_number() OVER (PARTITION BY company_id, concept, unit, reporting_period_end,
                        period_start, fiscal_year, fiscal_period ORDER BY publication_date DESC NULLS LAST, retrieved_at DESC) AS version_rank
                    FROM sec_xbrl_facts x
                )
                SELECT s.id AS security_id, f.id AS fmp_id, x.id AS sec_id, f.metric_key, x.concept,
                       f.source_record_id AS fmp_source, x.source_record_id AS sec_source,
                       f.value_numeric AS fmp_value, x.value AS sec_value, f.currency, f.reporting_period_end
                FROM fundamental_observations f
                JOIN securities s ON s.id = f.security_id
                JOIN latest_xbrl x ON x.company_id = s.company_id AND x.version_rank = 1
                    AND x.reporting_period_end = f.reporting_period_end
                    AND x.fiscal_year = f.fiscal_year
                    AND (x.fiscal_period = f.fiscal_period OR (f.fiscal_period = 'Q4' AND x.fiscal_period = 'FY'))
                    AND x.currency = f.currency
                WHERE s.company_id = ? AND f.provider = 'FMP' AND f.value_numeric IS NOT NULL
                    AND f.reporting_period_end IS NOT NULL AND f.fiscal_year IS NOT NULL
                    AND f.fiscal_period IS NOT NULL AND f.currency IS NOT NULL
                    AND ((f.fiscal_period = 'FY' AND x.form_type LIKE '10-K%'
                          AND ((lower(f.metric_key) IN ('totalassets', 'totalliabilities') AND x.period_start IS NULL)
                            OR (lower(f.metric_key) NOT IN ('totalassets', 'totalliabilities') AND x.period_start BETWEEN x.reporting_period_end - 400 AND x.reporting_period_end - 330)))
                      OR (f.fiscal_period IN ('Q1', 'Q2', 'Q3') AND x.form_type LIKE '10-Q%'
                          AND ((lower(f.metric_key) IN ('totalassets', 'totalliabilities') AND x.period_start IS NULL)
                            OR (lower(f.metric_key) NOT IN ('totalassets', 'totalliabilities') AND x.period_start BETWEEN x.reporting_period_end - 120 AND x.reporting_period_end - 60)))
                      OR (f.fiscal_period = 'Q4' AND x.form_type LIKE '10-K%'
                          AND ((lower(f.metric_key) IN ('totalassets', 'totalliabilities') AND x.period_start IS NULL)
                            OR (lower(f.metric_key) NOT IN ('totalassets', 'totalliabilities') AND x.period_start BETWEEN x.reporting_period_end - 120 AND x.reporting_period_end - 60)))
                    )
                """, (rs, row) -> new Candidate(rs.getLong("security_id"), rs.getLong("fmp_id"), rs.getLong("sec_id"),
                rs.getString("metric_key"), rs.getString("concept"), rs.getString("fmp_source"), rs.getString("sec_source"),
                rs.getBigDecimal("fmp_value"), rs.getBigDecimal("sec_value"), rs.getString("currency").trim(),
                rs.getDate("reporting_period_end").toLocalDate()), companyId);
        int conflicts = 0;
        for (Candidate candidate : candidates) {
            Set<String> tags = SEC_TAGS.get(candidate.metric().toLowerCase(Locale.ROOT));
            if (tags == null || !tags.contains(candidate.concept()) || !materiallyDifferent(candidate.fmpValue(), candidate.secValue())) continue;
            int inserted = jdbc.update("""
                    INSERT INTO source_value_conflicts(security_id, metric_key, reporting_period_end, provider_a,
                        source_record_a, value_a, provider_b, source_record_b, value_b, currency)
                    VALUES (?, ?, ?, 'FMP', ?, ?, 'SEC_EDGAR', ?, ?, ?)
                    ON CONFLICT(security_id, metric_key, reporting_period_end, source_record_a, source_record_b) DO NOTHING
                    """, candidate.securityId(), candidate.metric(), Date.valueOf(candidate.reportingPeriodEnd()), candidate.fmpSource(), candidate.fmpValue(),
                    candidate.secSource(), candidate.secValue(), candidate.currency());
            if (inserted > 0) {
                jdbc.update("UPDATE fundamental_observations SET quality_status = 'CONFLICTING_PROVIDER' WHERE id = ?", candidate.fmpId());
                jdbc.update("UPDATE sec_xbrl_facts SET quality_status = 'CONFLICTING_PROVIDER' WHERE id = ?", candidate.secId());
                conflicts += inserted;
            }
        }
        return conflicts;
    }

    public List<Conflict> recent(int limit) {
        int bounded = Math.max(1, Math.min(limit, 200));
        return jdbc.query("""
                SELECT c.id, s.ticker, s.exchange, c.metric_key, c.reporting_period_end,
                       c.provider_a, c.value_a, c.provider_b, c.value_b, c.currency, c.detected_at
                FROM source_value_conflicts c JOIN securities s ON s.id = c.security_id
                ORDER BY c.detected_at DESC LIMIT ?
                """, (rs, row) -> new Conflict(rs.getLong("id"), rs.getString("ticker"), rs.getString("exchange"),
                rs.getString("metric_key"), rs.getDate("reporting_period_end").toLocalDate(), rs.getString("provider_a"),
                rs.getBigDecimal("value_a"), rs.getString("provider_b"), rs.getBigDecimal("value_b"),
                rs.getString("currency").trim(), rs.getTimestamp("detected_at").toInstant()), bounded);
    }

    private static boolean materiallyDifferent(BigDecimal left, BigDecimal right) {
        BigDecimal scale = left.abs().max(right.abs()).movePointLeft(6).max(new BigDecimal("0.000001"));
        return left.subtract(right).abs().compareTo(scale) > 0;
    }

    private record Candidate(long securityId, long fmpId, long secId, String metric, String concept,
            String fmpSource, String secSource, BigDecimal fmpValue, BigDecimal secValue, String currency,
            java.time.LocalDate reportingPeriodEnd) { }
    public record Conflict(long id, String ticker, String exchange, String metric, java.time.LocalDate reportingPeriodEnd,
            String providerA, BigDecimal valueA, String providerB, BigDecimal valueB, String currency, java.time.Instant detectedAt) { }
}
