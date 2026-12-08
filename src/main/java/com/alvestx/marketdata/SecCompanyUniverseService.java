package com.alvestx.marketdata;

import com.alvestx.marketdata.provider.SecEdgarAdapter;
import com.alvestx.marketdata.provider.SecEdgarAdapter.SecCompanyRecord;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class SecCompanyUniverseService {
    private static final Logger log = LoggerFactory.getLogger(SecCompanyUniverseService.class);
    private final JdbcTemplate jdbc;
    private final SecEdgarAdapter sec;
    private final Clock clock;
    private final int minimumRecords;

    public SecCompanyUniverseService(JdbcTemplate jdbc, SecEdgarAdapter sec, Clock clock,
            @Value("${providers.sec.universe.minimum-records:1000}") int minimumRecords) {
        this.jdbc = jdbc;
        this.sec = sec;
        this.clock = clock;
        this.minimumRecords = minimumRecords;
    }

    public UniverseRefreshResult refresh() {
        Instant refreshStarted = clock.instant();
        List<SecCompanyRecord> fetched = sec.marketWideCompanyDirectory();
        if (fetched.size() < minimumRecords) {
            throw new IllegalStateException("SEC ticker mapping returned " + fetched.size()
                    + " rows, below the configured safety minimum of " + minimumRecords);
        }

        Map<String, SecCompanyRecord> securities = new LinkedHashMap<>();
        Map<String, SecCompanyRecord> companies = new LinkedHashMap<>();
        for (SecCompanyRecord record : fetched) {
            if (record.cik() == null || record.cik().isBlank() || record.ticker() == null || record.ticker().isBlank()) continue;
            String cik = padCik(record.cik());
            String ticker = record.ticker().trim().toUpperCase(java.util.Locale.ROOT);
            String exchange = record.exchange() == null || record.exchange().isBlank() ? "UNKNOWN" : record.exchange().trim();
            SecCompanyRecord normalized = new SecCompanyRecord(cik,
                    record.name() == null || record.name().isBlank() ? ticker : record.name().trim(), ticker, exchange);
            companies.putIfAbsent(cik, normalized);
            securities.putIfAbsent(cik + "|" + ticker + "|" + exchange, normalized);
        }
        if (companies.size() < minimumRecords / 2) {
            throw new IllegalStateException("SEC ticker mapping did not contain enough unique companies; refusing to inactivate existing securities");
        }

        List<Object[]> companyRows = companies.values().stream()
                .map(record -> new Object[]{record.cik(), record.name()}).toList();
        batch("""
                INSERT INTO companies(sec_cik, legal_name, universe_status, universe_source,
                    universe_first_seen_at, universe_last_seen_at)
                VALUES (?, ?, 'DISCOVERED', 'SEC_EDGAR', now(), now())
                ON CONFLICT(sec_cik) DO UPDATE SET legal_name = EXCLUDED.legal_name,
                    universe_last_seen_at = now()
                """, companyRows);

        Map<String, Long> companyIds = new LinkedHashMap<>();
        jdbc.query("SELECT id, sec_cik FROM companies", (rs, row) ->
                new CompanyId(rs.getLong("id"), rs.getString("sec_cik").trim()))
                .forEach(company -> companyIds.put(company.cik(), company.id()));

        List<Object[]> securityRows = new ArrayList<>();
        List<SecCompanyRecord> ordered = securities.values().stream()
                .sorted(java.util.Comparator.comparing(SecCompanyRecord::cik).thenComparing(SecCompanyRecord::ticker)
                        .thenComparing(SecCompanyRecord::exchange)).toList();
        for (SecCompanyRecord record : ordered) {
            Long companyId = companyIds.get(record.cik());
            if (companyId != null) securityRows.add(new Object[]{companyId, record.ticker(), record.exchange()});
        }
        int mappingConflicts = 0;
        String upsertSecurity = """
                INSERT INTO securities(company_id, ticker, exchange, is_active, universe_source,
                    first_seen_at, last_seen_at, inactive_at)
                VALUES (?, ?, ?, TRUE, 'SEC_EDGAR', now(), now(), NULL)
                ON CONFLICT(ticker, exchange) DO UPDATE SET is_active = TRUE, last_seen_at = now(), inactive_at = NULL
                WHERE securities.company_id = EXCLUDED.company_id
                """;
        for (int from = 0; from < securityRows.size(); from += 500) {
            List<Object[]> batch = securityRows.subList(from, Math.min(from + 500, securityRows.size()));
            int[] counts = jdbc.batchUpdate(upsertSecurity, batch);
            for (int count : counts) if (count == 0) mappingConflicts++;
        }

        Timestamp refreshStart = Timestamp.from(refreshStarted);
        int inactivated = 0;
        if (mappingConflicts == 0) {
            inactivated = jdbc.update("""
                    UPDATE securities SET is_active = FALSE, inactive_at = now()
                    WHERE universe_source = 'SEC_EDGAR' AND is_active AND last_seen_at < ?
                    """, refreshStart);
            jdbc.update("""
                    UPDATE companies c SET universe_status = 'INACTIVE'
                    WHERE c.universe_source = 'SEC_EDGAR' AND NOT EXISTS (
                        SELECT 1 FROM securities s WHERE s.company_id = c.id AND s.is_active)
                    """);
            jdbc.update("""
                    UPDATE companies c SET universe_status = 'DISCOVERED'
                    WHERE c.universe_status = 'INACTIVE' AND EXISTS (
                        SELECT 1 FROM securities s WHERE s.company_id = c.id AND s.is_active)
                    """);
        } else {
            log.error("SEC ticker universe deactivation was skipped due to {} ticker-to-CIK conflicts", mappingConflicts);
        }
        log.info("SEC ticker universe refreshed companies={} securities={} inactivated={} mappingConflicts={}",
                companies.size(), securityRows.size(), inactivated, mappingConflicts);
        return new UniverseRefreshResult(companies.size(), securityRows.size(), inactivated, mappingConflicts);
    }

    public List<CompanyRef> activeCompanies() {
        return jdbc.query("""
                SELECT c.id, c.sec_cik, c.legal_name, c.universe_status
                FROM companies c WHERE EXISTS (SELECT 1 FROM securities s WHERE s.company_id = c.id AND s.is_active)
                ORDER BY c.sec_cik
                """, (rs, row) -> new CompanyRef(rs.getLong("id"), rs.getString("sec_cik").trim(),
                rs.getString("legal_name"), rs.getString("universe_status")));
    }

    private void batch(String sql, List<Object[]> rows) {
        for (int from = 0; from < rows.size(); from += 500) {
            jdbc.batchUpdate(sql, rows.subList(from, Math.min(from + 500, rows.size())));
        }
    }

    private static String padCik(String cik) {
        try { return String.format(java.util.Locale.ROOT, "%010d", Long.parseLong(cik)); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("Invalid SEC CIK: " + cik, e); }
    }

    public record CompanyRef(long id, String cik, String name, String status) { }
    public record UniverseRefreshResult(int companies, int securities, int inactivated, int mappingConflicts) { }
    private record CompanyId(long id, String cik) { }
}