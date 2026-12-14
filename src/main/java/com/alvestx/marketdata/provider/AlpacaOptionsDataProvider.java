package com.alvestx.marketdata.provider;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Historical REST-only Alpaca adapter. It intentionally has no streaming or intraday polling API. */
@Component
public class AlpacaOptionsDataProvider {
    private static final String HISTORICAL_BARS_FEED_TYPE = "not_reported";
    private static final String STOCK_BARS_FEED_TYPE = "iex";
    private static final int MAX_STOCK_SYMBOLS_PER_REQUEST = 100;
    private final ProviderHttp http;
    private final String key;
    private final String secret;
    private final String marketDataBase;
    private final String tradingBase;

    public AlpacaOptionsDataProvider(ProviderHttp http,
            @Value("${providers.alpaca.api-key:}") String key,
            @Value("${providers.alpaca.api-secret:}") String secret,
            @Value("${providers.alpaca.market-data-base:https://data.alpaca.markets}") String marketDataBase,
            @Value("${providers.alpaca.trading-base:https://paper-api.alpaca.markets/v2}") String tradingBase) {
        this.http = http; this.key = key; this.secret = secret;
        this.marketDataBase = marketDataBase; this.tradingBase = normalizeTradingBase(tradingBase);
    }

    public boolean isConfigured() { return !key.isBlank() && !secret.isBlank(); }
    public String historicalBarsFeedType() { return HISTORICAL_BARS_FEED_TYPE; }
    public String stockBarsFeedType() { return STOCK_BARS_FEED_TYPE; }
    public String tradingHost() { return java.net.URI.create(tradingBase).getHost(); }
    private static String normalizeTradingBase(String value) {
        String base = value.replaceAll("/+\\z", "");
        return base.endsWith("/v2") ? base : base + "/v2";
    }
    private Map<String, String> headers() { return Map.of("APCA-API-KEY-ID", key, "APCA-API-SECRET-KEY", secret); }

    public List<JsonNode> contracts(String underlying, String expirationFrom, String expirationTo) {
        List<JsonNode> result = new ArrayList<>();
        String token = null;
        do {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("underlying_symbols", underlying); params.put("status", "active");
            params.put("expiration_date_gte", expirationFrom); params.put("expiration_date_lte", expirationTo);
            params.put("limit", "10000"); if (token != null) params.put("page_token", token);
            JsonNode response = http.get("ALPACA", tradingBase + "/options/contracts?" + query(params), "options-contracts", headers());
            JsonNode rows = response.path("option_contracts");
            if (!rows.isArray()) throw new IllegalStateException("Alpaca options-contracts response is missing option_contracts array");
            rows.forEach(result::add);
            token = response.path("next_page_token").isMissingNode() || response.path("next_page_token").isNull()
                    ? null : response.path("next_page_token").asText(null);
        } while (token != null && !token.isBlank());
        return result;
    }

    public Map<String, JsonNode> dailyBars(List<String> symbols, String date) {
        Map<String, JsonNode> result = new LinkedHashMap<>();
        java.time.LocalDate expectedDate=java.time.LocalDate.parse(date);
        java.time.ZoneId marketZone=java.time.ZoneId.of("America/New_York");
        String startTime=expectedDate.atStartOfDay(marketZone).toInstant().toString();
        String endTime=expectedDate.plusDays(1).atStartOfDay(marketZone).toInstant().toString();
        java.util.Set<String> requested=java.util.Set.copyOf(symbols);
        for (int offset = 0; offset < symbols.size(); offset += 100) {
            List<String> batch = symbols.subList(offset, Math.min(offset + 100, symbols.size()));
            String token = null;
            do {
                Map<String, String> params = new LinkedHashMap<>();
                params.put("symbols", String.join(",", batch)); params.put("timeframe", "1Day");
                params.put("start", startTime); params.put("end", endTime); params.put("limit", "10000");
                if (token != null) params.put("page_token", token);
                JsonNode response = http.get("ALPACA", marketDataBase + "/v1beta1/options/bars?" + query(params), "options-daily-bars", headers());
                JsonNode bars = response.path("bars");
                if (!bars.isObject()) throw new IllegalStateException("Alpaca options-daily-bars response is missing bars object");
                bars.fields().forEachRemaining(entry -> {
                    if (!requested.contains(entry.getKey())) return;
                    JsonNode values = entry.getValue();
                    if (!values.isArray()) throw new IllegalStateException("Alpaca bars entry is not an array for " + entry.getKey());
                    for (JsonNode value : values) {
                        if (!onDate(value.path("t").asText(null), expectedDate)) continue;
                        JsonNode existing=result.get(entry.getKey());
                        if (existing==null || value.path("t").asText().compareTo(existing.path("t").asText())>0) result.put(entry.getKey(),value);
                    }
                });
                token = response.path("next_page_token").isMissingNode() || response.path("next_page_token").isNull()
                        ? null : response.path("next_page_token").asText(null);
            } while (token != null && !token.isBlank());
        }
        return result;
    }

    public JsonNode underlyingDailyBar(String ticker, String date) {
        java.time.LocalDate expectedDate = java.time.LocalDate.parse(date);
        java.time.ZoneId marketZone = java.time.ZoneId.of("America/New_York");
        Map<String, String> params = new LinkedHashMap<>();
        params.put("symbols", ticker);
        params.put("timeframe", "1Day");
        params.put("start", expectedDate.atStartOfDay(marketZone).toInstant().toString());
        params.put("end", expectedDate.plusDays(1).atStartOfDay(marketZone).toInstant().toString());
        params.put("limit", "10000");
        params.put("adjustment", "raw");
        params.put("feed", STOCK_BARS_FEED_TYPE);
        JsonNode response = http.get("ALPACA", marketDataBase + "/v2/stocks/bars?" + query(params),
                "underlying-daily-bars", headers());
        JsonNode bars = response.path("bars");
        if (!bars.isObject()) throw new IllegalStateException("Alpaca underlying-daily-bars response is missing bars object");
        JsonNode values = bars.path(ticker);
        if (!values.isArray()) return null;
        for (JsonNode value : values) if (onDate(value.path("t").asText(null), expectedDate)) return value;
        return null;
    }

    public Map<String, JsonNode> stockDailyBars(List<String> symbols, String date) {
        Map<String, JsonNode> result = new LinkedHashMap<>();
        java.time.LocalDate expectedDate = java.time.LocalDate.parse(date);
        java.time.ZoneId marketZone = java.time.ZoneId.of("America/New_York");
        String startTime = expectedDate.atStartOfDay(marketZone).toInstant().toString();
        String endTime = expectedDate.plusDays(1).atStartOfDay(marketZone).toInstant().toString();
        for (int offset = 0; offset < symbols.size(); offset += MAX_STOCK_SYMBOLS_PER_REQUEST) {
            List<String> batch = symbols.subList(offset, Math.min(offset + MAX_STOCK_SYMBOLS_PER_REQUEST, symbols.size()));
            java.util.Set<String> requested = java.util.Set.copyOf(batch);
            String token = null;
            do {
                Map<String, String> params = new LinkedHashMap<>();
                params.put("symbols", String.join(",", batch));
                params.put("timeframe", "1Day");
                params.put("start", startTime);
                params.put("end", endTime);
                params.put("limit", "10000");
                params.put("adjustment", "raw");
                params.put("feed", STOCK_BARS_FEED_TYPE);
                if (token != null) params.put("page_token", token);
                JsonNode response = http.get("ALPACA", marketDataBase + "/v2/stocks/bars?" + query(params),
                        "market-wide-stock-daily-bars", headers());
                JsonNode bars = response.path("bars");
                if (!bars.isObject()) throw new IllegalStateException("Alpaca stock-daily-bars response is missing bars object");
                bars.fields().forEachRemaining(entry -> {
                    if (!requested.contains(entry.getKey())) return;
                    JsonNode values = entry.getValue();
                    if (!values.isArray()) throw new IllegalStateException("Alpaca stock bars entry is not an array for " + entry.getKey());
                    for (JsonNode value : values) {
                        if (!onDate(value.path("t").asText(null), expectedDate)) continue;
                        JsonNode existing = result.get(entry.getKey());
                        if (existing == null || value.path("t").asText().compareTo(existing.path("t").asText()) > 0) {
                            result.put(entry.getKey(), value);
                        }
                    }
                });
                token = response.path("next_page_token").isMissingNode() || response.path("next_page_token").isNull()
                        ? null : response.path("next_page_token").asText(null);
            } while (token != null && !token.isBlank());
        }
        return result;
    }

    private static boolean onDate(String value,java.time.LocalDate expected) {
        try { return value!=null&&java.time.Instant.parse(value).atZone(java.time.ZoneId.of("America/New_York")).toLocalDate().equals(expected); }
        catch (RuntimeException invalidTimestamp) { return false; }
    }

    private static String query(Map<String, String> params) {
        return params.entrySet().stream().map(e -> enc(e.getKey()) + "=" + enc(e.getValue())).collect(java.util.stream.Collectors.joining("&"));
    }
    private static String enc(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
}
