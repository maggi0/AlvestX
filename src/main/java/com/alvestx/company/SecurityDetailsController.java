package com.alvestx.company;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class SecurityDetailsController {
    private final JdbcTemplate jdbc;

    public SecurityDetailsController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @GetMapping("/api/securities/{securityId}")
    public SecurityDetails details(@PathVariable long securityId) {
        List<SecurityDetails> matches = jdbc.query("""
                SELECT s.id, s.ticker, s.exchange, c.legal_name, trim(c.sec_cik) AS sec_cik, s.currency,
                       (c.universe_source = 'SEC_EDGAR' AND c.universe_status <> 'INACTIVE') AS in_sec_universe,
                       w.id AS watchlist_item_id, COALESCE(w.active, FALSE) AS watchlist_active,
                       price.observation_date, price.close, price.provider AS price_provider,
                       price.market_data_feed AS price_feed, price.quality_status
                FROM securities s JOIN companies c ON c.id = s.company_id
                LEFT JOIN watchlist_items w ON w.security_id = s.id
                LEFT JOIN LATERAL (SELECT observation_date, close, provider, market_data_feed, quality_status
                    FROM daily_prices WHERE security_id = s.id
                    ORDER BY observation_date DESC, retrieved_at DESC LIMIT 1) price ON TRUE
                WHERE s.id = ?
                """, (rs, row) -> new SecurityDetails(rs.getLong("id"), rs.getLong("id"),
                rs.getString("ticker"), rs.getString("exchange"), rs.getString("legal_name"),
                rs.getString("sec_cik"), rs.getString("currency"), rs.getBoolean("in_sec_universe"),
                rs.getObject("watchlist_item_id", Long.class), rs.getBoolean("watchlist_active"),
                rs.getDate("observation_date") == null ? null : rs.getDate("observation_date").toLocalDate(),
                rs.getBigDecimal("close"), rs.getString("price_provider"), rs.getString("price_feed"), rs.getString("quality_status")), securityId);
        if (matches.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Security not found");
        return matches.getFirst();
    }

    @GetMapping("/api/securities/search")
    public List<SecuritySearchResult> search(@RequestParam String q, @RequestParam(defaultValue = "10") int limit) {
        String query = q == null ? "" : q.trim();
        if (query.isBlank()) return List.of();
        if (query.length() > 100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Search text must be 100 characters or fewer");
        String contains = "%" + query + "%";
        int boundedLimit = Math.max(1, Math.min(limit, 20));
        return jdbc.query("""
                SELECT s.id AS security_id, s.ticker, s.exchange, c.legal_name, trim(c.sec_cik) AS sec_cik
                FROM securities s JOIN companies c ON c.id = s.company_id
                WHERE s.is_active AND c.universe_source = 'SEC_EDGAR' AND c.universe_status <> 'INACTIVE'
                  AND (s.ticker ILIKE ? OR c.legal_name ILIKE ?)
                ORDER BY CASE WHEN s.ticker = ? THEN 0 WHEN s.ticker ILIKE ? THEN 1 ELSE 2 END,
                         s.ticker, s.exchange
                LIMIT ?
                """, (rs, row) -> new SecuritySearchResult(rs.getLong("security_id"), rs.getString("ticker"),
                rs.getString("exchange"), rs.getString("legal_name"), rs.getString("sec_cik")),
                contains, contains, query, query + "%", boundedLimit);
    }

    public record SecurityDetails(long id, long securityId, String ticker, String exchange, String companyName,
            String secCik, String currency, boolean inSecUniverse, Long watchlistItemId, boolean active,
            java.time.LocalDate latestPriceDate, java.math.BigDecimal latestClose, String priceProvider,
            String priceFeed, String priceQuality) { }

    public record SecuritySearchResult(long securityId, String ticker, String exchange, String companyName, String secCik) { }
}