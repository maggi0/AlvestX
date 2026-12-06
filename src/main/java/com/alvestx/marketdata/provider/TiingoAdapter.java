package com.alvestx.marketdata.provider;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class TiingoAdapter {
    private final ProviderHttp http;
    private final String baseUrl;
    private final String token;

    public TiingoAdapter(ProviderHttp http,
            @Value("${providers.tiingo.base-url:https://api.tiingo.com}") String baseUrl,
            @Value("${providers.tiingo.api-token:}") String token) {
        this.http = http;
        this.baseUrl = baseUrl;
        this.token = token;
    }

    public boolean isConfigured() { return !token.isBlank(); }

    public List<DailyBar> dailyPrices(String ticker, LocalDate startDate) {
        if (!isConfigured()) throw new IllegalStateException("Tiingo token is not configured");
        String symbol = URLEncoder.encode(ticker, StandardCharsets.UTF_8);
        String url = baseUrl + "/tiingo/daily/" + symbol + "/prices?startDate=" + startDate;
        JsonNode rows = http.get("TIINGO", url, "/tiingo/daily/{ticker}/prices", Map.of("Authorization", "Token " + token));
        List<DailyBar> bars = new ArrayList<>();
        if (rows.isArray()) rows.forEach(row -> {
            String date = row.path("date").asText("");
            if (!date.isBlank()) bars.add(new DailyBar(LocalDate.parse(date.substring(0, 10)),
                    decimal(row, "open"), decimal(row, "high"), decimal(row, "low"), decimal(row, "close"),
                    decimal(row, "volume"), decimal(row, "adjOpen"), decimal(row, "adjHigh"),
                    decimal(row, "adjLow"), decimal(row, "adjClose"), decimal(row, "adjVolume"),
                    decimal(row, "divCash"), decimal(row, "splitFactor"), row));
        });
        return bars;
    }

    private static BigDecimal decimal(JsonNode row, String name) {
        JsonNode value = row.path(name);
        return value.isNumber() ? value.decimalValue() : null;
    }

    public record DailyBar(LocalDate date, BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close,
            BigDecimal volume, BigDecimal adjustedOpen, BigDecimal adjustedHigh, BigDecimal adjustedLow,
            BigDecimal adjustedClose, BigDecimal adjustedVolume, BigDecimal dividendPerShare,
            BigDecimal splitFactor, JsonNode rawPayload) { }
}
