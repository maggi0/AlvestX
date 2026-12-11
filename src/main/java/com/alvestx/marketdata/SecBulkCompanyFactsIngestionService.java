package com.alvestx.marketdata;

import com.alvestx.marketdata.SecCompanyUniverseService.CompanyRef;
import com.alvestx.marketdata.provider.ProviderHttp;
import com.alvestx.marketdata.provider.SecEdgarAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class SecBulkCompanyFactsIngestionService {
    private static final Logger log = LoggerFactory.getLogger(SecBulkCompanyFactsIngestionService.class);
    private static final String JOB_KEY = "sec-companyfacts-bulk";
    private static final Pattern CIK_ENTRY = Pattern.compile("(?i)(?:^|/)CIK0*(\\d+)\\.json$");
    private final JdbcTemplate jdbc;
    private final SecEdgarAdapter sec;
    private final SecCompanyUniverseService universe;
    private final SecIngestionService rawFacts;
    private final SecFinancialMetricService metrics;
    private final IngestionAuditService audit;
    private final ObjectMapper objectMapper;
    private final TaskScheduler taskScheduler;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean();
    private final int checkpointInterval;
    private final Duration lockRetryDelay;

    public SecBulkCompanyFactsIngestionService(JdbcTemplate jdbc, SecEdgarAdapter sec,
            SecCompanyUniverseService universe, SecIngestionService rawFacts, SecFinancialMetricService metrics,
            IngestionAuditService audit, ObjectMapper objectMapper, TaskScheduler taskScheduler, Clock clock,
            @Value("${providers.sec.bulk.checkpoint-interval:25}") int checkpointInterval,
            @Value("${providers.sec.bulk.lock-retry-delay:PT5M}") Duration lockRetryDelay) {
        this.jdbc = jdbc;
        this.sec = sec;
        this.universe = universe;
        this.rawFacts = rawFacts;
        this.metrics = metrics;
        this.audit = audit;
        this.objectMapper = objectMapper;
        this.taskScheduler = taskScheduler;
        this.clock = clock;
        this.checkpointInterval = Math.max(1, checkpointInterval);
        this.lockRetryDelay = lockRetryDelay.isNegative() || lockRetryDelay.isZero()
                ? Duration.ofMinutes(5) : lockRetryDelay;
    }

    @Scheduled(cron = "${ingestion.schedule.sec-bulk-cron:0 30 4 * * *}", zone = "America/New_York")
    public void scheduledRun() {
        if (!requestImmediateRun()) log.info("SEC bulk CompanyFacts run skipped: a run is already queued or running");
    }

    @EventListener(ApplicationReadyEvent.class)
    public void runInitialImportWhenNeeded() {
        try {
            Boolean completed = jdbc.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM sec_bulk_ingestion_jobs WHERE status IN ('SUCCEEDED', 'NOT_MODIFIED'))
                    """, Boolean.class);
            if (!Boolean.TRUE.equals(completed) && requestImmediateRun()) {
                log.info("Queued initial SEC ticker universe refresh and CompanyFacts archive import");
            }
        } catch (DataAccessException e) {
            log.warn("Skipping initial SEC CompanyFacts import check because its database schema is unavailable: {}",
                    e.getMostSpecificCause().getMessage());
        }
    }

    public boolean requestImmediateRun() {
        if (!running.compareAndSet(false, true)) return false;
        try {
            ScheduledFuture<?> future = taskScheduler.schedule(this::execute, clock.instant());
            if (future == null) {
                running.set(false);
                return false;
            }
            return true;
        } catch (RuntimeException e) {
            running.set(false);
            throw e;
        }
    }

    public void execute() {
        UUID lockToken = UUID.randomUUID();
        Long auditRun = null;
        RunJob job = null;
        Path archiveFile = null;
        try {
            if (!acquireLock(lockToken)) {
                log.info("SEC bulk CompanyFacts run skipped: another application worker holds the ingestion lease");
                scheduleLeaseRetry();
                return;
            }
            auditRun = audit.start("SEC_EDGAR", "sec-market-wide-companyfacts-bulk");
            SecCompanyUniverseService.UniverseRefreshResult universeResult = universe.refresh();
            List<CompanyRef> companies = universe.activeCompanies();
            Map<String, CompanyRef> companiesByCik = new HashMap<>();
            companies.forEach(company -> companiesByCik.put(company.cik(), company));
            job = prepareJob(sec.companyFactsArchiveUrl());
            Map<String, String> requestHeaders = conditionalHeaders(job);
            RunJob activeJob = job;
            ProviderHttp.StreamResult<Path> response = sec.downloadCompanyFactsArchive(requestHeaders,
                    body -> cacheArchive(body.inputStream()));
            archiveFile = response.value();
            if (response.notModified()) {
                jdbc.update("""
                        UPDATE sec_bulk_ingestion_jobs SET status = 'NOT_MODIFIED', finished_at = now(),
                            archive_etag = COALESCE(?, archive_etag), archive_last_modified = COALESCE(?, archive_last_modified)
                        WHERE id = ?
                        """, response.etag(), response.lastModified(), job.id());
                audit.finish(auditRun, "SUCCEEDED", 0, 0, "SEC CompanyFacts archive was not modified; cached facts retained");
                return;
            }

            ProcessStats result;
            try (InputStream archive = Files.newInputStream(archiveFile)) {
                result = processArchive(archive, response.etag(), response.lastModified(), activeJob, companiesByCik, lockToken);
            }
            int unresolvedFailures = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM sec_bulk_ingestion_failures WHERE job_id = ? AND resolved_at IS NULL
                    """, Integer.class, job.id());
            boolean archivePartial = unresolvedFailures > 0;
            String jobStatus = archivePartial ? "PARTIAL" : "SUCCEEDED";
            String runStatus = archivePartial || universeResult.mappingConflicts() > 0 ? "PARTIAL" : "SUCCEEDED";
            String detail = joinErrors(result.errors(), universeResult.mappingConflicts());
            jdbc.update("""
                    UPDATE sec_bulk_ingestion_jobs SET status = ?, finished_at = now(),
                        archive_etag = COALESCE(?, archive_etag), archive_last_modified = COALESCE(?, archive_last_modified),
                        error_summary = ?
                    WHERE id = ?
                    """, jobStatus, response.etag(), response.lastModified(), detail, job.id());
            audit.finish(auditRun, runStatus, result.companiesProcessed(), (int) Math.min(Integer.MAX_VALUE, result.factsInserted()), detail);
        } catch (Exception e) {
            String message = safeMessage(e);
            if (job != null) jdbc.update("""
                    UPDATE sec_bulk_ingestion_jobs SET status = 'FAILED', finished_at = now(), error_summary = ? WHERE id = ?
                    """, message, job.id());
            if (auditRun != null) audit.finish(auditRun, "FAILED", 0, 0, message);
            log.error("SEC bulk CompanyFacts ingestion failed: {}", message, e);
        } finally {
            if (archiveFile != null) {
                try { Files.deleteIfExists(archiveFile); }
                catch (IOException e) { log.warn("Could not remove temporary SEC CompanyFacts archive file {}", archiveFile, e); }
            }
            releaseLock(lockToken);
            running.set(false);
        }
    }

    ProcessStats processArchive(InputStream archive, String etag, String lastModified, RunJob job,
            Map<String, CompanyRef> companiesByCik, UUID lockToken) {
        Set<String> processed = prepareArchiveVersion(job, etag, lastModified);
        List<String> errors = new ArrayList<>();
        int companiesProcessed = 0;
        int failureCount = 0;
        long factsInserted = 0;
        int checkpointCount = 0;
        try (ZipInputStream zip = new ZipInputStream(archive)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                Matcher matcher = CIK_ENTRY.matcher(entry.getName());
                if (!matcher.find()) {
                    zip.closeEntry();
                    continue;
                }
                String cik = padCik(matcher.group(1));
                CompanyRef company = companiesByCik.get(cik);
                if (company == null || processed.contains(cik)) {
                    zip.closeEntry();
                    continue;
                }
                int insertedFacts = 0;
                boolean processedSuccessfully = false;
                int currentFailure = 0;
                try {
                    jdbc.update("""
                            UPDATE companies SET universe_status = 'INGESTION_PENDING'
                            WHERE id = ? AND universe_status IN ('DISCOVERED', 'FAILED')
                            """, company.id());
                    JsonNode companyFacts = objectMapper.readTree(new NonClosingInputStream(zip));
                    insertedFacts = rawFacts.storeCompanyFacts(company.id(), cik, companyFacts);
                    metrics.refresh(company.id());
                    int usableMetrics = jdbc.queryForObject("""
                            SELECT COUNT(*) FROM normalized_financial_metrics
                            WHERE company_id = ? AND quality_status <> 'CONFLICTING_MAPPING'
                            """, Integer.class, company.id());
                    String status = usableMetrics > 0 ? "INGESTED" : "PARTIALLY_INGESTED";
                    jdbc.update("UPDATE companies SET universe_status = ? WHERE id = ?", status, company.id());
                    jdbc.update("""
                            INSERT INTO sec_bulk_processed_companies(job_id, company_cik, entry_name, facts_inserted)
                            VALUES (?, ?, ?, ?) ON CONFLICT(job_id, company_cik) DO UPDATE SET
                                entry_name = EXCLUDED.entry_name, facts_inserted = EXCLUDED.facts_inserted, processed_at = now()
                            """, job.id(), cik, entry.getName(), insertedFacts);
                    jdbc.update("""
                            UPDATE sec_bulk_ingestion_failures SET resolved_at = now()
                            WHERE job_id = ? AND company_cik = ? AND resolved_at IS NULL
                            """, job.id(), cik);
                    processed.add(cik);
                    processedSuccessfully = true;
                    companiesProcessed++;
                    factsInserted += insertedFacts;
                } catch (Exception e) {
                    failureCount++;
                    currentFailure = 1;
                    String message = safeMessage(e);
                    if (errors.size() < 20) errors.add(cik + ": " + message);
                    jdbc.update("UPDATE companies SET universe_status = ? WHERE id = ?",
                            metrics.hasNormalizedMetrics(company.id()) ? "PARTIALLY_INGESTED" : "FAILED", company.id());
                    jdbc.update("""
                            INSERT INTO sec_bulk_ingestion_failures(job_id, company_cik, entry_name, error_summary)
                            VALUES (?, ?, ?, ?)
                            ON CONFLICT(job_id, company_cik, entry_name) DO UPDATE SET error_summary = EXCLUDED.error_summary,
                                failed_at = now(), resolved_at = NULL
                            """, job.id(), cik, entry.getName(), message.substring(0, Math.min(message.length(), 1000)));
                    log.error("SEC CompanyFacts entry failed cik={} entry={} reason={}", cik, entry.getName(), message);
                } finally {
                    zip.closeEntry();
                }
                jdbc.update("""
                        UPDATE sec_bulk_ingestion_jobs SET last_cik = ?, entries_processed = entries_processed + 1,
                            companies_processed = companies_processed + ?, facts_inserted = facts_inserted + ?,
                            failures = failures + ? WHERE id = ?
                        """, cik, processedSuccessfully ? 1 : 0, insertedFacts, currentFailure, job.id());
                if (++checkpointCount % checkpointInterval == 0) renewLock(lockToken);
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Could not read SEC CompanyFacts ZIP entry", e);
        }
        return new ProcessStats(companiesProcessed, factsInserted, failureCount, errors);
    }

    private static Path cacheArchive(InputStream input) {
        Path archive = null;
        try {
            archive = Files.createTempFile("alvestx-sec-companyfacts-", ".zip");
            try (OutputStream output = Files.newOutputStream(archive)) {
                input.transferTo(output);
            }
            return archive;
        } catch (IOException e) {
            if (archive != null) {
                try { Files.deleteIfExists(archive); }
                catch (IOException cleanupFailure) { e.addSuppressed(cleanupFailure); }
            }
            throw new IllegalStateException("Could not spool SEC CompanyFacts archive to temporary storage", e);
        }
    }

    private Set<String> prepareArchiveVersion(RunJob job, String responseEtag, String responseLastModified) {
        boolean metadataChanged = job.resuming() &&
                ((!java.util.Objects.equals(job.etag(), responseEtag) && (job.etag() != null || responseEtag != null)) ||
                (!java.util.Objects.equals(job.lastModified(), responseLastModified) && (job.lastModified() != null || responseLastModified != null)) ||
                (job.etag() == null && job.lastModified() == null && responseEtag == null && responseLastModified == null));
        if (metadataChanged) {
            jdbc.update("DELETE FROM sec_bulk_processed_companies WHERE job_id = ?", job.id());
            jdbc.update("DELETE FROM sec_bulk_ingestion_failures WHERE job_id = ?", job.id());
            jdbc.update("""
                    UPDATE sec_bulk_ingestion_jobs SET entries_processed = 0, companies_processed = 0,
                        facts_inserted = 0, failures = 0, last_cik = NULL, error_summary = NULL WHERE id = ?
                    """, job.id());
        }
        jdbc.update("""
                UPDATE sec_bulk_ingestion_jobs SET status = 'RUNNING', started_at = now(), finished_at = NULL,
                    archive_etag = COALESCE(?, archive_etag), archive_last_modified = COALESCE(?, archive_last_modified)
                WHERE id = ?
                """, responseEtag, responseLastModified, job.id());
        return new HashSet<>(jdbc.query("SELECT company_cik FROM sec_bulk_processed_companies WHERE job_id = ?",
                (rs, row) -> rs.getString(1).trim(), job.id()));
    }

    private RunJob prepareJob(String archiveUrl) {
        List<RunJob> recent = jdbc.query("""
                SELECT id, archive_etag, archive_last_modified, status FROM sec_bulk_ingestion_jobs
                WHERE archive_url = ? ORDER BY id DESC LIMIT 1
                """, (rs, row) -> new RunJob(rs.getLong("id"), rs.getString("archive_etag"),
                rs.getString("archive_last_modified"), rs.getString("status"), false, null), archiveUrl);
        RunJob previous = recent.isEmpty() ? null : recent.getFirst();
        Integer pendingFailures = previous == null ? 0 : jdbc.queryForObject("""
                SELECT COUNT(*) FROM sec_bulk_ingestion_failures WHERE job_id = ? AND resolved_at IS NULL
                """, Integer.class, previous.id());
        boolean resumable = previous != null && (Set.of("RUNNING", "FAILED").contains(previous.status()) ||
                ("PARTIAL".equals(previous.status()) && pendingFailures != null && pendingFailures > 0));
        if (resumable) {
            jdbc.update("UPDATE sec_bulk_ingestion_jobs SET status = 'RUNNING', started_at = now(), finished_at = NULL WHERE id = ?", previous.id());
            return new RunJob(previous.id(), previous.etag(), previous.lastModified(), previous.status(), true, null);
        }
        Long id = jdbc.queryForObject("""
                INSERT INTO sec_bulk_ingestion_jobs(archive_url, archive_etag, archive_last_modified, status)
                VALUES (?, ?, ?, 'RUNNING') RETURNING id
                """, Long.class, archiveUrl, previous == null ? null : previous.etag(),
                previous == null ? null : previous.lastModified());
        String conditionalEtag = previous != null && Set.of("SUCCEEDED", "NOT_MODIFIED").contains(previous.status())
                ? previous.etag() : null;
        String conditionalModified = conditionalEtag == null && previous != null && Set.of("SUCCEEDED", "NOT_MODIFIED").contains(previous.status())
                ? previous.lastModified() : null;
        return new RunJob(id, previous == null ? null : previous.etag(), previous == null ? null : previous.lastModified(),
                "RUNNING", false, conditionalEtag, conditionalModified);
    }

    private Map<String, String> conditionalHeaders(RunJob job) {
        Map<String, String> headers = new HashMap<>();
        if (job.conditionalEtag() != null && !job.conditionalEtag().isBlank()) headers.put("If-None-Match", job.conditionalEtag());
        if (job.conditionalLastModified() != null && !job.conditionalLastModified().isBlank()) {
            headers.put("If-Modified-Since", job.conditionalLastModified());
        }
        return headers;
    }

    private boolean acquireLock(UUID token) {
        List<Integer> acquired = jdbc.query("""
                INSERT INTO ingestion_job_locks(job_key, lock_token, lease_until)
                VALUES (?, ?, clock_timestamp() + INTERVAL '30 minutes')
                ON CONFLICT(job_key) DO UPDATE SET lock_token = EXCLUDED.lock_token,
                    lease_until = EXCLUDED.lease_until
                WHERE ingestion_job_locks.lease_until < clock_timestamp()
                RETURNING 1
                """, (rs, row) -> rs.getInt(1), JOB_KEY, token);
        return !acquired.isEmpty();
    }

    private void scheduleLeaseRetry() {
        if (!hasRunningJob()) return;
        Instant retryAt = clock.instant().plus(lockRetryDelay);
        try {
            taskScheduler.schedule(this::retryRunningJob, retryAt);
            log.info("Scheduled SEC bulk CompanyFacts retry after active lease at {}", retryAt);
        } catch (RuntimeException e) {
            log.warn("Could not schedule SEC bulk CompanyFacts lease retry: {}", safeMessage(e));
        }
    }

    private void retryRunningJob() {
        if (hasRunningJob() && !requestImmediateRun()) {
            log.info("SEC bulk CompanyFacts lease retry skipped: a run is already queued or running");
        }
    }

    private boolean hasRunningJob() {
        Boolean jobRunning = jdbc.queryForObject("""
                SELECT COALESCE((SELECT status = 'RUNNING' FROM sec_bulk_ingestion_jobs ORDER BY id DESC LIMIT 1), FALSE)
                """, Boolean.class);
        return Boolean.TRUE.equals(jobRunning);
    }

    private void renewLock(UUID token) {
        jdbc.update("UPDATE ingestion_job_locks SET lease_until = clock_timestamp() + INTERVAL '30 minutes' WHERE job_key = ? AND lock_token = ?",
                JOB_KEY, token);
    }

    private void releaseLock(UUID token) {
        jdbc.update("DELETE FROM ingestion_job_locks WHERE job_key = ? AND lock_token = ?", JOB_KEY, token);
    }

    private static String padCik(String value) {
        try { return String.format(java.util.Locale.ROOT, "%010d", Long.parseLong(value)); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("Invalid CIK in SEC archive: " + value, e); }
    }

    private static String joinErrors(List<String> errors, int mappingConflicts) {
        List<String> details = new ArrayList<>(errors);
        if (mappingConflicts > 0) details.add("SEC ticker map had " + mappingConflicts + " ticker-to-CIK conflicts; existing associations were retained");
        return details.isEmpty() ? null : String.join("; ", details);
    }

    private static String safeMessage(Exception exception) {
        return exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
    }

    record RunJob(long id, String etag, String lastModified, String status, boolean resuming,
            String conditionalEtag, String conditionalLastModified) {
        private RunJob(long id, String etag, String lastModified, String status, boolean resuming, String conditionalEtag) {
            this(id, etag, lastModified, status, resuming, conditionalEtag, null);
        }
    }

    record ProcessStats(int companiesProcessed, long factsInserted, int failures, List<String> errors) { }

    private static final class NonClosingInputStream extends FilterInputStream {
        private NonClosingInputStream(InputStream input) { super(input); }
        @Override public void close() { }
    }
}