package com.alvestx.company;

import com.alvestx.marketdata.provider.SecEdgarAdapter;
import com.alvestx.marketdata.provider.SecEdgarAdapter.SecCompanyRecord;
import java.util.List;
import java.util.Locale;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WatchlistService {
    private final JdbcTemplate jdbc;
    private final SecEdgarAdapter sec;
    private volatile List<SecCompanyRecord> directory;
    private volatile long directoryLoadedAt;

    public WatchlistService(JdbcTemplate jdbc, SecEdgarAdapter sec) {
        this.jdbc = jdbc;
        this.sec = sec;
    }

    public List<WatchlistSecurity> list(Boolean activeOnly) {
        String filter = Boolean.TRUE.equals(activeOnly) ? " WHERE w.active = TRUE AND s.is_active = TRUE" : "";
        return jdbc.query("""
                SELECT w.id, s.id AS security_id, w.active, s.ticker, s.exchange, s.currency, c.legal_name, c.sec_cik,
                       price.observation_date, price.close, price.provider AS price_provider,
                       price.market_data_feed AS price_feed, price.quality_status
                FROM watchlist_items w JOIN securities s ON s.id = w.security_id
                JOIN companies c ON c.id = s.company_id
                LEFT JOIN LATERAL (SELECT observation_date, close, provider, market_data_feed, quality_status
                    FROM daily_prices WHERE security_id = s.id ORDER BY observation_date DESC, retrieved_at DESC LIMIT 1) price ON TRUE
                """ + filter + " ORDER BY s.ticker, s.exchange", (rs, row) -> new WatchlistSecurity(
                rs.getLong("id"), rs.getLong("security_id"), rs.getString("ticker"), rs.getString("exchange"), rs.getString("legal_name"),
                rs.getString("sec_cik").trim(), rs.getString("currency").trim(), rs.getBoolean("active"),
                rs.getDate("observation_date") == null ? null : rs.getDate("observation_date").toLocalDate(),
                rs.getBigDecimal("close"), rs.getString("price_provider"), rs.getString("price_feed"), rs.getString("quality_status")));
    }

    @Transactional
    public WatchlistSecurity add(String rawTicker, String rawExchange) {
        String ticker = rawTicker.trim().toUpperCase(Locale.ROOT);
        String exchange = rawExchange == null || rawExchange.isBlank() ? null : rawExchange.trim();
        SecCompanyRecord company = resolve(ticker, exchange);
        Long companyId = jdbc.queryForObject("""
                INSERT INTO companies(sec_cik, legal_name) VALUES (?, ?)
                ON CONFLICT(sec_cik) DO UPDATE SET legal_name = EXCLUDED.legal_name, updated_at = now(),
                    universe_status = CASE WHEN companies.universe_status = 'INACTIVE' THEN 'DISCOVERED' ELSE companies.universe_status END,
                    universe_last_seen_at = now()
                RETURNING id
                """, Long.class, company.cik(), company.name());
        Long securityId = jdbc.query("""
                INSERT INTO securities(company_id, ticker, exchange) VALUES (?, ?, ?)
                ON CONFLICT(ticker, exchange) DO UPDATE SET is_active = TRUE, inactive_at = NULL, last_seen_at = now()
                WHERE securities.company_id = EXCLUDED.company_id RETURNING id
                """, rs -> rs.next() ? rs.getLong(1) : null, companyId, company.ticker(), company.exchange());
        if (securityId == null) {
            SecurityMapping existing = jdbc.queryForObject("SELECT id, company_id FROM securities WHERE ticker = ? AND exchange = ?",
                    (rs, row) -> new SecurityMapping(rs.getLong("id"), rs.getLong("company_id")), company.ticker(), company.exchange());
            if (existing.companyId() != companyId)
                throw new IllegalArgumentException("Ticker/exchange is already mapped to a different SEC CIK; the existing identity was preserved");
            securityId = existing.id();
        }
        Long watchId = jdbc.queryForObject("""
                INSERT INTO watchlist_items(security_id, active) VALUES (?, TRUE)
                ON CONFLICT(security_id) DO UPDATE SET active = TRUE, updated_at = now()
                RETURNING id
                """, Long.class, securityId);
        return list(false).stream().filter(item -> item.id() == watchId).findFirst().orElseThrow();
    }

    @Transactional
    public void setActive(long id, boolean active) {
        int changed = jdbc.update("UPDATE watchlist_items SET active = ?, updated_at = now() WHERE id = ?", active, id);
        if (changed == 0) throw new WatchlistNotFoundException(id);
    }

    @Transactional
    public void remove(long id) {
        int changed = jdbc.update("DELETE FROM watchlist_items WHERE id = ?", id);
        if (changed == 0) throw new WatchlistNotFoundException(id);
    }

    private SecCompanyRecord resolve(String ticker, String exchange) {
        List<SecCompanyRecord> matches = directory().stream()
                .filter(row -> row.ticker().equalsIgnoreCase(ticker))
                .filter(row -> exchange == null || row.exchange().equalsIgnoreCase(exchange))
                .toList();
        if (matches.isEmpty()) throw new IllegalArgumentException("Ticker is not present in the SEC ticker/exchange directory: " + ticker);
        if (matches.size() > 1) throw new IllegalArgumentException("Ticker " + ticker + " maps to multiple exchanges; provide exchange");
        SecCompanyRecord match = matches.getFirst();
        if (match.exchange() == null || match.exchange().isBlank()) throw new IllegalArgumentException("SEC exchange mapping is unavailable for " + ticker);
        String venue = match.exchange().toUpperCase(Locale.ROOT);
        if (!(venue.startsWith("NASDAQ") || venue.startsWith("NYSE") || venue.startsWith("CBOE") || venue.startsWith("BATS") || venue.equals("IEX")))
            throw new IllegalArgumentException("Ticker is not mapped to a supported US equity exchange: " + match.exchange());
        return match;
    }

    private List<SecCompanyRecord> directory() {
        List<SecCompanyRecord> current = directory;
        if (current == null || System.currentTimeMillis() - directoryLoadedAt >= java.time.Duration.ofHours(24).toMillis()) synchronized (this) {
            if (directory == null || System.currentTimeMillis() - directoryLoadedAt >= java.time.Duration.ofHours(24).toMillis()) {
                directory = sec.companyDirectory();
                directoryLoadedAt = System.currentTimeMillis();
            }
            current = directory;
        }
        return current;
    }

    public record WatchlistSecurity(long id, long securityId, String ticker, String exchange, String companyName,
            String secCik, String currency, boolean active, java.time.LocalDate latestPriceDate,
            java.math.BigDecimal latestClose, String priceProvider, String priceFeed, String priceQuality) { }

    private record SecurityMapping(long id, long companyId) { }

    public static class WatchlistNotFoundException extends RuntimeException {
        public WatchlistNotFoundException(long id) { super("Watchlist item not found: " + id); }
    }
}
