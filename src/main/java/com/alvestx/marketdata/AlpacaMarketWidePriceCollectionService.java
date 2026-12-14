package com.alvestx.marketdata;

import com.alvestx.marketdata.provider.AlpacaOptionsDataProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Date;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

@Service
public class AlpacaMarketWidePriceCollectionService {
    private static final Logger log = LoggerFactory.getLogger(AlpacaMarketWidePriceCollectionService.class);
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private final JdbcTemplate jdbc;
    private final AlpacaOptionsDataProvider provider;
    private final IngestionAuditService audit;
    private final ObjectMapper objectMapper;
    private final UsEquityTradingCalendar calendar;
    private final Clock clock;
    private final Duration availabilityBuffer;
    private final Duration retryDelay;
    private final int maxSecuritiesPerRun;
    private final int batchSize;
    private final int maxBackfillDays;

    public AlpacaMarketWidePriceCollectionService(JdbcTemplate jdbc, AlpacaOptionsDataProvider provider,
            IngestionAuditService audit, ObjectMapper objectMapper, UsEquityTradingCalendar calendar, Clock clock,
            @Value("${ingestion.eod.availability-buffer:PT5H}") Duration availabilityBuffer,
            @Value("${providers.alpaca.prices.retry-delay:PT6H}") Duration retryDelay,
            @Value("${providers.alpaca.prices.max-securities-per-run:12000}") int maxSecuritiesPerRun,
            @Value("${providers.alpaca.prices.batch-size:100}") int batchSize,
            @Value("${providers.alpaca.prices.max-backfill-days:365}") int maxBackfillDays) {
        this.jdbc = jdbc;
        this.provider = provider;
        this.audit = audit;
        this.objectMapper = objectMapper;
        this.calendar = calendar;
        this.clock = clock;
        this.availabilityBuffer = availabilityBuffer;
        this.retryDelay = retryDelay;
        this.maxSecuritiesPerRun = Math.max(1, maxSecuritiesPerRun);
        this.batchSize = Math.max(1, Math.min(100, batchSize));
        this.maxBackfillDays = Math.max(1, maxBackfillDays);
    }

    public void collectLatest() {
        if (!provider.isConfigured()) {
            long run = audit.start("ALPACA", "market-wide-iex-daily-prices");
            audit.finish(run, "SKIPPED", 0, 0, "ALPACA_API_KEY and ALPACA_API_SECRET are not configured");
            return;
        }
        LocalDate date = EodCollectionSchedule.latestEligibleTradingDate(clock, calendar, availabilityBuffer);
        List<LocalDate> retryDates = jdbc.query("""
                SELECT DISTINCT observation_date
                FROM eod_provider_collection_state
                WHERE provider='ALPACA' AND dataset='stock-bars' AND status IN ('PENDING','FAILED')
                  AND observation_date>=? AND observation_date<?
                  AND last_attempted_at<=now()-make_interval(secs=>CAST(? AS double precision))
                ORDER BY observation_date LIMIT 1
                """, (rs, row) -> rs.getDate(1).toLocalDate(), Date.valueOf(date.minusDays(7)),
                Date.valueOf(date), retryDelay.toSeconds());
        retryDates.forEach(pendingDate -> collectDate(pendingDate, false));
        collectDate(date, false);
    }

    public BackfillJob enqueueBackfill(BackfillRequest request) {
        if (!provider.isConfigured()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Alpaca credentials are not configured");
        }
        if (request == null || request.startDate() == null || request.endDate() == null
                || request.startDate().isAfter(request.endDate())) {
            throw new IllegalArgumentException("A valid startDate and endDate are required");
        }
        if (request.startDate().isBefore(LocalDate.of(2016, 1, 1))) {
            throw new IllegalArgumentException("Alpaca IEX historical bars are only requested from 2016-01-01 onward");
        }
        if (ChronoUnit.DAYS.between(request.startDate(), request.endDate()) + 1 > maxBackfillDays) {
            throw new IllegalArgumentException("Backfill date range exceeds configured maximum of " + maxBackfillDays + " calendar days");
        }
        LocalDate latestReady = EodCollectionSchedule.latestEligibleTradingDate(clock, calendar, availabilityBuffer);
        if (request.endDate().isAfter(latestReady)) {
            throw new IllegalArgumentException("Backfill endDate must not be later than the latest EOD-eligible trading date " + latestReady);
        }
        try {
            Long id = jdbc.queryForObject("""
                    INSERT INTO alpaca_price_backfill_jobs(start_date,end_date,next_date,status)
                    VALUES (?,?,?,'QUEUED') RETURNING id
                    """, Long.class, Date.valueOf(request.startDate()), Date.valueOf(request.endDate()),
                    Date.valueOf(request.startDate()));
            return backfillJob(id);
        } catch (DataIntegrityViolationException activeJobExists) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An Alpaca price backfill is already queued or running");
        }
    }

    public List<BackfillJob> backfillJobs(int limit) {
        return jdbc.query("""
                SELECT id,start_date,end_date,next_date,status,checked_securities,bars_inserted,
                       securities_without_bar,failed_symbol_attempts,created_at,updated_at,finished_at,error_summary
                FROM alpaca_price_backfill_jobs ORDER BY id DESC LIMIT ?
                """, (rs, row) -> mapBackfillJob(rs), Math.max(1, Math.min(limit, 100)));
    }

    public void processBackfillSlice() {
        if (!provider.isConfigured()) return;
        BackfillJob job = claimBackfillJob();
        if (job == null) return;
        try {
            LocalDate target = job.nextDate();
            while (!target.isAfter(job.endDate()) && !calendar.isTradingDay(target)) target = target.plusDays(1);
            if (target.isAfter(job.endDate())) {
                finishBackfill(job.id());
                return;
            }
            if (!target.equals(job.nextDate())) updateBackfillDate(job.id(), target);
            CollectionOutcome outcome = collectDate(target, true);
            jdbc.update("""
                    UPDATE alpaca_price_backfill_jobs
                    SET checked_securities=checked_securities+?,bars_inserted=bars_inserted+?,
                        securities_without_bar=securities_without_bar+?,failed_symbol_attempts=failed_symbol_attempts+?,updated_at=now()
                    WHERE id=?
                    """, outcome.checked(), outcome.inserted(), outcome.missing(), outcome.failed(), job.id());
            if (isBackfillDateComplete(target)) {
                LocalDate next = target.plusDays(1);
                while (!next.isAfter(job.endDate()) && !calendar.isTradingDay(next)) next = next.plusDays(1);
                if (next.isAfter(job.endDate())) finishBackfill(job.id());
                else updateBackfillDate(job.id(), next);
            }
        } catch (Exception exception) {
            String message = safeMessage(exception);
            jdbc.update("UPDATE alpaca_price_backfill_jobs SET error_summary=?,updated_at=now() WHERE id=?",
                    message.substring(0, Math.min(message.length(), 1000)), job.id());
            log.error("Alpaca historical price backfill slice failed jobId={} nextDate={}", job.id(), job.nextDate(), exception);
        } finally {
            jdbc.update("UPDATE alpaca_price_backfill_jobs SET lease_until=NULL,updated_at=now() WHERE id=?", job.id());
        }
    }

    private CollectionOutcome collectDate(LocalDate date, boolean historical) {
        List<Security> securities = dueSecurities(date, historical);
        if (securities.isEmpty()) return new CollectionOutcome(0, 0, 0, 0);
        long run = audit.start("ALPACA", (historical ? "historical-iex-prices-" : "market-wide-iex-daily-prices-") + date);
        int checked = 0;
        int inserted = 0;
        int missing = 0;
        int failed = 0;
        List<String> details = new ArrayList<>();
        log.info("Starting Alpaca IEX stock-bar collection date={} historical={} securities={} batchSize={} feed={}",
                date, historical, securities.size(), batchSize, provider.stockBarsFeedType());
        for (int offset = 0; offset < securities.size(); offset += batchSize) {
            List<Security> batch = securities.subList(offset, Math.min(offset + batchSize, securities.size()));
            List<String> tickers = batch.stream().map(Security::ticker).toList();
            checked += batch.size();
            try {
                Map<String, JsonNode> bars = provider.stockDailyBars(tickers, date.toString());
                List<Object[]> priceRows = new ArrayList<>();
                List<Object[]> missingRows = new ArrayList<>();
                List<Object[]> resolvedRows = new ArrayList<>();
                for (Security security : batch) {
                    JsonNode bar = bars.get(security.ticker());
                    if (usableBar(bar, date)) {
                        priceRows.add(priceParameters(security, date, bar));
                        resolvedRows.add(new Object[]{security.id(), Date.valueOf(date)});
                    } else {
                        missing++;
                        String detail = bar == null ? "No IEX stock bar returned" : "IEX stock bar lacks a positive close or non-negative volume";
                        String state = historical ? "NO_DATA" : "PENDING";
                        missingRows.add(new Object[]{security.id(), Date.valueOf(date), state, detail});
                        if (details.size() < 50) details.add(security.ticker() + " " + date + ": " + detail);
                    }
                }
                if (!priceRows.isEmpty()) {
                    int[] outcomes = jdbc.batchUpdate("""
                            INSERT INTO daily_prices(security_id,provider,source_record_id,observation_date,currency,market_data_feed,
                                open,high,low,close,volume,quality_status,raw_payload)
                            VALUES (?,'ALPACA',?,?,?, 'iex',?,?,?,?,?,'PROVIDER_REPORTED',CAST(? AS jsonb))
                            ON CONFLICT(provider,source_record_id) DO NOTHING
                            """, priceRows);
                    for (int outcome : outcomes) if (outcome > 0) inserted += outcome;
                }
                if (!resolvedRows.isEmpty()) jdbc.batchUpdate("""
                        DELETE FROM eod_provider_collection_state
                        WHERE provider='ALPACA' AND dataset='stock-bars' AND security_id=? AND observation_date=?
                        """, resolvedRows);
                if (!missingRows.isEmpty()) jdbc.batchUpdate(STATE_UPSERT_SQL, missingRows);
            } catch (Exception exception) {
                failed += batch.size();
                String message = safeMessage(exception);
                List<Object[]> failedRows = batch.stream().map(security -> new Object[]{security.id(), Date.valueOf(date), "FAILED", message}).toList();
                jdbc.batchUpdate(STATE_UPSERT_SQL, failedRows);
                if (details.size() < 50) details.add(String.join(",", tickers) + " " + date + ": " + message);
                log.warn("Alpaca IEX stock-bar batch failed date={} symbols={} reason={}", date, batch.size(), message);
            }
        }
        if (missing > 0) details.add("IEX bars unavailable or incomplete for " + missing + " securities; "
                + (historical ? "the backfill records NO_DATA and advances." : "the latest date remains pending for retry."));
        String status = failed == checked && checked > 0 ? "FAILED" : missing > 0 || failed > 0 ? "PARTIAL" : "SUCCEEDED";
        audit.finish(run, status, checked, inserted, String.join("\n", details));
        log.info("Finished Alpaca IEX stock-bar collection date={} status={} checked={} inserted={} missing={} failed={}",
                date, status, checked, inserted, missing, failed);
        return new CollectionOutcome(checked, inserted, missing, failed);
    }

    private List<Security> dueSecurities(LocalDate date, boolean historical) {
        return jdbc.query("""
                SELECT s.id,s.ticker,s.currency
                FROM securities s JOIN companies c ON c.id=s.company_id
                WHERE s.is_active=TRUE AND c.universe_source='SEC_EDGAR' AND c.universe_status<>'INACTIVE'
                  AND NOT EXISTS (SELECT 1 FROM daily_prices p WHERE p.security_id=s.id AND p.provider='ALPACA'
                      AND p.market_data_feed='iex' AND p.observation_date=? AND p.close>0 AND p.volume>=0)
                  AND NOT EXISTS (SELECT 1 FROM eod_provider_collection_state state
                      WHERE state.provider='ALPACA' AND state.dataset='stock-bars' AND state.security_id=s.id
                        AND state.observation_date=? AND (
                          (state.status='NO_DATA' AND (?=TRUE OR state.last_attempted_at>now()-make_interval(secs=>CAST(? AS double precision))))
                          OR (state.status IN ('PENDING','FAILED') AND state.last_attempted_at>now()-make_interval(secs=>CAST(? AS double precision)))
                        ))
                ORDER BY s.id LIMIT ?
                """, (rs, row) -> new Security(rs.getLong("id"), rs.getString("ticker"), rs.getString("currency").trim()),
                Date.valueOf(date), Date.valueOf(date), historical, retryDelay.toSeconds(), retryDelay.toSeconds(), maxSecuritiesPerRun);
    }

    private boolean isBackfillDateComplete(LocalDate date) {
        return Boolean.TRUE.equals(jdbc.query("""
                SELECT NOT EXISTS (
                    SELECT 1 FROM securities s JOIN companies c ON c.id=s.company_id
                    WHERE s.is_active=TRUE AND c.universe_source='SEC_EDGAR' AND c.universe_status<>'INACTIVE'
                      AND NOT EXISTS (SELECT 1 FROM daily_prices p WHERE p.security_id=s.id AND p.provider='ALPACA'
                          AND p.market_data_feed='iex' AND p.observation_date=? AND p.close>0 AND p.volume>=0)
                      AND NOT EXISTS (SELECT 1 FROM eod_provider_collection_state state
                          WHERE state.provider='ALPACA' AND state.dataset='stock-bars' AND state.security_id=s.id
                            AND state.observation_date=? AND state.status='NO_DATA')
                )
                """, rs -> rs.next() && rs.getBoolean(1), Date.valueOf(date), Date.valueOf(date)));
    }

    private Object[] priceParameters(Security security, LocalDate date, JsonNode bar) throws Exception {
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("feed", provider.stockBarsFeedType());
        payload.put("adjustment", "raw");
        payload.set("bar", bar);
        String raw = objectMapper.writeValueAsString(payload);
        String sourceId = "alpaca:iex:" + security.id() + ":" + security.ticker() + ":" + date + ":" + sha256(raw);
        return new Object[]{security.id(), sourceId, Date.valueOf(date), security.currency(), decimal(bar, "o"),
                decimal(bar, "h"), decimal(bar, "l"), decimal(bar, "c"), decimal(bar, "v"), raw};
    }

    private static boolean usableBar(JsonNode bar, LocalDate date) {
        if (bar == null || !onDate(bar.path("t").asText(null), date)) return false;
        BigDecimal close = decimal(bar, "c");
        BigDecimal volume = decimal(bar, "v");
        return close != null && close.signum() > 0 && volume != null && volume.signum() >= 0;
    }

    private BackfillJob claimBackfillJob() {
        List<BackfillJob> jobs = jdbc.query("""
                UPDATE alpaca_price_backfill_jobs
                SET status='RUNNING',lease_until=now()+interval '10 minutes',updated_at=now()
                WHERE id=(SELECT id FROM alpaca_price_backfill_jobs
                    WHERE status='QUEUED' OR (status='RUNNING' AND (lease_until IS NULL OR lease_until<now()))
                    ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING id,start_date,end_date,next_date,status,checked_securities,bars_inserted,
                          securities_without_bar,failed_symbol_attempts,created_at,updated_at,finished_at,error_summary
                """, (rs, row) -> mapBackfillJob(rs));
        return jobs.isEmpty() ? null : jobs.getFirst();
    }

    private BackfillJob backfillJob(long id) {
        return jdbc.query("""
                SELECT id,start_date,end_date,next_date,status,checked_securities,bars_inserted,
                       securities_without_bar,failed_symbol_attempts,created_at,updated_at,finished_at,error_summary
                FROM alpaca_price_backfill_jobs WHERE id=?
                """, (rs, row) -> mapBackfillJob(rs), id).getFirst();
    }

    private static BackfillJob mapBackfillJob(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new BackfillJob(rs.getLong("id"), rs.getDate("start_date").toLocalDate(), rs.getDate("end_date").toLocalDate(),
                rs.getDate("next_date").toLocalDate(), rs.getString("status"), rs.getLong("checked_securities"),
                rs.getLong("bars_inserted"), rs.getLong("securities_without_bar"), rs.getLong("failed_symbol_attempts"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(), rs.getTimestamp("finished_at") == null ? null : rs.getTimestamp("finished_at").toInstant(),
                rs.getString("error_summary"));
    }

    private void updateBackfillDate(long id, LocalDate date) {
        jdbc.update("UPDATE alpaca_price_backfill_jobs SET next_date=?,error_summary=NULL,updated_at=now() WHERE id=?",
                Date.valueOf(date), id);
    }

    private void finishBackfill(long id) {
        jdbc.update("""
                UPDATE alpaca_price_backfill_jobs
                SET status=CASE WHEN securities_without_bar>0 OR failed_symbol_attempts>0 THEN 'PARTIAL' ELSE 'SUCCEEDED' END,
                    finished_at=now(),lease_until=NULL,error_summary=NULL,updated_at=now()
                WHERE id=?
                """, id);
    }

    private static final String STATE_UPSERT_SQL = """
            INSERT INTO eod_provider_collection_state(provider,dataset,security_id,observation_date,status,error_summary,retrieved_at,last_attempted_at)
            VALUES ('ALPACA','stock-bars',?,?,?,?,NULL,now())
            ON CONFLICT(provider,dataset,security_id,observation_date) DO UPDATE SET status=EXCLUDED.status,
                error_summary=EXCLUDED.error_summary,retrieved_at=NULL,last_attempted_at=now()
            """;

    private static BigDecimal decimal(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isNumber() ? value.decimalValue() : null;
    }

    private static boolean onDate(String value, LocalDate expected) {
        try { return value != null && java.time.Instant.parse(value).atZone(NEW_YORK).toLocalDate().equals(expected); }
        catch (RuntimeException invalidTimestamp) { return false; }
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static String safeMessage(Exception exception) {
        return exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
    }

    public record BackfillRequest(LocalDate startDate, LocalDate endDate) { }
    public record BackfillJob(long id, LocalDate startDate, LocalDate endDate, LocalDate nextDate, String status,
            long checkedSecurities, long barsInserted, long securitiesWithoutBar, long failedSymbolAttempts,
            java.time.Instant createdAt, java.time.Instant updatedAt, java.time.Instant finishedAt, String errorSummary) { }
    private record CollectionOutcome(int checked, int inserted, int missing, int failed) { }
    private record Security(long id, String ticker, String currency) { }
}