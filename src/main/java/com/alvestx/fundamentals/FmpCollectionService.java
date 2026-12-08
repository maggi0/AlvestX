package com.alvestx.fundamentals;

import com.alvestx.fundamentals.provider.FmpAdapter;
import com.alvestx.marketdata.IngestionAuditService;
import com.alvestx.marketdata.UsEquityTradingCalendar;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class FmpCollectionService {
    private static final Logger log = LoggerFactory.getLogger(FmpCollectionService.class);
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private final JdbcTemplate jdbc;
    private final FmpAdapter fmp;
    private final IngestionAuditService audit;
    private final UsEquityTradingCalendar calendar;
    private final ProviderConflictService conflicts;
    private final Clock clock;
    private final int dailyBudget;
    private final boolean collectOnClosedDays;

    public FmpCollectionService(JdbcTemplate jdbc, FmpAdapter fmp, IngestionAuditService audit,
            UsEquityTradingCalendar calendar, ProviderConflictService conflicts, Clock clock,
            @Value("${providers.fmp.daily-request-budget:200}") int dailyBudget,
            @Value("${ingestion.schedule.collect-on-closed-days:${TIINGO_COLLECT_ON_CLOSED_DAYS:false}}") boolean collectOnClosedDays) {
        this.jdbc = jdbc; this.fmp = fmp; this.audit = audit; this.calendar = calendar; this.conflicts = conflicts;
        this.clock = clock; this.dailyBudget = dailyBudget; this.collectOnClosedDays = collectOnClosedDays;
    }

    public void collectSupplementaryFundamentals() {
        long run = audit.start("FMP", "watchlist-supplementary-fundamentals");
        LocalDate today = LocalDate.now(clock.withZone(NEW_YORK));
        boolean tradingDay = calendar.isTradingDay(today);
        if (!tradingDay && !collectOnClosedDays) {
            audit.finish(run, "SKIPPED", 0, 0, "US equity market holiday or weekend");
            log.info("Skipping FMP collection date={} tradingDay=false collectOnClosedDays=false", today);
            return;
        }
        LocalDate observationDate = tradingDay ? today : latestTradingDate(today);
        if (!fmp.isConfigured()) {
            audit.finish(run, "SKIPPED", 0, 0, "FMP_API_KEY or FMP_ENDPOINTS is not configured; FMP is optional");
            log.warn("Skipping FMP collection: provider is not configured; endpointCount={}", fmp.endpoints().size());
            return;
        }
        List<Security> active = jdbc.query("""
                SELECT s.id, s.ticker FROM watchlist_items w JOIN securities s ON s.id = w.security_id
                WHERE w.active = TRUE AND s.is_active = TRUE ORDER BY s.ticker
                """, (rs, row) -> new Security(rs.getLong("id"), rs.getString("ticker")));
        Timestamp dayStart = Timestamp.from(today.atStartOfDay(NEW_YORK).toInstant());
        List<String> errors = new ArrayList<>();
        List<RequestTarget> targets = new ArrayList<>();
        for (Security security : active) for (String endpoint : fmp.endpoints()) targets.add(new RequestTarget(security, endpoint));
        String cursor = jdbc.query("SELECT last_cursor FROM ingestion_job_state WHERE job_name = 'fmp-supplementary'",
                rs -> rs.next() ? rs.getString(1) : null);
        int next = -1;
        if (cursor != null) for (int i = 0; i < targets.size(); i++)
            if (targets.get(i).cursor().equals(cursor)) { next = (i + 1) % Math.max(1, targets.size()); break; }
        if (!targets.isEmpty() && next > 0) Collections.rotate(targets, -next);
        int checked = 0, inserted = 0;
        log.info("Starting FMP collection run={} date={} activeSecurities={} endpointsPerSecurity={} targets={} dailyBudget={}",
                run, observationDate, active.size(), fmp.endpoints().size(), targets.size(), dailyBudget);
        boolean budgetReached = false;
        for (RequestTarget target : targets) {
            if(isWeeklyProfile(target.endpoint())&&recentSuccessfulProfile(target.security(),target.endpoint())) {
                log.info("Skipping cached FMP company profile ticker={} endpoint={} cacheAge=under-7-days",target.security().ticker(),safeEndpoint(target.endpoint()));
                jdbc.update("""
                        INSERT INTO ingestion_job_state(job_name,last_cursor) VALUES ('fmp-supplementary',?)
                        ON CONFLICT(job_name) DO UPDATE SET last_cursor=EXCLUDED.last_cursor,updated_at=now()
                        """,target.cursor());
                continue;
            }
            Long calls = jdbc.queryForObject("SELECT count(*) FROM provider_api_usage WHERE provider = 'FMP' AND requested_at >= ?", Long.class, dayStart);
            if (calls != null && calls >= dailyBudget) { budgetReached = true; break; }
            checked++;
            try {
                int endpointInserted = persist(target.security(), target.endpoint(), fmp.fetch(target.security().ticker(), target.endpoint()), observationDate);
                inserted += endpointInserted;
                log.info("FMP request completed ticker={} endpoint={} recordsInserted={}", target.security().ticker(), safeEndpoint(target.endpoint()), endpointInserted);
            } catch (Exception e) {
                String message = safeMessage(e);
                errors.add(target.security().ticker() + " " + safeEndpoint(target.endpoint()) + ": " + message);
                log.error("FMP request failed ticker={} endpoint={} reason={}", target.security().ticker(), safeEndpoint(target.endpoint()), message);
            }
            jdbc.update("""
                    INSERT INTO ingestion_job_state(job_name, last_cursor) VALUES ('fmp-supplementary', ?)
                    ON CONFLICT(job_name) DO UPDATE SET last_cursor = EXCLUDED.last_cursor, updated_at = now()
                    """, target.cursor());
        }
        if (budgetReached) {
            errors.add("FMP daily request budget reached; remaining watchlist endpoints will resume on the next run");
            log.warn("FMP daily request budget reached run={} checked={} budget={}; remaining targets deferred", run, checked, dailyBudget);
        }
        List<Long> companyIds = jdbc.query("""
                SELECT DISTINCT s.company_id FROM watchlist_items w JOIN securities s ON s.id = w.security_id
                WHERE w.active = TRUE AND s.is_active = TRUE
                """, (rs, row) -> rs.getLong(1));
        for (Long companyId : companyIds) try { conflicts.detectCompanyConflicts(companyId); }
        catch (Exception e) { errors.add("Conflict check for company " + companyId + ": " + safeMessage(e)); }
        String status = errors.isEmpty() ? "SUCCEEDED" : checked == errors.size() ? "FAILED" : "PARTIAL";
        audit.finish(run, status, checked, inserted, String.join("\n", errors));
        log.info("Finished FMP collection run={} status={} checked={} inserted={} errors={}", run, status, checked, inserted, errors.size());
    }

    private LocalDate latestTradingDate(LocalDate date) {
        LocalDate candidate = date;
        while (!calendar.isTradingDay(candidate)) candidate = candidate.minusDays(1);
        return candidate;
    }

    private boolean recentSuccessfulProfile(Security security,String endpoint) {
        String path=endpoint.split("\\?",2)[0];
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM provider_api_usage
                    WHERE provider='FMP' AND endpoint=? AND ticker=? AND success=true
                      AND requested_at>=now()-interval '7 days')
                """,Boolean.class,"/"+path,security.ticker()));
    }
    private static boolean isWeeklyProfile(String endpoint) { return endpoint.split("\\?",2)[0].replaceFirst("^/","").equals("profile"); }

    private int persist(Security security, String endpoint, FmpAdapter.EndpointResponse response, LocalDate today) throws Exception {
        int inserted = 0;
        int rowIndex = 0;
        for (JsonNode record : response.records()) {
            rowIndex++;
            String raw = record.toString();
            LocalDate periodEnd = date(record, "date");
            Integer fiscalYear = integer(text(record, "fiscalYear"));
            if (fiscalYear == null) fiscalYear = integer(text(record, "calendarYear"));
            String fiscalPeriod = text(record, "period");
            LocalDate publicationDate = firstDate(record, "publicationDate", "publishedDate", "filingDate");
            String currency = text(record, "reportedCurrency");
            if (currency.isBlank()) currency = text(record, "currency");
            if (currency.length() != 3) currency = null;
            Iterator<String> fields = record.fieldNames();
            while (fields.hasNext()) {
                String key = fields.next();
                JsonNode value = record.get(key);
                if (value == null || value.isNull() || value.isContainerNode()) continue;
                String rawValue = value.toString();
                String sourceId = security.id() + "|" + endpoint + "|" + rowIndex + "|" + periodEnd + "|" + fiscalYear + "|" + fiscalPeriod + "|" + key + "|" + sha256(rawValue);
                java.math.BigDecimal number = value.isNumber() ? value.decimalValue() : null;
                String stringValue = value.isTextual() ? value.asText() : value.isBoolean() ? value.asText() : null;
                inserted += jdbc.update("""
                        INSERT INTO fundamental_observations(security_id, provider, endpoint, source_record_id, metric_key,
                            observation_date, publication_date, reporting_period_end, fiscal_year, fiscal_period, currency, value_numeric, value_text,
                            value_json, raw_payload)
                        VALUES (?, 'FMP', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb))
                        ON CONFLICT(provider, source_record_id) DO NOTHING
                        """, security.id(), endpoint, sourceId, key, Date.valueOf(today), sqlDate(publicationDate),
                        sqlDate(periodEnd), fiscalYear, emptyToNull(fiscalPeriod), currency, number, stringValue, rawValue, raw);
            }
        }
        return inserted;
    }

    private static LocalDate firstDate(JsonNode row, String... names) {
        for (String name : names) { LocalDate date = date(row, name); if (date != null) return date; }
        return null;
    }
    private static LocalDate date(JsonNode row, String name) {
        String value = text(row, name);
        try { return value.length() >= 10 ? LocalDate.parse(value.substring(0, 10)) : null; }
        catch (RuntimeException e) { return null; }
    }
    private static String text(JsonNode row, String key) { return row.path(key).asText(""); }
    private static Integer integer(String value) { try { return value.isBlank() ? null : Integer.valueOf(value); } catch (NumberFormatException e) { return null; } }
    private static String emptyToNull(String value) { return value == null || value.isBlank() ? null : value; }
    private static Date sqlDate(LocalDate value) { return value == null ? null : Date.valueOf(value); }
    private static String sha256(String value) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
    private static String safeMessage(Exception e) { return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); }
    private static String safeEndpoint(String endpoint) {
        String[] parts = endpoint.split("\\?", 2);
        if (parts.length == 1) return parts[0];
        String query = java.util.Arrays.stream(parts[1].split("&"))
                .map(parameter -> {
                    String key = parameter.split("=", 2)[0];
                    return java.util.Set.of("apikey", "api_key", "key", "token", "secret").contains(key.toLowerCase(java.util.Locale.ROOT))
                            ? key + "=[REDACTED]" : parameter;
                }).collect(java.util.stream.Collectors.joining("&"));
        return parts[0] + "?" + query;
    }
    private record Security(long id, String ticker) { }
    private record RequestTarget(Security security, String endpoint) {
        String cursor() { return security.ticker() + "|" + endpoint; }
    }
}
