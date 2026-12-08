package com.alvestx.marketdata;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SecMarketWideController {
    private final JdbcTemplate jdbc;
    private final SecBulkCompanyFactsIngestionService bulkIngestion;

    public SecMarketWideController(JdbcTemplate jdbc, SecBulkCompanyFactsIngestionService bulkIngestion) {
        this.jdbc = jdbc;
        this.bulkIngestion = bulkIngestion;
    }

    @PostMapping("/api/admin/data-ingestion/sec-market-wide/run")
    public ResponseEntity<Map<String, String>> run() {
        if (!bulkIngestion.requestImmediateRun()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", "SEC market-wide ingestion is already queued or running"));
        }
        return ResponseEntity.accepted().body(Map.of("message", "SEC ticker universe refresh and CompanyFacts bulk processing queued"));
    }

    @GetMapping("/api/admin/data-ingestion/sec-market-wide/status")
    public Map<String, Object> status() {
        List<Map<String, Object>> latest = jdbc.queryForList("""
                SELECT id, archive_url AS "archiveUrl", archive_etag AS "etag", status, started_at AS "startedAt",
                       finished_at AS "finishedAt", last_cik AS "lastCik", entries_processed AS "entriesProcessed",
                       companies_processed AS "companiesProcessed", facts_inserted AS "factsInserted", failures,
                       error_summary AS "errorSummary"
                FROM sec_bulk_ingestion_jobs ORDER BY id DESC LIMIT 1
                """);
        List<Map<String, Object>> coverage = jdbc.queryForList("""
                SELECT universe_status AS status, COUNT(*) AS companies
                FROM companies WHERE universe_source = 'SEC_EDGAR' GROUP BY universe_status ORDER BY universe_status
                """);
        Integer pendingFailures = jdbc.queryForObject("SELECT COUNT(*) FROM sec_bulk_ingestion_failures WHERE resolved_at IS NULL", Integer.class);
        return Map.of("latestJob", latest.isEmpty() ? Map.of() : latest.getFirst(),
                "universeCoverage", coverage, "pendingCompanyFailures", pendingFailures == null ? 0 : pendingFailures);
    }
}