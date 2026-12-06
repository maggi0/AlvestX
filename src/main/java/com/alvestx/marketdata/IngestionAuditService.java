package com.alvestx.marketdata;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class IngestionAuditService {
    private static final Logger log = LoggerFactory.getLogger(IngestionAuditService.class);
    private final JdbcTemplate jdbc;
    private final Map<Long, RunContext> activeRuns = new ConcurrentHashMap<>();
    public IngestionAuditService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public long start(String provider, String jobName) {
        Long id = jdbc.queryForObject("INSERT INTO ingestion_runs(provider, job_name, status) VALUES (?, ?, 'RUNNING') RETURNING id",
                Long.class, provider, jobName);
        activeRuns.put(id, new RunContext(provider, jobName));
        log.info("Starting ingestion run id={} provider={} job={}", id, provider, jobName);
        return id;
    }

    public void finish(long id, String status, int checked, int inserted, String errors) {
        String summary = errors == null || errors.isBlank() ? null : errors.substring(0, Math.min(errors.length(), 8000));
        jdbc.update("UPDATE ingestion_runs SET status = ?, securities_checked = ?, records_inserted = ?, error_summary = ?, finished_at = now() WHERE id = ?",
                status, checked, inserted, summary, id);
        RunContext context = activeRuns.remove(id);
        String provider = context == null ? "UNKNOWN" : context.provider();
        String job = context == null ? "unknown" : context.jobName();
        if ("FAILED".equals(status)) log.error("Ingestion run finished id={} provider={} job={} status={} checked={} inserted={} details={}", id, provider, job, status, checked, inserted, summary);
        else if ("PARTIAL".equals(status) || "SKIPPED".equals(status)) log.warn("Ingestion run finished id={} provider={} job={} status={} checked={} inserted={} details={}", id, provider, job, status, checked, inserted, summary);
        else if (checked == 0) log.warn("Ingestion run finished id={} provider={} job={} status={} checked=0 inserted={} details={}", id, provider, job, status, inserted, summary);
        else if (checked > 0 && inserted == 0 && summary != null) log.warn("Ingestion run finished id={} provider={} job={} status={} checked={} inserted=0; no new records were persisted. details={}", id, provider, job, status, checked, summary);
        else log.info("Ingestion run finished id={} provider={} job={} status={} checked={} inserted={} details={}", id, provider, job, status, checked, inserted, summary);
    }

    public List<RunSummary> recentRuns(int limit) {
        int bounded = Math.max(1, Math.min(limit, 200));
        return jdbc.query("SELECT id, provider, job_name, status, started_at, finished_at, securities_checked, records_inserted, error_summary FROM ingestion_runs ORDER BY started_at DESC LIMIT ?",
                (rs, row) -> new RunSummary(rs.getLong("id"), rs.getString("provider"), rs.getString("job_name"),
                        rs.getString("status"), rs.getTimestamp("started_at").toInstant(),
                        rs.getTimestamp("finished_at") == null ? null : rs.getTimestamp("finished_at").toInstant(),
                        rs.getInt("securities_checked"), rs.getInt("records_inserted"), rs.getString("error_summary")), bounded);
    }

    public RunSummary run(long id) {
        return jdbc.query("SELECT id,provider,job_name,status,started_at,finished_at,securities_checked,records_inserted,error_summary FROM ingestion_runs WHERE id=?",
                rs->rs.next()?new RunSummary(rs.getLong("id"),rs.getString("provider"),rs.getString("job_name"),rs.getString("status"),
                        rs.getTimestamp("started_at").toInstant(),rs.getTimestamp("finished_at")==null?null:rs.getTimestamp("finished_at").toInstant(),
                        rs.getInt("securities_checked"),rs.getInt("records_inserted"),rs.getString("error_summary")):null,id);
    }

    public List<ProviderUsage> usage(int days) {
        int bounded = Math.max(1, Math.min(days, 365));
        return jdbc.query("""
                SELECT provider, requested_at::date AS request_date, count(*) AS requests,
                       count(*) FILTER (WHERE success) AS successful, count(*) FILTER (WHERE NOT success) AS failed
                FROM provider_api_usage WHERE requested_at >= now() - (? * interval '1 day')
                GROUP BY provider, requested_at::date ORDER BY request_date DESC, provider
                """, (rs, row) -> new ProviderUsage(rs.getString("provider"), rs.getDate("request_date").toLocalDate(),
                        rs.getLong("requests"), rs.getLong("successful"), rs.getLong("failed")), bounded);
    }

    public record RunSummary(long id, String provider, String jobName, String status, java.time.Instant startedAt,
            java.time.Instant finishedAt, int securitiesChecked, int recordsInserted, String errorSummary) { }
    public record ProviderUsage(String provider, java.time.LocalDate requestDate, long requests, long successful, long failed) { }
    private record RunContext(String provider, String jobName) { }
}
