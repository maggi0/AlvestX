package com.alvestx.marketdata;

import com.alvestx.marketdata.provider.TiingoAdapter;
import com.alvestx.marketdata.provider.TiingoAdapter.DailyBar;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class DailyCollectionService {
    private static final Logger log = LoggerFactory.getLogger(DailyCollectionService.class);
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private final JdbcTemplate jdbc;
    private final TiingoAdapter tiingo;
    private final UsEquityTradingCalendar calendar;
    private final IngestionAuditService audit;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final int hourlyBudget;
    private final int dailyBudget;
    private final boolean collectOnClosedDays;
    private final Duration availabilityBuffer;

    public DailyCollectionService(JdbcTemplate jdbc, TiingoAdapter tiingo, UsEquityTradingCalendar calendar,
            IngestionAuditService audit, ObjectMapper objectMapper, Clock clock,
            @Value("${providers.tiingo.hourly-request-budget:45}") int hourlyBudget,
            @Value("${providers.tiingo.daily-request-budget:900}") int dailyBudget,
            @Value("${ingestion.schedule.collect-on-closed-days:${TIINGO_COLLECT_ON_CLOSED_DAYS:false}}") boolean collectOnClosedDays,
            @Value("${ingestion.eod.availability-buffer:PT5H}") Duration availabilityBuffer) {
        this.jdbc = jdbc; this.tiingo = tiingo; this.calendar = calendar; this.audit = audit;
        this.objectMapper = objectMapper; this.clock = clock; this.hourlyBudget = hourlyBudget; this.dailyBudget = dailyBudget;
        this.collectOnClosedDays = collectOnClosedDays; this.availabilityBuffer = availabilityBuffer;
    }

    public void collectPrices() {
        collectPrices(false);
    }

    public void collectPrices(boolean force) {
        LocalDate today = todayUs();
        LocalTime now = LocalDateTime.now(clock.withZone(NEW_YORK)).toLocalTime();
        boolean closedDay = !calendar.isTradingDay(today);
        boolean collectClosedDay = !force && collectOnClosedDays && closedDay;
        LocalDate latestEligibleDate = EodCollectionSchedule.latestEligibleTradingDate(clock, calendar, availabilityBuffer);
        log.info("Starting Tiingo daily price collection (force={}, collectOnClosedDays={}, date={}, tradingDay={}, localTime={})",
                force, collectOnClosedDays, today, !closedDay, now);
        if (!tiingo.isConfigured()) {
            long run = audit.start("TIINGO", "watchlist-daily-prices");
            audit.finish(run, "SKIPPED", 0, 0, "TIINGO_API_TOKEN is not configured");
            log.warn("Skipping Tiingo price collection: TIINGO_API_TOKEN is not configured");
            return;
        }
        LocalDate pendingDate = pendingCollectionDate(latestEligibleDate.minusDays(7));
        if (!force && !collectClosedDay && latestEligibleDate.isBefore(today) && pendingDate == null) {
            log.info("Skipping Tiingo price collection: latest EOD availability buffer has not elapsed and no pending date (today={}, eligibleDate={}, time={})",
                    today, latestEligibleDate, now);
            return;
        }
        List<Security> active = activeSecurities();
        LocalDate observationDate = pendingDate != null ? pendingDate : latestEligibleDate;
        if (!force && !collectClosedDay && pendingDate == null && closedDay) {
            log.info("Skipping Tiingo price collection: {} is not a US equity trading day", today);
            return;
        }
        if (collectClosedDay) log.info("Closed-day collection enabled: checking latest US trading date {}", observationDate);
        if (active.isEmpty()) {
            log.info("Skipping Tiingo price collection for {}: no active watchlist securities", observationDate);
            return;
        }
        log.info("Tiingo collection target date={} pendingDate={} latestEligibleDate={} activeSecurities={}",
                observationDate, pendingDate, latestEligibleDate, active.size());
        if (pendingDate == null) for (Security security : active) jdbc.update("""
                INSERT INTO provider_collection_state(provider, security_id, observation_date, status)
                VALUES ('TIINGO', ?, ?, 'PENDING') ON CONFLICT(provider, security_id, observation_date) DO NOTHING
                """, security.id(), Date.valueOf(observationDate));
        List<Security> pending = active.stream().filter(security -> !alreadySucceeded(security.id(), observationDate)).toList();
        if (pending.isEmpty()) {
            log.info("Skipping Tiingo price collection for {}: all {} active securities already succeeded", observationDate, active.size());
            return;
        }
        String jobName = "tiingo-" + observationDate;
        String cursor = jdbc.query("SELECT last_cursor FROM ingestion_job_state WHERE job_name = ?", rs -> rs.next() ? rs.getString(1) : null, jobName);
        int next = -1;
        if (cursor != null) for (int i = 0; i < pending.size(); i++)
            if (Long.toString(pending.get(i).id()).equals(cursor)) { next = (i + 1) % pending.size(); break; }
        if (next > 0) {
            pending = new ArrayList<>(pending);
            Collections.rotate(pending, -next);
        }
        long run = audit.start("TIINGO", "watchlist-daily-prices");
        log.info("Tiingo run {} processing {} securities for {}", run, pending.size(), observationDate);
        int checked = 0, inserted = 0;
        List<String> errors = new ArrayList<>();
        List<String> pendingDates = new ArrayList<>();
        Long requestsLastHour = jdbc.queryForObject("SELECT count(*) FROM provider_api_usage WHERE provider = 'TIINGO' AND requested_at >= ?",
                Long.class, Timestamp.from(Instant.now(clock).minusSeconds(3600)));
        Timestamp dayStart = Timestamp.from(observationDate.atStartOfDay(NEW_YORK).toInstant());
        Long requestsToday = jdbc.queryForObject("SELECT count(*) FROM provider_api_usage WHERE provider = 'TIINGO' AND requested_at >= ?", Long.class, dayStart);
        for (Security security : pending) {
            if ((requestsLastHour == null ? 0 : requestsLastHour) + 4 > hourlyBudget ||
                    (requestsToday == null ? 0 : requestsToday) + 4 > dailyBudget) {
                errors.add("Tiingo request budget reached; unfinished active watchlist securities will resume on the next poll");
                log.warn("Tiingo request budget reached before ticker={} (lastHour={}, hourlyBudget={}, today={}, dailyBudget={})",
                        security.ticker(), requestsLastHour, hourlyBudget, requestsToday, dailyBudget);
                break;
            }
            checked++;
            try {
                LocalDate latest = jdbc.query("SELECT max(observation_date) FROM daily_prices WHERE security_id = ? AND provider = 'TIINGO'",
                        rs -> rs.next() ? rs.getDate(1) == null ? null : rs.getDate(1).toLocalDate() : null, security.id());
                LocalDate from = latest == null ? observationDate : latest;
                log.info("Requesting Tiingo daily prices ticker={} from={} targetDate={} latestStoredDate={}", security.ticker(), from, observationDate, latest);
                int securityInserted = 0;
                List<DailyBar> bars = tiingo.dailyPrices(security.ticker(), from);
                for (DailyBar bar : bars) {
                    if (!bar.date().isAfter(latestEligibleDate)) securityInserted += store(security, bar);
                }
                inserted += securityInserted;
                log.info("Tiingo response ticker={} bars={} inserted={} firstDate={} lastDate={}", security.ticker(), bars.size(), securityInserted,
                        bars.isEmpty() ? null : bars.get(0).date(), bars.isEmpty() ? null : bars.get(bars.size() - 1).date());
                if (containsUsableObservationDate(bars, observationDate)) {
                    updateCollectionState(security, observationDate, "SUCCEEDED", null);
                } else {
                    boolean dateReturned = bars.stream().anyMatch(bar -> observationDate.equals(bar.date()));
                    String message = dateReturned
                            ? "Tiingo daily bar is missing a positive close or non-negative volume for " + observationDate + "; retrying on the next poll"
                            : "Tiingo has not published the expected daily bar for " + observationDate + "; retrying on the next poll";
                    pendingDates.add(security.ticker() + ": " + message);
                    updateCollectionState(security, observationDate, "PENDING", message);
                    log.warn("Tiingo daily bar is not yet available ticker={} targetDate={}; leaving collection pending", security.ticker(), observationDate);
                }
            } catch (Exception e) {
                String message = safeMessage(e);
                errors.add(security.ticker() + ": " + message);
                log.warn("Tiingo price collection failed for ticker={} targetDate={}: {}", security.ticker(), observationDate, message, e);
                updateCollectionState(security, observationDate, "FAILED", message);
            }
            requestsLastHour = jdbc.queryForObject("SELECT count(*) FROM provider_api_usage WHERE provider = 'TIINGO' AND requested_at >= ?",
                    Long.class, Timestamp.from(Instant.now(clock).minusSeconds(3600)));
            requestsToday = jdbc.queryForObject("SELECT count(*) FROM provider_api_usage WHERE provider = 'TIINGO' AND requested_at >= ?", Long.class, dayStart);
            jdbc.update("""
                    INSERT INTO ingestion_job_state(job_name, last_cursor) VALUES (?, ?)
                    ON CONFLICT(job_name) DO UPDATE SET last_cursor = EXCLUDED.last_cursor, updated_at = now()
                    """, jobName, Long.toString(security.id()));
        }
        String status = pendingDates.isEmpty() ? resultStatus(checked, errors) : "PARTIAL";
        List<String> details = new ArrayList<>(errors);
        details.addAll(pendingDates);
        audit.finish(run, status, checked, inserted, String.join("\n", details));
        log.info("Finished Tiingo run {} status={} checked={} inserted={} errors={} pendingBars={}",
                run, status, checked, inserted, errors.size(), pendingDates.size());
    }

    private LocalDate pendingCollectionDate(LocalDate oldestAllowed) {
        List<LocalDate> candidates = jdbc.query("""
                SELECT DISTINCT state.observation_date FROM provider_collection_state state
                JOIN watchlist_items w ON w.security_id = state.security_id AND w.active = TRUE
                JOIN securities s ON s.id = state.security_id AND s.is_active = TRUE
                WHERE state.provider = 'TIINGO' AND state.observation_date >= ?
                  AND (state.status IN ('PENDING', 'FAILED') OR (state.status = 'SUCCEEDED' AND NOT EXISTS (
                    SELECT 1 FROM daily_prices price WHERE price.security_id = state.security_id
                      AND price.provider = state.provider AND price.observation_date = state.observation_date)))
                ORDER BY state.observation_date
                """, (rs, row) -> rs.getDate(1).toLocalDate(), Date.valueOf(oldestAllowed));
        return candidates.stream().filter(calendar::isTradingDay).findFirst().orElse(null);
    }

    private boolean alreadySucceeded(long securityId, LocalDate date) {
        return Boolean.TRUE.equals(jdbc.query("""
                SELECT EXISTS (SELECT 1 FROM provider_collection_state state
                  WHERE state.provider = 'TIINGO' AND state.security_id = ? AND state.observation_date = ?
                    AND state.status = 'SUCCEEDED' AND EXISTS (SELECT 1 FROM daily_prices price
                      WHERE price.security_id = state.security_id AND price.provider = state.provider
                        AND price.observation_date = state.observation_date))
                """, rs -> rs.next() ? rs.getBoolean(1) : false, securityId, Date.valueOf(date)));
    }

    private void updateCollectionState(Security security, LocalDate date, String status, String error) {
        String detail = error == null ? null : error.substring(0, Math.min(error.length(), 1000));
        jdbc.update("""
                INSERT INTO provider_collection_state(provider, security_id, observation_date, status, error_summary)
                VALUES ('TIINGO', ?, ?, ?, ?)
                ON CONFLICT(provider, security_id, observation_date) DO UPDATE SET status = EXCLUDED.status,
                    retrieved_at = now(), error_summary = EXCLUDED.error_summary
                """, security.id(), Date.valueOf(date), status, detail);
    }

    static boolean containsUsableObservationDate(List<DailyBar> bars, LocalDate date) {
        return bars.stream().anyMatch(bar -> date.equals(bar.date()) && bar.close() != null && bar.close().signum() > 0
                && bar.volume() != null && bar.volume().signum() >= 0);
    }

    private int store(Security security, DailyBar bar) throws Exception {
        String raw = objectMapper.writeValueAsString(bar.rawPayload());
        String sourceId = security.id() + ":" + security.ticker() + ":" + bar.date() + ":" + sha256(raw);
        return jdbc.update("""
                INSERT INTO daily_prices(security_id, provider, source_record_id, observation_date, currency,
                    open, high, low, close, volume, adjusted_open, adjusted_high, adjusted_low, adjusted_close,
                    adjusted_volume, dividend_per_share, split_factor, raw_payload)
                VALUES (?, 'TIINGO', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                ON CONFLICT(provider, source_record_id) DO NOTHING
                """, security.id(), sourceId, Date.valueOf(bar.date()), security.currency(), bar.open(), bar.high(), bar.low(),
                bar.close(), bar.volume(), bar.adjustedOpen(), bar.adjustedHigh(), bar.adjustedLow(), bar.adjustedClose(),
                bar.adjustedVolume(), bar.dividendPerShare(), bar.splitFactor(), raw);
    }

    List<Security> activeSecurities() {
        return jdbc.query("""
                SELECT s.id, s.ticker, s.currency FROM watchlist_items w JOIN securities s ON s.id = w.security_id
                WHERE w.active = TRUE AND s.is_active = TRUE ORDER BY s.ticker
                """, (rs, row) -> new Security(rs.getLong("id"), rs.getString("ticker"), rs.getString("currency").trim()));
    }

    LocalDate todayUs() { return LocalDate.now(clock.withZone(NEW_YORK)); }


    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }
    private static String safeMessage(Exception e) { return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); }
    private static String resultStatus(int checked, List<String> errors) { return errors.isEmpty() ? "SUCCEEDED" : checked == errors.size() ? "FAILED" : "PARTIAL"; }
    record Security(long id, String ticker, String currency) { }
}
