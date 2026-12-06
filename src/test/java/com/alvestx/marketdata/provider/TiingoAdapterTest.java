package com.alvestx.marketdata.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class TiingoAdapterTest {
    private final ProviderHttp http = Mockito.mock(ProviderHttp.class);
    private final TiingoAdapter adapter = new TiingoAdapter(http, "https://tiingo.test", "fixture-token");

    @Test
    void mapsMockedDailyBarIncludingAdjustmentsAndCorporateActions() throws Exception {
        JsonNode response = new ObjectMapper().readTree("""
                [{"date":"2026-12-03T00:00:00+00:00","open":100.0,"high":105.0,"low":99.0,"close":103.0,
                  "volume":1200,"adjOpen":98.0,"adjHigh":102.9,"adjLow":97.0,"adjClose":100.94,
                  "adjVolume":1225,"divCash":0.25,"splitFactor":1.0}]
                """);
        when(http.get(eq("TIINGO"), eq("https://tiingo.test/tiingo/daily/MSFT/prices?startDate=2026-12-03"),
                eq("/tiingo/daily/{ticker}/prices"), eq(Map.of("Authorization", "Token fixture-token"))))
                .thenReturn(response);

        List<TiingoAdapter.DailyBar> bars = adapter.dailyPrices("MSFT", LocalDate.of(2026, 12, 3));

        assertEquals(1, bars.size());
        assertEquals(LocalDate.of(2026, 12, 3), bars.getFirst().date());
        assertEquals(new BigDecimal("103.0"), bars.getFirst().close());
        assertEquals(new BigDecimal("100.94"), bars.getFirst().adjustedClose());
        assertEquals(new BigDecimal("0.25"), bars.getFirst().dividendPerShare());
        verify(http).get(eq("TIINGO"), Mockito.anyString(), eq("/tiingo/daily/{ticker}/prices"), Mockito.anyMap());
    }
}
